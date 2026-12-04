use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::LazyLock;

use indexmap::IndexMap;
use regex::{Captures, Regex};
use rusqlite::{Connection, params};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha1::{Digest, Sha1};

use crate::covers;
use crate::db::{normalize, now};

const LOSSLESS_FORMATS: [&str; 6] = ["flac", "wav", "ape", "wv", "alac", "aiff"];
const DUPLICATE_DURATION_TOLERANCE: f64 = 3.0;
const DUPLICATE_DURATION_RATIO: f64 = 0.25;

const PROTECTED_NAMES: [&str; 28] = [
    "simon & garfunkel",
    "earth, wind & fire",
    "tyler, the creator",
    "crosby, stills, nash & young",
    "crosby, stills & nash",
    "hall & oates",
    "daryl hall & john oates",
    "mumford & sons",
    "florence + the machine",
    "sly & the family stone",
    "kool & the gang",
    "ike & tina turner",
    "peter, paul and mary",
    "emerson, lake & palmer",
    "blood, sweat & tears",
    "nick cave & the bad seeds",
    "echo & the bunnymen",
    "siouxsie and the banshees",
    "tom petty and the heartbreakers",
    "bob marley & the wailers",
    "huey lewis & the news",
    "derek & the dominos",
    "prince & the revolution",
    "chase & status",
    "above & beyond",
    "brooke candy & friends",
    "god help the girl",
    "me & my monkey",
];

const FEAT_WORDS: &str = r"(?:feat\.?|ft\.?|featuring|при\s+уч\.?|при\s+участии|w/)";
const EDITION_WORDS: &str = r"remaster|remastered|deluxe|edition|anniversary|digital master|expanded|reissue|re-issue|maxicut|bonus|version|mono|stereo|explicit|clean|special|collector|lp|vinyl|hi-?res|24[ -/]?bit|24[ -/]96|flac|mp3|web|cd\d?|disc \d|pbthal|pressing|limited|super|legacy|restored|\d{4}";

static CREDIT_SPLIT_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\s*(?:,|;|\s&\s|\s\+\s|\s/\s|\s(?:feat\.?|ft\.?|featuring|при\s+уч\.?|при\s+участии|x|×|vs\.?|with)\s)\s*").unwrap());
static TITLE_FEAT_RE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(&format!(r"(?i)\(\s*{FEAT_WORDS}\s+((?:[^()\[\]]|\[[^\]]*\])+)\)|\[\s*{FEAT_WORDS}\s+([^\[\]]+)\]")).unwrap());
static INNER_BRACKETS_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s*\[[^\]]*\]").unwrap());
static DISTINCT_WORDS_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\b(?:live|demo|remix|rmx|mix|acoustic|instrumental|edit|take|session|rehearsal|reprise|cover|karaoke|sped up|slowed|nightcore|a cappella|acapella|unplugged|orchestral|piano|radio)\b|верси|ремикс|лайв|концерт|акустик|инструментал|демо|минус").unwrap()
});
static EDITION_BRACKET_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(r"(?i)\s*[\(\[][^\)\]]*\b(?:{EDITION_WORDS})\b[^\)\]]*[\)\]]")).unwrap());
static EDITION_SUFFIX_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(r"(?i)\s+[-–:]\s+[^-–:]*\b(?:{EDITION_WORDS})\b[^-–:]*$")).unwrap());
static NON_WORD_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[\W_]+").unwrap());

pub fn compact(text: &str) -> String {
    NON_WORD_RE.replace_all(&normalize(&[text]), "").into_owned()
}

pub fn album_base_title(title: &str) -> String {
    let without_brackets = EDITION_BRACKET_RE.replace_all(title, "");
    let stripped = EDITION_SUFFIX_RE.replace_all(&without_brackets, "").trim().to_string();
    if stripped.is_empty() { title.trim().to_string() } else { stripped }
}

pub fn album_base_key(title: &str) -> String {
    let key = compact(&album_base_title(title));
    if key.is_empty() { compact(title) } else { key }
}

fn strip_noise(captures: &Captures) -> String {
    let text = captures.get(0).map(|m| m.as_str()).unwrap_or("");
    if DISTINCT_WORDS_RE.is_match(text) { text.to_string() } else { String::new() }
}

pub fn track_title_key(title: &str) -> String {
    let without_feat = TITLE_FEAT_RE.replace_all(title, "");
    let stripped = EDITION_BRACKET_RE.replace_all(&without_feat, strip_noise);
    let stripped = EDITION_SUFFIX_RE.replace_all(&stripped, strip_noise).trim().to_string();
    let key = compact(&stripped);
    if key.is_empty() { compact(title) } else { key }
}

pub fn split_credit(credit: &str) -> Vec<String> {
    let credit = credit.trim();
    if credit.is_empty() {
        return Vec::new();
    }
    if PROTECTED_NAMES.contains(&normalize(&[credit]).as_str()) {
        return vec![credit.to_string()];
    }
    let mut parts: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for part in CREDIT_SPLIT_RE.split(credit) {
        let name = part.trim_matches(|ch| ch == ' ' || ch == '.' || ch == '-');
        if !name.is_empty() && seen.insert(normalize(&[name])) {
            parts.push(name.to_string());
        }
    }
    if parts.is_empty() { vec![credit.to_string()] } else { parts }
}

pub fn title_features(title: &str) -> Vec<String> {
    let mut names = Vec::new();
    for captures in TITLE_FEAT_RE.captures_iter(title) {
        let raw = captures.get(1).or(captures.get(2)).map(|m| m.as_str()).unwrap_or("");
        let credit = INNER_BRACKETS_RE.replace_all(raw, "");
        names.extend(split_credit(&credit));
    }
    names
}

pub fn name_key(name: &str) -> String {
    let key = compact(name);
    if key.is_empty() { format!("n:{}", normalize(&[name])) } else { format!("n:{key}") }
}

pub fn album_key(album_dir: &str, album_title: &str) -> String {
    let mut hasher = Sha1::new();
    hasher.update(format!("{album_dir}\0{album_title}").as_bytes());
    hex::encode(hasher.finalize())
}

#[derive(Debug, Clone)]
pub struct TrackRow {
    pub id: i64,
    pub file: String,
    pub title: String,
    pub artist: String,
    pub album_title: String,
    pub album_artist: String,
    pub album_dir: String,
    pub year: Option<i64>,
    pub duration: Option<f64>,
    pub format: String,
    pub bitrate: Option<i64>,
    pub sample_rate: Option<i64>,
    pub bit_depth: Option<i64>,
    pub added_at: f64,
}

pub fn track_quality(track: &TrackRow) -> f64 {
    let format = track.format.to_lowercase();
    if LOSSLESS_FORMATS.contains(&format.as_str()) {
        return 2000.0 + track.bit_depth.unwrap_or(16) as f64 * 10.0 + track.sample_rate.unwrap_or(44100) as f64 / 1000.0;
    }
    let mut bitrate = track.bitrate.filter(|rate| *rate != 0).unwrap_or(128) as f64;
    if format == "opus" || format == "ogg" {
        bitrate *= 1.4;
    }
    bitrate.min(1500.0)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MbCredit {
    pub mbid: String,
    pub name: String,
    #[serde(default)]
    pub credited_as: Option<String>,
    #[serde(default)]
    pub joinphrase: Option<String>,
}

#[derive(Debug, Clone)]
struct MbMatch {
    release_id: Option<String>,
    release_group_id: Option<String>,
    credits: Vec<MbCredit>,
}

struct AlbumDraft {
    key: String,
    title: String,
    dir: String,
    credit: String,
    year: Option<i64>,
    added_at: f64,
    tracks: Vec<usize>,
    artist_keys: Vec<String>,
    display_credit: String,
    group_key: String,
    quality: f64,
    mb: Option<MbMatch>,
}

#[derive(Default)]
struct Counter {
    counts: IndexMap<String, i64>,
}

impl Counter {
    fn add(&mut self, name: &str, amount: i64) {
        *self.counts.entry(name.to_string()).or_insert(0) += amount;
    }

    fn most_common(&self) -> Option<&str> {
        let mut best: Option<(&String, i64)> = None;
        for (name, count) in &self.counts {
            if best.is_none_or(|(_, best_count)| *count > best_count) {
                best = Some((name, *count));
            }
        }
        best.map(|(name, _)| name.as_str())
    }
}

fn load_mb(conn: &Connection) -> rusqlite::Result<HashMap<String, MbMatch>> {
    let mut statement = conn.prepare("SELECT album_key, release_id, release_group_id, credits FROM mb_cache WHERE status = 'matched'")?;
    let mapped = statement.query_map([], |row| {
        let credits: Option<String> = row.get(3)?;
        Ok((
            row.get::<_, String>(0)?,
            MbMatch {
                release_id: row.get(1)?,
                release_group_id: row.get(2)?,
                credits: credits.and_then(|raw| serde_json::from_str(&raw).ok()).unwrap_or_default(),
            },
        ))
    })?;
    mapped.collect()
}

pub fn load_tracks(conn: &Connection) -> rusqlite::Result<Vec<TrackRow>> {
    let mut statement = conn.prepare(
        "SELECT id, file, title, artist, album_title, album_artist, album_dir, year, duration, format, bitrate, sample_rate, bit_depth, added_at FROM tracks",
    )?;
    let mapped = statement.query_map([], |row| {
        Ok(TrackRow {
            id: row.get(0)?,
            file: row.get(1)?,
            title: row.get(2)?,
            artist: row.get(3)?,
            album_title: row.get(4)?,
            album_artist: row.get(5)?,
            album_dir: row.get(6)?,
            year: row.get(7)?,
            duration: row.get(8)?,
            format: row.get(9)?,
            bitrate: row.get(10)?,
            sample_rate: row.get(11)?,
            bit_depth: row.get(12)?,
            added_at: row.get(13)?,
        })
    })?;
    mapped.collect()
}

struct UnionFind {
    parent: HashMap<String, String>,
}

impl UnionFind {
    fn find(&mut self, item: &str) -> String {
        self.parent.entry(item.to_string()).or_insert_with(|| item.to_string());
        let mut current = item.to_string();
        loop {
            let parent = self.parent[&current].clone();
            if parent == current {
                return current;
            }
            let grand = self.parent[&parent].clone();
            self.parent.insert(current.clone(), grand.clone());
            current = grand;
        }
    }

    fn union(&mut self, first: &str, second: &str) {
        let root_first = self.find(first);
        let root_second = self.find(second);
        if root_first != root_second {
            let (high, low) = if root_first > root_second { (root_first, root_second) } else { (root_second, root_first) };
            self.parent.insert(high, low);
        }
    }
}

pub fn rebuild(conn: &mut Connection) -> anyhow::Result<Value> {
    let started = now();
    let tracks = load_tracks(conn)?;
    let mb_matches = load_mb(conn)?;

    let mut drafts: IndexMap<String, AlbumDraft> = IndexMap::new();
    for (index, track) in tracks.iter().enumerate() {
        let key = album_key(&track.album_dir, &track.album_title);
        let draft = drafts.entry(key.clone()).or_insert_with(|| AlbumDraft {
            key,
            title: track.album_title.clone(),
            dir: track.album_dir.clone(),
            credit: track.album_artist.clone(),
            year: track.year,
            added_at: track.added_at,
            tracks: Vec::new(),
            artist_keys: Vec::new(),
            display_credit: String::new(),
            group_key: String::new(),
            quality: 0.0,
            mb: None,
        });
        draft.tracks.push(index);
        draft.added_at = draft.added_at.min(track.added_at);
        if draft.year.is_none() && track.year.is_some_and(|year| year != 0) {
            draft.year = track.year;
        }
    }

    let mut alias: HashMap<String, String> = HashMap::new();
    let mut artist_names: IndexMap<String, Counter> = IndexMap::new();
    let mut artist_mbid: HashMap<String, String> = HashMap::new();

    for draft in drafts.values_mut() {
        let mut credits = Counter::default();
        for index in &draft.tracks {
            credits.add(&tracks[*index].album_artist, 1);
        }
        draft.credit = credits.most_common().unwrap_or("").to_string();
        let Some(mb) = mb_matches.get(&draft.key) else {
            continue;
        };
        if mb.credits.is_empty() {
            continue;
        }
        draft.mb = Some(mb.clone());
        let mut keys = Vec::new();
        for credit in &mb.credits {
            let artist_key = format!("mb:{}", credit.mbid);
            keys.push(artist_key.clone());
            let credited = credit.credited_as.clone().filter(|name| !name.is_empty()).unwrap_or_else(|| credit.name.clone());
            let counter = artist_names.entry(artist_key.clone()).or_default();
            counter.add(&credited, 1000);
            counter.add(&credit.name, 1);
            artist_mbid.insert(artist_key.clone(), credit.mbid.clone());
            alias.insert(name_key(&credit.name), artist_key.clone());
            if let Some(credited_as) = credit.credited_as.as_ref().filter(|name| !name.is_empty()) {
                alias.insert(name_key(credited_as), artist_key.clone());
            }
        }
        let local_names = split_credit(&draft.credit);
        if local_names.len() == keys.len() {
            for (local_name, artist_key) in local_names.iter().zip(keys.iter()) {
                alias.entry(name_key(local_name)).or_insert_with(|| artist_key.clone());
            }
        }
        draft.artist_keys = keys;
        draft.display_credit = mb
            .credits
            .iter()
            .map(|credit| format!("{}{}", credit.credited_as.clone().unwrap_or_default(), credit.joinphrase.clone().unwrap_or_default()))
            .collect::<String>()
            .trim()
            .to_string();
    }

    let resolve = |name: &str, alias: &HashMap<String, String>| -> String {
        let key = name_key(name);
        alias.get(&key).cloned().unwrap_or(key)
    };

    for draft in drafts.values_mut() {
        if draft.mb.is_some() {
            continue;
        }
        draft.artist_keys = Vec::new();
        for name in split_credit(&draft.credit) {
            let artist_key = resolve(&name, &alias);
            if !draft.artist_keys.contains(&artist_key) {
                draft.artist_keys.push(artist_key.clone());
            }
            artist_names.entry(artist_key).or_default().add(&name, draft.tracks.len() as i64);
        }
        draft.display_credit = draft.credit.clone();
    }

    let mut track_artist_keys: Vec<(i64, Vec<String>)> = Vec::new();
    for track in &tracks {
        let mut names = split_credit(&track.artist);
        names.extend(title_features(&track.title));
        let mut keys: Vec<String> = Vec::new();
        for name in names {
            let artist_key = resolve(&name, &alias);
            if !keys.contains(&artist_key) {
                keys.push(artist_key.clone());
            }
            artist_names.entry(artist_key).or_default().add(&name, 1);
        }
        track_artist_keys.push((track.id, keys));
    }

    let mut union_find = UnionFind { parent: HashMap::new() };
    for draft in drafts.values_mut() {
        draft.quality = draft.tracks.iter().map(|index| track_quality(&tracks[*index])).fold(0.0, f64::max);
        let primary = draft.artist_keys.first().cloned().unwrap_or_else(|| "n:unknown".to_string());
        let album_node = format!("album:{}", draft.key);
        union_find.union(&album_node, &format!("b:{primary}:{}", album_base_key(&draft.title)));
        if let Some(group_id) = draft.mb.as_ref().and_then(|mb| mb.release_group_id.clone()) {
            union_find.union(&album_node, &format!("rg:{group_id}"));
        }
    }
    for draft in drafts.values_mut() {
        let root = union_find.find(&format!("album:{}", draft.key));
        draft.group_key = match root.strip_prefix("album:") {
            Some(rest) => format!("g:{rest}"),
            None => root,
        };
    }

    let tx = conn.transaction()?;
    let existing_artists: HashMap<String, i64> = {
        let mut statement = tx.prepare("SELECT id, key FROM artists")?;
        let mapped = statement.query_map([], |row| Ok((row.get::<_, String>(1)?, row.get::<_, i64>(0)?)))?;
        mapped.collect::<rusqlite::Result<_>>()?
    };
    let mut artist_ids: HashMap<String, i64> = HashMap::new();
    for (artist_key, counter) in &artist_names {
        let name = counter.most_common().unwrap_or("").to_string();
        let mbid = artist_mbid.get(artist_key);
        let search = normalize(&[&name]);
        let artist_id = match existing_artists.get(artist_key) {
            Some(id) => {
                tx.execute("UPDATE artists SET name = ?, mbid = ?, search = ? WHERE id = ?", params![name, mbid, search, id])?;
                *id
            }
            None => {
                tx.execute("INSERT INTO artists (key, name, mbid, search) VALUES (?, ?, ?, ?)", params![artist_key, name, mbid, search])?;
                tx.last_insert_rowid()
            }
        };
        artist_ids.insert(artist_key.clone(), artist_id);
    }
    for (key, id) in &existing_artists {
        if !artist_names.contains_key(key) {
            tx.execute("DELETE FROM artists WHERE id = ?", [id])?;
        }
    }

    let existing_albums: HashMap<String, i64> = {
        let mut statement = tx.prepare("SELECT id, key FROM albums")?;
        let mapped = statement.query_map([], |row| Ok((row.get::<_, String>(1)?, row.get::<_, i64>(0)?)))?;
        mapped.collect::<rusqlite::Result<_>>()?
    };
    let mut album_ids: HashMap<String, i64> = HashMap::new();
    for draft in drafts.values() {
        let primary_id = draft.artist_keys.first().and_then(|key| artist_ids.get(key)).copied();
        let credit = if draft.display_credit.is_empty() { draft.credit.clone() } else { draft.display_credit.clone() };
        let release_id = draft.mb.as_ref().and_then(|mb| mb.release_id.clone());
        let group_id = draft.mb.as_ref().and_then(|mb| mb.release_group_id.clone());
        let search = normalize(&[&draft.title, &credit]);
        let album_id = match existing_albums.get(&draft.key) {
            Some(id) => {
                tx.execute(
                    "UPDATE albums SET title = ?, artist_id = ?, artist_credit = ?, year = ?, dir = ?, group_key = ?,
                     quality = ?, mb_release_id = ?, mb_release_group_id = ?, search = ? WHERE id = ?",
                    params![draft.title, primary_id, credit, draft.year, draft.dir, draft.group_key, draft.quality, release_id, group_id, search, id],
                )?;
                *id
            }
            None => {
                tx.execute(
                    "INSERT INTO albums (title, artist_id, artist_credit, year, dir, group_key, quality, mb_release_id,
                     mb_release_group_id, search, key, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    params![
                        draft.title,
                        primary_id,
                        credit,
                        draft.year,
                        draft.dir,
                        draft.group_key,
                        draft.quality,
                        release_id,
                        group_id,
                        search,
                        draft.key,
                        draft.added_at
                    ],
                )?;
                tx.last_insert_rowid()
            }
        };
        album_ids.insert(draft.key.clone(), album_id);
    }
    for (key, id) in &existing_albums {
        if !drafts.contains_key(key) {
            let _ = std::fs::remove_file(covers::cover_path(*id));
            tx.execute("DELETE FROM albums WHERE id = ?", [id])?;
        }
    }

    tx.execute("DELETE FROM album_artists", [])?;
    {
        let mut insert = tx.prepare("INSERT OR IGNORE INTO album_artists (album_id, artist_id, position) VALUES (?, ?, ?)")?;
        for draft in drafts.values() {
            for (position, key) in draft.artist_keys.iter().enumerate() {
                insert.execute(params![album_ids[&draft.key], artist_ids[key], position as i64])?;
            }
        }
    }
    tx.execute("DELETE FROM track_artists", [])?;
    {
        let mut insert = tx.prepare("INSERT OR IGNORE INTO track_artists (track_id, artist_id) VALUES (?, ?)")?;
        for (track_id, keys) in &track_artist_keys {
            for key in keys {
                insert.execute(params![track_id, artist_ids[key]])?;
            }
        }
        let mut update = tx.prepare("UPDATE tracks SET album_id = ? WHERE id = ?")?;
        for draft in drafts.values() {
            for index in &draft.tracks {
                update.execute(params![album_ids[&draft.key], tracks[*index].id])?;
            }
        }
    }

    let mut track_album: HashMap<i64, &str> = HashMap::new();
    for draft in drafts.values() {
        for index in &draft.tracks {
            track_album.insert(tracks[*index].id, draft.key.as_str());
        }
    }
    let mut groups: IndexMap<&str, Vec<&AlbumDraft>> = IndexMap::new();
    for draft in drafts.values() {
        groups.entry(draft.group_key.as_str()).or_default().push(draft);
    }
    let mut duplicates = 0;
    {
        let mut primary_update = tx.prepare("UPDATE albums SET is_primary = ?, edition_count = ? WHERE id = ?")?;
        let mut duplicate_update = tx.prepare("UPDATE tracks SET duplicate_of = ? WHERE id = ?")?;
        for group in groups.values() {
            let mut best = group[0];
            for draft in group.iter().skip(1) {
                let candidate = (draft.quality, draft.tracks.len(), -album_ids[&draft.key]);
                let current = (best.quality, best.tracks.len(), -album_ids[&best.key]);
                if candidate.partial_cmp(&current) == Some(std::cmp::Ordering::Greater) {
                    best = draft;
                }
            }
            for draft in group {
                let is_best = std::ptr::eq(*draft, best);
                primary_update.execute(params![if is_best { 1 } else { 0 }, group.len() as i64, album_ids[&draft.key]])?;
            }

            let mut ordered: Vec<&TrackRow> = group.iter().flat_map(|draft| draft.tracks.iter().map(|index| &tracks[*index])).collect();
            ordered.sort_by(|first, second| {
                let first_key = (-track_quality(first), if track_album[&first.id] == best.key { 0 } else { 1 }, first.id);
                let second_key = (-track_quality(second), if track_album[&second.id] == best.key { 0 } else { 1 }, second.id);
                first_key.partial_cmp(&second_key).unwrap_or(std::cmp::Ordering::Equal)
            });
            let mut clusters: IndexMap<String, Vec<Vec<&TrackRow>>> = IndexMap::new();
            for track in ordered {
                let title_key = track_title_key(&track.title);
                let list = clusters.entry(title_key).or_default();
                let mut placed = false;
                for cluster in list.iter_mut() {
                    let same_album = cluster.iter().any(|other| track_album[&other.id] == track_album[&track.id]);
                    if same_album {
                        continue;
                    }
                    let head = cluster[0];
                    let close = match (head.duration, track.duration) {
                        (Some(first), Some(second)) => (first - second).abs() <= DUPLICATE_DURATION_TOLERANCE.max(DUPLICATE_DURATION_RATIO * first.max(second)),
                        _ => true,
                    };
                    if close {
                        cluster.push(track);
                        placed = true;
                        break;
                    }
                }
                if !placed {
                    list.push(vec![track]);
                }
            }
            for list in clusters.values() {
                for cluster in list {
                    duplicate_update.execute(params![Option::<i64>::None, cluster[0].id])?;
                    for track in cluster.iter().skip(1) {
                        duplicate_update.execute(params![cluster[0].id, track.id])?;
                        duplicates += 1;
                    }
                }
            }
        }
    }

    let covers_needed: Vec<(i64, String)> = {
        let mut statement = tx.prepare("SELECT id, key FROM albums WHERE has_cover = 0")?;
        let mapped = statement.query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?;
        mapped.collect::<rusqlite::Result<_>>()?
    };
    for (album_id, key) in covers_needed {
        let Some(draft) = drafts.get(&key) else {
            continue;
        };
        let Some(first) = draft.tracks.first() else {
            continue;
        };
        if covers::store_cover(album_id, Path::new(&draft.dir), Path::new(&tracks[*first].file)) {
            tx.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", [album_id])?;
        }
    }
    tx.commit()?;

    let summary = json!({
        "albums": drafts.len(),
        "groups": groups.len(),
        "artists": artist_names.len(),
        "duplicates": duplicates,
        "mb_matched": drafts.values().filter(|draft| draft.mb.is_some()).count(),
        "seconds": ((now() - started) * 100.0).round() / 100.0,
    });
    log::info!("library rebuilt: {summary}");
    Ok(summary)
}

pub fn library_index(conn: &Connection) -> rusqlite::Result<Vec<(String, String)>> {
    let mut statement =
        conn.prepare("SELECT a.title, ar.name FROM albums a JOIN album_artists aa ON aa.album_id = a.id JOIN artists ar ON ar.id = aa.artist_id")?;
    let mapped = statement.query_map([], |row| {
        let title: String = row.get(0)?;
        let name: String = row.get(1)?;
        Ok((album_base_key(&title), compact(&name)))
    })?;
    mapped.collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_credits() {
        assert_eq!(split_credit("JEEMBO, BATO"), vec!["JEEMBO", "BATO"]);
        assert_eq!(split_credit("Simon & Garfunkel"), vec!["Simon & Garfunkel"]);
        assert_eq!(split_credit("A feat. B & C"), vec!["A", "B", "C"]);
    }

    #[test]
    fn base_titles() {
        assert_eq!(album_base_title("Abbey Road (2019 Remaster)"), "Abbey Road");
        assert_eq!(album_base_title("Nevermind - 20th Anniversary Edition"), "Nevermind");
        assert_eq!(track_title_key("Song (Live)"), "songlive");
        assert_eq!(track_title_key("Song (feat. X) [Remastered 2011]"), "song");
        assert_eq!(title_features("Song (feat. X & Y)"), vec!["X", "Y"]);
    }
}
