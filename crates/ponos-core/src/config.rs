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
    pub slskd_url: String,
    pub slskd_api_key: String,
    pub ffmpeg: String,
    pub yt_dlp: String,
    pub lan_open: bool,
}

static SETTINGS: OnceLock<Settings> = OnceLock::new();

static DEVICE_ID: OnceLock<String> = OnceLock::new();

fn text(name: &str, default: &str) -> String {
    env::var(format!("PONOS_{name}")).unwrap_or_else(|_| default.to_string())
}

fn home_dir() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("."))
}

fn path(name: &str, fallback: impl FnOnce() -> PathBuf) -> PathBuf {
    match env::var(format!("PONOS_{name}")) {
        Ok(raw) if !raw.trim().is_empty() => PathBuf::from(raw),
        Err(_) => fallback(),
        Ok(_) => fallback(),
    }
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
            music_dir: path("MUSIC_DIR", || dirs::audio_dir().unwrap_or_else(|| home_dir().join("Music"))),
            data_dir: path("DATA_DIR", || dirs::data_dir().unwrap_or_else(home_dir).join("ponos")),
            downloads_dir: path("DOWNLOADS_DIR", || dirs::download_dir().unwrap_or_else(|| home_dir().join("Downloads"))),
            frontend_dir: PathBuf::from(text("FRONTEND_DIR", "frontend/dist")),
            scan_on_startup: flag("SCAN_ON_STARTUP", true),
            musicbrainz_enabled: flag("MUSICBRAINZ_ENABLED", true),
            serve_frontend: flag("SERVE_FRONTEND", true),
            slskd_url: text("SLSKD_URL", "http://127.0.0.1:5030"),
            slskd_api_key: text("SLSKD_API_KEY", ""),
            ffmpeg: text("FFMPEG", "ffmpeg"),
            yt_dlp: text("YT_DLP", "yt-dlp"),
            lan_open: flag("LAN_OPEN", false),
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

pub fn device_id() -> String {
    DEVICE_ID
        .get_or_init(|| {
            let directory = settings().data_dir.clone();
            let path = directory.join("id");
            if let Ok(raw) = std::fs::read_to_string(&path) {
                let trimmed = raw.trim().to_string();
                if !trimmed.is_empty() {
                    return trimmed;
                }
            }
            let generated = uuid::Uuid::new_v4().to_string();
            let _ = std::fs::create_dir_all(&directory);
            let _ = std::fs::write(&path, format!("{generated}\n"));
            log::info!("config: generated device id {generated}");
            generated
        })
        .clone()
}
