use std::sync::LazyLock;
use std::time::Duration;

use axum::body::Body;
use axum::extract::{Path, Query};
use axum::http::{HeaderMap, HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use rusqlite::Connection;
use rusqlite::types::Value as SqlValue;
use serde::Deserialize;
use serde_json::{Map, Value, json};
use sha1::{Digest, Sha1};

use nia_core::config::settings;
use nia_core::db;
use nia_core::sources::youtube;

use crate::error::{ApiError, ApiResult, blocking, json};
use crate::files::bytes_response;
use crate::library::{TRACK_COLUMNS, TRACK_FROM};

const PASS_HEADERS: [&str; 4] = ["content-length", "content-range", "accept-ranges", "content-type"];
const IMAGE_HOSTS: [&str; 3] = [".googleusercontent.com", ".ytimg.com", ".ggpht.com"];

static HTTP: LazyLock<reqwest::Client> =
    LazyLock::new(|| reqwest::Client::builder().connect_timeout(Duration::from_secs(30)).read_timeout(Duration::from_secs(60)).build().expect("http client"));

pub fn routes() -> Router {
    Router::new()
        .route("/api/radio", post(start_radio))
        .route("/api/youtube/{id}/stream", get(youtube_stream))
        .route("/api/youtube/download", post(youtube_download))
        .route("/api/ytm/search", get(ytm_search))
        .route("/api/ytm/artist/{id}", get(ytm_artist))
        .route("/api/ytm/album/{id}", get(ytm_album))
        .route("/api/ytm/album/{id}/download", post(ytm_album_download))
        .route("/api/ytm/image", get(ytm_image))
}

pub fn local_query(conn: &Connection, words: &[String]) -> Vec<Map<String, Value>> {
    let clause = words.iter().map(|_| "t.search LIKE ?").collect::<Vec<_>>().join(" AND ");
    let args: Vec<SqlValue> = words.iter().map(|word| SqlValue::Text(format!("%{word}%"))).collect();
    let sql = format!("SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL AND {clause} LIMIT 20");
    db::query(conn, &sql, rusqlite::params_from_iter(args)).unwrap_or_default()
}

fn upstream(error: anyhow::Error) -> ApiError {
    ApiError::new(502, format!("YouTube Music: {error}"))
}

#[derive(Deserialize)]
struct RadioRequest {
    track_id: Option<i64>,
    video_id: Option<String>,
    title: Option<String>,
    artist: Option<String>,
    #[serde(flatten)]
    options: youtube::RadioOptions,
}

async fn start_radio(Json(request): Json<RadioRequest>) -> ApiResult {
    json(move || {
        let mut seed: Option<Map<String, Value>> = None;
        if let Some(track_id) = request.track_id.filter(|id| *id > 0) {
            let conn = db::connect()?;
            let Some(mut row) = db::query_one(&conn, &format!("SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.id = ?"), [track_id])? else {
                return Err(ApiError::not_found("track not found"));
            };
            row.insert("source".into(), json!("local"));
            seed = Some(row);
        }
        let mut video_id = request.video_id.clone().filter(|id| !id.is_empty());
        if video_id.is_none() {
            let title = seed.as_ref().and_then(|row| row.get("title")).and_then(Value::as_str).map(str::to_string).or(request.title.clone());
            let artist = seed.as_ref().and_then(|row| row.get("artist")).and_then(Value::as_str).map(str::to_string).or(request.artist.clone());
            let Some(title) = title.filter(|title| !title.is_empty()) else {
                return Err(ApiError::bad_request("нужен трек"));
            };
            video_id = youtube::find_video_id(&title, &artist.unwrap_or_default()).map_err(upstream)?;
            if video_id.is_none() {
                return Err(ApiError::not_found("не нашёл этот трек в YouTube Music"));
            }
        }
        let video_id = video_id.unwrap_or_default();
        let mix = youtube::radio(&video_id, &request.options, local_query).map_err(upstream)?;
        let mut items = mix.items;
        if let Some(seed) = seed {
            let seed_id = seed.get("id").cloned();
            items.retain(|item| item["video_id"].as_str() != Some(video_id.as_str()) && Some(&item["id"]) != seed_id.as_ref());
            items.insert(0, Value::Object(seed));
        }
        Ok(json!({"video_id": video_id, "tracks": items, "moods": mix.moods, "mood": mix.mood}))
    })
    .await
}

async fn youtube_stream(Path(video_id): Path<String>, headers: HeaderMap) -> Result<Response, ApiError> {
    let range = headers.get(header::RANGE).and_then(|value| value.to_str().ok()).map(str::to_string);
    for attempt in 0..2 {
        let id = video_id.clone();
        let stream = blocking(move || youtube::resolve_stream(&id).map_err(|error| ApiError::new(502, format!("YouTube: {error}")))).await?;
        let mut request = HTTP.get(&stream.url).header("Accept-Encoding", "identity");
        for (name, value) in &stream.headers {
            request = request.header(name, value);
        }
        if let Some(range) = &range {
            request = request.header("Range", range);
        }
        let upstream = request.send().await.map_err(|error| ApiError::new(502, format!("YouTube stream: {error}")))?;
        let status = upstream.status().as_u16();
        if (status == 403 || status == 410) && attempt == 0 {
            youtube::forget_stream(&video_id);
            continue;
        }
        if status >= 400 {
            return Err(ApiError::new(502, format!("YouTube stream: {status}")));
        }
        let mut response_headers = HeaderMap::new();
        for (name, value) in upstream.headers() {
            if PASS_HEADERS.contains(&name.as_str()) {
                response_headers.insert(name.clone(), value.clone());
            }
        }
        if let Ok(mime) = HeaderValue::from_str(&stream.mime) {
            response_headers.insert(header::CONTENT_TYPE, mime);
        }
        response_headers.entry(header::ACCEPT_RANGES).or_insert(HeaderValue::from_static("bytes"));
        let body = Body::from_stream(upstream.bytes_stream());
        let mut response = (StatusCode::from_u16(status).unwrap_or(StatusCode::OK), body).into_response();
        response.headers_mut().extend(response_headers);
        return Ok(response);
    }
    Err(ApiError::new(502, "YouTube stream unavailable"))
}

#[derive(Deserialize)]
struct YoutubeDownloadRequest {
    video_id: String,
    title: String,
    artist: String,
    #[serde(default)]
    album: String,
    thumbnail: Option<String>,
}

async fn youtube_download(Json(request): Json<YoutubeDownloadRequest>) -> ApiResult {
    json(move || Ok(Value::Object(youtube::download(&request.video_id, &request.title, &request.artist, &request.album, request.thumbnail.as_deref())?))).await
}

#[derive(Deserialize)]
struct SearchQuery {
    q: String,
}

async fn ytm_search(Query(query): Query<SearchQuery>) -> ApiResult {
    let text = query.q.trim().to_string();
    if text.is_empty() {
        return Ok(Json(json!({"artists": [], "albums": [], "songs": []})));
    }
    json(move || youtube::catalog_search(&text, local_query).map_err(upstream)).await
}

async fn ytm_artist(Path(id): Path<String>) -> ApiResult {
    json(move || youtube::artist_page(&id, local_query).map_err(upstream)).await
}

async fn ytm_album(Path(id): Path<String>) -> ApiResult {
    json(move || youtube::album_page(&id, local_query).map_err(upstream)).await
}

async fn ytm_album_download(Path(id): Path<String>) -> ApiResult {
    json(move || {
        youtube::download_album(&id)
            .map(Value::Object)
            .map_err(|error| if error.downcast_ref::<nia_core::BadRequest>().is_some() { ApiError::from(error) } else { upstream(error) })
    })
    .await
}

#[derive(Deserialize)]
struct ImageQuery {
    url: String,
}

async fn ytm_image(Query(query): Query<ImageQuery>) -> Result<Response, ApiError> {
    let parsed = reqwest::Url::parse(&query.url).map_err(|_| ApiError::bad_request("unsupported image host"))?;
    let host = parsed.host_str().unwrap_or("");
    if parsed.scheme() != "https" || !IMAGE_HOSTS.iter().any(|suffix| host.ends_with(suffix)) {
        return Err(ApiError::bad_request("unsupported image host"));
    }
    let cache_dir = settings().data_dir.join("cache").join("images");
    let path = cache_dir.join(hex::encode(Sha1::digest(query.url.as_bytes())));
    let data = match tokio::fs::read(&path).await {
        Ok(data) => data,
        Err(_) => {
            let upstream = HTTP.get(&query.url).send().await.map_err(|error| ApiError::new(502, format!("image fetch failed: {error}")))?;
            let is_image = upstream.headers().get(header::CONTENT_TYPE).and_then(|value| value.to_str().ok()).is_some_and(|kind| kind.starts_with("image/"));
            let status = upstream.status().as_u16();
            if status != 200 || !is_image {
                return Err(ApiError::new(502, format!("image fetch failed: {status}")));
            }
            let data = upstream.bytes().await.map_err(|error| ApiError::new(502, format!("image fetch failed: {error}")))?.to_vec();
            let _ = tokio::fs::create_dir_all(&cache_dir).await;
            let _ = tokio::fs::write(&path, &data).await;
            data
        }
    };
    let kind = if data.starts_with(b"\x89PNG") {
        "image/png"
    } else if data.len() >= 12 && &data[8..12] == b"WEBP" {
        "image/webp"
    } else {
        "image/jpeg"
    };
    Ok(bytes_response(data, kind, "public, max-age=2592000"))
}
