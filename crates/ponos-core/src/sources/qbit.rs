use std::sync::LazyLock;
use std::time::Duration;

use parking_lot::Mutex;
use reqwest::blocking::{Client, Response, multipart};
use serde_json::Value;

use crate::config::settings;

pub const COMPLETED_STATES: [&str; 7] = ["uploading", "stalledUP", "pausedUP", "stoppedUP", "queuedUP", "forcedUP", "checkingUP"];
pub const ERROR_STATES: [&str; 2] = ["error", "missingFiles"];
const CATEGORY: &str = "ponos";

#[derive(Debug, thiserror::Error)]
#[error("{0}")]
pub struct QbitError(pub String);

struct State {
    logged_in: bool,
}

static CLIENT: LazyLock<Client> =
    LazyLock::new(|| Client::builder().timeout(Duration::from_secs(15)).cookie_store(true).build().expect("qbit client"));
static STATE: LazyLock<Mutex<State>> = LazyLock::new(|| Mutex::new(State { logged_in: false }));

fn url(path: &str) -> String {
    format!("{}{path}", settings().qbit_url.trim_end_matches('/'))
}

fn login() -> Result<(), QbitError> {
    let response = CLIENT
        .post(url("/api/v2/auth/login"))
        .header("Referer", &settings().qbit_url)
        .form(&[("username", settings().qbit_username.as_str()), ("password", settings().qbit_password.as_str())])
        .send()
        .map_err(|error| QbitError(format!("qBittorrent unavailable: {error}")))?;
    let status = response.status().as_u16();
    let body = response.text().unwrap_or_default();
    if status == 204 || (status == 200 && body.trim() == "Ok.") {
        STATE.lock().logged_in = true;
        return Ok(());
    }
    Err(QbitError(format!("qBittorrent login failed: {status} {}", body.trim())))
}

fn request(path: &str, build: impl Fn() -> reqwest::blocking::RequestBuilder) -> Result<Response, QbitError> {
    if !STATE.lock().logged_in {
        login()?;
    }
    let send = || build().send().map_err(|error| {
        STATE.lock().logged_in = false;
        QbitError(format!("qBittorrent unavailable: {error}"))
    });
    let mut response = send()?;
    if response.status().as_u16() == 403 {
        login()?;
        response = send()?;
    }
    if response.status().as_u16() >= 400 {
        let status = response.status().as_u16();
        return Err(QbitError(format!("qBittorrent {path}: {status} {}", response.text().unwrap_or_default().trim())));
    }
    Ok(response)
}

fn get(path: &str, query: &[(&str, &str)]) -> Result<Response, QbitError> {
    let query: Vec<(String, String)> = query.iter().map(|(key, value)| (key.to_string(), value.to_string())).collect();
    request(path, || CLIENT.get(url(path)).query(&query))
}

fn post(path: &str, form: &[(&str, String)]) -> Result<Response, QbitError> {
    let form: Vec<(String, String)> = form.iter().map(|(key, value)| (key.to_string(), value.clone())).collect();
    request(path, || CLIENT.post(url(path)).form(&form))
}

fn ensure_category() -> Result<(), QbitError> {
    let categories: Value = get("/api/v2/torrents/categories", &[])?.json().unwrap_or(Value::Null);
    if categories.get(CATEGORY).is_none() {
        post(
            "/api/v2/torrents/createCategory",
            &[("category", CATEGORY.to_string()), ("savePath", settings().torrents_dir().to_string_lossy().into_owned())],
        )?;
    }
    Ok(())
}

pub fn add_magnet(magnet: &str) -> Result<(), QbitError> {
    ensure_category()?;
    post(
        "/api/v2/torrents/add",
        &[("urls", magnet.to_string()), ("category", CATEGORY.to_string()), ("savepath", settings().torrents_dir().to_string_lossy().into_owned())],
    )?;
    Ok(())
}

pub fn add_file(filename: &str, data: &[u8]) -> Result<(), QbitError> {
    ensure_category()?;
    let path = "/api/v2/torrents/add";
    request(path, || {
        let part = multipart::Part::bytes(data.to_vec()).file_name(filename.to_string()).mime_str("application/x-bittorrent").expect("mime");
        let form = multipart::Form::new()
            .text("category", CATEGORY)
            .text("savepath", settings().torrents_dir().to_string_lossy().into_owned())
            .part("torrents", part);
        CLIENT.post(url(path)).multipart(form)
    })?;
    Ok(())
}

pub fn torrents() -> Result<Vec<Value>, QbitError> {
    let response = get("/api/v2/torrents/info", &[("category", CATEGORY)])?;
    response.json().map_err(|error| QbitError(format!("qBittorrent: {error}")))
}

pub fn delete(info_hash: &str, delete_files: bool) -> Result<(), QbitError> {
    post("/api/v2/torrents/delete", &[("hashes", info_hash.to_string()), ("deleteFiles", delete_files.to_string())])?;
    Ok(())
}

pub fn version() -> Result<String, QbitError> {
    get("/api/v2/app/version", &[])?.text().map_err(|error| QbitError(error.to_string()))
}
