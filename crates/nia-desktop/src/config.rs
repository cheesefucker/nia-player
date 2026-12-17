use std::path::PathBuf;

use serde::{Deserialize, Serialize};

pub const DEFAULT_PORT: u16 = 8765;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct DesktopConfig {
    pub port: u16,
    pub lan_access: bool,
    pub lan_open: bool,
    pub music_dir: String,
    pub downloads_dir: String,
    pub scan_on_startup: bool,
    pub musicbrainz_enabled: bool,
    pub slskd_port: u16,
    pub close_to_tray: bool,
    pub start_hidden: bool,
    pub cover_theme: bool,
    pub show_queue: bool,
    pub stylized_covers: bool,
    #[serde(default = "default_background_opacity")]
    pub background_opacity: f32,
    #[serde(default = "default_art_opacity")]
    pub art_opacity: f32,
    pub language: String,
    pub check_updates: bool,
    pub skipped_update: String,
    pub radio_mood: String,
    pub radio_blend: bool,
    pub radio_artist_limit: usize,
    pub radio_spread: bool,
    pub radio_drift: bool,
}

impl Default for DesktopConfig {
    fn default() -> Self {
        let music = dirs::audio_dir().unwrap_or_else(|| home().join("Music"));
        let downloads = dirs::download_dir().unwrap_or_else(|| home().join("Downloads"));
        DesktopConfig {
            port: DEFAULT_PORT,
            lan_access: true,
            lan_open: false,
            music_dir: music.to_string_lossy().into_owned(),
            downloads_dir: downloads.to_string_lossy().into_owned(),
            scan_on_startup: true,
            musicbrainz_enabled: true,
            slskd_port: nia_core::sources::slskd::DEFAULT_PORT,
            close_to_tray: true,
            start_hidden: false,
            cover_theme: true,
            show_queue: false,
            stylized_covers: false,
            background_opacity: 1.0,
            art_opacity: 1.0,
            language: String::new(),
            check_updates: true,
            skipped_update: String::new(),
            radio_mood: nia_core::ytmusic::MOOD_ALL.to_string(),
            radio_blend: true,
            radio_artist_limit: 3,
            radio_spread: true,
            radio_drift: false,
        }
    }
}

fn default_background_opacity() -> f32 {
    1.0
}

fn default_art_opacity() -> f32 {
    1.0
}

fn home() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("."))
}

pub fn config_dir() -> PathBuf {
    dirs::config_dir().unwrap_or_else(home).join("nia")
}

pub fn data_dir() -> PathBuf {
    dirs::data_dir().unwrap_or_else(home).join("nia")
}

fn config_path() -> PathBuf {
    config_dir().join("desktop.json")
}

impl DesktopConfig {
    pub fn load() -> (DesktopConfig, bool) {
        match std::fs::read(config_path()) {
            Ok(bytes) => (serde_json::from_slice(&bytes).unwrap_or_default(), true),
            Err(_) => (DesktopConfig::default(), false),
        }
    }

    pub fn save(&self) -> std::io::Result<()> {
        std::fs::create_dir_all(config_dir())?;
        let bytes = serde_json::to_vec_pretty(self).map_err(std::io::Error::other)?;
        nia_core::files::write_atomic(&config_path(), &bytes)
    }

    pub fn radio_settings(&self) -> crate::player::RadioSettings {
        crate::player::RadioSettings {
            default_mood: self.radio_mood.clone(),
            blend: self.radio_blend,
            artist_limit: self.radio_artist_limit,
            spread: self.radio_spread,
            drift: self.radio_drift,
        }
    }

    pub fn needs_restart(&self, running: &DesktopConfig) -> bool {
        let server = |config: &DesktopConfig| {
            (
                config.port,
                config.lan_access,
                config.lan_open,
                config.music_dir.clone(),
                config.downloads_dir.clone(),
                config.musicbrainz_enabled,
                config.slskd_port,
            )
        };
        server(self) != server(running)
    }
}

fn install_dirs() -> Vec<PathBuf> {
    let Some(directory) = std::env::current_exe().ok().and_then(|executable| executable.parent().map(PathBuf::from)) else {
        return Vec::new();
    };
    let library = directory.join("..").join("lib").join("nia");
    vec![directory.clone(), directory.join("bin"), library]
}

pub fn bundled(name: &str) -> String {
    let file = if cfg!(windows) { format!("{name}.exe") } else { name.to_string() };
    for directory in install_dirs() {
        for candidate in [directory.join(&file), directory.join(name).join(&file)] {
            if candidate.is_file() {
                return candidate.to_string_lossy().into_owned();
            }
        }
    }
    let variable = format!("NIA_{}", name.to_uppercase().replace('-', "_"));
    std::env::var(variable).unwrap_or(file)
}

pub fn bundled_dir(name: &str) -> Option<PathBuf> {
    install_dirs().into_iter().map(|directory| directory.join(name)).find(|candidate| candidate.join("index.html").is_file())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn old_config_without_background_opacity_gets_default() {
        let json = serde_json::json!({
            "use_remote": false,
            "remote_url": "",
            "port": DEFAULT_PORT,
            "lan_access": true,
            "music_dir": "/music",
            "downloads_dir": "/downloads",
            "scan_on_startup": true,
            "musicbrainz_enabled": true,
            "slskd_port": 5030,
            "close_to_tray": true,
            "start_hidden": false,
            "cover_theme": true,
            "show_queue": false,
            "stylized_covers": false,
            "language": "",
            "check_updates": true,
            "skipped_update": "",
        });
        let config: DesktopConfig = serde_json::from_value(json).unwrap();
        assert_eq!(config.background_opacity, 1.0);
        assert_eq!(config.art_opacity, 1.0);
    }
}
