use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::LazyLock;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use parking_lot::Mutex;
use regex::Regex;
use serde_json::Value;
use sha1::{Digest, Sha1};
use unicode_normalization::UnicodeNormalization;

use crate::config::settings;
use crate::db::now;
use crate::files;
use crate::http::client;

const SEARCH_URL: &str = "https://api.deezer.com/search/artist";
const MISSING_TTL: f64 = 14.0 * 24.0 * 3600.0;
const ERROR_RETRY: f64 = 6.0 * 3600.0;
const REQUEST_GAP: Duration = Duration::from_millis(300);
const EMPTY_PICTURE: &str = "/artist//";
const EMPTY_HASH: &str = "d41d8cd98f00b204e9800998ecf8427e";

static SPLIT_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s*(?:,|&|/|;|\bfeat\.?|\bft\.?|\bx\b|\bvs\.?)\s+").unwrap());
static QUEUE: LazyLock<Mutex<VecDeque<String>>> = LazyLock::new(|| Mutex::new(VecDeque::new()));
static PENDING: LazyLock<Mutex<HashSet<String>>> = LazyLock::new(|| Mutex::new(HashSet::new()));
static FAILED: LazyLock<Mutex<HashMap<String, f64>>> = LazyLock::new(|| Mutex::new(HashMap::new()));
static WORKER: AtomicBool = AtomicBool::new(false);

pub fn name_key(name: &str) -> String {
    caseless::default_case_fold_str(name).nfkd().filter(|ch| ch.is_alphanumeric()).collect()
}

fn directory() -> PathBuf {
    let path = settings().data_dir.join("artist_photos");
    let _ = std::fs::create_dir_all(&path);
    path
}

fn base(name: &str) -> Option<PathBuf> {
    let key = name_key(name);
    if key.is_empty() {
        return None;
    }
    Some(directory().join(hex::encode(Sha1::digest(key.as_bytes()))))
}

pub fn photo_path(name: &str) -> Option<PathBuf> {
    let path = base(name)?.with_extension("jpg");
    if path.exists() { Some(path) } else { None }
}

pub fn has_photo(name: &str) -> bool {
    photo_path(name).is_some()
}

fn known(name: &str) -> bool {
    let Some(base) = base(name) else {
        return true;
    };
    if base.with_extension("jpg").exists() {
        return true;
    }
    if files::age_seconds(&base.with_extension("none")).is_some_and(|age| age < MISSING_TTL) {
        return true;
    }
    FAILED.lock().get(&name_key(name)).is_some_and(|failed_at| now() - failed_at < ERROR_RETRY)
}

fn pick(name: &str, candidates: &[Value]) -> Option<String> {
    let key = name_key(name);
    let mut best: Option<(i64, String)> = None;
    for candidate in candidates {
        if name_key(candidate["name"].as_str().unwrap_or("")) != key {
            continue;
        }
        let picture = candidate["picture_xl"].as_str().filter(|url| !url.is_empty()).or(candidate["picture_big"].as_str()).unwrap_or("");
        if picture.is_empty() || picture.contains(EMPTY_PICTURE) || picture.contains(EMPTY_HASH) {
            continue;
        }
        let fans = candidate["nb_fan"].as_i64().unwrap_or(0);
        if best.as_ref().is_none_or(|(best_fans, _)| fans > *best_fans) {
            best = Some((fans, picture.to_string()));
        }
    }
    best.map(|(_, picture)| picture)
}

fn try_fetch(name: &str, base: &std::path::Path) -> anyhow::Result<bool> {
    let mut names = vec![name.to_string()];
    let parts: Vec<&str> = SPLIT_RE.split(name).filter(|part| !part.trim().is_empty()).collect();
    if parts.len() > 1 {
        names.push(parts[0].to_string());
    }
    for query in names {
        let response: Value = client().get(SEARCH_URL).query(&[("q", query.as_str()), ("limit", "10")]).send()?.error_for_status()?.json()?;
        let Some(picture) = pick(&query, response["data"].as_array().map(Vec::as_slice).unwrap_or(&[])) else {
            continue;
        };
        let image = client().get(&picture).send()?.error_for_status()?;
        let final_url = image.url().to_string();
        let data = image.bytes()?;
        if final_url.contains(EMPTY_HASH) || data.len() < 1024 {
            continue;
        }
        files::write_atomic(&base.with_extension("jpg"), &data)?;
        let _ = std::fs::remove_file(base.with_extension("none"));
        return Ok(true);
    }
    Ok(false)
}

pub fn fetch(name: &str) -> bool {
    let Some(base) = base(name) else {
        return false;
    };
    match try_fetch(name, &base) {
        Ok(true) => true,
        Ok(false) => {
            files::touch(&base.with_extension("none"));
            false
        }
        Err(error) => {
            log::warn!("artist photo {name}: {error}");
            FAILED.lock().insert(name_key(name), now());
            false
        }
    }
}

pub fn fetch_if_unknown(name: &str) -> bool {
    if known(name) {
        return false;
    }
    fetch(name)
}

pub fn ensure(names: &[String]) {
    {
        let mut pending = PENDING.lock();
        let mut queue = QUEUE.lock();
        for name in names {
            let key = name_key(name);
            if key.is_empty() || pending.contains(&key) || known(name) {
                continue;
            }
            pending.insert(key);
            queue.push_back(name.clone());
        }
        if queue.is_empty() {
            return;
        }
    }
    if WORKER.swap(true, Ordering::SeqCst) {
        return;
    }
    let _ = std::thread::Builder::new().name("artist-photos".into()).spawn(|| {
        loop {
            let next = QUEUE.lock().pop_front();
            let Some(name) = next else {
                WORKER.store(false, Ordering::SeqCst);
                if QUEUE.lock().is_empty() || WORKER.swap(true, Ordering::SeqCst) {
                    return;
                }
                continue;
            };
            if !known(&name) {
                fetch(&name);
            }
            PENDING.lock().remove(&name_key(&name));
            std::thread::sleep(REQUEST_GAP);
        }
    });
}
