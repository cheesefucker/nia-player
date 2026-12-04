use std::path::Path;

use lofty::config::ParseOptions;
use lofty::file::{AudioFile, TaggedFileExt};
use lofty::picture::PictureType;
use lofty::probe::Probe;
use lofty::tag::{ItemKey, Tag};

use crate::textfix::clean_text;

#[derive(Debug, Clone, Default)]
pub struct AudioInfo {
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album_artist: Option<String>,
    pub album: Option<String>,
    pub date: Option<String>,
    pub original_date: Option<String>,
    pub track_number: Option<String>,
    pub disc_number: Option<String>,
    pub duration: Option<f64>,
    pub bitrate: Option<i64>,
    pub sample_rate: Option<i64>,
    pub bit_depth: Option<i64>,
}

fn text(tag: Option<&Tag>, key: ItemKey) -> Option<String> {
    tag.and_then(|tag| tag.get_string(key)).and_then(clean_text)
}

fn decode_text(data: &[u8]) -> Option<String> {
    let (&encoding, body) = data.split_first()?;
    let text = match encoding {
        1 | 2 => {
            let (body, big_endian) = match body {
                [0xff, 0xfe, rest @ ..] => (rest, false),
                [0xfe, 0xff, rest @ ..] => (rest, true),
                _ => (body, encoding == 2),
            };
            let units: Vec<u16> = body
                .as_chunks::<2>()
                .0
                .iter()
                .map(|pair| if big_endian { u16::from_be_bytes([pair[0], pair[1]]) } else { u16::from_le_bytes([pair[0], pair[1]]) })
                .collect();
            String::from_utf16_lossy(&units)
        }
        3 => String::from_utf8_lossy(body).into_owned(),
        _ => body.iter().map(|byte| *byte as char).collect(),
    };
    clean_text(text.trim_end_matches('\0').split('\0').next().unwrap_or(""))
}

fn fallback_id3(path: &Path, info: &mut AudioInfo) {
    let Ok(data) = std::fs::read(path) else {
        return;
    };
    if data.len() < 10 || &data[..3] != b"ID3" {
        return;
    }
    let major = data[3];
    let syncsafe = |bytes: &[u8]| bytes.iter().fold(0usize, |total, byte| (total << 7) | (*byte as usize & 0x7f));
    let size = syncsafe(&data[6..10]).min(data.len() - 10);
    let tag = &data[10..10 + size];
    let mut position = 0;
    while position + 10 <= tag.len() {
        let id = &tag[position..position + 4];
        if id[0] == 0 || !id.iter().all(|byte| byte.is_ascii_alphanumeric()) {
            break;
        }
        let frame_size = if major >= 4 {
            syncsafe(&tag[position + 4..position + 8])
        } else {
            u32::from_be_bytes([tag[position + 4], tag[position + 5], tag[position + 6], tag[position + 7]]) as usize
        };
        let start = position + 10;
        let end = (start + frame_size).min(tag.len());
        let value = decode_text(&tag[start..end]);
        match id {
            b"TIT2" => info.title = info.title.take().or(value),
            b"TPE1" => info.artist = info.artist.take().or(value),
            b"TPE2" => info.album_artist = info.album_artist.take().or(value),
            b"TALB" => info.album = info.album.take().or(value),
            b"TRCK" => info.track_number = info.track_number.take().or(value),
            b"TPOS" => info.disc_number = info.disc_number.take().or(value),
            b"TDRC" | b"TYER" => info.date = info.date.take().or(value),
            b"TDOR" | b"TORY" => info.original_date = info.original_date.take().or(value),
            _ => {}
        }
        position = end;
    }
}

pub fn read(path: &Path) -> anyhow::Result<AudioInfo> {
    let mut info = read_lofty(path)?;
    if info.title.is_none() && info.artist.is_none() && info.album.is_none() {
        fallback_id3(path, &mut info);
    }
    Ok(info)
}

fn read_lofty(path: &Path) -> anyhow::Result<AudioInfo> {
    let probe = Probe::open(path)?.options(ParseOptions::new().read_cover_art(false)).guess_file_type()?;
    let file = probe.read()?;
    let properties = file.properties();
    let tag = file.primary_tag().or_else(|| file.first_tag());
    let duration = properties.duration().as_secs_f64();
    let track_number = text(tag, ItemKey::TrackNumber);
    let disc_number = text(tag, ItemKey::DiscNumber);
    Ok(AudioInfo {
        title: text(tag, ItemKey::TrackTitle),
        artist: text(tag, ItemKey::TrackArtist),
        album_artist: text(tag, ItemKey::AlbumArtist),
        album: text(tag, ItemKey::AlbumTitle),
        date: text(tag, ItemKey::RecordingDate).or_else(|| text(tag, ItemKey::Year)).or_else(|| text(tag, ItemKey::ReleaseDate)),
        original_date: text(tag, ItemKey::OriginalReleaseDate),
        track_number,
        disc_number,
        duration: if duration > 0.0 { Some(duration) } else { None },
        bitrate: properties.audio_bitrate().or(properties.overall_bitrate()).filter(|rate| *rate > 0).map(i64::from),
        sample_rate: properties.sample_rate().map(i64::from),
        bit_depth: properties.bit_depth().map(i64::from),
    })
}

pub fn embedded_cover(path: &Path) -> Option<Vec<u8>> {
    let file = Probe::open(path).ok()?.guess_file_type().ok()?.read().ok()?;
    let mut fallback: Option<Vec<u8>> = None;
    for tag in file.tags() {
        for picture in tag.pictures() {
            if picture.pic_type() == PictureType::CoverFront {
                return Some(picture.data().to_vec());
            }
            if fallback.is_none() {
                fallback = Some(picture.data().to_vec());
            }
        }
    }
    fallback
}
