use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, LazyLock};

use parking_lot::Mutex;
use serde_json::{Value, json};
use sha1::{Digest, Sha1};
use unicode_normalization::UnicodeNormalization;

use crate::config::settings;
use crate::db::now;
use crate::ytmusic;

const REFRESH_AFTER: f64 = 7.0 * 24.0 * 3600.0;
const RETRY_AFTER: f64 = 6.0 * 3600.0;
const SONG_SEARCH_LIMIT: usize = 50;
const PLAYLIST_LIMIT: usize = 100;

static LOCKS: LazyLock<Mutex<HashMap<String, Arc<Mutex<()>>>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

pub fn transliterate(ch: char) -> &'static str {
    match ch {
        'а' => "a",
        'б' => "b",
        'в' => "v",
        'г' => "g",
        'д' => "d",
        'е' => "e",
        'ж' => "zh",
        'з' => "z",
        'и' => "i",
        'й' => "y",
        'к' => "k",
        'л' => "l",
        'м' => "m",
        'н' => "n",
        'о' => "o",
        'п' => "p",
        'р' => "r",
        'с' => "s",
        'т' => "t",
        'у' => "u",
        'ф' => "f",
        'х' => "h",
        'ц' => "c",
        'ч' => "ch",
        'ш' => "sh",
        'щ' => "sch",
        'ъ' => "",
        'ы' => "y",
        'ь' => "",
        'э' => "e",
        'ю' => "yu",
        'я' => "ya",
        'ё' => "e",
        _ => "",
    }
}

pub fn translit(text: &str) -> String {
    let mut result = String::with_capacity(text.len());
    for ch in text.chars() {
        let mapped = transliterate(ch);
        if mapped.is_empty() && !matches!(ch, 'ъ' | 'ь') {
            result.push(ch);
        } else {
            result.push_str(mapped);
        }
    }
    result
}

pub fn latin_key(text: &str) -> String {
    let folded: String = caseless::default_case_fold_str(text).nfkc().collect();
    translit(&folded).chars().filter(|ch| ch.is_alphanumeric()).collect()
}

fn cache_file(name: &str) -> PathBuf {
    let directory = settings().data_dir.join("artist_top");
    let _ = std::fs::create_dir_all(&directory);
    directory.join(format!("{}.json", hex::encode(Sha1::digest(latin_key(name).as_bytes()))))
}

fn artist_titles(name: &str) -> anyhow::Result<Vec<String>> {
    let key = latin_key(name);
    for result in ytmusic::search(name, "artists", 5)? {
        let Some(browse_id) = result["browseId"].as_str() else {
            continue;
        };
        if latin_key(result["artist"].as_str().unwrap_or("")) != key {
            continue;
        }
        let artist = ytmusic::artist(browse_id)?;
        let mut items: Vec<Value> = artist["songs"]["results"].as_array().cloned().unwrap_or_default();
        if let Some(playlist_id) = artist["songs"]["browseId"].as_str() {
            match ytmusic::playlist(playlist_id, PLAYLIST_LIMIT) {
                Ok(tracks) if !tracks.is_empty() => items = tracks,
                Ok(_) => {}
                Err(error) => log::warn!("top songs playlist {name}: {error}"),
            }
        }
        return Ok(items.iter().filter_map(|item| item["title"].as_str()).filter(|title| !title.is_empty()).map(str::to_string).collect());
    }
    Ok(Vec::new())
}

fn song_titles(name: &str) -> anyhow::Result<Vec<String>> {
    let key = latin_key(name);
    let mut titles = Vec::new();
    for song in ytmusic::search(name, "songs", SONG_SEARCH_LIMIT)? {
        let matches = song["artists"].as_array().into_iter().flatten().any(|artist| latin_key(artist["name"].as_str().unwrap_or("")) == key);
        if let Some(title) = song["title"].as_str().filter(|title| matches && !title.is_empty()) {
            titles.push(title.to_string());
        }
    }
    Ok(titles)
}

fn fetch(name: &str) -> anyhow::Result<Vec<String>> {
    let mut titles = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    let mut all = artist_titles(name)?;
    all.extend(song_titles(name)?);
    for title in all {
        let key = latin_key(&title);
        if !key.is_empty() && seen.insert(key) {
            titles.push(title);
        }
    }
    Ok(titles)
}

pub fn top_titles(name: &str) -> Vec<String> {
    let key = latin_key(name);
    if key.is_empty() {
        return Vec::new();
    }
    let lock = LOCKS.lock().entry(key).or_insert_with(|| Arc::new(Mutex::new(()))).clone();
    let _guard = lock.lock();
    let path = cache_file(name);
    let cached: Option<Value> = std::fs::read_to_string(&path).ok().and_then(|raw| serde_json::from_str(&raw).ok());
    let cached_titles: Vec<String> = cached
        .as_ref()
        .and_then(|data| data["titles"].as_array())
        .map(|list| list.iter().filter_map(|title| title.as_str().map(str::to_string)).collect())
        .unwrap_or_default();
    if let Some(data) = &cached {
        let age = now() - data["fetched_at"].as_f64().unwrap_or(0.0);
        let limit = if cached_titles.is_empty() { RETRY_AFTER } else { REFRESH_AFTER };
        if age < limit {
            return cached_titles;
        }
    }
    match fetch(name) {
        Ok(titles) => {
            let _ = std::fs::write(&path, json!({"fetched_at": now(), "titles": titles}).to_string());
            titles
        }
        Err(error) => {
            log::warn!("artist top {name}: {error}");
            cached_titles
        }
    }
}
