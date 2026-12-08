use std::collections::VecDeque;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use parking_lot::{Condvar, Mutex};

use crate::api::Api;
use crate::config::{self, DesktopConfig};

const CONTROL_PORT: u16 = 47651;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Signal {
    Show,
    Quit,
    Toggle,
    Next,
    Previous,
    Open(String),
    Play(String),
}

impl Signal {
    fn parse(line: &str) -> Option<Signal> {
        let line = line.trim();
        let (command, argument) = line.split_once(' ').unwrap_or((line, ""));
        let signal = match command {
            "show" => Signal::Show,
            "quit" => Signal::Quit,
            "toggle" => Signal::Toggle,
            "next" => Signal::Next,
            "previous" => Signal::Previous,
            "open" => Signal::Open(argument.trim().to_string()),
            "play" => Signal::Play(argument.trim().to_string()),
            _ => return None,
        };
        Some(signal)
    }
}

#[derive(Clone, Default)]
pub struct Signals {
    inner: Arc<(Mutex<VecDeque<Signal>>, Condvar, Mutex<Option<egui::Context>>)>,
}

impl Signals {
    pub fn send(&self, signal: Signal) {
        let (queue, condvar, ctx) = &*self.inner;
        queue.lock().push_back(signal);
        condvar.notify_all();
        if let Some(ctx) = ctx.lock().as_ref() {
            ctx.request_repaint();
        }
    }

    pub fn attach(&self, ctx: Option<&egui::Context>) {
        *self.inner.2.lock() = ctx.cloned();
    }

    pub fn try_take(&self) -> Option<Signal> {
        self.inner.0.lock().pop_front()
    }

    pub fn wait(&self) -> Signal {
        let (queue, condvar, _) = &*self.inner;
        let mut guard = queue.lock();
        loop {
            if let Some(signal) = guard.pop_front() {
                return signal;
            }
            condvar.wait(&mut guard);
        }
    }
}

pub fn send_command(command: &str) -> bool {
    let address = SocketAddr::from(([127, 0, 0, 1], CONTROL_PORT));
    match TcpStream::connect_timeout(&address, Duration::from_millis(300)) {
        Ok(mut stream) => {
            let _ = stream.write_all(format!("{command}\n").as_bytes());
            true
        }
        Err(_) => false,
    }
}

pub fn listen_control(signals: Signals) -> bool {
    let Ok(listener) = TcpListener::bind(("127.0.0.1", CONTROL_PORT)) else {
        return false;
    };
    std::thread::Builder::new()
        .name("control".into())
        .spawn(move || {
            for stream in listener.incoming().flatten() {
                let mut stream = stream;
                let _ = stream.set_read_timeout(Some(Duration::from_secs(1)));
                let mut buffer = [0u8; 1024];
                let read = stream.read(&mut buffer).unwrap_or(0);
                let line = String::from_utf8_lossy(&buffer[..read]).to_string();
                let peer = stream.peer_addr().map(|address| address.to_string()).unwrap_or_default();
                match Signal::parse(&line) {
                    Some(signal) => {
                        log::info!("control {peer}: {signal:?}");
                        signals.send(signal);
                    }
                    None => log::warn!("control {peer}: ignored {:?}", line.chars().take(64).collect::<String>()),
                }
            }
        })
        .expect("control thread");
    true
}

pub struct Backend {
    pub base: String,
    pub embedded: bool,
    pub notice: Option<String>,
}

fn init_core(config: &DesktopConfig) {
    let data = config::data_dir();
    ponos_core::config::init(ponos_core::config::Settings {
        music_dir: PathBuf::from(&config.music_dir),
        data_dir: data.clone(),
        downloads_dir: PathBuf::from(&config.downloads_dir),
        frontend_dir: data.join("web"),
        scan_on_startup: config.scan_on_startup,
        musicbrainz_enabled: config.musicbrainz_enabled,
        serve_frontend: false,
        slskd_url: String::new(),
        slskd_api_key: String::new(),
        ffmpeg: config::bundled("ffmpeg"),
        yt_dlp: config::bundled("yt-dlp"),
        lan_open: config.lan_open,
    });
}

pub fn start_backend(config: &DesktopConfig) -> Backend {
    if config.use_remote && !config.remote_url.trim().is_empty() {
        init_core(config);
        return Backend { base: config.remote_url.trim().trim_end_matches('/').to_string(), embedded: false, notice: None };
    }
    let host = if config.lan_access { [0, 0, 0, 0] } else { [127, 0, 0, 1] };
    let local = format!("http://127.0.0.1:{}", config.port);
    let listener = match TcpListener::bind(SocketAddr::from((host, config.port))) {
        Ok(listener) => listener,
        Err(error) => {
            init_core(config);
            if Api::new(&local).health() {
                let notice = crate::i18n::tf("Порт {} уже занят другим сервером ponos — приложение подключено к нему.", &[&config.port]);
                return Backend { base: local, embedded: false, notice: Some(notice) };
            }
            let notice = crate::i18n::tf("Не удалось запустить сервер на порту {}: {}. Смените порт в настройках.", &[&config.port, &error]);
            return Backend { base: local, embedded: false, notice: Some(notice) };
        }
    };
    let data = config::data_dir();
    let _ = std::fs::create_dir_all(&data);
    let downloads = PathBuf::from(&config.downloads_dir);
    let slskd = match ponos_core::sources::slskd::prepare(&data, &downloads, config.slskd_port) {
        Ok(managed) => managed,
        Err(error) => {
            log::warn!("slskd config: {error:#}");
            ponos_core::sources::slskd::Managed { url: format!("http://127.0.0.1:{}", config.slskd_port), api_key: String::new() }
        }
    };
    let web = config::bundled_dir("web");
    ponos_core::config::init(ponos_core::config::Settings {
        music_dir: PathBuf::from(&config.music_dir),
        data_dir: data.clone(),
        downloads_dir: PathBuf::from(&config.downloads_dir),
        frontend_dir: web.clone().unwrap_or_else(|| data.join("web")),
        scan_on_startup: config.scan_on_startup,
        musicbrainz_enabled: config.musicbrainz_enabled,
        serve_frontend: web.is_some(),
        slskd_url: slskd.url,
        slskd_api_key: slskd.api_key,
        ffmpeg: config::bundled("ffmpeg"),
        yt_dlp: config::bundled("yt-dlp"),
        lan_open: config.lan_open,
    });
    if config.lan_access {
        ponos_server::spawn_responder(config.port);
        ponos_server::spawn_background();
    }
    let slskd_port = config.slskd_port;
    let (ready_tx, ready_rx) = std::sync::mpsc::channel::<Option<String>>();
    std::thread::Builder::new()
        .name("server".into())
        .spawn(move || {
            if let Err(error) = ponos_server::start_core() {
                let _ = ready_tx.send(Some(format!("{error:#}")));
                return;
            }
            ponos_core::sources::slskd::spawn(config::bundled("slskd"), data, slskd_port);
            let runtime = match tokio::runtime::Builder::new_multi_thread().worker_threads(4).enable_all().build() {
                Ok(runtime) => runtime,
                Err(error) => {
                    let _ = ready_tx.send(Some(error.to_string()));
                    return;
                }
            };
            runtime.block_on(async move {
                if let Err(error) = listener.set_nonblocking(true) {
                    let _ = ready_tx.send(Some(error.to_string()));
                    return;
                }
                let listener = match tokio::net::TcpListener::from_std(listener) {
                    Ok(listener) => listener,
                    Err(error) => {
                        let _ = ready_tx.send(Some(error.to_string()));
                        return;
                    }
                };
                let _ = ready_tx.send(None);
                if let Err(error) = axum::serve(listener, ponos_server::router().into_make_service_with_connect_info::<SocketAddr>()).await {
                    log::error!("server: {error}");
                }
            });
        })
        .expect("server thread");
    let notice = match ready_rx.recv_timeout(Duration::from_secs(30)) {
        Ok(None) => None,
        Ok(Some(error)) => Some(crate::i18n::tf("Сервер не запустился: {}", &[&error])),
        Err(_) => Some(crate::i18n::t("Сервер запускается слишком долго").to_string()),
    };
    Backend { base: local, embedded: true, notice }
}

pub fn set_autostart(enabled: bool) -> std::io::Result<()> {
    let executable = std::env::current_exe()?;
    platform_autostart(enabled, &executable)
}

pub fn autostart_enabled() -> bool {
    platform_autostart_enabled()
}

#[cfg(target_os = "linux")]
fn autostart_file() -> PathBuf {
    dirs::config_dir().unwrap_or_else(|| PathBuf::from(".")).join("autostart").join("ponos.desktop")
}

#[cfg(target_os = "linux")]
fn systemd_unit() -> PathBuf {
    dirs::config_dir().unwrap_or_else(|| PathBuf::from(".")).join("systemd").join("user").join("ponos.service")
}

#[cfg(target_os = "linux")]
fn systemctl(arguments: &[&str]) -> bool {
    std::process::Command::new("systemctl")
        .arg("--user")
        .args(arguments)
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status()
        .map(|status| status.success())
        .unwrap_or(false)
}

#[cfg(target_os = "linux")]
fn remove_if_present(path: &std::path::Path) -> std::io::Result<()> {
    match std::fs::remove_file(path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => Err(error),
        _ => Ok(()),
    }
}

#[cfg(target_os = "linux")]
fn platform_autostart(enabled: bool, executable: &std::path::Path) -> std::io::Result<()> {
    let file = autostart_file();
    let unit = systemd_unit();
    if !enabled {
        if unit.exists() {
            systemctl(&["disable", "ponos.service"]);
            remove_if_present(&unit)?;
            systemctl(&["daemon-reload"]);
        }
        return remove_if_present(&file);
    }
    if systemctl(&["is-active", "graphical-session.target"]) {
        if let Some(parent) = unit.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let service = format!(
            "[Unit]\nDescription=ponos music\nPartOf=graphical-session.target\nAfter=graphical-session.target\n\n[Service]\nExecStart=\"{}\" --hidden\nRestart=on-failure\nRestartSec=5\n\n[Install]\nWantedBy=graphical-session.target\n",
            executable.display()
        );
        std::fs::write(&unit, service)?;
        systemctl(&["daemon-reload"]);
        if !systemctl(&["enable", "ponos.service"]) {
            return Err(std::io::Error::other("systemctl --user enable ponos.service failed"));
        }
        return remove_if_present(&file);
    }
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let entry = format!(
        "[Desktop Entry]\nType=Application\nName=ponos\nComment=ponos music\nExec=\"{}\" --hidden\nIcon=ponos\nTerminal=false\nX-GNOME-Autostart-enabled=true\n",
        executable.display()
    );
    std::fs::write(file, entry)
}

#[cfg(target_os = "linux")]
fn platform_autostart_enabled() -> bool {
    autostart_file().exists() || (systemd_unit().exists() && systemctl(&["is-enabled", "ponos.service"]))
}

#[cfg(windows)]
fn platform_autostart(enabled: bool, executable: &std::path::Path) -> std::io::Result<()> {
    let key = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
    let mut command = std::process::Command::new("reg");
    if enabled {
        let target = format!("\"{}\" --hidden", executable.display());
        command.args(["add", key, "/v", "ponos", "/t", "REG_SZ", "/d", &target, "/f"]);
    } else {
        command.args(["delete", key, "/v", "ponos", "/f"]);
    }
    ponos_core::process::hide_window(&mut command);
    let status = command.status()?;
    if status.success() || !enabled {
        return Ok(());
    }
    Err(std::io::Error::other("reg add failed"))
}

#[cfg(windows)]
fn platform_autostart_enabled() -> bool {
    let mut command = std::process::Command::new("reg");
    command.args(["query", r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run", "/v", "ponos"]);
    ponos_core::process::hide_window(&mut command);
    command.output().map(|output| output.status.success()).unwrap_or(false)
}

#[cfg(not(any(target_os = "linux", windows)))]
fn platform_autostart(_enabled: bool, _executable: &std::path::Path) -> std::io::Result<()> {
    Err(std::io::Error::other("unsupported"))
}

#[cfg(not(any(target_os = "linux", windows)))]
fn platform_autostart_enabled() -> bool {
    false
}

pub fn restart() -> ! {
    ponos_core::sources::slskd::stop();
    if let Ok(executable) = std::env::current_exe() {
        let _ = std::process::Command::new(executable).arg("--restarted").spawn();
    }
    std::process::exit(0);
}

pub fn icon_rgba(size: u32) -> (Vec<u8>, u32, u32) {
    let image = image::load_from_memory(include_bytes!("../assets/icon-512.png")).expect("icon");
    let resized = image.resize_exact(size, size, image::imageops::FilterType::Lanczos3).to_rgba8();
    let (width, height) = resized.dimensions();
    (resized.into_raw(), width, height)
}
