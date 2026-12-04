use std::env;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

#[derive(Debug, Clone)]
pub struct Settings {
    pub music_dir: PathBuf,
    pub data_dir: PathBuf,
    pub downloads_dir: PathBuf,
    pub frontend_dir: PathBuf,
    pub scan_on_startup: bool,
    pub musicbrainz_enabled: bool,
    pub serve_frontend: bool,
    pub qbit_url: String,
    pub qbit_username: String,
    pub qbit_password: String,
    pub slskd_url: String,
    pub slskd_api_key: String,
    pub ffmpeg: String,
    pub yt_dlp: String,
}

static SETTINGS: OnceLock<Settings> = OnceLock::new();

fn text(name: &str, default: &str) -> String {
    env::var(format!("PONOS_{name}")).unwrap_or_else(|_| default.to_string())
}

fn flag(name: &str, default: bool) -> bool {
    match env::var(format!("PONOS_{name}")) {
        Ok(raw) => matches!(raw.trim().to_ascii_lowercase().as_str(), "1" | "true" | "yes" | "on"),
        Err(_) => default,
    }
}

impl Settings {
    pub fn from_env() -> Settings {
        let _ = dotenvy::dotenv();
        Settings {
            music_dir: PathBuf::from(text("MUSIC_DIR", "/mnt/data/music")),
            data_dir: PathBuf::from(text("DATA_DIR", "data")),
            downloads_dir: PathBuf::from(text("DOWNLOADS_DIR", "/mnt/data/downloads")),
            frontend_dir: PathBuf::from(text("FRONTEND_DIR", "frontend/dist")),
            scan_on_startup: flag("SCAN_ON_STARTUP", true),
            musicbrainz_enabled: flag("MUSICBRAINZ_ENABLED", true),
            serve_frontend: flag("SERVE_FRONTEND", true),
            qbit_url: text("QBIT_URL", "http://127.0.0.1:8766"),
            qbit_username: text("QBIT_USERNAME", "ponos"),
            qbit_password: text("QBIT_PASSWORD", ""),
            slskd_url: text("SLSKD_URL", "http://127.0.0.1:5030"),
            slskd_api_key: text("SLSKD_API_KEY", ""),
            ffmpeg: text("FFMPEG", "ffmpeg"),
            yt_dlp: text("YT_DLP", "yt-dlp"),
        }
    }

    pub fn db_path(&self) -> PathBuf {
        self.data_dir.join("ponos.db")
    }

    pub fn torrents_dir(&self) -> PathBuf {
        self.downloads_dir.join("torrents")
    }

    pub fn soulseek_dir(&self) -> PathBuf {
        self.downloads_dir.join("soulseek")
    }

    pub fn segments_dir(&self) -> PathBuf {
        self.data_dir.join("cache").join("segments")
    }

    pub fn covers_dir(&self) -> PathBuf {
        self.data_dir.join("covers")
    }

    pub fn is_inside_music(&self, path: &Path) -> bool {
        path.to_string_lossy().starts_with(self.music_dir.to_string_lossy().as_ref())
    }
}

pub fn init(settings: Settings) {
    let _ = SETTINGS.set(settings);
}

pub fn settings() -> &'static Settings {
    SETTINGS.get_or_init(Settings::from_env)
}
