use std::path::PathBuf;

use serde::{Deserialize, Serialize};

pub const DEFAULT_PORT: u16 = 8765;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct DesktopConfig {
    pub use_remote: bool,
    pub remote_url: String,
    pub port: u16,
    pub lan_access: bool,
    pub music_dir: String,
    pub downloads_dir: String,
    pub scan_on_startup: bool,
    pub musicbrainz_enabled: bool,
    pub qbit_url: String,
    pub qbit_username: String,
    pub qbit_password: String,
    pub slskd_url: String,
    pub slskd_api_key: String,
    pub close_to_tray: bool,
    pub start_hidden: bool,
    pub cover_theme: bool,
    pub show_queue: bool,
}

impl Default for DesktopConfig {
    fn default() -> Self {
        let music = dirs::audio_dir().unwrap_or_else(|| home().join("Music"));
        let downloads = dirs::download_dir().unwrap_or_else(|| home().join("Downloads"));
        DesktopConfig {
            use_remote: false,
            remote_url: String::new(),
            port: DEFAULT_PORT,
            lan_access: true,
            music_dir: music.to_string_lossy().into_owned(),
            downloads_dir: downloads.to_string_lossy().into_owned(),
            scan_on_startup: true,
            musicbrainz_enabled: true,
            qbit_url: "http://127.0.0.1:8766".into(),
            qbit_username: "ponos".into(),
            qbit_password: String::new(),
            slskd_url: "http://127.0.0.1:5030".into(),
            slskd_api_key: String::new(),
            close_to_tray: true,
            start_hidden: false,
            cover_theme: true,
            show_queue: false,
        }
    }
}

fn home() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("."))
}

pub fn config_dir() -> PathBuf {
    dirs::config_dir().unwrap_or_else(home).join("ponos")
}

pub fn data_dir() -> PathBuf {
    dirs::data_dir().unwrap_or_else(home).join("ponos")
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
        ponos_core::files::write_atomic(&config_path(), &bytes)
    }

    pub fn needs_restart(&self, running: &DesktopConfig) -> bool {
        let server = |config: &DesktopConfig| {
            (
                config.use_remote,
                config.remote_url.clone(),
                config.port,
                config.lan_access,
                config.music_dir.clone(),
                config.downloads_dir.clone(),
                config.musicbrainz_enabled,
                (config.qbit_url.clone(), config.qbit_username.clone(), config.qbit_password.clone()),
                (config.slskd_url.clone(), config.slskd_api_key.clone()),
            )
        };
        server(self) != server(running)
    }
}

pub fn bundled(name: &str) -> String {
    let file = if cfg!(windows) { format!("{name}.exe") } else { name.to_string() };
    if let Ok(executable) = std::env::current_exe()
        && let Some(directory) = executable.parent()
    {
        for candidate in [directory.join(&file), directory.join("bin").join(&file)] {
            if candidate.is_file() {
                return candidate.to_string_lossy().into_owned();
            }
        }
    }
    let variable = format!("PONOS_{}", name.to_uppercase().replace('-', "_"));
    std::env::var(variable).unwrap_or(file)
}
