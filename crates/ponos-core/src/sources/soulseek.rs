use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::Duration;

use indexmap::IndexMap;
use regex::Regex;
use reqwest::blocking::{Client, RequestBuilder, Response};
use serde_json::{Map, Value, json};

use crate::config::settings;
use crate::db::{self, now};
use crate::downloads::{self, Field, text};
use crate::library_build::{album_base_key, compact, library_index};
use crate::library_import::import_into_library;

pub const SOURCE: &str = "soulseek";
const AUDIO_EXTS: [&str; 11] = ["flac", "mp3", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "alac", "aiff"];
const EXTRA_EXTS: [&str; 6] = ["jpg", "jpeg", "png", "webp", "cue", "log"];
const LOSSLESS_EXTS: [&str; 6] = ["flac", "wav", "wv", "ape", "alac", "aiff"];
const FAILED_STATES: [&str; 5] = ["Errored", "Rejected", "TimedOut", "Cancelled", "Aborted"];
const MAX_EXTRA_FILE_SIZE: i64 = 30 * 1024 * 1024;

static CLIENT: LazyLock<Client> = LazyLock::new(|| Client::builder().timeout(Duration::from_secs(30)).build().expect("slskd client"));
static ARTIST_DASH_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s+-\s+").unwrap());
static YEAR_PREFIX_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*[\(\[]?\d{4}[\)\]]?\s*[-.]?\s*").unwrap());

#[derive(Debug, thiserror::Error)]
#[error("{0}")]
pub struct SoulseekError(pub String);

type Result<T> = std::result::Result<T, SoulseekError>;

fn call(path: &str, build: impl FnOnce(&Client, String) -> RequestBuilder) -> Result<Response> {
    let url = format!("{}/api/v0{path}", settings().slskd_url.trim_end_matches('/'));
    let response =
        build(&CLIENT, url).header("X-API-Key", &settings().slskd_api_key).send().map_err(|error| SoulseekError(format!("slskd недоступен: {error}")))?;
    let status = response.status().as_u16();
    if status >= 400 {
        let body = response.text().unwrap_or_default();
        if status == 409 && body.contains("logged in") {
            return Err(SoulseekError("Soulseek не подключён — подключи его в Настройках".into()));
        }
        let short: String = body.chars().take(200).collect();
        return Err(SoulseekError(format!("slskd {path}: {status} {short}")));
    }
    Ok(response)
}

fn get_json(path: &str) -> Result<Value> {
    call(path, |client, url| client.get(url))?.json().map_err(|error| SoulseekError(error.to_string()))
}

fn extension(name: &str) -> String {
    name.rsplit_once('.').map(|(_, ext)| ext.to_lowercase()).unwrap_or_default()
}

fn split_remote(path: &str) -> (&str, &str) {
    path.rsplit_once('\\').unwrap_or(("", path))
}

fn config_path() -> PathBuf {
    settings().data_dir.join("slskd").join("slskd.yml")
}

fn read_config() -> Result<serde_yaml_ng::Value> {
    let path = config_path();
    let raw = std::fs::read_to_string(&path).map_err(|_| SoulseekError(format!("не найден конфиг slskd: {}", path.display())))?;
    let parsed: serde_yaml_ng::Value = serde_yaml_ng::from_str(&raw).map_err(|error| SoulseekError(error.to_string()))?;
    Ok(if parsed.is_null() { serde_yaml_ng::Value::Mapping(Default::default()) } else { parsed })
}

fn write_config(config: &serde_yaml_ng::Value) -> Result<()> {
    let path = config_path();
    let temporary = path.with_extension("tmp");
    let raw = serde_yaml_ng::to_string(config).map_err(|error| SoulseekError(error.to_string()))?;
    std::fs::write(&temporary, raw).map_err(|error| SoulseekError(error.to_string()))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&temporary, std::fs::Permissions::from_mode(0o600));
    }
    std::fs::rename(&temporary, &path).map_err(|error| SoulseekError(error.to_string()))
}

fn soulseek_section(config: &mut serde_yaml_ng::Value) -> &mut serde_yaml_ng::Mapping {
    let root = config.as_mapping_mut().expect("mapping");
    let key = serde_yaml_ng::Value::String("soulseek".into());
    if !root.get(&key).is_some_and(|value| value.is_mapping()) {
        root.insert(key.clone(), serde_yaml_ng::Value::Mapping(Default::default()));
    }
    root.get_mut(&key).and_then(|value| value.as_mapping_mut()).expect("mapping")
}

pub fn configured_username() -> Option<String> {
    let config = read_config().ok()?;
    config.get("soulseek")?.get("username")?.as_str().filter(|name| !name.is_empty()).map(str::to_string)
}

pub fn server_status() -> Result<Value> {
    let data = get_json("/application")?;
    let server = &data["server"];
    let flag = |key: &str| server[key].as_bool().unwrap_or(false);
    Ok(json!({
        "ok": true,
        "connected": flag("isConnected"),
        "logged_in": flag("isLoggedIn"),
        "connecting": flag("isConnecting") || flag("isLoggingIn"),
        "state": server["state"],
        "username": configured_username(),
    }))
}

fn wait_for_option(username: Option<&str>, timeout: Duration) -> Result<()> {
    let deadline = std::time::Instant::now() + timeout;
    while std::time::Instant::now() < deadline {
        let options = get_json("/options")?;
        if options["soulseek"]["username"].as_str() == username {
            return Ok(());
        }
        std::thread::sleep(Duration::from_millis(500));
    }
    Err(SoulseekError("slskd не подхватил новые настройки".into()))
}

fn disconnect_server() {
    let _ = call("/server", |client, url| client.delete(url).json(&json!("ponos: switching account")));
}

pub fn connect(username: &str, password: &str) -> anyhow::Result<Value> {
    let username = username.trim();
    if username.is_empty() || password.is_empty() {
        anyhow::bail!(crate::BadRequest("нужны ник и пароль".into()));
    }
    if username.chars().count() > 30 {
        anyhow::bail!(crate::BadRequest("ник слишком длинный (максимум 30 символов)".into()));
    }
    let mut config = read_config()?;
    let section = soulseek_section(&mut config);
    section.insert("username".into(), username.into());
    section.insert("password".into(), password.into());
    write_config(&config)?;
    wait_for_option(Some(username), Duration::from_secs(15))?;
    if server_status()?["connected"].as_bool().unwrap_or(false) {
        disconnect_server();
        std::thread::sleep(Duration::from_secs(1));
    }
    if let Err(error) = call("/server", |client, url| client.put(url)) {
        let mut status = server_status()?;
        status["error"] = Value::String(error.0);
        return Ok(status);
    }
    let started = std::time::Instant::now();
    let mut status = server_status()?;
    while started.elapsed() < Duration::from_secs(20) {
        status = server_status()?;
        if status["logged_in"].as_bool().unwrap_or(false) {
            return Ok(status);
        }
        let idle = !status["connecting"].as_bool().unwrap_or(false) && !status["connected"].as_bool().unwrap_or(false);
        if idle && started.elapsed() > Duration::from_secs(5) {
            break;
        }
        std::thread::sleep(Duration::from_secs(1));
    }
    status["error"] = Value::String("не удалось войти: неверный пароль для этого ника или сервер Soulseek недоступен".into());
    Ok(status)
}

pub fn disconnect() -> anyhow::Result<Value> {
    disconnect_server();
    let mut config = read_config()?;
    let section = soulseek_section(&mut config);
    section.remove("username");
    section.remove("password");
    write_config(&config)?;
    let _ = wait_for_option(None, Duration::from_secs(5));
    Ok(server_status()?)
}

pub fn start_search(query: &str) -> Result<String> {
    let id = uuid::Uuid::new_v4().to_string();
    call("/searches", |client, url| {
        client.post(url).json(&json!({
            "id": id,
            "searchText": query,
            "searchTimeout": 15000,
            "filterResponses": true,
            "minimumResponseFileCount": 1,
            "responseLimit": 200,
            "fileLimit": 20000,
        }))
    })?;
    Ok(id)
}

fn score(candidate: &Value) -> f64 {
    let format = candidate["format"].as_str().unwrap_or("");
    let bitrate = candidate["bitrate"].as_i64().unwrap_or(0);
    let mut score = 0.0;
    if LOSSLESS_EXTS.contains(&format) {
        score += 1000.0;
    } else if format == "mp3" && bitrate >= 300 {
        score += 600.0;
    } else if format == "mp3" {
        score += 300.0;
    }
    if candidate["free_slot"].as_bool().unwrap_or(false) {
        score += 400.0;
    }
    score -= candidate["queue_length"].as_i64().unwrap_or(0).min(50) as f64 * 5.0;
    score += (candidate["upload_speed"].as_f64().unwrap_or(0.0) / 1024.0 / 1024.0).min(10.0) * 30.0;
    score += candidate["track_count"].as_i64().unwrap_or(0).min(30) as f64 * 3.0;
    score
}

fn in_library(candidate: &Value, index: &[(String, String)]) -> bool {
    let name = candidate["name"].as_str().unwrap_or("");
    let title_part = ARTIST_DASH_RE.split(name).last().unwrap_or(name);
    let title_part = YEAR_PREFIX_RE.replace(title_part, "");
    let base = album_base_key(&title_part);
    let path = compact(candidate["directory"].as_str().unwrap_or(""));
    index.iter().any(|(album_key, artist)| base == *album_key && !artist.is_empty() && path.contains(artist.as_str()))
}

pub fn search_results(search_id: &str) -> Result<Value> {
    let state = get_json(&format!("/searches/{search_id}"))?;
    let responses = get_json(&format!("/searches/{search_id}/responses"))?;
    let responses = responses.as_array().cloned().unwrap_or_default();
    let mut candidates: Vec<Value> = Vec::new();
    for response in &responses {
        let mut by_dir: IndexMap<String, Vec<&Value>> = IndexMap::new();
        for file in response["files"].as_array().into_iter().flatten() {
            let (directory, _) = split_remote(file["filename"].as_str().unwrap_or(""));
            by_dir.entry(directory.to_string()).or_default().push(file);
        }
        for (directory, files) in by_dir {
            let mut audio: Vec<&Value> =
                files.into_iter().filter(|file| AUDIO_EXTS.contains(&extension(file["filename"].as_str().unwrap_or("")).as_str())).collect();
            if audio.is_empty() {
                continue;
            }
            let mut formats: IndexMap<String, usize> = IndexMap::new();
            for file in &audio {
                *formats.entry(extension(file["filename"].as_str().unwrap_or(""))).or_insert(0) += 1;
            }
            let main_format = formats.iter().fold((String::new(), 0), |best, (format, count)| if *count > best.1 { (format.clone(), *count) } else { best }).0;
            let bitrates: Vec<i64> = audio.iter().filter_map(|file| file["bitRate"].as_i64()).filter(|rate| *rate != 0).collect();
            let sample = audio.iter().find(|file| file["sampleRate"].as_i64().is_some_and(|rate| rate != 0)).copied();
            let parts: Vec<&str> = directory.split('\\').filter(|part| !part.is_empty()).collect();
            audio.sort_by(|first, second| first["filename"].as_str().cmp(&second["filename"].as_str()));
            let tracks: Vec<String> = audio.iter().take(40).map(|file| split_remote(file["filename"].as_str().unwrap_or("")).1.to_string()).collect();
            candidates.push(json!({
                "username": response["username"],
                "directory": directory,
                "name": parts.last().copied().unwrap_or(directory.as_str()),
                "parent": if parts.len() > 1 { parts[parts.len() - 2] } else { "" },
                "track_count": audio.len(),
                "size": audio.iter().map(|file| file["size"].as_i64().unwrap_or(0)).sum::<i64>(),
                "duration": audio.iter().map(|file| file["length"].as_i64().unwrap_or(0)).sum::<i64>(),
                "format": main_format,
                "bitrate": if bitrates.is_empty() { Value::Null } else { json!((bitrates.iter().sum::<i64>() as f64 / bitrates.len() as f64).round() as i64) },
                "bit_depth": sample.map(|file| file["bitDepth"].clone()).unwrap_or(Value::Null),
                "sample_rate": sample.map(|file| file["sampleRate"].clone()).unwrap_or(Value::Null),
                "free_slot": response["hasFreeUploadSlot"].as_bool().unwrap_or(false),
                "upload_speed": response["uploadSpeed"].as_i64().unwrap_or(0),
                "queue_length": response["queueLength"].as_i64().unwrap_or(0),
                "tracks": tracks,
            }));
        }
    }
    let index = db::connect().ok().and_then(|conn| library_index(&conn).ok()).unwrap_or_default();
    for candidate in candidates.iter_mut() {
        candidate["score"] = json!(score(candidate));
        candidate["in_library"] = json!(in_library(candidate, &index));
    }
    candidates.sort_by(|first, second| second["score"].as_f64().partial_cmp(&first["score"].as_f64()).unwrap_or(std::cmp::Ordering::Equal));
    candidates.truncate(80);
    Ok(json!({
        "id": search_id,
        "complete": state["isComplete"].as_bool().unwrap_or(false),
        "response_count": state["responseCount"].as_i64().unwrap_or(responses.len() as i64),
        "results": candidates,
    }))
}

fn directory_files(username: &str, directory: &str) -> Result<Vec<(String, i64)>> {
    let listing: Value =
        call(&format!("/users/{}/directory", urlencoding::encode(username)), |client, url| client.post(url).json(&json!({"directory": directory})))?
            .json()
            .map_err(|error| SoulseekError(error.to_string()))?;
    let mut files = Vec::new();
    for entry in listing.as_array().into_iter().flatten() {
        let base = entry["name"].as_str().unwrap_or(directory);
        for file in entry["files"].as_array().into_iter().flatten() {
            let name = file["filename"].as_str().unwrap_or("");
            let full = if name.contains('\\') { name.to_string() } else { format!("{base}\\{name}") };
            files.push((full, file["size"].as_i64().unwrap_or(0)));
        }
    }
    Ok(files)
}

pub fn download(username: &str, directory: &str, title: Option<&str>) -> anyhow::Result<Map<String, Value>> {
    let files = directory_files(username, directory).map_err(|error| SoulseekError(format!("не удалось открыть папку у {username}: {error}")))?;
    let wanted: Vec<(String, i64)> = files
        .into_iter()
        .filter(|(name, size)| {
            let ext = extension(name);
            AUDIO_EXTS.contains(&ext.as_str()) || (EXTRA_EXTS.contains(&ext.as_str()) && *size <= MAX_EXTRA_FILE_SIZE)
        })
        .collect();
    if !wanted.iter().any(|(name, _)| AUDIO_EXTS.contains(&extension(name).as_str())) {
        return Err(SoulseekError("в папке нет аудиофайлов".into()).into());
    }
    let payload: Vec<Value> = wanted.iter().map(|(name, size)| json!({"filename": name, "size": size})).collect();
    call(&format!("/transfers/downloads/{}", urlencoding::encode(username)), |client, url| client.post(url).json(&payload))?;
    let fallback = directory.split('\\').filter(|part| !part.is_empty()).next_back().unwrap_or(directory).to_string();
    let name = title.filter(|title| !title.is_empty()).map(str::to_string).unwrap_or(fallback);
    downloads::create(
        SOURCE,
        &format!("{username}|{directory}"),
        &name,
        json!({"username": username, "directory": directory, "files": wanted.iter().map(|(name, _)| name).collect::<Vec<_>>()}),
    )
}

pub fn remove(meta: &Value) -> Result<()> {
    let username = meta["username"].as_str().unwrap_or("");
    let transfers = get_json(&format!("/transfers/downloads/{}", urlencoding::encode(username)))?;
    let wanted: HashSet<&str> = meta["files"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
    for directory in transfers["directories"].as_array().into_iter().flatten() {
        for transfer in directory["files"].as_array().into_iter().flatten() {
            if wanted.contains(transfer["filename"].as_str().unwrap_or("")) {
                let id = transfer["id"].as_str().unwrap_or("");
                let _ = call(&format!("/transfers/downloads/{}/{id}?remove=true", urlencoding::encode(username)), |client, url| client.delete(url));
            }
        }
    }
    Ok(())
}

fn local_dir(directory: &str, files: &[String]) -> Option<PathBuf> {
    let name = directory.split('\\').filter(|part| !part.is_empty()).next_back()?;
    let candidate = settings().soulseek_dir().join(name);
    if candidate.is_dir() {
        return Some(candidate);
    }
    let first = split_remote(files.first()?).1;
    walkdir::WalkDir::new(settings().soulseek_dir())
        .into_iter()
        .flatten()
        .find(|entry| entry.file_name().to_string_lossy() == first)
        .and_then(|entry| entry.path().parent().map(Path::to_path_buf))
}

pub fn sync() {
    let items = downloads::active(SOURCE);
    if items.is_empty() {
        return;
    }
    let Ok(users) = get_json("/transfers/downloads") else {
        return;
    };
    let mut transfers: HashMap<(String, String), Value> = HashMap::new();
    for user in users.as_array().into_iter().flatten() {
        let username = user["username"].as_str().unwrap_or("").to_string();
        for directory in user["directories"].as_array().into_iter().flatten() {
            for transfer in directory["files"].as_array().into_iter().flatten() {
                transfers.insert((username.clone(), transfer["filename"].as_str().unwrap_or("").to_string()), transfer.clone());
            }
        }
    }
    for item in items {
        let id = item["id"].as_i64().unwrap_or(0);
        let meta = &item["meta"];
        let username = meta["username"].as_str().unwrap_or("").to_string();
        let files: Vec<String> = meta["files"].as_array().into_iter().flatten().filter_map(|file| file.as_str().map(str::to_string)).collect();
        let known: Vec<&Value> = files.iter().filter_map(|file| transfers.get(&(username.clone(), file.clone()))).collect();
        if known.is_empty() {
            if now() - item["created_at"].as_f64().unwrap_or(0.0) > 120.0 {
                downloads::mark_error(id, "загрузки пропали из slskd");
            }
            continue;
        }
        let state = |transfer: &Value| transfer["state"].as_str().unwrap_or("").to_string();
        let total = known.iter().map(|transfer| transfer["size"].as_i64().unwrap_or(0)).sum::<i64>().max(1);
        let transferred: i64 = known.iter().map(|transfer| transfer["bytesTransferred"].as_i64().unwrap_or(0)).sum();
        let succeeded: Vec<&&Value> = known.iter().filter(|transfer| state(transfer).contains("Succeeded")).collect();
        let failed: Vec<&&Value> = known.iter().filter(|transfer| FAILED_STATES.iter().any(|failed| state(transfer).contains(failed))).collect();
        let finished = succeeded.len() + failed.len() == files.len() && known.len() == files.len();
        let in_progress: Vec<&&Value> = known.iter().filter(|transfer| state(transfer).contains("InProgress")).collect();
        let speed = in_progress.iter().map(|transfer| transfer["averageSpeed"].as_f64().unwrap_or(0.0)).sum::<f64>() as i64;
        if !finished {
            let remaining = total - transferred;
            downloads::update(
                id,
                &[
                    ("status", text(if !in_progress.is_empty() || transferred > 0 { "downloading" } else { "queued" })),
                    ("progress", Field::Real(Some(transferred as f64 / total as f64))),
                    ("size", Field::Int(Some(total))),
                    ("speed", Field::Int(Some(speed))),
                    ("eta", Field::Int(if speed > 0 { Some(remaining / speed) } else { None })),
                ],
            );
            continue;
        }
        let is_audio = |transfer: &&&&Value| AUDIO_EXTS.contains(&extension(transfer["filename"].as_str().unwrap_or("")).as_str());
        let audio_ok = succeeded.iter().filter(is_audio).count();
        let audio_failed = failed.iter().filter(is_audio).count();
        if audio_ok == 0 || audio_failed > 0 {
            downloads::mark_error(id, &format!("не скачалось {audio_failed} из {} треков (пользователь отклонил или отвалился)", audio_failed + audio_ok));
            continue;
        }
        downloads::update(
            id,
            &[("status", text("importing")), ("progress", Field::Real(Some(1.0))), ("speed", Field::Int(Some(0))), ("eta", Field::Int(None))],
        );
        let Some(local) = local_dir(meta["directory"].as_str().unwrap_or(""), &files) else {
            downloads::mark_error(id, "не нашёл скачанную папку на диске");
            continue;
        };
        match import_into_library(&local, item["title"].as_str().unwrap_or(""), true) {
            Ok(destination) => {
                downloads::update(
                    id,
                    &[("status", text("done")), ("library_dir", text(&destination.to_string_lossy())), ("finished_at", Field::Real(Some(now())))],
                );
                downloads::request_scan();
            }
            Err(error) => downloads::mark_error(id, &format!("импорт не удался: {error}")),
        }
    }
}
