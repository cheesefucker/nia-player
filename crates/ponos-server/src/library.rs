use std::collections::HashSet;
use std::sync::LazyLock;

use axum::Router;
use axum::extract::{Path, Query};
use axum::response::Response;
use axum::routing::{get, post};
use std::path::{Path as FsPath, PathBuf};
use regex::Regex;
use rusqlite::Connection;
use rusqlite::types::Value as SqlValue;
use serde::Deserialize;
use serde_json::{Map, Value, json};

use ponos_core::config::settings;
use ponos_core::db::{self, normalize};
use ponos_core::library_build::rebuild;
use ponos_core::scanner::AUDIO_EXTS;
use ponos_core::library_build::album_base_key;
use ponos_core::{artist_info, artist_photos, artist_top, covers, musicbrainz, scanner};

use crate::aggregate;
use crate::error::{ApiError, ApiResult, blocking, json};
use crate::files::bytes_response;
use crate::peers;

pub const ALBUM_COLUMNS: &str = "
    a.id, a.title, a.year, a.has_cover, substr(a.key, 1, 10) AS cover_v, a.added_at, a.artist_id,
    a.artist_credit AS artist,
    a.edition_count, a.group_key, a.mb_release_group_id,
    (SELECT COUNT(*) FROM tracks t WHERE t.album_id = a.id) AS track_count,
    (SELECT COALESCE(SUM(t.duration), 0) FROM tracks t WHERE t.album_id = a.id) AS duration
";

pub const TRACK_COLUMNS: &str = "
    t.id, t.title, t.artist, t.track_no, t.disc_no, t.duration, t.format, t.bitrate, t.sample_rate, t.bit_depth,
    t.duplicate_of, a.id AS album_id, a.title AS album, a.has_cover, substr(a.key, 1, 10) AS cover_v,
    a.artist_id AS album_artist_id,
    a.artist_credit AS album_artist
";

pub const TRACK_FROM: &str = "FROM tracks t JOIN albums a ON a.id = t.album_id";

const ARTIST_COVER_FROM: &str = "FROM album_artists aa2 JOIN albums a2 ON a2.id = aa2.album_id
    WHERE aa2.artist_id = ar.id AND a2.has_cover = 1 ORDER BY a2.is_primary DESC, a2.year DESC LIMIT 1";

const ALBUM_ORDER: &str = "COALESCE(t.disc_no, 1), t.track_no IS NULL, t.track_no, t.path";

static VOLUME_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(vol(?:ume)?|част[ьи]|pt|part)(\d)").unwrap());

fn artist_cover() -> String {
    format!("(SELECT a2.id {ARTIST_COVER_FROM}) AS cover_album_id, (SELECT substr(a2.key, 1, 10) {ARTIST_COVER_FROM})")
}

pub fn routes() -> Router {
    Router::new()
        .route("/api/stats", get(stats))
        .route("/api/artists", get(list_artists))
        .route("/api/artist-photo", get(artist_photo_by_name))
        .route("/api/artist-top", get(artist_top_titles))
        .route("/api/artists/{id}/photo", get(artist_photo))
        .route("/api/artists/{id}", get(get_artist))
        .route("/api/artists/{id}/external", get(artist_external))
        .route("/api/mb/cover/{id}", get(release_group_cover))
        .route("/api/artists/{id}/tracks", get(artist_tracks))
        .route("/api/albums", get(list_albums))
        .route("/api/albums/{id}", get(get_album).delete(delete_album))
        .route("/api/albums/{id}/cover", get(album_cover))
        .route("/api/tracks/random", get(random_tracks))
        .route("/api/search", get(search))
        .route("/api/library/scan", post(start_scan))
        .route("/api/musicbrainz/status", get(musicbrainz_status))
        .route("/api/musicbrainz/sync", post(musicbrainz_sync))
        .route("/api/library/status", get(scan_status))
}

pub fn rows_value(rows: Vec<Map<String, Value>>) -> Value {
    Value::Array(rows.into_iter().map(Value::Object).collect())
}

pub fn stats_row(conn: &Connection) -> Result<Value, ApiError> {
    let row = db::query_one(
        conn,
        "SELECT (SELECT COUNT(DISTINCT artist_id) FROM album_artists) AS artists,
         (SELECT COUNT(*) FROM albums WHERE is_primary = 1) AS albums,
         (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NULL) AS tracks,
         (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NOT NULL) AS duplicates,
         (SELECT COALESCE(SUM(duration), 0) FROM tracks WHERE duplicate_of IS NULL) AS duration,
         (SELECT COALESCE(SUM(size), 0) FROM tracks) AS size",
        [],
    )?;
    Ok(Value::Object(row.unwrap_or_default()))
}

async fn stats() -> ApiResult {
    json(|| stats_row(&db::connect()?)).await
}

fn with_photos(mut artists: Vec<Map<String, Value>>) -> Value {
    let names: Vec<String> = artists.iter().filter_map(|artist| artist.get("name").and_then(Value::as_str).map(str::to_string)).collect();
    artist_photos::ensure(&names);
    for artist in artists.iter_mut() {
        let name = artist.get("name").and_then(Value::as_str).unwrap_or("").to_string();
        artist.insert("has_photo".into(), json!(artist_photos::has_photo(&name)));
    }
    rows_value(artists)
}

async fn list_artists() -> ApiResult {
    json(|| {
        let conn = db::connect()?;
        let sql = format!(
            "SELECT ar.id, ar.name, COUNT(DISTINCT a.group_key) AS album_count, {} AS cover_v
             FROM artists ar JOIN album_artists aa ON aa.artist_id = ar.id JOIN albums a ON a.id = aa.album_id
             GROUP BY ar.id ORDER BY ar.name COLLATE NOCASE",
            artist_cover()
        );
        Ok(aggregate::artists(with_photos(db::query(&conn, &sql, [])?), peers::listenable_peers()))
    })
    .await
}

#[derive(Deserialize)]
struct NameQuery {
    name: String,
}

fn photo_response(name: String) -> Result<Response, ApiError> {
    let mut path = artist_photos::photo_path(&name);
    if path.is_none() && artist_photos::fetch_if_unknown(&name) {
        path = artist_photos::photo_path(&name);
    }
    let Some(path) = path else {
        return Err(ApiError::not_found("no photo"));
    };
    let data = std::fs::read(path)?;
    let kind = covers::sniff_media_type(&data);
    Ok(bytes_response(data, kind, "public, max-age=86400"))
}

async fn artist_photo_by_name(Query(query): Query<NameQuery>) -> Result<Response, ApiError> {
    blocking(move || photo_response(query.name)).await
}

async fn artist_top_titles(Query(query): Query<NameQuery>) -> ApiResult {
    json(move || Ok(json!({"titles": artist_top::top_titles(&query.name)}))).await
}

async fn artist_photo(Path(id): Path<i64>) -> Result<Response, ApiError> {
    blocking(move || {
        let conn = db::connect()?;
        let name: Option<String> = conn.query_row("SELECT name FROM artists WHERE id = ?", [id], |row| row.get(0)).ok();
        match name {
            Some(name) => photo_response(name),
            None => Err(ApiError::not_found("artist not found")),
        }
    })
    .await
}

fn primary_albums(conn: &Connection, groups: &[String]) -> Result<Value, ApiError> {
    if groups.is_empty() {
        return Ok(json!([]));
    }
    let marks = vec!["?"; groups.len()].join(",");
    let sql = format!("SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 AND a.group_key IN ({marks}) ORDER BY a.year IS NULL, a.year DESC, a.title");
    Ok(rows_value(db::query(conn, &sql, rusqlite::params_from_iter(groups.iter()))?))
}

fn strings(conn: &Connection, sql: &str, id: i64) -> Result<Vec<String>, ApiError> {
    let mut statement = conn.prepare(sql)?;
    let mapped = statement.query_map([id], |row| row.get::<_, String>(0))?;
    Ok(mapped.collect::<rusqlite::Result<_>>()?)
}

async fn get_artist(Path(id): Path<i64>) -> ApiResult {
    json(move || {
        let conn = db::connect()?;
        let Some(mut artist) = db::query_one(&conn, "SELECT id, name, mbid FROM artists WHERE id = ?", [id])? else {
            return Err(ApiError::not_found("artist not found"));
        };
        let own = strings(&conn, "SELECT DISTINCT a.group_key FROM album_artists aa JOIN albums a ON a.id = aa.album_id WHERE aa.artist_id = ?", id)?;
        let own_set: HashSet<&String> = own.iter().collect();
        let features: Vec<String> = strings(
            &conn,
            "SELECT DISTINCT a.group_key FROM track_artists ta JOIN tracks t ON t.id = ta.track_id JOIN albums a ON a.id = t.album_id WHERE ta.artist_id = ?",
            id,
        )?
        .into_iter()
        .filter(|group| !own_set.contains(group))
        .collect();
        let name = artist.get("name").and_then(Value::as_str).unwrap_or("").to_string();
        artist.insert("has_photo".into(), json!(artist_photos::has_photo(&name)));
        artist.insert("albums".into(), primary_albums(&conn, &own)?);
        artist.insert("appears_on".into(), primary_albums(&conn, &features)?);
        Ok(Value::Object(artist))
    })
    .await
}

#[derive(Deserialize)]
struct RefreshQuery {
    #[serde(default)]
    refresh: bool,
}

fn release_key(title: &str) -> String {
    VOLUME_RE.replace_all(&artist_top::translit(&album_base_key(title)), "$2").into_owned()
}

async fn artist_external(Path(id): Path<i64>, Query(query): Query<RefreshQuery>) -> ApiResult {
    json(move || {
        let conn = db::connect()?;
        let mbid: Option<Option<String>> = conn.query_row("SELECT mbid FROM artists WHERE id = ?", [id], |row| row.get(0)).ok();
        let Some(mbid) = mbid else {
            return Err(ApiError::not_found("artist not found"));
        };
        let Some(mbid) = mbid.filter(|mbid| !mbid.is_empty()) else {
            return Ok(json!({"available": false}));
        };
        let (info, fetched_at) = artist_info::get(&mbid, query.refresh);
        let Value::Object(mut info) = info else {
            return Ok(json!({"available": false}));
        };
        let mut statement = conn.prepare(
            "SELECT DISTINCT a.title, a.mb_release_group_id FROM albums a
             WHERE a.id IN (SELECT album_id FROM album_artists WHERE artist_id = ?)
                OR a.id IN (SELECT t.album_id FROM tracks t JOIN track_artists ta ON ta.track_id = t.id WHERE ta.artist_id = ?)",
        )?;
        let local: Vec<(String, Option<String>)> = statement.query_map([id, id], |row| Ok((row.get(0)?, row.get(1)?)))?.collect::<rusqlite::Result<_>>()?;
        let group_ids: HashSet<String> = local.iter().filter_map(|(_, group)| group.clone()).collect();
        let title_keys: HashSet<String> = local.iter().map(|(title, _)| release_key(title)).collect();
        let releases: Vec<Value> = info
            .get("releases")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default()
            .into_iter()
            .map(|mut release| {
                let owned = release["id"].as_str().is_some_and(|id| group_ids.contains(id))
                    || title_keys.contains(&release_key(release["title"].as_str().unwrap_or("")));
                release["owned"] = json!(owned);
                release
            })
            .collect();
        info.insert("available".into(), json!(true));
        info.insert("releases".into(), Value::Array(releases));
        info.insert("fetched_at".into(), json!(fetched_at));
        Ok(Value::Object(info))
    })
    .await
}

async fn release_group_cover(Path(id): Path<String>) -> Result<Response, ApiError> {
    blocking(move || match artist_info::cover(&id) {
        Some(data) => {
            let kind = covers::sniff_media_type(&data);
            Ok(bytes_response(data, kind, "public, max-age=604800"))
        }
        None => Err(ApiError::not_found("no cover")),
    })
    .await
}

async fn artist_tracks(Path(id): Path<i64>) -> ApiResult {
    json(move || {
        let conn = db::connect()?;
        let sql = format!(
            "SELECT {TRACK_COLUMNS} {TRACK_FROM}
             WHERE t.duplicate_of IS NULL AND (
                 a.id IN (SELECT album_id FROM album_artists WHERE artist_id = ?)
                 OR t.id IN (SELECT track_id FROM track_artists WHERE artist_id = ?))
             ORDER BY a.year IS NULL, a.year, a.id, {ALBUM_ORDER}"
        );
        Ok(rows_value(db::query(&conn, &sql, [id, id])?))
    })
    .await
}

#[derive(Deserialize)]
struct AlbumsQuery {
    sort: Option<String>,
    limit: Option<i64>,
    offset: Option<i64>,
}

async fn list_albums(Query(query): Query<AlbumsQuery>) -> ApiResult {
    json(move || {
        let order = match query.sort.as_deref().unwrap_or("added") {
            "added" => "a.added_at DESC",
            "title" => "a.title COLLATE NOCASE",
            "artist" => "a.artist_credit COLLATE NOCASE, a.year",
            "year" => "a.year IS NULL, a.year DESC",
            _ => return Err(ApiError::new(422, "invalid sort")),
        };
        let limit = query.limit.unwrap_or(500);
        if limit > 5000 {
            return Err(ApiError::new(422, "limit too large"));
        }
        let conn = db::connect()?;
        let sql = format!("SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 ORDER BY {order} LIMIT ? OFFSET ?");
        Ok(aggregate::albums(rows_value(db::query(&conn, &sql, [limit, query.offset.unwrap_or(0)])?), peers::listenable_peers()))
    })
    .await
}

pub fn album_details(conn: &Connection, id: i64) -> Result<Option<Value>, ApiError> {
    let Some(mut album) = db::query_one(conn, &format!("SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.id = ?"), [id])? else {
        return Ok(None);
    };
    let tracks = db::query(conn, &format!("SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE a.id = ? ORDER BY {ALBUM_ORDER}"), [id])?;
    let group_key = album.get("group_key").and_then(Value::as_str).unwrap_or("").to_string();
    let editions = db::query(
        conn,
        "SELECT a.id, a.title, a.year, a.is_primary, a.quality,
         (SELECT COUNT(*) FROM tracks t WHERE t.album_id = a.id) AS track_count,
         (SELECT GROUP_CONCAT(DISTINCT UPPER(t.format)) FROM tracks t WHERE t.album_id = a.id) AS formats,
         (SELECT MAX(t.bit_depth) FROM tracks t WHERE t.album_id = a.id) AS bit_depth,
         (SELECT MAX(t.sample_rate) FROM tracks t WHERE t.album_id = a.id) AS sample_rate
         FROM albums a WHERE a.group_key = ? ORDER BY a.is_primary DESC, a.quality DESC, a.id",
        [group_key],
    )?;
    let artists = db::query(
        conn,
        "SELECT ar.id, ar.name FROM album_artists aa JOIN artists ar ON ar.id = aa.artist_id WHERE aa.album_id = ? ORDER BY aa.position",
        [id],
    )?;
    album.insert("artists".into(), rows_value(artists));
    album.insert("tracks".into(), rows_value(tracks));
    album.insert("editions".into(), rows_value(editions));
    Ok(Some(Value::Object(album)))
}

async fn get_album(Path(id): Path<i64>) -> ApiResult {
    json(move || album_details(&db::connect()?, id)?.ok_or_else(|| ApiError::not_found("album not found"))).await
}

async fn delete_album(Path(id): Path<i64>) -> ApiResult {
    json(move || {
        let mut conn = db::connect()?;
        let files: Vec<String> = {
            let mut statement = conn.prepare("SELECT DISTINCT file FROM tracks WHERE album_id = ?")?;
            statement.query_map([id], |row| row.get(0))?.collect::<Result<_, _>>()?
        };
        if files.is_empty() {
            return Err(ApiError::not_found("album not found"));
        }
        let tracks = conn.execute("DELETE FROM tracks WHERE album_id = ?", [id])?;
        let music = settings().music_dir.clone();
        let mut removed = 0;
        let mut folders: HashSet<PathBuf> = HashSet::new();
        for file in &files {
            let still_used = conn.query_row("SELECT COUNT(*) FROM tracks WHERE file = ?", [file], |row| row.get::<_, i64>(0))? > 0;
            let path = PathBuf::from(file);
            if still_used || !inside(&music, &path) {
                continue;
            }
            if path.is_file() && std::fs::remove_file(&path).is_ok() {
                removed += 1;
            }
            if let Some(parent) = path.parent() {
                folders.insert(parent.to_path_buf());
            }
        }
        for folder in folders {
            remove_album_folder(&music, &folder);
        }
        rebuild(&mut conn)?;
        Ok(json!({"deleted": true, "tracks": tracks, "files": removed}))
    })
    .await
}

fn inside(music: &FsPath, path: &FsPath) -> bool {
    path != music && path.starts_with(music)
}

fn has_audio(folder: &FsPath) -> bool {
    let Ok(entries) = std::fs::read_dir(folder) else {
        return true;
    };
    entries.flatten().any(|entry| {
        let path = entry.path();
        if path.is_dir() {
            return has_audio(&path);
        }
        let extension = path.extension().map(|extension| extension.to_string_lossy().to_lowercase()).unwrap_or_default();
        AUDIO_EXTS.contains(&extension.as_str())
    })
}

fn remove_album_folder(music: &FsPath, folder: &FsPath) {
    if !inside(music, folder) || !folder.is_dir() || has_audio(folder) {
        return;
    }
    if std::fs::remove_dir_all(folder).is_err() {
        return;
    }
    let mut parent = folder.parent();
    while let Some(current) = parent {
        if !inside(music, current) || std::fs::remove_dir(current).is_err() {
            break;
        }
        parent = current.parent();
    }
}

async fn album_cover(Path(id): Path<i64>) -> Result<Response, ApiError> {
    blocking(move || {
        let data = std::fs::read(covers::cover_path(id)).map_err(|_| ApiError::not_found("no cover"))?;
        let kind = covers::sniff_media_type(&data);
        Ok(bytes_response(data, kind, "public, max-age=31536000, immutable"))
    })
    .await
}

#[derive(Deserialize)]
struct LimitQuery {
    limit: Option<i64>,
}

async fn random_tracks(Query(query): Query<LimitQuery>) -> ApiResult {
    json(move || {
        let limit = query.limit.unwrap_or(50).min(500);
        let conn = db::connect()?;
        let sql = format!("SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL ORDER BY RANDOM() LIMIT ?");
        Ok(rows_value(db::query(&conn, &sql, [limit])?))
    })
    .await
}

#[derive(Deserialize)]
struct SearchQuery {
    q: String,
    limit: Option<i64>,
}

fn like_clause(column: &str, words: &[String]) -> (String, Vec<SqlValue>) {
    let clause = words.iter().map(|_| format!("{column} LIKE ?")).collect::<Vec<_>>().join(" AND ");
    let args = words.iter().map(|word| SqlValue::Text(format!("%{word}%"))).collect();
    (clause, args)
}

pub fn search_library(conn: &Connection, query: &str, limit: i64) -> Result<Value, ApiError> {
    let words: Vec<String> = normalize(&[query]).split_whitespace().map(str::to_string).collect();
    if words.is_empty() {
        return Ok(json!({"artists": [], "albums": [], "tracks": []}));
    }
    let (artist_sql, mut artist_args) = like_clause("ar.search", &words);
    let (album_sql, mut album_args) = like_clause("a.search", &words);
    let (track_sql, mut track_args) = like_clause("t.search", &words);
    artist_args.push(SqlValue::Integer(limit));
    album_args.push(SqlValue::Integer(limit));
    track_args.push(SqlValue::Integer(limit));
    let artists = db::query(
        conn,
        &format!(
            "SELECT ar.id, ar.name, {} AS cover_v FROM artists ar
             WHERE {artist_sql} AND (EXISTS (SELECT 1 FROM album_artists aa WHERE aa.artist_id = ar.id)
                 OR EXISTS (SELECT 1 FROM track_artists ta WHERE ta.artist_id = ar.id))
             ORDER BY EXISTS (SELECT 1 FROM album_artists aa WHERE aa.artist_id = ar.id) DESC, ar.name LIMIT ?",
            artist_cover()
        ),
        rusqlite::params_from_iter(artist_args),
    )?;
    let albums = db::query(
        conn,
        &format!("SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 AND {album_sql} ORDER BY a.title LIMIT ?"),
        rusqlite::params_from_iter(album_args),
    )?;
    let tracks = db::query(
        conn,
        &format!("SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL AND {track_sql} ORDER BY t.title LIMIT ?"),
        rusqlite::params_from_iter(track_args),
    )?;
    Ok(json!({"artists": with_photos(artists), "albums": rows_value(albums), "tracks": rows_value(tracks)}))
}

async fn search(Query(query): Query<SearchQuery>) -> ApiResult {
    json(move || {
        if query.q.is_empty() {
            return Err(ApiError::new(422, "q is required"));
        }
        let local = search_library(&db::connect()?, &query.q, query.limit.unwrap_or(20).min(100))?;
        let words: Vec<String> = normalize(&[query.q.as_str()]).split_whitespace().map(str::to_string).collect();
        Ok(aggregate::search(local, peers::listenable_peers(), &words))
    })
    .await
}

#[derive(Deserialize)]
pub struct FullQuery {
    #[serde(default)]
    pub full: bool,
}

async fn start_scan(Query(query): Query<FullQuery>) -> ApiResult {
    json(move || Ok(json!({"started": scanner::scan_in_background(query.full)}))).await
}

async fn musicbrainz_status() -> ApiResult {
    json(|| Ok(musicbrainz::summary()?)).await
}

#[derive(Deserialize)]
struct ForceQuery {
    #[serde(default)]
    force: bool,
}

async fn musicbrainz_sync(Query(query): Query<ForceQuery>) -> ApiResult {
    json(move || Ok(json!({"started": musicbrainz::run_in_background(query.force)}))).await
}

pub fn scan_status_value(keep: usize) -> Value {
    let mut status = scanner::status();
    let skip = status.errors.len().saturating_sub(keep);
    status.errors = status.errors.split_off(skip);
    serde_json::to_value(status).unwrap_or(Value::Null)
}

async fn scan_status() -> ApiResult {
    json(|| Ok(scan_status_value(20))).await
}
