use std::collections::HashMap;
use std::time::Duration;

use zbus::object_server::SignalEmitter;
use zbus::zvariant::{ObjectPath, OwnedValue, Value};

use crate::api::Api;
use crate::player::{Player, Repeat};
use crate::shell::{Signal, Signals};

const PATH: &str = "/org/mpris/MediaPlayer2";

struct Root {
    signals: Signals,
}

#[zbus::interface(name = "org.mpris.MediaPlayer2")]
impl Root {
    fn raise(&self) {
        log::info!("mpris: raise");
        self.signals.send(Signal::Show);
    }

    fn quit(&self) {
        self.signals.send(Signal::Quit);
    }

    #[zbus(property)]
    fn can_quit(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_raise(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn has_track_list(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn identity(&self) -> String {
        "ponos".into()
    }

    #[zbus(property)]
    fn desktop_entry(&self) -> String {
        "ponos".into()
    }

    #[zbus(property)]
    fn supported_uri_schemes(&self) -> Vec<String> {
        Vec::new()
    }

    #[zbus(property)]
    fn supported_mime_types(&self) -> Vec<String> {
        Vec::new()
    }
}

struct MediaPlayer {
    player: Player,
    api: Api,
}

fn track_path(key: &str) -> String {
    let safe: String = key.chars().map(|ch| if ch.is_ascii_alphanumeric() { ch } else { '_' }).collect();
    format!("/org/ponos/track/{safe}")
}

fn owned(value: Value<'_>) -> Option<OwnedValue> {
    OwnedValue::try_from(value).ok()
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl MediaPlayer {
    fn next(&self) {
        self.player.next();
    }

    fn previous(&self) {
        self.player.previous();
    }

    fn pause(&self) {
        self.player.pause();
    }

    fn play_pause(&self) {
        self.player.toggle();
    }

    fn stop(&self) {
        self.player.pause();
    }

    fn play(&self) {
        self.player.play();
    }

    fn seek(&self, offset: i64) {
        let target = self.player.position() + offset as f64 / 1_000_000.0;
        self.player.seek(target.max(0.0));
    }

    fn set_position(&self, _track_id: ObjectPath<'_>, position: i64) {
        self.player.seek(position as f64 / 1_000_000.0);
    }

    fn open_uri(&self, _uri: String) {}

    #[zbus(property)]
    fn playback_status(&self) -> String {
        let (playing, has_track) = self.player.with(|state| (state.playing, state.current().is_some()));
        match (playing, has_track) {
            (true, _) => "Playing".into(),
            (false, true) => "Paused".into(),
            _ => "Stopped".into(),
        }
    }

    #[zbus(property)]
    fn loop_status(&self) -> String {
        match self.player.with(|state| state.repeat) {
            Repeat::Off => "None".into(),
            Repeat::All => "Playlist".into(),
            Repeat::One => "Track".into(),
        }
    }

    #[zbus(property)]
    fn set_loop_status(&mut self, status: String) {
        let target = match status.as_str() {
            "Track" => Repeat::One,
            "Playlist" => Repeat::All,
            _ => Repeat::Off,
        };
        for _ in 0..3 {
            if self.player.with(|state| state.repeat) == target {
                return;
            }
            self.player.cycle_repeat();
        }
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn set_rate(&mut self, _rate: f64) {}

    #[zbus(property)]
    fn minimum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn maximum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn shuffle(&self) -> bool {
        self.player.with(|state| state.shuffle)
    }

    #[zbus(property)]
    fn set_shuffle(&mut self, enabled: bool) {
        if self.player.with(|state| state.shuffle) != enabled {
            self.player.toggle_shuffle();
        }
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, OwnedValue> {
        let mut metadata = HashMap::new();
        let Some(track) = self.player.current() else {
            if let Some(path) = owned(Value::from(ObjectPath::from_static_str_unchecked("/org/mpris/MediaPlayer2/TrackList/NoTrack"))) {
                metadata.insert("mpris:trackid".to_string(), path);
            }
            return metadata;
        };
        if let Some(path) = ObjectPath::try_from(track_path(&track.key())).ok().and_then(|path| owned(Value::from(path))) {
            metadata.insert("mpris:trackid".to_string(), path);
        }
        let mut insert = |key: &str, value: Value<'_>| {
            if let Some(value) = owned(value) {
                metadata.insert(key.to_string(), value);
            }
        };
        insert("xesam:title", Value::from(track.title.clone()));
        insert("xesam:artist", Value::from(vec![track.artist.clone()]));
        insert("xesam:album", Value::from(track.album.clone()));
        if !track.album_artist.is_empty() {
            insert("xesam:albumArtist", Value::from(vec![track.album_artist.clone()]));
        }
        if let Some(number) = track.track_no {
            insert("xesam:trackNumber", Value::from(number as i32));
        }
        if let Some(duration) = track.duration {
            insert("mpris:length", Value::from((duration * 1_000_000.0) as i64));
        }
        if let Some(cover) = track.cover() {
            insert("mpris:artUrl", Value::from(self.api.url(&cover)));
        }
        metadata
    }

    #[zbus(property)]
    fn volume(&self) -> f64 {
        self.player.with(|state| state.volume) as f64
    }

    #[zbus(property)]
    fn set_volume(&mut self, volume: f64) {
        self.player.set_volume(volume as f32);
    }

    #[zbus(property(emits_changed_signal = "false"))]
    fn position(&self) -> i64 {
        (self.player.position() * 1_000_000.0) as i64
    }

    #[zbus(property)]
    fn can_go_next(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_go_previous(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_play(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_pause(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_seek(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_control(&self) -> bool {
        true
    }

    #[zbus(signal)]
    async fn seeked(emitter: &SignalEmitter<'_>, position: i64) -> zbus::Result<()>;
}

async fn serve(player: Player, api: Api, signals: Signals) -> zbus::Result<()> {
    let connection = zbus::connection::Builder::session()?
        .name(format!("org.mpris.MediaPlayer2.ponos.instance{}", std::process::id()))?
        .serve_at(PATH, Root { signals })?
        .serve_at(PATH, MediaPlayer { player: player.clone(), api })?
        .build()
        .await?;
    let reference = connection.object_server().interface::<_, MediaPlayer>(PATH).await?;
    let mut last = (u64::MAX, false, String::new());
    let mut last_position = 0.0f64;
    loop {
        tokio::time::sleep(Duration::from_millis(400)).await;
        let (revision, playing, key) = player.with(|state| (state.revision, state.playing, state.current().map(|track| track.key()).unwrap_or_default()));
        let position = player.position();
        let current = (revision, playing, key);
        let emitter = reference.signal_emitter();
        if current != last {
            let interface = reference.get().await;
            let _ = interface.playback_status_changed(emitter).await;
            let _ = interface.metadata_changed(emitter).await;
            let _ = interface.volume_changed(emitter).await;
            let _ = interface.shuffle_changed(emitter).await;
            let _ = interface.loop_status_changed(emitter).await;
            last = current;
        }
        let expected = if playing { last_position + 0.4 } else { last_position };
        if (position - expected).abs() > 1.5 {
            let _ = MediaPlayer::seeked(emitter, (position * 1_000_000.0) as i64).await;
        }
        last_position = position;
    }
}

pub fn spawn(player: Player, api: Api, signals: Signals) {
    std::thread::Builder::new()
        .name("mpris".into())
        .spawn(move || {
            let runtime = match tokio::runtime::Builder::new_current_thread().enable_all().build() {
                Ok(runtime) => runtime,
                Err(error) => {
                    log::warn!("mpris runtime: {error}");
                    return;
                }
            };
            if let Err(error) = runtime.block_on(serve(player, api, signals)) {
                log::warn!("mpris unavailable: {error}");
            }
        })
        .expect("mpris thread");
}
