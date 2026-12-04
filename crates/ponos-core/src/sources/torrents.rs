use std::collections::HashMap;

use serde_json::{Map, Value, json};

use crate::bencode::torrent_info;
use crate::db::now;
use crate::downloads::{self, Field, text};
use crate::library_import::import_into_library;
use crate::sources::engine::{self, State};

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
    engine::add_magnet(magnet.trim())?;
    downloads::create(SOURCE, &info_hash, &title, json!({"magnet": magnet.trim()}))
}

pub fn add_torrent_file(_filename: &str, data: &[u8]) -> anyhow::Result<Map<String, Value>> {
    let (info_hash, title) = torrent_info(data).map_err(|error| anyhow::anyhow!("не удалось прочитать .torrent: {error}"))?;
    engine::add_file(data)?;
    downloads::create(SOURCE, &info_hash, &title, json!({}))
}

pub fn remove(info_hash: &str, delete_files: bool) -> Result<(), engine::TorrentError> {
    engine::delete(info_hash, delete_files)
}

pub fn sync() {
    let items = downloads::active(SOURCE);
    if items.is_empty() {
        return;
    }
    let Ok(list) = engine::torrents() else {
        return;
    };
    let torrents: HashMap<String, engine::TorrentInfo> = list.into_iter().map(|torrent| (torrent.info_hash.to_lowercase(), torrent)).collect();
    for item in items {
        let id = item["id"].as_i64().unwrap_or(0);
        let reference = item["ref"].as_str().unwrap_or("");
        let Some(torrent) = torrents.get(reference) else {
            if now() - item["created_at"].as_f64().unwrap_or(0.0) > MISSING_GRACE_SECONDS {
                downloads::mark_error(id, "торрент пропал из торрент-движка");
            }
            continue;
        };
        if torrent.state == State::Failed {
            downloads::mark_error(id, &format!("ошибка торрента: {}", torrent.error.as_deref().unwrap_or("неизвестная")));
            continue;
        }
        let title = torrent.name.as_deref().filter(|name| !name.is_empty()).or(item["title"].as_str()).unwrap_or("").to_string();
        if torrent.state != State::Finished {
            let remaining = torrent.total_bytes as f64 * (1.0 - torrent.progress);
            let speed = torrent.download_speed;
            let eta = if speed > 0 { Some((remaining / speed as f64) as i64) } else { None };
            let queued = matches!(torrent.state, State::Resolving | State::Checking | State::Paused);
            downloads::update(
                id,
                &[
                    ("status", text(if queued { "queued" } else { "downloading" })),
                    ("title", text(&title)),
                    ("progress", Field::Real(Some(torrent.progress))),
                    ("size", Field::Int(if torrent.total_bytes > 0 { Some(torrent.total_bytes as i64) } else { None })),
                    ("speed", Field::Int(Some(speed as i64))),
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
        let Some(content) = torrent.content_path.as_deref() else {
            downloads::mark_error(id, "не удалось определить папку торрента");
            continue;
        };
        match import_into_library(content, &title, false) {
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

pub fn seed_imports() {
    let folder = crate::config::settings().data_dir.join("torrents").join("import");
    let Ok(entries) = std::fs::read_dir(&folder) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.extension().and_then(|ext| ext.to_str()) != Some("torrent") {
            continue;
        }
        let Ok(data) = std::fs::read(&path) else {
            continue;
        };
        match engine::add_file(&data) {
            Ok(hash) => {
                log::info!("seeding imported torrent {hash}");
                let _ = std::fs::remove_file(&path);
            }
            Err(error) => log::warn!("import {}: {error}", path.display()),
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
