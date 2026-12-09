use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;

use crate::config::settings;

const JUNK_NAMES: [&str; 3] = ["thumbs.db", ".ds_store", "desktop.ini"];
const JUNK_SUFFIXES: [&str; 5] = ["url", "lnk", "torrent", "!qb", "part"];

static INVALID_CHARS_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r#"[\\/:*?"<>|\x00-\x1f]"#).unwrap());

pub fn safe_name(name: &str) -> String {
    let replaced = INVALID_CHARS_RE.replace_all(name, "_");
    let cleaned = replaced.trim_matches(|ch| ch == ' ' || ch == '.');
    let truncated: String = cleaned.chars().take(180).collect();
    if truncated.is_empty() { "Unknown".to_string() } else { truncated }
}

fn unique_dir(base: &Path) -> PathBuf {
    if !base.exists() {
        return base.to_path_buf();
    }
    let name = base.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default();
    let mut counter = 2;
    loop {
        let candidate = base.with_file_name(format!("{name} [{counter}]"));
        if !candidate.exists() {
            return candidate;
        }
        counter += 1;
    }
}

fn is_junk(path: &Path) -> bool {
    let name = path.file_name().map(|name| name.to_string_lossy().to_lowercase()).unwrap_or_default();
    let suffix = path.extension().map(|ext| ext.to_string_lossy().to_lowercase()).unwrap_or_default();
    JUNK_NAMES.contains(&name.as_str()) || JUNK_SUFFIXES.contains(&suffix.as_str())
}

fn link_or_copy(source: &Path, target: &Path) -> std::io::Result<()> {
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    if std::fs::hard_link(source, target).is_ok() {
        return Ok(());
    }
    std::fs::copy(source, target).map(|_| ())
}

fn move_file(source: &Path, target: &Path) -> std::io::Result<()> {
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    if std::fs::rename(source, target).is_ok() {
        return Ok(());
    }
    std::fs::copy(source, target)?;
    std::fs::remove_file(source)
}

pub fn import_into_library(source: &Path, title: &str, move_files: bool) -> anyhow::Result<PathBuf> {
    if !source.exists() {
        anyhow::bail!("downloaded content not found: {}", source.display());
    }
    let folder = if source.is_dir() {
        source.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
    } else if !title.is_empty() {
        title.to_string()
    } else {
        source.file_stem().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
    };
    let destination = unique_dir(&settings().music_dir.join(safe_name(&folder)));
    let files: Vec<(PathBuf, PathBuf)> = if source.is_file() {
        vec![(source.to_path_buf(), destination.join(source.file_name().unwrap_or_default()))]
    } else {
        walkdir::WalkDir::new(source)
            .into_iter()
            .flatten()
            .filter(|entry| entry.file_type().is_file())
            .map(|entry| {
                let relative = entry.path().strip_prefix(source).unwrap_or(entry.path()).to_path_buf();
                (entry.path().to_path_buf(), destination.join(relative))
            })
            .collect()
    };
    let mut copied = 0;
    for (file_source, file_target) in &files {
        if is_junk(file_source) {
            continue;
        }
        if move_files {
            move_file(file_source, file_target)?;
        } else {
            link_or_copy(file_source, file_target)?;
        }
        copied += 1;
    }
    if copied == 0 {
        anyhow::bail!("no files to import");
    }
    if move_files && source.is_dir() {
        let _ = std::fs::remove_dir_all(source);
    }
    log::info!("imported {copied} files into {}", destination.display());
    Ok(destination)
}
