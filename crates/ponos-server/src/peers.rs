use std::net::UdpSocket;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use parking_lot::RwLock;
use serde_json::{Map, Value, json};

use crate::discovery::{DISCOVERY_PORT, MAGIC};
use crate::error::{ApiResult, json};

const PEER_TIMEOUT_SECS: u64 = 60;

#[derive(Clone)]
pub struct Peer {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub last_seen: u64,
    pub manifest: Option<Arc<Value>>,
    pub track_count: u64,
    pub last_error: Option<String>,
}

pub struct PeerState {
    peers: Vec<Peer>,
    last_scan: u64,
}

static STATE: OnceLock<RwLock<PeerState>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);
static REFRESH: AtomicU64 = AtomicU64::new(0);

pub fn routes() -> axum::Router {
    axum::Router::new()
        .route("/api/peers", axum::routing::get(list_peers))
        .route("/api/peers/refresh", axum::routing::post(trigger_refresh))
}

async fn list_peers() -> ApiResult {
    json(|| Ok(json!({
        "own_id": ponos_core::config::device_id(),
        "peers": snapshot()
    })))
    .await
}

async fn trigger_refresh() -> ApiResult {
    REFRESH.store(1, Ordering::SeqCst);
    json(|| Ok(json!({"queued": true})))
    .await
}

fn own_device_id() -> String {
    ponos_core::config::device_id()
}

fn hostname() -> String {
    hostname::get().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
}

fn state() -> &'static RwLock<PeerState> {
    STATE.get_or_init(|| RwLock::new(PeerState {
        peers: Vec::new(),
        last_scan: 0,
    }))
}

fn snapshot() -> Vec<Value> {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let peers = state().read().peers.clone();
    peers
        .into_iter()
        .filter(|peer| now.saturating_sub(peer.last_seen) <= PEER_TIMEOUT_SECS)
        .map(|peer| {
            let mut map = Map::new();
            map.insert("id".into(), json!(peer.id));
            map.insert("name".into(), json!(peer.name));
            map.insert("base_url".into(), json!(peer.base_url));
            map.insert("track_count".into(), json!(peer.track_count));
            map.insert("last_seen".into(), json!(peer.last_seen));
            map.insert("last_error".into(), json!(peer.last_error));
            Value::Object(map)
        })
        .collect()
}

pub fn online_peers() -> Vec<Peer> {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut peers: Vec<Peer> = state()
        .read()
        .peers
        .iter()
        .filter(|peer| now.saturating_sub(peer.last_seen) <= PEER_TIMEOUT_SECS)
        .cloned()
        .collect();
    peers.sort_by(|left, right| left.id.cmp(&right.id));
    peers
}

fn upsert(peer: Peer) {
    let mut guard = state().write();
    if let Some(existing) = guard.peers.iter_mut().find(|item| item.id == peer.id) {
        *existing = peer;
    } else {
        guard.peers.push(peer);
    }
}

fn scan_discovery() -> Vec<Value> {
    let socket = match UdpSocket::bind("0.0.0.0:0") {
        Ok(socket) => socket,
        Err(error) => {
            log::warn!("peers: discovery scan bind failed: {error}");
            return Vec::new();
        }
    };
    let _ = socket.set_broadcast(true);
    let _ = socket.set_read_timeout(Some(Duration::from_millis(500)));
    let targets = [format!("255.255.255.255:{DISCOVERY_PORT}")];
    for target in targets {
        if let Err(error) = socket.send_to(MAGIC, target.as_str()) {
            log::warn!("peers: discovery send failed to {target}: {error}");
        }
    }
    let deadline = Instant::now() + Duration::from_millis(2000);
    let mut buffer = [0u8; 256];
    let mut answers: Vec<Value> = Vec::new();
    loop {
        if Instant::now() >= deadline {
            break;
        }
        match socket.recv_from(&mut buffer) {
            Ok((size, peer)) => {
                if &buffer[..size] == MAGIC {
                    continue;
                }
                let text = String::from_utf8_lossy(&buffer[..size]).to_string();
                match serde_json::from_str::<Value>(&text) {
                    Ok(value) => {
                        let Some(port) = value.get("port").and_then(Value::as_u64) else {
                            continue;
                        };
                        let id = value.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                        let name = value.get("name").and_then(Value::as_str).unwrap_or("").to_string();
                        let base_url = format!("http://{}:{}", peer.ip(), port);
                        if id == own_device_id() {
                            continue;
                        }
                        answers.push(json!({
                            "id": id,
                            "name": name,
                            "base_url": base_url,
                        }));
                    }
                    Err(_) => {}
                }
            }
            Err(error) => {
                if error.kind() == std::io::ErrorKind::WouldBlock || error.kind() == std::io::ErrorKind::TimedOut {
                    continue;
                }
                log::warn!("peers: discovery recv failed: {error}");
                break;
            }
        }
    }
    answers
}

fn fetch_manifest(base_url: &str) -> Result<Value, String> {
    let url = format!("{base_url}/api/sync/manifest");
    let client = reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(10))
        .build()
        .map_err(|error| error.to_string())?;
    let response = client.get(&url).send().map_err(|error| error.to_string())?;
    if !response.status().is_success() {
        return Err(format!("manifest status {}", response.status()));
    }
    response.json().map_err(|error| error.to_string())
}

fn refresh_peers() {
    let answers = scan_discovery();
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    for answer in &answers {
        let Some(id) = answer.get("id").and_then(Value::as_str).map(str::to_string) else {
            continue;
        };
        let name = answer.get("name").and_then(Value::as_str).unwrap_or("").to_string();
        let base_url = answer.get("base_url").and_then(Value::as_str).unwrap_or("").to_string();
        if id.is_empty() || base_url.is_empty() {
            continue;
        }
        let manifest = fetch_manifest(&base_url).ok().map(Arc::new);
        let track_count = manifest
            .as_ref()
            .and_then(|value| value.get("tracks"))
            .and_then(Value::as_array)
            .map(|tracks| tracks.len() as u64)
            .unwrap_or(0);
        let last_error = if manifest.is_none() { Some(format!("manifest unavailable for {base_url}")) } else { None };
        upsert(Peer {
            id,
            name: if name.is_empty() { hostname() } else { name },
            base_url,
            last_seen: now,
            manifest,
            track_count,
            last_error,
        });
    }
    let mut guard = state().write();
    guard.last_scan = now;
    let timeout = now.saturating_sub(PEER_TIMEOUT_SECS);
    guard.peers.retain(|peer| peer.last_seen >= timeout);
    if !answers.is_empty() {
        log::info!("peers: refreshed {} peers", answers.len());
    }
}

pub fn spawn_background() {
    if STARTED.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::Builder::new()
        .name("peers".into())
        .spawn(move || {
            refresh_peers();
            loop {
                if REFRESH.swap(0, Ordering::SeqCst) == 1 {
                    refresh_peers();
                    continue;
                }
                std::thread::sleep(Duration::from_secs(30));
                refresh_peers();
            }
        })
        .expect("peers thread");
}