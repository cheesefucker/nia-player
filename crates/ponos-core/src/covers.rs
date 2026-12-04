use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;

use crate::config::settings;
use crate::tags;

const FOLDER_COVER_NAMES: [&str; 6] = ["cover", "folder", "front", "обложка", "album", "albumart"];
const IMAGE_EXTS: [&str; 4] = ["jpg", "jpeg", "png", "webp"];

static SCANS_DIR_RE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^(scans?|covers?|artwork|art|images?|сканы|скан|обложк[аи]|буклет)$").unwrap()
});

pub fn cover_path(album_id: i64) -> PathBuf {
    settings().covers_dir().join(format!("{album_id}.img"))
}

fn is_image(path: &Path) -> bool {
    path.extension().map(|ext| ext.to_string_lossy().to_lowercase()).is_some_and(|ext| IMAGE_EXTS.contains(&ext.as_str()))
}

fn images_in(directory: &Path) -> Vec<PathBuf> {
    let Ok(entries) = std::fs::read_dir(directory) else {
        return Vec::new();
    };
    let mut images: Vec<PathBuf> = entries.flatten().map(|entry| entry.path()).filter(|path| path.is_file() && is_image(path)).collect();
    images.sort();
    images
}

fn stem(path: &Path) -> String {
    caseless::default_case_fold_str(&path.file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default())
}

fn pick(images: &[PathBuf], allow_any: bool) -> Option<PathBuf> {
    for name in FOLDER_COVER_NAMES {
        if let Some(image) = images.iter().find(|image| stem(image) == name) {
            return Some(image.clone());
        }
    }
    for name in FOLDER_COVER_NAMES {
        if let Some(image) = images.iter().find(|image| stem(image).contains(name)) {
            return Some(image.clone());
        }
    }
    if allow_any {
        return images.iter().max_by_key(|image| std::fs::metadata(image).map(|meta| meta.len()).unwrap_or(0)).cloned();
    }
    None
}

pub fn find_folder_image(album_dir: &Path) -> Option<PathBuf> {
    if let Some(found) = pick(&images_in(album_dir), true) {
        return Some(found);
    }
    let scan_dirs: Vec<PathBuf> = std::fs::read_dir(album_dir)
        .map(|entries| {
            entries
                .flatten()
                .map(|entry| entry.path())
                .filter(|path| path.is_dir() && path.file_name().is_some_and(|name| SCANS_DIR_RE.is_match(&name.to_string_lossy())))
                .collect()
        })
        .unwrap_or_default();
    for directory in scan_dirs {
        if let Some(found) = pick(&images_in(&directory), false) {
            return Some(found);
        }
    }
    let music_dir = &settings().music_dir;
    let parent = album_dir.parent()?;
    if parent != music_dir.as_path() && album_dir != music_dir.as_path() {
        return pick(&images_in(parent), false);
    }
    None
}

pub fn store_cover(album_id: i64, album_dir: &Path, sample_track: &Path) -> bool {
    let _ = std::fs::create_dir_all(settings().covers_dir());
    let data = tags::embedded_cover(sample_track).or_else(|| find_folder_image(album_dir).and_then(|image| std::fs::read(image).ok()));
    match data {
        Some(bytes) if !bytes.is_empty() => std::fs::write(cover_path(album_id), bytes).is_ok(),
        _ => false,
    }
}

pub fn sniff_media_type(data: &[u8]) -> &'static str {
    if data.starts_with(b"\x89PNG") {
        return "image/png";
    }
    if data.len() >= 12 && &data[..4] == b"RIFF" && &data[8..12] == b"WEBP" {
        return "image/webp";
    }
    "image/jpeg"
}
