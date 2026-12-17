use std::collections::VecDeque;
use std::io::Read;
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SizedSample};
use parking_lot::{Condvar, Mutex};
use rand::seq::SliceRandom;
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::api::{Api, Radio, Track};
use nia_core::ytmusic::RadioMood;

const ANALYSIS: usize = 4096;
const BUFFER_SECONDS: usize = 3;
const MAX_FAILURES: u32 = 3;

enum PlaySource {
    Url(String),
    Video(String),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum Repeat {
    #[default]
    Off,
    All,
    One,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct PlayerState {
    pub queue: Vec<Track>,
    pub index: Option<usize>,
    pub shuffle: bool,
    pub repeat: Repeat,
    pub quality: String,
    pub volume: f32,
    pub offset: f64,
    #[serde(skip)]
    pub playing: bool,
    #[serde(skip)]
    pub active: bool,
    #[serde(skip)]
    pub error: Option<String>,
    #[serde(skip)]
    pub failures: u32,
    #[serde(skip)]
    pub revision: u64,
    #[serde(skip)]
    pub radio: Option<RadioSession>,
}

#[derive(Debug, Clone)]
pub struct RadioSession {
    pub video_id: String,
    pub moods: Vec<RadioMood>,
    pub mood: String,
}

#[derive(Debug, Clone)]
pub struct RadioSettings {
    pub default_mood: String,
    pub blend: bool,
    pub artist_limit: usize,
    pub spread: bool,
    pub drift: bool,
}

impl RadioSettings {
    fn body(&self) -> serde_json::Value {
        json!({
            "default_mood": self.default_mood,
            "blend": self.blend,
            "artist_limit": self.artist_limit,
            "spread": self.spread,
            "drift": self.drift,
        })
    }
}

impl PlayerState {
    pub fn current(&self) -> Option<&Track> {
        self.index.and_then(|index| self.queue.get(index))
    }
}

struct Audio {
    samples: VecDeque<f32>,
    analysis: Vec<f32>,
    analysis_at: usize,
    generation: u64,
    consumed: u64,
    produced: u64,
    finished: bool,
    paused: bool,
    gain: f32,
}

struct Inner {
    api: Api,
    ffmpeg: String,
    state_path: std::path::PathBuf,
    state: Mutex<PlayerState>,
    audio: Mutex<Audio>,
    space: Condvar,
    rate: Mutex<u32>,
    channels: Mutex<u16>,
    output_error: Mutex<Option<String>>,
    ctx: Mutex<Option<egui::Context>>,
}

#[derive(Clone)]
pub struct Player {
    inner: Arc<Inner>,
}

impl Player {
    pub fn new(api: Api, ffmpeg: String, state_path: std::path::PathBuf) -> Player {
        let mut state: PlayerState = std::fs::read(&state_path).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default();
        if state.quality.is_empty() {
            state.quality = "original".into();
        }
        if state.volume <= 0.0 || state.volume > 1.0 {
            state.volume = 0.8;
        }
        if state.index.is_some_and(|index| index >= state.queue.len()) {
            state.index = None;
        }
        let gain = state.volume * state.volume;
        let inner = Arc::new(Inner {
            api,
            ffmpeg,
            state_path,
            state: Mutex::new(state),
            audio: Mutex::new(Audio {
                samples: VecDeque::new(),
                analysis: vec![0.0; ANALYSIS],
                analysis_at: 0,
                generation: 0,
                consumed: 0,
                produced: 0,
                finished: false,
                paused: true,
                gain,
            }),
            space: Condvar::new(),
            rate: Mutex::new(48000),
            channels: Mutex::new(2),
            output_error: Mutex::new(None),
            ctx: Mutex::new(None),
        });
        let player = Player { inner };
        player.start_output();
        let supervisor = player.clone();
        std::thread::Builder::new().name("player".into()).spawn(move || supervisor.supervise()).expect("player thread");
        let linker = player.clone();
        std::thread::Builder::new().name("ytm-links".into()).spawn(move || linker.fill_ytm_links()).expect("ytm links thread");
        player
    }

    fn fill_ytm_links(&self) {
        let mut missing: Vec<String> = self
            .inner
            .state
            .lock()
            .queue
            .iter()
            .filter(|track| track.is_youtube() && track.ytm_album_id.is_none() && track.ytm_artist_id.is_none())
            .filter_map(|track| track.video_id.clone())
            .collect();
        missing.sort();
        missing.dedup();
        for video_id in missing {
            match nia_core::sources::youtube::track_links(&video_id) {
                Ok((album, artist)) if album.is_some() || artist.is_some() => {
                    let mut state = self.inner.state.lock();
                    for track in state.queue.iter_mut().filter(|track| track.is_youtube() && track.video_id.as_deref() == Some(video_id.as_str())) {
                        track.ytm_album_id = track.ytm_album_id.take().or_else(|| album.clone());
                        track.ytm_artist_id = track.ytm_artist_id.take().or_else(|| artist.clone());
                    }
                    state.revision += 1;
                }
                Ok(_) => {}
                Err(error) => log::warn!("ytm links {video_id}: {error:#}"),
            }
        }
    }

    pub fn attach(&self, ctx: &egui::Context) {
        *self.inner.ctx.lock() = Some(ctx.clone());
    }

    fn repaint(&self) {
        if let Some(ctx) = self.inner.ctx.lock().as_ref() {
            ctx.request_repaint();
        }
    }

    fn start_output(&self) {
        let (ready_tx, ready_rx) = std::sync::mpsc::channel();
        let player = self.clone();
        std::thread::Builder::new()
            .name("audio-output".into())
            .spawn(move || {
                let stream = match player.open_stream() {
                    Ok(stream) => stream,
                    Err(error) => {
                        log::error!("audio output: {error:#}");
                        *player.inner.output_error.lock() = Some(format!("{error:#}"));
                        let _ = ready_tx.send(());
                        return;
                    }
                };
                let _ = ready_tx.send(());
                let _keep = stream;
                loop {
                    std::thread::park();
                }
            })
            .expect("audio thread");
        let _ = ready_rx.recv_timeout(Duration::from_secs(5));
    }

    fn open_stream(&self) -> anyhow::Result<cpal::Stream> {
        let host = cpal::default_host();
        let device = host.default_output_device().ok_or_else(|| anyhow::anyhow!(crate::i18n::t("нет устройства вывода звука")))?;
        let supported = device.default_output_config()?;
        let format = supported.sample_format();
        let config: cpal::StreamConfig = supported.into();
        *self.inner.rate.lock() = config.sample_rate;
        *self.inner.channels.lock() = config.channels;
        let stream = match format {
            cpal::SampleFormat::F32 => self.build::<f32>(&device, &config)?,
            cpal::SampleFormat::I16 => self.build::<i16>(&device, &config)?,
            cpal::SampleFormat::I32 => self.build::<i32>(&device, &config)?,
            cpal::SampleFormat::U16 => self.build::<u16>(&device, &config)?,
            other => anyhow::bail!(crate::i18n::tf("формат вывода {} не поддерживается", &[&other])),
        };
        stream.play()?;
        Ok(stream)
    }

    fn build<T: SizedSample + FromSample<f32>>(&self, device: &cpal::Device, config: &cpal::StreamConfig) -> anyhow::Result<cpal::Stream> {
        let inner = self.inner.clone();
        let channels = config.channels as usize;
        let stream = device.build_output_stream(
            *config,
            move |output: &mut [T], _: &cpal::OutputCallbackInfo| {
                let mut audio = inner.audio.lock();
                if audio.paused || audio.samples.is_empty() {
                    for sample in output.iter_mut() {
                        *sample = T::from_sample(0.0f32);
                    }
                    return;
                }
                let gain = audio.gain;
                let mut consumed = 0u64;
                for frame in output.chunks_mut(channels) {
                    if audio.samples.len() < channels {
                        for sample in frame.iter_mut() {
                            *sample = T::from_sample(0.0f32);
                        }
                        break;
                    }
                    let mut mono = 0.0f32;
                    for sample in frame.iter_mut() {
                        let raw = audio.samples.pop_front().unwrap_or(0.0);
                        mono += raw;
                        *sample = T::from_sample(raw * gain);
                    }
                    let at = audio.analysis_at;
                    audio.analysis[at] = mono / channels as f32;
                    audio.analysis_at = (at + 1) % ANALYSIS;
                    consumed += 1;
                }
                audio.consumed += consumed;
                drop(audio);
                inner.space.notify_all();
            },
            |error| log::warn!("audio stream: {error}"),
            None,
        )?;
        Ok(stream)
    }

    pub fn output_error(&self) -> Option<String> {
        self.inner.output_error.lock().clone()
    }

    pub fn with<R>(&self, read: impl FnOnce(&PlayerState) -> R) -> R {
        read(&self.inner.state.lock())
    }

    pub fn current(&self) -> Option<Track> {
        self.inner.state.lock().current().cloned()
    }

    pub fn is_playing(&self) -> bool {
        self.inner.state.lock().playing
    }

    pub fn position(&self) -> f64 {
        let offset = self.inner.state.lock().offset;
        let rate = *self.inner.rate.lock() as f64;
        let audio = self.inner.audio.lock();
        if audio.generation == 0 {
            return offset;
        }
        offset + audio.consumed as f64 / rate
    }

    pub fn is_buffering(&self) -> bool {
        let state = self.inner.state.lock();
        if !state.playing {
            return false;
        }
        let audio = self.inner.audio.lock();
        audio.produced == 0 && !audio.finished
    }

    pub fn spectrum_samples(&self, target: &mut Vec<f32>) {
        let audio = self.inner.audio.lock();
        target.clear();
        target.extend_from_slice(&audio.analysis[audio.analysis_at..]);
        target.extend_from_slice(&audio.analysis[..audio.analysis_at]);
    }

    pub fn sample_rate(&self) -> u32 {
        *self.inner.rate.lock()
    }

    fn bump(state: &mut PlayerState) {
        state.revision += 1;
    }

    fn launch(&self, state: &mut PlayerState, offset: f64) {
        let Some(track) = state.current().cloned() else {
            self.halt(state);
            return;
        };
        let source = match (&track.video_id, track.is_youtube()) {
            (Some(video_id), true) => PlaySource::Video(video_id.clone()),
            _ => PlaySource::Url(self.inner.api.url(&track.stream_path(&state.quality))),
        };
        let generation = {
            let mut audio = self.inner.audio.lock();
            audio.generation += 1;
            audio.samples.clear();
            audio.consumed = 0;
            audio.produced = 0;
            audio.finished = false;
            audio.paused = false;
            audio.analysis.iter_mut().for_each(|sample| *sample = 0.0);
            audio.generation
        };
        self.inner.space.notify_all();
        state.offset = offset.max(0.0);
        state.playing = true;
        state.active = true;
        state.error = None;
        Self::bump(state);
        let player = self.clone();
        let start = state.offset;
        std::thread::Builder::new().name("decoder".into()).spawn(move || player.decode(generation, source, start)).expect("decoder thread");
        self.repaint();
    }

    fn halt(&self, state: &mut PlayerState) {
        {
            let mut audio = self.inner.audio.lock();
            audio.generation += 1;
            audio.samples.clear();
            audio.paused = true;
            audio.finished = false;
            audio.consumed = 0;
        }
        self.inner.space.notify_all();
        state.playing = false;
        state.active = false;
        Self::bump(state);
        self.repaint();
    }

    fn decode(&self, generation: u64, source: PlaySource, start: f64) {
        let (url, headers) = match source {
            PlaySource::Url(url) => (url, Vec::new()),
            PlaySource::Video(video_id) => match nia_core::sources::youtube::resolve_stream(&video_id) {
                Ok(info) => (info.url, info.headers),
                Err(error) => {
                    let detail = format!("{error:#}");
                    self.fail(generation, crate::i18n::tf("YouTube: {}", &[&detail]));
                    return;
                }
            },
        };
        let rate = *self.inner.rate.lock();
        let channels = *self.inner.channels.lock() as usize;
        let mut command = nia_core::process::command(&self.inner.ffmpeg);
        command.args(["-nostdin", "-hide_banner", "-loglevel", "error"]);
        if url.starts_with("http") {
            command.args(["-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5"]);
        }
        if !headers.is_empty() {
            let text = headers.iter().map(|(name, value)| format!("{name}: {value}")).collect::<Vec<String>>().join("\r\n");
            command.args(["-headers", &text]);
        }
        if start > 0.05 {
            command.args(["-ss", &format!("{start:.3}")]);
        }
        command.args(["-i", &url, "-vn", "-f", "f32le", "-ac", &channels.to_string(), "-ar", &rate.to_string(), "-"]);
        command.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped());
        let mut child = match command.spawn() {
            Ok(child) => child,
            Err(error) => {
                self.fail(generation, crate::i18n::tf("не удалось запустить ffmpeg ({}): {}", &[&self.inner.ffmpeg, &error]));
                return;
            }
        };
        let mut stderr = child.stderr.take();
        let errors = std::thread::spawn(move || {
            let mut text = String::new();
            if let Some(stderr) = stderr.as_mut() {
                let _ = stderr.read_to_string(&mut text);
            }
            text
        });
        let Some(mut stdout) = child.stdout.take() else {
            return;
        };
        let capacity = rate as usize * channels * BUFFER_SECONDS;
        let mut buffer = vec![0u8; 64 * 1024];
        let mut carry: Vec<u8> = Vec::with_capacity(4);
        let mut cancelled = false;
        loop {
            let read = match stdout.read(&mut buffer) {
                Ok(0) | Err(_) => break,
                Ok(read) => read,
            };
            let mut bytes = std::mem::take(&mut carry);
            bytes.extend_from_slice(&buffer[..read]);
            let whole = bytes.len() / 4 * 4;
            carry.extend_from_slice(&bytes[whole..]);
            let mut audio = self.inner.audio.lock();
            while audio.generation == generation && audio.samples.len() > capacity {
                self.inner.space.wait_for(&mut audio, Duration::from_millis(250));
            }
            if audio.generation != generation {
                cancelled = true;
                break;
            }
            audio.samples.extend(bytes[..whole].as_chunks::<4>().0.iter().map(|chunk| f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]])));
            audio.produced += (whole / 4 / channels) as u64;
        }
        if cancelled {
            let _ = child.kill();
            let _ = child.wait();
            return;
        }
        let status = child.wait();
        let message = errors.join().unwrap_or_default();
        let mut audio = self.inner.audio.lock();
        if audio.generation != generation {
            return;
        }
        audio.finished = true;
        let produced = audio.produced;
        drop(audio);
        if produced == 0 {
            let reason = message.lines().last().unwrap_or("").trim().to_string();
            let reason = if reason.is_empty() { format!("ffmpeg: {:?}", status.map(|status| status.code())) } else { reason };
            self.fail(generation, reason);
        }
    }

    fn fail(&self, generation: u64, message: String) {
        log::warn!("playback failed: {message}");
        let mut state = self.inner.state.lock();
        if self.inner.audio.lock().generation != generation {
            return;
        }
        state.error = Some(message);
        state.failures += 1;
        Self::bump(&mut state);
        if state.failures >= MAX_FAILURES {
            self.halt(&mut state);
            return;
        }
        self.advance(&mut state, true);
    }

    fn supervise(&self) {
        let mut last_save = Instant::now();
        let mut saved_revision = u64::MAX;
        loop {
            std::thread::sleep(Duration::from_millis(100));
            let ended = {
                let state = self.inner.state.lock();
                let audio = self.inner.audio.lock();
                state.playing && state.active && audio.finished && audio.produced > 0 && audio.samples.len() < 64
            };
            if ended {
                let mut state = self.inner.state.lock();
                state.failures = 0;
                if state.repeat == Repeat::One {
                    self.launch(&mut state, 0.0);
                } else {
                    self.advance(&mut state, true);
                }
            }
            if last_save.elapsed() > Duration::from_secs(5) {
                last_save = Instant::now();
                let revision = self.inner.state.lock().revision;
                if revision != saved_revision || self.is_playing() {
                    saved_revision = revision;
                    self.save();
                }
            }
        }
    }

    pub fn save(&self) {
        let position = self.position();
        let mut snapshot = self.inner.state.lock().clone();
        snapshot.offset = position;
        if let Some(parent) = self.inner.state_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(bytes) = serde_json::to_vec(&snapshot) {
            let _ = nia_core::files::write_atomic(&self.inner.state_path, &bytes);
        }
    }

    fn advance(&self, state: &mut PlayerState, automatic: bool) {
        let Some(index) = state.index else {
            self.halt(state);
            return;
        };
        if index + 1 < state.queue.len() {
            state.index = Some(index + 1);
            self.launch(state, 0.0);
            return;
        }
        if state.repeat == Repeat::All && !state.queue.is_empty() {
            state.index = Some(0);
            self.launch(state, 0.0);
            return;
        }
        if automatic {
            state.offset = 0.0;
            self.halt(state);
            return;
        }
        self.halt(state);
    }

    pub fn play_tracks(&self, tracks: Vec<Track>, start: usize) {
        if tracks.is_empty() {
            return;
        }
        let mut state = self.inner.state.lock();
        state.queue = tracks;
        state.radio = None;
        state.index = Some(start.min(state.queue.len() - 1));
        state.failures = 0;
        if state.shuffle {
            let index = state.index.unwrap_or(0);
            let current = state.queue.remove(index);
            state.queue.shuffle(&mut rand::rng());
            state.queue.insert(0, current);
            state.index = Some(0);
        }
        self.launch(&mut state, 0.0);
    }

    pub fn play_shuffled(&self, mut tracks: Vec<Track>) {
        tracks.shuffle(&mut rand::rng());
        self.play_tracks(tracks, 0);
    }

    pub fn jump(&self, index: usize) {
        let mut state = self.inner.state.lock();
        if index < state.queue.len() {
            state.index = Some(index);
            state.failures = 0;
            self.launch(&mut state, 0.0);
        }
    }

    pub fn toggle(&self) {
        let mut state = self.inner.state.lock();
        if state.current().is_none() {
            return;
        }
        if !state.active {
            let offset = state.offset;
            self.launch(&mut state, offset);
            return;
        }
        state.playing = !state.playing;
        self.inner.audio.lock().paused = !state.playing;
        Self::bump(&mut state);
        self.repaint();
    }

    #[cfg(target_os = "linux")]
    pub fn pause(&self) {
        let mut state = self.inner.state.lock();
        if state.playing {
            state.playing = false;
            self.inner.audio.lock().paused = true;
            Self::bump(&mut state);
            self.repaint();
        }
    }

    #[cfg(target_os = "linux")]
    pub fn play(&self) {
        let playing = self.inner.state.lock().playing;
        if !playing {
            self.toggle();
        }
    }

    pub fn next(&self) {
        let mut state = self.inner.state.lock();
        state.failures = 0;
        self.advance(&mut state, false);
    }

    pub fn previous(&self) {
        let position = self.position();
        let mut state = self.inner.state.lock();
        state.failures = 0;
        match state.index {
            Some(index) if position < 3.0 && index > 0 => {
                state.index = Some(index - 1);
                self.launch(&mut state, 0.0);
            }
            Some(_) => self.launch(&mut state, 0.0),
            None => {}
        }
    }

    pub fn seek(&self, seconds: f64) {
        let mut state = self.inner.state.lock();
        if state.current().is_none() {
            return;
        }
        let was_playing = state.playing || !state.active;
        self.launch(&mut state, seconds);
        if !was_playing {
            state.playing = false;
            self.inner.audio.lock().paused = true;
        }
    }

    pub fn set_volume(&self, volume: f32) {
        let volume = volume.clamp(0.0, 1.0);
        self.inner.audio.lock().gain = volume * volume;
        let mut state = self.inner.state.lock();
        state.volume = volume;
        Self::bump(&mut state);
    }

    pub fn set_quality(&self, quality: &str) {
        let position = self.position();
        let mut state = self.inner.state.lock();
        if state.quality == quality {
            return;
        }
        state.quality = quality.to_string();
        let local = state.current().is_some_and(|track| !track.is_youtube());
        if state.active && state.playing && local {
            self.launch(&mut state, position);
        }
        Self::bump(&mut state);
    }

    pub fn toggle_shuffle(&self) {
        let mut state = self.inner.state.lock();
        state.shuffle = !state.shuffle;
        if state.shuffle {
            let from = state.index.map(|index| index + 1).unwrap_or(0);
            if from < state.queue.len() {
                state.queue[from..].shuffle(&mut rand::rng());
            }
        }
        Self::bump(&mut state);
    }

    pub fn cycle_repeat(&self) {
        let mut state = self.inner.state.lock();
        state.repeat = match state.repeat {
            Repeat::Off => Repeat::All,
            Repeat::All => Repeat::One,
            Repeat::One => Repeat::Off,
        };
        Self::bump(&mut state);
    }

    pub fn enqueue(&self, tracks: Vec<Track>) {
        let mut state = self.inner.state.lock();
        let empty = state.current().is_none();
        state.queue.extend(tracks);
        if empty && !state.queue.is_empty() {
            let start = state.index.map(|index| index + 1).unwrap_or(0).min(state.queue.len() - 1);
            state.index = Some(start);
            self.launch(&mut state, 0.0);
            return;
        }
        Self::bump(&mut state);
    }

    pub fn play_next(&self, tracks: Vec<Track>) {
        let mut state = self.inner.state.lock();
        if state.current().is_none() {
            drop(state);
            self.play_tracks(tracks, 0);
            return;
        }
        let at = state.index.map(|index| index + 1).unwrap_or(0);
        for (offset, track) in tracks.into_iter().enumerate() {
            state.queue.insert(at + offset, track);
        }
        Self::bump(&mut state);
    }

    pub fn remove(&self, index: usize) {
        let mut state = self.inner.state.lock();
        if index >= state.queue.len() {
            return;
        }
        let current = state.index;
        state.queue.remove(index);
        match current {
            Some(playing) if playing == index => {
                if state.queue.is_empty() {
                    state.index = None;
                    self.halt(&mut state);
                    return;
                }
                state.index = Some(playing.min(state.queue.len() - 1));
                if state.active {
                    self.launch(&mut state, 0.0);
                    return;
                }
            }
            Some(playing) if playing > index => state.index = Some(playing - 1),
            _ => {}
        }
        Self::bump(&mut state);
    }

    pub fn move_track(&self, from: usize, to: usize) {
        let mut state = self.inner.state.lock();
        if from >= state.queue.len() || to >= state.queue.len() || from == to {
            return;
        }
        let track = state.queue.remove(from);
        state.queue.insert(to, track);
        if let Some(playing) = state.index {
            state.index = Some(if playing == from {
                to
            } else if from < playing && to >= playing {
                playing - 1
            } else if from > playing && to <= playing {
                playing + 1
            } else {
                playing
            });
        }
        Self::bump(&mut state);
    }

    pub fn clear_upcoming(&self) {
        let mut state = self.inner.state.lock();
        if let Some(index) = state.index {
            state.queue.truncate(index + 1);
        } else {
            state.queue.clear();
        }
        Self::bump(&mut state);
    }

    pub fn start_radio(&self, seed: Track, settings: RadioSettings) -> anyhow::Result<()> {
        let mut body = settings.body();
        match (&seed.video_id, seed.is_youtube()) {
            (Some(video_id), true) => body["video_id"] = json!(video_id),
            _ => body["track_id"] = json!(seed.id),
        }
        let radio: Radio = self.inner.api.post("/api/radio", Some(body))?;
        let session = Self::session(&radio);
        let mut state = self.inner.state.lock();
        let playing_seed = state.current().is_some_and(|track| track.key() == seed.key());
        let mut tracks: Vec<Track> = radio.tracks.into_iter().filter(|track| track.key() != seed.key()).collect();
        if playing_seed {
            let index = state.index.unwrap_or(0);
            state.queue.truncate(index + 1);
            state.queue.append(&mut tracks);
            state.radio = session;
            Self::bump(&mut state);
            return Ok(());
        }
        tracks.insert(0, seed);
        state.queue = tracks;
        state.radio = session;
        state.index = Some(0);
        state.failures = 0;
        self.launch(&mut state, 0.0);
        Ok(())
    }

    pub fn retune_radio(&self, mood: RadioMood, settings: RadioSettings) -> anyhow::Result<()> {
        let Some(session) = self.with(|state| state.radio.clone()) else {
            return Ok(());
        };
        if session.mood == mood.id {
            return Ok(());
        }
        let mut body = settings.body();
        body["video_id"] = json!(session.video_id);
        body["mood"] = json!(mood);
        body["moods"] = json!(session.moods);
        let radio: Radio = self.inner.api.post("/api/radio", Some(body))?;
        let mut state = self.inner.state.lock();
        if state.radio.as_ref().map(|current| &current.video_id) != Some(&session.video_id) {
            return Ok(());
        }
        let keep = state.index.map_or(0, |index| index + 1).min(state.queue.len());
        state.queue.truncate(keep);
        let kept: std::collections::HashSet<String> = state.queue.iter().map(Track::key).collect();
        let videos: std::collections::HashSet<String> = state.queue.iter().filter_map(|track| track.video_id.clone()).collect();
        let fresh: Vec<Track> = radio
            .tracks
            .into_iter()
            .filter(|track| !kept.contains(&track.key()) && track.video_id.as_ref().is_none_or(|video| !videos.contains(video)))
            .collect();
        state.queue.extend(fresh);
        state.radio = Some(RadioSession { video_id: session.video_id, moods: session.moods, mood: radio.mood.unwrap_or(mood.id) });
        Self::bump(&mut state);
        Ok(())
    }

    fn session(radio: &Radio) -> Option<RadioSession> {
        let video_id = radio.video_id.clone()?;
        if radio.moods.is_empty() {
            return None;
        }
        Some(RadioSession { video_id, moods: radio.moods.clone(), mood: radio.mood.clone().unwrap_or_else(|| nia_core::ytmusic::MOOD_ALL.to_string()) })
    }

    pub fn shutdown(&self) {
        self.save();
        let mut state = self.inner.state.lock();
        self.halt(&mut state);
    }
}
