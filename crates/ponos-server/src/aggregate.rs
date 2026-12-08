use std::collections::{HashMap, HashSet};

use serde_json::{Map, Value, json};

use crate::peers::Peer;

const DURATION_TOLERANCE: f64 = 3.0;

struct OriginInfo {
    peer_id: String,
    peer_name: String,
    url: String,
    auth: String,
}

fn normalize_key(text: &str) -> String {
    fold(text.trim())
}

fn fold(text: &str) -> String {
    ponos_core::db::normalize(&[text])
}

fn matches_words(words: &[String], parts: &[&str]) -> bool {
    if words.is_empty() {
        return true;
    }
    let text = fold(&parts.join(" "));
    words.iter().all(|word| text.contains(word.as_str()))
}

fn origin_json(origin: &OriginInfo) -> Value {
    json!({
        "peer_id": origin.peer_id,
        "peer_name": origin.peer_name,
        "url": origin.url,
        "auth": origin.auth,
    })
}

fn text_of(row: &Map<String, Value>, field: &str) -> String {
    row.get(field).and_then(Value::as_str).unwrap_or("").to_string()
}

fn track_group_key(row: &Map<String, Value>) -> String {
    format!("{}|{}|{}", normalize_key(&text_of(row, "artist")), normalize_key(&text_of(row, "album")), normalize_key(&text_of(row, "title")))
}

fn album_key(row: &Map<String, Value>) -> String {
    let year = match row.get("year").and_then(Value::as_i64) {
        Some(year) => year.to_string(),
        None => String::new(),
    };
    format!("{}|{}|{}", normalize_key(&text_of(row, "artist")), normalize_key(&text_of(row, "title")), year)
}

fn artist_key(row: &Map<String, Value>) -> String {
    normalize_key(&text_of(row, "name"))
}

fn manifest_rows(manifest: &Value, field: &str) -> Vec<Map<String, Value>> {
    manifest
        .get(field)
        .and_then(Value::as_array)
        .map(|rows| rows.iter().filter_map(Value::as_object).map(|row| row.clone()).collect())
        .unwrap_or_default()
}

fn peer_origin(peer: &Peer) -> OriginInfo {
    OriginInfo {
        peer_id: peer.id.clone(),
        peer_name: peer.name.clone(),
        url: peer.base_url.clone(),
        auth: peer.token(),
    }
}

fn is_primary_album(row: &Map<String, Value>) -> bool {
    row.get("is_primary").map_or(true, |value| value.as_i64() != Some(0))
}

fn is_duplicate_track(row: &Map<String, Value>) -> bool {
    row.get("duplicate_of").is_some_and(|value| !value.is_null())
}

struct AlbumStats {
    track_counts: HashMap<i64, u64>,
    durations: HashMap<i64, f64>,
}

fn album_stats(manifest: &Value) -> AlbumStats {
    let mut stats = AlbumStats {
        track_counts: HashMap::new(),
        durations: HashMap::new(),
    };
    for row in manifest_rows(manifest, "tracks") {
        if is_duplicate_track(&row) {
            continue;
        }
        let album_id = row.get("album_id").and_then(Value::as_i64).unwrap_or(0);
        *stats.track_counts.entry(album_id).or_insert(0) += 1;
        if let Some(duration) = row.get("duration").and_then(Value::as_f64) {
            *stats.durations.entry(album_id).or_insert(0.0) += duration;
        }
    }
    stats
}

fn artist_covers(manifest: &Value) -> HashMap<String, String> {
    let mut albums = manifest_rows(manifest, "albums");
    albums.sort_by(|left, right| {
        let left_primary = left.get("is_primary").and_then(Value::as_i64).unwrap_or(0);
        let right_primary = right.get("is_primary").and_then(Value::as_i64).unwrap_or(0);
        let left_year = left.get("year").and_then(Value::as_i64).unwrap_or(0);
        let right_year = right.get("year").and_then(Value::as_i64).unwrap_or(0);
        right_primary.cmp(&left_primary).then_with(|| right_year.cmp(&left_year))
    });
    let mut covers: HashMap<String, String> = HashMap::new();
    for row in albums {
        if row.get("has_cover").and_then(Value::as_i64) != Some(1) {
            continue;
        }
        let Some(cover) = row.get("cover_v").and_then(Value::as_str) else {
            continue;
        };
        covers.entry(normalize_key(&text_of(&row, "artist"))).or_insert_with(|| cover.to_string());
    }
    covers
}

fn artist_album_counts(manifest: &Value) -> HashMap<String, u64> {
    let mut counts: HashMap<String, u64> = HashMap::new();
    for row in manifest_rows(manifest, "albums") {
        if !is_primary_album(&row) {
            continue;
        }
        let artist = normalize_key(&text_of(&row, "artist"));
        if artist.is_empty() {
            continue;
        }
        *counts.entry(artist).or_insert(0) += 1;
    }
    counts
}

fn local_map(rows: Value) -> Vec<Map<String, Value>> {
    rows.as_array()
        .map(|rows| rows.iter().filter_map(Value::as_object).map(|row| row.clone()).collect())
        .unwrap_or_default()
}

fn merge_tracks(local: Vec<Map<String, Value>>, peers: &[Peer], words: &[String]) -> Value {
    let mut index: HashMap<String, Vec<f64>> = HashMap::new();
    let mut merged: Vec<Value> = Vec::with_capacity(local.len());
    for mut row in local {
        if let Some(duration) = row.get("duration").and_then(Value::as_f64) {
            index.entry(track_group_key(&row)).or_default().push(duration);
        }
        row.insert("origin".into(), Value::Null);
        merged.push(Value::Object(row));
    }
    for peer in peers {
        let Some(manifest) = &peer.manifest else {
            continue;
        };
        let origin = peer_origin(peer);
        for mut row in manifest_rows(manifest, "tracks") {
            if is_duplicate_track(&row) {
                continue;
            }
            if !matches_words(words, &[&text_of(&row, "artist"), &text_of(&row, "album"), &text_of(&row, "title")]) {
                continue;
            }
            let key = track_group_key(&row);
            let duration = row.get("duration").and_then(Value::as_f64);
            let duplicate = duration.is_some_and(|duration| {
                index
                    .get(&key)
                    .is_some_and(|durations| durations.iter().any(|known| (known - duration).abs() <= DURATION_TOLERANCE))
            });
            if duplicate {
                continue;
            }
            if let Some(duration) = duration {
                index.entry(key).or_default().push(duration);
            }
            row.insert("origin".into(), origin_json(&origin));
            merged.push(Value::Object(row));
        }
    }
    Value::Array(merged)
}

fn merge_albums(local: Vec<Map<String, Value>>, peers: &[Peer], words: &[String]) -> Value {
    let mut seen: HashSet<String> = local.iter().map(album_key).collect();
    let mut merged: Vec<Value> = Vec::with_capacity(local.len());
    for mut row in local {
        row.insert("origin".into(), Value::Null);
        merged.push(Value::Object(row));
    }
    for peer in peers {
        let Some(manifest) = &peer.manifest else {
            continue;
        };
        let origin = peer_origin(peer);
        let stats = album_stats(manifest);
        let mut rows = manifest_rows(manifest, "albums");
        rows.sort_by(|left, right| {
            let left_id = left.get("id").and_then(Value::as_i64).unwrap_or(0);
            let right_id = right.get("id").and_then(Value::as_i64).unwrap_or(0);
            left_id.cmp(&right_id)
        });
        for mut row in rows {
            if !is_primary_album(&row) {
                continue;
            }
            if !matches_words(words, &[&text_of(&row, "artist"), &text_of(&row, "title")]) {
                continue;
            }
            let key = album_key(&row);
            if !seen.insert(key) {
                continue;
            }
            let album_id = row.get("id").and_then(Value::as_i64).unwrap_or(0);
            row.insert("track_count".into(), json!(stats.track_counts.get(&album_id).copied().unwrap_or(0)));
            row.insert("duration".into(), json!(stats.durations.get(&album_id).copied().unwrap_or(0.0)));
            row.insert("added_at".into(), json!(0));
            row.insert("artist_id".into(), json!(0));
            row.insert("origin".into(), origin_json(&origin));
            merged.push(Value::Object(row));
        }
    }
    Value::Array(merged)
}

fn merge_artists(local: Vec<Map<String, Value>>, peers: &[Peer], words: &[String]) -> Value {
    let mut seen: HashSet<String> = local.iter().map(artist_key).collect();
    let mut merged: Vec<Value> = Vec::with_capacity(local.len());
    for mut row in local {
        row.insert("origin".into(), Value::Null);
        merged.push(Value::Object(row));
    }
    for peer in peers {
        let Some(manifest) = &peer.manifest else {
            continue;
        };
        let origin = peer_origin(peer);
        let album_counts = artist_album_counts(manifest);
        let covers = artist_covers(manifest);
        for mut row in manifest_rows(manifest, "artists") {
            let key = artist_key(&row);
            if !matches_words(words, &[&text_of(&row, "name")]) {
                continue;
            }
            let album_count = album_counts.get(&key).copied().unwrap_or(0);
            let cover = covers.get(&key).cloned();
            if !seen.insert(key) {
                continue;
            }
            row.insert("album_count".into(), json!(album_count));
            row.insert("cover_v".into(), cover.map_or(Value::Null, |cover| json!(cover)));
            row.insert("has_photo".into(), json!(ponos_core::artist_photos::has_photo(&text_of(&row, "name"))));
            row.insert("origin".into(), origin_json(&origin));
            merged.push(Value::Object(row));
        }
    }
    Value::Array(merged)
}

pub fn peer_albums(peer: &Peer) -> Value {
    let mut merged = merge_albums(Vec::new(), std::slice::from_ref(peer), &[]);
    if let Value::Array(rows) = &mut merged {
        rows.sort_by_cached_key(|row| (fold(row.get("artist").and_then(Value::as_str).unwrap_or("")), fold(row.get("title").and_then(Value::as_str).unwrap_or(""))));
    }
    merged
}

pub fn albums(local: Value, peers: Vec<Peer>) -> Value {
    merge_albums(local_map(local), &peers, &[])
}

pub fn artists(local: Value, peers: Vec<Peer>) -> Value {
    merge_artists(local_map(local), &peers, &[])
}

pub fn search(local: Value, peers: Vec<Peer>, words: &[String]) -> Value {
    let Value::Object(local) = local else {
        return local;
    };
    let artists = merge_artists(local_map(local.get("artists").cloned().unwrap_or(Value::Null)), &peers, words);
    let albums = merge_albums(local_map(local.get("albums").cloned().unwrap_or(Value::Null)), &peers, words);
    let tracks = merge_tracks(local_map(local.get("tracks").cloned().unwrap_or(Value::Null)), &peers, words);
    let mut result = Map::new();
    result.insert("artists".into(), artists);
    result.insert("albums".into(), albums);
    result.insert("tracks".into(), tracks);
    Value::Object(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn peer(id: &str, manifest: Value) -> Peer {
        Peer {
            id: id.to_string(),
            name: format!("peer-{id}"),
            base_url: "http://10.0.0.2:8765".to_string(),
            last_seen: 0,
            manifest: Some(Arc::new(manifest)),
            manifest_at: 0,
            track_count: 0,
            album_count: 0,
            last_error: None,
            permissions: vec!["listen".into()],
        }
    }

    fn album_row(id: i64, artist: &str, title: &str, year: i64) -> Value {
        json!({"id": id, "artist": artist, "title": title, "year": year, "is_primary": 1, "has_cover": 1, "cover_v": "abc1234567"})
    }

    fn track_row(id: i64, artist: &str, album: &str, title: &str, duration: f64) -> Value {
        json!({"id": id, "artist": artist, "album": album, "title": title, "duration": duration, "album_id": 10})
    }

    #[test]
    fn local_rows_get_null_origin() {
        let local = Value::Array(vec![album_row(1, "Artist", "Album", 2020)]);
        let merged = albums(local, vec![]);
        let rows = merged.as_array().unwrap();
        assert_eq!(rows.len(), 1);
        assert!(rows[0].get("origin").is_some_and(Value::is_null));
    }

    #[test]
    fn peer_album_with_same_key_is_deduplicated() {
        let local = Value::Array(vec![album_row(1, "Artist", "Album", 2020)]);
        let peers = vec![peer("p1", json!({"albums": [album_row(5, "artist", "ALBUM", 2020)]}))];
        let merged = albums(local, peers);
        assert_eq!(merged.as_array().unwrap().len(), 1);
    }

    #[test]
    fn peer_album_with_other_year_is_merged_with_origin() {
        let local = Value::Array(vec![album_row(1, "Artist", "Album", 2020)]);
        let peers = vec![peer("p1", json!({"albums": [album_row(5, "Artist", "Album", 2021), album_row(6, "Other", "Solo", 2022)]}))];
        let merged = albums(local, peers);
        let rows = merged.as_array().unwrap();
        assert_eq!(rows.len(), 3);
        assert_eq!(rows[1]["origin"]["peer_id"], "p1");
        assert_eq!(rows[1]["origin"]["url"], "http://10.0.0.2:8765");
        assert_eq!(rows[2]["origin"]["peer_name"], "peer-p1");
    }

    #[test]
    fn peer_non_primary_and_duplicate_rows_are_skipped() {
        let local = Value::Array(vec![]);
        let manifest = json!({
            "albums": [
                {"id": 1, "artist": "A", "title": "Secondary", "year": 2020, "is_primary": 0},
                {"id": 2, "artist": "A", "title": "Main", "year": 2020, "is_primary": 1}
            ],
            "tracks": [
                {"id": 1, "artist": "A", "album": "Main", "title": "Dup", "duration": 100.0, "album_id": 2, "duplicate_of": 9},
                {"id": 2, "artist": "A", "album": "Main", "title": "Real", "duration": 100.0, "album_id": 2, "duplicate_of": null}
            ]
        });
        let merged = albums(local, vec![peer("p1", manifest)]);
        let rows = merged.as_array().unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0]["title"], "Main");
        assert_eq!(rows[0]["track_count"], 1);
        assert_eq!(rows[0]["duration"], 100.0);
    }

    #[test]
    fn peer_track_dedup_uses_duration_tolerance() {
        let local = Value::Array(vec![track_row(1, "A", "Al", "Song", 200.0)]);
        let near = peer("p1", json!({"tracks": [track_row(2, "A", "Al", "Song", 202.5)]}));
        assert_eq!(merge_tracks(local_map(local.clone()), &[near], &[]).as_array().unwrap().len(), 1);
        let far = peer("p2", json!({"tracks": [track_row(3, "A", "Al", "Song", 210.0)]}));
        assert_eq!(merge_tracks(local_map(local), &[far], &[]).as_array().unwrap().len(), 2);
    }

    #[test]
    fn first_peer_in_input_wins_track_dedup() {
        let manifest_a = json!({"tracks": [track_row(7, "A", "Al", "Song", 100.0)]});
        let manifest_b = json!({"tracks": [track_row(8, "A", "Al", "Song", 100.0)]});
        let merged = merge_tracks(vec![], &[peer("b", manifest_b), peer("a", manifest_a)], &[]);
        let rows = merged.as_array().unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0]["origin"]["peer_id"], "b");
    }

    #[test]
    fn artists_merge_counts_primary_albums() {
        let local = Value::Array(vec![json!({"id": 1, "name": "Known"})]);
        let manifest = json!({
            "artists": [{"id": 2, "name": "New Artist"}],
            "albums": [
                {"id": 1, "artist": "New Artist", "title": "One", "year": 2020, "is_primary": 1, "has_cover": 1, "cover_v": "cover1"},
                {"id": 2, "artist": "new artist", "title": "Two", "year": 2021, "is_primary": 1, "has_cover": 0, "cover_v": null},
                {"id": 3, "artist": "New Artist", "title": "Alt", "year": 2022, "is_primary": 0, "has_cover": 1, "cover_v": "cover3"}
            ]
        });
        let merged = artists(local, vec![peer("p1", manifest)]);
        let rows = merged.as_array().unwrap();
        assert_eq!(rows.len(), 2);
        assert!(rows[0].get("origin").is_some_and(Value::is_null));
        assert_eq!(rows[1]["album_count"], 2);
        assert_eq!(rows[1]["cover_v"], "cover1");
        assert!(rows[1].get("origin").is_some());
    }

    #[test]
    fn search_filters_peer_rows_by_words() {
        let local = json!({"artists": [], "albums": [], "tracks": []});
        let manifest = json!({
            "artists": [{"id": 2, "name": "Miles Davis"}],
            "albums": [{"id": 1, "artist": "Miles Davis", "title": "Kind of Blue", "year": 1959, "is_primary": 1}],
            "tracks": [
                {"id": 1, "artist": "Miles Davis", "album": "Kind of Blue", "title": "So What", "duration": 545.0, "album_id": 1},
                {"id": 2, "artist": "John Coltrane", "album": "Blue Train", "title": "Blue Train", "duration": 432.0, "album_id": 2}
            ]
        });
        let words: Vec<String> = vec!["blue".to_string(), "train".to_string()];
        let merged = search(local, vec![peer("p1", manifest)], &words);
        assert_eq!(merged["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(merged["tracks"][0]["title"], "Blue Train");
        assert_eq!(merged["albums"].as_array().unwrap().len(), 0);
        assert_eq!(merged["artists"].as_array().unwrap().len(), 0);
    }

    #[test]
    fn search_without_words_keeps_all_peer_rows() {
        let local = json!({"artists": [], "albums": [], "tracks": []});
        let manifest = json!({
            "artists": [{"id": 2, "name": "Miles Davis"}],
            "albums": [{"id": 1, "artist": "Miles Davis", "title": "Kind of Blue", "year": 1959, "is_primary": 1}],
            "tracks": [
                {"id": 1, "artist": "Miles Davis", "album": "Kind of Blue", "title": "So What", "duration": 545.0, "album_id": 1}
            ]
        });
        let merged = search(local, vec![peer("p1", manifest)], &[]);
        assert_eq!(merged["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(merged["albums"].as_array().unwrap().len(), 1);
        assert_eq!(merged["artists"].as_array().unwrap().len(), 1);
    }
}