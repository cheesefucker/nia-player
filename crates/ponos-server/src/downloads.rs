use std::sync::LazyLock;

use axum::extract::{Multipart, Path};
use axum::response::{IntoResponse, Redirect, Response};
use axum::routing::{delete, get, post};
use axum::{Json, Router};
use regex::Regex;
use serde::Deserialize;
use serde_json::{Value, json};

use ponos_core::db;
use ponos_core::downloads::decode_row;
use ponos_core::sources::{engine, soulseek, torrents};

use crate::error::{ApiError, ApiResult, json};
use crate::library::rows_value;

static MAGNET_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"(?i)magnet:\?[^\s"'<>]+"#).unwrap());
const MAX_TORRENT_SIZE: usize = 10 * 1024 * 1024;

pub fn routes() -> Router {
    Router::new()
        .route("/api/downloads", get(list_downloads))
        .route("/api/downloads/magnet", post(add_magnet))
        .route("/api/downloads/torrent", post(add_torrent))
        .route("/api/downloads/{id}", delete(delete_download))
        .route("/api/sources/status", get(sources_status))
        .route("/api/soulseek/connect", post(soulseek_connect))
        .route("/api/soulseek/disconnect", post(soulseek_disconnect))
        .route("/api/soulseek/search", post(soulseek_search))
        .route("/api/soulseek/search/{id}", get(soulseek_results))
        .route("/api/soulseek/download", post(soulseek_download))
        .route("/share", post(share_target))
}

async fn list_downloads() -> ApiResult {
    json(|| {
        let conn = db::connect()?;
        let rows = db::query(
            &conn,
            "SELECT * FROM downloads ORDER BY CASE WHEN status IN ('queued', 'downloading', 'importing') THEN 0 ELSE 1 END, created_at DESC LIMIT 200",
            [],
        )?;
        Ok(rows_value(rows.into_iter().map(decode_row).collect()))
    })
    .await
}

#[derive(Deserialize)]
struct MagnetRequest {
    magnet: String,
}

async fn add_magnet(Json(request): Json<MagnetRequest>) -> ApiResult {
    let Some(found) = MAGNET_RE.find(&request.magnet).map(|m| m.as_str().to_string()) else {
        return Err(ApiError::bad_request("не нашёл magnet-ссылку"));
    };
    json(move || Ok(Value::Object(torrents::add_magnet(&found).map_err(bad_value)?))).await
}

fn bad_value(error: anyhow::Error) -> ApiError {
    if error.downcast_ref::<engine::TorrentError>().is_some()
        || error.downcast_ref::<soulseek::SoulseekError>().is_some()
        || error.downcast_ref::<ponos_core::BadRequest>().is_some()
    {
        return ApiError::from(error);
    }
    ApiError::bad_request(error.to_string())
}

async fn read_torrent(multipart: &mut Multipart) -> Result<Vec<(String, Vec<u8>)>, ApiError> {
    let mut files = Vec::new();
    while let Some(field) = multipart.next_field().await.map_err(|error| ApiError::bad_request(error.to_string()))? {
        let name = field.name().unwrap_or("").to_string();
        let filename = field.file_name().unwrap_or("upload.torrent").to_string();
        let data = field.bytes().await.map_err(|error| ApiError::bad_request(error.to_string()))?;
        files.push((format!("{name}\0{filename}"), data.to_vec()));
    }
    Ok(files)
}

async fn add_torrent(mut multipart: Multipart) -> ApiResult {
    let files = read_torrent(&mut multipart).await?;
    let Some((key, data)) = files.into_iter().find(|(key, _)| key.starts_with("file\0")) else {
        return Err(ApiError::new(422, "file is required"));
    };
    if data.len() > MAX_TORRENT_SIZE {
        return Err(ApiError::bad_request("файл слишком большой для .torrent"));
    }
    let filename = key.split_once('\0').map(|(_, name)| name.to_string()).unwrap_or_default();
    json(move || Ok(Value::Object(torrents::add_torrent_file(&filename, &data).map_err(bad_value)?))).await
}

async fn delete_download(Path(id): Path<i64>) -> ApiResult {
    json(move || {
        let conn = db::connect()?;
        let Some(row) = db::query_one(&conn, "SELECT * FROM downloads WHERE id = ?", [id])? else {
            return Err(ApiError::not_found("download not found"));
        };
        let source = row.get("source").and_then(Value::as_str).unwrap_or("");
        let status = row.get("status").and_then(Value::as_str).unwrap_or("");
        if source == torrents::SOURCE && status != "done" {
            let _ = torrents::remove(row.get("ref").and_then(Value::as_str).unwrap_or(""), true);
        }
        if source == soulseek::SOURCE && status != "done" {
            let meta: Value = row.get("meta").and_then(Value::as_str).and_then(|raw| serde_json::from_str(raw).ok()).unwrap_or(Value::Null);
            let _ = soulseek::remove(&meta);
        }
        conn.execute("DELETE FROM downloads WHERE id = ?", [id])?;
        Ok(json!({"deleted": true}))
    })
    .await
}

async fn sources_status() -> ApiResult {
    json(|| {
        let qbit_status = match engine::torrents() {
            Ok(list) => json!({"ok": true, "version": engine::version(), "torrents": list.len()}),
            Err(error) => json!({"ok": false, "error": error.0}),
        };
        let soulseek_status = soulseek::server_status().unwrap_or_else(|error| json!({"ok": false, "error": error.0}));
        Ok(json!({"qbittorrent": qbit_status, "soulseek": soulseek_status}))
    })
    .await
}

#[derive(Deserialize)]
struct Credentials {
    username: String,
    password: String,
}

async fn soulseek_connect(Json(credentials): Json<Credentials>) -> ApiResult {
    json(move || Ok(soulseek::connect(&credentials.username, &credentials.password)?)).await
}

async fn soulseek_disconnect() -> ApiResult {
    json(|| Ok(soulseek::disconnect()?)).await
}

#[derive(Deserialize)]
struct SearchRequest {
    query: String,
}

async fn soulseek_search(Json(request): Json<SearchRequest>) -> ApiResult {
    let query = request.query.trim().to_string();
    if query.chars().count() < 3 {
        return Err(ApiError::bad_request("слишком короткий запрос"));
    }
    json(move || Ok(json!({"id": soulseek::start_search(&query)?}))).await
}

async fn soulseek_results(Path(id): Path<String>) -> ApiResult {
    json(move || Ok(soulseek::search_results(&id)?)).await
}

#[derive(Deserialize)]
struct DownloadRequest {
    username: String,
    directory: String,
    title: Option<String>,
}

async fn soulseek_download(Json(request): Json<DownloadRequest>) -> ApiResult {
    json(move || Ok(Value::Object(soulseek::download(&request.username, &request.directory, request.title.as_deref())?))).await
}

async fn share_target(mut multipart: Multipart) -> Response {
    let Ok(fields) = read_torrent(&mut multipart).await else {
        return Redirect::to("/downloads?share_error=no-magnet").into_response();
    };
    let result = tokio::task::spawn_blocking(move || {
        let mut errors: Vec<String> = Vec::new();
        let mut added = 0;
        let mut text = Vec::new();
        for (key, data) in fields {
            let (name, filename) = key.split_once('\0').unwrap_or((&key, ""));
            if name == "torrent" {
                if data.is_empty() || data.len() > MAX_TORRENT_SIZE {
                    continue;
                }
                match torrents::add_torrent_file(filename, &data) {
                    Ok(_) => added += 1,
                    Err(error) => errors.push(error.to_string()),
                }
            } else if matches!(name, "title" | "text" | "url") {
                text.push(String::from_utf8_lossy(&data).into_owned());
            }
        }
        for magnet in MAGNET_RE.find_iter(&text.join(" ")) {
            match torrents::add_magnet(magnet.as_str()) {
                Ok(_) => added += 1,
                Err(error) => errors.push(error.to_string()),
            }
        }
        (added, errors)
    })
    .await;
    let (added, errors) = result.unwrap_or((0, Vec::new()));
    if added > 0 {
        return Redirect::to("/downloads?shared=1").into_response();
    }
    let reason = errors.first().cloned().unwrap_or_else(|| "no-magnet".to_string());
    Redirect::to(&format!("/downloads?share_error={}", urlencoding::encode(&reason))).into_response()
}
