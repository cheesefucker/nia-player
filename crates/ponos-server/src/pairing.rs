use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::OnceLock;
use std::time::Duration;

use axum::Router;
use axum::extract::{ConnectInfo, Extension, Path, Request};
use axum::http::StatusCode;
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use parking_lot::{Mutex, RwLock};
use ring::agreement::{self, ECDH_P256, EphemeralPrivateKey, UnparsedPublicKey};
use ring::digest::{SHA256, digest};
use ring::hmac;
use ring::rand::{SecureRandom, SystemRandom};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use ponos_core::config::{device_id, settings};

use crate::error::{ApiError, ApiResult, json};

pub const PERMISSIONS: [&str; 4] = ["listen", "download", "upload", "delete"];
pub const AUTH_HEADER: &str = "x-ponos-auth";
pub const PROTOCOL: u64 = 1;

const REQUEST_TTL_SECS: u64 = 180;
const TOKEN_MAX_AGE_SECS: u64 = 7 * 24 * 3600;
const TOKEN_MAX_SKEW_SECS: u64 = 24 * 3600;
const PUBLIC_PATHS: [&str; 2] = ["/api/pair/info", "/api/pair/request"];

static STORE: OnceLock<RwLock<Store>> = OnceLock::new();
static INCOMING: OnceLock<Mutex<Vec<Incoming>>> = OnceLock::new();
static OUTGOING: OnceLock<Mutex<Vec<Outgoing>>> = OnceLock::new();
static SEEN: OnceLock<Mutex<HashMap<String, u64>>> = OnceLock::new();

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    pub url: String,
    pub secret: String,
    #[serde(default)]
    pub permissions: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub proposed: Option<Vec<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub offered: Option<Vec<String>>,
    #[serde(default, skip_serializing)]
    granted: Vec<String>,
    #[serde(default, skip_serializing)]
    received: Vec<String>,
    #[serde(default)]
    pub paired_at: u64,
    #[serde(default)]
    pub last_seen: u64,
}

impl PairedDevice {
    pub fn grants(&self, permission: &str) -> bool {
        self.permissions.iter().any(|item| item == permission)
    }

    pub fn token(&self) -> String {
        let Ok(secret) = hex::decode(&self.secret) else {
            return String::new();
        };
        let timestamp = now() / 3600 * 3600;
        let own = device_id();
        let message = format!("{own}.{timestamp}");
        let tag = hmac::sign(&hmac::Key::new(hmac::HMAC_SHA256, &secret), message.as_bytes());
        format!("{message}.{}", hex::encode(tag.as_ref()))
    }

    pub fn public_json(&self) -> Value {
        json!({
            "id": self.id,
            "name": self.name,
            "url": self.url,
            "permissions": self.permissions,
            "proposed": self.proposed,
            "offered": self.offered,
            "paired_at": self.paired_at,
            "last_seen": last_seen(&self.id).max(self.last_seen),
        })
    }
}

#[derive(Clone)]
pub enum Caller {
    Local,
    Open,
    Device(PairedDevice),
}

impl Caller {
    pub fn permissions(&self) -> Vec<String> {
        match self {
            Caller::Device(device) => device.permissions.clone(),
            _ => PERMISSIONS.iter().map(|item| item.to_string()).collect(),
        }
    }
}

#[derive(Default, Serialize, Deserialize)]
struct Store {
    #[serde(default)]
    devices: Vec<PairedDevice>,
}

#[derive(Clone, PartialEq)]
enum RequestState {
    Pending,
    Accepted(Vec<String>, String),
    Rejected,
}

struct Incoming {
    request_id: String,
    id: String,
    name: String,
    url: String,
    secret: Vec<u8>,
    code: String,
    offered: Vec<String>,
    created: u64,
    state: RequestState,
}

#[derive(Clone, Serialize)]
struct Outgoing {
    pairing_id: String,
    id: String,
    name: String,
    url: String,
    code: String,
    state: String,
    error: Option<String>,
    created: u64,
    #[serde(skip)]
    secret: Vec<u8>,
    #[serde(skip)]
    grant: Vec<String>,
    #[serde(skip)]
    request_id: String,
}

#[derive(Deserialize)]
struct PairRequest {
    id: String,
    name: String,
    port: u16,
    #[serde(rename = "pub")]
    public_key: String,
    #[serde(default)]
    grant: Vec<String>,
}

#[derive(Deserialize)]
struct GrantBody {
    #[serde(default)]
    grant: Vec<String>,
}

#[derive(Deserialize)]
struct PermissionsBody {
    #[serde(default)]
    permissions: Vec<String>,
}

#[derive(Deserialize)]
struct StartBody {
    url: String,
    #[serde(default)]
    grant: Vec<String>,
}

pub fn routes() -> Router {
    Router::new()
        .route("/api/pair/info", get(info))
        .route("/api/pair/request", post(incoming_request))
        .route("/api/pair/request/{rid}", get(request_status))
        .route("/api/pair/remove", post(remote_remove))
        .route("/api/pair/pending", get(pending))
        .route("/api/pair/pending/{rid}/accept", post(accept))
        .route("/api/pair/pending/{rid}/reject", post(reject))
        .route("/api/pair/start", post(start))
        .route("/api/pair/outgoing", get(outgoing))
        .route("/api/pair/outgoing/{pid}/dismiss", post(dismiss_outgoing))
        .route("/api/pair/devices", get(list_devices))
        .route("/api/pair/permissions", get(remote_permissions_status).post(remote_permissions))
        .route("/api/pair/devices/{id}/permissions", post(set_permissions))
        .route("/api/pair/devices/{id}/offer/reject", post(reject_offer))
        .route("/api/pair/devices/{id}/remove", post(remove_device))
}

pub fn now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|duration| duration.as_secs()).unwrap_or(0)
}

pub fn own_name() -> String {
    hostname::get().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
}

fn store_path() -> PathBuf {
    settings().data_dir.join("pairing.json")
}

fn store() -> &'static RwLock<Store> {
    STORE.get_or_init(|| {
        let loaded = std::fs::read_to_string(store_path())
            .ok()
            .and_then(|text| serde_json::from_str::<Store>(&text).ok())
            .unwrap_or_default();
        let mut loaded = loaded;
        for device in &mut loaded.devices {
            if device.permissions.is_empty() && (!device.granted.is_empty() || !device.received.is_empty()) {
                device.permissions = intersect(&device.granted, &device.received);
            }
        }
        RwLock::new(loaded)
    })
}

fn incoming() -> &'static Mutex<Vec<Incoming>> {
    INCOMING.get_or_init(|| Mutex::new(Vec::new()))
}

fn outgoing_list() -> &'static Mutex<Vec<Outgoing>> {
    OUTGOING.get_or_init(|| Mutex::new(Vec::new()))
}

fn seen() -> &'static Mutex<HashMap<String, u64>> {
    SEEN.get_or_init(|| Mutex::new(HashMap::new()))
}

fn last_seen(id: &str) -> u64 {
    seen().lock().get(id).copied().unwrap_or(0)
}

pub fn mark_seen(id: &str) {
    seen().lock().insert(id.to_string(), now());
}

fn save(store: &Store) {
    let path = store_path();
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let Ok(text) = serde_json::to_string_pretty(store) else {
        return;
    };
    let partial = path.with_extension("json.part");
    if std::fs::write(&partial, text).is_ok() {
        let _ = std::fs::rename(&partial, &path);
    }
}

fn modify<F: FnOnce(&mut Store)>(change: F) {
    let mut guard = store().write();
    change(&mut guard);
    save(&guard);
}

pub fn devices() -> Vec<PairedDevice> {
    store().read().devices.clone()
}

pub fn device(id: &str) -> Option<PairedDevice> {
    store().read().devices.iter().find(|device| device.id == id).cloned()
}

pub fn is_paired(id: &str) -> bool {
    store().read().devices.iter().any(|device| device.id == id)
}

pub fn update_address(id: &str, url: &str, name: &str) {
    let changed = store().read().devices.iter().any(|device| device.id == id && (device.url != url || (!name.is_empty() && device.name != name)));
    mark_seen(id);
    if !changed {
        return;
    }
    modify(|store| {
        if let Some(device) = store.devices.iter_mut().find(|device| device.id == id) {
            device.url = url.to_string();
            if !name.is_empty() {
                device.name = name.to_string();
            }
        }
    });
}

fn subset(part: &[String], whole: &[String]) -> bool {
    part.iter().all(|item| whole.contains(item))
}

fn intersect(left: &[String], right: &[String]) -> Vec<String> {
    clean(&left.iter().filter(|item| right.contains(item)).cloned().collect::<Vec<_>>())
}

fn union(left: &[String], right: &[String]) -> Vec<String> {
    clean(&left.iter().chain(right.iter()).cloned().collect::<Vec<_>>())
}

fn with_device<T>(id: &str, change: impl FnOnce(&mut PairedDevice) -> T) -> Option<T> {
    let mut result = None;
    modify(|store| {
        if let Some(device) = store.devices.iter_mut().find(|device| device.id == id) {
            result = Some(change(device));
        }
    });
    result
}

/// Права, присланные спаренным устройством: сужение применяется сразу, согласие на наше предложение — тоже,
/// а расширение сверх общих прав ждёт подтверждения пользователя.
pub fn apply_remote(id: &str, permissions: &[String]) -> Option<bool> {
    let wanted = clean(permissions);
    let applied = with_device(id, |device| {
        let agreed = device.proposed.as_ref().is_some_and(|proposed| subset(&wanted, &union(proposed, &device.permissions)));
        if agreed || subset(&wanted, &device.permissions) {
            device.permissions = wanted.clone();
            device.proposed = None;
            device.offered = None;
            return true;
        }
        device.permissions = intersect(&device.permissions, &wanted);
        device.offered = Some(wanted.clone());
        false
    });
    crate::peers::request_refresh();
    applied
}

/// Изменение прав пользователем этого устройства: отзыв действует сразу на обе стороны,
/// новые права уходят второму устройству предложением и начинают действовать после его согласия.
pub fn change_permissions(id: &str, permissions: &[String]) -> Option<PairedDevice> {
    let wanted = clean(permissions);
    let device = with_device(id, |device| {
        let accepts_offer = device.offered.as_ref().is_some_and(|offered| subset(&wanted, &union(offered, &device.permissions)));
        if accepts_offer || subset(&wanted, &device.permissions) {
            device.permissions = wanted.clone();
            device.proposed = None;
            device.offered = None;
        } else {
            device.permissions = intersect(&device.permissions, &wanted);
            device.proposed = Some(wanted.clone());
        }
        device.clone()
    })?;
    notify(device.clone(), wanted);
    Some(device)
}

fn notify(device: PairedDevice, permissions: Vec<String>) {
    let spawned = std::thread::Builder::new().name("pairing-notify".into()).spawn(move || {
        let Ok(http) = client(6) else {
            return;
        };
        let answer = http
            .post(format!("{}/api/pair/permissions", device.url))
            .header(AUTH_HEADER, device.token())
            .json(&json!({"permissions": permissions}))
            .send()
            .and_then(|response| response.error_for_status())
            .and_then(|response| response.json::<Value>());
        match answer {
            Ok(answer) if answer.get("state").and_then(Value::as_str) == Some("applied") => {
                with_device(&device.id, |stored| {
                    if stored.proposed.as_ref() == Some(&permissions) {
                        stored.permissions = permissions.clone();
                        stored.proposed = None;
                    }
                });
                crate::peers::request_refresh();
            }
            Ok(_) => {}
            Err(error) => log::warn!("pairing: permissions for {} not delivered: {error}", device.name),
        }
    });
    if let Err(error) = spawned {
        log::warn!("pairing: notify thread failed: {error}");
    }
}

/// Сверка с тем, что о паре знает второе устройство: догоняет пропущенные отзывы, согласия и предложения.
pub fn reconcile(id: &str, remote: &[String], remote_proposed: Option<&[String]>) {
    let remote = clean(remote);
    let remote_proposed = remote_proposed.map(clean);
    let mut push_back: Option<(PairedDevice, Vec<String>)> = None;
    let changed = with_device(id, |device| {
        let before = (device.permissions.clone(), device.proposed.clone(), device.offered.clone());
        if remote != device.permissions {
            let agreed = device.proposed.as_ref().is_some_and(|proposed| subset(&remote, &union(proposed, &device.permissions)));
            if agreed || subset(&remote, &device.permissions) {
                device.permissions = remote.clone();
                device.proposed = None;
            } else {
                push_back = Some((device.clone(), device.permissions.clone()));
            }
        }
        match &remote_proposed {
            Some(proposed) if !subset(proposed, &device.permissions) => device.offered = Some(proposed.clone()),
            _ => device.offered = None,
        }
        before != (device.permissions.clone(), device.proposed.clone(), device.offered.clone())
    });
    if let Some((device, permissions)) = push_back {
        notify(device, permissions);
    }
    if changed == Some(true) {
        crate::peers::request_refresh();
    }
}

/// Запрашивает у спаренного устройства его взгляд на общие права и сверяется с ним.
pub enum PeerError {
    Unreachable,
    Failed(String),
}

impl PeerError {
    pub fn message(self) -> String {
        match self {
            PeerError::Unreachable => "the device does not respond".to_string(),
            PeerError::Failed(message) => message,
        }
    }
}

pub fn sync_permissions(id: &str) -> Result<(), PeerError> {
    let device = device(id).ok_or_else(|| PeerError::Failed("device is not paired".into()))?;
    let http = client(6).map_err(|error| PeerError::Failed(error.detail))?;
    let response = http.get(format!("{}/api/pair/permissions", device.url)).header(AUTH_HEADER, device.token()).send().map_err(|_| PeerError::Unreachable)?;
    if response.status() == reqwest::StatusCode::UNAUTHORIZED {
        return Err(PeerError::Failed("the device does not recognize this pairing; remove it and pair again".into()));
    }
    if response.status() == reqwest::StatusCode::NOT_FOUND {
        return Ok(());
    }
    let answer: Value = response.error_for_status().and_then(|response| response.json()).map_err(|_| PeerError::Unreachable)?;
    let list = |key: &str| -> Option<Vec<String>> { answer.get(key).and_then(Value::as_array).map(|items| items.iter().filter_map(Value::as_str).map(str::to_string).collect()) };
    let Some(remote) = list("permissions") else {
        return Ok(());
    };
    reconcile(id, &remote, list("proposed").as_deref());
    Ok(())
}

fn upsert(device: PairedDevice) {
    modify(|store| {
        store.devices.retain(|item| item.id != device.id);
        store.devices.push(device);
    });
}

fn remove(id: &str) -> bool {
    let present = is_paired(id);
    if present {
        modify(|store| store.devices.retain(|device| device.id != id));
    }
    present
}

fn clean(grant: &[String]) -> Vec<String> {
    PERMISSIONS.iter().filter(|permission| grant.iter().any(|item| item == *permission)).map(|item| item.to_string()).collect()
}

fn random_id() -> String {
    let mut bytes = [0u8; 12];
    let _ = SystemRandom::new().fill(&mut bytes);
    hex::encode(bytes)
}

fn generate_key() -> Result<(EphemeralPrivateKey, Vec<u8>), ApiError> {
    let random = SystemRandom::new();
    let private = EphemeralPrivateKey::generate(&ECDH_P256, &random).map_err(|_| ApiError::internal("key generation failed"))?;
    let public = private.compute_public_key().map_err(|_| ApiError::internal("key generation failed"))?.as_ref().to_vec();
    Ok((private, public))
}

fn derive_secret(private: EphemeralPrivateKey, peer_public: &[u8], requester: &[u8], acceptor: &[u8]) -> Result<Vec<u8>, ApiError> {
    let shared = agreement::agree_ephemeral(private, &UnparsedPublicKey::new(&ECDH_P256, peer_public), |material| material.to_vec())
        .map_err(|_| ApiError::bad_request("invalid public key"))?;
    let mut input = b"ponos-pair-v1".to_vec();
    input.extend_from_slice(&shared);
    input.extend_from_slice(requester);
    input.extend_from_slice(acceptor);
    Ok(digest(&SHA256, &input).as_ref().to_vec())
}

pub fn pairing_code(requester: &[u8], acceptor: &[u8]) -> String {
    let mut input = b"ponos-code-v1".to_vec();
    input.extend_from_slice(requester);
    input.extend_from_slice(acceptor);
    let hash = digest(&SHA256, &input);
    let number = u32::from_be_bytes([hash.as_ref()[0], hash.as_ref()[1], hash.as_ref()[2], hash.as_ref()[3]]) % 1_000_000;
    format!("{number:06}")
}

fn acceptance_proof(secret: &[u8], request_id: &str, grant: &[String]) -> String {
    let message = format!("accepted.{request_id}.{}", grant.join(","));
    hex::encode(hmac::sign(&hmac::Key::new(hmac::HMAC_SHA256, secret), message.as_bytes()).as_ref())
}

pub fn verify_token(token: &str) -> Option<PairedDevice> {
    let mut parts = token.rsplitn(3, '.');
    let tag = parts.next()?;
    let timestamp: u64 = parts.next()?.parse().ok()?;
    let id = parts.next()?;
    let current = now();
    if timestamp + TOKEN_MAX_AGE_SECS < current || timestamp > current + TOKEN_MAX_SKEW_SECS {
        return None;
    }
    let device = device(id)?;
    let secret = hex::decode(&device.secret).ok()?;
    let tag = hex::decode(tag).ok()?;
    let message = format!("{id}.{timestamp}");
    hmac::verify(&hmac::Key::new(hmac::HMAC_SHA256, &secret), message.as_bytes(), &tag).ok()?;
    Some(device)
}

pub fn token_for(id: &str) -> Option<String> {
    device(id).map(|device| device.token())
}

fn is_local(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(address) => address.is_loopback(),
        IpAddr::V6(address) => address.is_loopback() || address.to_ipv4_mapped().is_some_and(|mapped| mapped.is_loopback()),
    }
}

fn required_permission(method: &axum::http::Method, path: &str, query: &str) -> Option<&'static str> {
    let get = method == axum::http::Method::GET || method == axum::http::Method::HEAD;
    let post = method == axum::http::Method::POST;
    if get && path == "/api/sync/manifest" {
        return Some("listen");
    }
    if get && path.starts_with("/api/sync/album/") && path.ends_with("/cover") {
        return Some("listen");
    }
    if get && path.starts_with("/api/sync/track/") && path.ends_with("/file") {
        let download = query.split('&').any(|pair| pair == "download=1");
        return Some(if download { "download" } else { "listen" });
    }
    if post && path == "/api/pair/remove" {
        return Some("");
    }
    if (get || post) && path == "/api/pair/permissions" {
        return Some("");
    }
    if post && (path.starts_with("/api/peer/upload") || path.starts_with("/api/sync/upload/")) {
        return Some("upload");
    }
    if post && path.starts_with("/api/sync/delete/track/") {
        return Some("delete");
    }
    None
}

fn token_from(request: &Request) -> Option<String> {
    if let Some(header) = request.headers().get(AUTH_HEADER).and_then(|value| value.to_str().ok()) {
        return Some(header.to_string());
    }
    request
        .uri()
        .query()
        .unwrap_or("")
        .split('&')
        .find_map(|pair| pair.strip_prefix("pa="))
        .map(|token| urlencoding::decode(token).map(|decoded| decoded.into_owned()).unwrap_or_else(|_| token.to_string()))
}

fn denied(status: StatusCode, detail: &str) -> Response {
    (status, axum::Json(json!({"detail": detail}))).into_response()
}

pub async fn guard(mut request: Request, next: Next) -> Response {
    let path = request.uri().path().to_string();
    if !path.starts_with("/api/") {
        return next.run(request).await;
    }
    let remote = request.extensions().get::<ConnectInfo<SocketAddr>>().map(|info| info.0.ip());
    if remote.is_none_or(is_local) {
        request.extensions_mut().insert(Caller::Local);
        return next.run(request).await;
    }
    if PUBLIC_PATHS.iter().any(|public| path == *public || path.starts_with(&format!("{public}/"))) {
        return next.run(request).await;
    }
    if path == "/api/health" && !settings().lan_open {
        return axum::Json(json!({"ok": true, "pairing": PROTOCOL})).into_response();
    }
    let verified = token_from(&request).and_then(|token| verify_token(&token));
    if settings().lan_open {
        let caller = match verified {
            Some(device) => Caller::Device(device),
            None => Caller::Open,
        };
        request.extensions_mut().insert(caller);
        return next.run(request).await;
    }
    let Some(device) = verified else {
        return denied(StatusCode::UNAUTHORIZED, "pairing required");
    };
    let query = request.uri().query().unwrap_or("").to_string();
    let Some(permission) = required_permission(request.method(), &path, &query) else {
        return denied(StatusCode::FORBIDDEN, "not available to paired devices");
    };
    if !permission.is_empty() && !device.grants(permission) {
        return denied(StatusCode::FORBIDDEN, &format!("permission {permission} is not granted"));
    }
    mark_seen(&device.id);
    request.extensions_mut().insert(Caller::Device(device));
    next.run(request).await
}

async fn info() -> ApiResult {
    json(|| Ok(json!({"id": device_id(), "name": own_name(), "protocol": PROTOCOL}))).await
}

async fn incoming_request(ConnectInfo(address): ConnectInfo<SocketAddr>, axum::Json(body): axum::Json<PairRequest>) -> ApiResult {
    json(move || {
        if body.id.trim().is_empty() || body.id == device_id() {
            return Err(ApiError::bad_request("invalid device id"));
        }
        let requester = hex::decode(body.public_key.trim()).map_err(|_| ApiError::bad_request("invalid public key"))?;
        let (private, acceptor) = generate_key()?;
        let secret = derive_secret(private, &requester, &requester, &acceptor)?;
        let code = pairing_code(&requester, &acceptor);
        let ip = match address.ip() {
            IpAddr::V6(v6) => v6.to_ipv4_mapped().map(IpAddr::V4).unwrap_or(IpAddr::V6(v6)),
            other => other,
        };
        let host = match ip {
            IpAddr::V6(v6) => format!("[{v6}]"),
            IpAddr::V4(v4) => v4.to_string(),
        };
        let request_id = random_id();
        let entry = Incoming {
            request_id: request_id.clone(),
            id: body.id.clone(),
            name: if body.name.trim().is_empty() { host.clone() } else { body.name.trim().to_string() },
            url: format!("http://{host}:{}", body.port),
            secret,
            code,
            offered: clean(&body.grant),
            created: now(),
            state: RequestState::Pending,
        };
        let mut list = incoming().lock();
        let current = now();
        list.retain(|item| current.saturating_sub(item.created) < REQUEST_TTL_SECS && item.id != body.id);
        if list.len() >= 16 {
            return Err(ApiError::new(429, "too many pairing requests"));
        }
        list.push(entry);
        log::info!("pairing: request from {} ({})", body.name, body.id);
        Ok(json!({"request_id": request_id, "id": device_id(), "name": own_name(), "pub": hex::encode(&acceptor)}))
    })
    .await
}

async fn request_status(Path(rid): Path<String>) -> ApiResult {
    json(move || {
        let list = incoming().lock();
        let Some(entry) = list.iter().find(|item| item.request_id == rid) else {
            return Ok(json!({"state": "expired"}));
        };
        let expired = now().saturating_sub(entry.created) >= REQUEST_TTL_SECS;
        Ok(match &entry.state {
            RequestState::Accepted(grant, proof) => json!({"state": "accepted", "grant": grant, "proof": proof}),
            RequestState::Rejected => json!({"state": "rejected"}),
            RequestState::Pending if expired => json!({"state": "expired"}),
            RequestState::Pending => json!({"state": "pending"}),
        })
    })
    .await
}

async fn remote_remove(caller: Option<Extension<Caller>>) -> ApiResult {
    json(move || {
        let Some(Extension(Caller::Device(device))) = caller else {
            return Err(ApiError::bad_request("only a paired device can unpair itself"));
        };
        log::info!("pairing: {} ({}) removed the pairing", device.name, device.id);
        remove(&device.id);
        crate::peer_sync::forget(&device.id);
        Ok(json!({"removed": true}))
    })
    .await
}

async fn pending() -> ApiResult {
    json(|| {
        let current = now();
        let list = incoming().lock();
        let items: Vec<Value> = list
            .iter()
            .filter(|item| item.state == RequestState::Pending && current.saturating_sub(item.created) < REQUEST_TTL_SECS)
            .map(|item| {
                json!({
                    "request_id": item.request_id,
                    "id": item.id,
                    "name": item.name,
                    "url": item.url,
                    "code": item.code,
                    "offered": item.offered,
                    "expires_in": REQUEST_TTL_SECS.saturating_sub(current.saturating_sub(item.created)),
                    "known": is_paired(&item.id),
                })
            })
            .collect();
        drop(list);
        let changes: Vec<Value> = devices()
            .into_iter()
            .filter_map(|device| {
                let offered = device.offered.clone()?;
                Some(json!({"id": device.id, "name": device.name, "offered": offered, "permissions": device.permissions}))
            })
            .collect();
        Ok(json!({"requests": items, "changes": changes}))
    })
    .await
}

async fn accept(Path(rid): Path<String>, axum::Json(body): axum::Json<GrantBody>) -> ApiResult {
    json(move || {
        let mut list = incoming().lock();
        let entry = list
            .iter_mut()
            .find(|item| item.request_id == rid && item.state == RequestState::Pending)
            .ok_or_else(|| ApiError::not_found("request is gone"))?;
        let grant = intersect(&body.grant, &entry.offered);
        let proof = acceptance_proof(&entry.secret, &entry.request_id, &grant);
        entry.state = RequestState::Accepted(grant.clone(), proof);
        let device = PairedDevice {
            id: entry.id.clone(),
            name: entry.name.clone(),
            url: entry.url.clone(),
            secret: hex::encode(&entry.secret),
            permissions: grant,
            proposed: None,
            offered: None,
            granted: Vec::new(),
            received: Vec::new(),
            paired_at: now(),
            last_seen: now(),
        };
        drop(list);
        log::info!("pairing: accepted {} ({})", device.name, device.id);
        mark_seen(&device.id);
        upsert(device.clone());
        crate::peers::request_refresh();
        Ok(device.public_json())
    })
    .await
}

async fn reject(Path(rid): Path<String>) -> ApiResult {
    json(move || {
        let mut list = incoming().lock();
        if let Some(entry) = list.iter_mut().find(|item| item.request_id == rid) {
            entry.state = RequestState::Rejected;
        }
        Ok(json!({"rejected": true}))
    })
    .await
}

fn client(timeout: u64) -> Result<reqwest::blocking::Client, ApiError> {
    reqwest::blocking::Client::builder().timeout(Duration::from_secs(timeout)).build().map_err(|error| ApiError::internal(error.to_string()))
}

async fn start(axum::Json(body): axum::Json<StartBody>) -> ApiResult {
    json(move || {
        let url = body.url.trim().trim_end_matches('/').to_string();
        if !url.starts_with("http://") && !url.starts_with("https://") {
            return Err(ApiError::bad_request("invalid device address"));
        }
        let grant = clean(&body.grant);
        let http = client(10)?;
        let info: Value = http
            .get(format!("{url}/api/pair/info"))
            .send()
            .and_then(|response| response.error_for_status())
            .and_then(|response| response.json())
            .map_err(|_| ApiError::new(502, "device does not support pairing, update ponos on it"))?;
        let peer_id = info.get("id").and_then(Value::as_str).unwrap_or("").to_string();
        if peer_id.is_empty() || peer_id == device_id() {
            return Err(ApiError::bad_request("invalid device"));
        }
        let (private, requester) = generate_key()?;
        let answer: Value = http
            .post(format!("{url}/api/pair/request"))
            .json(&json!({
                "id": device_id(),
                "name": own_name(),
                "port": crate::discovery::own_port(),
                "pub": hex::encode(&requester),
                "grant": grant,
            }))
            .send()
            .and_then(|response| response.error_for_status())
            .and_then(|response| response.json())
            .map_err(|error| ApiError::new(502, format!("pairing request failed: {error}")))?;
        let acceptor = answer
            .get("pub")
            .and_then(Value::as_str)
            .and_then(|text| hex::decode(text).ok())
            .ok_or_else(|| ApiError::new(502, "invalid answer"))?;
        let request_id = answer.get("request_id").and_then(Value::as_str).unwrap_or("").to_string();
        let secret = derive_secret(private, &acceptor, &requester, &acceptor)?;
        let code = pairing_code(&requester, &acceptor);
        let name = answer.get("name").and_then(Value::as_str).or_else(|| info.get("name").and_then(Value::as_str)).unwrap_or("").to_string();
        let pairing_id = random_id();
        let entry = Outgoing {
            pairing_id: pairing_id.clone(),
            id: peer_id,
            name: name.clone(),
            url,
            code: code.clone(),
            state: "waiting".into(),
            error: None,
            created: now(),
            secret,
            grant,
            request_id,
        };
        {
            let mut list = outgoing_list().lock();
            let current = now();
            list.retain(|item| current.saturating_sub(item.created) < 3600);
            list.push(entry);
        }
        let poll_id = pairing_id.clone();
        std::thread::Builder::new()
            .name("pairing".into())
            .spawn(move || poll_outgoing(&poll_id))
            .map_err(|error| ApiError::internal(error.to_string()))?;
        Ok(json!({"pairing_id": pairing_id, "code": code, "name": name}))
    })
    .await
}

fn set_outgoing_state(pairing_id: &str, state: &str, error: Option<String>) {
    let mut list = outgoing_list().lock();
    if let Some(entry) = list.iter_mut().find(|item| item.pairing_id == pairing_id) {
        entry.state = state.to_string();
        entry.error = error;
    }
}

fn poll_outgoing(pairing_id: &str) {
    let Some(entry) = outgoing_list().lock().iter().find(|item| item.pairing_id == pairing_id).cloned() else {
        return;
    };
    let Ok(http) = client(8) else {
        return;
    };
    let deadline = std::time::Instant::now() + Duration::from_secs(REQUEST_TTL_SECS + 10);
    while std::time::Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(1500));
        let current = outgoing_list().lock().iter().find(|item| item.pairing_id == pairing_id).map(|item| item.state.clone());
        if current.as_deref() != Some("waiting") {
            return;
        }
        let status: Value = match http.get(format!("{}/api/pair/request/{}", entry.url, entry.request_id)).send().and_then(|response| response.json()) {
            Ok(status) => status,
            Err(_) => Value::Null,
        };
        match status.get("state").and_then(Value::as_str).unwrap_or("") {
            "accepted" => {
                let received: Vec<String> = status
                    .get("grant")
                    .and_then(Value::as_array)
                    .map(|items| items.iter().filter_map(Value::as_str).map(str::to_string).collect())
                    .unwrap_or_default();
                let proof = status.get("proof").and_then(Value::as_str).unwrap_or("");
                if acceptance_proof(&entry.secret, &entry.request_id, &received) != proof || !subset(&received, &entry.grant) {
                    set_outgoing_state(pairing_id, "failed", Some("verification failed".into()));
                    return;
                }
                upsert(PairedDevice {
                    id: entry.id.clone(),
                    name: entry.name.clone(),
                    url: entry.url.clone(),
                    secret: hex::encode(&entry.secret),
                    permissions: clean(&received),
                    proposed: None,
                    offered: None,
                    granted: Vec::new(),
                    received: Vec::new(),
                    paired_at: now(),
                    last_seen: now(),
                });
                mark_seen(&entry.id);
                log::info!("pairing: paired with {} ({})", entry.name, entry.id);
                set_outgoing_state(pairing_id, "accepted", None);
                crate::peers::request_refresh();
                return;
            }
            "rejected" => {
                set_outgoing_state(pairing_id, "rejected", None);
                return;
            }
            "expired" => {
                set_outgoing_state(pairing_id, "expired", None);
                return;
            }
            _ => {}
        }
    }
    set_outgoing_state(pairing_id, "expired", None);
}

async fn outgoing() -> ApiResult {
    json(|| Ok(json!({"pairings": outgoing_list().lock().clone()}))).await
}

async fn dismiss_outgoing(Path(pid): Path<String>) -> ApiResult {
    json(move || {
        let mut list = outgoing_list().lock();
        list.retain(|item| item.pairing_id != pid);
        Ok(json!({"dismissed": true}))
    })
    .await
}

async fn list_devices() -> ApiResult {
    json(|| Ok(json!({"devices": devices().iter().map(PairedDevice::public_json).collect::<Vec<_>>()}))).await
}

async fn set_permissions(Path(id): Path<String>, axum::Json(body): axum::Json<PermissionsBody>) -> ApiResult {
    json(move || {
        let device = change_permissions(&id, &body.permissions).ok_or_else(|| ApiError::not_found("device is not paired"))?;
        crate::peers::request_refresh();
        Ok(device.public_json())
    })
    .await
}

async fn reject_offer(Path(id): Path<String>) -> ApiResult {
    json(move || {
        let current = device(&id).ok_or_else(|| ApiError::not_found("device is not paired"))?.permissions;
        with_device(&id, |device| device.offered = None);
        let device = change_permissions(&id, &current).ok_or_else(|| ApiError::not_found("device is not paired"))?;
        Ok(device.public_json())
    })
    .await
}

async fn remote_permissions(caller: Option<Extension<Caller>>, axum::Json(body): axum::Json<PermissionsBody>) -> ApiResult {
    json(move || {
        let Some(Extension(Caller::Device(device))) = caller else {
            return Err(ApiError::bad_request("only a paired device can change shared permissions"));
        };
        let applied = apply_remote(&device.id, &body.permissions).unwrap_or(false);
        log::info!("pairing: {} sent permissions {:?} ({})", device.name, body.permissions, if applied { "applied" } else { "pending" });
        Ok(json!({"state": if applied { "applied" } else { "pending" }}))
    })
    .await
}

async fn remote_permissions_status(caller: Option<Extension<Caller>>) -> ApiResult {
    json(move || {
        let Some(Extension(Caller::Device(caller))) = caller else {
            return Err(ApiError::bad_request("only a paired device can read shared permissions"));
        };
        let device = device(&caller.id).ok_or_else(|| ApiError::not_found("device is not paired"))?;
        Ok(json!({"permissions": device.permissions, "proposed": device.proposed}))
    })
    .await
}

async fn remove_device(Path(id): Path<String>) -> ApiResult {
    json(move || {
        let device = device(&id).ok_or_else(|| ApiError::not_found("device is not paired"))?;
        if let Ok(http) = client(4) {
            let _ = http.post(format!("{}/api/pair/remove", device.url)).header(AUTH_HEADER, device.token()).send();
        }
        remove(&id);
        crate::peer_sync::forget(&id);
        crate::peers::request_refresh();
        Ok(json!({"removed": true}))
    })
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn both_sides_derive_the_same_secret_and_code() {
        let (requester_private, requester) = generate_key().unwrap();
        let (acceptor_private, acceptor) = generate_key().unwrap();
        let left = derive_secret(requester_private, &acceptor, &requester, &acceptor).unwrap();
        let right = derive_secret(acceptor_private, &requester, &requester, &acceptor).unwrap();
        assert_eq!(left, right);
        assert_eq!(pairing_code(&requester, &acceptor).len(), 6);
    }

    #[test]
    fn set_helpers_keep_permission_order() {
        let all: Vec<String> = PERMISSIONS.iter().map(|item| item.to_string()).collect();
        let listen = vec!["listen".to_string()];
        let pair = vec!["delete".to_string(), "listen".to_string()];
        assert!(subset(&listen, &all));
        assert!(!subset(&pair, &listen));
        assert_eq!(intersect(&pair, &all), vec!["listen".to_string(), "delete".to_string()]);
        assert_eq!(union(&listen, &pair), vec!["listen".to_string(), "delete".to_string()]);
    }

    #[test]
    fn permissions_follow_paths() {
        let get = axum::http::Method::GET;
        let post = axum::http::Method::POST;
        assert_eq!(required_permission(&get, "/api/sync/manifest", ""), Some("listen"));
        assert_eq!(required_permission(&get, "/api/sync/track/5/file", "download=1"), Some("download"));
        assert_eq!(required_permission(&get, "/api/sync/track/5/file", "pa=x"), Some("listen"));
        assert_eq!(required_permission(&post, "/api/sync/delete/track/5", ""), Some("delete"));
        assert_eq!(required_permission(&post, "/api/peer/upload", ""), Some("upload"));
        assert_eq!(required_permission(&get, "/api/albums", ""), None);
        assert_eq!(required_permission(&post, "/api/pair/permissions", ""), Some(""));
        assert_eq!(required_permission(&post, "/api/pair/devices/x/permissions", ""), None);
    }
}
