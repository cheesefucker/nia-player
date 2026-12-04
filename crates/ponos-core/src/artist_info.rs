use std::collections::HashSet;
use std::sync::LazyLock;

use parking_lot::Mutex;
use regex::Regex;
use rusqlite::params;
use serde_json::{Value, json};

use crate::config::settings;
use crate::db::{self, now};
use crate::http::client;
use crate::musicbrainz::{self, year_of};

const REFRESH_AFTER: f64 = 3.0 * 24.0 * 3600.0;
const RETRY_FAILED_AFTER: f64 = 6.0 * 3600.0;
const MISSING_COVER_TTL: f64 = 7.0 * 24.0 * 3600.0;
const BROWSE_LIMIT: usize = 100;
const MAX_RELEASE_GROUPS: usize = 300;
const BIO_LANGS: [&str; 2] = ["ru", "en"];

static MBID_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").unwrap());
static WIKIDATA_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"wikidata\.org/wiki/(Q\d+)").unwrap());
static WIKIPEDIA_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^https?://(\w+)\.wikipedia\.org/wiki/(.+)$").unwrap());
static HOST_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^https?://(?:www\.)?([^/]+)").unwrap());
static REFRESHING: LazyLock<Mutex<HashSet<String>>> = LazyLock::new(|| Mutex::new(HashSet::new()));

fn link_label(kind: &str) -> Option<&'static str> {
    match kind {
        "official homepage" => Some("Сайт"),
        "wikipedia" => Some("Википедия"),
        "youtube" => Some("YouTube"),
        "bandcamp" => Some("Bandcamp"),
        "soundcloud" => Some("SoundCloud"),
        "last.fm" => Some("Last.fm"),
        "discogs" => Some("Discogs"),
        "genius" => Some("Genius"),
        _ => None,
    }
}

fn host_label(host: &str) -> Option<&'static str> {
    match host {
        "open.spotify.com" => Some("Spotify"),
        "music.apple.com" => Some("Apple Music"),
        "music.yandex.ru" | "music.yandex.com" => Some("Яндекс Музыка"),
        "instagram.com" => Some("Instagram"),
        "vk.com" => Some("VK"),
        "t.me" => Some("Telegram"),
        "twitter.com" | "x.com" => Some("X"),
        "tiktok.com" => Some("TikTok"),
        "youtube.com" => Some("YouTube"),
        "music.youtube.com" => Some("YouTube Music"),
        "soundcloud.com" => Some("SoundCloud"),
        "genius.com" => Some("Genius"),
        "discogs.com" => Some("Discogs"),
        "last.fm" => Some("Last.fm"),
        _ => None,
    }
}

fn relation_url(relation: &Value) -> Option<&str> {
    relation.get("url").and_then(|url| url.get("resource")).and_then(Value::as_str)
}

fn links(relations: &[Value]) -> Vec<Value> {
    let mut result = Vec::new();
    let mut seen: HashSet<&str> = HashSet::new();
    for relation in relations {
        let Some(url) = relation_url(relation) else {
            continue;
        };
        if relation.get("ended").and_then(Value::as_bool).unwrap_or(false) {
            continue;
        }
        let host = HOST_RE.captures(url).map(|captures| captures[1].to_lowercase()).unwrap_or_default();
        let label = host_label(&host).or_else(|| link_label(relation.get("type").and_then(Value::as_str).unwrap_or("")));
        let Some(label) = label else {
            continue;
        };
        if !seen.insert(label) {
            continue;
        }
        result.push(json!({"label": label, "url": url}));
    }
    result
}

fn wikipedia_title(relations: &[Value]) -> Option<(String, String)> {
    let mut direct: Vec<(String, String)> = Vec::new();
    let mut wikidata: Option<String> = None;
    for relation in relations {
        let url = relation_url(relation).unwrap_or("");
        if let Some(captures) = WIKIPEDIA_RE.captures(url) {
            direct.push((captures[1].to_string(), captures[2].to_string()));
        }
        if let Some(captures) = WIKIDATA_RE.captures(url) {
            wikidata = Some(captures[1].to_string());
        }
    }
    if let Some(entity_id) = wikidata {
        let url = format!("https://www.wikidata.org/wiki/Special:EntityData/{entity_id}.json");
        match client().get(url).send().and_then(|response| response.json::<Value>()) {
            Ok(entity) => {
                let sitelinks = &entity["entities"][&entity_id]["sitelinks"];
                for lang in BIO_LANGS {
                    if let Some(title) = sitelinks[format!("{lang}wiki")]["title"].as_str() {
                        return Some((lang.to_string(), title.to_string()));
                    }
                }
            }
            Err(error) => log::warn!("wikidata {entity_id}: {error}"),
        }
    }
    for lang in BIO_LANGS {
        if let Some((_, title)) = direct.iter().rev().find(|(code, _)| code == lang) {
            return Some((lang.to_string(), title.clone()));
        }
    }
    None
}

fn bio(relations: &[Value]) -> Value {
    let Some((lang, title)) = wikipedia_title(relations) else {
        return Value::Null;
    };
    let url = format!("https://{lang}.wikipedia.org/api/rest_v1/page/summary/{}", urlencoding::encode(&title.replace(' ', "_")));
    let summary = match client().get(url).send().and_then(|response| response.error_for_status()).and_then(|response| response.json::<Value>()) {
        Ok(summary) => summary,
        Err(error) => {
            log::warn!("wikipedia {lang}:{title}: {error}");
            return Value::Null;
        }
    };
    let text = summary["extract"].as_str().unwrap_or("").trim().to_string();
    if text.is_empty() {
        return Value::Null;
    }
    json!({"text": text, "url": summary["content_urls"]["desktop"]["page"], "lang": lang})
}

fn release_groups(mbid: &str) -> anyhow::Result<Vec<Value>> {
    let mut groups = Vec::new();
    let mut offset = 0;
    while offset < MAX_RELEASE_GROUPS {
        let data = musicbrainz::get_json(
            "release-group",
            &[("artist", mbid.to_string()), ("limit", BROWSE_LIMIT.to_string()), ("offset", offset.to_string())],
        )?;
        let page = data["release-groups"].as_array().cloned().unwrap_or_default();
        for group in &page {
            groups.push(json!({
                "id": group["id"],
                "title": group["title"].as_str().unwrap_or(""),
                "type": group["primary-type"],
                "secondary": group.get("secondary-types").cloned().filter(|value| !value.is_null()).unwrap_or(json!([])),
                "year": year_of(group["first-release-date"].as_str()),
            }));
        }
        offset += page.len();
        if page.is_empty() || offset as i64 >= data["release-group-count"].as_i64().unwrap_or(0) {
            break;
        }
    }
    Ok(groups)
}

fn fetch(mbid: &str) -> anyhow::Result<Value> {
    let artist = musicbrainz::get_json(&format!("artist/{mbid}"), &[("inc", "url-rels+genres".to_string())])?;
    let relations = artist["relations"].as_array().cloned().unwrap_or_default();
    let mut genres = artist["genres"].as_array().cloned().unwrap_or_default();
    genres.sort_by_key(|genre| -genre["count"].as_i64().unwrap_or(0));
    let life = &artist["life-span"];
    let ended = life["ended"].as_bool().unwrap_or(false);
    Ok(json!({
        "type": artist["type"],
        "country": artist["area"]["name"],
        "begin_area": artist["begin-area"]["name"],
        "begin": year_of(life["begin"].as_str()),
        "end": if ended { year_of(life["end"].as_str()) } else { None },
        "disambiguation": artist["disambiguation"].as_str().filter(|text| !text.is_empty()),
        "genres": genres.iter().take(6).filter_map(|genre| genre["name"].as_str()).collect::<Vec<_>>(),
        "links": links(&relations),
        "bio": bio(&relations),
        "releases": release_groups(mbid)?,
    }))
}

fn read(mbid: &str) -> Option<(f64, Value)> {
    let conn = db::connect().ok()?;
    let (fetched_at, data): (f64, String) =
        conn.query_row("SELECT fetched_at, data FROM artist_info WHERE mbid = ?", [mbid], |row| Ok((row.get(0)?, row.get(1)?))).ok()?;
    Some((fetched_at, serde_json::from_str(&data).unwrap_or(Value::Null)))
}

fn store(mbid: &str, data: &Value) {
    if let Ok(conn) = db::connect() {
        let _ = conn.execute(
            "INSERT OR REPLACE INTO artist_info (mbid, fetched_at, data) VALUES (?, ?, ?)",
            params![mbid, now(), data.to_string()],
        );
    }
}

fn refresh(mbid: &str, previous: Option<Value>) -> Value {
    let data = match fetch(mbid) {
        Ok(data) => data,
        Err(error) => {
            log::warn!("artist info {mbid}: {error}");
            if let Some(previous) = previous.filter(|value| !value.is_null()) {
                return previous;
            }
            Value::Null
        }
    };
    store(mbid, &data);
    data
}

fn refresh_in_background(mbid: &str, previous: Value) {
    if !REFRESHING.lock().insert(mbid.to_string()) {
        return;
    }
    let mbid = mbid.to_string();
    let _ = std::thread::Builder::new().name("artist-info".into()).spawn(move || {
        refresh(&mbid, Some(previous));
        REFRESHING.lock().remove(&mbid);
    });
}

pub fn get(mbid: &str, force: bool) -> (Value, f64) {
    let cached = read(mbid);
    match cached {
        Some((fetched_at, data)) if !force => {
            let age = now() - fetched_at;
            let limit = if data.is_null() { RETRY_FAILED_AFTER } else { REFRESH_AFTER };
            if age > limit {
                refresh_in_background(mbid, data.clone());
            }
            (data, fetched_at)
        }
        other => (refresh(mbid, other.map(|(_, data)| data)), now()),
    }
}

pub fn cover(release_group_id: &str) -> Option<Vec<u8>> {
    if !MBID_RE.is_match(release_group_id) {
        return None;
    }
    let directory = settings().data_dir.join("mb_covers");
    let _ = std::fs::create_dir_all(&directory);
    let path = directory.join(format!("{release_group_id}.img"));
    let missing = directory.join(format!("{release_group_id}.none"));
    if let Ok(data) = std::fs::read(&path) {
        return Some(data);
    }
    if let Some(age) = crate::files::age_seconds(&missing) {
        if age < MISSING_COVER_TTL {
            return None;
        }
    }
    let url = format!("https://coverartarchive.org/release-group/{release_group_id}/front-250");
    match client().get(url).send() {
        Ok(response) if response.status().as_u16() == 200 => {
            let data = response.bytes().ok()?.to_vec();
            if data.is_empty() {
                crate::files::touch(&missing);
                return None;
            }
            let _ = std::fs::write(&path, &data);
            Some(data)
        }
        Ok(_) => {
            crate::files::touch(&missing);
            None
        }
        Err(error) => {
            log::warn!("cover art {release_group_id}: {error}");
            None
        }
    }
}
