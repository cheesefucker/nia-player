mod background;
mod devices;
mod glitch;
mod home;
mod menu;
mod now;
mod pages;
mod pairing;
mod queue;
mod spectrum;
mod updates;
mod widgets;

use std::cell::Cell;
use std::sync::Arc;
use std::time::{Duration, Instant};

use egui::{Align2, Color32, CornerRadius, CursorIcon, Key, PointerButton, Rect, Sense, Stroke, StrokeKind, Ui, Vec2, pos2, vec2};
use parking_lot::Mutex;
use serde_json::json;

use crate::api::{Album, AlbumDetails, Api, Artist, Fetch, PeerOrigin, ScanStatus, Stats, Track, format_duration};
use crate::config::DesktopConfig;
use crate::i18n::{t, tf};
use crate::images::Images;
use crate::player::{Player, Repeat};
use crate::shell::{Signal, Signals};
use crate::theme::{self, DANGER, Palette, alpha, mix_colors};
use crate::vector::Vectors;
pub use background::Background;
use pages::Page;
pub use pages::SearchTab;
use spectrum::Spectrum;
use widgets::{IconState, bezier};

pub const SIDEBAR: f32 = 220.0;
pub const PLAYER: f32 = 88.0;
const PLAYER_WAVE_HEIGHT: f32 = 0.75;
const NAV_TOP: f32 = 56.0;
const NOW_OPEN_CURVE: [f32; 4] = [0.2, 0.9, 0.25, 1.0];
const NOW_CLOSE_CURVE: [f32; 4] = [0.4, 0.0, 0.2, 1.0];
const NAV_BUTTON: f32 = 34.0;
const QUEUE_WIDTH: f32 = 400.0;

#[derive(Debug, Clone, PartialEq)]
pub enum Route {
    Home,
    Search(String, SearchTab),
    Albums,
    Artists,
    Album(i64),
    Artist(i64),
    PeerAlbum(PeerOrigin, i64),
    YtmArtist(String),
    YtmAlbum(String),
    Downloads,
    Peers,
    PeerLibrary(PeerOrigin),
    Settings,
    NowPlaying,
}

pub fn parse_route(text: &str) -> Option<Route> {
    let text = text.trim();
    let (kind, argument) = text.split_once(':').unwrap_or((text, ""));
    let number = || argument.trim().parse::<i64>().ok();
    match kind {
        "" | "home" => Some(Route::Home),
        "albums" => Some(Route::Albums),
        "artists" => Some(Route::Artists),
        "downloads" => Some(Route::Downloads),
        "peers" => Some(Route::Peers),
        "settings" => Some(Route::Settings),
        "now" => Some(Route::NowPlaying),
        "album" => number().map(Route::Album),
        "artist" => number().map(Route::Artist),
        "search" => Some(Route::Search(argument.to_string(), SearchTab::Library)),
        "youtube" => Some(Route::Search(argument.to_string(), SearchTab::Youtube)),
        "soulseek" => Some(Route::Search(argument.to_string(), SearchTab::Soulseek)),
        "ytm-artist" => Some(Route::YtmArtist(argument.to_string())),
        "ytm-album" => Some(Route::YtmAlbum(argument.to_string())),
        _ => None,
    }
}

const SUPER_SHORTCUT_WINDOW: Duration = Duration::from_millis(1500);

pub type Job = Box<dyn FnOnce(&Api) -> anyhow::Result<String> + Send>;

pub enum Action {
    Open(Route),
    Play(Vec<Track>, usize),
    Shuffle(Vec<Track>),
    Enqueue(Vec<Track>),
    PlayNext(Vec<Track>),
    Radio(Track),
    RadioMood(nia_core::ytmusic::RadioMood),
    DownloadYoutube(Track),
    PlayAlbum(i64, bool),
    PlayArtist(i64, bool),
    PlayPeerAlbum(PeerOrigin, i64, bool),
    Background(Job),
    Toast(String),
    ToggleQueue,
    CloseNowPlaying,
    Back,
    Forward,
    Restart,
    DeleteAlbum(i64, String),
    PlayCollection(Collection, Mode),
}

#[derive(Debug, Clone)]
pub enum Collection {
    Album(i64),
    Artist(i64),
    YtmAlbum(String),
    YtmArtist(String),
}

#[derive(Debug, Clone, Copy)]
pub enum Mode {
    Play,
    Shuffle,
    Next,
    Queue,
}

#[derive(Debug, Clone, PartialEq)]
pub enum Theme {
    Neutral,
    Cover(String),
}

pub struct Library {
    pub albums: Fetch<Vec<Album>>,
    pub artists: Fetch<Vec<Artist>>,
    pub stats: Fetch<Stats>,
    pub loaded_at: f64,
}

impl Library {
    fn load(ctx: &egui::Context, api: &Api) -> Library {
        let (albums_api, artists_api, stats_api) = (api.clone(), api.clone(), api.clone());
        Library {
            albums: Fetch::spawn(ctx, move || albums_api.get("/api/albums?sort=added&limit=5000")),
            artists: Fetch::spawn(ctx, move || artists_api.get("/api/artists")),
            stats: Fetch::spawn(ctx, move || stats_api.get("/api/stats")),
            loaded_at: std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|elapsed| elapsed.as_secs_f64()).unwrap_or(0.0),
        }
    }
}

pub struct View<'a> {
    pub api: &'a Api,
    pub images: &'a mut Images,
    pub vectors: &'a mut Vectors,
    pub palette: Palette,
    pub actions: &'a mut Vec<Action>,
    pub library: &'a Library,
    pub current: Option<String>,
    pub track: Option<Track>,
    pub playing: bool,
    pub spectrum: &'a Spectrum,
    pub config: &'a mut DesktopConfig,
    pub running: &'a DesktopConfig,
    pub backend_embedded: bool,
    pub stylized: bool,
    pub history: &'a [i64],
    pub time: f64,
    pub opened: f64,
    pub repaint: Cell<bool>,
    pub background: Background,
    pub theme: Option<Theme>,
    pub viewport: Rect,
}

pub struct Shared {
    pub config: DesktopConfig,
    pub running: DesktopConfig,
    pub api: Api,
    pub player: Player,
    pub signals: Signals,
    pub embedded: bool,
    pub notice: Option<String>,
    pub tray: bool,
    pub quit: bool,
    pub route: Route,
    pub show_queue: bool,
    pub size: Vec2,
}

struct Entry {
    page: Page,
    id: u64,
    opened: f64,
}

pub struct NiaApp<'a> {
    shared: &'a mut Shared,
    images: Images,
    vectors: Vectors,
    library: Library,
    spectrum: Spectrum,
    entry: Entry,
    back: Vec<Entry>,
    forward: Vec<Entry>,
    next_id: u64,
    palette: Palette,
    palette_from: Palette,
    palette_target: Palette,
    palette_changed: Instant,
    palette_applied: Option<Palette>,
    super_at: Option<Instant>,
    page_theme: Option<Theme>,
    background: Background,
    meta: now::MetaState,
    toasts: Vec<(String, Instant)>,
    finished: Arc<Mutex<Vec<String>>>,
    seek_drag: Option<f32>,
    scan: Option<Fetch<ScanStatus>>,
    scan_polled: Instant,
    scan_running: bool,
    deleting: Option<(i64, String, Fetch<serde_json::Value>)>,
    title: String,
    now_open: bool,
    now_changed: f64,
    now_from: f32,
    mini_cover: Option<Rect>,
    queue_changed: f64,
    queue_from: f32,
    history: Vec<i64>,
    recorded: Option<i64>,
    started: Instant,
    last_frame: Instant,
    meter_carry: f32,
    now: now::NowState,
    inbox: pairing::Inbox,
}

fn history_path() -> std::path::PathBuf {
    crate::config::data_dir().join("history.json")
}

impl<'a> NiaApp<'a> {
    pub fn new(cc: &eframe::CreationContext<'_>, shared: &'a mut Shared) -> NiaApp<'a> {
        let ctx = cc.egui_ctx.clone();
        theme::install_fonts(&ctx);
        theme::install_styles(&ctx);
        shared.signals.attach(Some(&ctx));
        shared.player.attach(&ctx);
        crate::update::attach(&ctx);
        let palette = Palette::neutral();
        theme::apply(&ctx, &palette);
        let route = shared.route.clone();
        let now_open = route == Route::NowPlaying;
        let start_route = if now_open { Route::Home } else { route };
        let page = Page::open(&start_route, &ctx, &shared.api, &shared.config);
        let history: Vec<i64> = std::fs::read(history_path()).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default();
        NiaApp {
            images: Images::new(&ctx, &shared.api),
            vectors: Vectors::new(&ctx, &shared.api, crate::config::data_dir().join("cover-lines")),
            library: Library::load(&ctx, &shared.api),
            spectrum: Spectrum::new(now::SPECTRUM_BARS),
            entry: Entry { page, id: 1, opened: 0.0 },
            back: Vec::new(),
            forward: Vec::new(),
            next_id: 2,
            palette,
            palette_from: palette,
            palette_target: palette,
            palette_changed: Instant::now(),
            palette_applied: None,
            super_at: None,
            page_theme: None,
            background: Background::None,
            meta: now::MetaState::default(),
            toasts: Vec::new(),
            finished: Arc::new(Mutex::new(Vec::new())),
            seek_drag: None,
            scan: None,
            scan_polled: Instant::now().checked_sub(Duration::from_secs(30)).unwrap_or_else(Instant::now),
            scan_running: false,
            deleting: None,
            title: String::new(),
            now_open,
            now_changed: -10.0,
            now_from: 0.0,
            mini_cover: None,
            queue_changed: -10.0,
            queue_from: 0.0,
            history,
            recorded: None,
            started: Instant::now(),
            last_frame: Instant::now(),
            meter_carry: 0.0,
            now: now::NowState::default(),
            inbox: pairing::Inbox::new(),
            shared,
        }
    }

    fn time(&self) -> f64 {
        self.started.elapsed().as_secs_f64()
    }

    fn navigate(&mut self, ctx: &egui::Context, route: Route) {
        if route == Route::NowPlaying {
            self.set_now_open(true);
            return;
        }
        if self.now_open {
            self.set_now_open(false);
        }
        if self.entry.page.route() == route && !matches!(route, Route::Search(..)) {
            return;
        }
        let page = Page::open(&route, ctx, &self.shared.api, &self.shared.config);
        let opened = self.time();
        let previous = std::mem::replace(&mut self.entry, Entry { page, id: self.next_id, opened });
        self.next_id += 1;
        self.back.push(previous);
        if self.back.len() > 50 {
            self.back.remove(0);
        }
        self.forward.clear();
        self.shared.route = route;
    }

    fn set_now_open(&mut self, open: bool) {
        if self.now_open != open {
            let time = self.time();
            let current = self.now_progress(time);
            if open && current <= 0.0 {
                self.now.reset();
            }
            self.now_from = current;
            self.now_open = open;
            self.now_changed = time;
        }
    }

    /// Положение анимации экрана «Сейчас играет» от 0 (закрыт) до 1 (открыт); продолжается с того места, где её прервали.
    fn now_progress(&self, time: f64) -> f32 {
        let target = if self.now_open { 1.0 } else { 0.0 };
        let distance = (target - self.now_from).abs();
        let duration = if self.now_open { 0.62 } else { 0.46 } * distance.max(0.35) as f64;
        let linear = ((time - self.now_changed) / duration).clamp(0.0, 1.0) as f32;
        let eased = if self.now_open { bezier(NOW_OPEN_CURVE, linear) } else { bezier(NOW_CLOSE_CURVE, linear) };
        self.now_from + (target - self.now_from) * eased
    }

    fn queue_progress(&self, time: f64) -> f32 {
        let target = if self.shared.show_queue { 1.0 } else { 0.0 };
        let distance = (target - self.queue_from).abs();
        let duration = if self.shared.show_queue { 0.35 } else { 0.28 } * distance.max(0.35) as f64;
        let linear = ((time - self.queue_changed) / duration).clamp(0.0, 1.0) as f32;
        let eased = bezier(NOW_CLOSE_CURVE, linear);
        self.queue_from + (target - self.queue_from) * eased
    }

    fn queue_width(&self, ctx: &egui::Context, time: f64) -> f32 {
        let width = QUEUE_WIDTH.min(ctx.content_rect().width() * 0.5);
        width * self.queue_progress(time)
    }

    fn go_back(&mut self) {
        if self.now_open {
            self.set_now_open(false);
            return;
        }
        if let Some(mut previous) = self.back.pop() {
            previous.opened = self.time();
            let current = std::mem::replace(&mut self.entry, previous);
            self.forward.push(current);
            self.shared.route = self.entry.page.route();
        }
    }

    fn go_forward(&mut self) {
        if let Some(mut next) = self.forward.pop() {
            next.opened = self.time();
            let current = std::mem::replace(&mut self.entry, next);
            self.back.push(current);
            self.shared.route = self.entry.page.route();
        }
    }

    fn toggle_queue(&mut self, visible: bool) {
        if self.shared.show_queue == visible {
            return;
        }
        let time = self.time();
        self.queue_from = self.queue_progress(time);
        self.shared.show_queue = visible;
        self.queue_changed = time;
        self.shared.config.show_queue = visible;
        if let Err(error) = self.shared.config.save() {
            log::warn!("config save: {error}");
        }
    }

    fn toast(&mut self, message: impl Into<String>) {
        let message = message.into();
        if !message.is_empty() {
            self.toasts.push((message, Instant::now()));
        }
    }

    fn background(&self, ctx: &egui::Context, job: Job) {
        let api = self.shared.api.clone();
        let finished = self.finished.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            let message = match job(&api) {
                Ok(message) => message,
                Err(error) => tf("Ошибка: {}", &[&format!("{error:#}")]),
            };
            if !message.is_empty() {
                finished.lock().push(message);
            }
            ctx.request_repaint();
        });
    }

    fn run_player_job(&self, ctx: &egui::Context, job: impl FnOnce(&Api, &Player) -> anyhow::Result<()> + Send + 'static) {
        let player = self.shared.player.clone();
        self.background(
            ctx,
            Box::new(move |api: &Api| {
                job(api, &player)?;
                Ok(String::new())
            }),
        );
    }

    fn handle(&mut self, ctx: &egui::Context, action: Action) {
        let player = self.shared.player.clone();
        match action {
            Action::Open(route) => self.navigate(ctx, route),
            Action::Play(tracks, index) => player.play_tracks(tracks, index),
            Action::Shuffle(tracks) => player.play_shuffled(tracks),
            Action::Enqueue(tracks) => {
                let count = tracks.len();
                player.enqueue(tracks);
                self.toast(tf("Добавлено в очередь: {}", &[&count]));
            }
            Action::PlayNext(tracks) => {
                player.play_next(tracks);
                self.toast(t("Будет играть следующим"));
            }
            Action::Radio(track) => {
                self.toast(t("Собираю радио…"));
                let settings = self.shared.config.radio_settings();
                self.run_player_job(ctx, move |_, player| player.start_radio(track, settings));
            }
            Action::RadioMood(mood) => {
                self.toast(t("Собираю радио…"));
                let settings = self.shared.config.radio_settings();
                self.run_player_job(ctx, move |_, player| player.retune_radio(mood, settings));
            }
            Action::DownloadYoutube(track) => {
                let body = json!({
                    "video_id": track.video_id,
                    "title": track.title,
                    "artist": track.artist,
                    "album": track.album,
                    "thumbnail": track.thumbnail,
                });
                self.background(
                    ctx,
                    Box::new(move |api: &Api| {
                        let _: serde_json::Value = api.post("/api/youtube/download", Some(body))?;
                        Ok(t("Качается в библиотеку").into())
                    }),
                );
            }
            Action::PlayAlbum(id, shuffle) => self.run_player_job(ctx, move |api, player| {
                let details: AlbumDetails = api.get(&format!("/api/albums/{id}"))?;
                if shuffle {
                    player.play_shuffled(details.tracks);
                } else {
                    player.play_tracks(details.tracks, 0);
                }
                Ok(())
            }),
            Action::PlayArtist(id, shuffle) => self.run_player_job(ctx, move |api, player| {
                let tracks: Vec<Track> = api.get(&format!("/api/artists/{id}/tracks"))?;
                if shuffle {
                    player.play_shuffled(tracks);
                } else {
                    player.play_tracks(tracks, 0);
                }
                Ok(())
            }),
            Action::PlayPeerAlbum(origin, album_id, shuffle) => self.run_player_job(ctx, move |api, player| {
                let manifest: serde_json::Value = api.get(&origin.link("/api/sync/manifest"))?;
                let tracks = crate::api::peer_album_tracks(&manifest, album_id, &origin);
                if tracks.is_empty() {
                    anyhow::bail!("{}", t("Нет треков"));
                }
                if shuffle {
                    player.play_shuffled(tracks);
                } else {
                    player.play_tracks(tracks, 0);
                }
                Ok(())
            }),
            Action::Background(job) => self.background(ctx, job),
            Action::Toast(message) => self.toast(message),
            Action::ToggleQueue => {
                self.toggle_queue(!self.shared.show_queue);
                ctx.request_repaint();
            }
            Action::CloseNowPlaying => self.set_now_open(false),
            Action::PlayCollection(source, mode) => self.run_player_job(ctx, move |api, player| {
                let tracks: Vec<Track> = match &source {
                    Collection::Album(id) => api.get::<AlbumDetails>(&format!("/api/albums/{id}"))?.tracks,
                    Collection::Artist(id) => api.get(&format!("/api/artists/{id}/tracks"))?,
                    Collection::YtmAlbum(id) => api.get::<crate::api::YtmAlbum>(&format!("/api/ytm/album/{id}"))?.tracks,
                    Collection::YtmArtist(id) => api.get::<crate::api::YtmArtist>(&format!("/api/ytm/artist/{id}"))?.songs,
                };
                if tracks.is_empty() {
                    anyhow::bail!("{}", t("Нет треков"));
                }
                match mode {
                    Mode::Play => player.play_tracks(tracks, 0),
                    Mode::Shuffle => player.play_shuffled(tracks),
                    Mode::Next => player.play_next(tracks),
                    Mode::Queue => player.enqueue(tracks),
                }
                Ok(())
            }),
            Action::Back => self.go_back(),
            Action::Forward => self.go_forward(),
            Action::DeleteAlbum(id, title) => {
                let api = self.shared.api.clone();
                self.deleting = Some((id, title, Fetch::spawn(ctx, move || api.delete(&format!("/api/albums/{id}")))));
                self.go_back();
            }
            Action::Restart => {
                self.shared.player.shutdown();
                crate::shell::restart();
            }
        }
    }

    fn poll_library(&mut self, ctx: &egui::Context) {
        if let Some((id, title, fetch)) = &self.deleting
            && !fetch.is_loading()
        {
            let (id, failed) = (*id, fetch.error());
            let message = match &failed {
                Some(error) => tf("Ошибка: {}", &[&error]),
                None => tf("Альбом «{}» удалён", &[&title]),
            };
            self.deleting = None;
            self.toast(message);
            if failed.is_none() {
                self.library = Library::load(ctx, &self.shared.api);
                let route = self.entry.page.route();
                if route == Route::Album(id) {
                    self.navigate(ctx, Route::Home);
                } else {
                    self.entry.page = Page::open(&route, ctx, &self.shared.api, &self.shared.config);
                }
            }
        }
        if let Some(status) = self.scan.as_ref().and_then(|fetch| fetch.get()) {
            let finished_later = status.finished_at.is_some_and(|finished| finished > self.library.loaded_at);
            if !status.running && finished_later {
                self.library = Library::load(ctx, &self.shared.api);
            }
            self.scan_running = status.running;
            self.scan = None;
        }
        let interval = if self.scan_running { Duration::from_secs(1) } else { Duration::from_secs(5) };
        if self.scan.is_none() && self.scan_polled.elapsed() > interval {
            let api = self.shared.api.clone();
            self.scan_polled = Instant::now();
            self.scan = Some(Fetch::spawn(ctx, move || api.get("/api/library/status")));
        }
        let failed = self.library.albums.error().is_some();
        if failed && self.scan_polled.elapsed() > Duration::from_secs(4) && !self.library.albums.is_loading() {
            self.library = Library::load(ctx, &self.shared.api);
        }
    }

    fn record_history(&mut self, track: Option<&Track>, playing: bool) {
        let Some(track) = track.filter(|track| playing && !track.is_youtube() && track.origin.is_none() && track.album_id > 0) else {
            return;
        };
        if self.recorded == Some(track.album_id) {
            return;
        }
        self.recorded = Some(track.album_id);
        if self.history.first() == Some(&track.album_id) {
            return;
        }
        self.history.retain(|id| *id != track.album_id);
        self.history.insert(0, track.album_id);
        self.history.truncate(100);
        if let Ok(bytes) = serde_json::to_vec(&self.history) {
            let _ = std::fs::write(history_path(), bytes);
        }
    }

    fn update_palette(&mut self, ctx: &egui::Context, track: Option<&Track>) {
        let playing = track.and_then(|track| track.cover()).map(Theme::Cover);
        let request = if self.now_open { playing.clone().or(self.page_theme.clone()) } else { self.page_theme.clone().or(playing) };
        let target = if self.shared.config.cover_theme {
            match request {
                Some(Theme::Cover(url)) => self.images.palette(&url).unwrap_or(self.palette_target),
                _ => Palette::neutral(),
            }
        } else {
            Palette::neutral()
        };
        if target != self.palette_target {
            self.palette_from = self.palette;
            self.palette_target = target;
            self.palette_changed = Instant::now();
        }
        let t = (self.palette_changed.elapsed().as_secs_f32() / 0.7).min(1.0);
        let eased = bezier([0.25, 0.1, 0.25, 1.0], t);
        self.palette = self.palette_from.lerp(&self.palette_target, eased);
        if self.palette_applied != Some(self.palette) {
            theme::apply(ctx, &self.palette);
            self.palette_applied = Some(self.palette);
        }
        if t < 1.0 {
            ctx.request_repaint();
        }
    }

    fn handle_keys(&mut self, ctx: &egui::Context) {
        let typing = ctx.memory(|memory| memory.focused().is_some()) && ctx.egui_wants_keyboard_input();
        let (space, super_seen, slash, find, back, forward, next, previous, escape) = ctx.input(|input| {
            (
                input.events.iter().any(|event| {
                    matches!(event, egui::Event::Key { key: Key::Space, pressed: true, repeat: false, modifiers, .. } if modifiers.is_none())
                }),
                input.key_down(Key::SuperLeft)
                    || input.key_down(Key::SuperRight)
                    || input.events.iter().any(|event| matches!(event, egui::Event::Key { key: Key::SuperLeft | Key::SuperRight, .. })),
                input.key_pressed(Key::Slash),
                input.modifiers.command && input.key_pressed(Key::F),
                (input.modifiers.alt && input.key_pressed(Key::ArrowLeft)) || input.pointer.button_pressed(PointerButton::Extra1),
                (input.modifiers.alt && input.key_pressed(Key::ArrowRight)) || input.pointer.button_pressed(PointerButton::Extra2),
                input.modifiers.command && input.key_pressed(Key::ArrowRight),
                input.modifiers.command && input.key_pressed(Key::ArrowLeft),
                input.key_pressed(Key::Escape),
            )
        });
        if super_seen {
            self.super_at = Some(Instant::now());
        }
        if back {
            self.go_back();
        }
        if forward {
            self.go_forward();
        }
        if find || (slash && !typing) {
            if !matches!(self.entry.page, Page::Home(_)) {
                self.navigate(ctx, Route::Home);
            }
            if let Page::Home(page) = &mut self.entry.page {
                page.focus = true;
            }
            self.set_now_open(false);
        }
        if escape && self.now_open {
            self.set_now_open(false);
        }
        if typing {
            return;
        }
        let after_super = self.super_at.is_some_and(|at| at.elapsed() < SUPER_SHORTCUT_WINDOW);
        if space && !after_super {
            self.shared.player.toggle();
        }
        if next {
            self.shared.player.next();
        }
        if previous {
            self.shared.player.previous();
        }
    }

    fn sidebar(&mut self, ui: &mut Ui, actions: &mut Vec<Action>) {
        let palette = self.palette;
        let opacity = self.shared.config.background_opacity.clamp(0.0, 1.0);
        let time = self.time();
        let bottom = if self.shared.player.current().is_some() { PLAYER + 12.0 } else { 12.0 };
        egui::Panel::left("sidebar")
            .exact_size(SIDEBAR)
            .resizable(false)
            .show_separator_line(false)
            .frame(egui::Frame::new().fill(alpha(palette.mantle, opacity)).inner_margin(egui::Margin { left: 12, right: 12, top: 18, bottom: bottom as i8 }))
            .show(ui, |ui| {
                ui.spacing_mut().item_spacing.y = 4.0;
                let (logo_rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 66.0), Sense::hover());
                let image = Rect::from_min_size(logo_rect.min + vec2(10.0, 2.0), vec2(34.0, 44.0));
                if let Some(texture) = self.vectors.logo(image.size()) {
                    ui.painter().image(texture.id(), image, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), Color32::WHITE);
                }
                let mut job = widgets::job("nia ", theme::display(16.0, 800), palette.text, -0.03);
                job.append(
                    "music",
                    0.0,
                    egui::text::TextFormat { font_id: theme::display(16.0, 700), color: palette.accent, extra_letter_spacing: -0.48, ..Default::default() },
                );
                let galley = ui.painter().layout_job(job);
                ui.painter().galley(pos2(image.right() + 10.0, image.center().y - galley.size().y / 2.0), galley, palette.text);
                let section = self.entry.page.section();
                let items = [
                    (Route::Home, "home", t("Главная")),
                    (Route::Albums, "albums", t("Альбомы")),
                    (Route::Artists, "artists", t("Артисты")),
                    (Route::Peers, "peer", t("Устройства")),
                    (Route::Downloads, "download", t("Загрузки")),
                    (Route::Settings, "settings", t("Настройки")),
                ];
                for (route, icon, label) in items {
                    let active = section == route && !self.now_open;
                    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 44.0), Sense::click());
                    let hovered = response.hovered();
                    let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.25);
                    let eased = bezier(widgets::EASE_OUT, hover);
                    let fill = if active { palette.accent_soft() } else { alpha(palette.hover(), hover) };
                    if active || hover > 0.0 {
                        ui.painter().rect_filled(rect, CornerRadius::same(10), fill);
                    }
                    if active {
                        let mark = ui.ctx().animate_bool_with_time(ui.scope_id().with(("mark", label)), true, 0.35);
                        let scale = bezier(widgets::SPRING, mark).max(0.0);
                        let half = rect.height() * 0.25 * scale;
                        let bar = Rect::from_min_max(pos2(0.0, rect.center().y - half), pos2(3.0, rect.center().y + half));
                        ui.painter().rect_filled(bar, CornerRadius { nw: 0, sw: 0, ne: 3, se: 3 }, palette.accent);
                    }
                    let color = if active {
                        palette.accent
                    } else if hovered {
                        palette.text
                    } else {
                        palette.muted()
                    };
                    let left = rect.left() + 12.0 + 4.0 * eased;
                    let spring = bezier(widgets::SPRING, hover);
                    let mut view_icons = IconPainter { vectors: &mut self.vectors };
                    view_icons.paint(ui, icon, pos2(left + 10.0, rect.center().y), 20.0, 1.0 + 0.15 * spring, -6.0f32.to_radians() * spring, color);
                    let text = widgets::galley(ui, label, theme::mono(16.0, 500), color, 0.0);
                    ui.painter().galley(pos2(left + 32.0, rect.center().y - text.size().y / 2.0), text, color);
                    if response.on_hover_cursor(CursorIcon::PointingHand).clicked() {
                        actions.push(Action::Open(route));
                    }
                }
                let _ = time;
                ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
                    let status = if self.library.albums.error().is_some() {
                        Some((t("сервер недоступен"), DANGER))
                    } else if self.scan_running {
                        Some((t("сканирую…"), palette.accent))
                    } else {
                        None
                    };
                    if let Some((text, color)) = status {
                        ui.horizontal(|ui| {
                            ui.add_space(12.0);
                            widgets::label(ui, text, theme::mono(13.0, 500), color);
                        });
                    }
                });
            });
    }

    fn player_bar(&mut self, ui: &mut Ui, actions: &mut Vec<Action>, track: &Track) {
        let palette = self.palette;
        let player = self.shared.player.clone();
        let (playing, shuffle, repeat, quality, volume, error) =
            player.with(|state| (state.playing, state.shuffle, state.repeat, state.quality.clone(), state.volume, state.error.clone()));
        let time = self.time();
        let now_open = self.now_open;
        let show_queue = self.shared.show_queue;
        let mut seek_drag = self.seek_drag;
        let mut mini_cover = self.mini_cover;
        let hero = self.now_progress(time) > 0.0;
        let opacity = self.shared.config.background_opacity.clamp(0.0, 1.0);
        egui::Panel::bottom("player").exact_size(PLAYER).resizable(false).show_separator_line(false).frame(egui::Frame::new().fill(alpha(palette.glass(), opacity))).show(
            ui,
            |ui| {
                let rect = ui.max_rect();
                ui.painter().line_segment([rect.left_top(), rect.right_top()], Stroke::new(1.0, palette.border()));
                let inner = rect.shrink2(vec2(20.0, 0.0));
                let gap = 16.0;
                let total = inner.width() - gap * 2.0;
                let side = (total / 4.0).max(180.0);
                let center_width = (total - side * 2.0).max(320.0);
                let left = Rect::from_min_size(inner.min, vec2(side, inner.height()));
                let center = Rect::from_min_size(pos2(left.right() + gap, inner.top()), vec2(center_width, inner.height()));
                let right = Rect::from_min_max(pos2(center.right() + gap, inner.top()), inner.max);
                let mut view = self.view_parts(time);
                let view = &mut view.view(&palette, actions);
                now::wave(ui, view, rect, PLAYER_WAVE_HEIGHT);

                let track_rect = Rect::from_min_size(pos2(left.left(), left.center().y - 28.0), vec2(left.width(), 56.0));
                let track_response = ui.interact(track_rect, ui.scope_id().with("track"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
                let hover = ui.ctx().animate_bool_with_time(track_response.id.with("hover"), track_response.hovered(), 0.3);
                mini_cover = Some(Rect::from_center_size(pos2(left.left() + 28.0, left.center().y), Vec2::splat(56.0)));
                let cover = Rect::from_center_size(pos2(left.left() + 28.0, left.center().y), Vec2::splat(56.0) * (1.0 + 0.06 * bezier(widgets::SPRING, hover)));
                if !hero {
                    widgets::paint_cover(ui, view, track.cover().as_deref(), cover, 10.0, if track.album.is_empty() { &track.title } else { &track.album });
                }
                if hover > 0.0 && !hero {
                    ui.painter().rect_filled(cover, CornerRadius::same(6), Color32::from_black_alpha((128.0 * hover) as u8));
                    widgets::paint_icon(ui, view, "up", cover.center(), 20.0, Color32::from_white_alpha((255.0 * hover) as u8));
                }
                let text_left = left.left() + 56.0 + 12.0;
                let width = left.right() - text_left;
                let title = widgets::elided(ui, &track.title, theme::mono(15.0, 600), palette.text, width);
                let mut artist_x = text_left;
                let artist_y = left.center().y + 2.0;
                if track.is_youtube() {
                    artist_x += yt_badge(ui, pos2(text_left, artist_y + 9.0)) + 6.0;
                }
                let artist = widgets::elided(ui, &track.artist, theme::mono(14.0, 400), palette.muted(), left.right() - artist_x);
                ui.painter().galley(pos2(text_left, left.center().y - title.size().y), title, palette.text);
                ui.painter().galley(pos2(artist_x, artist_y), artist, palette.muted());
                if track_response.clicked() {
                    view.actions.push(Action::Open(Route::NowPlaying));
                }

                let controls_y = center.center().y - 13.0;
                controls(ui, view, center.center().x, controls_y, false, (playing, shuffle, repeat), &player);
                let duration = track.duration.unwrap_or(0.0);
                let position = player.position().min(duration.max(0.0));
                let progress_width = center.width().min(640.0);
                let progress_rect = Rect::from_center_size(pos2(center.center().x, controls_y + 21.0 + 4.0 + 9.0), vec2(progress_width, 18.0));
                seek_drag = progress_bar(ui, view, progress_rect, position, duration, seek_drag, &player);

                let mut x = right.right();
                let y = right.center().y;
                let range_rect = Rect::from_min_max(pos2(x - 100.0, y - 8.0), pos2(x, y + 8.0));
                let output = widgets::range(ui, view, range_rect, volume, ui.scope_id().with("volume"));
                if let Some(value) = output.value {
                    player.set_volume(value);
                }
                if output.hovered {
                    let scroll = ui.input(|input| input.smooth_scroll_delta.y);
                    if scroll != 0.0 {
                        player.set_volume(volume + scroll / 600.0);
                    }
                }
                x -= 100.0 + 2.0;
                let mute = bar_icon(ui, view, &mut x, y, if volume > 0.0 { "volume" } else { "mute" }, 18.0, IconState::default());
                if mute.clicked() {
                    player.set_volume(if volume > 0.0 { 0.0 } else { 1.0 });
                }
                x -= 8.0;
                if bar_icon(ui, view, &mut x, y, "expand", 18.0, IconState { on: now_open, ..Default::default() }).on_hover_text(t("Сейчас играет")).clicked() {
                    view.actions.push(Action::Open(Route::NowPlaying));
                }
                x -= 8.0;
                if bar_icon(ui, view, &mut x, y, "queue", 20.0, IconState { on: show_queue, ..Default::default() }).on_hover_text(t("Очередь")).clicked() {
                    view.actions.push(Action::ToggleQueue);
                }
                x -= 8.0;
                quality_select(ui, view, &mut x, y, &quality, &player);
                x -= 8.0;
                if track.is_youtube() && bar_icon(ui, view, &mut x, y, "download", 20.0, IconState::default()).on_hover_text(t("Скачать в библиотеку (YouTube, Opus)")).clicked() {
                    view.actions.push(Action::DownloadYoutube(track.clone()));
                }
                if track.is_youtube() {
                    x -= 8.0;
                }
                if bar_icon(ui, view, &mut x, y, "radio", 20.0, IconState::default()).on_hover_text(t("Радио по треку")).clicked() {
                    view.actions.push(Action::Radio(track.clone()));
                }
                if let Some(error) = &error {
                    ui.painter().text(pos2(center.center().x, rect.bottom() - 4.0), Align2::CENTER_BOTTOM, error, theme::mono(12.0, 500), DANGER);
                }
                if view.repaint.get() {
                    ui.ctx().request_repaint();
                }
            },
        );
        self.seek_drag = seek_drag;
        self.mini_cover = mini_cover;
    }

    fn view_parts(&mut self, time: f64) -> ViewParts<'_> {
        ViewParts {
            api: &self.shared.api,
            images: &mut self.images,
            vectors: &mut self.vectors,
            library: &self.library,
            spectrum: &self.spectrum,
            config: &mut self.shared.config,
            running: &self.shared.running,
            embedded: self.shared.embedded,
            history: &self.history,
            time,
            opened: self.entry.opened,
            current: self.shared.player.current(),
            playing: self.shared.player.is_playing(),
        }
    }

    fn queue_panel(&mut self, ctx: &egui::Context, actions: &mut Vec<Action>, time: f64) {
        let progress = self.queue_progress(time);
        let target = if self.shared.show_queue { 1.0 } else { 0.0 };
        if progress != target {
            ctx.request_repaint();
        }
        if progress <= 0.0 {
            return;
        }
        let screen = ctx.content_rect();
        let bottom = if self.now_open || self.shared.player.current().is_none() { 0.0 } else { PLAYER };
        let width = QUEUE_WIDTH.min(screen.width() * 0.5);
        let left = screen.right() - width * progress;
        let rect = Rect::from_min_max(pos2(left, screen.top()), pos2(left + width, screen.bottom() - bottom));
        let palette = self.palette;
        let player = self.shared.player.clone();
        queue::finish_drag(ctx, &player);
        let (queue, index, radio) = player.with(|state| (state.queue.clone(), state.index, state.radio.clone()));
        let mut meta = std::mem::take(&mut self.meta);
        let mut parts = self.view_parts(time);
        egui::Area::new(egui::Id::unique("queue-panel")).order(egui::Order::Foreground).fixed_pos(rect.min).constrain(false).show(ctx, |ui| {
            ui.set_clip_rect(Rect::from_min_max(pos2(rect.left() - 60.0, rect.top()), pos2(screen.right(), rect.bottom())));
            let (rect, _) = ui.allocate_exact_size(rect.size(), Sense::click_and_drag());
            widgets::shadow(ui, rect, 0.0, 0.0, 40.0, Color32::from_black_alpha(90));
            ui.painter().rect_filled(rect, CornerRadius::ZERO, palette.elevated());
            ui.painter().line_segment([rect.left_top(), rect.left_bottom()], Stroke::new(1.0, palette.border()));
            let view = &mut parts.view(&palette, actions);
            let mut child = ui.new_child(egui::UiBuilder::new().max_rect(rect));
            let header = Rect::from_min_size(rect.min, vec2(rect.width(), 60.0));
            let title = widgets::galley(&child, &format!("{} · {}", crate::i18n::t("Очередь"), queue.len()), theme::mono(18.7, 700), palette.text, 0.0);
            child.painter().galley(pos2(header.left() + 20.0, header.top() + 16.0 + 18.0 - title.size().y / 2.0), title, palette.text);
            let close = Rect::from_center_size(pos2(header.right() - 16.0 - 18.0, header.top() + 16.0 + 18.0), Vec2::splat(36.0));
            let close_response = child.interact(close, child.scope_id().with("close"), Sense::click());
            widgets::paint_icon_button(&child, view, &close_response, close, "close", 20.0, IconState::default());
            if close_response.clicked() {
                view.actions.push(Action::ToggleQueue);
            }
            let mut body = child.new_child(egui::UiBuilder::new().max_rect(Rect::from_min_max(pos2(rect.left(), header.bottom()), rect.max)));
            if let Some(radio) = &radio {
                egui::Frame::new().inner_margin(egui::Margin { left: 20, right: 20, top: 0, bottom: 8 }).show(&mut body, |ui| {
                    radio_mood_select(ui, view, radio);
                });
            }
            egui::Frame::new().inner_margin(egui::Margin { left: 20, right: 20, top: 4, bottom: 16 }).show(&mut body, |ui| {
                ui.set_width(ui.available_width());
                now::track_meta(ui, view, &mut meta);
            });
            let line = body.cursor().min.y;
            body.painter().line_segment([pos2(rect.left(), line), pos2(rect.right(), line)], Stroke::new(1.0, palette.border()));
            body.add_space(8.0);
            body.spacing_mut().item_spacing.y = 0.0;
            egui::ScrollArea::vertical().id_salt("queue-list").auto_shrink(false).show_rows(&mut body, queue::ROW, queue.len(), |ui, range| {
                egui::Frame::new().inner_margin(egui::Margin { left: 8, right: 8, top: 0, bottom: 0 }).show(ui, |ui| {
                    ui.spacing_mut().item_spacing.y = 0.0;
                    queue::rows(ui, view, &queue, range, index, &player);
                });
            });
        });
        self.meta = meta;
    }

    fn toasts(&mut self, ctx: &egui::Context, radio: bool) {
        let finished: Vec<String> = std::mem::take(&mut *self.finished.lock());
        for message in finished {
            self.toast(message);
        }
        self.toasts.retain(|(_, created)| created.elapsed() < Duration::from_secs(4));
        let mut messages: Vec<(String, bool)> = self.toasts.iter().map(|(text, _)| (text.clone(), text.starts_with(t("Ошибка")))).collect();
        if radio {
            messages.push((t("Собираю радио…").into(), false));
        }
        if messages.is_empty() {
            return;
        }
        ctx.request_repaint_after(Duration::from_millis(250));
        let palette = self.palette;
        let screen = ctx.content_rect();
        let bottom = if self.shared.player.current().is_some() && !self.now_open { PLAYER + 16.0 } else { 16.0 };
        egui::Area::new(egui::Id::unique("toasts"))
            .order(egui::Order::Tooltip)
            .anchor(Align2::CENTER_BOTTOM, vec2(0.0, -bottom))
            .interactable(false)
            .show(ctx, |ui| {
                ui.set_max_width(screen.width() - 32.0);
                for (message, error) in messages.iter().rev().take(3) {
                    let (fill, color) = if *error { (DANGER, palette.on_accent) } else { (palette.surface0, palette.text) };
                    let galley = widgets::galley(ui, message, theme::mono(15.0, 600), color, 0.0);
                    let (rect, _) = ui.allocate_exact_size(galley.size() + vec2(36.0, 20.0), Sense::hover());
                    widgets::shadow(ui, rect, 20.0, 8.0, 24.0, Color32::from_black_alpha(90));
                    ui.painter().rect(rect, CornerRadius::same(255), fill, Stroke::new(1.0, palette.accent_line()), StrokeKind::Inside);
                    ui.painter().galley(rect.center() - galley.size() / 2.0, galley, color);
                }
            });
    }
}

struct IconPainter<'b> {
    vectors: &'b mut Vectors,
}

impl IconPainter<'_> {
    #[allow(clippy::too_many_arguments)]
    fn paint(&mut self, ui: &Ui, name: &str, center: egui::Pos2, size: f32, scale: f32, rotation: f32, color: Color32) {
        let Some(texture) = self.vectors.icon(name, size) else {
            return;
        };
        let half = size * scale / 2.0;
        let (sin, cos) = rotation.sin_cos();
        let corner = |x: f32, y: f32| center + vec2(x * cos - y * sin, x * sin + y * cos);
        let mut mesh = egui::Mesh::with_texture(texture.id());
        for (x, y, u, v) in [(-half, -half, 0.0, 0.0), (half, -half, 1.0, 0.0), (half, half, 1.0, 1.0), (-half, half, 0.0, 1.0)] {
            mesh.vertices.push(egui::epaint::Vertex { pos: corner(x, y), uv: pos2(u, v), color });
        }
        mesh.add_triangle(0, 1, 2);
        mesh.add_triangle(0, 2, 3);
        ui.painter().add(egui::Shape::mesh(mesh));
    }
}

pub struct ViewParts<'b> {
    api: &'b Api,
    images: &'b mut Images,
    vectors: &'b mut Vectors,
    library: &'b Library,
    spectrum: &'b Spectrum,
    config: &'b mut DesktopConfig,
    running: &'b DesktopConfig,
    embedded: bool,
    history: &'b [i64],
    time: f64,
    opened: f64,
    current: Option<Track>,
    playing: bool,
}

impl<'b> ViewParts<'b> {
    fn view<'c>(&'c mut self, palette: &Palette, actions: &'c mut Vec<Action>) -> View<'c> {
        View {
            api: self.api,
            images: self.images,
            vectors: self.vectors,
            palette: *palette,
            actions,
            library: self.library,
            current: self.current.as_ref().map(|track| track.key()),
            track: self.current.clone(),
            playing: self.playing,
            spectrum: self.spectrum,
            stylized: self.config.stylized_covers,
            config: self.config,
            running: self.running,
            backend_embedded: self.embedded,
            history: self.history,
            time: self.time,
            opened: self.opened,
            repaint: Cell::new(false),
            background: Background::None,
            theme: None,
            viewport: Rect::NOTHING,
        }
    }
}

pub fn yt_badge(ui: &Ui, left_center: egui::Pos2) -> f32 {
    let galley = widgets::galley(ui, "YT", theme::mono(11.0, 800), DANGER, 0.0);
    let rect = Rect::from_min_size(pos2(left_center.x, left_center.y - galley.size().y / 2.0 - 1.0), galley.size() + vec2(8.0, 2.0));
    ui.painter().rect_stroke(rect, CornerRadius::same(3), Stroke::new(1.0, alpha(DANGER, 0.45)), StrokeKind::Inside);
    ui.painter().galley(rect.min + vec2(4.0, 1.0), galley, DANGER);
    rect.width()
}

fn bar_icon(ui: &mut Ui, view: &mut View, x: &mut f32, y: f32, icon: &str, size: f32, state: IconState) -> egui::Response {
    let rect = Rect::from_min_max(pos2(*x - 36.0, y - 18.0), pos2(*x, y + 18.0));
    *x -= 36.0;
    let response = ui.interact(rect, ui.scope_id().with(("bar", icon)), Sense::click());
    widgets::paint_icon_button(ui, view, &response, rect, icon, size, state);
    response.on_hover_cursor(CursorIcon::PointingHand)
}

fn quality_select(ui: &mut Ui, view: &mut View, x: &mut f32, y: f32, quality: &str, player: &Player) {
    let labels = [("original", t("Оригинал")), ("high", "Opus 160"), ("low", "Opus 64")];
    let selected = labels.iter().find(|(key, _)| *key == quality).map(|(_, label)| *label).unwrap_or(t("Оригинал"));
    let galley = widgets::galley(ui, selected, theme::mono(13.0, 400), view.palette.muted(), 0.0);
    let size = galley.size() + vec2(12.0 + 18.0, 8.0) + Vec2::splat(2.0);
    let rect = Rect::from_min_max(pos2(*x - size.x, y - size.y / 2.0), pos2(*x, y + size.y / 2.0));
    *x -= size.x;
    let response = ui.interact(rect, ui.scope_id().with("quality"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Качество"));
    ui.painter().rect_stroke(rect, CornerRadius::same(6), Stroke::new(1.0, view.palette.border()), StrokeKind::Inside);
    ui.painter().galley(pos2(rect.left() + 7.0, rect.center().y - galley.size().y / 2.0), galley, view.palette.muted());
    widgets::paint_icon(ui, view, "down", pos2(rect.right() - 12.0, rect.center().y), 12.0, view.palette.muted());
    egui::Popup::menu(&response).show(|ui| {
        for (key, label) in labels {
            if ui.selectable_label(quality == key, label).clicked() {
                player.set_quality(key);
                ui.close();
            }
        }
    });
}

pub fn controls(ui: &mut Ui, view: &mut View, center_x: f32, y: f32, large: bool, state: (bool, bool, Repeat), player: &Player) {
    let (playing, shuffle, repeat) = state;
    let (button, play_size, gap, small_icon, skip_icon, play_icon) =
        if large { (48.0, 72.0, 22.0, 22.0, 30.0, 32.0) } else { (36.0, 42.0, 10.0, 18.0, 22.0, 22.0) };
    let total = button * 4.0 + play_size + gap * 4.0;
    let mut x = center_x - total / 2.0;
    let items: [(&str, f32, f32); 5] = [("shuffle", button, small_icon), ("prev", button, skip_icon), ("play", play_size, play_icon), ("next", button, skip_icon), ("repeat", button, small_icon)];
    for (name, size, icon) in items {
        let rect = Rect::from_min_size(pos2(x, y - size / 2.0), Vec2::splat(size));
        x += size + gap;
        let response = ui.interact(rect, ui.scope_id().with(("control", name, large)), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
        if name == "play" {
            let pressed = response.is_pointer_button_down_on();
            let shown = Rect::from_center_size(rect.center(), rect.size() * if pressed { 0.94 } else { 1.0 });
            ui.painter().circle_filled(shown.center(), shown.width() / 2.0, view.palette.accent);
            if player.is_buffering() {
                let angle = view.time as f32 * 5.0;
                let radius = icon * 0.35;
                let start = shown.center() + vec2(angle.cos(), angle.sin()) * radius;
                let end = shown.center() + vec2((angle + 4.0).cos(), (angle + 4.0).sin()) * radius;
                ui.painter().line_segment([start, end], Stroke::new(2.5, view.palette.on_accent));
                view.repaint.set(true);
            } else {
                widgets::paint_icon(ui, view, if playing { "pause" } else { "play" }, shown.center(), icon, view.palette.on_accent);
            }
            if response.clicked() {
                player.toggle();
            }
            continue;
        }
        let on = (name == "shuffle" && shuffle) || (name == "repeat" && repeat != Repeat::Off);
        let edge = name == "shuffle" || name == "repeat";
        let color = if edge { view.palette.muted() } else { view.palette.text };
        widgets::paint_icon_button(ui, view, &response, rect, name, icon, IconState { on, color: Some(color), ..Default::default() });
        if response.hovered() {
            let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), true, 0.2);
            ui.painter().circle_filled(rect.center(), rect.width() / 2.0, alpha(view.palette.hover(), hover * 0.0));
        }
        if name == "repeat" && repeat == Repeat::One {
            ui.painter().text(rect.right_top() + vec2(-3.0, 3.0), Align2::RIGHT_TOP, "1", theme::mono(11.0, 800), view.palette.accent);
        }
        if response.clicked() {
            match name {
                "shuffle" => player.toggle_shuffle(),
                "prev" => player.previous(),
                "next" => player.next(),
                _ => player.cycle_repeat(),
            }
        }
    }
}

pub fn progress_bar(ui: &mut Ui, view: &mut View, rect: Rect, position: f64, duration: f64, drag: Option<f32>, player: &Player) -> Option<f32> {
    let font = theme::mono(13.0, 400);
    let shown = drag.map(|fraction| fraction as f64 * duration).unwrap_or(position);
    let left = widgets::galley(ui, &format_duration(Some(shown)), font.clone(), view.palette.muted(), 0.0);
    let right = widgets::galley(ui, &format_duration(Some(duration)), font, view.palette.muted(), 0.0);
    let time_width = 38.0f32.max(left.size().x).max(right.size().x);
    ui.painter().galley(pos2(rect.left() + time_width / 2.0 - left.size().x / 2.0, rect.center().y - left.size().y / 2.0), left, view.palette.muted());
    ui.painter().galley(pos2(rect.right() - time_width / 2.0 - right.size().x / 2.0, rect.center().y - right.size().y / 2.0), right, view.palette.muted());
    let track = Rect::from_min_max(pos2(rect.left() + time_width + 10.0, rect.top()), pos2(rect.right() - time_width - 10.0, rect.bottom()));
    let fraction = if duration > 0.0 { (position / duration) as f32 } else { 0.0 };
    let id = ui.scope_id().with(("seek", rect.min.y as i32));
    let output = widgets::range(ui, view, track, drag.unwrap_or(fraction), id);
    let mut next = drag;
    if output.dragging {
        next = output.value.or(drag);
    }
    if output.released {
        if duration > 0.0
            && let Some(fraction) = output.value.or(drag)
        {
            player.seek(fraction as f64 * duration);
        }
        next = None;
    }
    next
}

impl eframe::App for NiaApp<'_> {
    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        while let Some(signal) = self.shared.signals.try_take() {
            match signal {
                Signal::Show => {
                    ctx.send_viewport_cmd(egui::ViewportCommand::Visible(true));
                    ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(false));
                    ctx.send_viewport_cmd(egui::ViewportCommand::Focus);
                }
                Signal::Quit => {
                    self.shared.quit = true;
                    ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                }
                Signal::Toggle => self.shared.player.toggle(),
                Signal::Next => self.shared.player.next(),
                Signal::Previous => self.shared.player.previous(),
                Signal::Open(route) => {
                    if let Some(route) = parse_route(&route) {
                        self.navigate(ctx, route);
                    }
                }
                Signal::Play(target) => match parse_route(&target) {
                    Some(Route::Album(id)) => self.handle(ctx, Action::PlayAlbum(id, false)),
                    Some(Route::Artist(id)) => self.handle(ctx, Action::PlayArtist(id, false)),
                    _ => {}
                },
            }
        }
        if ctx.input(|input| input.viewport().close_requested())
            && let Some(rect) = ctx.input(|input| input.viewport().inner_rect)
        {
            self.shared.size = rect.size();
        }
    }

    fn ui(&mut self, root: &mut Ui, _frame: &mut eframe::Frame) {
        let ctx = root.ctx().clone();
        let time = self.time();
        let dt = self.last_frame.elapsed().as_secs_f32().min(0.25);
        self.last_frame = Instant::now();
        self.images.begin_frame();
        self.vectors.begin_frame();
        self.poll_library(&ctx);
        let track = self.shared.player.current();
        let playing = self.shared.player.is_playing();
        self.record_history(track.as_ref(), playing);
        if track.is_none() && self.now_open {
            self.set_now_open(false);
        }
        self.update_palette(&ctx, track.as_ref());
        self.meter_carry += dt * 60.0;
        let steps = self.meter_carry.floor() as u32;
        self.meter_carry -= steps as f32;
        self.spectrum.update(&self.shared.player, playing, steps);
        let title = match &track {
            Some(track) => format!("{} — {} · nia", track.artist, track.title),
            None => "nia".to_string(),
        };
        if title != self.title {
            ctx.send_viewport_cmd(egui::ViewportCommand::Title(title.clone()));
            self.title = title;
        }
        self.handle_keys(&ctx);
        let mut actions: Vec<Action> = Vec::new();
        let now_progress = self.now_progress(time);
        let now_visible = self.now_open || now_progress > 0.0;
        let base_fade = 1.0 - now_progress;
        let queue_width = self.queue_width(&ctx, time);
        if base_fade > 0.0 {
            root.scope(|ui| {
                ui.set_opacity(base_fade);
                if let Some(track) = &track {
                    self.player_bar(ui, &mut actions, track);
                }
                if queue_width > 0.5 {
                    egui::Panel::right("queue-space").exact_size(queue_width).resizable(false).show_separator_line(false).frame(egui::Frame::NONE).show(ui, |_| {});
                }
                self.sidebar(ui, &mut actions);
                self.content(ui, &mut actions, track.as_ref());
            });
        } else {
            let opacity = self.shared.config.background_opacity.clamp(0.0, 1.0);
            egui::CentralPanel::no_frame().frame(egui::Frame::new().fill(alpha(self.palette.base, opacity))).show(root, |_| {});
        }
        if now_visible && let Some(track) = &track {
            let palette = self.palette;
            let mut state = std::mem::take(&mut self.now);
            let player = self.shared.player.clone();
            let open = self.now_open;
            let origin = self.mini_cover;
            let mut parts = self.view_parts(time);
            let view = &mut parts.view(&palette, &mut actions);
            let mut area = ctx.content_rect();
            area.max.x -= queue_width;
            now::show(&ctx, view, &mut state, track, &player, open, now_progress, origin, area);
            let repaint = view.repaint.get();
            self.now = state;
            if repaint || playing {
                ctx.request_repaint();
            }
        }
        self.queue_panel(&ctx, &mut actions, time);
        let palette = self.palette;
        let mut inbox = std::mem::replace(&mut self.inbox, pairing::Inbox::new());
        {
            let mut parts = self.view_parts(time);
            let view = &mut parts.view(&palette, &mut actions);
            inbox.show(&ctx, view);
        }
        self.inbox = inbox;
        if playing && !self.spectrum.idle() {
            ctx.request_repaint_after(Duration::from_millis(16));
        } else if !self.spectrum.idle() {
            ctx.request_repaint();
        }
        if let Some(files) = ctx.input(|input| (!input.raw.dropped_files.is_empty()).then(|| input.raw.dropped_files.clone())) {
            for file in files {
                let path = file.path().to_path_buf();
                if path.extension().is_some_and(|extension| extension == "torrent") {
                    actions.push(Action::Background(Box::new(move |api: &Api| {
                        api.upload("/api/downloads/torrent", &path)?;
                        Ok(t("Добавлено").into())
                    })));
                }
            }
        }
        let radio = self.toasts.iter().any(|(text, _)| text == t("Собираю радио…"));
        for action in actions {
            self.handle(&ctx, action);
        }
        self.toasts(&ctx, radio && false);
    }
}

impl NiaApp<'_> {
    fn content(&mut self, root: &mut Ui, actions: &mut Vec<Action>, track: Option<&Track>) {
        let palette = self.palette;
        let time = self.time();
        let notice = self.shared.notice.clone();
        let output_error = self.shared.player.output_error();
        let mut dismiss = false;
        let id = self.entry.id;
        let fit = self.entry.page.fits();
        let opened = self.entry.opened;
        let mut page_theme = None;
        let page_background = self.background.clone();
        let mut next_background = Background::None;
        let can_back = !self.back.is_empty();
        let can_forward = !self.forward.is_empty();
        let opacity = self.shared.config.background_opacity.clamp(0.0, 1.0);
        egui::CentralPanel::no_frame().frame(egui::Frame::new().fill(alpha(palette.base, opacity))).show(root, |ui| {
            let viewport = ui.max_rect();
            let mut parts = ViewParts {
                api: &self.shared.api,
                images: &mut self.images,
                vectors: &mut self.vectors,
                library: &self.library,
                spectrum: &self.spectrum,
                config: &mut self.shared.config,
                running: &self.shared.running,
                embedded: self.shared.embedded,
                history: &self.history,
                time,
                opened,
                current: track.cloned(),
                playing: self.shared.player.is_playing(),
            };
            let view = &mut parts.view(&palette, actions);
            view.viewport = viewport;
            background::paint(ui, view, viewport, &page_background, opened);
            let fade = widgets::progress(view, opened, 0.0, 0.35);
            ui.multiply_opacity(bezier(widgets::EASE_OUT, fade));
            let horizontal = (ui.ctx().content_rect().width() * 0.03).clamp(16.0, 56.0) as i8;
            let margin = egui::Margin { left: horizontal, right: horizontal, top: NAV_TOP as i8, bottom: if fit { 0 } else { 56 } };
            let update_banner = updates::banner_visible(&view.config.skipped_update);
            let mut show = |ui: &mut Ui, view: &mut View| {
                if update_banner {
                    updates::banner(ui, view);
                }
                for message in [notice.as_deref(), output_error.as_deref()].into_iter().flatten() {
                    ui.horizontal(|ui| {
                        widgets::notice(ui, view, message, true);
                    });
                    if widgets::Button::new(None, t("Скрыть")).padding(14.0, 6.0).show(ui, view).clicked() {
                        dismiss = true;
                    }
                }
                self.entry.page.show(ui, view);
            };
            if fit {
                egui::Frame::new().inner_margin(margin).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.set_height(ui.available_height());
                    show(ui, view);
                });
            } else {
                egui::ScrollArea::vertical().id_salt(("page", id)).auto_shrink(false).show(ui, |ui| {
                    egui::Frame::new().inner_margin(margin).show(ui, |ui| {
                        ui.set_width(ui.available_width().min(2560.0));
                        show(ui, view);
                    });
                });
            }
            nav_buttons(ui, view, viewport.left() + horizontal as f32, viewport.top() + 8.0, can_back, can_forward);
            page_theme = view.theme.clone();
            next_background = std::mem::take(&mut view.background);
            if view.repaint.get() {
                ui.ctx().request_repaint();
            }
        });
        self.page_theme = page_theme;
        self.background = next_background;
        if dismiss {
            self.shared.notice = None;
        }
        let _ = mix_colors;
    }
}

fn nav_buttons(ui: &mut Ui, view: &mut View, left: f32, top: f32, can_back: bool, can_forward: bool) {
    if !can_back && !can_forward {
        return;
    }
    let size = NAV_BUTTON;
    for (index, (icon, enabled, action, hint)) in
        [("back", can_back, Action::Back, t("Назад")), ("forward", can_forward, Action::Forward, t("Вперёд"))].into_iter().enumerate()
    {
        let rect = Rect::from_min_size(pos2(left + index as f32 * (size + 6.0), top), Vec2::splat(size));
        let sense = if enabled { Sense::click() } else { Sense::hover() };
        let response = ui.interact(rect, ui.scope_id().with(("nav", icon)), sense);
        ui.painter().circle_filled(rect.center(), size / 2.0, view.palette.glass());
        let color = if enabled { None } else { Some(alpha(view.palette.muted(), 0.35)) };
        widgets::paint_icon_button(ui, view, &response, rect, icon, 20.0, IconState { color, ..Default::default() });
        if enabled && response.on_hover_cursor(CursorIcon::PointingHand).on_hover_text(hint).clicked() {
            view.actions.push(action);
        }
    }
}

pub fn run_window(shared: &mut Shared) -> eframe::Result {
    let (rgba, width, height) = crate::shell::icon_rgba(128);
    let size = if shared.size.x > 100.0 { shared.size } else { vec2(1440.0, 900.0) };
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("nia")
            .with_app_id("nia")
            .with_inner_size(size)
            .with_min_inner_size([900.0, 560.0])
            .with_transparent(true)
            .with_icon(egui::IconData { rgba, width, height }),
        run_and_return: true,
        ..Default::default()
    };

    eframe::run_native("nia", options, Box::new(|cc| Ok(Box::new(NiaApp::new(cc, shared)))))
}

fn radio_mood_select(ui: &mut Ui, view: &mut View, radio: &crate::player::RadioSession) {
    let current = radio.moods.iter().find(|mood| mood.id == radio.mood).map(|mood| radio_mood_label(&mood.id, &mood.label)).unwrap_or_else(|| radio_mood_label(&radio.mood, &radio.mood));
    let label = tf("Радио: {}", &[&current]);
    let response = widgets::Button::new(Some("radio"), &label).show(ui, view).on_hover_text(t("Режим радио"));
    egui::Popup::menu(&response).show(|ui| {
        ui.set_width(280.0);
        ui.spacing_mut().item_spacing.y = 2.0;
        let (main, genres): (Vec<_>, Vec<_>) = radio.moods.iter().partition(|mood| RADIO_MOODS.contains(&mood.id.as_str()));
        for (index, group) in [main, genres].into_iter().enumerate() {
            if group.is_empty() {
                continue;
            }
            if index > 0 {
                menu::separator(ui, view);
            }
            for mood in group {
                let selected = mood.id == radio.mood;
                if menu::choice(ui, view, &radio_mood_label(&mood.id, &mood.label), selected) && !selected {
                    view.actions.push(Action::RadioMood(mood.clone()));
                }
            }
        }
    });
}

pub const RADIO_MOODS: [&str; 5] = ["All", "Popular", "Discover", "Deep cuts", "Party"];

pub fn radio_mood_label(id: &str, label: &str) -> String {
    match id {
        "All" => t("Всё подряд").to_string(),
        "Popular" => t("Популярное").to_string(),
        "Discover" => t("Новое").to_string(),
        "Deep cuts" => t("Редкое").to_string(),
        "Party" => t("Вечеринка").to_string(),
        _ => label.to_string(),
    }
}
