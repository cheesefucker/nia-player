use std::collections::{HashMap, HashSet};
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::LazyLock;

use lofty::config::WriteOptions;

use lofty::file::AudioFile;
use lofty::ogg::tag::VorbisComments;
use lofty::ogg::{OggPictureStorage, OpusFile};
use lofty::picture::{MimeType, Picture, PictureType};
use parking_lot::Mutex;
use regex::Regex;
use rusqlite::Connection;
use serde::Deserialize;
use serde_json::{Map, Value, json};

use crate::config::settings;
use crate::db::{self, normalize, now};
use crate::downloads::{self, Field, text};
use crate::http::client;
use crate::library_import::safe_name;
use crate::ytmusic::{self, RadioMood};

pub const SOURCE: &str = "youtube";
const STREAM_FORMAT: &str = "bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio";
const URL_TTL_SECONDS: f64 = 3.0 * 3600.0;
const PLAYER_CLIENTS: &str = "youtube:player_client=visionos,default";
const STREAM_ATTEMPTS: usize = 4;
const STREAM_PROBE_OFFSET: u64 = 2 << 20;

const ARTIST_SONGS_LIMIT: usize = 50;

static BRACKETS_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s*[\(\[][^\)\]]*[\)\]]").unwrap());
static NOISE_BRACKETS_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\s*[\(\[][^\)\]]*(remaster|digital master|anniversary|deluxe|bonus|explicit|version|mono|stereo)[^\)\]]*[\)\]]").unwrap()
});
static SUFFIX_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s+-\s+.*(remaster|version|edit|mix|live|mono|stereo).*$").unwrap());
static ARTIST_CUT_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r",|&| feat").unwrap());
static THUMB_SIZE_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"=(w\d+-h\d+|s\d+)[^/]*$").unwrap());
static URL_CACHE: LazyLock<Mutex<HashMap<String, (f64, StreamInfo)>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

pub type LocalQuery = fn(&Connection, &[String]) -> Vec<Map<String, Value>>;

#[derive(Debug, Clone)]
pub struct StreamInfo {
    pub url: String,
    pub mime: String,
    pub headers: Vec<(String, String)>,
}

pub fn display_title(title: &str) -> String {
    let result = SUFFIX_RE.replace_all(&NOISE_BRACKETS_RE.replace_all(title, ""), "").trim().to_string();
    if result.is_empty() { title.to_string() } else { result }
}

pub fn clean_title(title: &str) -> String {
    let result = normalize(&[&SUFFIX_RE.replace_all(&BRACKETS_RE.replace_all(title, ""), "")]).trim().to_string();
    if result.is_empty() { normalize(&[title]) } else { result }
}

fn youtube_id(video_id: &str) -> i64 {
    -((crc32fast::hash(video_id.as_bytes()) & 0x7FFF_FFFF) as i64) - 1
}

pub fn thumbnail_url(thumbnails: &Value) -> Value {
    let Some(last) = thumbnails.as_array().and_then(|list| list.last()) else {
        return Value::Null;
    };
    match last["url"].as_str() {
        Some(url) if url.contains("googleusercontent.com") => Value::String(THUMB_SIZE_RE.replace(url, "=w1200-h1200-l90-rj").into_owned()),
        Some(url) => Value::String(url.to_string()),
        None => Value::Null,
    }
}

fn artist_names(artists: &Value) -> String {
    artists.as_array().into_iter().flatten().filter_map(|artist| artist["name"].as_str()).filter(|name| !name.is_empty()).collect::<Vec<_>>().join(", ")
}

pub fn youtube_track(item: &Value) -> Value {
    let video_id = item["videoId"].as_str().unwrap_or("");
    let names = artist_names(&item["artists"]);
    let artists = if names.is_empty() { "Unknown Artist".to_string() } else { names };
    let album = match &item["album"] {
        Value::Object(map) => map.get("name").and_then(Value::as_str).unwrap_or("").to_string(),
        Value::String(name) => name.clone(),
        _ => String::new(),
    };
    let album_id = item["album"]["id"].as_str().filter(|id| !id.is_empty());
    let artist_id = item["artists"].as_array().into_iter().flatten().find_map(|artist| artist["id"].as_str().filter(|id| !id.is_empty()));
    let thumbs = if item["thumbnail"].is_array() { &item["thumbnail"] } else { &item["thumbnails"] };
    let duration = item["duration_seconds"]
        .as_i64()
        .map(|seconds| json!(seconds))
        .or_else(|| item["length"].as_str().or(item["duration"].as_str()).and_then(ytmusic::duration_seconds).map(|seconds| json!(seconds as f64)))
        .unwrap_or(Value::Null);
    let title = item["title"].as_str().filter(|title| !title.is_empty()).unwrap_or(video_id);
    json!({
        "id": youtube_id(video_id),
        "source": "youtube",
        "video_id": video_id,
        "title": title,
        "artist": artists,
        "album": album,
        "album_id": 0,
        "album_artist_id": 0,
        "album_artist": artists,
        "ytm_album_id": album_id,
        "ytm_artist_id": artist_id,
        "has_cover": 0,
        "thumbnail": thumbnail_url(thumbs),
        "duration": duration,
        "track_no": null,
        "disc_no": null,
        "format": "youtube",
        "bitrate": null,
        "sample_rate": null,
    })
}

fn match_local(conn: &Connection, title: &str, artist: &str, local_query: LocalQuery) -> Option<Map<String, Value>> {
    let title_key = clean_title(title);
    let first_artist = ARTIST_CUT_RE.splitn(artist, 2).next().unwrap_or("");
    let artist_words: Vec<String> = normalize(&[first_artist]).split_whitespace().map(str::to_string).collect();
    let title_words: Vec<String> = title_key.split_whitespace().map(str::to_string).collect();
    if title_words.is_empty() {
        return None;
    }
    let mut words: Vec<String> = title_words.into_iter().take(4).collect();
    words.extend(artist_words.into_iter().take(2));
    local_query(conn, &words).into_iter().find(|row| clean_title(row["title"].as_str().unwrap_or("")) == title_key)
}

fn localize(conn: &Connection, track: Value, local_query: LocalQuery) -> Value {
    let title = track["title"].as_str().unwrap_or("").to_string();
    let artist = track["artist"].as_str().unwrap_or("").to_string();
    match match_local(conn, &title, &artist, local_query) {
        Some(mut local) => {
            local.insert("source".into(), json!("local"));
            local.insert("video_id".into(), track["video_id"].clone());
            Value::Object(local)
        }
        None => track,
    }
}

pub fn find_video_id(title: &str, artist: &str) -> anyhow::Result<Option<String>> {
    let results = ytmusic::search(&format!("{artist} {}", display_title(title)), "songs", 5)?;
    Ok(pick_song(&results, title, artist))
}

fn pick_song(results: &[Value], title: &str, artist: &str) -> Option<String> {
    let title_key = clean_title(title);
    let wanted = artist_keys(artist);
    let same_title = |result: &&Value| clean_title(result["title"].as_str().unwrap_or("")) == title_key;
    let same_artist = |result: &&Value| entry_artists(result).iter().any(|name| wanted.contains(name));
    results
        .iter()
        .find(|result| same_title(result) && same_artist(result))
        .or_else(|| results.iter().find(same_artist))
        .or_else(|| results.iter().find(same_title))
        .or_else(|| results.first())
        .and_then(|result| result["videoId"].as_str())
        .map(str::to_string)
}

const RADIO_LIMIT: usize = 50;
const MOOD_DISCOVER: &str = "Discover";
const RADIO_NEIGHBOURS: usize = 6;
const RADIO_MIN_VOTES: usize = 2;

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct RadioOptions {
    pub mood: Option<RadioMood>,
    pub moods: Vec<RadioMood>,
    pub default_mood: Option<String>,
    pub blend: bool,
    pub artist_limit: usize,
    pub spread: bool,
    pub drift: bool,
}

pub struct RadioMix {
    pub items: Vec<Value>,
    pub moods: Vec<RadioMood>,
    pub mood: String,
}

pub fn radio(video_id: &str, options: &RadioOptions, local_query: LocalQuery) -> anyhow::Result<RadioMix> {
    let mut moods = options.moods.clone();
    let (main, chosen) = match &options.mood {
        None => {
            let (base, found) = ytmusic::radio_playlist(video_id, None, RADIO_LIMIT)?;
            moods = found;
            let chosen = options
                .default_mood
                .as_deref()
                .filter(|id| *id != ytmusic::MOOD_ALL)
                .and_then(|id| moods.iter().find(|mood| mood.id == id).cloned());
            let main = match &chosen {
                Some(mood) => ytmusic::radio_playlist(video_id, Some(mood), RADIO_LIMIT).map(|(tracks, _)| tracks).unwrap_or(base),
                None => base,
            };
            (main, chosen)
        }
        Some(mood) => {
            let chosen = Some(mood.clone()).filter(|mood| mood.id != ytmusic::MOOD_ALL);
            let (tracks, found) = ytmusic::radio_playlist(video_id, chosen.as_ref(), RADIO_LIMIT)?;
            if moods.is_empty() {
                moods = found;
            }
            (tracks, chosen)
        }
    };
    let mut sources: Vec<(String, Option<RadioMood>)> = Vec::new();
    if chosen.is_none() {
        sources.extend(neighbour_seeds(&main).into_iter().map(|seed| (seed, None)));
    }
    let neighbours = sources.len();
    let discover = moods.iter().find(|mood| chosen.is_none() && options.blend && mood.id == MOOD_DISCOVER);
    if let Some(discover) = discover {
        sources.push((video_id.to_string(), Some(discover.clone())));
    }
    if options.drift {
        for seed in drift_seeds(&main) {
            sources.push((seed, chosen.clone()));
        }
    }
    let mut fetched: Vec<Vec<Value>> = std::thread::scope(|scope| {
        let handles: Vec<_> = sources
            .iter()
            .map(|(seed, mood)| scope.spawn(move || ytmusic::radio_playlist(seed, mood.as_ref(), RADIO_LIMIT).map(|(tracks, _)| tracks).unwrap_or_default()))
            .collect();
        handles.into_iter().map(|handle| handle.join().unwrap_or_default()).collect()
    });
    let mut extras = fetched.split_off(neighbours);
    let main = if chosen.is_none() {
        let votes = ArtistVotes::new(&main, &fetched);
        if discover.is_some() {
            extras[0].retain(|entry| votes.supports(entry));
        }
        let (supported, rest): (Vec<Value>, Vec<Value>) = main.into_iter().partition(|entry| votes.supports(entry));
        supported.into_iter().chain(rest).collect()
    } else {
        main
    };
    let mut lists = vec![main];
    lists.extend(extras);
    let entries = diversify(&lists, options.artist_limit, options.spread);
    let conn = db::connect()?;
    let items = entries.iter().map(|entry| localize(&conn, youtube_track(entry), local_query)).collect();
    let mood = chosen.map(|mood| mood.id).unwrap_or_else(|| ytmusic::MOOD_ALL.to_string());
    Ok(RadioMix { items, moods, mood })
}

fn drift_seeds(tracks: &[Value]) -> Vec<String> {
    let rest = tracks.get(1..).unwrap_or_default();
    if rest.len() < 3 {
        return Vec::new();
    }
    [rest.len() / 3, rest.len() * 2 / 3].iter().filter_map(|index| rest[*index]["videoId"].as_str().map(str::to_string)).collect()
}

fn neighbour_seeds(tracks: &[Value]) -> Vec<String> {
    let mut used: HashSet<String> = tracks.first().map(entry_artists).unwrap_or_default().into_iter().collect();
    let mut seeds = Vec::new();
    for entry in tracks.iter().skip(1) {
        let artists = entry_artists(entry);
        if seeds.len() < RADIO_NEIGHBOURS
            && !artists.is_empty()
            && artists.iter().all(|name| !used.contains(name))
            && let Some(id) = entry["videoId"].as_str()
        {
            seeds.push(id.to_string());
            used.extend(artists);
        }
    }
    seeds
}

struct ArtistVotes {
    seed: HashSet<String>,
    votes: HashMap<String, usize>,
    required: usize,
}

impl ArtistVotes {
    fn new(main: &[Value], neighbours: &[Vec<Value>]) -> Self {
        let mut votes: HashMap<String, usize> = HashMap::new();
        let mut voters = 0;
        for list in std::iter::once(main).chain(neighbours.iter().map(Vec::as_slice)).filter(|list| !list.is_empty()) {
            voters += 1;
            let names: HashSet<String> = list.iter().flat_map(entry_artists).collect();
            for name in names {
                *votes.entry(name).or_insert(0) += 1;
            }
        }
        let seed = main.first().map(entry_artists).unwrap_or_default().into_iter().collect();
        Self { seed, votes, required: RADIO_MIN_VOTES.min(voters) }
    }

    fn supports(&self, entry: &Value) -> bool {
        let artists = entry_artists(entry);
        artists.iter().any(|name| self.seed.contains(name))
            || artists.first().is_some_and(|name| self.votes.get(name).copied().unwrap_or(0) >= self.required)
    }
}

fn artist_keys(names: &str) -> Vec<String> {
    ARTIST_CUT_RE.split(names).map(|name| name.trim().to_lowercase()).filter(|name| !name.is_empty()).collect()
}

fn entry_artists(entry: &Value) -> Vec<String> {
    artist_keys(&artist_names(&entry["artists"]))
}

fn entry_artist(entry: &Value) -> String {
    let name = entry["artists"].as_array().and_then(|artists| artists.first()).and_then(|artist| artist["name"].as_str()).unwrap_or("");
    ARTIST_CUT_RE.splitn(name, 2).next().unwrap_or("").trim().to_lowercase()
}

fn diversify(lists: &[Vec<Value>], artist_limit: usize, spread: bool) -> Vec<Value> {
    let mut merged: Vec<&Value> = Vec::new();
    let mut seen_ids: HashSet<String> = HashSet::new();
    let mut seen_songs: HashSet<String> = HashSet::new();
    let longest = lists.iter().map(Vec::len).max().unwrap_or(0);
    for position in 0..longest {
        for entry in lists.iter().filter_map(|list| list.get(position)) {
            let id = entry["videoId"].as_str().unwrap_or("").to_string();
            let song = format!("{}|{}", entry_artist(entry), clean_title(entry["title"].as_str().unwrap_or("")));
            if seen_ids.insert(id) && seen_songs.insert(song) {
                merged.push(entry);
            }
        }
    }
    let mut counts: HashMap<String, usize> = HashMap::new();
    let mut capped: Vec<&Value> = Vec::new();
    for (index, entry) in merged.into_iter().enumerate() {
        let count = counts.entry(entry_artist(entry)).or_insert(0);
        if index == 0 || artist_limit == 0 || *count < artist_limit {
            *count += 1;
            capped.push(entry);
        }
    }
    if !spread || capped.len() < 3 {
        return capped.into_iter().take(RADIO_LIMIT).cloned().collect();
    }
    let mut pending: Vec<&Value> = capped.split_off(1);
    let mut result: Vec<&Value> = capped;
    while !pending.is_empty() && result.len() < RADIO_LIMIT {
        let last = result.last().map(|entry| entry_artist(entry)).unwrap_or_default();
        let next = pending.iter().position(|entry| entry_artist(entry) != last).unwrap_or(0);
        result.push(pending.remove(next));
    }
    result.into_iter().cloned().collect()
}

pub fn track_links(video_id: &str) -> anyhow::Result<(Option<String>, Option<String>)> {
    let playlist = ytmusic::watch_playlist(video_id, 1)?;
    let entry = playlist["tracks"].as_array().and_then(|tracks| tracks.iter().find(|entry| entry["videoId"].as_str() == Some(video_id)));
    let Some(entry) = entry else {
        return Ok((None, None));
    };
    let track = youtube_track(entry);
    Ok((track["ytm_album_id"].as_str().map(str::to_string), track["ytm_artist_id"].as_str().map(str::to_string)))
}

fn yt_dlp() -> Command {
    let mut command = crate::process::command(&settings().yt_dlp);
    command.args(["--no-warnings", "--no-playlist", "--extractor-args", PLAYER_CLIENTS, "--js-runtimes", "node", "--js-runtimes", "bun"]);
    if settings().ffmpeg != "ffmpeg" {
        command.args(["--ffmpeg-location", &settings().ffmpeg]);
    }
    command.stdin(Stdio::null());
    command
}

pub fn resolve_stream(video_id: &str) -> anyhow::Result<StreamInfo> {
    if let Some((expires, info)) = URL_CACHE.lock().get(video_id)
        && *expires > now()
    {
        return Ok(info.clone());
    }
    for _ in 0..STREAM_ATTEMPTS {
        let (info, size) = fetch_stream(video_id)?;
        if stream_reachable(&info, size) {
            URL_CACHE.lock().insert(video_id.to_string(), (now() + URL_TTL_SECONDS, info.clone()));
            return Ok(info);
        }
        log::warn!("youtube stream {video_id}: restricted URL, resolving again");
    }
    anyhow::bail!("stream URL is restricted (403)")
}

fn fetch_stream(video_id: &str) -> anyhow::Result<(StreamInfo, Option<u64>)> {
    let output = yt_dlp().args(["-j", "--skip-download", "-f", STREAM_FORMAT]).arg(format!("https://music.youtube.com/watch?v={video_id}")).output()?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        anyhow::bail!("{}", stderr.lines().last().unwrap_or("yt-dlp failed"));
    }
    let data: Value = serde_json::from_slice(&output.stdout)?;
    let info = StreamInfo {
        url: data["url"].as_str().unwrap_or("").to_string(),
        mime: if data["ext"].as_str() == Some("webm") { "audio/webm".into() } else { "audio/mp4".into() },
        headers: data["http_headers"]
            .as_object()
            .map(|headers| headers.iter().filter_map(|(key, value)| value.as_str().map(|text| (key.clone(), text.to_string()))).collect())
            .unwrap_or_default(),
    };
    Ok((info, data["filesize"].as_u64()))
}

/// Some URLs YouTube hands out serve only the first ~1 MB and answer 403 past it; probe a byte further in.
fn stream_reachable(info: &StreamInfo, size: Option<u64>) -> bool {
    let offset = size.map_or(STREAM_PROBE_OFFSET, |size| size / 2);
    let mut request = client().get(&info.url).header("Range", format!("bytes={offset}-{offset}"));
    for (name, value) in &info.headers {
        request = request.header(name, value);
    }
    match request.send() {
        Ok(response) => !matches!(response.status().as_u16(), 403 | 410),
        Err(_) => true,
    }
}

pub fn forget_stream(video_id: &str) {
    URL_CACHE.lock().remove(video_id);
}

fn fetch_cover(url: Option<&str>) -> Option<Vec<u8>> {
    let response = client().get(url?).send().ok()?;
    let is_image = response.headers().get("content-type").and_then(|value| value.to_str().ok()).is_some_and(|kind| kind.starts_with("image/"));
    if response.status().as_u16() != 200 || !is_image {
        return None;
    }
    response.bytes().ok().map(|bytes| bytes.to_vec())
}

pub struct TagData<'a> {
    pub title: &'a str,
    pub artist: &'a str,
    pub album: &'a str,
    pub album_artist: Option<&'a str>,
    pub track_no: Option<i64>,
    pub year: Option<&'a str>,
    pub cover: Option<&'a [u8]>,
}

pub fn tag_opus(path: &Path, data: &TagData) -> anyhow::Result<()> {
    let mut file = std::fs::OpenOptions::new().read(true).write(true).open(path)?;
    let mut opus = OpusFile::read_from(&mut file, lofty::config::ParseOptions::new())?;
    let comments: &mut VorbisComments = opus.vorbis_comments_mut();
    if let Some(cover) = data.cover {
        let mime = if cover.starts_with(b"\x89PNG") { MimeType::Png } else { MimeType::Jpeg };
        let picture = Picture::unchecked(cover.to_vec()).pic_type(PictureType::CoverFront).mime_type(mime).build();
        let _ = comments.remove_pictures();
        comments.insert_picture(picture, None)?;
    }
    let album_artist = data.album_artist.map(str::to_string).unwrap_or_else(|| data.artist.split(',').next().unwrap_or("").trim().to_string());
    comments.insert("TITLE".into(), data.title.to_string());
    comments.insert("ARTIST".into(), data.artist.to_string());
    comments.insert("ALBUMARTIST".into(), album_artist);
    if !data.album.is_empty() {
        comments.insert("ALBUM".into(), data.album.to_string());
    }
    if let Some(number) = data.track_no.filter(|number| *number > 0) {
        comments.insert("TRACKNUMBER".into(), number.to_string());
    }
    if let Some(year) = data.year {
        comments.insert("DATE".into(), year.to_string());
    }
    drop(file);
    opus.save_to_path(path, WriteOptions::default())?;
    Ok(())
}

fn fetch_audio(video_id: &str, target_dir: &Path, base_name: &str, on_progress: &dyn Fn(f64, i64, Option<i64>)) -> anyhow::Result<PathBuf> {
    std::fs::create_dir_all(target_dir)?;
    let template = target_dir.join(format!("{base_name}.%(ext)s"));
    let mut child = yt_dlp()
        .args([
            "-f",
            "bestaudio[acodec=opus]/bestaudio",
            "-x",
            "--audio-format",
            "opus",
            "--newline",
            "--progress-template",
            "download:NIA %(progress)j",
            "-o",
        ])
        .arg(&template)
        .arg(format!("https://music.youtube.com/watch?v={video_id}"))
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()?;
    let stdout = child.stdout.take().ok_or_else(|| anyhow::anyhow!("yt-dlp stdout"))?;
    let mut last_update = 0.0;
    for line in BufReader::new(stdout).lines().map_while(Result::ok) {
        let Some(raw) = line.strip_prefix("NIA ") else {
            continue;
        };
        let Ok(state) = serde_json::from_str::<Value>(raw) else {
            continue;
        };
        if state["status"].as_str() != Some("downloading") || now() - last_update < 1.0 {
            continue;
        }
        last_update = now();
        let total = state["total_bytes"].as_f64().or(state["total_bytes_estimate"].as_f64()).unwrap_or(0.0);
        let downloaded = state["downloaded_bytes"].as_f64().unwrap_or(0.0);
        on_progress(if total > 0.0 { downloaded / total } else { 0.0 }, state["speed"].as_f64().unwrap_or(0.0) as i64, state["eta"].as_i64());
    }
    let output = child.wait_with_output()?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        anyhow::bail!("{}", stderr.lines().last().unwrap_or("yt-dlp failed"));
    }
    let result = target_dir.join(format!("{base_name}.opus"));
    if !result.exists() {
        anyhow::bail!("yt-dlp не создал файл");
    }
    Ok(result)
}

fn primary(artist: &str) -> String {
    let first = artist.split(',').next().unwrap_or("").trim();
    if first.is_empty() { "Unknown Artist".into() } else { first.to_string() }
}

pub fn download(video_id: &str, title: &str, artist: &str, album: &str, thumbnail: Option<&str>) -> anyhow::Result<Map<String, Value>> {
    let shown = display_title(title);
    let record =
        downloads::create(SOURCE, video_id, &format!("{artist} — {shown}"), json!({"title": title, "artist": artist, "album": album, "thumbnail": thumbnail}))?;
    if record["status"].as_str() == Some("queued") {
        let id = record["id"].as_i64().unwrap_or(0);
        let (video_id, title, artist, album, thumbnail) =
            (video_id.to_string(), title.to_string(), artist.to_string(), album.to_string(), thumbnail.map(str::to_string));
        std::thread::spawn(move || {
            let target_dir = settings().music_dir.join("YouTube").join(safe_name(&primary(&artist)));
            let shown = display_title(&title);
            let base_name = safe_name(&format!("{} - {shown}", primary(&artist)));
            downloads::update(id, &[("status", text("downloading"))]);
            let progress = |fraction: f64, speed: i64, eta: Option<i64>| {
                downloads::update(
                    id,
                    &[("status", text("downloading")), ("progress", Field::Real(Some(fraction))), ("speed", Field::Int(Some(speed))), ("eta", Field::Int(eta))],
                );
            };
            let result = fetch_audio(&video_id, &target_dir, &base_name, &progress).and_then(|path| {
                let cover = fetch_cover(thumbnail.as_deref());
                let tags = TagData { title: &shown, artist: &artist, album: &album, album_artist: None, track_no: None, year: None, cover: cover.as_deref() };
                tag_opus(&path, &tags)?;
                Ok(path)
            });
            match result {
                Ok(path) => {
                    downloads::mark_done(id, &path.to_string_lossy());
                    downloads::request_scan();
                }
                Err(error) => downloads::mark_error(id, &format!("YouTube: {error}")),
            }
        });
    }
    Ok(record)
}

fn album_card(item: &Value, fallback_artist: &str) -> Value {
    let names = artist_names(&item["artists"]);
    json!({
        "browse_id": item["browseId"],
        "title": item["title"],
        "artist": if names.is_empty() { fallback_artist.to_string() } else { names },
        "year": item["year"],
        "type": item["type"],
        "thumbnail": thumbnail_url(&item["thumbnails"]),
    })
}

fn with_local(tracks: Vec<Value>, local_query: LocalQuery) -> anyhow::Result<Vec<Value>> {
    let conn = db::connect()?;
    Ok(tracks.into_iter().map(|track| localize(&conn, track, local_query)).collect())
}

pub fn catalog_search(query: &str, local_query: LocalQuery) -> anyhow::Result<Value> {
    let artists = ytmusic::search(query, "artists", 8)?;
    let albums = ytmusic::search(query, "albums", 20)?;
    let songs = ytmusic::search(query, "songs", 12)?;
    let artist_cards: Vec<Value> = artists
        .iter()
        .filter(|artist| artist["browseId"].is_string())
        .take(8)
        .map(|artist| json!({"browse_id": artist["browseId"], "name": artist["artist"], "thumbnail": thumbnail_url(&artist["thumbnails"])}))
        .collect();
    let album_cards: Vec<Value> = albums.iter().filter(|album| album["browseId"].is_string()).map(|album| album_card(album, "")).collect();
    let song_tracks: Vec<Value> = songs.iter().filter(|song| song["videoId"].is_string()).map(youtube_track).collect();
    Ok(json!({"artists": artist_cards, "albums": album_cards, "songs": with_local(song_tracks, local_query)?}))
}

pub fn artist_page(browse_id: &str, local_query: LocalQuery) -> anyhow::Result<Value> {
    let data = ytmusic::artist(browse_id)?;
    let name = data["name"].as_str().unwrap_or("").to_string();
    let section = |key: &str| -> Vec<Value> {
        let block = &data[key];
        let mut items: Vec<Value> = block["results"].as_array().cloned().unwrap_or_default();
        if let (Some(id), Some(params)) = (block["browseId"].as_str(), block["params"].as_str()) {
            match ytmusic::artist_albums(id, params) {
                Ok(full) if !full.is_empty() => items = full,
                Ok(_) => {}
                Err(error) => log::warn!("full {key} list failed for {browse_id}: {error}"),
            }
        }
        items.iter().filter(|item| item["browseId"].is_string()).map(|item| album_card(item, &name)).collect()
    };
    let mut song_items: Vec<Value> = data["songs"]["results"].as_array().cloned().unwrap_or_default();
    if let Some(id) = data["songs"]["browseId"].as_str() {
        match ytmusic::playlist(id, ARTIST_SONGS_LIMIT) {
            Ok(full) if !full.is_empty() => song_items = full,
            Ok(_) => {}
            Err(error) => log::warn!("full songs list failed for {browse_id}: {error}"),
        }
    }
    let songs: Vec<Value> = song_items.iter().filter(|song| song["videoId"].is_string()).map(youtube_track).collect();
    let related: Vec<Value> = data["related"]["results"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|item| item["browseId"].is_string())
        .map(|item| json!({"browse_id": item["browseId"], "name": item["title"], "thumbnail": thumbnail_url(&item["thumbnails"])}))
        .collect();
    Ok(json!({
        "browse_id": browse_id,
        "name": name,
        "description": data["description"],
        "thumbnail": data["thumbnails"].as_array().and_then(|list| list.last()).map(|thumb| thumb["url"].clone()).unwrap_or(Value::Null),
        "monthly_listeners": data["monthlyListeners"],
        "albums": section("albums"),
        "singles": section("singles"),
        "songs": with_local(songs, local_query)?,
        "related": related,
    }))
}

pub fn album_page(browse_id: &str, local_query: LocalQuery) -> anyhow::Result<Value> {
    let data = ytmusic::album(browse_id)?;
    let artist = artist_names(&data["artists"]);
    let artist_id = data["artists"].as_array().into_iter().flatten().find_map(|artist| artist["id"].as_str().map(str::to_string));
    let cover = thumbnail_url(&data["thumbnails"]);
    let conn = db::connect()?;
    let mut tracks = Vec::new();
    let mut local_count = 0;
    for (index, item) in data["tracks"].as_array().into_iter().flatten().enumerate() {
        let Some(video_id) = item["videoId"].as_str() else {
            continue;
        };
        let mut track = youtube_track(item);
        let number = item["trackNumber"].as_i64().unwrap_or(index as i64 + 1);
        track["album"] = data["title"].clone();
        track["ytm_album_id"] = json!(browse_id);
        if track["ytm_artist_id"].is_null() {
            track["ytm_artist_id"] = json!(artist_id);
        }
        track["thumbnail"] = cover.clone();
        track["track_no"] = json!(number);
        track["available"] = json!(item["isAvailable"].as_bool().unwrap_or(true));
        let title = track["title"].as_str().unwrap_or("").to_string();
        let track_artist = track["artist"].as_str().unwrap_or("").to_string();
        match match_local(&conn, &title, &track_artist, local_query) {
            Some(mut local) => {
                local_count += 1;
                local.insert("source".into(), json!("local"));
                local.insert("video_id".into(), json!(video_id));
                local.insert("track_no".into(), json!(number));
                tracks.push(Value::Object(local));
            }
            None => tracks.push(track),
        }
    }
    Ok(json!({
        "browse_id": browse_id,
        "title": data["title"],
        "type": data["type"],
        "year": data["year"],
        "artist": artist,
        "artist_browse_id": artist_id,
        "thumbnail": cover,
        "duration": data["duration_seconds"],
        "tracks": tracks,
        "local_count": local_count,
    }))
}

pub fn download_album(browse_id: &str) -> anyhow::Result<Map<String, Value>> {
    let data = ytmusic::album(browse_id)?;
    let album_artists = artist_names(&data["artists"]);
    let mut tracks: Vec<(String, String, String, i64)> = Vec::new();
    for (index, item) in data["tracks"].as_array().into_iter().flatten().enumerate() {
        let Some(video_id) = item["videoId"].as_str() else {
            continue;
        };
        if !item["isAvailable"].as_bool().unwrap_or(true) {
            continue;
        }
        let names = artist_names(&item["artists"]);
        tracks.push((
            video_id.to_string(),
            item["title"].as_str().unwrap_or(video_id).to_string(),
            if names.is_empty() { album_artists.clone() } else { names },
            item["trackNumber"].as_i64().unwrap_or(index as i64 + 1),
        ));
    }
    if tracks.is_empty() {
        anyhow::bail!(crate::BadRequest("в альбоме нет доступных треков".into()));
    }
    let title = data["title"].as_str().unwrap_or(browse_id).to_string();
    let artist = if album_artists.is_empty() { tracks[0].2.clone() } else { album_artists };
    let year = data["year"].as_str().map(str::to_string);
    let thumbnail = thumbnail_url(&data["thumbnails"]).as_str().map(str::to_string);
    let record = downloads::create(
        SOURCE,
        &format!("album:{browse_id}"),
        &format!("{} — {title}", primary(&artist)),
        json!({"browse_id": browse_id, "tracks": tracks.len()}),
    )?;
    if record["status"].as_str() == Some("queued") {
        let id = record["id"].as_i64().unwrap_or(0);
        std::thread::spawn(move || album_worker(id, &title, &artist, year.as_deref(), thumbnail.as_deref(), &tracks));
    }
    Ok(record)
}

fn album_worker(id: i64, title: &str, artist: &str, year: Option<&str>, thumbnail: Option<&str>, tracks: &[(String, String, String, i64)]) {
    let album_artist = primary(artist);
    let folder = match year {
        Some(year) => format!("{year} - {title}"),
        None => title.to_string(),
    };
    let target_dir = settings().music_dir.join("YouTube").join(safe_name(&album_artist)).join(safe_name(&folder));
    let cover = fetch_cover(thumbnail);
    let total = tracks.len() as f64;
    let mut failed: Vec<String> = Vec::new();
    for (position, (video_id, track_title, track_artist, number)) in tracks.iter().enumerate() {
        let shown = display_title(track_title);
        let base_name = safe_name(&format!("{number:02} - {shown}"));
        if target_dir.join(format!("{base_name}.opus")).exists() {
            continue;
        }
        let progress = |fraction: f64, speed: i64, _eta: Option<i64>| {
            downloads::update(
                id,
                &[
                    ("status", text("downloading")),
                    ("progress", Field::Real(Some((position as f64 + fraction) / total))),
                    ("speed", Field::Int(Some(speed))),
                    ("eta", Field::Int(None)),
                ],
            );
        };
        let result = fetch_audio(video_id, &target_dir, &base_name, &progress).and_then(|path| {
            let tags = TagData {
                title: &shown,
                artist: track_artist,
                album: title,
                album_artist: Some(&album_artist),
                track_no: Some(*number),
                year,
                cover: cover.as_deref(),
            };
            tag_opus(&path, &tags)
        });
        if let Err(error) = result {
            log::warn!("album track {video_id} failed: {error}");
            failed.push(shown);
        }
        downloads::update(id, &[("progress", Field::Real(Some((position as f64 + 1.0) / total)))]);
    }
    if failed.len() == tracks.len() {
        downloads::mark_error(id, "не скачался ни один трек");
        return;
    }
    downloads::update(
        id,
        &[
            ("status", text(if failed.is_empty() { "done" } else { "error" })),
            ("error", Field::Text(if failed.is_empty() { None } else { Some(format!("не скачались: {}", failed.join(", "))) })),
            ("progress", Field::Real(Some(1.0))),
            ("speed", Field::Int(Some(0))),
            ("eta", Field::Int(None)),
            ("library_dir", text(&target_dir.to_string_lossy())),
            ("finished_at", Field::Real(Some(now()))),
        ],
    );
    downloads::request_scan();
}

pub fn recover_interrupted() {
    for item in downloads::active(SOURCE) {
        downloads::mark_error(item["id"].as_i64().unwrap_or(0), "прервано перезапуском сервера, нажми ещё раз");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(id: &str, artists: &str, title: &str) -> Value {
        json!({"videoId": id, "title": title, "artists": [{"name": artists}]})
    }

    #[test]
    fn votes_drop_artists_unknown_to_neighbours() {
        let main = vec![entry("1", "madk1d", "a"), entry("2", "FORTUNA 812", "b"), entry("3", "Random", "c")];
        let neighbours = vec![
            vec![entry("2", "FORTUNA 812", "b"), entry("4", "VILLIAN & Aarne", "d")],
            vec![entry("5", "VILLIAN", "e"), entry("6", "MIA BOYKA", "f")],
            Vec::new(),
        ];
        let votes = ArtistVotes::new(&main, &neighbours);
        assert!(votes.supports(&entry("7", "FORTUNA 812", "g")));
        assert!(votes.supports(&entry("8", "VILLIAN", "h")));
        assert!(votes.supports(&entry("9", "Unknown & madk1d", "i")));
        assert!(!votes.supports(&entry("6", "MIA BOYKA", "f")));
        assert!(!votes.supports(&entry("10", "Artik & Asti", "j")));
        assert!(!votes.supports(&main[2]));
    }

    #[test]
    fn votes_fall_back_to_main_without_neighbours() {
        let main = vec![entry("1", "madk1d", "a"), entry("2", "FORTUNA 812", "b")];
        let votes = ArtistVotes::new(&main, &[]);
        assert!(votes.supports(&main[1]));
        assert!(!votes.supports(&entry("3", "MIA BOYKA", "c")));
    }

    #[test]
    fn neighbour_seeds_use_distinct_artists() {
        let main = vec![entry("1", "madk1d", "a"), entry("2", "greyrock & madk1d", "b"), entry("3", "CUPSIZE", "c"), entry("4", "CUPSIZE", "d"), entry("5", "VILLIAN", "e")];
        assert_eq!(neighbour_seeds(&main), vec!["3", "5"]);
    }

    #[test]
    fn song_pick_prefers_matching_artist() {
        let results = vec![entry("1", "Other", "Танцор"), entry("2", "madk1d", "танцор")];
        assert_eq!(pick_song(&results, "танцор", "madk1d").as_deref(), Some("2"));
        assert_eq!(pick_song(&results, "танцор", "nobody").as_deref(), Some("1"));
    }
}
