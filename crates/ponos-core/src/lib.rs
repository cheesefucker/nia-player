pub mod artist_info;
pub mod artist_photos;
pub mod artist_top;
pub mod bencode;
pub mod config;
pub mod covers;
pub mod cue;
pub mod db;
pub mod downloads;
pub mod files;
pub mod http;
pub mod library_build;
pub mod library_import;
pub mod musicbrainz;
pub mod process;
pub mod scanner;
pub mod sources;
pub mod tags;
pub mod textfix;
pub mod ytmusic;

#[derive(Debug, thiserror::Error)]
#[error("{0}")]
pub struct BadRequest(pub String);

pub fn start() -> anyhow::Result<()> {
    db::init_db()?;
    let settings = config::settings();
    let _ = std::fs::create_dir_all(settings.torrents_dir());
    if settings.scan_on_startup {
        scanner::scan_in_background(false);
    }
    sources::youtube::recover_interrupted();
    sources::register();
    sources::engine::start();
    downloads::start();
    Ok(())
}
