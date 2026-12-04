pub mod engine;
pub mod slskd;
pub mod soulseek;
pub mod torrents;
pub mod youtube;

pub fn register() {
    crate::downloads::register_syncer(torrents::sync);
    crate::downloads::register_syncer(soulseek::sync);
}
