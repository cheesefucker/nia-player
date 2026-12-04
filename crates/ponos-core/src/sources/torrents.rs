use std::collections::HashMap;
use std::path::Path;

use serde_json::{Map, Value, json};

use crate::bencode::torrent_info;
use crate::db::now;
use crate::downloads::{self, Field, text};
use crate::library_import::import_into_library;
use crate::sources::qbit;

pub const SOURCE: &str = "torrent";
const MISSING_GRACE_SECONDS: f64 = 120.0;

pub fn parse_magnet(magnet: &str) -> anyhow::Result<(String, String)> {
    let magnet = magnet.trim();
    let Some(query) = magnet.strip_prefix("magnet:?") else {
        anyhow::bail!("это не magnet-ссылка");
    };
    let mut info_hash: Option<String> = None;
    let mut title: Option<String> = None;
    for pair in query.split('&') {
        let (key, raw) = pair.split_once('=').unwrap_or((pair, ""));
        let decoded = urlencoding::decode(&raw.replace('+', " ")).map(|text| text.into_owned()).unwrap_or_else(|_| raw.to_string());
        if key == "xt" && decoded.to_lowercase().starts_with("urn:btih:") {
            info_hash = Some(decoded[9..].to_string());
        }
        if key == "dn" && title.is_none() {
            title = Some(decoded);
        }
    }
    let Some(mut hash) = info_hash else {
        anyhow::bail!("в magnet-ссылке нет btih-хэша");
    };
    if hash.len() == 32 {
        let bytes = data_encoding_base32(&hash.to_uppercase()).ok_or_else(|| anyhow::anyhow!("неверный хэш в magnet-ссылке"))?;
        hash = hex::encode(bytes);
    }
    if hash.len() != 40 {
        anyhow::bail!("неверный хэш в magnet-ссылке");
    }
    let hash = hash.to_lowercase();
    Ok((hash.clone(), title.unwrap_or(hash)))
}

fn data_encoding_base32(text: &str) -> Option<Vec<u8>> {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    let mut bits: u64 = 0;
    let mut count = 0;
    let mut output = Vec::new();
    for ch in text.bytes() {
        let index = ALPHABET.iter().position(|letter| *letter == ch)? as u64;
        bits = (bits << 5) | index;
        count += 5;
        if count >= 8 {
            count -= 8;
            output.push((bits >> count) as u8);
            bits &= (1 << count) - 1;
        }
    }
    Some(output)
}

pub fn add_magnet(magnet: &str) -> anyhow::Result<Map<String, Value>> {
    let (info_hash, title) = parse_magnet(magnet)?;
    qbit::add_magnet(magnet.trim())?;
    downloads::create(SOURCE, &info_hash, &title, json!({"magnet": magnet.trim()}))
}

pub fn add_torrent_file(filename: &str, data: &[u8]) -> anyhow::Result<Map<String, Value>> {
    let (info_hash, title) = torrent_info(data).map_err(|error| anyhow::anyhow!("не удалось прочитать .torrent: {error}"))?;
    let name = if filename.is_empty() { "upload.torrent" } else { filename };
    qbit::add_file(name, data)?;
    downloads::create(SOURCE, &info_hash, &title, json!({}))
}

pub fn remove(info_hash: &str, delete_files: bool) -> Result<(), qbit::QbitError> {
    qbit::delete(info_hash, delete_files)
}

pub fn sync() {
    let items = downloads::active(SOURCE);
    if items.is_empty() {
        return;
    }
    let Ok(list) = qbit::torrents() else {
        return;
    };
    let torrents: HashMap<String, Value> =
        list.into_iter().filter_map(|torrent| torrent["hash"].as_str().map(|hash| (hash.to_lowercase(), torrent.clone()))).collect();
    for item in items {
        let id = item["id"].as_i64().unwrap_or(0);
        let reference = item["ref"].as_str().unwrap_or("");
        let Some(torrent) = torrents.get(reference) else {
            if now() - item["created_at"].as_f64().unwrap_or(0.0) > MISSING_GRACE_SECONDS {
                downloads::mark_error(id, "торрент пропал из qBittorrent");
            }
            continue;
        };
        let state = torrent["state"].as_str().unwrap_or("");
        if qbit::ERROR_STATES.contains(&state) {
            downloads::mark_error(id, &format!("qBittorrent: {state}"));
            continue;
        }
        let title = torrent["name"].as_str().filter(|name| !name.is_empty()).or(item["title"].as_str()).unwrap_or("").to_string();
        let progress = torrent["progress"].as_f64().unwrap_or(0.0);
        let done = progress >= 1.0 && qbit::COMPLETED_STATES.contains(&state);
        if !done {
            let eta = torrent["eta"].as_i64().filter(|eta| *eta < 8_640_000);
            downloads::update(
                id,
                &[
                    ("status", text(if state == "metaDL" { "queued" } else { "downloading" })),
                    ("title", text(&title)),
                    ("progress", Field::Real(Some(progress))),
                    ("size", Field::Int(torrent["total_size"].as_i64().or(torrent["size"].as_i64()))),
                    ("speed", Field::Int(Some(torrent["dlspeed"].as_i64().unwrap_or(0)))),
                    ("eta", Field::Int(eta)),
                ],
            );
            continue;
        }
        downloads::update(
            id,
            &[
                ("status", text("importing")),
                ("title", text(&title)),
                ("progress", Field::Real(Some(1.0))),
                ("speed", Field::Int(Some(0))),
                ("eta", Field::Int(None)),
            ],
        );
        let content = torrent["content_path"].as_str().unwrap_or("");
        match import_into_library(Path::new(content), &title, false) {
            Ok(destination) => {
                downloads::update(
                    id,
                    &[("status", text("done")), ("library_dir", text(&destination.to_string_lossy())), ("finished_at", Field::Real(Some(now())))],
                );
                downloads::request_scan();
            }
            Err(error) => downloads::mark_error(id, &format!("импорт не удался: {error}")),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_magnets() {
        let (hash, title) = parse_magnet("magnet:?xt=urn:btih:0123456789ABCDEF0123456789abcdef01234567&dn=Some+Album").unwrap();
        assert_eq!(hash, "0123456789abcdef0123456789abcdef01234567");
        assert_eq!(title, "Some Album");
        let (hash, _) = parse_magnet("magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVSYLK3MMTUYWQ2E").unwrap();
        assert_eq!(hash.len(), 40);
    }
}
