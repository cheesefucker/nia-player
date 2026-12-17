use std::collections::HashSet;
use std::sync::LazyLock;

use parking_lot::Mutex;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

use crate::http::client;

const DOMAIN: &str = "https://music.youtube.com";
const BASE_API: &str = "https://music.youtube.com/youtubei/v1/";
const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";
const SEPARATOR: &str = " • ";

static YTCFG_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"ytcfg\.set\s*\(\s*(\{.+?\})\s*\)\s*;").unwrap());
static DURATION_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d+(:\d{2})+$").unwrap());
static YEAR_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d{4}$").unwrap());
static VISITOR: LazyLock<Mutex<Option<String>>> = LazyLock::new(|| Mutex::new(None));

fn civil_date() -> String {
    let days = (crate::db::now() / 86400.0).floor() as i64;
    let shifted = days + 719468;
    let era = shifted.div_euclid(146097);
    let day_of_era = shifted.rem_euclid(146097);
    let year_of_era = (day_of_era - day_of_era / 1460 + day_of_era / 36524 - day_of_era / 146096) / 365;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let month_index = (5 * day_of_year + 2) / 153;
    let day = day_of_year - (153 * month_index + 2) / 5 + 1;
    let month = if month_index < 10 { month_index + 3 } else { month_index - 9 };
    let year = year_of_era + era * 400 + if month <= 2 { 1 } else { 0 };
    format!("{year:04}{month:02}{day:02}")
}

fn visitor_id() -> String {
    let mut cached = VISITOR.lock();
    if let Some(id) = cached.as_ref() {
        return id.clone();
    }
    let page = client().get(DOMAIN).header("User-Agent", USER_AGENT).send().and_then(|response| response.text()).unwrap_or_default();
    let id = YTCFG_RE
        .captures_iter(&page)
        .filter_map(|captures| serde_json::from_str::<Value>(&captures[1]).ok())
        .find_map(|config| config["VISITOR_DATA"].as_str().map(str::to_string))
        .unwrap_or_default();
    if !id.is_empty() {
        *cached = Some(id.clone());
    }
    id
}

fn request(endpoint: &str, body: Value) -> anyhow::Result<Value> {
    let mut payload = body.as_object().cloned().unwrap_or_default();
    payload
        .insert("context".into(), json!({"client": {"clientName": "WEB_REMIX", "clientVersion": format!("1.{}.01.00", civil_date()), "hl": "en"}, "user": {}}));
    let response = client()
        .post(format!("{BASE_API}{endpoint}?alt=json"))
        .header("User-Agent", USER_AGENT)
        .header("Origin", DOMAIN)
        .header("X-Goog-Visitor-Id", visitor_id())
        .json(&Value::Object(payload))
        .send()?;
    let status = response.status();
    let data: Value = response.json()?;
    if status.as_u16() >= 400 {
        anyhow::bail!("Server returned HTTP {}: {}", status.as_u16(), data["error"]["message"].as_str().unwrap_or(""));
    }
    Ok(data)
}

fn find_all<'a>(value: &'a Value, key: &str, out: &mut Vec<&'a Value>) {
    match value {
        Value::Object(map) => {
            for (name, child) in map {
                if name == key {
                    out.push(child);
                }
                find_all(child, key, out);
            }
        }
        Value::Array(items) => {
            for child in items {
                find_all(child, key, out);
            }
        }
        _ => {}
    }
}

fn collect<'a>(value: &'a Value, key: &str) -> Vec<&'a Value> {
    let mut out = Vec::new();
    find_all(value, key, &mut out);
    out
}

fn first<'a>(value: &'a Value, key: &str) -> Option<&'a Value> {
    collect(value, key).into_iter().next()
}

fn runs(text: &Value) -> Vec<Value> {
    text["runs"].as_array().cloned().unwrap_or_default()
}

fn text_of(text: &Value) -> String {
    runs(text).iter().filter_map(|run| run["text"].as_str()).collect()
}

fn browse_of(run: &Value) -> (Option<String>, String) {
    let endpoint = &run["navigationEndpoint"]["browseEndpoint"];
    let id = endpoint["browseId"].as_str().map(str::to_string);
    let page = endpoint["browseEndpointContextSupportedConfigs"]["browseEndpointContextMusicConfig"]["pageType"].as_str().unwrap_or("").to_string();
    (id, page)
}

pub fn duration_seconds(text: &str) -> Option<i64> {
    if !DURATION_RE.is_match(text) {
        return None;
    }
    Some(text.split(':').fold(0, |total, part| total * 60 + part.parse::<i64>().unwrap_or(0)))
}

#[derive(Default)]
struct Subtitle {
    artists: Vec<Value>,
    album: Option<Value>,
    duration: Option<String>,
    year: Option<String>,
    kind: Option<String>,
}

const KINDS: [&str; 9] = ["Song", "Video", "Album", "Single", "EP", "Artist", "Playlist", "Episode", "Podcast"];

fn parse_subtitle(all_runs: &[Value]) -> Subtitle {
    let mut subtitle = Subtitle::default();
    let mut segments: Vec<Vec<&Value>> = vec![Vec::new()];
    for run in all_runs {
        if run["text"].as_str() == Some(SEPARATOR) {
            segments.push(Vec::new());
        } else if let Some(last) = segments.last_mut() {
            last.push(run);
        }
    }
    for (index, segment) in segments.iter().enumerate() {
        let mut plain: Vec<String> = Vec::new();
        let mut has_artist = false;
        for run in segment {
            let text = run["text"].as_str().unwrap_or("").to_string();
            let (id, page) = browse_of(run);
            if page == "MUSIC_PAGE_TYPE_ARTIST" || page == "MUSIC_PAGE_TYPE_USER_CHANNEL" || id.as_deref().is_some_and(|id| id.starts_with("UC")) {
                subtitle.artists.push(json!({"name": text, "id": id}));
                has_artist = true;
            } else if page == "MUSIC_PAGE_TYPE_ALBUM" || id.as_deref().is_some_and(|id| id.starts_with("MPRE")) {
                subtitle.album = Some(json!({"name": text, "id": id}));
            } else if !text.trim().is_empty() {
                plain.push(text);
            }
        }
        let joined = plain.concat();
        let trimmed = joined.trim();
        if trimmed.is_empty() {
            continue;
        }
        if duration_seconds(trimmed).is_some() {
            subtitle.duration = Some(trimmed.to_string());
        } else if YEAR_RE.is_match(trimmed) {
            subtitle.year = Some(trimmed.to_string());
        } else if index == 0 && KINDS.contains(&trimmed) {
            subtitle.kind = Some(trimmed.to_string());
        } else if index == 0 && !has_artist && !trimmed.ends_with("views") && !trimmed.ends_with("plays") {
            for name in trimmed.split([',', '&']).map(str::trim).filter(|name| !name.is_empty()) {
                subtitle.artists.push(json!({"name": name, "id": null}));
            }
        }
    }
    subtitle
}

fn thumbnails(value: &Value) -> Value {
    first(value, "thumbnails").cloned().unwrap_or(json!([]))
}

fn list_item(item: &Value) -> Value {
    let columns: Vec<&Value> = item["flexColumns"]
        .as_array()
        .map(|columns| columns.iter().map(|column| &column["musicResponsiveListItemFlexColumnRenderer"]["text"]).collect())
        .unwrap_or_default();
    let title_runs = columns.first().map(|column| runs(column)).unwrap_or_default();
    let title: String = title_runs.iter().filter_map(|run| run["text"].as_str()).collect();
    let mut subtitle_runs: Vec<Value> = Vec::new();
    for column in columns.iter().skip(1) {
        let column_runs = runs(column);
        if !column_runs.is_empty() {
            if !subtitle_runs.is_empty() {
                subtitle_runs.push(json!({"text": SEPARATOR}));
            }
            subtitle_runs.extend(column_runs);
        }
    }
    let subtitle = parse_subtitle(&subtitle_runs);
    let fixed: String = item["fixedColumns"]
        .as_array()
        .map(|columns| columns.iter().map(|column| text_of(&column["musicResponsiveListItemFixedColumnRenderer"]["text"])).collect())
        .unwrap_or_default();
    let duration = subtitle.duration.clone().or_else(|| if duration_seconds(fixed.trim()).is_some() { Some(fixed.trim().to_string()) } else { None });
    let video_id = item["playlistItemData"]["videoId"]
        .as_str()
        .or_else(|| title_runs.first().and_then(|run| run["navigationEndpoint"]["watchEndpoint"]["videoId"].as_str()))
        .or_else(|| first(&item["overlay"], "watchEndpoint").and_then(|endpoint| endpoint["videoId"].as_str()));
    let browse_id = item["navigationEndpoint"]["browseEndpoint"]["browseId"].as_str();
    let available = item["musicItemRendererDisplayPolicy"].as_str() != Some("MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT");
    let track_number = text_of(&item["index"]).trim().parse::<i64>().ok();
    json!({
        "title": title,
        "videoId": video_id,
        "browseId": browse_id,
        "artist": title,
        "artists": subtitle.artists,
        "album": subtitle.album,
        "duration": duration,
        "duration_seconds": duration.as_deref().and_then(duration_seconds),
        "year": subtitle.year,
        "type": subtitle.kind,
        "thumbnails": thumbnails(&item["thumbnail"]),
        "isAvailable": available,
        "trackNumber": track_number,
    })
}

fn two_row_item(item: &Value) -> Value {
    let subtitle = parse_subtitle(&runs(&item["subtitle"]));
    let kind = subtitle.kind.clone().or_else(|| if subtitle.year.is_some() && runs(&item["subtitle"]).len() == 1 { Some("Album".to_string()) } else { None });
    json!({
        "title": text_of(&item["title"]),
        "browseId": item["navigationEndpoint"]["browseEndpoint"]["browseId"],
        "videoId": item["navigationEndpoint"]["watchEndpoint"]["videoId"],
        "artists": subtitle.artists,
        "year": subtitle.year,
        "type": kind,
        "thumbnails": thumbnails(&item["thumbnailRenderer"]),
    })
}

pub fn search_params(filter: &str) -> Option<String> {
    let code = match filter {
        "songs" => "II",
        "videos" => "IQ",
        "albums" => "IY",
        "artists" => "Ig",
        "playlists" => "Io",
        _ => return None,
    };
    Some(format!("EgWKAQ{code}AWoMEA4QChADEAQQCRAF"))
}

pub fn search(query: &str, filter: &str, limit: usize) -> anyhow::Result<Vec<Value>> {
    let mut body = json!({"query": query});
    if let Some(params) = search_params(filter) {
        body["params"] = Value::String(params);
    }
    let data = request("search", body)?;
    let mut results: Vec<Value> = Vec::new();
    for item in collect(&data, "musicResponsiveListItemRenderer") {
        let parsed = list_item(item);
        if filter == "artists" && parsed["browseId"].is_null() {
            continue;
        }
        if filter == "songs" && parsed["videoId"].is_null() {
            continue;
        }
        results.push(parsed);
        if results.len() >= limit {
            break;
        }
    }
    Ok(results)
}

pub const MOOD_ALL: &str = "All";
const WATCH_CONTINUATIONS: usize = 5;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RadioMood {
    pub id: String,
    pub label: String,
    pub playlist_id: String,
    pub params: Option<String>,
}

pub fn watch_playlist(video_id: &str, limit: usize) -> anyhow::Result<Value> {
    let (tracks, _) = radio_playlist(video_id, None, limit)?;
    Ok(json!({"tracks": tracks}))
}

pub fn radio_playlist(video_id: &str, mood: Option<&RadioMood>, limit: usize) -> anyhow::Result<(Vec<Value>, Vec<RadioMood>)> {
    let body = match mood.filter(|mood| mood.id != MOOD_ALL) {
        Some(mood) => {
            let mut body = json!({
                "enablePersistentPlaylistPanel": true,
                "isAudioOnly": true,
                "tunerSettingValue": "AUTOMIX_SETTING_NORMAL",
                "playlistId": mood.playlist_id,
            });
            if let Some(params) = &mood.params {
                body["params"] = Value::String(params.clone());
            }
            body
        }
        None => json!({
            "enablePersistentPlaylistPanel": true,
            "isAudioOnly": true,
            "tunerSettingValue": "AUTOMIX_SETTING_NORMAL",
            "videoId": video_id,
            "playlistId": format!("RDAMVM{video_id}"),
            "params": "wAEB",
        }),
    };
    let mut data = request("next", body)?;
    let moods = radio_moods(&data);
    let mut tracks: Vec<Value> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    let mut pages = 0;
    loop {
        for item in collect(&data, "playlistPanelVideoRenderer") {
            let Some(id) = item["videoId"].as_str() else {
                continue;
            };
            if !seen.insert(id.to_string()) {
                continue;
            }
            let subtitle = parse_subtitle(&runs(&item["longBylineText"]));
            let length = text_of(&item["lengthText"]);
            tracks.push(json!({
                "videoId": id,
                "title": text_of(&item["title"]),
                "artists": subtitle.artists,
                "album": subtitle.album,
                "year": subtitle.year,
                "length": if length.is_empty() { Value::Null } else { Value::String(length.clone()) },
                "thumbnail": thumbnails(&item["thumbnail"]),
            }));
        }
        if tracks.len() >= limit || pages >= WATCH_CONTINUATIONS {
            break;
        }
        let token = first(&data, "nextRadioContinuationData").and_then(|next| next["continuation"].as_str()).map(str::to_string);
        let Some(token) = token else {
            break;
        };
        data = request("next", json!({"enablePersistentPlaylistPanel": true, "isAudioOnly": true, "continuation": token}))?;
        pages += 1;
    }
    tracks.truncate(limit);
    Ok((tracks, moods))
}

fn radio_moods(data: &Value) -> Vec<RadioMood> {
    let mut moods: Vec<RadioMood> = Vec::new();
    for chip in collect(data, "chipCloudChipRenderer") {
        let watch = &chip["navigationEndpoint"]["queueUpdateCommand"]["fetchContentsCommand"]["watchEndpoint"];
        let Some(playlist_id) = watch["playlistId"].as_str() else {
            continue;
        };
        let label = text_of(&chip["text"]);
        if label.is_empty() {
            continue;
        }
        let id = chip["uniqueId"].as_str().map(str::to_string).unwrap_or_else(|| label.clone());
        if moods.iter().any(|mood| mood.id == id) {
            continue;
        }
        moods.push(RadioMood { id, label, playlist_id: playlist_id.to_string(), params: watch["params"].as_str().map(str::to_string) });
    }
    moods
}

pub fn album(browse_id: &str) -> anyhow::Result<Value> {
    let data = request("browse", json!({"browseId": browse_id}))?;
    let header = first(&data, "musicResponsiveHeaderRenderer").cloned().unwrap_or(Value::Null);
    let header_subtitle = parse_subtitle(&runs(&header["subtitle"]));
    let mut artists = parse_subtitle(&runs(&header["straplineTextOne"])).artists;
    if artists.is_empty() {
        artists = header_subtitle.artists.clone();
    }
    let mut tracks = Vec::new();
    let shelf = first(&data["contents"]["twoColumnBrowseResultsRenderer"]["secondaryContents"], "musicShelfRenderer").cloned().unwrap_or(Value::Null);
    let mut total = 0;
    for item in collect(&shelf, "musicResponsiveListItemRenderer") {
        let mut track = list_item(item);
        if track["artists"].as_array().is_none_or(Vec::is_empty) {
            track["artists"] = Value::Array(artists.clone());
        }
        total += track["duration_seconds"].as_i64().unwrap_or(0);
        tracks.push(track);
    }
    Ok(json!({
        "title": text_of(&header["title"]),
        "type": header_subtitle.kind,
        "year": header_subtitle.year,
        "artists": artists,
        "thumbnails": thumbnails(&header["thumbnail"]),
        "duration_seconds": total,
        "tracks": tracks,
    }))
}

fn shelf_title(shelf: &Value) -> String {
    text_of(&shelf["header"]["musicCarouselShelfBasicHeaderRenderer"]["title"])
}

fn carousel_section(shelf: &Value) -> Value {
    let header = &shelf["header"]["musicCarouselShelfBasicHeaderRenderer"];
    let endpoint = header["title"]["runs"][0]["navigationEndpoint"]["browseEndpoint"].clone();
    let endpoint = if endpoint.is_null() { header["moreContentButton"]["buttonRenderer"]["navigationEndpoint"]["browseEndpoint"].clone() } else { endpoint };
    let results: Vec<Value> = shelf["contents"]
        .as_array()
        .map(|items| {
            items.iter().filter(|item| !item["musicTwoRowItemRenderer"].is_null()).map(|item| two_row_item(&item["musicTwoRowItemRenderer"])).collect()
        })
        .unwrap_or_default();
    json!({"browseId": endpoint["browseId"], "params": endpoint["params"], "results": results})
}

pub fn artist(channel_id: &str) -> anyhow::Result<Value> {
    let data = request("browse", json!({"browseId": channel_id}))?;
    let header = data["header"].as_object().and_then(|map| map.values().next()).cloned().unwrap_or(Value::Null);
    let mut result: Map<String, Value> = Map::new();
    result.insert("name".into(), Value::String(text_of(&header["title"])));
    let description = text_of(&header["description"]);
    result.insert("description".into(), if description.is_empty() { Value::Null } else { Value::String(description) });
    result.insert("thumbnails".into(), thumbnails(&header["thumbnail"]));
    let listeners = text_of(&header["monthlyListenerCount"]);
    result.insert("monthlyListeners".into(), listeners.split_whitespace().next().map(|count| Value::String(count.to_string())).unwrap_or(Value::Null));
    let sections = first(&data["contents"], "sectionListRenderer").and_then(|list| list["contents"].as_array().cloned()).unwrap_or_default();
    for section in &sections {
        if let Some(shelf) = section.get("musicShelfRenderer") {
            let endpoint = &shelf["title"]["runs"][0]["navigationEndpoint"]["browseEndpoint"];
            let endpoint = if endpoint.is_null() { &shelf["bottomEndpoint"]["browseEndpoint"] } else { endpoint };
            let songs: Vec<Value> = collect(shelf, "musicResponsiveListItemRenderer").into_iter().map(list_item).collect();
            result.insert("songs".into(), json!({"browseId": endpoint["browseId"], "results": songs}));
        }
        if let Some(shelf) = section.get("musicCarouselShelfRenderer") {
            let title = shelf_title(shelf).to_lowercase();
            let key = if title == "albums" {
                "albums"
            } else if title.starts_with("singles") {
                "singles"
            } else if title.starts_with("fans might also like") {
                "related"
            } else {
                ""
            };
            if !key.is_empty() {
                result.insert(key.into(), carousel_section(shelf));
            }
        }
    }
    Ok(Value::Object(result))
}

pub fn artist_albums(browse_id: &str, params: &str) -> anyhow::Result<Vec<Value>> {
    let data = request("browse", json!({"browseId": browse_id, "params": params}))?;
    Ok(collect(&data, "musicTwoRowItemRenderer").into_iter().map(two_row_item).collect())
}

pub fn playlist(playlist_id: &str, limit: usize) -> anyhow::Result<Vec<Value>> {
    let browse_id = if playlist_id.starts_with("VL") { playlist_id.to_string() } else { format!("VL{playlist_id}") };
    let mut data = request("browse", json!({"browseId": browse_id}))?;
    let mut tracks: Vec<Value> = Vec::new();
    loop {
        for item in collect(&data, "musicResponsiveListItemRenderer") {
            tracks.push(list_item(item));
        }
        if tracks.len() >= limit {
            tracks.truncate(limit);
            break;
        }
        let token = first(&data, "continuationCommand").and_then(|command| command["token"].as_str()).map(str::to_string);
        let Some(token) = token else {
            break;
        };
        data = request("browse", json!({"continuation": token}))?;
    }
    Ok(tracks)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_durations() {
        assert_eq!(duration_seconds("4:45"), Some(285));
        assert_eq!(duration_seconds("1:02:03"), Some(3723));
        assert_eq!(duration_seconds("1988"), None);
    }

    #[test]
    fn computes_date() {
        assert_eq!(civil_date().len(), 8);
    }
}
