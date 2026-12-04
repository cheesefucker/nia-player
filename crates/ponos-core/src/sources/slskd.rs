use std::path::{Path, PathBuf};
use std::process::{Child, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use serde_yaml_ng::{Mapping, Value};

pub const DEFAULT_PORT: u16 = 5030;

pub struct Managed {
    pub url: String,
    pub api_key: String,
}

static CHILD: OnceLock<Arc<Mutex<Option<Child>>>> = OnceLock::new();
static STOPPING: AtomicBool = AtomicBool::new(false);

fn key(name: &str) -> Value {
    Value::String(name.to_string())
}

fn section<'a>(map: &'a mut Mapping, name: &str) -> &'a mut Mapping {
    if !map.get(name).is_some_and(Value::is_mapping) {
        map.insert(key(name), Value::Mapping(Mapping::new()));
    }
    map.get_mut(name).and_then(Value::as_mapping_mut).expect("mapping")
}

fn secret() -> String {
    format!("{}{}", uuid::Uuid::new_v4().simple(), uuid::Uuid::new_v4().simple())
}

fn set_default(map: &mut Mapping, name: &str, fallback: impl FnOnce() -> Value) {
    let present = map.get(name).is_some_and(|current| current.as_str().is_none_or(|text| !text.is_empty()));
    if !present {
        map.insert(key(name), fallback());
    }
}

pub fn config_path(data_dir: &Path) -> PathBuf {
    data_dir.join("slskd").join("slskd.yml")
}

pub fn prepare(data_dir: &Path, downloads_dir: &Path, port: u16) -> anyhow::Result<Managed> {
    let path = config_path(data_dir);
    std::fs::create_dir_all(path.parent().expect("slskd dir"))?;
    let raw = std::fs::read_to_string(&path).unwrap_or_default();
    let parsed: Value = if raw.trim().is_empty() { Value::Null } else { serde_yaml_ng::from_str(&raw)? };
    let mut root = match parsed {
        Value::Mapping(map) => map,
        _ => Mapping::new(),
    };
    let before = root.clone();
    root.insert(key("remote_configuration"), Value::Bool(false));
    let complete = downloads_dir.join("soulseek");
    let incomplete = downloads_dir.join("soulseek-incomplete");
    std::fs::create_dir_all(&complete)?;
    std::fs::create_dir_all(&incomplete)?;
    let directories = section(&mut root, "directories");
    directories.insert(key("downloads"), key(&complete.to_string_lossy()));
    directories.insert(key("incomplete"), key(&incomplete.to_string_lossy()));
    let soulseek = section(&mut root, "soulseek");
    set_default(soulseek, "listen_port", || Value::Number(50300.into()));
    let web = section(&mut root, "web");
    web.insert(key("port"), Value::Number(port.into()));
    let authentication = section(web, "authentication");
    set_default(authentication, "username", || key("ponos"));
    set_default(authentication, "password", || key(&secret()));
    let keys = section(authentication, "api_keys");
    let ponos = section(keys, "ponos");
    set_default(ponos, "key", || key(&secret()));
    ponos.insert(key("role"), key("administrator"));
    ponos.insert(key("cidr"), key("127.0.0.1/32,::1/128"));
    let api_key = ponos.get("key").and_then(Value::as_str).unwrap_or_default().to_string();
    if root != before {
        let temporary = path.with_extension("tmp");
        std::fs::write(&temporary, serde_yaml_ng::to_string(&Value::Mapping(root))?)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&temporary, std::fs::Permissions::from_mode(0o600))?;
        }
        std::fs::rename(&temporary, &path)?;
    }
    Ok(Managed { url: format!("http://127.0.0.1:{port}"), api_key })
}

fn answering(port: u16) -> bool {
    std::net::TcpStream::connect_timeout(&std::net::SocketAddr::from(([127, 0, 0, 1], port)), Duration::from_millis(300)).is_ok()
}

fn launch(binary: &str, data_dir: &Path, port: u16) -> std::io::Result<Child> {
    let app_dir = data_dir.join("slskd");
    let output = std::fs::File::create(app_dir.join("slskd.out"))?;
    let errors = output.try_clone()?;
    let mut command = crate::process::command(binary);
    command
        .arg("--app-dir")
        .arg(&app_dir)
        .arg("--config")
        .arg(config_path(data_dir))
        .args(["--http-ip-address", "127.0.0.1", "--http-port", &port.to_string(), "--no-https", "--no-logo", "--no-version-check"])
        .current_dir(&app_dir)
        .stdin(Stdio::null())
        .stdout(output)
        .stderr(errors);
    command.spawn()
}

pub fn spawn(binary: String, data_dir: PathBuf, port: u16) {
    let slot = CHILD.get_or_init(|| Arc::new(Mutex::new(None))).clone();
    std::thread::Builder::new()
        .name("slskd".into())
        .spawn(move || {
            let mut backoff = Duration::from_secs(5);
            while !STOPPING.load(Ordering::SeqCst) {
                let running = slot.lock().map(|mut child| child.as_mut().is_some_and(|child| matches!(child.try_wait(), Ok(None)))).unwrap_or(false);
                if running {
                    std::thread::sleep(Duration::from_secs(2));
                    continue;
                }
                if answering(port) {
                    std::thread::sleep(Duration::from_secs(30));
                    continue;
                }
                let started = Instant::now();
                match launch(&binary, &data_dir, port) {
                    Ok(child) => {
                        log::info!("slskd started (pid {})", child.id());
                        if let Ok(mut current) = slot.lock() {
                            *current = Some(child);
                        }
                    }
                    Err(error) => {
                        log::warn!("slskd not started ({binary}): {error}");
                        std::thread::sleep(Duration::from_secs(300));
                        continue;
                    }
                }
                loop {
                    std::thread::sleep(Duration::from_secs(2));
                    let exited = slot.lock().map(|mut child| child.as_mut().is_none_or(|child| !matches!(child.try_wait(), Ok(None)))).unwrap_or(true);
                    if exited {
                        break;
                    }
                }
                if STOPPING.load(Ordering::SeqCst) {
                    return;
                }
                log::warn!("slskd exited, restarting in {}s", backoff.as_secs());
                std::thread::sleep(backoff);
                backoff = if started.elapsed() > Duration::from_secs(300) { Duration::from_secs(5) } else { (backoff * 2).min(Duration::from_secs(120)) };
            }
        })
        .expect("slskd thread");
}

fn terminate(child: &mut Child) {
    #[cfg(unix)]
    {
        let _ = std::process::Command::new("kill").arg(child.id().to_string()).status();
        let deadline = Instant::now() + Duration::from_secs(5);
        while Instant::now() < deadline {
            if !matches!(child.try_wait(), Ok(None)) {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
    }
    let _ = child.kill();
    let _ = child.wait();
}

pub fn stop() {
    STOPPING.store(true, Ordering::SeqCst);
    let Some(slot) = CHILD.get() else {
        return;
    };
    if let Ok(mut current) = slot.lock()
        && let Some(mut child) = current.take()
    {
        terminate(&mut child);
    }
}
