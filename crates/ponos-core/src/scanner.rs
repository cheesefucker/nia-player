use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::sync::atomic::{AtomicBool, Ordering};

use indexmap::IndexMap;
use parking_lot::Mutex;
use regex::Regex;
use rusqlite::{Connection, params};
use serde::Serialize;
use serde_json::Value;

use crate::config::settings;
use crate::cue::{parse_cue, resolve_image};
use crate::db::{self, normalize, now};
use crate::library_build::rebuild;
use crate::tags;
use crate::textfix::clean_text;

pub const AUDIO_EXTS: [&str; 10] = ["mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "aiff"];
pub const UNKNOWN_ARTIST: &str = "Unknown Artist";
const UNKNOWN_ALBUM: &str = "Unknown Album";
const VARIOUS_ARTISTS: &str = "Various Artists";

static YEAR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(19|20)\d{2}").unwrap());
static DIGITS_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\d+").unwrap());
static TRACK_PREFIX_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*(\d{1,3})\s*[-._)]?\s*").unwrap());
static DISC_DIR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(cd|disc|disk|диск)\s*[-_]?\s*\d+\b").unwrap());
static ARTIST_SPLIT_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s*(?:\bfeat\.?|\bft\.?|\bfeaturing\b|,|;|&|/|\bx\b|\+)\s*").unwrap());
static DIR_YEAR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[\(\[]\s*(19|20)\d{2}[^\)\]]*[\)\]]").unwrap());
static DIR_SPLIT_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"_-_|\s+-\s+|_-|-_").unwrap());

#[derive(Debug, Clone, Default, Serialize)]
pub struct ScanStatus {
    pub running: bool,
    pub started_at: Option<f64>,
    pub finished_at: Option<f64>,
    pub processed: usize,
    pub total: usize,
    pub added: usize,
    pub updated: usize,
    pub removed: usize,
    pub errors: Vec<String>,
    pub summary: Value,
}

static STATUS: LazyLock<Mutex<ScanStatus>> = LazyLock::new(|| Mutex::new(ScanStatus { summary: Value::Object(Default::default()), ..ScanStatus::default() }));
static RUNNING: AtomicBool = AtomicBool::new(false);

pub fn status() -> ScanStatus {
    STATUS.lock().clone()
}

pub fn is_running() -> bool {
    RUNNING.load(Ordering::SeqCst)
}

#[derive(Debug, Clone)]
struct Entry {
    key: String,
    file: PathBuf,
    mtime: f64,
    size: i64,
    start: Option<f64>,
    end: Option<f64>,
    title: String,
    artist: Option<String>,
    album_artist: Option<String>,
    album: Option<String>,
    year: Option<i64>,
    track_no: Option<i64>,
    disc_no: Option<i64>,
    duration: Option<f64>,
    bitrate: Option<i64>,
    sample_rate: Option<i64>,
    bit_depth: Option<i64>,
}

pub fn int_prefix(text: Option<&str>) -> Option<i64> {
    text.and_then(|text| DIGITS_RE.find(text)).and_then(|m| m.as_str().parse().ok())
}

pub fn year_of(text: Option<&str>) -> Option<i64> {
    text.and_then(|text| YEAR_RE.find(text)).and_then(|m| m.as_str().parse().ok())
}

fn clean_name(text: &str) -> String {
    clean_text(&text.replace('_', " ")).unwrap_or_else(|| text.to_string())
}

fn album_dir(directory: &Path) -> PathBuf {
    let name = directory.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
    if DISC_DIR_RE.is_match(&name)
        && directory != settings().music_dir.as_path()
        && let Some(parent) = directory.parent()
    {
        return parent.to_path_buf();
    }
    directory.to_path_buf()
}

fn guess_from_dir(album_dir: &Path) -> (Option<String>, Option<String>, Option<i64>) {
    let name = album_dir.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
    let year = year_of(Some(&name));
    let name = DIR_YEAR_RE.replace_all(&name, "").into_owned();
    let parts: Vec<&str> = DIR_SPLIT_RE.splitn(&name, 2).collect();
    if parts.len() == 2 {
        return (Some(clean_name(parts[0])), Some(clean_name(parts[1])), year);
    }
    (None, Some(clean_name(&name)), year)
}

fn guess_title(path: &Path) -> (String, Option<i64>) {
    let stem = path.file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default();
    match TRACK_PREFIX_RE.captures(&stem) {
        Some(captures) => {
            let number = captures[1].parse().ok();
            let rest = &stem[captures.get(0).map(|m| m.end()).unwrap_or(0)..];
            let title = clean_name(rest);
            (if title.is_empty() { clean_name(&stem) } else { title }, number)
        }
        None => (clean_name(&stem), None),
    }
}

fn primary_artist(artist: &str) -> String {
    let first = ARTIST_SPLIT_RE.splitn(artist, 2).next().unwrap_or("").trim().to_string();
    if first.is_empty() { artist.to_string() } else { first }
}

fn most_common(items: impl Iterator<Item = String>) -> Option<(String, usize)> {
    let mut counts: IndexMap<String, usize> = IndexMap::new();
    for item in items {
        *counts.entry(item).or_insert(0) += 1;
    }
    let mut best: Option<(String, usize)> = None;
    for (name, count) in counts {
        if best.as_ref().is_none_or(|(_, best_count)| count > *best_count) {
            best = Some((name, count));
        }
    }
    best
}

fn decide_album_artist(entries: &[&Entry], dir_artist: Option<&str>) -> String {
    let tagged: Vec<String> = entries.iter().filter_map(|entry| entry.album_artist.clone()).collect();
    if let Some((name, _)) = most_common(tagged.into_iter()) {
        return name;
    }
    let artists: Vec<String> = entries.iter().filter_map(|entry| entry.artist.clone()).collect();
    if artists.is_empty() {
        return dir_artist.unwrap_or(UNKNOWN_ARTIST).to_string();
    }
    let total = artists.len();
    if let Some((full, count)) = most_common(artists.iter().cloned())
        && count * 2 >= total
    {
        return full;
    }
    if let Some((primary, count)) = most_common(artists.iter().map(|artist| primary_artist(artist)))
        && count * 2 >= total
    {
        return primary;
    }
    dir_artist.unwrap_or(VARIOUS_ARTISTS).to_string()
}

fn mtime_of(meta: &std::fs::Metadata) -> f64 {
    meta.modified().ok().and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok()).map(|elapsed| elapsed.as_secs_f64()).unwrap_or(0.0)
}

fn read_file(path: &Path) -> anyhow::Result<Entry> {
    let meta = std::fs::metadata(path)?;
    let info = tags::read(path).unwrap_or_default();
    let (file_title, file_no) = guess_title(path);
    Ok(Entry {
        key: path.to_string_lossy().into_owned(),
        file: path.to_path_buf(),
        mtime: mtime_of(&meta),
        size: meta.len() as i64,
        start: None,
        end: None,
        title: info.title.clone().unwrap_or(file_title),
        artist: info.artist.clone(),
        album_artist: info.album_artist.clone(),
        album: info.album.clone(),
        year: year_of(info.date.as_deref().or(info.original_date.as_deref())),
        track_no: int_prefix(info.track_number.as_deref()).or(file_no),
        disc_no: int_prefix(info.disc_number.as_deref()),
        duration: info.duration,
        bitrate: info.bitrate,
        sample_rate: info.sample_rate,
        bit_depth: info.bit_depth,
    })
}

fn read_cue_image(cue_path: &Path, image: &Path) -> anyhow::Result<Vec<Entry>> {
    let Some(sheet) = parse_cue(cue_path) else {
        return Ok(Vec::new());
    };
    let info = tags::read(image).unwrap_or_default();
    let total = info.duration.unwrap_or(0.0);
    let image_meta = std::fs::metadata(image)?;
    let mtime = mtime_of(&image_meta).max(mtime_of(&std::fs::metadata(cue_path)?));
    let mut entries = Vec::new();
    for (index, track) in sheet.tracks.iter().enumerate() {
        let is_last = index + 1 >= sheet.tracks.len();
        let end = if is_last { total } else { sheet.tracks[index + 1].start };
        let duration = (end - track.start).max(0.0);
        entries.push(Entry {
            key: format!("{}#{:02}", image.to_string_lossy(), track.number),
            file: image.to_path_buf(),
            mtime,
            size: if total > 0.0 { (image_meta.len() as f64 * duration / total) as i64 } else { 0 },
            start: Some(track.start),
            end: if is_last { None } else { Some(end) },
            title: track.title.clone().unwrap_or_else(|| format!("Track {}", track.number)),
            artist: track.performer.clone().or_else(|| sheet.performer.clone()),
            album_artist: sheet.performer.clone(),
            album: sheet.title.clone(),
            year: year_of(sheet.date.as_deref()),
            track_no: Some(track.number as i64),
            disc_no: None,
            duration: Some(duration),
            bitrate: info.bitrate,
            sample_rate: info.sample_rate,
            bit_depth: info.bit_depth,
        });
    }
    Ok(entries)
}

#[derive(Default)]
struct Group {
    audio: Vec<PathBuf>,
    cue: Vec<PathBuf>,
}

fn extension(path: &Path) -> String {
    path.extension().map(|ext| ext.to_string_lossy().to_lowercase()).unwrap_or_default()
}

fn collect(root: &Path) -> BTreeMap<PathBuf, Group> {
    let mut groups: BTreeMap<PathBuf, Group> = BTreeMap::new();
    for entry in walkdir::WalkDir::new(root).into_iter().flatten() {
        let path = entry.path();
        let ext = extension(path);
        let is_audio = AUDIO_EXTS.contains(&ext.as_str());
        let is_cue = ext == "cue";
        if !(is_audio || is_cue) || !path.is_file() {
            continue;
        }
        let Some(parent) = path.parent() else {
            continue;
        };
        let group = groups.entry(album_dir(parent)).or_default();
        if is_audio {
            group.audio.push(path.to_path_buf());
        } else {
            group.cue.push(path.to_path_buf());
        }
    }
    groups.retain(|_, group| !group.audio.is_empty());
    groups
}

fn read_group(group: &Group) -> anyhow::Result<Vec<Entry>> {
    let mut entries = Vec::new();
    let mut consumed: HashSet<PathBuf> = HashSet::new();
    for cue_path in &group.cue {
        let siblings: Vec<PathBuf> = group.audio.iter().filter(|path| path.parent() == cue_path.parent()).cloned().collect();
        let Some(sheet) = parse_cue(cue_path) else {
            continue;
        };
        let Some(image) = resolve_image(&sheet, &siblings) else {
            continue;
        };
        if consumed.contains(&image) {
            continue;
        }
        let cue_entries = read_cue_image(cue_path, &image)?;
        if !cue_entries.is_empty() {
            entries.extend(cue_entries);
            consumed.insert(image);
        }
    }
    for path in &group.audio {
        if !consumed.contains(path) {
            entries.push(read_file(path)?);
        }
    }
    Ok(entries)
}

fn group_mtime(group: &Group) -> f64 {
    group.audio.iter().chain(group.cue.iter()).filter_map(|path| std::fs::metadata(path).ok()).map(|meta| mtime_of(&meta)).fold(0.0, f64::max)
}

#[allow(clippy::too_many_arguments)]
fn save_track(
    conn: &Connection,
    entry: &Entry,
    album_title: &str,
    album_artist: &str,
    album_dir: &Path,
    year: Option<i64>,
    existing_id: Option<i64>,
) -> rusqlite::Result<()> {
    let artist = entry
        .artist
        .clone()
        .filter(|artist| !artist.is_empty())
        .unwrap_or_else(|| if album_artist.is_empty() { UNKNOWN_ARTIST.to_string() } else { album_artist.to_string() });
    let file = entry.file.to_string_lossy().into_owned();
    let dir = album_dir.to_string_lossy().into_owned();
    let format = extension(&entry.file);
    let search = normalize(&[&entry.title, &artist, album_title]);
    match existing_id {
        None => {
            conn.execute(
                "INSERT INTO tracks (file, start, end, mtime, size, title, artist, album_title, album_artist, album_dir,
                 year, track_no, disc_no, duration, format, bitrate, sample_rate, bit_depth, search, path, added_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                params![
                    file,
                    entry.start,
                    entry.end,
                    entry.mtime,
                    entry.size,
                    entry.title,
                    artist,
                    album_title,
                    album_artist,
                    dir,
                    year,
                    entry.track_no,
                    entry.disc_no,
                    entry.duration,
                    format,
                    entry.bitrate,
                    entry.sample_rate,
                    entry.bit_depth,
                    search,
                    entry.key,
                    now()
                ],
            )?;
        }
        Some(id) => {
            conn.execute(
                "UPDATE tracks SET file = ?, start = ?, end = ?, mtime = ?, size = ?, title = ?, artist = ?,
                 album_title = ?, album_artist = ?, album_dir = ?, year = ?, track_no = ?, disc_no = ?, duration = ?,
                 format = ?, bitrate = ?, sample_rate = ?, bit_depth = ?, search = ? WHERE id = ?",
                params![
                    file,
                    entry.start,
                    entry.end,
                    entry.mtime,
                    entry.size,
                    entry.title,
                    artist,
                    album_title,
                    album_artist,
                    dir,
                    year,
                    entry.track_no,
                    entry.disc_no,
                    entry.duration,
                    format,
                    entry.bitrate,
                    entry.sample_rate,
                    entry.bit_depth,
                    search,
                    id
                ],
            )?;
        }
    }
    Ok(())
}

fn store_group(conn: &Connection, album_dir: &Path, entries: &[Entry], known: &HashMap<String, (i64, f64)>) -> rusqlite::Result<()> {
    let (dir_artist, dir_album, dir_year) = guess_from_dir(album_dir);
    let mut by_album: IndexMap<String, Vec<&Entry>> = IndexMap::new();
    for entry in entries {
        let title = entry.album.clone().or_else(|| dir_album.clone()).filter(|title| !title.is_empty()).unwrap_or_else(|| UNKNOWN_ALBUM.to_string());
        by_album.entry(title).or_default().push(entry);
    }
    for (album_title, album_entries) in &by_album {
        let album_artist = decide_album_artist(album_entries, dir_artist.as_deref());
        let year = album_entries.iter().find_map(|entry| entry.year.filter(|year| *year != 0)).or(dir_year);
        for entry in album_entries {
            let existing = known.get(&entry.key);
            save_track(conn, entry, album_title, &album_artist, album_dir, year, existing.map(|(id, _)| *id))?;
            let mut status = STATUS.lock();
            if existing.is_some() {
                status.updated += 1;
            } else {
                status.added += 1;
            }
        }
    }
    Ok(())
}

fn run_scan(full: bool) -> anyhow::Result<()> {
    *STATUS.lock() = ScanStatus { running: true, started_at: Some(now()), summary: Value::Object(Default::default()), ..ScanStatus::default() };
    let root = settings().music_dir.clone();
    log::info!("scan started: {} (full={full})", root.display());
    let groups = collect(&root);
    STATUS.lock().total = groups.len();

    let mut conn = db::connect()?;
    let mut known: HashMap<String, (i64, f64)> = HashMap::new();
    let mut known_by_file: HashMap<String, Vec<String>> = HashMap::new();
    {
        let mut statement = conn.prepare("SELECT id, path, mtime, file FROM tracks")?;
        let mut cursor = statement.query([])?;
        while let Some(row) = cursor.next()? {
            let path: String = row.get(1)?;
            known.insert(path.clone(), (row.get(0)?, row.get(2)?));
            known_by_file.entry(row.get(3)?).or_default().push(path);
        }
    }
    let mut seen: HashSet<String> = HashSet::new();
    for (index, (album_dir, group)) in groups.iter().enumerate() {
        STATUS.lock().processed = index + 1;
        let known_keys: Vec<String> =
            group.audio.iter().flat_map(|file| known_by_file.get(file.to_string_lossy().as_ref()).cloned().unwrap_or_default()).collect();
        let result = (|| -> anyhow::Result<()> {
            let mtime = group_mtime(group);
            let unchanged = !full
                && group.audio.iter().all(|file| known_by_file.contains_key(file.to_string_lossy().as_ref()))
                && known_keys.iter().all(|key| known.get(key).is_some_and(|(_, known_mtime)| *known_mtime == mtime));
            if unchanged {
                seen.extend(known_keys.iter().cloned());
                return Ok(());
            }
            let mut entries = read_group(group)?;
            for entry in entries.iter_mut() {
                entry.mtime = mtime;
            }
            seen.extend(entries.iter().map(|entry| entry.key.clone()));
            let tx = conn.transaction()?;
            store_group(&tx, album_dir, &entries, &known)?;
            tx.commit()?;
            Ok(())
        })();
        if let Err(error) = result {
            log::warn!("failed to read {}: {error}", album_dir.display());
            STATUS.lock().errors.push(format!("{}: {error}", album_dir.display()));
            seen.extend(known_keys);
        }
    }

    let missing: Vec<i64> = known.iter().filter(|(path, _)| !seen.contains(*path)).map(|(_, (id, _))| *id).collect();
    {
        let tx = conn.transaction()?;
        for id in &missing {
            tx.execute("DELETE FROM tracks WHERE id = ?", [id])?;
        }
        tx.commit()?;
    }
    let changed = {
        let mut status = STATUS.lock();
        status.removed = missing.len();
        status.added + status.updated + status.removed > 0
    };
    let needs_rebuild = conn.query_row("SELECT 1 FROM tracks WHERE album_id IS NULL LIMIT 1", [], |_| Ok(())).is_ok();
    if full || changed || needs_rebuild {
        let summary = rebuild(&mut conn)?;
        STATUS.lock().summary = summary;
    }
    let mut status = STATUS.lock();
    status.finished_at = Some(now());
    log::info!(
        "scan finished in {:.1}s: +{} ~{} -{}, errors {}",
        status.finished_at.unwrap_or(0.0) - status.started_at.unwrap_or(0.0),
        status.added,
        status.updated,
        status.removed,
        status.errors.len()
    );
    Ok(())
}

pub fn scan(full: bool) {
    if RUNNING.swap(true, Ordering::SeqCst) {
        return;
    }
    if let Err(error) = run_scan(full) {
        log::error!("scan failed: {error:#}");
        STATUS.lock().errors.push(format!("scan failed: {error}"));
    }
    {
        let mut status = STATUS.lock();
        status.running = false;
        if status.finished_at.is_none() {
            status.finished_at = Some(now());
        }
    }
    RUNNING.store(false, Ordering::SeqCst);
    if settings().musicbrainz_enabled {
        crate::musicbrainz::run_in_background(false);
    }
}

pub fn scan_in_background(full: bool) -> bool {
    if is_running() {
        return false;
    }
    std::thread::Builder::new().name("library-scan".into()).spawn(move || scan(full)).is_ok()
}
