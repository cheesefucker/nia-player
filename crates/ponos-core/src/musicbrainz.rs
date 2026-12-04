use std::sync::LazyLock;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use parking_lot::Mutex;
use regex::Regex;
use rusqlite::params;
use serde::Serialize;
use serde_json::{Map, Value, json};

use crate::db::{self, now};
use crate::http::client;
use crate::library_build::{album_base_key, album_base_title, compact, rebuild, split_credit};

const API_ROOT: &str = "https://musicbrainz.org/ws/2/";
const REQUEST_INTERVAL: Duration = Duration::from_millis(1600);
const MIN_SCORE: i64 = 90;

static LUCENE_SPECIAL_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"([+\-&|!(){}\[\]^"~*?:\\/])"#).unwrap());
static YEAR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(\d{4})").unwrap());

#[derive(Debug, Clone, Default, Serialize)]
pub struct MbStatus {
    pub running: bool,
    pub processed: usize,
    pub total: usize,
    pub matched: usize,
    pub started_at: Option<f64>,
    pub finished_at: Option<f64>,
    pub errors: Vec<String>,
}

static STATUS: LazyLock<Mutex<MbStatus>> = LazyLock::new(|| Mutex::new(MbStatus::default()));
static RUNNING: AtomicBool = AtomicBool::new(false);
static LAST_REQUEST: LazyLock<Mutex<Option<Instant>>> = LazyLock::new(|| Mutex::new(None));

fn escape(text: &str) -> String {
    LUCENE_SPECIAL_RE.replace_all(text, r"\$1").into_owned()
}

pub fn get_json(path: &str, params: &[(&str, String)]) -> anyhow::Result<Value> {
    let mut last = LAST_REQUEST.lock();
    for attempt in 0..4u64 {
        if let Some(previous) = *last {
            let elapsed = previous.elapsed();
            if elapsed < REQUEST_INTERVAL {
                std::thread::sleep(REQUEST_INTERVAL - elapsed);
            }
        }
        *last = Some(Instant::now());
        let mut query: Vec<(&str, String)> = params.to_vec();
        query.push(("fmt", "json".to_string()));
        let response = client().get(format!("{API_ROOT}{path}")).header("Accept", "application/json").query(&query).send()?;
        if response.status().as_u16() == 503 {
            std::thread::sleep(Duration::from_secs(5 * (attempt + 1)));
            continue;
        }
        return Ok(response.error_for_status()?.json()?);
    }
    anyhow::bail!("MusicBrainz перегружен (503)")
}

fn credits(release: &Value) -> Vec<Value> {
    let mut result = Vec::new();
    for credit in release.get("artist-credit").and_then(Value::as_array).into_iter().flatten() {
        let artist = credit.get("artist").cloned().unwrap_or(Value::Null);
        let Some(id) = artist.get("id").and_then(Value::as_str) else {
            continue;
        };
        let artist_name = artist.get("name").and_then(Value::as_str).filter(|name| !name.is_empty());
        let credit_name = credit.get("name").and_then(Value::as_str).filter(|name| !name.is_empty());
        result.push(json!({
            "mbid": id,
            "name": artist_name.or(credit_name),
            "credited_as": credit_name.or(artist_name),
            "joinphrase": credit.get("joinphrase").and_then(Value::as_str).unwrap_or(""),
        }));
    }
    result
}

pub fn year_of(date: Option<&str>) -> Option<i64> {
    date.and_then(|date| YEAR_RE.captures(date)).and_then(|captures| captures[1].parse().ok())
}

fn credit_names(credits: &[Value]) -> std::collections::HashSet<String> {
    let mut names = std::collections::HashSet::new();
    for credit in credits {
        for key in ["name", "credited_as"] {
            if let Some(name) = credit.get(key).and_then(Value::as_str) {
                names.insert(compact(name));
            }
        }
    }
    names
}

pub fn lookup(title: &str, credit: &str, track_count: i64) -> anyhow::Result<Option<Value>> {
    let names = split_credit(credit);
    let primary = names.first().cloned().unwrap_or_else(|| credit.to_string());
    let mut query = format!("release:\"{}\"", escape(&album_base_title(title)));
    let lowered = primary.to_lowercase();
    if !primary.is_empty() && lowered != "unknown artist" && lowered != "various artists" {
        query.push_str(&format!(" AND artist:\"{}\"", escape(&primary)));
    }
    let data = get_json("release/", &[("query", query), ("limit", "10".to_string())])?;
    let local_title = album_base_key(title);
    let local_artists: std::collections::HashSet<String> = names.iter().map(|name| compact(name)).collect();
    let mut best: Option<(&Value, (bool, bool, i64, i64))> = None;
    for release in data.get("releases").and_then(Value::as_array).into_iter().flatten() {
        let score = release.get("score").and_then(Value::as_i64).unwrap_or(0);
        if score < MIN_SCORE {
            continue;
        }
        if album_base_key(release.get("title").and_then(Value::as_str).unwrap_or("")) != local_title {
            continue;
        }
        let release_credits = credits(release);
        let mb_names = credit_names(&release_credits);
        let overlap = local_artists.iter().any(|name| mb_names.contains(name));
        if !(overlap || score == 100) {
            continue;
        }
        let mb_tracks = release.get("track-count").and_then(Value::as_i64).unwrap_or(0);
        let diff = (mb_tracks - track_count).abs();
        if diff > 3.max(track_count / 4) {
            continue;
        }
        let rank = (diff == 0, overlap, score, -diff);
        if best.as_ref().is_none_or(|(_, best_rank)| rank > *best_rank) {
            best = Some((release, rank));
        }
    }
    Ok(best.map(|(release, _)| {
        json!({
            "release_id": release.get("id"),
            "release_group_id": release.get("release-group").and_then(|group| group.get("id")),
            "title": release.get("title"),
            "year": year_of(release.get("date").and_then(Value::as_str)),
            "credits": credits(release),
        })
    }))
}

fn run(force: bool) -> anyhow::Result<()> {
    *STATUS.lock() = MbStatus { running: true, started_at: Some(now()), ..MbStatus::default() };
    let mut conn = db::connect()?;
    if force {
        conn.execute("DELETE FROM mb_cache WHERE status != 'matched'", [])?;
    }
    let pending: Vec<(String, String, String, i64)> = {
        let mut statement = conn.prepare(
            "SELECT a.key, a.title, MAX(t.album_artist) AS credit, COUNT(t.id) AS track_count
             FROM albums a JOIN tracks t ON t.album_id = a.id
             WHERE a.key NOT IN (SELECT album_key FROM mb_cache WHERE status != 'error')
             GROUP BY a.id ORDER BY a.added_at DESC",
        )?;
        let mapped = statement.query_map([], |row| {
            Ok((row.get(0)?, row.get(1)?, row.get::<_, Option<String>>(2)?.unwrap_or_default(), row.get(3)?))
        })?;
        mapped.collect::<rusqlite::Result<_>>()?
    };
    STATUS.lock().total = pending.len();
    for (key, title, credit, track_count) in &pending {
        match lookup(title, credit, *track_count) {
            Ok(Some(found)) => {
                STATUS.lock().matched += 1;
                conn.execute(
                    "INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status, release_id, release_group_id, title, year, credits)
                     VALUES (?, ?, 'matched', ?, ?, ?, ?, ?)",
                    params![
                        key,
                        now(),
                        found["release_id"].as_str(),
                        found["release_group_id"].as_str(),
                        found["title"].as_str(),
                        found["year"].as_i64(),
                        found["credits"].to_string()
                    ],
                )?;
            }
            Ok(None) => {
                conn.execute("INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status) VALUES (?, ?, 'none')", params![key, now()])?;
            }
            Err(error) => {
                log::warn!("musicbrainz lookup failed for {title}: {error}");
                STATUS.lock().errors.push(format!("{title}: {error}"));
                conn.execute("INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status) VALUES (?, ?, 'error')", params![key, now()])?;
            }
        }
        STATUS.lock().processed += 1;
    }
    if !pending.is_empty() {
        rebuild(&mut conn)?;
    }
    Ok(())
}

pub fn run_blocking(force: bool) {
    if RUNNING.swap(true, Ordering::SeqCst) {
        return;
    }
    if let Err(error) = run(force) {
        log::error!("musicbrainz sync failed: {error:#}");
        STATUS.lock().errors.push(error.to_string());
    }
    {
        let mut status = STATUS.lock();
        status.running = false;
        status.finished_at = Some(now());
    }
    RUNNING.store(false, Ordering::SeqCst);
}

pub fn run_in_background(force: bool) -> bool {
    if RUNNING.load(Ordering::SeqCst) {
        return false;
    }
    std::thread::Builder::new().name("musicbrainz".into()).spawn(move || run_blocking(force)).is_ok()
}

pub fn summary() -> anyhow::Result<Value> {
    let conn = db::connect()?;
    let counts = db::query_one(
        &conn,
        "SELECT (SELECT COUNT(*) FROM albums) AS albums,
         (SELECT COUNT(*) FROM mb_cache WHERE status = 'matched' AND album_key IN (SELECT key FROM albums)) AS matched,
         (SELECT COUNT(*) FROM mb_cache WHERE album_key IN (SELECT key FROM albums)) AS checked",
        [],
    )?
    .unwrap_or_default();
    let mut status = STATUS.lock().clone();
    let skip = status.errors.len().saturating_sub(10);
    status.errors = status.errors.split_off(skip);
    let mut result: Map<String, Value> = serde_json::to_value(status)?.as_object().cloned().unwrap_or_default();
    result.extend(counts);
    Ok(Value::Object(result))
}
