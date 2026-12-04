mod pages;
mod spectrum;
mod widgets;

use std::sync::Arc;
use std::time::{Duration, Instant};

use egui::{Align2, Color32, CornerRadius, FontFamily, FontId, Key, PointerButton, Rect, RichText, Sense, Stroke, Ui, Vec2, pos2, vec2};
use egui_phosphor::regular as icons;
use parking_lot::Mutex;
use serde_json::json;

use crate::api::{Album, AlbumDetails, Api, Artist, Fetch, ScanStatus, Stats, Track, format_duration};
use crate::config::DesktopConfig;
use crate::images::Images;
use crate::player::{Player, Repeat};
use crate::shell::{Signal, Signals};
use crate::theme::{self, ICONS, Palette};
use pages::Page;
pub use pages::SearchTab;
use spectrum::Spectrum;

#[derive(Debug, Clone, PartialEq)]
pub enum Route {
    Home,
    Search(String, SearchTab),
    Albums,
    Artists,
    Album(i64),
    Artist(i64),
    YtmArtist(String),
    YtmAlbum(String),
    Downloads,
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

pub type Job = Box<dyn FnOnce(&Api) -> anyhow::Result<String> + Send>;

pub enum Action {
    Open(Route),
    Play(Vec<Track>, usize),
    Shuffle(Vec<Track>),
    Enqueue(Vec<Track>),
    PlayNext(Vec<Track>),
    Radio(Track),
    DownloadYoutube(Track),
    PlayAlbum(i64, bool),
    EnqueueAlbum(i64),
    PlayArtist(i64, bool),
    Background(Job),
    Toast(String),
    TogglePlay,
    Restart,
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
    pub palette: Palette,
    pub actions: &'a mut Vec<Action>,
    pub library: &'a Library,
    pub current: Option<String>,
    pub track: Option<Track>,
    pub playing: bool,
    pub bands: Vec<f32>,
    pub config: &'a mut DesktopConfig,
    pub running: &'a DesktopConfig,
    pub backend_embedded: bool,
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
}

pub struct PonosApp<'a> {
    shared: &'a mut Shared,
    images: Images,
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
    toasts: Vec<(String, Instant)>,
    finished: Arc<Mutex<Vec<String>>>,
    seek_drag: Option<f32>,
    scan: Option<Fetch<ScanStatus>>,
    scan_polled: Instant,
    scan_running: bool,
    title: String,
    logo: egui::TextureHandle,
    queue_scroll: bool,
    back_requested: bool,
    last_frame: Instant,
}

impl<'a> PonosApp<'a> {
    pub fn new(cc: &eframe::CreationContext<'_>, shared: &'a mut Shared) -> PonosApp<'a> {
        let ctx = cc.egui_ctx.clone();
        theme::install_fonts(&ctx);
        theme::install_styles(&ctx);
        shared.signals.attach(Some(&ctx));
        shared.player.attach(&ctx);
        let palette = Palette::neutral();
        theme::apply(&ctx, &palette);
        let (rgba, width, height) = crate::shell::icon_rgba(96);
        let logo = ctx.load_texture("logo", egui::ColorImage::from_rgba_unmultiplied([width as usize, height as usize], &rgba), egui::TextureOptions::LINEAR);
        let route = shared.route.clone();
        let page = Page::open(&route, &ctx, &shared.api, &shared.config);
        PonosApp {
            images: Images::new(&ctx, &shared.api),
            library: Library::load(&ctx, &shared.api),
            spectrum: Spectrum::new(64),
            entry: Entry { page, id: 1 },
            back: Vec::new(),
            forward: Vec::new(),
            next_id: 2,
            palette,
            palette_from: palette,
            palette_target: palette,
            palette_changed: Instant::now(),
            palette_applied: None,
            toasts: Vec::new(),
            finished: Arc::new(Mutex::new(Vec::new())),
            seek_drag: None,
            scan: None,
            scan_polled: Instant::now().checked_sub(Duration::from_secs(30)).unwrap_or_else(Instant::now),
            scan_running: false,
            title: String::new(),
            logo,
            queue_scroll: true,
            back_requested: false,
            last_frame: Instant::now(),
            shared,
        }
    }

    fn navigate(&mut self, ctx: &egui::Context, route: Route) {
        if self.entry.page.route() == route && !matches!(route, Route::Search(..)) {
            return;
        }
        let page = Page::open(&route, ctx, &self.shared.api, &self.shared.config);
        let previous = std::mem::replace(&mut self.entry, Entry { page, id: self.next_id });
        self.next_id += 1;
        self.back.push(previous);
        if self.back.len() > 50 {
            self.back.remove(0);
        }
        self.forward.clear();
        self.shared.route = route;
    }

    fn go_back(&mut self) {
        if let Some(previous) = self.back.pop() {
            let current = std::mem::replace(&mut self.entry, previous);
            self.forward.push(current);
            self.shared.route = self.entry.page.route();
        }
    }

    fn go_forward(&mut self) {
        if let Some(next) = self.forward.pop() {
            let current = std::mem::replace(&mut self.entry, next);
            self.back.push(current);
            self.shared.route = self.entry.page.route();
        }
    }

    fn toggle_queue(&mut self, visible: bool) {
        self.shared.show_queue = visible;
        self.queue_scroll = true;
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
                Err(error) => format!("Ошибка: {error:#}"),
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
                self.toast(format!("Добавлено в очередь: {count}"));
            }
            Action::PlayNext(tracks) => {
                player.play_next(tracks);
                self.toast("Будет играть следующим");
            }
            Action::Radio(track) => {
                self.toast("Собираю радио…");
                self.run_player_job(ctx, move |_, player| player.start_radio(track));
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
                        Ok("Трек добавлен в загрузки".into())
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
            Action::EnqueueAlbum(id) => self.run_player_job(ctx, move |api, player| {
                let details: AlbumDetails = api.get(&format!("/api/albums/{id}"))?;
                player.enqueue(details.tracks);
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
            Action::Background(job) => self.background(ctx, job),
            Action::Toast(message) => self.toast(message),
            Action::TogglePlay => player.toggle(),
            Action::Restart => {
                self.shared.player.shutdown();
                crate::shell::restart();
            }
        }
    }

    fn poll_library(&mut self, ctx: &egui::Context) {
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

    fn update_palette(&mut self, ctx: &egui::Context, track: Option<&Track>) {
        let target = if self.shared.config.cover_theme {
            track.and_then(|track| track.cover()).and_then(|url| self.images.palette(&url)).unwrap_or_else(Palette::neutral)
        } else {
            Palette::neutral()
        };
        if target != self.palette_target {
            self.palette_from = self.palette;
            self.palette_target = target;
            self.palette_changed = Instant::now();
        }
        let t = (self.palette_changed.elapsed().as_secs_f32() / 0.7).min(1.0);
        let eased = 1.0 - (1.0 - t).powi(3);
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
        let (space, slash, find, back, forward, next, previous, escape) = ctx.input(|input| {
            (
                input.key_pressed(Key::Space),
                input.key_pressed(Key::Slash),
                input.modifiers.command && input.key_pressed(Key::F),
                (input.modifiers.alt && input.key_pressed(Key::ArrowLeft)) || input.pointer.button_pressed(PointerButton::Extra1),
                (input.modifiers.alt && input.key_pressed(Key::ArrowRight)) || input.pointer.button_pressed(PointerButton::Extra2),
                input.modifiers.command && input.key_pressed(Key::ArrowRight),
                input.modifiers.command && input.key_pressed(Key::ArrowLeft),
                input.key_pressed(Key::Escape),
            )
        });
        if back {
            self.go_back();
        }
        if forward {
            self.go_forward();
        }
        if find || (slash && !typing) {
            self.navigate(ctx, Route::Search(String::new(), SearchTab::Library));
        }
        if typing {
            return;
        }
        if space {
            self.shared.player.toggle();
        }
        if next {
            self.shared.player.next();
        }
        if previous {
            self.shared.player.previous();
        }
        if escape && matches!(self.entry.page, Page::NowPlaying) {
            self.go_back();
        }
    }

    fn sidebar(&mut self, ui: &mut Ui, actions: &mut Vec<Action>) {
        let palette = self.palette;
        egui::Panel::left("sidebar")
            .exact_size(220.0)
            .resizable(false)
            .frame(egui::Frame::new().fill(palette.mantle).inner_margin(egui::Margin { left: 12, right: 12, top: 18, bottom: 12 }))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.add_space(6.0);
                    ui.add(egui::Image::new(&self.logo).fit_to_exact_size(Vec2::splat(34.0)));
                    ui.label(RichText::new("ponos").font(theme::bold(22.0)).color(palette.text));
                    ui.label(RichText::new("music").size(13.0).color(palette.subtext0));
                });
                ui.add_space(22.0);
                let section = self.entry.page.section();
                let items = [
                    (Route::Home, icons::HOUSE, "Главная"),
                    (Route::Albums, icons::VINYL_RECORD, "Альбомы"),
                    (Route::Artists, icons::USER, "Артисты"),
                    (Route::Downloads, icons::DOWNLOAD_SIMPLE, "Загрузки"),
                    (Route::Settings, icons::GEAR, "Настройки"),
                ];
                for (route, icon, label) in items {
                    let active = section == route;
                    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 40.0), Sense::click());
                    if active || response.hovered() {
                        let fill = if active { palette.surface0 } else { palette.surface0.gamma_multiply(0.5) };
                        ui.painter().rect_filled(rect, CornerRadius::same(10), fill);
                    }
                    let color = if active { palette.text } else { palette.subtext0 };
                    let icon_color = if active { palette.accent } else { palette.subtext0 };
                    ui.painter().text(pos2(rect.left() + 22.0, rect.center().y), Align2::CENTER_CENTER, icon, FontId::proportional(18.0), icon_color);
                    ui.painter().text(pos2(rect.left() + 44.0, rect.center().y), Align2::LEFT_CENTER, label, FontId::proportional(14.0), color);
                    if response.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                        actions.push(Action::Open(route));
                    }
                    ui.add_space(2.0);
                }
                ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
                    let status = if self.library.albums.error().is_some() {
                        ("сервер недоступен", Color32::from_rgb(0xf3, 0x8b, 0xa8))
                    } else if self.scan_running {
                        ("сканирование…", palette.accent)
                    } else {
                        ("", palette.subtext0)
                    };
                    if !status.0.is_empty() {
                        ui.label(RichText::new(status.0).small().color(status.1));
                    }
                });
            });
    }

    fn player_bar(&mut self, ui: &mut Ui, actions: &mut Vec<Action>, track: Option<&Track>) {
        let palette = self.palette;
        let player = self.shared.player.clone();
        let (playing, shuffle, repeat, quality, volume, error) =
            player.with(|state| (state.playing, state.shuffle, state.repeat, state.quality.clone(), state.volume, state.error.clone()));
        egui::Panel::bottom("player")
            .exact_size(88.0)
            .resizable(false)
            .frame(egui::Frame::new().fill(palette.mantle).inner_margin(egui::Margin::symmetric(16, 0)))
            .show(ui, |ui| {
                let rect = ui.max_rect();
                ui.painter().line_segment([rect.left_top(), rect.right_top()], Stroke::new(1.0, palette.surface0));
                let bands = &self.spectrum.bands;
                let bar_width = rect.width() / bands.len() as f32;
                for (index, level) in bands.iter().enumerate() {
                    let height = level * rect.height() * 0.9;
                    if height < 1.0 {
                        continue;
                    }
                    let x = rect.left() + index as f32 * bar_width;
                    let bar = Rect::from_min_max(pos2(x + 1.0, rect.bottom() - height), pos2(x + bar_width - 1.0, rect.bottom()));
                    ui.painter().rect_filled(bar, CornerRadius::same(2), palette.accent.gamma_multiply(0.07 + level * 0.08));
                }
                let left = Rect::from_min_size(rect.min, vec2(320.0, rect.height()));
                let right_width = 330.0;
                let right = Rect::from_min_max(pos2(rect.right() - right_width, rect.top()), rect.max);
                let center = Rect::from_min_max(pos2(left.right() + 12.0, rect.top()), pos2(right.left() - 12.0, rect.bottom()));

                if let Some(track) = track {
                    let cover = Rect::from_min_size(pos2(left.left(), left.center().y - 28.0), Vec2::splat(56.0));
                    paint_track_cover(ui, &mut self.images, &palette, track, cover);
                    let cover_response = ui.interact(cover, ui.scope_id().with("cover"), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
                    if cover_response.clicked() {
                        if matches!(self.entry.page, Page::NowPlaying) {
                            self.back_requested = true;
                        } else {
                            actions.push(Action::Open(Route::NowPlaying));
                        }
                    }
                    let text_left = cover.right() + 12.0;
                    let width = left.right() - text_left - 8.0;
                    let title = widgets::elided(ui, &track.title, FontId::proportional(14.0), palette.text, width);
                    let artist = widgets::elided(ui, &track.artist, FontId::proportional(12.5), palette.subtext0, width);
                    let top = left.center().y - (title.size().y + artist.size().y + 3.0) / 2.0;
                    ui.painter().galley(pos2(text_left, top), title.clone(), palette.text);
                    let artist_rect = Rect::from_min_size(pos2(text_left, top + title.size().y + 3.0), artist.size());
                    ui.painter().galley(artist_rect.min, artist, palette.subtext0);
                    let artist_response = ui.interact(artist_rect, ui.scope_id().with("artist"), Sense::click());
                    if artist_response.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                        if track.is_youtube() {
                            actions.push(Action::Open(Route::Search(track.artist.clone(), SearchTab::Youtube)));
                        } else if track.album_artist_id > 0 {
                            actions.push(Action::Open(Route::Artist(track.album_artist_id)));
                        }
                    }
                }

                let controls_y = center.top() + 26.0;
                let mid = center.center().x;
                let small = 17.0;
                let positions = [
                    (-104.0, icons::SHUFFLE),
                    (-54.0, icons::SKIP_BACK),
                    (54.0, icons::SKIP_FORWARD),
                    (104.0, if repeat == Repeat::One { icons::REPEAT_ONCE } else { icons::REPEAT }),
                ];
                for (offset, icon) in positions {
                    let button = Rect::from_center_size(pos2(mid + offset, controls_y), Vec2::splat(34.0));
                    let response = ui.interact(button, ui.scope_id().with(icon), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
                    let active = (icon == icons::SHUFFLE && shuffle) || ((icon == icons::REPEAT || icon == icons::REPEAT_ONCE) && repeat != Repeat::Off);
                    if response.hovered() {
                        ui.painter().circle_filled(button.center(), 17.0, palette.surface0);
                    }
                    let color = if active {
                        palette.accent
                    } else if response.hovered() {
                        palette.text
                    } else {
                        palette.subtext1
                    };
                    let glyph = if icon == icons::SKIP_BACK {
                        egui_phosphor::fill::SKIP_BACK
                    } else if icon == icons::SKIP_FORWARD {
                        egui_phosphor::fill::SKIP_FORWARD
                    } else {
                        icon
                    };
                    ui.painter().text(button.center(), Align2::CENTER_CENTER, glyph, FontId::new(small, FontFamily::Name(ICONS.into())), color);
                    if response.clicked() {
                        match icon {
                            icon if icon == icons::SHUFFLE => player.toggle_shuffle(),
                            icon if icon == icons::SKIP_BACK => player.previous(),
                            icon if icon == icons::SKIP_FORWARD => player.next(),
                            _ => player.cycle_repeat(),
                        }
                    }
                }
                let play = Rect::from_center_size(pos2(mid, controls_y), Vec2::splat(40.0));
                let play_response = ui.interact(play, ui.scope_id().with("play"), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
                let fill = if play_response.hovered() { theme::mix_colors(palette.text, palette.accent, 0.85) } else { palette.text };
                ui.painter().circle_filled(play.center(), 20.0, fill);
                if player.is_buffering() {
                    let angle = ui.input(|input| input.time) as f32 * 5.0;
                    let radius = 8.0;
                    let start = play.center() + vec2(angle.cos(), angle.sin()) * radius;
                    let end = play.center() + vec2((angle + 4.0).cos(), (angle + 4.0).sin()) * radius;
                    ui.painter().line_segment([start, end], Stroke::new(2.5, palette.base));
                    ui.ctx().request_repaint();
                } else {
                    let glyph = if playing { egui_phosphor::fill::PAUSE } else { egui_phosphor::fill::PLAY };
                    let nudge = if playing { 0.0 } else { 1.5 };
                    ui.painter().text(
                        play.center() + vec2(nudge, 0.0),
                        Align2::CENTER_CENTER,
                        glyph,
                        FontId::new(18.0, FontFamily::Name(ICONS.into())),
                        palette.base,
                    );
                }
                if play_response.clicked() {
                    player.toggle();
                }

                let duration = track.and_then(|track| track.duration).unwrap_or(0.0);
                let position = player.position().min(duration.max(0.0));
                let bar_y = center.top() + 62.0;
                let bar_width = (center.width() - 120.0).clamp(120.0, 560.0);
                let bar = Rect::from_center_size(pos2(mid, bar_y), vec2(bar_width, 14.0));
                let bar_response = ui.interact(bar, ui.scope_id().with("seek"), Sense::click_and_drag());
                let pointer_fraction =
                    bar_response.interact_pointer_pos().or(bar_response.hover_pos()).map(|pointer| ((pointer.x - bar.left()) / bar.width()).clamp(0.0, 1.0));
                if bar_response.dragged() || bar_response.drag_started() {
                    self.seek_drag = pointer_fraction;
                }
                if (bar_response.drag_stopped() || bar_response.clicked()) && duration > 0.0 {
                    if let Some(fraction) = pointer_fraction.or(self.seek_drag) {
                        player.seek(fraction as f64 * duration);
                    }
                    self.seek_drag = None;
                }
                let fraction = self.seek_drag.unwrap_or(if duration > 0.0 { (position / duration) as f32 } else { 0.0 });
                let line = Rect::from_center_size(bar.center(), vec2(bar.width(), 4.0));
                ui.painter().rect_filled(line, CornerRadius::same(2), palette.surface1);
                ui.painter().rect_filled(Rect::from_min_size(line.min, vec2(line.width() * fraction, 4.0)), CornerRadius::same(2), palette.text);
                if bar_response.hovered() || self.seek_drag.is_some() {
                    ui.painter().circle_filled(pos2(line.left() + line.width() * fraction, line.center().y), 6.0, palette.text);
                }
                let shown = if let Some(drag) = self.seek_drag { drag as f64 * duration } else { position };
                ui.painter().text(
                    pos2(bar.left() - 10.0, bar_y),
                    Align2::RIGHT_CENTER,
                    format_duration(Some(shown)),
                    FontId::proportional(11.5),
                    palette.subtext0,
                );
                ui.painter().text(
                    pos2(bar.right() + 10.0, bar_y),
                    Align2::LEFT_CENTER,
                    format_duration(Some(duration)),
                    FontId::proportional(11.5),
                    palette.subtext0,
                );
                if let Some(error) = &error {
                    ui.painter().text(
                        pos2(mid, rect.bottom() - 6.0),
                        Align2::CENTER_BOTTOM,
                        error,
                        FontId::proportional(10.5),
                        Color32::from_rgb(0xf3, 0x8b, 0xa8),
                    );
                }

                let mut right_ui = ui.new_child(egui::UiBuilder::new().max_rect(right).layout(egui::Layout::right_to_left(egui::Align::Center)));
                let volume_rect = right_ui.allocate_exact_size(vec2(100.0, 20.0), Sense::hover()).0;
                let volume_response = right_ui.interact(volume_rect, right_ui.scope_id().with("volume"), Sense::click_and_drag());
                if let Some(pointer) = volume_response.interact_pointer_pos()
                    && (volume_response.dragged() || volume_response.clicked() || volume_response.drag_started())
                {
                    player.set_volume((pointer.x - volume_rect.left()) / volume_rect.width());
                }
                if volume_response.hovered() {
                    let scroll = right_ui.input(|input| input.smooth_scroll_delta.y);
                    if scroll != 0.0 {
                        player.set_volume(volume + scroll / 600.0);
                    }
                }
                let volume_line = Rect::from_center_size(volume_rect.center(), vec2(volume_rect.width(), 4.0));
                right_ui.painter().rect_filled(volume_line, CornerRadius::same(2), palette.surface1);
                right_ui.painter().rect_filled(
                    Rect::from_min_size(volume_line.min, vec2(volume_line.width() * volume, 4.0)),
                    CornerRadius::same(2),
                    palette.text,
                );
                if volume_response.hovered() || volume_response.dragged() {
                    right_ui.painter().circle_filled(pos2(volume_line.left() + volume_line.width() * volume, volume_line.center().y), 5.0, palette.text);
                }
                let view = ButtonColors { palette };
                let speaker = if volume <= 0.001 {
                    icons::SPEAKER_X
                } else if volume < 0.5 {
                    icons::SPEAKER_LOW
                } else {
                    icons::SPEAKER_HIGH
                };
                if bar_button(&mut right_ui, &view, speaker, false).clicked() {
                    player.set_volume(if volume > 0.001 { 0.0 } else { 0.8 });
                }
                if bar_button(&mut right_ui, &view, icons::QUEUE, self.shared.show_queue).on_hover_text("Очередь").clicked() {
                    self.toggle_queue(!self.shared.show_queue);
                }
                let labels = [("original", "Оригинал"), ("high", "Opus 160"), ("low", "Opus 64")];
                let selected = labels.iter().find(|(key, _)| *key == quality).map(|(_, label)| *label).unwrap_or("Оригинал");
                egui::ComboBox::from_id_salt("quality").selected_text(selected).width(96.0).show_ui(&mut right_ui, |ui| {
                    for (key, label) in labels {
                        if ui.selectable_label(quality == key, label).clicked() {
                            player.set_quality(key);
                        }
                    }
                });
                if let Some(track) = track {
                    if track.is_youtube() && bar_button(&mut right_ui, &view, icons::DOWNLOAD_SIMPLE, false).on_hover_text("Скачать в библиотеку").clicked()
                    {
                        actions.push(Action::DownloadYoutube(track.clone()));
                    }
                    if bar_button(&mut right_ui, &view, icons::RADIO, false).on_hover_text("Радио по треку").clicked() {
                        actions.push(Action::Radio(track.clone()));
                    }
                }
            });
    }

    fn queue_panel(&mut self, ui: &mut Ui) {
        if !self.shared.show_queue {
            return;
        }
        let palette = self.palette;
        let player = self.shared.player.clone();
        let (queue, index) = player.with(|state| (state.queue.clone(), state.index));
        egui::Panel::right("queue")
            .exact_size(370.0)
            .resizable(false)
            .frame(egui::Frame::new().fill(palette.mantle).inner_margin(egui::Margin { left: 14, right: 8, top: 16, bottom: 8 }))
            .show(ui, |ui| {
                let colors = ButtonColors { palette };
                ui.horizontal(|ui| {
                    ui.label(RichText::new(format!("Очередь · {}", queue.len())).font(theme::display(16.0)));
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if bar_button(ui, &colors, icons::X, false).clicked() {
                            self.toggle_queue(false);
                        }
                        if bar_button(ui, &colors, icons::TRASH, false).on_hover_text("Очистить следующие").clicked() {
                            player.clear_upcoming();
                        }
                    });
                });
                ui.add_space(8.0);
                let row = 50.0;
                let scroll_to = if self.queue_scroll { index } else { None };
                self.queue_scroll = false;
                let mut area = egui::ScrollArea::vertical().auto_shrink(false);
                if let Some(current) = scroll_to {
                    area = area.vertical_scroll_offset((current as f32 * row - 120.0).max(0.0));
                }
                area.show_rows(ui, row, queue.len(), |ui, range| {
                    for position in range {
                        let track = &queue[position];
                        let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), row), Sense::click());
                        let current = Some(position) == index;
                        let past = index.is_some_and(|index| position < index);
                        if current {
                            ui.painter().rect_filled(rect, CornerRadius::same(8), palette.surface0);
                        } else if response.hovered() {
                            ui.painter().rect_filled(rect, CornerRadius::same(8), palette.surface0.gamma_multiply(0.7));
                        }
                        let cover = Rect::from_min_size(pos2(rect.left() + 4.0, rect.center().y - 18.0), Vec2::splat(36.0));
                        paint_track_cover(ui, &mut self.images, &palette, track, cover);
                        if past {
                            ui.painter().rect_filled(cover, CornerRadius::same(6), palette.mantle.gamma_multiply(0.55));
                        }
                        let text_left = cover.right() + 10.0;
                        let right = rect.right() - 60.0;
                        let title_color = if current {
                            palette.accent
                        } else if past {
                            palette.overlay1
                        } else {
                            palette.text
                        };
                        let title = widgets::elided(ui, &track.title, FontId::proportional(13.0), title_color, right - text_left);
                        let artist = widgets::elided(ui, &track.artist, FontId::proportional(11.5), palette.subtext0, right - text_left);
                        let top = rect.center().y - (title.size().y + artist.size().y + 2.0) / 2.0;
                        ui.painter().galley(pos2(text_left, top), title.clone(), title_color);
                        ui.painter().galley(pos2(text_left, top + title.size().y + 2.0), artist, palette.subtext0);
                        let remove = Rect::from_center_size(pos2(rect.right() - 16.0, rect.center().y), Vec2::splat(26.0));
                        let remove_hovered = ui.rect_contains_pointer(remove);
                        if response.hovered() && !current {
                            ui.painter().text(
                                remove.center(),
                                Align2::CENTER_CENTER,
                                icons::X,
                                FontId::proportional(14.0),
                                if remove_hovered { palette.text } else { palette.subtext0 },
                            );
                        }
                        ui.painter().text(
                            pos2(rect.right() - 36.0, rect.center().y),
                            Align2::RIGHT_CENTER,
                            format_duration(track.duration),
                            FontId::proportional(11.5),
                            palette.subtext0,
                        );
                        if response.clicked() {
                            if remove_hovered && !current {
                                player.remove(position);
                            } else {
                                player.jump(position);
                            }
                        }
                        response.context_menu(|ui| {
                            if ui.button("Играть следующим").clicked() {
                                if let Some(current) = index {
                                    let target = if position > current { current + 1 } else { current };
                                    player.move_track(position, target);
                                }
                                ui.close();
                            }
                            if ui.button("Убрать из очереди").clicked() {
                                player.remove(position);
                                ui.close();
                            }
                        });
                    }
                });
            });
    }

    fn toasts(&mut self, ctx: &egui::Context) {
        let finished: Vec<String> = std::mem::take(&mut *self.finished.lock());
        for message in finished {
            self.toast(message);
        }
        self.toasts.retain(|(_, created)| created.elapsed() < Duration::from_secs(4));
        if self.toasts.is_empty() {
            return;
        }
        ctx.request_repaint_after(Duration::from_millis(500));
        let palette = self.palette;
        egui::Area::new(egui::Id::unique("toasts")).anchor(Align2::RIGHT_BOTTOM, vec2(-20.0, -104.0)).interactable(false).show(ctx, |ui| {
            for (message, _) in &self.toasts {
                egui::Frame::new()
                    .fill(palette.surface0)
                    .corner_radius(CornerRadius::same(10))
                    .inner_margin(egui::Margin::symmetric(14, 10))
                    .stroke(Stroke::new(1.0, palette.surface1))
                    .show(ui, |ui| {
                        ui.set_max_width(380.0);
                        ui.label(RichText::new(message).color(palette.text));
                    });
                ui.add_space(6.0);
            }
        });
    }
}

struct ButtonColors {
    palette: Palette,
}

fn bar_button(ui: &mut Ui, colors: &ButtonColors, icon: &str, active: bool) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(Vec2::splat(32.0), Sense::click());
    if response.hovered() {
        ui.painter().circle_filled(rect.center(), 16.0, colors.palette.surface0);
    }
    let color = if active {
        colors.palette.accent
    } else if response.hovered() {
        colors.palette.text
    } else {
        colors.palette.subtext1
    };
    ui.painter().text(rect.center(), Align2::CENTER_CENTER, icon, FontId::proportional(18.0), color);
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

fn paint_track_cover(ui: &Ui, images: &mut Images, palette: &Palette, track: &Track, rect: Rect) {
    let texture = track.cover().and_then(|url| images.texture(&url));
    match texture {
        Some(texture) => {
            let size = texture.resolution_vec2();
            let aspect = size.x / size.y.max(1.0);
            let uv = if aspect > 1.0 {
                let width = 1.0 / aspect;
                Rect::from_min_max(pos2((1.0 - width) / 2.0, 0.0), pos2((1.0 + width) / 2.0, 1.0))
            } else {
                Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0))
            };
            egui::Image::new(&texture).uv(uv).corner_radius(CornerRadius::same(6)).paint_at(ui, rect);
        }
        None => {
            ui.painter().rect_filled(rect, CornerRadius::same(6), palette.surface0);
            ui.painter().text(rect.center(), Align2::CENTER_CENTER, icons::MUSIC_NOTE, FontId::proportional(rect.width() * 0.4), palette.overlay0);
        }
    }
}

impl eframe::App for PonosApp<'_> {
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
        let dt = self.last_frame.elapsed().as_secs_f32().min(0.1);
        self.last_frame = Instant::now();
        self.images.begin_frame();
        self.poll_library(&ctx);
        let track = self.shared.player.current();
        let playing = self.shared.player.is_playing();
        self.update_palette(&ctx, track.as_ref());
        self.spectrum.update(&self.shared.player, playing, dt);
        if playing || self.spectrum.bands.iter().any(|band| *band > 0.001) {
            ctx.request_repaint_after(Duration::from_millis(33));
        }
        let title = match &track {
            Some(track) => format!("{} — {} · ponos", track.artist, track.title),
            None => "ponos".to_string(),
        };
        if title != self.title {
            ctx.send_viewport_cmd(egui::ViewportCommand::Title(title.clone()));
            self.title = title;
        }
        self.handle_keys(&ctx);

        let mut actions: Vec<Action> = Vec::new();
        self.player_bar(root, &mut actions, track.as_ref());
        self.sidebar(root, &mut actions);
        self.queue_panel(root);
        let palette = self.palette;
        let can_back = !self.back.is_empty();
        let can_forward = !self.forward.is_empty();
        let mut back_clicked = false;
        let mut forward_clicked = false;
        let notice = self.shared.notice.clone();
        let output_error = self.shared.player.output_error();
        let mut dismiss = false;
        egui::CentralPanel::no_frame().frame(egui::Frame::new().fill(palette.base)).show(root, |ui| {
            let scrolls = self.entry.page.scrolls();
            let id = self.entry.id;
            let current = track.as_ref().map(|track| track.key());
            let mut view = View {
                api: &self.shared.api,
                images: &mut self.images,
                palette,
                actions: &mut actions,
                library: &self.library,
                current,
                track: track.clone(),
                playing,
                bands: self.spectrum.bands.clone(),
                config: &mut self.shared.config,
                running: &self.shared.running,
                backend_embedded: self.shared.embedded,
            };
            let header = |ui: &mut Ui, view: &View, back: &mut bool, forward: &mut bool, dismiss: &mut bool| {
                ui.horizontal(|ui| {
                    ui.add_enabled_ui(can_back, |ui| {
                        if widgets::icon_button(ui, view, icons::ARROW_LEFT, 16.0, false).on_hover_text("Назад (Alt+←)").clicked() {
                            *back = true;
                        }
                    });
                    ui.add_enabled_ui(can_forward, |ui| {
                        if widgets::icon_button(ui, view, icons::ARROW_RIGHT, 16.0, false).on_hover_text("Вперёд (Alt+→)").clicked() {
                            *forward = true;
                        }
                    });
                });
                for message in [notice.as_deref(), output_error.as_deref()].into_iter().flatten() {
                    widgets::panel(ui, view.palette, |ui| {
                        ui.horizontal(|ui| {
                            ui.label(RichText::new(format!("{}  {message}", icons::WARNING)).color(view.palette.text));
                            if ui.small_button("скрыть").clicked() {
                                *dismiss = true;
                            }
                        });
                    });
                    ui.add_space(8.0);
                }
            };
            let margin = egui::Margin { left: 28, right: 24, top: 12, bottom: 0 };
            if scrolls {
                egui::ScrollArea::vertical().id_salt(("page", id)).auto_shrink(false).show(ui, |ui| {
                    egui::Frame::new().inner_margin(margin).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        header(ui, &view, &mut back_clicked, &mut forward_clicked, &mut dismiss);
                        self.entry.page.show(ui, &mut view);
                        ui.add_space(40.0);
                    });
                });
            } else {
                egui::Frame::new().inner_margin(margin).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.set_height(ui.available_height());
                    header(ui, &view, &mut back_clicked, &mut forward_clicked, &mut dismiss);
                    self.entry.page.show(ui, &mut view);
                });
            }
        });
        if dismiss {
            self.shared.notice = None;
        }
        if back_clicked || self.back_requested {
            self.back_requested = false;
            self.go_back();
        }
        if forward_clicked {
            self.go_forward();
        }
        for action in actions {
            self.handle(&ctx, action);
        }
        self.toasts(&ctx);
    }
}

pub fn run_window(shared: &mut Shared) -> eframe::Result {
    let (rgba, width, height) = crate::shell::icon_rgba(128);
    let size = if shared.size.x > 100.0 { shared.size } else { vec2(1280.0, 820.0) };
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("ponos")
            .with_app_id("ponos")
            .with_inner_size(size)
            .with_min_inner_size([900.0, 560.0])
            .with_icon(egui::IconData { rgba, width, height }),
        run_and_return: true,
        ..Default::default()
    };

    eframe::run_native("ponos", options, Box::new(|cc| Ok(Box::new(PonosApp::new(cc, shared)))))
}
