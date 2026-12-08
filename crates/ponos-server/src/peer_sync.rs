use std::collections::{HashMap, HashSet, VecDeque};
use std::io::Write;
use std::path::{Component, Path as FsPath, PathBuf};
use std::sync::OnceLock;
use std::time::Duration;

use axum::extract::{Path, Query};
use parking_lot::{Condvar, Mutex};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

use ponos_core::config::settings;
use ponos_core::db;
use ponos_core::{covers, scanner};

use crate::error::{ApiError, ApiResult, json};
use crate::peers::{self, Peer};

const DURATION_TOLERANCE: f64 = 3.0;

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Stored {
    peers: Vec<String>,
    pulled: HashMap<String, Vec<String>>,
}

#[derive(Clone, Default, Serialize)]
pub struct SyncState {
    pub running: bool,
    pub done: u64,
    pub total: u64,
    pub current: String,
    pub downloaded: u64,
    pub errors: u64,
    pub last_error: Option<String>,
    pub last_sync: u64,
    pub mode: String,
    pub cancelled: bool,
}

#[derive(Clone, PartialEq)]
enum Job {
    Peer(String),
    Album(String, i64),
    Push(String, i64),
    Delete(String, i64),
}

struct Queue {
    jobs: Mutex<VecDeque<Job>>,
    signal: Condvar,
}

static STORED: OnceLock<Mutex<Stored>> = OnceLock::new();
static STATES: OnceLock<Mutex<HashMap<String, SyncState>>> = OnceLock::new();
static QUEUE: OnceLock<Queue> = OnceLock::new();
static CANCELLED: OnceLock<Mutex<HashSet<String>>> = OnceLock::new();

#[derive(Deserialize)]
pub struct SyncQuery {
    enabled: bool,
}

#[derive(Deserialize)]
pub struct PullQuery {
    album_id: Option<i64>,
}

#[derive(Deserialize)]
pub struct AlbumQuery {
    album_id: i64,
}

pub fn routes() -> axum::Router {
    axum::Router::new()
        .route("/api/peers/{id}/sync", axum::routing::post(set_sync))
        .route("/api/peers/{id}/pull", axum::routing::post(pull))
        .route("/api/peers/{id}/push", axum::routing::post(push))
        .route("/api/peers/{id}/delete", axum::routing::post(delete_remote))
        .route("/api/peers/{id}/cancel", axum::routing::post(cancel))
        .route("/api/peers/{id}/preview", axum::routing::get(preview))
}

async fn cancel(Path(id): Path<String>) -> ApiResult {
    json(move || {
        let removed = {
            let mut jobs = queue().jobs.lock();
            let before = jobs.len();
            jobs.retain(|job| job_peer(job) != id);
            before - jobs.len()
        };
        let state = state_of(&id);
        if state.running {
            cancelled().lock().insert(id.clone());
        }
        if state.mode == "pull" || removed > 0 {
            set_enabled(&id, false);
        }
        log::info!("peer sync: {id} cancelled");
        Ok(json!({"cancelled": state.running || removed > 0, "sync": is_enabled(&id)}))
    })
    .await
}

async fn preview(Path(id): Path<String>) -> ApiResult {
    json(move || {
        let peer = require(&id, "download")?;
        let manifest = peers::fetch_manifest(&peer.base_url, &peer.id).map_err(|error| ApiError::new(502, error))?;
        let rows = wanted(&manifest, None, &peer.id)?;
        let bytes: u64 = rows.iter().filter_map(|row| row.get("size").and_then(Value::as_u64)).sum();
        Ok(json!({"tracks": rows.len(), "bytes": bytes}))
    })
    .await
}

fn job_peer(job: &Job) -> &str {
    match job {
        Job::Peer(id) | Job::Album(id, _) | Job::Push(id, _) | Job::Delete(id, _) => id,
    }
}

fn cancelled() -> &'static Mutex<HashSet<String>> {
    CANCELLED.get_or_init(|| Mutex::new(HashSet::new()))
}

fn is_cancelled(peer_id: &str) -> bool {
    cancelled().lock().contains(peer_id)
}

fn stop(peer: &Peer, total: u64) -> bool {
    if !is_cancelled(&peer.id) {
        return false;
    }
    cancelled().lock().remove(&peer.id);
    update_state(&peer.id, |state| {
        state.running = false;
        state.current.clear();
        state.cancelled = true;
        state.last_error = None;
        state.total = total;
        state.last_sync = db::now() as u64;
    });
    log::info!("peer sync: {} stopped", peer.name);
    true
}

fn require(id: &str, permission: &str) -> Result<Peer, ApiError> {
    let peer = peers::find(id).ok_or_else(|| ApiError::not_found("peer is offline"))?;
    if !peer.can(permission) {
        return Err(ApiError::new(403, format!("the device did not grant {permission}")));
    }
    Ok(peer)
}

async fn push(Path(id): Path<String>, Query(query): Query<AlbumQuery>) -> ApiResult {
    json(move || {
        require(&id, "upload")?;
        enqueue(Job::Push(id.clone(), query.album_id));
        Ok(json!({"queued": true}))
    })
    .await
}

async fn delete_remote(Path(id): Path<String>, Query(query): Query<AlbumQuery>) -> ApiResult {
    json(move || {
        require(&id, "delete")?;
        enqueue(Job::Delete(id.clone(), query.album_id));
        Ok(json!({"queued": true}))
    })
    .await
}

pub fn forget(peer_id: &str) {
    let mut data = stored().lock();
    data.peers.retain(|id| id != peer_id);
    data.pulled.remove(peer_id);
    save(&data);
    drop(data);
    states().lock().remove(peer_id);
}

async fn set_sync(Path(id): Path<String>, Query(query): Query<SyncQuery>) -> ApiResult {
    json(move || {
        set_enabled(&id, query.enabled);
        if query.enabled {
            enqueue(Job::Peer(id.clone()));
        }
        Ok(json!({"peer_id": id, "sync": query.enabled}))
    })
    .await
}

async fn pull(Path(id): Path<String>, Query(query): Query<PullQuery>) -> ApiResult {
    json(move || {
        require(&id, "download")?;
        let job = match query.album_id {
            Some(album_id) => Job::Album(id.clone(), album_id),
            None => Job::Peer(id.clone()),
        };
        enqueue(job);
        Ok(json!({"queued": true}))
    })
    .await
}

fn store_path() -> PathBuf {
    settings().data_dir.join("peer_sync.json")
}

fn stored() -> &'static Mutex<Stored> {
    STORED.get_or_init(|| {
        let loaded = std::fs::read_to_string(store_path()).ok().and_then(|text| serde_json::from_str::<Stored>(&text).ok()).unwrap_or_default();
        Mutex::new(loaded)
    })
}

fn save(data: &Stored) {
    let path = store_path();
    let _ = std::fs::create_dir_all(&settings().data_dir);
    match serde_json::to_string(data) {
        Ok(text) => {
            if let Err(error) = std::fs::write(&path, text) {
                log::warn!("peer sync: save {}: {error}", path.display());
            }
        }
        Err(error) => log::warn!("peer sync: encode: {error}"),
    }
}

fn states() -> &'static Mutex<HashMap<String, SyncState>> {
    STATES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn queue() -> &'static Queue {
    QUEUE.get_or_init(|| {
        std::thread::Builder::new().name("peer-sync".into()).spawn(worker).expect("peer sync thread");
        Queue { jobs: Mutex::new(VecDeque::new()), signal: Condvar::new() }
    })
}

pub fn is_enabled(peer_id: &str) -> bool {
    stored().lock().peers.iter().any(|id| id == peer_id)
}

pub fn state_of(peer_id: &str) -> SyncState {
    states().lock().get(peer_id).cloned().unwrap_or_default()
}

fn set_enabled(peer_id: &str, enabled: bool) {
    let mut data = stored().lock();
    data.peers.retain(|id| id != peer_id);
    if enabled {
        data.peers.push(peer_id.to_string());
    }
    save(&data);
}

fn enqueue(job: Job) {
    let queue = queue();
    let mut jobs = queue.jobs.lock();
    if !jobs.contains(&job) {
        jobs.push_back(job);
    }
    queue.signal.notify_one();
}

pub fn schedule(online: &[Peer]) {
    for peer in online {
        if is_enabled(&peer.id) && peer.can("download") && !state_of(&peer.id).running {
            enqueue(Job::Peer(peer.id.clone()));
        }
    }
}

fn worker() {
    loop {
        let job = {
            let queue = queue();
            let mut jobs = queue.jobs.lock();
            loop {
                if let Some(job) = jobs.pop_front() {
                    break job;
                }
                queue.signal.wait(&mut jobs);
            }
        };
        let peer_id = job_peer(&job).to_string();
        let Some(peer) = peers::find(&peer_id) else {
            log::info!("peer sync: {peer_id} is offline, skipped");
            continue;
        };
        match job {
            Job::Peer(_) => run(&peer, None),
            Job::Album(_, album_id) => run(&peer, Some(album_id)),
            Job::Push(_, album_id) => push_album(&peer, album_id),
            Job::Delete(_, album_id) => delete_album(&peer, album_id),
        }
    }
}

fn update_state(peer_id: &str, change: impl FnOnce(&mut SyncState)) {
    let mut guard = states().lock();
    change(guard.entry(peer_id.to_string()).or_default());
}

fn text_of(row: &Map<String, Value>, field: &str) -> String {
    row.get(field).and_then(Value::as_str).unwrap_or("").to_string()
}

fn group_key(artist: &str, album: &str, title: &str) -> String {
    format!("{}|{}|{}", db::normalize(&[artist.trim()]), db::normalize(&[album.trim()]), db::normalize(&[title.trim()]))
}

fn pulled_key(row: &Map<String, Value>) -> String {
    let duration = row.get("duration").and_then(Value::as_f64).unwrap_or(0.0).round() as i64;
    format!("{}|{duration}", group_key(&text_of(row, "artist"), &text_of(row, "album"), &text_of(row, "title")))
}

fn local_index() -> Result<HashMap<String, Vec<f64>>, ApiError> {
    let conn = db::connect()?;
    let rows = db::query(&conn, "SELECT t.artist, a.title AS album, t.title, t.duration FROM tracks t JOIN albums a ON a.id = t.album_id", [])?;
    let mut index: HashMap<String, Vec<f64>> = HashMap::new();
    for row in rows {
        let key = group_key(&text_of(&row, "artist"), &text_of(&row, "album"), &text_of(&row, "title"));
        index.entry(key).or_default().push(row.get("duration").and_then(Value::as_f64).unwrap_or(0.0));
    }
    Ok(index)
}

fn is_present(index: &HashMap<String, Vec<f64>>, row: &Map<String, Value>) -> bool {
    let key = group_key(&text_of(row, "artist"), &text_of(row, "album"), &text_of(row, "title"));
    let duration = row.get("duration").and_then(Value::as_f64).unwrap_or(0.0);
    index.get(&key).is_some_and(|known| known.iter().any(|length| *length <= 0.0 || duration <= 0.0 || (length - duration).abs() <= DURATION_TOLERANCE))
}

fn wanted(manifest: &Value, album: Option<i64>, peer_id: &str) -> Result<Vec<Map<String, Value>>, ApiError> {
    let index = local_index()?;
    let pulled: HashSet<String> = stored().lock().pulled.get(peer_id).map(|keys| keys.iter().cloned().collect()).unwrap_or_default();
    let rows = manifest.get("tracks").and_then(Value::as_array).cloned().unwrap_or_default();
    let mut result = Vec::new();
    for row in rows.into_iter().filter_map(|row| row.as_object().cloned()) {
        let duplicate = row.get("duplicate_of").is_some_and(|field| !field.is_null());
        let clip = row.get("clip").and_then(Value::as_bool).unwrap_or(false);
        let album_id = row.get("album_id").and_then(Value::as_i64);
        let selected = album.is_none_or(|wanted| album_id == Some(wanted));
        if duplicate || clip || !selected || is_present(&index, &row) {
            continue;
        }
        if album.is_none() && pulled.contains(&pulled_key(&row)) {
            continue;
        }
        result.push(row);
    }
    Ok(result)
}

fn safe_name(text: &str) -> String {
    let cleaned: String = text.chars().map(|ch| if matches!(ch, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || ch.is_control() { '_' } else { ch }).collect();
    let trimmed = cleaned.trim().trim_matches('.').trim().to_string();
    if trimmed.is_empty() {
        return "Unknown".to_string();
    }
    trimmed.chars().take(120).collect()
}

fn safe_relative(raw: &str) -> Option<PathBuf> {
    let path = FsPath::new(raw);
    if raw.trim().is_empty() || path.is_absolute() {
        return None;
    }
    let mut result = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(part) => result.push(part),
            Component::CurDir => {}
            _ => return None,
        }
    }
    if result.as_os_str().is_empty() {
        return None;
    }
    Some(result)
}

fn unique(path: PathBuf) -> PathBuf {
    if !path.exists() {
        return path;
    }
    let stem = path.file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default();
    let suffix = path.extension().map(|ext| format!(".{}", ext.to_string_lossy())).unwrap_or_default();
    let parent = path.parent().map(FsPath::to_path_buf).unwrap_or_default();
    let mut counter = 2;
    loop {
        let candidate = parent.join(format!("{stem} ({counter}){suffix}"));
        if !candidate.exists() {
            return candidate;
        }
        counter += 1;
    }
}

fn target_path(row: &Map<String, Value>) -> PathBuf {
    let music = &settings().music_dir;
    let cue = row.get("cue").and_then(Value::as_bool).unwrap_or(false);
    let relative = row.get("rel_path").and_then(Value::as_str).and_then(safe_relative);
    if let (false, Some(relative)) = (cue, relative) {
        return unique(music.join(relative));
    }
    let artist = {
        let album_artist = text_of(row, "album_artist");
        if album_artist.trim().is_empty() { text_of(row, "artist") } else { album_artist }
    };
    let album = text_of(row, "album");
    let format = text_of(row, "format").to_lowercase();
    let extension = if cue || format.is_empty() { "flac".to_string() } else { format };
    let number = row.get("track_no").and_then(Value::as_i64).map(|number| format!("{number:02} - ")).unwrap_or_default();
    let name = safe_name(&format!("{number}{}", text_of(row, "title")));
    unique(music.join(safe_name(&artist)).join(safe_name(&album)).join(format!("{name}.{extension}")))
}

fn client() -> reqwest::blocking::Client {
    reqwest::blocking::Client::builder()
        .connect_timeout(Duration::from_secs(5))
        .timeout(Duration::from_secs(30 * 60))
        .build()
        .unwrap_or_else(|_| reqwest::blocking::Client::new())
}

fn download(client: &reqwest::blocking::Client, peer: &Peer, url: &str, target: &FsPath) -> anyhow::Result<()> {
    let mut response = peers::authorized(client.get(url), &peer.id).send()?;
    if !response.status().is_success() {
        anyhow::bail!("HTTP {}", response.status());
    }
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let partial = target.with_extension(format!("{}.part", target.extension().map(|ext| ext.to_string_lossy().into_owned()).unwrap_or_default()));
    let result = (|| -> anyhow::Result<()> {
        let mut file = Abortable { file: std::fs::File::create(&partial)?, peer_id: &peer.id };
        response.copy_to(&mut file)?;
        file.flush()?;
        Ok(())
    })();
    if let Err(error) = result {
        let _ = std::fs::remove_file(&partial);
        return Err(error);
    }
    std::fs::rename(&partial, target)?;
    Ok(())
}

struct Abortable<'a> {
    file: std::fs::File,
    peer_id: &'a str,
}

impl Write for Abortable<'_> {
    fn write(&mut self, buffer: &[u8]) -> std::io::Result<usize> {
        if is_cancelled(self.peer_id) {
            return Err(std::io::Error::other("cancelled"));
        }
        self.file.write(buffer)
    }

    fn flush(&mut self) -> std::io::Result<()> {
        self.file.flush()
    }
}

fn has_folder_cover(directory: &FsPath) -> bool {
    ["cover.jpg", "cover.jpeg", "cover.png", "cover.webp", "folder.jpg", "folder.png"].iter().any(|name| directory.join(name).exists())
}

fn fetch_cover(client: &reqwest::blocking::Client, peer: &Peer, album_id: i64, directory: &FsPath) {
    if has_folder_cover(directory) {
        return;
    }
    let url = format!("{}/api/sync/album/{album_id}/cover", peer.base_url);
    let bytes = match peers::authorized(client.get(&url), &peer.id).send().and_then(reqwest::blocking::Response::error_for_status).and_then(|response| response.bytes()) {
        Ok(bytes) => bytes,
        Err(error) => {
            log::debug!("peer sync: cover {url}: {error}");
            return;
        }
    };
    let extension = match covers::sniff_media_type(&bytes) {
        "image/png" => "png",
        "image/webp" => "webp",
        _ => "jpg",
    };
    if let Err(error) = std::fs::write(directory.join(format!("cover.{extension}")), &bytes) {
        log::warn!("peer sync: cover write: {error}");
    }
}

fn remember(peer_id: &str, key: String) {
    let mut data = stored().lock();
    let keys = data.pulled.entry(peer_id.to_string()).or_default();
    if !keys.contains(&key) {
        keys.push(key);
    }
    save(&data);
}

fn rescan() {
    for _ in 0..600 {
        if !scanner::is_running() {
            break;
        }
        std::thread::sleep(Duration::from_secs(1));
    }
    scanner::scan_in_background(false);
}

fn run(peer: &Peer, album: Option<i64>) {
    if !peer.can("download") {
        update_state(&peer.id, |state| state.last_error = Some("the device did not allow downloading".into()));
        return;
    }
    let manifest = match peers::fetch_manifest(&peer.base_url, &peer.id) {
        Ok(manifest) => manifest,
        Err(error) => {
            update_state(&peer.id, |state| state.last_error = Some(error));
            return;
        }
    };
    let rows = match wanted(&manifest, album, &peer.id) {
        Ok(rows) => rows,
        Err(error) => {
            update_state(&peer.id, |state| state.last_error = Some(error.detail));
            return;
        }
    };
    let total = rows.len() as u64;
    cancelled().lock().remove(&peer.id);
    update_state(&peer.id, |state| {
        state.running = total > 0;
        state.done = 0;
        state.total = total;
        state.current.clear();
        state.downloaded = 0;
        state.errors = 0;
        state.last_error = None;
        state.cancelled = false;
        state.mode = "pull".into();
    });
    if total == 0 {
        update_state(&peer.id, |state| state.last_sync = db::now() as u64);
        return;
    }
    log::info!("peer sync: {} tracks to pull from {} ({})", total, peer.name, peer.base_url);
    let client = client();
    let mut covered: HashSet<PathBuf> = HashSet::new();
    let mut downloaded = 0u64;
    for (index, row) in rows.iter().enumerate() {
        if stop(peer, total) {
            if downloaded > 0 {
                rescan();
            }
            return;
        }
        let title = text_of(row, "title");
        update_state(&peer.id, |state| {
            state.done = index as u64;
            state.current = title.clone();
        });
        let Some(id) = row.get("id").and_then(Value::as_i64) else {
            continue;
        };
        let target = target_path(row);
        let url = format!("{}/api/sync/track/{id}/file?download=1", peer.base_url);
        match download(&client, peer, &url, &target) {
            Err(_) if is_cancelled(&peer.id) => {}
            Ok(()) => {
                downloaded += 1;
                remember(&peer.id, pulled_key(row));
                let has_cover = row.get("has_cover").and_then(Value::as_i64) == Some(1);
                if let (true, Some(directory), Some(album_id)) = (has_cover, target.parent(), row.get("album_id").and_then(Value::as_i64)) {
                    if covered.insert(directory.to_path_buf()) {
                        fetch_cover(&client, peer, album_id, directory);
                    }
                }
            }
            Err(error) => {
                log::warn!("peer sync: {title}: {error:#}");
                update_state(&peer.id, |state| {
                    state.errors += 1;
                    state.last_error = Some(format!("{title}: {error}"));
                });
            }
        }
        update_state(&peer.id, |state| state.downloaded = downloaded);
    }
    update_state(&peer.id, |state| {
        state.running = false;
        state.done = total;
        state.current.clear();
        state.last_sync = db::now() as u64;
    });
    if downloaded > 0 {
        rescan();
    }
}

fn begin(peer: &Peer, mode: &str, total: u64) {
    cancelled().lock().remove(&peer.id);
    update_state(&peer.id, |state| {
        state.cancelled = false;
        state.running = total > 0;
        state.done = 0;
        state.total = total;
        state.current.clear();
        state.downloaded = 0;
        state.errors = 0;
        state.last_error = None;
        state.mode = mode.into();
    });
}

fn finish(peer: &Peer, total: u64) {
    update_state(&peer.id, |state| {
        state.running = false;
        state.done = total;
        state.current.clear();
        state.last_sync = db::now() as u64;
    });
}

fn fail(peer: &Peer, title: &str, error: String) {
    log::warn!("peer sync: {title}: {error}");
    update_state(&peer.id, |state| {
        state.errors += 1;
        state.last_error = Some(if title.is_empty() { error } else { format!("{title}: {error}") });
    });
}

fn push_album(peer: &Peer, album_id: i64) {
    let rows = match db::connect().map_err(ApiError::from).and_then(|conn| {
        db::query(
            &conn,
            "SELECT t.id, t.title, t.artist, a.title AS album, a.artist_credit AS album_artist, a.year, t.track_no, t.disc_no, t.duration, t.format
             FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.album_id = ? AND t.duplicate_of IS NULL ORDER BY t.disc_no, t.track_no",
            [album_id],
        )
        .map_err(ApiError::from)
    }) {
        Ok(rows) => rows,
        Err(error) => {
            fail(peer, "", error.detail);
            return;
        }
    };
    let total = rows.len() as u64;
    begin(peer, "push", total);
    let client = peers::http_client(Duration::from_secs(30 * 60));
    let mut sent = 0u64;
    let mut cover_sent = false;
    for (index, row) in rows.iter().enumerate() {
        if stop(peer, total) {
            peers::request_refresh();
            return;
        }
        let title = text_of(row, "title");
        update_state(&peer.id, |state| {
            state.done = index as u64;
            state.current = title.clone();
        });
        let Some(track_id) = row.get("id").and_then(Value::as_i64) else {
            continue;
        };
        let source = match crate::stream::load_track(track_id).and_then(|track| {
            if track.start.is_some() { crate::stream::segment_file(&track) } else { Ok(track.file.clone()) }
        }) {
            Ok(source) => source,
            Err(error) => {
                fail(peer, &title, error.detail);
                continue;
            }
        };
        let artist = {
            let album_artist = text_of(row, "album_artist");
            if album_artist.trim().is_empty() { text_of(row, "artist") } else { album_artist }
        };
        let directory = format!("{}/{}", safe_name(&artist), safe_name(&text_of(row, "album")));
        let filename = source.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_else(|| format!("{}.flac", safe_name(&title)));
        let mut query: Vec<(String, String)> = vec![
            ("filename".into(), filename),
            ("title".into(), title.clone()),
            ("artist".into(), text_of(row, "artist")),
            ("album".into(), text_of(row, "album")),
            ("album_artist".into(), text_of(row, "album_artist")),
            ("directory".into(), directory.clone()),
        ];
        for field in ["year", "track_no", "disc_no", "duration"] {
            if let Some(number) = row.get(field).filter(|item| !item.is_null()) {
                query.push((field.into(), number.to_string()));
            }
        }
        let result = std::fs::File::open(&source).map_err(anyhow::Error::from).and_then(|file| {
            let response = peers::authorized(client.post(format!("{}/api/peer/upload", peer.base_url)).query(&query).body(file), &peer.id).send()?;
            if !response.status().is_success() {
                anyhow::bail!("HTTP {}", response.status());
            }
            Ok(())
        });
        match result {
            Ok(()) => {
                sent += 1;
                if !cover_sent {
                    cover_sent = true;
                    push_cover(&client, peer, album_id, &directory);
                }
            }
            Err(error) => fail(peer, &title, format!("{error:#}")),
        }
        update_state(&peer.id, |state| state.downloaded = sent);
    }
    finish(peer, total);
    peers::request_refresh();
}

fn push_cover(client: &reqwest::blocking::Client, peer: &Peer, album_id: i64, directory: &str) {
    let Ok(bytes) = std::fs::read(covers::cover_path(album_id)) else {
        return;
    };
    let filename = match covers::sniff_media_type(&bytes) {
        "image/png" => "cover.png",
        "image/webp" => "cover.webp",
        _ => "cover.jpg",
    };
    let request = client.post(format!("{}/api/peer/upload-cover", peer.base_url)).query(&[("directory", directory), ("filename", filename)]).body(bytes);
    if let Err(error) = peers::authorized(request, &peer.id).send() {
        log::debug!("peer sync: cover upload: {error}");
    }
}

fn delete_album(peer: &Peer, album_id: i64) {
    let manifest = match peers::fetch_manifest(&peer.base_url, &peer.id) {
        Ok(manifest) => manifest,
        Err(error) => {
            fail(peer, "", error);
            return;
        }
    };
    let rows: Vec<Map<String, Value>> = manifest
        .get("tracks")
        .and_then(Value::as_array)
        .map(|tracks| tracks.iter().filter_map(|row| row.as_object().cloned()).filter(|row| row.get("album_id").and_then(Value::as_i64) == Some(album_id)).collect())
        .unwrap_or_default();
    let total = rows.len() as u64;
    begin(peer, "delete", total);
    let client = peers::http_client(Duration::from_secs(60));
    let mut deleted = 0u64;
    for (index, row) in rows.iter().enumerate() {
        if stop(peer, total) {
            peers::request_refresh();
            return;
        }
        let title = text_of(row, "title");
        update_state(&peer.id, |state| {
            state.done = index as u64;
            state.current = title.clone();
        });
        let Some(track_id) = row.get("id").and_then(Value::as_i64) else {
            continue;
        };
        let request = client.post(format!("{}/api/sync/delete/track/{track_id}", peer.base_url));
        match peers::authorized(request, &peer.id).send() {
            Ok(response) if response.status().is_success() || response.status() == reqwest::StatusCode::NOT_FOUND => deleted += 1,
            Ok(response) => fail(peer, &title, format!("HTTP {}", response.status())),
            Err(error) => fail(peer, &title, error.to_string()),
        }
        update_state(&peer.id, |state| state.downloaded = deleted);
    }
    finish(peer, total);
    peers::request_refresh();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn relative_paths_cannot_escape_music_dir() {
        assert_eq!(safe_relative("Artist/Album/01.flac"), Some(PathBuf::from("Artist/Album/01.flac")));
        assert_eq!(safe_relative("../etc/passwd"), None);
        assert_eq!(safe_relative("/etc/passwd"), None);
        assert_eq!(safe_relative("Artist/../../x.mp3"), None);
        assert_eq!(safe_relative(""), None);
    }

    #[test]
    fn names_are_sanitized() {
        assert_eq!(safe_name("AC/DC: Live?"), "AC_DC_ Live_");
        assert_eq!(safe_name("  ..  "), "Unknown");
    }

    #[test]
    fn presence_uses_duration_tolerance() {
        let mut index = HashMap::new();
        index.insert(group_key("A", "Al", "Song"), vec![200.0]);
        let near = json!({"artist": "a", "album": "AL", "title": "song", "duration": 202.0});
        let far = json!({"artist": "a", "album": "AL", "title": "song", "duration": 220.0});
        assert!(is_present(&index, near.as_object().unwrap()));
        assert!(!is_present(&index, far.as_object().unwrap()));
    }
}
