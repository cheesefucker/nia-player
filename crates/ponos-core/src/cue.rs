use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;

use regex::Regex;

use crate::textfix::clean_text;

static COMMAND_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*(REM\s+)?(\w+)\s+(.*?)\s*$").unwrap());
static INDEX_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(\d+):(\d{2}):(\d{2})").unwrap());
static NUMBER_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d+").unwrap());

#[derive(Debug, Clone, Default)]
pub struct CueTrack {
    pub number: u32,
    pub title: Option<String>,
    pub performer: Option<String>,
    pub start: f64,
}

#[derive(Debug, Clone)]
pub struct CueSheet {
    pub path: PathBuf,
    pub title: Option<String>,
    pub performer: Option<String>,
    pub date: Option<String>,
    pub files: Vec<String>,
    pub tracks: Vec<CueTrack>,
}

fn read_text(path: &Path) -> std::io::Result<String> {
    let raw = std::fs::read(path)?;
    let without_bom = raw.strip_prefix(&[0xef, 0xbb, 0xbf][..]).unwrap_or(&raw);
    if let Ok(text) = std::str::from_utf8(without_bom) {
        return Ok(text.to_string());
    }
    let (decoded, _, _) = encoding_rs::WINDOWS_1251.decode(&raw);
    Ok(decoded.into_owned())
}

fn unquote(text: &str) -> String {
    let text = text.trim();
    if text.len() >= 2 && text.starts_with('"') {
        let inner = &text[1..];
        return match inner.rfind('"') {
            Some(end) => inner[..end].to_string(),
            None => inner.to_string(),
        };
    }
    text.to_string()
}

pub fn parse_cue(path: &Path) -> Option<CueSheet> {
    let text = read_text(path).ok()?;
    let mut sheet = CueSheet { path: path.to_path_buf(), title: None, performer: None, date: None, files: Vec::new(), tracks: Vec::new() };
    for line in text.lines() {
        let Some(captures) = COMMAND_RE.captures(line) else {
            continue;
        };
        let command = captures[2].to_uppercase();
        let argument = captures.get(3).map(|m| m.as_str()).unwrap_or("");
        let in_track = !sheet.tracks.is_empty();
        match command.as_str() {
            "FILE" => {
                let name = if argument.ends_with('"') {
                    argument
                } else {
                    argument.rsplit_once(' ').map(|(head, _)| head).unwrap_or(argument)
                };
                sheet.files.push(unquote(name));
            }
            "TRACK" => {
                let number = NUMBER_RE.find(argument).and_then(|m| m.as_str().parse().ok()).unwrap_or(sheet.tracks.len() as u32 + 1);
                sheet.tracks.push(CueTrack { number, ..CueTrack::default() });
            }
            "TITLE" => {
                let title = clean_text(&unquote(argument));
                match sheet.tracks.last_mut() {
                    Some(track) => track.title = title,
                    None => sheet.title = title,
                }
            }
            "PERFORMER" => {
                let performer = clean_text(&unquote(argument));
                match sheet.tracks.last_mut() {
                    Some(track) => track.performer = performer,
                    None => sheet.performer = performer,
                }
            }
            "DATE" if !in_track => {
                sheet.date = Some(unquote(argument));
            }
            "INDEX" if in_track => {
                let first = argument.split_whitespace().next().and_then(|part| part.parse::<u32>().ok());
                if let (Some(1), Some(index)) = (first, INDEX_RE.captures(argument)) {
                    let minutes: f64 = index[1].parse().unwrap_or(0.0);
                    let seconds: f64 = index[2].parse().unwrap_or(0.0);
                    let frames: f64 = index[3].parse().unwrap_or(0.0);
                    if let Some(track) = sheet.tracks.last_mut() {
                        track.start = minutes * 60.0 + seconds + frames / 75.0;
                    }
                }
            }
            _ => {}
        }
    }
    if sheet.tracks.is_empty() { None } else { Some(sheet) }
}

fn file_name_folded(path: &Path) -> String {
    caseless::default_case_fold_str(&path.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default())
}

fn stem_folded(path: &Path) -> String {
    caseless::default_case_fold_str(&path.file_stem().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default())
}

pub fn resolve_image(sheet: &CueSheet, audio_files: &[PathBuf]) -> Option<PathBuf> {
    let unique: HashSet<&String> = sheet.files.iter().collect();
    if unique.len() != 1 || sheet.tracks.len() < 2 {
        return None;
    }
    let mut by_name: HashMap<String, &PathBuf> = HashMap::new();
    let mut by_stem: HashMap<String, &PathBuf> = HashMap::new();
    for file in audio_files {
        by_name.insert(file_name_folded(file), file);
        by_stem.insert(stem_folded(file), file);
    }
    let referenced_name = sheet.files[0].rsplit(['/', '\\']).next().unwrap_or(&sheet.files[0]);
    if let Some(direct) = by_name.get(&caseless::default_case_fold_str(referenced_name)) {
        return Some((*direct).clone());
    }
    let referenced_stem = Path::new(referenced_name).file_stem().map(|stem| stem.to_string_lossy().into_owned()).unwrap_or_default();
    if let Some(same_stem) = by_stem.get(&caseless::default_case_fold_str(&referenced_stem)) {
        return Some((*same_stem).clone());
    }
    by_stem.get(&stem_folded(&sheet.path)).map(|path| (*path).clone())
}
