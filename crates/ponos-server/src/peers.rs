use std::net::UdpSocket;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use parking_lot::RwLock;
use serde_json::{Value, json};

use crate::discovery::{DISCOVERY_PORT, MAGIC};
use crate::error::{ApiResult, json};
use crate::pairing::{self, AUTH_HEADER, PairedDevice, PeerError, now};
use crate::peer_sync;

const PEER_TIMEOUT_SECS: u64 = 75;
const MANIFEST_TTL_SECS: u64 = 120;
const SCAN_INTERVAL_SECS: u64 = 30;

#[derive(Clone)]
pub struct Peer {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub last_seen: u64,
    pub manifest: Option<Arc<Value>>,
    pub manifest_at: u64,
    pub track_count: u64,
    pub album_count: u64,
    pub last_error: Option<String>,
    pub permissions: Vec<String>,
}

impl Peer {
    pub fn can(&self, permission: &str) -> bool {
        self.permissions.iter().any(|item| item == permission)
    }

    pub fn token(&self) -> String {
        pairing::token_for(&self.id).unwrap_or_default()
    }
}

#[derive(Clone)]
struct Nearby {
    id: String,
    name: String,
    base_url: String,
    last_seen: u64,
}

struct PeerState {
    peers: Vec<Peer>,
    nearby: Vec<Nearby>,
    last_scan: u64,
    scanning: bool,
}

static STATE: OnceLock<RwLock<PeerState>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);
static REFRESH: AtomicU64 = AtomicU64::new(0);

pub fn routes() -> axum::Router {
    axum::Router::new()
        .route("/api/peers", axum::routing::get(list_peers))
        .route("/api/peers/refresh", axum::routing::post(trigger_refresh))
        .route("/api/peers/{id}/albums", axum::routing::get(peer_albums))
}

async fn list_peers() -> ApiResult {
    json(|| {
        let guard = state().read();
        let current = now();
        let nearby: Vec<Value> = guard
            .nearby
            .iter()
            .filter(|item| current.saturating_sub(item.last_seen) <= PEER_TIMEOUT_SECS && !pairing::is_paired(&item.id))
            .map(|item| json!({"id": item.id, "name": item.name, "base_url": item.base_url, "pairable": !item.id.starts_with("http")}))
            .collect();
        let online = guard.peers.clone();
        let scanning = guard.scanning;
        let last_scan = guard.last_scan;
        drop(guard);
        let mut devices: Vec<Value> = pairing::devices().iter().map(|device| device_json(device, &online, current)).collect();
        devices.sort_by_key(|item| (!item["online"].as_bool().unwrap_or(false), item["name"].as_str().unwrap_or("").to_lowercase()));
        Ok(json!({
            "own_id": ponos_core::config::device_id(),
            "own_name": pairing::own_name(),
            "running": STARTED.load(Ordering::SeqCst),
            "scanning": scanning,
            "last_scan": last_scan,
            "lan_open": ponos_core::config::settings().lan_open,
            "devices": devices,
            "nearby": nearby,
        }))
    })
    .await
}

fn device_json(device: &PairedDevice, online: &[Peer], current: u64) -> Value {
    let peer = online.iter().find(|peer| peer.id == device.id && current.saturating_sub(peer.last_seen) <= PEER_TIMEOUT_SECS);
    let mut value = device.public_json();
    let map = value.as_object_mut().expect("object");
    map.insert("online".into(), json!(peer.is_some()));
    map.insert("library".into(), json!(peer.is_some_and(|peer| peer.manifest.is_some())));
    map.insert("reachable".into(), json!(peer.is_some()));
    map.insert("base_url".into(), json!(peer.map(|peer| peer.base_url.clone()).unwrap_or_else(|| device.url.clone())));
    map.insert("track_count".into(), json!(peer.map(|peer| peer.track_count).unwrap_or(0)));
    map.insert("album_count".into(), json!(peer.map(|peer| peer.album_count).unwrap_or(0)));
    map.insert("last_error".into(), json!(peer.and_then(|peer| peer.last_error.clone())));
    map.insert("sync".into(), json!(peer_sync::is_enabled(&device.id)));
    map.insert("sync_state".into(), json!(peer_sync::state_of(&device.id)));
    value
}

async fn peer_albums(axum::extract::Path(id): axum::extract::Path<String>) -> ApiResult {
    json(move || {
        let peer = find(&id).ok_or_else(|| crate::error::ApiError::not_found("peer is offline"))?;
        Ok(crate::aggregate::peer_albums(&peer))
    })
    .await
}

async fn trigger_refresh() -> ApiResult {
    request_refresh();
    json(|| Ok(json!({"queued": true}))).await
}

pub fn request_refresh() {
    REFRESH.store(1, Ordering::SeqCst);
}

fn own_device_id() -> String {
    ponos_core::config::device_id()
}

fn state() -> &'static RwLock<PeerState> {
    STATE.get_or_init(|| RwLock::new(PeerState { peers: Vec::new(), nearby: Vec::new(), last_scan: 0, scanning: false }))
}

pub fn online_peers() -> Vec<Peer> {
    let current = now();
    let mut peers: Vec<Peer> = state()
        .read()
        .peers
        .iter()
        .filter(|peer| current.saturating_sub(peer.last_seen) <= PEER_TIMEOUT_SECS && peer.manifest.is_some() && pairing::is_paired(&peer.id))
        .cloned()
        .collect();
    peers.sort_by(|left, right| left.id.cmp(&right.id));
    peers
}

pub fn listenable_peers() -> Vec<Peer> {
    online_peers().into_iter().filter(|peer| peer.can("listen")).collect()
}

pub fn find(id: &str) -> Option<Peer> {
    online_peers().into_iter().find(|peer| peer.id == id)
}

fn known(id: &str) -> Option<Peer> {
    state().read().peers.iter().find(|peer| peer.id == id).cloned()
}

fn upsert(peer: Peer) {
    let mut guard = state().write();
    if let Some(existing) = guard.peers.iter_mut().find(|item| item.id == peer.id) {
        *existing = peer;
    } else {
        guard.peers.push(peer);
    }
}

struct Answer {
    id: String,
    name: String,
    base_url: String,
}

fn scan_discovery() -> Vec<Answer> {
    let socket = match UdpSocket::bind("0.0.0.0:0") {
        Ok(socket) => socket,
        Err(error) => {
            log::warn!("peers: discovery scan bind failed: {error}");
            return Vec::new();
        }
    };
    let _ = socket.set_broadcast(true);
    let _ = socket.set_read_timeout(Some(Duration::from_millis(500)));
    let target = format!("255.255.255.255:{DISCOVERY_PORT}");
    if let Err(error) = socket.send_to(MAGIC, target.as_str()) {
        log::warn!("peers: discovery send failed to {target}: {error}");
    }
    let deadline = Instant::now() + Duration::from_millis(2000);
    let mut buffer = [0u8; 512];
    let mut answers: Vec<Answer> = Vec::new();
    let own = own_device_id();
    while Instant::now() < deadline {
        let (size, sender) = match socket.recv_from(&mut buffer) {
            Ok(received) => received,
            Err(error) => {
                if error.kind() == std::io::ErrorKind::WouldBlock || error.kind() == std::io::ErrorKind::TimedOut {
                    continue;
                }
                log::warn!("peers: discovery recv failed: {error}");
                break;
            }
        };
        if let Some(answer) = parse_answer(&buffer[..size], sender, &own) {
            if !answers.iter().any(|item| item.base_url == answer.base_url) {
                answers.push(answer);
            }
        }
    }
    answers
}

fn parse_answer(data: &[u8], sender: std::net::SocketAddr, own: &str) -> Option<Answer> {
    if data == MAGIC {
        return None;
    }
    let value: Value = serde_json::from_slice(data).ok()?;
    let port = value.get("port").and_then(Value::as_u64)?;
    let id = value.get("id").and_then(Value::as_str).unwrap_or("").to_string();
    if id == own {
        return None;
    }
    let base_url = format!("http://{}:{}", sender.ip(), port);
    let name = value.get("name").and_then(Value::as_str).unwrap_or("").to_string();
    Some(Answer { id: if id.is_empty() { base_url.clone() } else { id }, name: if name.is_empty() { base_url.clone() } else { name }, base_url })
}

pub fn http_client(timeout: Duration) -> reqwest::blocking::Client {
    reqwest::blocking::Client::builder()
        .connect_timeout(Duration::from_secs(4))
        .timeout(timeout)
        .build()
        .unwrap_or_else(|_| reqwest::blocking::Client::new())
}

pub fn authorized(builder: reqwest::blocking::RequestBuilder, peer_id: &str) -> reqwest::blocking::RequestBuilder {
    match pairing::token_for(peer_id) {
        Some(token) => builder.header(AUTH_HEADER, token),
        None => builder,
    }
}

pub fn fetch_manifest(base_url: &str, peer_id: &str) -> Result<Value, String> {
    load_manifest(base_url, peer_id).map_err(PeerError::message)
}

fn load_manifest(base_url: &str, peer_id: &str) -> Result<Value, PeerError> {
    let url = format!("{base_url}/api/sync/manifest");
    let response = authorized(http_client(Duration::from_secs(10)).get(&url), peer_id).send().map_err(|_| PeerError::Unreachable)?;
    if response.status() == reqwest::StatusCode::UNAUTHORIZED {
        return Err(PeerError::Failed("the device does not recognize this pairing; remove it and pair again".into()));
    }
    if response.status() == reqwest::StatusCode::FORBIDDEN {
        return Err(PeerError::Failed("the device does not allow listening to its library".into()));
    }
    if !response.status().is_success() {
        return Err(PeerError::Failed(format!("manifest status {}", response.status())));
    }
    response.json().map_err(|_| PeerError::Unreachable)
}

fn probe(device: &PairedDevice, base_url: &str, name: &str, force: bool) {
    let current = now();
    let previous = known(&device.id).filter(|peer| peer.base_url == base_url && peer.manifest.is_some());
    let fresh = previous.as_ref().is_some_and(|peer| current.saturating_sub(peer.manifest_at) < MANIFEST_TTL_SECS);
    if let (false, true, Some(previous)) = (force, fresh, previous) {
        upsert(Peer { last_seen: current, ..previous });
        return;
    }
    let synced = pairing::sync_permissions(&device.id);
    let permissions = pairing::device(&device.id).map(|stored| stored.permissions).unwrap_or_default();
    let listen = permissions.iter().any(|item| item == "listen");
    let fetched = match synced {
        Err(error) => Err(error),
        Ok(()) if !listen => Ok(None),
        Ok(()) => load_manifest(base_url, &device.id).map(Some),
    };
    let display = if name.is_empty() { device.name.clone() } else { name.to_string() };
    match fetched {
        Ok(Some(manifest)) => {
            let track_count = manifest
                .get("tracks")
                .and_then(Value::as_array)
                .map(|tracks| tracks.iter().filter(|track| track.get("duplicate_of").is_none_or(Value::is_null)).count() as u64)
                .unwrap_or(0);
            let album_count = manifest
                .get("albums")
                .and_then(Value::as_array)
                .map(|albums| albums.iter().filter(|album| album.get("is_primary").and_then(Value::as_i64) != Some(0)).count() as u64)
                .unwrap_or(0);
            upsert(Peer {
                id: device.id.clone(),
                name: display,
                base_url: base_url.to_string(),
                last_seen: current,
                manifest: Some(Arc::new(manifest)),
                manifest_at: current,
                track_count,
                album_count,
                last_error: None,
                permissions,
            });
        }
        Ok(None) => {
            upsert(Peer {
                id: device.id.clone(),
                name: display,
                base_url: base_url.to_string(),
                last_seen: current,
                manifest: None,
                manifest_at: 0,
                track_count: 0,
                album_count: 0,
                last_error: None,
                permissions,
            });
        }
        Err(PeerError::Unreachable) => {
            log::info!("peers: {base_url} does not respond");
            if let Some(previous) = known(&device.id) {
                upsert(Peer { permissions, ..previous });
            }
        }
        Err(PeerError::Failed(error)) => {
            log::warn!("peers: {base_url}: {error}");
            upsert(Peer {
                id: device.id.clone(),
                name: display,
                base_url: base_url.to_string(),
                last_seen: current,
                manifest: None,
                manifest_at: 0,
                track_count: 0,
                album_count: 0,
                last_error: Some(error),
                permissions,
            });
        }
    }
}

fn reachable(base_url: &str) -> bool {
    http_client(Duration::from_secs(3)).get(format!("{base_url}/api/pair/info")).send().is_ok_and(|response| response.status().is_success())
}

fn refresh_peers(force: bool) {
    state().write().scanning = true;
    let answers = scan_discovery();
    let current = now();
    let mut probed: Vec<String> = Vec::new();
    let mut nearby: Vec<Nearby> = Vec::new();
    for answer in &answers {
        if let Some(device) = pairing::device(&answer.id) {
            pairing::update_address(&device.id, &answer.base_url, &answer.name);
            probe(&device, &answer.base_url, &answer.name, force);
            probed.push(device.id.clone());
        } else {
            nearby.push(Nearby { id: answer.id.clone(), name: answer.name.clone(), base_url: answer.base_url.clone(), last_seen: current });
        }
    }
    for device in pairing::devices() {
        if probed.contains(&device.id) || device.url.is_empty() {
            continue;
        }
        let recently = known(&device.id).is_some_and(|peer| current.saturating_sub(peer.last_seen) <= PEER_TIMEOUT_SECS);
        if recently || reachable(&device.url) {
            pairing::mark_seen(&device.id);
            probe(&device, &device.url, "", force);
        }
    }
    let mut guard = state().write();
    guard.last_scan = current;
    guard.scanning = false;
    guard.nearby = nearby;
    let timeout = current.saturating_sub(PEER_TIMEOUT_SECS);
    guard.peers.retain(|peer| peer.last_seen >= timeout && pairing::is_paired(&peer.id));
    drop(guard);
    peer_sync::schedule(&online_peers());
}

pub fn spawn_background() {
    if STARTED.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::Builder::new()
        .name("peers".into())
        .spawn(move || {
            refresh_peers(false);
            loop {
                let mut forced = false;
                for _ in 0..SCAN_INTERVAL_SECS {
                    if REFRESH.swap(0, Ordering::SeqCst) == 1 {
                        forced = true;
                        break;
                    }
                    std::thread::sleep(Duration::from_secs(1));
                }
                refresh_peers(forced);
            }
        })
        .expect("peers thread");
}
