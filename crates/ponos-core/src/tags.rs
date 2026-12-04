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

pub fn read(path: &Path) -> anyhow::Result<AudioInfo> {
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
