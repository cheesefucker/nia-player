#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod api;
mod art;
mod config;
mod discovery;
mod i18n;
mod images;
#[cfg(target_os = "linux")]
mod mpris;
mod player;
mod shell;
mod theme;
mod tray;
mod ui;
mod update;
mod vector;

use std::time::{Duration, Instant};

use api::Api;
use config::DesktopConfig;
use player::Player;
use shell::{Signal, Signals};
use ui::{Route, Shared};

fn main() {
    extend_path();
    env_logger::Builder::from_env(
        env_logger::Env::default().default_filter_or("info,lofty=error,zbus=warn,tracing=warn,winit=error,librqbit=warn,librqbit_dht=warn"),
    )
    .init();
    let arguments: Vec<String> = std::env::args().collect();
    if let Some(index) = arguments.iter().position(|argument| argument == "--autostart") {
        let enabled = arguments.get(index + 1).map(String::as_str) != Some("off");
        match shell::set_autostart(enabled) {
            Ok(()) => println!("autostart {}", if enabled { "enabled" } else { "disabled" }),
            Err(error) => {
                eprintln!("autostart: {error}");
                std::process::exit(1);
            }
        }
        return;
    }
    let hidden = arguments.iter().any(|argument| argument == "--hidden");
    let restarted = arguments.iter().any(|argument| argument == "--restarted");
    let command = control_command(&arguments);
    if let Some(command) = &command
        && (shell::send_command(command) || command == "quit")
    {
        return;
    }
    let signals = Signals::default();
    let started = Instant::now();
    loop {
        if shell::listen_control(signals.clone()) {
            break;
        }
        if !restarted && shell::send_command("show") {
            log::info!("ponos is already running");
            return;
        }
        if started.elapsed() > Duration::from_secs(10) {
            log::warn!("control port is busy, continuing without single-instance guard");
            break;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    let (config, existed) = DesktopConfig::load();
    i18n::set_language(&config.language);
    if !existed {
        let _ = config.save();
    }
    let backend = shell::start_backend(&config);
    log::info!("backend {} (embedded: {})", backend.base, backend.embedded);
    let api = Api::new(&backend.base);
    let player = Player::new(api.clone(), config::bundled("ffmpeg"), config::data_dir().join("player.json"));
    update::start(signals.clone(), config.check_updates);
    let tray = tray::spawn(player.clone(), signals.clone(), hidden || config.start_hidden);
    #[cfg(target_os = "linux")]
    mpris::spawn(player.clone(), api.clone(), signals.clone());
    let mut visible = !(hidden || config.start_hidden) || !tray;
    let mut shared = Shared {
        running: config.clone(),
        config,
        api,
        player: player.clone(),
        signals: signals.clone(),
        embedded: backend.embedded,
        notice: backend.notice,
        tray,
        quit: false,
        route: Route::Home,
        show_queue: false,
        size: egui::Vec2::ZERO,
    };
    shared.show_queue = shared.config.show_queue;
    if let Some(command) = command
        && let Some(route) = command.strip_prefix("open ").and_then(ui::parse_route)
    {
        shared.route = route;
    }
    loop {
        if visible {
            if let Err(error) = ui::run_window(&mut shared) {
                log::error!("window: {error}");
                break;
            }
            signals.attach(None);
            if shared.quit || !shared.tray || !shared.config.close_to_tray {
                break;
            }
        }
        while signals.try_take().is_some() {}
        loop {
            match signals.wait() {
                Signal::Quit => {
                    player.shutdown();
                    ponos_core::sources::slskd::stop();
                    std::process::exit(0);
                }
                Signal::Toggle => player.toggle(),
                Signal::Next => player.next(),
                Signal::Previous => player.previous(),
                Signal::Open(route) => {
                    if let Some(route) = ui::parse_route(&route) {
                        shared.route = route;
                    }
                    break;
                }
                Signal::Play(_) | Signal::Show => break,
            }
        }
        visible = true;
    }
    player.shutdown();
    ponos_core::sources::slskd::stop();
    std::process::exit(0);
}

fn extend_path() {
    let Some(directory) = std::env::current_exe().ok().and_then(|executable| executable.parent().map(|parent| parent.to_path_buf())) else {
        return;
    };
    let mut paths = vec![directory.join("bin"), directory.join("..").join("lib").join("ponos"), directory];
    if let Some(current) = std::env::var_os("PATH") {
        paths.extend(std::env::split_paths(&current));
    }
    if let Ok(joined) = std::env::join_paths(paths) {
        unsafe {
            std::env::set_var("PATH", joined);
        }
    }
}

fn control_command(arguments: &[String]) -> Option<String> {
    let value = |index: usize| arguments.get(index + 1).cloned().unwrap_or_default();
    for (index, argument) in arguments.iter().enumerate().skip(1) {
        let command = match argument.as_str() {
            "--toggle" => "toggle".to_string(),
            "--next" => "next".to_string(),
            "--previous" => "previous".to_string(),
            "--quit" => "quit".to_string(),
            "--show" => "show".to_string(),
            "--open" => format!("open {}", value(index)),
            "--play" => format!("play {}", value(index)),
            _ => continue,
        };
        return Some(command);
    }
    None
}
