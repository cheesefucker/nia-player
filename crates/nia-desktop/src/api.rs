use nia_core::ytmusic::RadioMood;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use anyhow::{Context as _, anyhow};
use parking_lot::Mutex;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct PeerOrigin {
    pub peer_id: String,
    pub peer_name: String,
    pub url: String,
    pub auth: String,
}

impl PeerOrigin {
    pub fn link(&self, path: &str) -> String {
        let base = format!("{}{path}", self.url.trim_end_matches('/'));
        if self.auth.is_empty() {
            return base;
        }
        let separator = if path.contains('?') { '&' } else { '?' };
        format!("{base}{separator}pa={}", encode(&self.auth))
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct Track {
    pub id: i64,
    pub source: Option<String>,
    pub video_id: Option<String>,
    pub thumbnail: Option<String>,
    pub ytm_album_id: Option<String>,
    pub ytm_artist_id: Option<String>,
    pub bit_depth: Option<i64>,
    pub title: String,
    pub artist: String,
    pub track_no: Option<i64>,
    pub disc_no: Option<i64>,
    pub duration: Option<f64>,
    pub format: String,
    pub bitrate: Option<i64>,
    pub sample_rate: Option<i64>,
    pub album_id: i64,
    pub album: String,
    pub has_cover: i64,
    pub cover_v: Option<String>,
    pub album_artist_id: i64,
    pub album_artist: String,
    pub origin: Option<PeerOrigin>,
}

impl Track {
    pub fn is_youtube(&self) -> bool {
        self.source.as_deref() == Some("youtube")
    }

    pub fn key(&self) -> String {
        match (&self.video_id, self.is_youtube()) {
            (Some(video_id), true) => format!("yt:{video_id}"),
            _ => format!("local:{}", self.id),
        }
    }

    pub fn cover(&self) -> Option<String> {
        if self.is_youtube() {
            return remote_image(self.thumbnail.as_deref());
        }
        if self.has_cover != 0 {
            if let Some(origin) = &self.origin {
                return Some(origin.link(&format!("/api/sync/album/{}/cover", self.album_id)));
            }
            return cover_url(self.album_id, self.cover_v.as_deref());
        }
        None
    }

    pub fn stream_path(&self, quality: &str) -> String {
        if let (true, Some(video_id)) = (self.is_youtube(), &self.video_id) {
            return format!("/api/youtube/{video_id}/stream");
        }
        if let Some(origin) = &self.origin {
            return origin.link(&format!("/api/sync/track/{}/file", self.id));
        }
        format!("/api/tracks/{}/stream?quality={quality}", self.id)
    }

    pub fn quality(&self) -> String {
        if self.is_youtube() {
            return "YouTube".into();
        }
        let mut parts = vec![self.format.to_uppercase()];
        if let Some(depth) = self.bit_depth.filter(|depth| *depth > 16) {
            parts.push(format!("{depth} bit"));
        }
        if let Some(rate) = self.sample_rate {
            parts.push(format!("{} kHz", format!("{:.1}", rate as f64 / 1000.0).replace(".0", "")));
        }
        if let Some(bitrate) = self.bitrate {
            parts.push(format!("{bitrate} kbps"));
        }
        parts.join(" · ")
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Album {
    pub id: i64,
    pub title: String,
    pub year: Option<i64>,
    pub has_cover: i64,
    pub cover_v: Option<String>,
    pub added_at: f64,
    pub artist_id: i64,
    pub artist: String,
    pub track_count: i64,
    pub duration: f64,
    pub edition_count: Option<i64>,
    pub origin: Option<PeerOrigin>,
}

impl Album {
    pub fn cover(&self) -> Option<String> {
        if self.has_cover != 0 {
            if let Some(origin) = &self.origin {
                return Some(origin.link(&format!("/api/sync/album/{}/cover", self.id)));
            }
            return cover_url(self.id, self.cover_v.as_deref());
        }
        None
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ArtistRef {
    pub id: i64,
    pub name: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Edition {
    pub id: i64,
    pub title: String,
    pub year: Option<i64>,
    pub is_primary: i64,
    pub track_count: i64,
    pub formats: Option<String>,
    pub bit_depth: Option<i64>,
    pub sample_rate: Option<i64>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct AlbumDetails {
    #[serde(flatten)]
    pub album: Album,
    pub tracks: Vec<Track>,
    pub artists: Vec<ArtistRef>,
    pub editions: Vec<Edition>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Artist {
    pub id: i64,
    pub name: String,
    pub album_count: Option<i64>,
    pub cover_album_id: Option<i64>,
    pub cover_v: Option<String>,
    pub has_photo: Option<bool>,
    pub origin: Option<PeerOrigin>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PeerInfo {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub track_count: i64,
    pub album_count: i64,
    pub last_seen: i64,
    pub last_error: Option<String>,
    pub sync: bool,
    pub sync_state: PeerSyncState,
    pub online: bool,
    pub library: bool,
    pub permissions: Vec<String>,
    pub proposed: Option<Vec<String>>,
    pub offered: Option<Vec<String>>,
    pub paired_at: i64,
}

impl PeerInfo {
    pub fn can(&self, permission: &str) -> bool {
        self.permissions.iter().any(|item| item == permission)
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct NearbyDevice {
    pub id: String,
    pub name: String,
    pub base_url: String,
    pub pairable: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PairingRequest {
    pub request_id: String,
    pub id: String,
    pub name: String,
    pub url: String,
    pub code: String,
    pub offered: Vec<String>,
    pub expires_in: u64,
    pub known: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PendingPairings {
    pub requests: Vec<PairingRequest>,
    pub changes: Vec<PermissionChange>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PermissionChange {
    pub id: String,
    pub name: String,
    pub offered: Vec<String>,
    pub permissions: Vec<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct OutgoingPairing {
    pub pairing_id: String,
    pub id: String,
    pub name: String,
    pub url: String,
    pub code: String,
    pub state: String,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct OutgoingPairings {
    pub pairings: Vec<OutgoingPairing>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PeerSyncState {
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

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct SyncPreview {
    pub tracks: u64,
    pub bytes: u64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct PeersData {
    pub own_id: String,
    pub own_name: String,
    pub scanning: bool,
    pub lan_open: bool,
    pub devices: Vec<PeerInfo>,
    pub nearby: Vec<NearbyDevice>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ArtistDetails {
    pub id: i64,
    pub name: String,
    pub mbid: Option<String>,
    pub albums: Vec<Album>,
    pub appears_on: Vec<Album>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ExternalRelease {
    pub id: String,
    pub title: String,
    #[serde(rename = "type")]
    pub kind: Option<String>,
    pub year: Option<i64>,
    pub owned: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Link {
    pub label: String,
    pub url: String,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Bio {
    pub text: String,
    pub url: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ArtistExternal {
    pub available: bool,
    #[serde(rename = "type")]
    pub kind: Option<String>,
    pub country: Option<String>,
    pub begin: Option<i64>,
    pub end: Option<i64>,
    pub genres: Vec<String>,
    pub links: Vec<Link>,
    pub bio: Option<Bio>,
    pub releases: Vec<ExternalRelease>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct SearchResult {
    pub artists: Vec<Artist>,
    pub albums: Vec<Album>,
    pub tracks: Vec<Track>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Stats {
    pub artists: i64,
    pub albums: i64,
    pub tracks: i64,
    pub duplicates: i64,
    pub duration: f64,
    pub size: f64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ScanStatus {
    pub running: bool,
    pub finished_at: Option<f64>,
    pub processed: i64,
    pub total: i64,
    pub added: i64,
    pub updated: i64,
    pub removed: i64,
    pub errors: Vec<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct MbStatus {
    pub running: bool,
    pub processed: i64,
    pub total: i64,
    pub matched: i64,
    pub albums: i64,
    pub checked: i64,
    pub errors: Vec<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Download {
    pub id: i64,
    pub source: String,
    pub title: String,
    pub status: String,
    pub progress: f64,
    pub size: Option<f64>,
    pub speed: Option<f64>,
    pub eta: Option<f64>,
    pub error: Option<String>,
    pub library_dir: Option<String>,
    pub created_at: f64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ServiceStatus {
    pub ok: bool,
    pub version: Option<String>,
    pub error: Option<String>,
    pub connected: Option<bool>,
    pub logged_in: Option<bool>,
    pub connecting: Option<bool>,
    pub state: Option<String>,
    pub username: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct SourcesStatus {
    pub qbittorrent: ServiceStatus,
    pub soulseek: Option<ServiceStatus>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct SoulseekCandidate {
    pub username: String,
    pub directory: String,
    pub name: String,
    pub parent: String,
    pub track_count: i64,
    pub size: f64,
    pub duration: f64,
    pub format: String,
    pub bitrate: Option<i64>,
    pub bit_depth: Option<i64>,
    pub sample_rate: Option<i64>,
    pub free_slot: bool,
    pub upload_speed: f64,
    pub queue_length: i64,
    pub tracks: Vec<String>,
    pub score: f64,
    pub in_library: bool,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct SoulseekSearch {
    pub id: String,
    pub complete: bool,
    pub response_count: i64,
    pub results: Vec<SoulseekCandidate>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct YtmArtistCard {
    pub browse_id: String,
    pub name: String,
    pub thumbnail: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct YtmAlbumCard {
    pub browse_id: String,
    pub title: String,
    pub artist: String,
    pub year: Option<String>,
    #[serde(rename = "type")]
    pub kind: Option<String>,
    pub thumbnail: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct YtmSearch {
    pub artists: Vec<YtmArtistCard>,
    pub albums: Vec<YtmAlbumCard>,
    pub songs: Vec<Track>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct YtmArtist {
    pub browse_id: String,
    pub name: String,
    pub description: Option<String>,
    pub thumbnail: Option<String>,
    pub monthly_listeners: Option<String>,
    pub albums: Vec<YtmAlbumCard>,
    pub singles: Vec<YtmAlbumCard>,
    pub songs: Vec<Track>,
    pub related: Vec<YtmArtistCard>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct YtmAlbum {
    pub browse_id: String,
    pub title: String,
    #[serde(rename = "type")]
    pub kind: Option<String>,
    pub year: Option<String>,
    pub artist: String,
    pub artist_browse_id: Option<String>,
    pub thumbnail: Option<String>,
    pub duration: Option<f64>,
    pub tracks: Vec<Track>,
    pub local_count: i64,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Radio {
    pub video_id: Option<String>,
    pub tracks: Vec<Track>,
    pub moods: Vec<RadioMood>,
    pub mood: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct ArtistTop {
    pub titles: Vec<String>,
}

pub fn peer_album_tracks(manifest: &Value, album_id: i64, origin: &PeerOrigin) -> Vec<Track> {
    let mut tracks = Vec::new();
    let Some(rows) = manifest.get("tracks").and_then(Value::as_array) else {
        return tracks;
    };
    for row in rows {
        if row.get("album_id").and_then(Value::as_i64) != Some(album_id) {
            continue;
        }
        if !row.get("duplicate_of").map_or(true, Value::is_null) {
            continue;
        }
        if let Ok(mut track) = serde_json::from_value::<Track>(row.clone()) {
            track.origin = Some(origin.clone());
            tracks.push(track);
        }
    }
    tracks.sort_by_key(|track| (track.disc_no.unwrap_or(1), track.track_no.unwrap_or(0)));
    tracks
}

pub fn cover_url(album_id: i64, version: Option<&str>) -> Option<String> {
    if album_id <= 0 {
        return None;
    }
    Some(match version {
        Some(version) => format!("/api/albums/{album_id}/cover?v={version}"),
        None => format!("/api/albums/{album_id}/cover"),
    })
}

pub fn remote_image(url: Option<&str>) -> Option<String> {
    url.filter(|url| !url.is_empty()).map(|url| format!("/api/ytm/image?url={}", urlencoding::encode(url)))
}

pub fn encode(text: &str) -> String {
    urlencoding::encode(text).into_owned()
}

#[derive(Clone)]
pub struct Api {
    base: Arc<Mutex<String>>,
    http: reqwest::blocking::Client,
}

impl Api {
    pub fn new(base: &str) -> Api {
        let http = reqwest::blocking::Client::builder().connect_timeout(Duration::from_secs(5)).timeout(Duration::from_secs(120)).build().expect("http client");
        Api { base: Arc::new(Mutex::new(base.trim_end_matches('/').to_string())), http }
    }

    pub fn base(&self) -> String {
        self.base.lock().clone()
    }

    pub fn url(&self, path: &str) -> String {
        if path.starts_with("http://") || path.starts_with("https://") {
            return path.to_string();
        }
        format!("{}{}", self.base.lock(), path)
    }

    fn check(response: reqwest::blocking::Response) -> anyhow::Result<reqwest::blocking::Response> {
        let status = response.status();
        if status.is_success() {
            return Ok(response);
        }
        let body: Value = response.json().unwrap_or(Value::Null);
        let detail = match &body["detail"] {
            Value::String(text) => text.clone(),
            Value::Null => status.to_string(),
            other => other.to_string(),
        };
        Err(anyhow!(crate::i18n::tm(&detail)))
    }

    pub fn get<T: DeserializeOwned>(&self, path: &str) -> anyhow::Result<T> {
        let response = self.http.get(self.url(path)).send().with_context(|| format!("GET {path}"))?;
        Ok(Self::check(response)?.json()?)
    }

    pub fn bytes(&self, path: &str) -> anyhow::Result<Vec<u8>> {
        let response = self.http.get(self.url(path)).send()?;
        Ok(Self::check(response)?.bytes()?.to_vec())
    }

    pub fn post<T: DeserializeOwned>(&self, path: &str, body: Option<Value>) -> anyhow::Result<T> {
        let mut request = self.http.post(self.url(path));
        if let Some(body) = body {
            request = request.json(&body);
        }
        let response = request.send().with_context(|| format!("POST {path}"))?;
        Ok(Self::check(response)?.json()?)
    }

    pub fn delete(&self, path: &str) -> anyhow::Result<Value> {
        let response = self.http.delete(self.url(path)).send()?;
        Ok(Self::check(response)?.json()?)
    }

    pub fn upload(&self, path: &str, file: &std::path::Path) -> anyhow::Result<Value> {
        let form = reqwest::blocking::multipart::Form::new().file("file", file)?;
        let response = self.http.post(self.url(path)).multipart(form).send()?;
        Ok(Self::check(response)?.json()?)
    }

    pub fn health(&self) -> bool {
        self.http.get(self.url("/api/health")).timeout(Duration::from_secs(2)).send().map(|response| response.status().is_success()).unwrap_or(false)
    }
}

pub enum Remote<T> {
    Loading,
    Ready(T),
    Failed(String),
}

pub struct Fetch<T> {
    slot: Arc<Mutex<Remote<T>>>,
    busy: Arc<AtomicBool>,
}

impl<T> Clone for Fetch<T> {
    fn clone(&self) -> Self {
        Fetch { slot: self.slot.clone(), busy: self.busy.clone() }
    }
}

impl<T: Send + 'static> Fetch<T> {
    pub fn spawn(ctx: &egui::Context, job: impl FnOnce() -> anyhow::Result<T> + Send + 'static) -> Fetch<T> {
        let fetch = Fetch { slot: Arc::new(Mutex::new(Remote::Loading)), busy: Arc::new(AtomicBool::new(false)) };
        fetch.reload(ctx, job);
        fetch
    }

    pub fn reload(&self, ctx: &egui::Context, job: impl FnOnce() -> anyhow::Result<T> + Send + 'static) {
        self.busy.store(true, Ordering::Release);
        let target = self.slot.clone();
        let busy = self.busy.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            let result = match job() {
                Ok(data) => Remote::Ready(data),
                Err(error) => Remote::Failed(format!("{error:#}")),
            };
            *target.lock() = result;
            busy.store(false, Ordering::Release);
            ctx.request_repaint();
        });
    }

    pub fn is_loading(&self) -> bool {
        matches!(*self.slot.lock(), Remote::Loading)
    }

    pub fn is_busy(&self) -> bool {
        self.busy.load(Ordering::Acquire)
    }
}

impl<T: Clone + Send + 'static> Fetch<T> {
    pub fn get(&self) -> Option<T> {
        match &*self.slot.lock() {
            Remote::Ready(data) => Some(data.clone()),
            _ => None,
        }
    }

    pub fn error(&self) -> Option<String> {
        match &*self.slot.lock() {
            Remote::Failed(error) => Some(error.clone()),
            _ => None,
        }
    }
}

pub fn format_duration(seconds: Option<f64>) -> String {
    let Some(seconds) = seconds.filter(|seconds| seconds.is_finite() && *seconds > 0.0) else {
        return "0:00".into();
    };
    let total = seconds as i64;
    let hours = total / 3600;
    let minutes = (total % 3600) / 60;
    let rest = total % 60;
    if hours > 0 {
        return format!("{hours}:{minutes:02}:{rest:02}");
    }
    format!("{minutes}:{rest:02}")
}

pub fn format_long_duration(seconds: f64) -> String {
    let hours = (seconds / 3600.0).floor() as i64;
    let minutes = ((seconds % 3600.0) / 60.0).round() as i64;
    if hours > 0 {
        return crate::i18n::tf("{} ч {} мин", &[&hours, &minutes]);
    }
    crate::i18n::tf("{} мин", &[&minutes])
}

pub fn format_bytes(bytes: Option<f64>) -> String {
    let Some(mut size) = bytes.filter(|bytes| *bytes > 0.0) else {
        return crate::i18n::tf("{} Б", &[&0]);
    };
    let units = [crate::i18n::t("Б"), crate::i18n::t("КБ"), crate::i18n::t("МБ"), crate::i18n::t("ГБ"), crate::i18n::t("ТБ")];
    let mut unit = 0;
    while size >= 1024.0 && unit < units.len() - 1 {
        size /= 1024.0;
        unit += 1;
    }
    if size >= 100.0 || unit == 0 {
        return format!("{size:.0} {}", units[unit]);
    }
    format!("{size:.1} {}", units[unit])
}
