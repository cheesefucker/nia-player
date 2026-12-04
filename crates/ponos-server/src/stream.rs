use std::collections::HashMap;
use std::path::{Path as FsPath, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, LazyLock};

use axum::Router;
use axum::body::Body;
use axum::extract::{Path, Query};
use axum::http::{HeaderMap, header};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use parking_lot::Mutex;
use serde::Deserialize;
use tokio_util::io::ReaderStream;

use ponos_core::config::settings;
use ponos_core::db;

use crate::error::{ApiError, blocking};
use crate::files::serve_file;

static SEGMENT_LOCKS: LazyLock<Mutex<HashMap<i64, Arc<Mutex<()>>>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

pub fn routes() -> Router {
    Router::new().route("/api/tracks/{id}/stream", get(stream))
}

pub fn media_type(format: &str) -> Option<&'static str> {
    match format {
        "mp3" => Some("audio/mpeg"),
        "flac" => Some("audio/flac"),
        "ogg" | "opus" => Some("audio/ogg"),
        "m4a" => Some("audio/mp4"),
        "aac" => Some("audio/aac"),
        "wav" => Some("audio/wav"),
        _ => None,
    }
}

fn opus_bitrate(quality: &str) -> &'static str {
    if quality == "low" { "64k" } else { "160k" }
}

fn time_args(start: Option<f64>, end: Option<f64>) -> Vec<String> {
    let mut args = Vec::new();
    if let Some(start) = start.filter(|start| *start != 0.0) {
        args.push("-ss".to_string());
        args.push(format!("{start:.3}"));
    }
    if let Some(end) = end.filter(|end| *end != 0.0) {
        args.push("-to".to_string());
        args.push(format!("{end:.3}"));
    }
    args
}

#[derive(Clone)]
pub struct TrackFile {
    pub id: i64,
    pub file: PathBuf,
    pub start: Option<f64>,
    pub end: Option<f64>,
    pub mtime: f64,
    pub format: String,
    pub title: String,
    pub artist: String,
}

pub fn load_track(id: i64) -> Result<TrackFile, ApiError> {
    let conn = db::connect()?;
    conn.query_row("SELECT file, start, end, mtime, format, title, artist FROM tracks WHERE id = ?", [id], |row| {
        Ok(TrackFile {
            id,
            file: PathBuf::from(row.get::<_, String>(0)?),
            start: row.get(1)?,
            end: row.get(2)?,
            mtime: row.get(3)?,
            format: row.get(4)?,
            title: row.get(5)?,
            artist: row.get(6)?,
        })
    })
    .map_err(|_| ApiError::not_found("track not found"))
}

pub fn segment_file(track: &TrackFile) -> Result<PathBuf, ApiError> {
    let target = settings().segments_dir().join(format!("{}.flac", track.id));
    let lock = SEGMENT_LOCKS.lock().entry(track.id).or_insert_with(|| Arc::new(Mutex::new(()))).clone();
    let _guard = lock.lock();
    if ponos_core::files::mtime(&target).is_some_and(|mtime| mtime >= track.mtime) {
        return Ok(target);
    }
    std::fs::create_dir_all(settings().segments_dir())?;
    let partial = target.with_extension("part.flac");
    let output = ponos_core::process::command(&settings().ffmpeg)
        .args(["-nostdin", "-y", "-loglevel", "error"])
        .args(time_args(track.start, track.end))
        .arg("-i")
        .arg(&track.file)
        .args(["-map", "0:a:0", "-c:a", "flac"])
        .arg(&partial)
        .output()?;
    if !output.status.success() {
        let _ = std::fs::remove_file(&partial);
        let stderr = String::from_utf8_lossy(&output.stderr);
        let tail: String = stderr.chars().rev().take(300).collect::<Vec<_>>().into_iter().rev().collect();
        return Err(ApiError::internal(format!("ffmpeg failed: {tail}")));
    }
    std::fs::rename(&partial, &target)?;
    Ok(target)
}

pub fn transcode(source: &FsPath, start: Option<f64>, end: Option<f64>, bitrate: &str) -> Result<Response, ApiError> {
    let mut command = tokio::process::Command::new(&settings().ffmpeg);
    #[cfg(windows)]
    command.creation_flags(ponos_core::process::CREATE_NO_WINDOW);
    let mut child = command
        .args(["-nostdin", "-loglevel", "error"])
        .args(time_args(start, end))
        .arg("-i")
        .arg(source)
        .args(["-map", "0:a:0", "-c:a", "libopus", "-b:a", bitrate, "-f", "ogg", "pipe:1"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .kill_on_drop(true)
        .spawn()?;
    let stdout = child.stdout.take().ok_or_else(|| ApiError::internal("ffmpeg stdout"))?;
    let stream = ReaderStream::with_capacity(stdout, 64 * 1024);
    let guarded = futures_util::StreamExt::map(stream, move |chunk| {
        let _keep = &child;
        chunk
    });
    Ok(([(header::CONTENT_TYPE, "audio/ogg")], Body::from_stream(guarded)).into_response())
}

#[derive(Deserialize)]
struct QualityQuery {
    quality: Option<String>,
}

async fn stream(Path(id): Path<i64>, Query(query): Query<QualityQuery>, headers: HeaderMap) -> Result<Response, ApiError> {
    let quality = query.quality.unwrap_or_else(|| "original".to_string());
    if !matches!(quality.as_str(), "original" | "high" | "low") {
        return Err(ApiError::new(422, "invalid quality"));
    }
    let track = blocking(move || load_track(id)).await?;
    if !track.file.exists() {
        return Err(ApiError::new(410, "file is gone, rescan library"));
    }
    if quality != "original" {
        return transcode(&track.file, track.start, track.end, opus_bitrate(&quality));
    }
    if track.start.is_some() {
        let segment = blocking(move || segment_file(&track)).await?;
        return serve_file(&segment, &headers, "audio/flac", &[]).await;
    }
    match media_type(&track.format) {
        Some(kind) => serve_file(&track.file, &headers, kind, &[]).await,
        None => transcode(&track.file, None, None, opus_bitrate("high")),
    }
}
