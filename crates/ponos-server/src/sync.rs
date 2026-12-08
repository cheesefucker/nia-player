use std::path::{Path as FsPath, PathBuf};

use axum::Router;
use axum::body::Bytes;
use axum::extract::{Extension, Multipart, Path, Query};
use axum::http::{HeaderMap, header};
use axum::response::Response;
use axum::routing::{get, post};
use serde::Deserialize;
use serde_json::{Value, json};

use ponos_core::config::{device_id, settings};
use ponos_core::db::{self, normalize, now};
use ponos_core::library_build::rebuild;
use ponos_core::scanner::{self, UNKNOWN_ARTIST};
use ponos_core::textfix::clean_text;
use ponos_core::{covers, tags};

use crate::error::{ApiError, ApiResult, blocking, json};
use crate::pairing::{Caller, own_name};
use crate::files::{attachment, serve_file};
use crate::library::{FullQuery, rows_value, scan_status_value, stats_row};
use crate::stream::{load_track, segment_file};

const MAX_UPLOAD_SIZE: usize = 1024 * 1024 * 1024;
const MAX_COVER_SIZE: usize = 24 * 1024 * 1024;
const ALLOWED_AUDIO_EXTS: [&str; 10] = ["mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "aiff"];
const ALLOWED_IMAGE_EXTS: [&str; 4] = ["jpg", "jpeg", "png", "webp"];

pub fn routes() -> Router {
    Router::new()
        .route("/api/sync/manifest", get(manifest))
        .route("/api/sync/track/{id}/file", get(track_file))
        .route("/api/sync/album/{id}/cover", get(album_cover))
        .route("/api/sync/upload/track", post(upload_track))
        .route("/api/sync/upload/cover", post(upload_cover))
        .route("/api/sync/delete/track/{id}", post(delete_track))
        .route("/api/peer/upload", post(peer_upload))
        .route("/api/peer/upload-cover", post(peer_upload_cover))
        .route("/api/sync/scan", post(start_scan))
        .route("/api/sync/status", get(status))
        .layer(axum::extract::DefaultBodyLimit::max(MAX_UPLOAD_SIZE + MAX_COVER_SIZE + 1024 * 1024))
}

async fn manifest(caller: Option<Extension<Caller>>) -> ApiResult {
    let permissions = caller.map(|Extension(caller)| caller.permissions()).unwrap_or_default();
    json(move || {
        let conn = db::connect()?;
        let music_dir = settings().music_dir.to_string_lossy().into_owned();
        let mut tracks = db::query(
            &conn,
            "SELECT t.id, t.title, t.artist, a.title AS album, a.artist_credit AS album_artist, t.track_no, t.disc_no, t.duration,
             t.format, t.bitrate, t.sample_rate, t.bit_depth, t.size, t.mtime, t.added_at, t.duplicate_of, a.id AS album_id,
             a.has_cover, substr(a.key, 1, 10) AS cover_v, t.start AS cue_start, t.end AS cue_end, t.file
             FROM tracks t JOIN albums a ON a.id = t.album_id",
            [],
        )?;
        for track in tracks.iter_mut() {
            let file = track.remove("file").and_then(|value| value.as_str().map(str::to_string)).unwrap_or_default();
            let cue = !track.get("cue_start").is_none_or(Value::is_null);
            track.insert("cue".into(), json!(cue));
            let relative = if file.starts_with(&music_dir) {
                FsPath::new(&file).strip_prefix(&settings().music_dir).ok().map(|path| json!(path.to_string_lossy()))
            } else {
                None
            };
            track.insert("rel_path".into(), relative.unwrap_or(Value::Null));
        }
        let albums = db::query(
            &conn,
            "SELECT id, title, artist_credit AS artist, year, has_cover, substr(key, 1, 10) AS cover_v, is_primary, edition_count, group_key FROM albums",
            [],
        )?;
        let artists = db::query(&conn, "SELECT id, name FROM artists ORDER BY name COLLATE NOCASE", [])?;
        Ok(json!({
            "schema": 1,
            "peer_id": device_id(),
            "name": own_name(),
            "permissions": permissions,
            "music_dir": music_dir,
            "generated_at": now(),
            "stats": stats_row(&conn)?,
            "artists": rows_value(artists),
            "albums": rows_value(albums),
            "tracks": rows_value(tracks),
        }))
    })
    .await
}

async fn track_file(Path(id): Path<i64>, headers: HeaderMap) -> Result<Response, ApiError> {
    let track = blocking(move || load_track(id)).await?;
    if !track.file.exists() {
        return Err(ApiError::new(410, "file is gone, rescan library"));
    }
    let (target, filename) = if track.start.is_some() {
        let filename = format!("{} - {}.flac", track.artist, track.title);
        (blocking(move || segment_file(&track)).await?, filename)
    } else {
        let filename = track.file.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
        (track.file.clone(), filename)
    };
    serve_file(&target, &headers, "application/octet-stream", &[(header::CONTENT_DISPOSITION, attachment(&filename))]).await
}

async fn album_cover(Path(id): Path<i64>, headers: HeaderMap) -> Result<Response, ApiError> {
    let path = covers::cover_path(id);
    let data = std::fs::read(&path).map_err(|_| ApiError::not_found("no cover"))?;
    let kind = covers::sniff_media_type(&data);
    serve_file(&path, &headers, kind, &[(header::CONTENT_DISPOSITION, attachment(&format!("album_{id}.img")))]).await
}

fn clean(text: Option<&str>) -> Option<String> {
    text.and_then(clean_text)
}

fn unique_target(directory: &FsPath, name: &str) -> PathBuf {
    let candidate = directory.join(name);
    if !candidate.exists() {
        return candidate;
    }
    let path = FsPath::new(name);
    let stem = path.file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default();
    let suffix = path.extension().map(|ext| format!(".{}", ext.to_string_lossy())).unwrap_or_default();
    let mut counter = 2;
    loop {
        let candidate = directory.join(format!("{stem} ({counter}){suffix}"));
        if !candidate.exists() {
            return candidate;
        }
        counter += 1;
    }
}

#[derive(Default)]
struct UploadMeta {
    title: String,
    artist: String,
    album: String,
    album_artist: Option<String>,
    year: Option<i64>,
    track_no: Option<i64>,
    disc_no: Option<i64>,
    duration: Option<f64>,
    directory: String,
}

fn write_track(conn: &rusqlite::Connection, file: &FsPath, meta: &UploadMeta) -> Result<i64, ApiError> {
    let stats = std::fs::metadata(file)?;
    let info = tags::read(file).unwrap_or_default();
    let mut title = clean(Some(&meta.title));
    let mut artist = clean(Some(&meta.artist));
    let mut album = clean(Some(&meta.album));
    let mut album_artist = clean(meta.album_artist.as_deref()).or_else(|| clean(Some(&meta.artist)));
    title = info.title.clone().or(title);
    artist = info.artist.clone().or(artist);
    album = info.album.clone().or(album);
    album_artist = info.album_artist.clone().or(album_artist);
    let title = title.unwrap_or_else(|| file.file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default());
    let artist = artist.unwrap_or_else(|| UNKNOWN_ARTIST.to_string());
    let album =
        album.unwrap_or_else(|| file.parent().and_then(|parent| parent.file_name()).map(|name| name.to_string_lossy().into_owned()).unwrap_or_default());
    let album_artist = album_artist.unwrap_or_else(|| artist.clone());
    let duration = info.duration.or(meta.duration);
    let format = file.extension().map(|ext| ext.to_string_lossy().to_lowercase()).unwrap_or_default();
    let path = file.to_string_lossy().into_owned();
    let dir = file.parent().map(|parent| parent.to_string_lossy().into_owned()).unwrap_or_default();
    let mtime = ponos_core::files::mtime(file).unwrap_or(0.0);
    let search = normalize(&[&title, &artist, &album]);
    let existing: Option<i64> = conn.query_row("SELECT id FROM tracks WHERE file = ?", [&path], |row| row.get(0)).ok();
    match existing {
        None => {
            conn.execute(
                "INSERT INTO tracks (file, start, end, mtime, size, title, artist, album_title, album_artist,
                 album_dir, year, track_no, disc_no, duration, format, bitrate, sample_rate, bit_depth, search,
                 path, added_at) VALUES (?, NULL, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                rusqlite::params![
                    path,
                    mtime,
                    stats.len() as i64,
                    title,
                    artist,
                    album,
                    album_artist,
                    dir,
                    meta.year,
                    meta.track_no,
                    meta.disc_no,
                    duration,
                    format,
                    info.bitrate,
                    info.sample_rate,
                    info.bit_depth,
                    search,
                    path,
                    now()
                ],
            )?;
            Ok(conn.last_insert_rowid())
        }
        Some(id) => {
            conn.execute(
                "UPDATE tracks SET mtime = ?, size = ?, title = ?, artist = ?, album_title = ?, album_artist = ?,
                 album_dir = ?, year = ?, track_no = ?, disc_no = ?, duration = ?, format = ?, bitrate = ?,
                 sample_rate = ?, bit_depth = ?, search = ? WHERE id = ?",
                rusqlite::params![
                    mtime,
                    stats.len() as i64,
                    title,
                    artist,
                    album,
                    album_artist,
                    dir,
                    meta.year,
                    meta.track_no,
                    meta.disc_no,
                    duration,
                    format,
                    info.bitrate,
                    info.sample_rate,
                    info.bit_depth,
                    search,
                    id
                ],
            )?;
            Ok(id)
        }
    }
}

fn track_response(conn: &rusqlite::Connection, id: i64) -> Result<serde_json::Map<String, Value>, ApiError> {
    db::query_one(
        conn,
        "SELECT t.id, t.title, t.artist, t.track_no, t.disc_no, t.duration, t.format, t.bitrate,
         t.sample_rate, t.bit_depth, t.duplicate_of, t.size, t.added_at, t.file,
         a.id AS album_id, a.title AS album, a.has_cover, substr(a.key, 1, 10) AS cover_v,
         a.artist_id AS album_artist_id, a.artist_credit AS album_artist
         FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.id = ?",
        [id],
    )?
    .ok_or_else(|| ApiError::not_found("track not found"))
}

fn extension(name: &str) -> String {
    FsPath::new(name).extension().map(|ext| ext.to_string_lossy().to_lowercase()).unwrap_or_default()
}

fn parse_int(text: &str) -> Option<i64> {
    text.trim().parse().ok()
}

async fn upload_track(mut multipart: Multipart) -> ApiResult {
    let mut meta = UploadMeta::default();
    let mut file: Option<(String, Vec<u8>)> = None;
    let mut cover: Option<(String, Vec<u8>)> = None;
    while let Some(field) = multipart.next_field().await.map_err(|error| ApiError::bad_request(error.to_string()))? {
        let name = field.name().unwrap_or("").to_string();
        let filename = field.file_name().map(str::to_string);
        let data = field.bytes().await.map_err(|error| ApiError::bad_request(error.to_string()))?;
        let text = String::from_utf8_lossy(&data).into_owned();
        match name.as_str() {
            "file" => {
                if data.len() > MAX_UPLOAD_SIZE {
                    return Err(ApiError::bad_request("файл слишком большой"));
                }
                file = Some((filename.unwrap_or_else(|| "track.flac".into()), data.to_vec()));
            }
            "cover" => {
                if data.len() > MAX_COVER_SIZE {
                    return Err(ApiError::bad_request("файл слишком большой"));
                }
                if let Some(filename) = filename.filter(|name| !name.is_empty()) {
                    cover = Some((filename, data.to_vec()));
                }
            }
            "title" => meta.title = text,
            "artist" => meta.artist = text,
            "album" => meta.album = text,
            "album_artist" => meta.album_artist = Some(text),
            "year" => meta.year = parse_int(&text),
            "track_no" => meta.track_no = parse_int(&text),
            "disc_no" => meta.disc_no = parse_int(&text),
            "duration" => meta.duration = text.trim().parse().ok(),
            "directory" => meta.directory = text,
            _ => {}
        }
    }
    let Some((filename, data)) = file else {
        return Err(ApiError::new(422, "file is required"));
    };
    json(move || store_upload(meta, filename, data, cover)).await
}

fn store_upload(meta: UploadMeta, filename: String, data: Vec<u8>, cover: Option<(String, Vec<u8>)>) -> Result<Value, ApiError> {
    let suffix = extension(&filename);
    if !ALLOWED_AUDIO_EXTS.contains(&suffix.as_str()) {
        let shown = if suffix.is_empty() { "неизвестный".to_string() } else { format!(".{suffix}") };
        return Err(ApiError::bad_request(format!("формат {shown} не поддерживается")));
    }
    let stem = FsPath::new(&filename).file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default();
    let base_name = if stem.is_empty() { format!("Track {}", meta.track_no.unwrap_or(1)) } else { stem };
    let music_dir = &settings().music_dir;
    let target_dir = if !meta.directory.trim().is_empty() {
        music_dir.join(meta.directory.trim().trim_matches('/'))
    } else {
        let artist = if meta.artist.trim().is_empty() { "Unknown Artist" } else { meta.artist.trim() };
        let album = if meta.album.trim().is_empty() { "Unknown Album" } else { meta.album.trim() };
        music_dir.join(artist).join(album)
    };
    if !settings().is_inside_music(&target_dir) || target_dir.components().any(|part| matches!(part, std::path::Component::ParentDir)) {
        return Err(ApiError::bad_request("каталог вне музыкальной библиотеки"));
    }
    std::fs::create_dir_all(&target_dir)?;
    let target = unique_target(&target_dir, &format!("{base_name}.{suffix}"));
    std::fs::write(&target, &data)?;
    let mut cover_data: Option<Vec<u8>> = None;
    if let Some((cover_name, bytes)) = cover {
        let cover_ext = extension(&cover_name);
        if ALLOWED_IMAGE_EXTS.contains(&cover_ext.as_str()) && !bytes.is_empty() {
            let folder_cover = target_dir.join(format!("cover.{cover_ext}"));
            if !folder_cover.exists() {
                std::fs::write(&folder_cover, &bytes)?;
            }
            cover_data = Some(bytes);
        }
    }
    let mut conn = db::connect()?;
    let track_id = write_track(&conn, &target, &meta)?;
    rebuild(&mut conn)?;
    let result = track_response(&conn, track_id)?;
    if let Some(bytes) = cover_data {
        let album_id = result.get("album_id").and_then(Value::as_i64).unwrap_or(0);
        let path = covers::cover_path(album_id);
        if std::fs::read(&path).ok().as_deref() != Some(bytes.as_slice()) {
            std::fs::create_dir_all(settings().covers_dir())?;
            std::fs::write(&path, &bytes)?;
            conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", [album_id])?;
        }
    }
    Ok(Value::Object(result))
}

#[derive(Deserialize)]
struct PeerUploadQuery {
    #[serde(default)]
    filename: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    artist: String,
    #[serde(default)]
    album: String,
    album_artist: Option<String>,
    year: Option<i64>,
    track_no: Option<i64>,
    disc_no: Option<i64>,
    duration: Option<f64>,
    #[serde(default)]
    directory: String,
}

async fn peer_upload(Query(query): Query<PeerUploadQuery>, body: Bytes) -> ApiResult {
    if body.is_empty() {
        return Err(ApiError::new(422, "file is required"));
    }
    if body.len() > MAX_UPLOAD_SIZE {
        return Err(ApiError::bad_request("файл слишком большой"));
    }
    let filename = if query.filename.trim().is_empty() { "track.flac".to_string() } else { query.filename.clone() };
    let meta = UploadMeta {
        title: query.title,
        artist: query.artist,
        album: query.album,
        album_artist: query.album_artist.filter(|text| !text.trim().is_empty()),
        year: query.year,
        track_no: query.track_no,
        disc_no: query.disc_no,
        duration: query.duration,
        directory: query.directory,
    };
    json(move || store_upload(meta, filename, body.to_vec(), None)).await
}

#[derive(Deserialize)]
struct PeerCoverQuery {
    directory: String,
    #[serde(default)]
    filename: String,
}

async fn peer_upload_cover(Query(query): Query<PeerCoverQuery>, body: Bytes) -> ApiResult {
    if body.is_empty() || body.len() > MAX_COVER_SIZE {
        return Err(ApiError::bad_request("invalid cover"));
    }
    json(move || {
        let directory = settings().music_dir.join(query.directory.trim().trim_matches('/'));
        if !settings().is_inside_music(&directory) || directory.components().any(|part| matches!(part, std::path::Component::ParentDir)) {
            return Err(ApiError::bad_request("каталог вне музыкальной библиотеки"));
        }
        let suffix = extension(&query.filename);
        let suffix = if ALLOWED_IMAGE_EXTS.contains(&suffix.as_str()) { suffix } else { "jpg".to_string() };
        std::fs::create_dir_all(&directory)?;
        let target = directory.join(format!("cover.{suffix}"));
        if !target.exists() {
            std::fs::write(&target, &body)?;
        }
        let conn = db::connect()?;
        let prefix = format!("{}/%", directory.to_string_lossy());
        let album_id: Option<i64> = conn.query_row("SELECT album_id FROM tracks WHERE file LIKE ? LIMIT 1", [&prefix], |row| row.get(0)).ok();
        if let Some(album_id) = album_id {
            std::fs::create_dir_all(settings().covers_dir())?;
            std::fs::write(covers::cover_path(album_id), &body)?;
            conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", [album_id])?;
        }
        Ok(json!({"saved": true}))
    })
    .await
}

async fn upload_cover(mut multipart: Multipart) -> ApiResult {
    let mut data: Option<Vec<u8>> = None;
    let mut album_id: Option<i64> = None;
    while let Some(field) = multipart.next_field().await.map_err(|error| ApiError::bad_request(error.to_string()))? {
        let name = field.name().unwrap_or("").to_string();
        let bytes = field.bytes().await.map_err(|error| ApiError::bad_request(error.to_string()))?;
        match name.as_str() {
            "file" => {
                if bytes.len() > MAX_COVER_SIZE {
                    return Err(ApiError::bad_request("файл слишком большой"));
                }
                data = Some(bytes.to_vec());
            }
            "album_id" => album_id = parse_int(&String::from_utf8_lossy(&bytes)),
            _ => {}
        }
    }
    let (Some(data), Some(album_id)) = (data, album_id) else {
        return Err(ApiError::new(422, "file and album_id are required"));
    };
    json(move || {
        let conn = db::connect()?;
        let exists = conn.query_row("SELECT id FROM albums WHERE id = ?", [album_id], |_| Ok(())).is_ok();
        if !exists {
            return Err(ApiError::not_found("album not found"));
        }
        std::fs::create_dir_all(settings().covers_dir())?;
        std::fs::write(covers::cover_path(album_id), &data)?;
        conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", [album_id])?;
        Ok(json!({"saved": true, "album_id": album_id}))
    })
    .await
}

async fn delete_track(Path(id): Path<i64>) -> ApiResult {
    json(move || {
        let mut conn = db::connect()?;
        let row: Option<(String, Option<f64>, i64)> = conn
            .query_row(
                "SELECT file, start, (SELECT COUNT(*) FROM tracks t2 WHERE t2.file = t.file AND t2.id <> t.id) FROM tracks t WHERE id = ?",
                [id],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .ok();
        let Some((file, start, siblings)) = row else {
            return Err(ApiError::not_found("track not found"));
        };
        conn.execute("DELETE FROM tracks WHERE id = ?", [id])?;
        let target = PathBuf::from(&file);
        if start.is_none() && siblings == 0 && target.exists() && settings().is_inside_music(&target) {
            std::fs::remove_file(&target)?;
        }
        rebuild(&mut conn)?;
        Ok(json!({"deleted": true}))
    })
    .await
}

async fn start_scan(Query(query): Query<FullQuery>) -> ApiResult {
    json(move || Ok(json!({"started": scanner::scan_in_background(query.full)}))).await
}

async fn status() -> ApiResult {
    json(|| Ok(scan_status_value(10))).await
}
