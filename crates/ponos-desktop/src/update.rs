use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use parking_lot::Mutex;
use serde::Deserialize;

use crate::i18n::{t, tf};
use crate::shell::Signals;

pub const CURRENT: &str = env!("CARGO_PKG_VERSION");
pub const RELEASES_PAGE: &str = "https://github.com/cheesefucker/ponos-music/releases";
const RELEASES_API: &str = "https://api.github.com/repos/cheesefucker/ponos-music/releases?per_page=20";
const FIRST_CHECK_DELAY: Duration = Duration::from_secs(8);
const CHECK_INTERVAL: Duration = Duration::from_secs(6 * 60 * 60);

#[derive(Clone, Debug)]
pub struct Release {
    pub version: String,
    pub page: String,
    pub asset: Asset,
}

#[derive(Clone, Debug, Deserialize)]
pub struct Asset {
    pub name: String,
    pub browser_download_url: String,
    #[serde(default)]
    pub size: u64,
}

#[derive(Deserialize)]
struct GhRelease {
    tag_name: String,
    #[serde(default)]
    html_url: String,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    #[serde(default)]
    assets: Vec<Asset>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Phase {
    Idle,
    Checking,
    Downloading(f32),
    Installing,
    Failed(String),
}

#[derive(Clone, Debug, PartialEq)]
pub enum Method {
    WindowsInstaller,
    LinuxArchive { prefix: PathBuf, service: bool },
    Manual,
}

#[derive(Clone)]
pub struct Snapshot {
    pub available: Option<Release>,
    pub phase: Phase,
    pub checked_at: Option<f64>,
}

struct State {
    available: Option<Release>,
    phase: Phase,
    checked_at: Option<f64>,
    auto: bool,
    started: bool,
    ctx: Option<egui::Context>,
    signals: Option<Signals>,
}

static STATE: LazyLock<Mutex<State>> =
    LazyLock::new(|| Mutex::new(State { available: None, phase: Phase::Idle, checked_at: None, auto: true, started: false, ctx: None, signals: None }));

pub fn start(signals: Signals, auto: bool) {
    {
        let mut state = STATE.lock();
        state.auto = auto;
        state.signals = Some(signals);
        if state.started {
            return;
        }
        state.started = true;
    }
    std::thread::Builder::new()
        .name("updates".into())
        .spawn(|| {
            std::thread::sleep(FIRST_CHECK_DELAY);
            loop {
                if STATE.lock().auto {
                    check();
                }
                std::thread::sleep(CHECK_INTERVAL);
            }
        })
        .ok();
}

pub fn attach(ctx: &egui::Context) {
    STATE.lock().ctx = Some(ctx.clone());
}

pub fn set_auto(auto: bool) {
    STATE.lock().auto = auto;
}

pub fn snapshot() -> Snapshot {
    let state = STATE.lock();
    Snapshot { available: state.available.clone(), phase: state.phase.clone(), checked_at: state.checked_at }
}

pub fn check_now() {
    std::thread::spawn(check);
}

fn set_phase(phase: Phase) {
    let ctx = {
        let mut state = STATE.lock();
        state.phase = phase;
        state.ctx.clone()
    };
    if let Some(ctx) = ctx {
        ctx.request_repaint();
    }
}

fn asset_matches(name: &str) -> bool {
    if cfg!(windows) {
        name.starts_with("ponos-setup-") && name.ends_with(".exe")
    } else if cfg!(target_os = "linux") {
        name.ends_with("-linux-x86_64.tar.gz")
    } else {
        false
    }
}

fn check() {
    {
        let state = STATE.lock();
        if matches!(state.phase, Phase::Downloading(_) | Phase::Installing | Phase::Checking) {
            return;
        }
    }
    set_phase(Phase::Checking);
    match latest() {
        Ok(found) => {
            {
                let mut state = STATE.lock();
                state.available = found.filter(|release| compare_versions(&release.version, CURRENT).is_gt());
                state.checked_at = Some(SystemTime::now().duration_since(UNIX_EPOCH).map(|elapsed| elapsed.as_secs_f64()).unwrap_or(0.0));
            }
            set_phase(Phase::Idle);
        }
        Err(error) => {
            log::warn!("update check: {error:#}");
            set_phase(Phase::Failed(tf("Не удалось проверить обновления: {}", &[&error])));
        }
    }
}

fn latest() -> anyhow::Result<Option<Release>> {
    let releases: Vec<GhRelease> = ponos_core::http::client()
        .get(RELEASES_API)
        .header("Accept", "application/vnd.github+json")
        .send()?
        .error_for_status()?
        .json()?;
    let mut best: Option<Release> = None;
    for release in releases {
        if release.draft || release.prerelease || !release.tag_name.starts_with('v') {
            continue;
        }
        let Some(asset) = release.assets.into_iter().find(|asset| asset_matches(&asset.name)) else {
            continue;
        };
        let version = release.tag_name.trim_start_matches('v').to_string();
        if best.as_ref().is_none_or(|current| compare_versions(&version, &current.version).is_gt()) {
            let page = if release.html_url.is_empty() { RELEASES_PAGE.to_string() } else { release.html_url };
            best = Some(Release { version, page, asset });
        }
    }
    Ok(best)
}

pub fn compare_versions(left: &str, right: &str) -> std::cmp::Ordering {
    let parse = |text: &str| -> (Vec<u64>, bool) {
        let text = text.trim_start_matches('v');
        let (core, suffix) = match text.split_once('-') {
            Some((core, _)) => (core, true),
            None => (text, false),
        };
        (core.split('.').map(|part| part.parse().unwrap_or(0)).collect(), suffix)
    };
    let (left_parts, left_suffix) = parse(left);
    let (right_parts, right_suffix) = parse(right);
    for index in 0..left_parts.len().max(right_parts.len()) {
        let ordering = left_parts.get(index).copied().unwrap_or(0).cmp(&right_parts.get(index).copied().unwrap_or(0));
        if ordering.is_ne() {
            return ordering;
        }
    }
    right_suffix.cmp(&left_suffix)
}

pub fn method() -> Method {
    if cfg!(windows) {
        return Method::WindowsInstaller;
    }
    if !cfg!(target_os = "linux") {
        return Method::Manual;
    }
    let Some(executable) = std::env::current_exe().ok().and_then(|path| path.canonicalize().ok()) else {
        return Method::Manual;
    };
    let home = dirs::home_dir().unwrap_or_default();
    let in_build_tree = executable.components().any(|part| part.as_os_str() == "target");
    let bin = executable.parent();
    let in_bin = bin.and_then(Path::file_name).is_some_and(|name| name == "bin");
    match bin.and_then(Path::parent) {
        Some(prefix) if executable.starts_with(&home) && in_bin && !in_build_tree => {
            Method::LinuxArchive { prefix: prefix.to_path_buf(), service: under_systemd_service() }
        }
        _ => Method::Manual,
    }
}

fn under_systemd_service() -> bool {
    std::fs::read_to_string("/proc/self/cgroup").is_ok_and(|text| text.lines().any(|line| line.ends_with("/ponos.service")))
}

pub fn open_page() {
    let page = STATE.lock().available.as_ref().map(|release| release.page.clone()).unwrap_or_else(|| RELEASES_PAGE.to_string());
    let program = if cfg!(windows) { "explorer" } else { "xdg-open" };
    if let Err(error) = ponos_core::process::command(program).arg(&page).spawn() {
        log::warn!("open {page}: {error}");
    }
}

pub fn install() {
    let release = {
        let state = STATE.lock();
        if matches!(state.phase, Phase::Downloading(_) | Phase::Installing) {
            return;
        }
        state.available.clone()
    };
    let Some(release) = release else {
        return;
    };
    std::thread::spawn(move || {
        if let Err(error) = run_install(&release) {
            log::error!("update: {error:#}");
            set_phase(Phase::Failed(tf("Не удалось установить обновление: {}", &[&error])));
        }
    });
}

fn run_install(release: &Release) -> anyhow::Result<()> {
    let method = method();
    if method == Method::Manual {
        open_page();
        return Ok(());
    }
    let folder = std::env::temp_dir().join(format!("ponos-update-{}", release.version));
    std::fs::create_dir_all(&folder)?;
    let file = folder.join(&release.asset.name);
    let complete = std::fs::metadata(&file).is_ok_and(|meta| release.asset.size > 0 && meta.len() == release.asset.size);
    if !complete {
        download(&release.asset, &file)?;
    }
    set_phase(Phase::Installing);
    match method {
        Method::WindowsInstaller => launch_windows_installer(&file),
        Method::LinuxArchive { prefix, service } => launch_linux_install(&folder, &file, &prefix, service),
        Method::Manual => Ok(()),
    }
}

fn download(asset: &Asset, target: &Path) -> anyhow::Result<()> {
    set_phase(Phase::Downloading(0.0));
    let client = reqwest::blocking::Client::builder().user_agent(ponos_core::http::USER_AGENT).connect_timeout(Duration::from_secs(20)).timeout(None).build()?;
    let mut response = client.get(&asset.browser_download_url).send()?.error_for_status()?;
    let total = response.content_length().unwrap_or(asset.size);
    let partial = target.with_extension("part");
    let mut output = std::fs::File::create(&partial)?;
    let mut buffer = vec![0u8; 256 * 1024];
    let mut written: u64 = 0;
    let mut shown: u64 = 0;
    loop {
        let read = response.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        output.write_all(&buffer[..read])?;
        written += read as u64;
        if total > 0 && written - shown > total / 200 {
            shown = written;
            set_phase(Phase::Downloading(written as f32 / total as f32));
        }
    }
    output.flush()?;
    drop(output);
    if total > 0 && written != total {
        let _ = std::fs::remove_file(&partial);
        anyhow::bail!(t("загрузка прервалась"));
    }
    std::fs::rename(&partial, target)?;
    Ok(())
}

#[cfg(windows)]
fn quit_app() {
    let signals = STATE.lock().signals.clone();
    if let Some(signals) = signals {
        signals.send(crate::shell::Signal::Quit);
    }
}

#[cfg(windows)]
fn launch_windows_installer(installer: &Path) -> anyhow::Result<()> {
    use std::os::windows::process::CommandExt;
    const DETACHED_PROCESS: u32 = 0x0000_0008;
    const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
    std::process::Command::new(installer).arg("/S").creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP).spawn()?;
    quit_app();
    Ok(())
}

#[cfg(not(windows))]
fn launch_windows_installer(_installer: &Path) -> anyhow::Result<()> {
    anyhow::bail!("not windows")
}

#[cfg(unix)]
fn shell_quote(path: &Path) -> String {
    format!("'{}'", path.to_string_lossy().replace('\'', r"'\''"))
}

#[cfg(unix)]
fn launch_linux_install(folder: &Path, archive: &Path, prefix: &Path, service: bool) -> anyhow::Result<()> {
    use std::os::unix::process::CommandExt;
    let unpacked = folder.join("unpacked");
    let _ = std::fs::remove_dir_all(&unpacked);
    std::fs::create_dir_all(&unpacked)?;
    let status = std::process::Command::new("tar").arg("-xzf").arg(archive).arg("-C").arg(&unpacked).status()?;
    if !status.success() {
        anyhow::bail!("tar: {status}");
    }
    let installer = std::fs::read_dir(&unpacked)?
        .filter_map(Result::ok)
        .map(|entry| entry.path().join("install.sh"))
        .find(|path| path.is_file())
        .ok_or_else(|| anyhow::anyhow!("install.sh not found in the archive"))?;
    let binary = prefix.join("bin").join("ponos");
    let restart = if service {
        format!("systemctl --user restart ponos.service\nsleep 3\n{} --show >/dev/null 2>&1\n", shell_quote(&binary))
    } else {
        format!("nohup {} >/dev/null 2>&1 &\n", shell_quote(&binary))
    };
    let script = folder.join("update.sh");
    std::fs::write(
        &script,
        format!(
            "#!/bin/sh\n{} --prefix={} >{} 2>&1\n{}",
            shell_quote(&installer),
            shell_quote(prefix),
            shell_quote(&folder.join("install.log")),
            restart
        ),
    )?;
    let systemd_run = service && ponos_core::process::command("systemd-run").arg("--version").output().is_ok_and(|output| output.status.success());
    let mut command = if systemd_run {
        let mut command = std::process::Command::new("systemd-run");
        command.args(["--user", "--collect", "--quiet"]).arg(format!("--unit=ponos-update-{}", std::process::id())).arg("/bin/sh").arg(&script);
        command
    } else {
        let mut command = std::process::Command::new("/bin/sh");
        command.arg(&script).process_group(0);
        command
    };
    command.stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null()).spawn()?;
    Ok(())
}

#[cfg(not(unix))]
fn launch_linux_install(_folder: &Path, _archive: &Path, _prefix: &Path, _service: bool) -> anyhow::Result<()> {
    anyhow::bail!("not linux")
}

#[cfg(test)]
mod tests {
    use super::compare_versions;
    use std::cmp::Ordering;

    #[test]
    fn versions_compare_numerically() {
        assert_eq!(compare_versions("0.1.10", "0.1.9"), Ordering::Greater);
        assert_eq!(compare_versions("v0.2.0", "0.1.3"), Ordering::Greater);
        assert_eq!(compare_versions("0.1.3", "0.1.3"), Ordering::Equal);
        assert_eq!(compare_versions("0.2.0-beta.1", "0.2.0"), Ordering::Less);
        assert_eq!(compare_versions("0.1", "0.1.0"), Ordering::Equal);
    }
}
