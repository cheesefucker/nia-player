use std::time::{Duration, Instant};

use egui::{Align, Align2, Color32, CornerRadius, FontId, Layout, Rect, RichText, Sense, Ui, Vec2, pos2, vec2};
use egui_phosphor::regular as icons;
use rand::seq::SliceRandom;
use serde_json::json;

use super::widgets::{self, TrackColumns};
use super::{Action, Route, View};
use crate::api::{
    Album, AlbumDetails, Api, Artist, ArtistDetails, ArtistExternal, ArtistTop, Download, Fetch, MbStatus, ScanStatus, SearchResult, SoulseekSearch,
    SourcesStatus, Track, YtmAlbum, YtmAlbumCard, YtmArtist, YtmArtistCard, YtmSearch, encode, format_bytes, format_duration, format_long_duration,
    remote_image,
};
use crate::config::DesktopConfig;
use crate::theme;

pub enum Page {
    Home(Box<HomePage>),
    Albums(AlbumsPage),
    Artists(ArtistsPage),
    Album(AlbumPage),
    Artist(Box<ArtistPage>),
    YtmArtist(YtmArtistPage),
    YtmAlbum(YtmAlbumPage),
    Downloads(DownloadsPage),
    Settings(Box<SettingsPage>),
    NowPlaying,
}

impl Page {
    pub fn open(route: &Route, ctx: &egui::Context, api: &Api, config: &DesktopConfig) -> Page {
        match route {
            Route::Home => Page::Home(Box::new(HomePage::new(String::new(), SearchTab::Library))),
            Route::Search(query, tab) => {
                let mut page = HomePage::new(query.clone(), *tab);
                page.focus = true;
                Page::Home(Box::new(page))
            }
            Route::Albums => Page::Albums(AlbumsPage { sort: AlbumSort::Added, filter: String::new() }),
            Route::Artists => Page::Artists(ArtistsPage { filter: String::new() }),
            Route::Album(id) => Page::Album(AlbumPage::new(ctx, api, *id)),
            Route::Artist(id) => Page::Artist(Box::new(ArtistPage::new(ctx, api, *id))),
            Route::YtmArtist(id) => Page::YtmArtist(YtmArtistPage::new(ctx, api, id)),
            Route::YtmAlbum(id) => Page::YtmAlbum(YtmAlbumPage::new(ctx, api, id)),
            Route::Downloads => Page::Downloads(DownloadsPage::new(ctx, api)),
            Route::Settings => Page::Settings(Box::new(SettingsPage::new(ctx, api, config))),
            Route::NowPlaying => Page::NowPlaying,
        }
    }

    pub fn route(&self) -> Route {
        match self {
            Page::Home(page) => {
                if page.query.trim().is_empty() {
                    Route::Home
                } else {
                    Route::Search(page.query.clone(), page.tab)
                }
            }
            Page::Albums(_) => Route::Albums,
            Page::Artists(_) => Route::Artists,
            Page::Album(page) => Route::Album(page.id),
            Page::Artist(page) => Route::Artist(page.id),
            Page::YtmArtist(page) => Route::YtmArtist(page.id.clone()),
            Page::YtmAlbum(page) => Route::YtmAlbum(page.id.clone()),
            Page::Downloads(_) => Route::Downloads,
            Page::Settings(_) => Route::Settings,
            Page::NowPlaying => Route::NowPlaying,
        }
    }

    pub fn section(&self) -> Route {
        match self {
            Page::Home(_) => Route::Home,
            Page::Albums(_) | Page::Album(_) => Route::Albums,
            Page::Artists(_) | Page::Artist(_) => Route::Artists,
            Page::YtmArtist(_) | Page::YtmAlbum(_) => Route::Home,
            Page::Downloads(_) => Route::Downloads,
            Page::Settings(_) => Route::Settings,
            Page::NowPlaying => Route::NowPlaying,
        }
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        match self {
            Page::Home(page) => page.show(ui, view),
            Page::Albums(page) => page.show(ui, view),
            Page::Artists(page) => page.show(ui, view),
            Page::Album(page) => page.show(ui, view),
            Page::Artist(page) => page.show(ui, view),
            Page::YtmArtist(page) => page.show(ui, view),
            Page::YtmAlbum(page) => page.show(ui, view),
            Page::Downloads(page) => page.show(ui, view),
            Page::Settings(page) => page.show(ui, view),
            Page::NowPlaying => now_playing(ui, view),
        }
    }

    pub fn scrolls(&self) -> bool {
        !matches!(self, Page::NowPlaying)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchTab {
    Library,
    Youtube,
    Soulseek,
}

struct Pending<T> {
    query: String,
    fetch: Fetch<T>,
}

pub struct HomePage {
    pub query: String,
    pub tab: SearchTab,
    pub focus: bool,
    edited: Instant,
    library: Option<Pending<SearchResult>>,
    ytm: Option<Pending<YtmSearch>>,
    soulseek_id: Option<Pending<String>>,
    soulseek: Option<Fetch<SoulseekSearch>>,
    soulseek_polled: Instant,
    picks: Vec<Album>,
    random: Option<Fetch<Vec<Track>>>,
}

impl HomePage {
    fn new(query: String, tab: SearchTab) -> HomePage {
        HomePage {
            query,
            tab,
            focus: false,
            edited: Instant::now() - Duration::from_secs(5),
            library: None,
            ytm: None,
            soulseek_id: None,
            soulseek: None,
            soulseek_polled: Instant::now(),
            picks: Vec::new(),
            random: None,
        }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        ui.add_space(8.0);
        self.search_bar(ui, view);
        let query = self.query.trim().to_string();
        if query.is_empty() {
            self.landing(ui, view);
            return;
        }
        let settled = self.edited.elapsed() > Duration::from_millis(300);
        if !settled {
            ui.ctx().request_repaint_after(Duration::from_millis(320));
        }
        match self.tab {
            SearchTab::Library => {
                if settled && self.library.as_ref().is_none_or(|pending| pending.query != query) {
                    let api = view.api.clone();
                    let path = format!("/api/search?q={}", encode(&query));
                    self.library = Some(Pending { query: query.clone(), fetch: Fetch::spawn(ui.ctx(), move || api.get(&path)) });
                }
                if let Some(pending) = &self.library {
                    let fetch = pending.fetch.clone();
                    library_results(ui, view, &fetch);
                }
            }
            SearchTab::Youtube => {
                if settled && self.ytm.as_ref().is_none_or(|pending| pending.query != query) {
                    let api = view.api.clone();
                    let path = format!("/api/ytm/search?q={}", encode(&query));
                    self.ytm = Some(Pending { query: query.clone(), fetch: Fetch::spawn(ui.ctx(), move || api.get(&path)) });
                }
                if let Some(pending) = &self.ytm {
                    let fetch = pending.fetch.clone();
                    ytm_results(ui, view, &fetch);
                }
            }
            SearchTab::Soulseek => self.soulseek_results(ui, view, &query),
        }
    }

    fn search_bar(&mut self, ui: &mut Ui, view: &mut View) {
        egui::Frame::new()
            .fill(view.palette.elevated())
            .corner_radius(CornerRadius::same(26))
            .inner_margin(egui::Margin { left: 20, right: 8, top: 8, bottom: 8 })
            .stroke(egui::Stroke::new(1.0, view.palette.surface0))
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.label(widgets::glyph(icons::MAGNIFYING_GLASS, 20.0).color(view.palette.subtext0));
                    let tabs_width = 330.0;
                    let width = (ui.available_width() - tabs_width - 40.0).max(120.0);
                    let edit = ui.add(
                        egui::TextEdit::singleline(&mut self.query)
                            .hint_text("артист, альбом или трек")
                            .frame(egui::Frame::new())
                            .font(FontId::proportional(17.0))
                            .align(Align2::LEFT_CENTER)
                            .desired_width(width),
                    );
                    if self.focus {
                        edit.request_focus();
                        self.focus = false;
                    }
                    if edit.changed() {
                        self.edited = Instant::now();
                    }
                    if edit.has_focus() && ui.input(|input| input.key_pressed(egui::Key::Escape)) {
                        self.query.clear();
                    }
                    if edit.lost_focus() && ui.input(|input| input.key_pressed(egui::Key::Enter)) && self.tab == SearchTab::Soulseek {
                        self.soulseek_id = None;
                        self.soulseek = None;
                        self.edited = Instant::now() - Duration::from_secs(5);
                        self.start_soulseek(ui.ctx(), view);
                    }
                    if !self.query.is_empty() && widgets::icon_button(ui, view, icons::X, 16.0, false).clicked() {
                        self.query.clear();
                    }
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        for (tab, label) in [(SearchTab::Soulseek, "Soulseek"), (SearchTab::Youtube, "YouTube"), (SearchTab::Library, "Библиотека")] {
                            if widgets::chip(ui, view, label, self.tab == tab).clicked() {
                                self.tab = tab;
                            }
                        }
                    });
                });
            });
    }

    fn landing(&mut self, ui: &mut Ui, view: &mut View) {
        ui.add_space(14.0);
        ui.horizontal(|ui| {
            if let Some(stats) = view.library.stats.get() {
                ui.label(widgets::muted(
                    view,
                    format!("{} артистов · {} альбомов · {} треков · {}", stats.artists, stats.albums, stats.tracks, format_long_duration(stats.duration)),
                ));
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let loading = self.random.as_ref().is_some_and(|fetch| fetch.is_loading());
                let label = if loading { "загрузка…" } else { "Случайный микс" };
                if widgets::pill(ui, view, icons::SHUFFLE, label, true).clicked() && !loading {
                    let api = view.api.clone();
                    self.random = Some(Fetch::spawn(ui.ctx(), move || api.get("/api/tracks/random?limit=100")));
                }
            });
        });
        if let Some(tracks) = self.random.as_ref().and_then(|fetch| fetch.get()) {
            view.actions.push(Action::Play(tracks, 0));
            self.random = None;
        }
        let Some(albums) = view.library.albums.get() else {
            if let Some(error) = view.library.albums.error() {
                widgets::error(ui, &error);
            } else {
                widgets::spinner(ui, view);
            }
            return;
        };
        if albums.is_empty() {
            ui.add_space(40.0);
            ui.label(RichText::new("Библиотека пуста").font(theme::display(20.0)));
            ui.label(widgets::muted(view, "Укажите папку с музыкой в настройках или найдите музыку на YouTube и в Soulseek."));
            return;
        }
        if self.picks.is_empty() {
            let mut picks: Vec<Album> = albums.iter().skip(12).cloned().collect();
            picks.shuffle(&mut rand::rng());
            picks.truncate(12);
            self.picks = picks;
        }
        widgets::heading(ui, "Недавно добавленные");
        let recent: Vec<Album> = albums.iter().take(12).cloned().collect();
        widgets::album_grid(ui, view, &recent, 170.0);
        if !self.picks.is_empty() {
            ui.horizontal(|ui| {
                widgets::heading(ui, "Случайные альбомы");
                if widgets::icon_button(ui, view, icons::ARROWS_CLOCKWISE, 15.0, false).on_hover_text("Другие").clicked() {
                    self.picks.clear();
                }
            });
            let picks = self.picks.clone();
            widgets::album_grid(ui, view, &picks, 170.0);
        }
    }

    fn start_soulseek(&mut self, ctx: &egui::Context, view: &View) {
        let query = self.query.trim().to_string();
        if query.is_empty() {
            return;
        }
        let api = view.api.clone();
        let body = json!({"query": query});
        self.soulseek_id = Some(Pending {
            query,
            fetch: Fetch::spawn(ctx, move || {
                let response: serde_json::Value = api.post("/api/soulseek/search", Some(body))?;
                Ok(response["id"].as_str().unwrap_or_default().to_string())
            }),
        });
    }

    fn soulseek_results(&mut self, ui: &mut Ui, view: &mut View, query: &str) {
        ui.add_space(10.0);
        let current = self.soulseek_id.as_ref().is_some_and(|pending| pending.query == query);
        if !current {
            ui.horizontal(|ui| {
                ui.label(widgets::muted(view, "Поиск по сети Soulseek занимает до минуты."));
                if widgets::pill(ui, view, icons::MAGNIFYING_GLASS, "Искать в Soulseek", true).clicked() {
                    self.start_soulseek(ui.ctx(), view);
                }
            });
            return;
        }
        let Some(pending) = &self.soulseek_id else {
            return;
        };
        if let Some(error) = pending.fetch.error() {
            widgets::error(ui, &error);
            return;
        }
        let Some(id) = pending.fetch.get() else {
            widgets::spinner(ui, view);
            return;
        };
        let complete = self.soulseek.as_ref().and_then(|fetch| fetch.get()).is_some_and(|search| search.complete);
        let idle = self.soulseek.as_ref().is_none_or(|fetch| !fetch.is_loading());
        if !complete && idle && (self.soulseek.is_none() || self.soulseek_polled.elapsed() > Duration::from_millis(1500)) {
            let api = view.api.clone();
            let path = format!("/api/soulseek/search/{id}");
            self.soulseek_polled = Instant::now();
            self.soulseek = Some(Fetch::spawn(ui.ctx(), move || api.get(&path)));
        }
        if !complete {
            ui.ctx().request_repaint_after(Duration::from_millis(500));
        }
        let Some(search) = self.soulseek.as_ref().and_then(|fetch| fetch.get()) else {
            widgets::spinner(ui, view);
            return;
        };
        ui.horizontal(|ui| {
            if !search.complete {
                ui.add(egui::Spinner::new().size(14.0).color(view.palette.subtext0));
            }
            let state = if search.complete { "поиск завершён" } else { "идёт поиск" };
            ui.label(widgets::muted(view, format!("{state} · ответов: {} · вариантов: {}", search.response_count, search.results.len())));
        });
        ui.add_space(6.0);
        for candidate in search.results.iter().take(150) {
            widgets::panel(ui, view.palette, |ui| {
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        ui.set_width((ui.available_width() - 150.0).max(200.0));
                        ui.label(RichText::new(&candidate.name).strong());
                        let mut quality = vec![candidate.format.to_uppercase()];
                        if let Some(depth) = candidate.bit_depth.filter(|depth| *depth > 16) {
                            quality.push(format!("{depth} bit"));
                        }
                        if let Some(bitrate) = candidate.bitrate {
                            quality.push(format!("{bitrate} kbps"));
                        }
                        ui.label(widgets::muted(
                            view,
                            format!(
                                "{} · {} тр. · {} · {} · {}{}",
                                candidate.username,
                                candidate.track_count,
                                quality.join(" "),
                                format_bytes(Some(candidate.size)),
                                if candidate.free_slot { "свободный слот" } else { "очередь" },
                                if candidate.in_library { " · уже в библиотеке" } else { "" }
                            ),
                        ));
                        if !candidate.parent.is_empty() {
                            ui.label(RichText::new(&candidate.parent).small().color(view.palette.overlay1));
                        }
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if widgets::pill(ui, view, icons::DOWNLOAD_SIMPLE, "Скачать", !candidate.in_library).clicked() {
                            let body = json!({"username": candidate.username, "directory": candidate.directory, "title": candidate.name});
                            view.actions.push(Action::Background(Box::new(move |api: &Api| {
                                let _: serde_json::Value = api.post("/api/soulseek/download", Some(body))?;
                                Ok("Загрузка из Soulseek добавлена".into())
                            })));
                        }
                    });
                });
            });
            ui.add_space(6.0);
        }
    }
}

fn library_results(ui: &mut Ui, view: &mut View, fetch: &Fetch<SearchResult>) {
    let Some(result) = fetch.get() else {
        match fetch.error() {
            Some(error) => widgets::error(ui, &error),
            None => widgets::spinner(ui, view),
        }
        return;
    };
    if result.artists.is_empty() && result.albums.is_empty() && result.tracks.is_empty() {
        ui.add_space(20.0);
        ui.label(widgets::muted(view, "В библиотеке ничего не найдено. Попробуйте вкладку YouTube."));
        return;
    }
    if !result.tracks.is_empty() {
        widgets::heading(ui, "Треки");
        widgets::track_list(ui, view, &result.tracks, TrackColumns { cover: true, album: true, numbers: false });
    }
    if !result.albums.is_empty() {
        widgets::heading(ui, "Альбомы");
        widgets::album_grid(ui, view, &result.albums, 160.0);
    }
    if !result.artists.is_empty() {
        widgets::heading(ui, "Артисты");
        widgets::artist_grid(ui, view, &result.artists, 140.0);
    }
}

fn ytm_album_grid(ui: &mut Ui, view: &mut View, albums: &[YtmAlbumCard]) {
    widgets::grid(ui, albums, 160.0, 46.0, |ui, album, width| {
        let mut subtitle = vec![];
        if let Some(kind) = &album.kind {
            subtitle.push(kind.clone());
        }
        if let Some(year) = &album.year {
            subtitle.push(year.clone());
        }
        if subtitle.is_empty() {
            subtitle.push(album.artist.clone());
        }
        let card = widgets::card(ui, view, remote_image(album.thumbnail.as_deref()).as_deref(), &album.title, &subtitle.join(" · "), width, false);
        if card.open || card.play {
            view.actions.push(Action::Open(Route::YtmAlbum(album.browse_id.clone())));
        }
    });
}

fn ytm_artist_grid(ui: &mut Ui, view: &mut View, artists: &[YtmArtistCard]) {
    widgets::grid(ui, artists, 140.0, 46.0, |ui, artist, width| {
        let card = widgets::card(ui, view, remote_image(artist.thumbnail.as_deref()).as_deref(), &artist.name, "", width, true);
        if card.open {
            view.actions.push(Action::Open(Route::YtmArtist(artist.browse_id.clone())));
        }
    });
}

fn ytm_results(ui: &mut Ui, view: &mut View, fetch: &Fetch<YtmSearch>) {
    let Some(result) = fetch.get() else {
        match fetch.error() {
            Some(error) => widgets::error(ui, &error),
            None => widgets::spinner(ui, view),
        }
        return;
    };
    if !result.songs.is_empty() {
        widgets::heading(ui, "Треки");
        widgets::track_list(ui, view, &result.songs, TrackColumns { cover: true, album: true, numbers: false });
    }
    if !result.artists.is_empty() {
        widgets::heading(ui, "Артисты");
        ytm_artist_grid(ui, view, &result.artists);
    }
    if !result.albums.is_empty() {
        widgets::heading(ui, "Альбомы");
        ytm_album_grid(ui, view, &result.albums);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AlbumSort {
    Added,
    Title,
    Artist,
    Year,
}

pub struct AlbumsPage {
    sort: AlbumSort,
    filter: String,
}

fn matches(text: &str, filter: &str) -> bool {
    filter.is_empty() || text.to_lowercase().contains(&filter.to_lowercase())
}

impl AlbumsPage {
    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        ui.horizontal(|ui| {
            widgets::title(ui, "Альбомы");
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                for (sort, label) in
                    [(AlbumSort::Year, "по году"), (AlbumSort::Artist, "по артисту"), (AlbumSort::Title, "по названию"), (AlbumSort::Added, "новые")]
                {
                    if widgets::chip(ui, view, label, self.sort == sort).clicked() {
                        self.sort = sort;
                    }
                }
                widgets::text_input(ui, view, &mut self.filter, "фильтр", 180.0);
            });
        });
        ui.add_space(12.0);
        let Some(albums) = view.library.albums.get() else {
            widgets::spinner(ui, view);
            return;
        };
        let mut albums: Vec<Album> = albums.into_iter().filter(|album| matches(&album.title, &self.filter) || matches(&album.artist, &self.filter)).collect();
        match self.sort {
            AlbumSort::Added => {}
            AlbumSort::Title => albums.sort_by_key(|album| album.title.to_lowercase()),
            AlbumSort::Artist => albums.sort_by_key(|album| (album.artist.to_lowercase(), album.year.unwrap_or(0))),
            AlbumSort::Year => albums.sort_by_key(|album| std::cmp::Reverse(album.year.unwrap_or(0))),
        }
        widgets::album_grid(ui, view, &albums, 170.0);
    }
}

pub struct ArtistsPage {
    filter: String,
}

impl ArtistsPage {
    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        ui.horizontal(|ui| {
            widgets::title(ui, "Артисты");
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                widgets::text_input(ui, view, &mut self.filter, "фильтр", 180.0);
            });
        });
        ui.add_space(12.0);
        let Some(artists) = view.library.artists.get() else {
            widgets::spinner(ui, view);
            return;
        };
        let artists: Vec<Artist> = artists.into_iter().filter(|artist| matches(&artist.name, &self.filter)).collect();
        widgets::artist_grid(ui, view, &artists, 150.0);
    }
}

pub struct AlbumPage {
    pub id: i64,
    data: Fetch<AlbumDetails>,
}

impl AlbumPage {
    fn new(ctx: &egui::Context, api: &Api, id: i64) -> AlbumPage {
        let api = api.clone();
        AlbumPage { id, data: Fetch::spawn(ctx, move || api.get(&format!("/api/albums/{id}"))) }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(details) = self.data.get() else {
            match self.data.error() {
                Some(error) => widgets::error(ui, &error),
                None => widgets::spinner(ui, view),
            }
            return;
        };
        let album = &details.album;
        ui.horizontal(|ui| {
            widgets::cover(ui, view, album.cover().as_deref(), 220.0, 14.0);
            ui.add_space(18.0);
            ui.vertical(|ui| {
                ui.add_space(30.0);
                ui.label(widgets::muted(view, "АЛЬБОМ").small());
                ui.label(RichText::new(&album.title).font(theme::display(30.0)));
                ui.horizontal_wrapped(|ui| {
                    for (index, artist) in details.artists.iter().enumerate() {
                        if index > 0 {
                            ui.label(widgets::muted(view, ","));
                        }
                        if ui.link(RichText::new(&artist.name).color(view.palette.text).strong()).clicked() {
                            view.actions.push(Action::Open(Route::Artist(artist.id)));
                        }
                    }
                    let mut meta = vec![];
                    if let Some(year) = album.year {
                        meta.push(year.to_string());
                    }
                    meta.push(format!("{} тр.", details.tracks.len()));
                    meta.push(format_long_duration(album.duration));
                    ui.label(widgets::muted(view, format!("· {}", meta.join(" · "))));
                });
                ui.add_space(14.0);
                ui.horizontal(|ui| {
                    if widgets::pill(ui, view, icons::PLAY, "Играть", true).clicked() {
                        view.actions.push(Action::Play(details.tracks.clone(), 0));
                    }
                    if widgets::pill(ui, view, icons::SHUFFLE, "Перемешать", false).clicked() {
                        view.actions.push(Action::Shuffle(details.tracks.clone()));
                    }
                    if widgets::pill(ui, view, icons::LIST_PLUS, "В очередь", false).clicked() {
                        view.actions.push(Action::Enqueue(details.tracks.clone()));
                    }
                });
            });
        });
        if details.editions.len() > 1 {
            ui.add_space(12.0);
            ui.horizontal_wrapped(|ui| {
                ui.label(widgets::muted(view, "Издания:"));
                for edition in &details.editions {
                    let mut label = edition.title.clone();
                    if let Some(year) = edition.year {
                        label.push_str(&format!(" ({year})"));
                    }
                    if let Some(formats) = &edition.formats {
                        label.push_str(&format!(" · {formats}"));
                    }
                    if widgets::chip(ui, view, &label, edition.id == album.id).clicked() && edition.id != album.id {
                        view.actions.push(Action::Open(Route::Album(edition.id)));
                    }
                }
            });
        }
        ui.add_space(16.0);
        let discs: std::collections::BTreeSet<i64> = details.tracks.iter().map(|track| track.disc_no.unwrap_or(1)).collect();
        if discs.len() > 1 {
            for disc in discs {
                let tracks: Vec<Track> = details.tracks.iter().filter(|track| track.disc_no.unwrap_or(1) == disc).cloned().collect();
                widgets::heading(ui, &format!("Диск {disc}"));
                widgets::track_list(ui, view, &tracks, TrackColumns { cover: false, album: false, numbers: true });
            }
            return;
        }
        widgets::track_list(ui, view, &details.tracks, TrackColumns { cover: false, album: false, numbers: true });
    }
}

pub struct ArtistPage {
    pub id: i64,
    data: Fetch<ArtistDetails>,
    external: Fetch<ArtistExternal>,
    popular: Option<Fetch<Vec<Track>>>,
    bio_open: bool,
}

fn title_key(text: &str) -> String {
    let lower = text.to_lowercase();
    let cut = lower.split(['(', '[']).next().unwrap_or("").to_string();
    cut.chars().filter(|ch| ch.is_alphanumeric()).collect()
}

impl ArtistPage {
    fn new(ctx: &egui::Context, api: &Api, id: i64) -> ArtistPage {
        let details_api = api.clone();
        let external_api = api.clone();
        ArtistPage {
            id,
            data: Fetch::spawn(ctx, move || details_api.get(&format!("/api/artists/{id}"))),
            external: Fetch::spawn(ctx, move || external_api.get(&format!("/api/artists/{id}/external"))),
            popular: None,
            bio_open: false,
        }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(details) = self.data.get() else {
            match self.data.error() {
                Some(error) => widgets::error(ui, &error),
                None => widgets::spinner(ui, view),
            }
            return;
        };
        if self.popular.is_none() {
            let api = view.api.clone();
            let id = self.id;
            let name = details.name.clone();
            self.popular = Some(Fetch::spawn(ui.ctx(), move || {
                let tracks: Vec<Track> = api.get(&format!("/api/artists/{id}/tracks"))?;
                let top: ArtistTop = api.get(&format!("/api/artist-top?name={}", encode(&name))).unwrap_or_default();
                let mut ranked: Vec<(usize, Track)> = Vec::new();
                let mut seen = std::collections::HashSet::new();
                for (rank, title) in top.titles.iter().enumerate() {
                    let key = title_key(title);
                    if key.is_empty() {
                        continue;
                    }
                    if let Some(track) = tracks.iter().find(|track| title_key(&track.title) == key)
                        && seen.insert(track.id)
                    {
                        ranked.push((rank, track.clone()));
                    }
                }
                ranked.sort_by_key(|(rank, _)| *rank);
                let mut result: Vec<Track> = ranked.into_iter().map(|(_, track)| track).collect();
                for track in tracks {
                    if seen.insert(track.id) {
                        result.push(track);
                    }
                }
                Ok(result)
            }));
        }
        let external = self.external.get().filter(|external| external.available);
        let photo = format!("/api/artists/{}/photo", self.id);
        let fallback = details.albums.first().or(details.appears_on.first()).and_then(|album| album.cover());
        let image = if view.images.failed(&photo) { fallback } else { Some(photo) };
        ui.horizontal(|ui| {
            widgets::cover(ui, view, image.as_deref(), 190.0, 95.0);
            ui.add_space(20.0);
            ui.vertical(|ui| {
                ui.add_space(36.0);
                ui.label(widgets::muted(view, "АРТИСТ").small());
                ui.label(RichText::new(&details.name).font(theme::display(34.0)));
                if let Some(external) = &external {
                    let mut meta = vec![];
                    if let Some(country) = &external.country {
                        meta.push(country.clone());
                    }
                    match (external.begin, external.end) {
                        (Some(begin), Some(end)) => meta.push(format!("{begin}–{end}")),
                        (Some(begin), None) => meta.push(format!("с {begin}")),
                        _ => {}
                    }
                    meta.extend(external.genres.iter().take(4).cloned());
                    if !meta.is_empty() {
                        ui.label(widgets::muted(view, meta.join(" · ")));
                    }
                }
                ui.add_space(12.0);
                ui.horizontal(|ui| {
                    let tracks = self.popular.as_ref().and_then(|fetch| fetch.get());
                    if widgets::pill(ui, view, icons::PLAY, "Играть", true).clicked() {
                        match &tracks {
                            Some(tracks) => view.actions.push(Action::Play(tracks.clone(), 0)),
                            None => view.actions.push(Action::PlayArtist(self.id, false)),
                        }
                    }
                    if widgets::pill(ui, view, icons::SHUFFLE, "Перемешать", false).clicked() {
                        view.actions.push(Action::PlayArtist(self.id, true));
                    }
                    if widgets::pill(ui, view, icons::YOUTUBE_LOGO, "На YouTube", false).clicked() {
                        view.actions.push(Action::Open(Route::Search(details.name.clone(), SearchTab::Youtube)));
                    }
                });
            });
        });
        if let Some(bio) = external.as_ref().and_then(|external| external.bio.clone()) {
            ui.add_space(14.0);
            let width = ui.available_width().min(900.0);
            let rows = if self.bio_open { 100 } else { 4 };
            let galley = widgets::wrapped(ui, &bio.text, FontId::proportional(13.0), view.palette.subtext1, width, rows);
            let truncated = galley.rows.len() >= rows && !self.bio_open;
            let (rect, response) = ui.allocate_exact_size(galley.size(), Sense::click());
            ui.painter().galley(rect.min, galley, view.palette.subtext1);
            if truncated && response.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                self.bio_open = true;
            }
        }
        if let Some(tracks) = self.popular.as_ref().and_then(|fetch| fetch.get())
            && !tracks.is_empty()
        {
            widgets::heading(ui, "Популярное");
            let top: Vec<Track> = tracks.iter().take(10).cloned().collect();
            widgets::track_list(ui, view, &top, TrackColumns { cover: true, album: true, numbers: false });
        }
        if !details.albums.is_empty() {
            widgets::heading(ui, "Альбомы");
            widgets::album_grid(ui, view, &details.albums, 160.0);
        }
        if !details.appears_on.is_empty() {
            widgets::heading(ui, "Участие");
            widgets::album_grid(ui, view, &details.appears_on, 160.0);
        }
        if let Some(external) = &external {
            let missing: Vec<_> = external.releases.iter().filter(|release| !release.owned).collect();
            if !missing.is_empty() {
                widgets::heading(ui, "Нет в библиотеке");
                for release in missing.iter().take(40) {
                    ui.horizontal(|ui| {
                        let mut meta = vec![];
                        if let Some(kind) = &release.kind {
                            meta.push(kind.clone());
                        }
                        if let Some(year) = release.year {
                            meta.push(year.to_string());
                        }
                        ui.label(&release.title);
                        ui.label(widgets::muted(view, meta.join(" · ")));
                        if ui.small_button(format!("{} найти", icons::MAGNIFYING_GLASS)).clicked() {
                            view.actions.push(Action::Open(Route::Search(format!("{} {}", details.name, release.title), SearchTab::Youtube)));
                        }
                    });
                }
            }
            if !external.links.is_empty() {
                ui.add_space(12.0);
                ui.horizontal_wrapped(|ui| {
                    for link in &external.links {
                        ui.hyperlink_to(format!("{} {}", icons::ARROW_SQUARE_OUT, link.label), &link.url);
                    }
                });
            }
        }
    }
}

pub struct YtmArtistPage {
    pub id: String,
    data: Fetch<YtmArtist>,
}

impl YtmArtistPage {
    fn new(ctx: &egui::Context, api: &Api, id: &str) -> YtmArtistPage {
        let api = api.clone();
        let path = format!("/api/ytm/artist/{id}");
        YtmArtistPage { id: id.to_string(), data: Fetch::spawn(ctx, move || api.get(&path)) }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(artist) = self.data.get() else {
            match self.data.error() {
                Some(error) => widgets::error(ui, &error),
                None => widgets::spinner(ui, view),
            }
            return;
        };
        ui.horizontal(|ui| {
            widgets::cover(ui, view, remote_image(artist.thumbnail.as_deref()).as_deref(), 190.0, 95.0);
            ui.add_space(20.0);
            ui.vertical(|ui| {
                ui.add_space(36.0);
                ui.label(widgets::muted(view, "АРТИСТ · YOUTUBE MUSIC").small());
                ui.label(RichText::new(&artist.name).font(theme::display(34.0)));
                if let Some(listeners) = &artist.monthly_listeners {
                    ui.label(widgets::muted(view, format!("{listeners} слушателей в месяц")));
                }
                ui.add_space(12.0);
                ui.horizontal(|ui| {
                    if widgets::pill(ui, view, icons::PLAY, "Играть", true).clicked() && !artist.songs.is_empty() {
                        view.actions.push(Action::Play(artist.songs.clone(), 0));
                    }
                    if let Some(first) = artist.songs.first()
                        && widgets::pill(ui, view, icons::RADIO, "Радио", false).clicked()
                    {
                        view.actions.push(Action::Radio(first.clone()));
                    }
                });
            });
        });
        if let Some(description) = &artist.description {
            ui.add_space(12.0);
            let width = ui.available_width().min(900.0);
            let galley = widgets::wrapped(ui, description, FontId::proportional(13.0), view.palette.subtext1, width, 4);
            let (rect, _) = ui.allocate_exact_size(galley.size(), Sense::hover());
            ui.painter().galley(rect.min, galley, view.palette.subtext1);
        }
        if !artist.songs.is_empty() {
            widgets::heading(ui, "Треки");
            widgets::track_list(ui, view, &artist.songs, TrackColumns { cover: true, album: true, numbers: false });
        }
        if !artist.albums.is_empty() {
            widgets::heading(ui, "Альбомы");
            ytm_album_grid(ui, view, &artist.albums);
        }
        if !artist.singles.is_empty() {
            widgets::heading(ui, "Синглы и EP");
            ytm_album_grid(ui, view, &artist.singles);
        }
        if !artist.related.is_empty() {
            widgets::heading(ui, "Похожие артисты");
            ytm_artist_grid(ui, view, &artist.related);
        }
    }
}

pub struct YtmAlbumPage {
    pub id: String,
    data: Fetch<YtmAlbum>,
}

impl YtmAlbumPage {
    fn new(ctx: &egui::Context, api: &Api, id: &str) -> YtmAlbumPage {
        let api = api.clone();
        let path = format!("/api/ytm/album/{id}");
        YtmAlbumPage { id: id.to_string(), data: Fetch::spawn(ctx, move || api.get(&path)) }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(album) = self.data.get() else {
            match self.data.error() {
                Some(error) => widgets::error(ui, &error),
                None => widgets::spinner(ui, view),
            }
            return;
        };
        ui.horizontal(|ui| {
            widgets::cover(ui, view, remote_image(album.thumbnail.as_deref()).as_deref(), 220.0, 14.0);
            ui.add_space(18.0);
            ui.vertical(|ui| {
                ui.add_space(30.0);
                ui.label(widgets::muted(view, album.kind.clone().unwrap_or_else(|| "Альбом".into()).to_uppercase() + " · YOUTUBE MUSIC").small());
                ui.label(RichText::new(&album.title).font(theme::display(30.0)));
                ui.horizontal(|ui| {
                    match &album.artist_browse_id {
                        Some(browse_id) => {
                            if ui.link(RichText::new(&album.artist).color(view.palette.text).strong()).clicked() {
                                view.actions.push(Action::Open(Route::YtmArtist(browse_id.clone())));
                            }
                        }
                        None => {
                            ui.label(RichText::new(&album.artist).strong());
                        }
                    }
                    let mut meta = vec![];
                    if let Some(year) = &album.year {
                        meta.push(year.clone());
                    }
                    meta.push(format!("{} тр.", album.tracks.len()));
                    if let Some(duration) = album.duration {
                        meta.push(format_long_duration(duration));
                    }
                    ui.label(widgets::muted(view, format!("· {}", meta.join(" · "))));
                });
                if album.local_count > 0 {
                    ui.label(RichText::new(format!("{} {} треков уже в библиотеке", icons::CHECK, album.local_count)).color(view.palette.accent));
                }
                ui.add_space(12.0);
                ui.horizontal(|ui| {
                    if widgets::pill(ui, view, icons::PLAY, "Играть", true).clicked() {
                        view.actions.push(Action::Play(album.tracks.clone(), 0));
                    }
                    if widgets::pill(ui, view, icons::SHUFFLE, "Перемешать", false).clicked() {
                        view.actions.push(Action::Shuffle(album.tracks.clone()));
                    }
                    if widgets::pill(ui, view, icons::DOWNLOAD_SIMPLE, "Скачать альбом", false).clicked() {
                        let path = format!("/api/ytm/album/{}/download", self.id);
                        view.actions.push(Action::Background(Box::new(move |api: &Api| {
                            let _: serde_json::Value = api.post(&path, None)?;
                            Ok("Альбом добавлен в загрузки".into())
                        })));
                    }
                });
            });
        });
        ui.add_space(16.0);
        widgets::track_list(ui, view, &album.tracks, TrackColumns { cover: false, album: false, numbers: false });
    }
}

pub struct DownloadsPage {
    magnet: String,
    list: Fetch<Vec<Download>>,
    shown: Option<Vec<Download>>,
    polled: Instant,
}

impl DownloadsPage {
    fn new(ctx: &egui::Context, api: &Api) -> DownloadsPage {
        let api = api.clone();
        DownloadsPage { magnet: String::new(), list: Fetch::spawn(ctx, move || api.get("/api/downloads")), shown: None, polled: Instant::now() }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        if let Some(list) = self.list.get() {
            self.shown = Some(list);
        }
        if !self.list.is_loading() && self.polled.elapsed() > Duration::from_secs(2) {
            let api = view.api.clone();
            self.polled = Instant::now();
            self.list = Fetch::spawn(ui.ctx(), move || api.get("/api/downloads"));
        }
        ui.ctx().request_repaint_after(Duration::from_secs(2));
        widgets::title(ui, "Загрузки");
        ui.add_space(10.0);
        widgets::panel(ui, view.palette, |ui| {
            ui.label(widgets::muted(view, "RuTracker и другие трекеры: скопируйте magnet-ссылку раздачи и вставьте сюда, или добавьте .torrent файл."));
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                let width = (ui.available_width() - 330.0).max(200.0);
                let edit = widgets::text_input(ui, view, &mut self.magnet, "magnet:?xt=urn:btih:…", width);
                let submit = edit.lost_focus() && ui.input(|input| input.key_pressed(egui::Key::Enter));
                if (widgets::pill(ui, view, icons::MAGNET, "Добавить", true).clicked() || submit) && !self.magnet.trim().is_empty() {
                    let body = json!({"magnet": self.magnet.trim()});
                    self.magnet.clear();
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        let _: serde_json::Value = api.post("/api/downloads/magnet", Some(body))?;
                        Ok("Торрент добавлен".into())
                    })));
                }
                if widgets::pill(ui, view, icons::FILE_ARROW_UP, ".torrent", false).clicked() {
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        let Some(file) = rfd::FileDialog::new().add_filter("torrent", &["torrent"]).pick_file() else {
                            return Ok(String::new());
                        };
                        api.upload("/api/downloads/torrent", &file)?;
                        Ok("Торрент добавлен".into())
                    })));
                }
            });
        });
        ui.add_space(12.0);
        let Some(downloads) = self.shown.clone() else {
            match self.list.error() {
                Some(error) => widgets::error(ui, &error),
                None => widgets::spinner(ui, view),
            }
            return;
        };
        if downloads.is_empty() {
            ui.label(widgets::muted(view, "Загрузок пока нет."));
            return;
        }
        for download in &downloads {
            widgets::panel(ui, view.palette, |ui| {
                ui.horizontal(|ui| {
                    let icon = match download.source.as_str() {
                        "torrent" => icons::MAGNET,
                        "youtube" => icons::YOUTUBE_LOGO,
                        _ => icons::USERS,
                    };
                    ui.label(widgets::glyph(icon, 22.0).color(view.palette.subtext0));
                    ui.vertical(|ui| {
                        ui.set_width((ui.available_width() - 60.0).max(200.0));
                        ui.label(RichText::new(&download.title).strong());
                        let status = match download.status.as_str() {
                            "queued" => "в очереди",
                            "downloading" => "загрузка",
                            "importing" => "импорт",
                            "done" => "готово",
                            "error" => "ошибка",
                            other => other,
                        };
                        let mut meta = vec![status.to_string()];
                        if download.status == "downloading" {
                            meta.push(format!("{:.0}%", download.progress * 100.0));
                            if let Some(speed) = download.speed.filter(|speed| *speed > 0.0) {
                                meta.push(format!("{}/с", format_bytes(Some(speed))));
                            }
                            if let Some(eta) = download.eta.filter(|eta| *eta > 0.0 && *eta < 8640000.0) {
                                meta.push(format!("осталось {}", format_duration(Some(eta))));
                            }
                        }
                        if download.size.is_some() {
                            meta.push(format_bytes(download.size));
                        }
                        ui.label(widgets::muted(view, meta.join(" · ")));
                        if matches!(download.status.as_str(), "downloading" | "queued" | "importing") {
                            widgets::progress(ui, view, download.progress as f32, ui.available_width());
                        }
                        if let Some(error) = &download.error {
                            ui.label(RichText::new(error).small().color(Color32::from_rgb(0xf3, 0x8b, 0xa8)));
                        }
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if widgets::icon_button(ui, view, icons::TRASH, 17.0, false).on_hover_text("Удалить").clicked() {
                            let id = download.id;
                            view.actions.push(Action::Background(Box::new(move |api: &Api| {
                                api.delete(&format!("/api/downloads/{id}"))?;
                                Ok(String::new())
                            })));
                        }
                    });
                });
            });
            ui.add_space(6.0);
        }
    }
}

pub struct SettingsPage {
    draft: DesktopConfig,
    sources: Fetch<SourcesStatus>,
    scan: Fetch<ScanStatus>,
    musicbrainz: Fetch<MbStatus>,
    polled: Instant,
    soulseek_user: String,
    soulseek_password: String,
    autostart: bool,
}

impl SettingsPage {
    fn new(ctx: &egui::Context, api: &Api, config: &DesktopConfig) -> SettingsPage {
        let (sources_api, scan_api, mb_api) = (api.clone(), api.clone(), api.clone());
        SettingsPage {
            draft: config.clone(),
            sources: Fetch::spawn(ctx, move || sources_api.get("/api/sources/status")),
            scan: Fetch::spawn(ctx, move || scan_api.get("/api/library/status")),
            musicbrainz: Fetch::spawn(ctx, move || mb_api.get("/api/musicbrainz/status")),
            polled: Instant::now(),
            soulseek_user: String::new(),
            soulseek_password: String::new(),
            autostart: crate::shell::autostart_enabled(),
        }
    }

    fn refresh(&mut self, ctx: &egui::Context, api: &Api) {
        let (sources_api, scan_api, mb_api) = (api.clone(), api.clone(), api.clone());
        self.sources = Fetch::spawn(ctx, move || sources_api.get("/api/sources/status"));
        self.scan = Fetch::spawn(ctx, move || scan_api.get("/api/library/status"));
        self.musicbrainz = Fetch::spawn(ctx, move || mb_api.get("/api/musicbrainz/status"));
        self.polled = Instant::now();
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        self.draft.show_queue = view.config.show_queue;
        let busy = self.scan.get().is_some_and(|scan| scan.running) || self.musicbrainz.get().is_some_and(|mb| mb.running);
        let interval = if busy { Duration::from_secs(1) } else { Duration::from_secs(5) };
        if self.polled.elapsed() > interval && !self.scan.is_loading() {
            self.refresh(ui.ctx(), view.api);
        }
        ui.ctx().request_repaint_after(interval);
        widgets::title(ui, "Настройки");
        ui.add_space(10.0);
        let label_width = 190.0;
        let field_width = 420.0;

        widgets::heading(ui, "Библиотека");
        widgets::panel(ui, view.palette, |ui| {
            match self.scan.get() {
                Some(scan) if scan.running => {
                    ui.label(format!("Сканирование: {} / {}", scan.processed, scan.total));
                    widgets::progress(ui, view, scan.processed as f32 / scan.total.max(1) as f32, 400.0);
                }
                Some(scan) => {
                    ui.label(widgets::muted(view, format!("Последнее сканирование: +{} ~{} −{}", scan.added, scan.updated, scan.removed)));
                    for error in scan.errors.iter().take(5) {
                        ui.label(RichText::new(error).small().color(Color32::from_rgb(0xf3, 0x8b, 0xa8)));
                    }
                }
                None => {}
            }
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                if widgets::pill(ui, view, icons::ARROWS_CLOCKWISE, "Сканировать", true).clicked() {
                    view.actions.push(Action::Background(Box::new(|api: &Api| {
                        let _: serde_json::Value = api.post("/api/library/scan?full=false", None)?;
                        Ok("Сканирование запущено".into())
                    })));
                }
                if widgets::pill(ui, view, "", "Полное пересканирование", false).clicked() {
                    view.actions.push(Action::Background(Box::new(|api: &Api| {
                        let _: serde_json::Value = api.post("/api/library/scan?full=true", None)?;
                        Ok("Полное сканирование запущено".into())
                    })));
                }
            });
            ui.add_space(10.0);
            match self.musicbrainz.get() {
                Some(mb) if mb.running => {
                    ui.label(format!("MusicBrainz: {} / {}", mb.processed, mb.total));
                    widgets::progress(ui, view, mb.processed as f32 / mb.total.max(1) as f32, 400.0);
                }
                Some(mb) => {
                    ui.label(widgets::muted(view, format!("MusicBrainz: сопоставлено {} из {} альбомов", mb.matched, mb.albums)));
                }
                None => {}
            }
            ui.horizontal(|ui| {
                if widgets::pill(ui, view, "", "Синхронизировать MusicBrainz", false).clicked() {
                    view.actions.push(Action::Background(Box::new(|api: &Api| {
                        let _: serde_json::Value = api.post("/api/musicbrainz/sync?force=false", None)?;
                        Ok("Синхронизация MusicBrainz запущена".into())
                    })));
                }
            });
        });

        widgets::heading(ui, "Soulseek");
        widgets::panel(ui, view.palette, |ui| {
            let soulseek = self.sources.get().and_then(|sources| sources.soulseek);
            match &soulseek {
                Some(status) if status.ok && status.logged_in == Some(true) => {
                    ui.label(
                        RichText::new(format!(
                            "{} подключено{}",
                            icons::CHECK,
                            status.username.as_ref().map(|name| format!(" как {name}")).unwrap_or_default()
                        ))
                        .color(view.palette.accent),
                    );
                    if widgets::pill(ui, view, icons::PLUG, "Отключиться", false).clicked() {
                        view.actions.push(Action::Background(Box::new(|api: &Api| {
                            let _: serde_json::Value = api.post("/api/soulseek/disconnect", None)?;
                            Ok("Soulseek отключён".into())
                        })));
                    }
                }
                Some(status) if status.ok => {
                    ui.label(widgets::muted(view, status.state.clone().unwrap_or_else(|| "не подключено".into())));
                    ui.horizontal(|ui| {
                        widgets::text_input(ui, view, &mut self.soulseek_user, "логин", 180.0);
                        widgets::password_input(ui, view, &mut self.soulseek_password, "пароль", 180.0);
                        if widgets::pill(ui, view, icons::PLUG, "Подключиться", true).clicked() {
                            let body = json!({"username": self.soulseek_user, "password": self.soulseek_password});
                            view.actions.push(Action::Background(Box::new(move |api: &Api| {
                                let _: serde_json::Value = api.post("/api/soulseek/connect", Some(body))?;
                                Ok("Подключение к Soulseek…".into())
                            })));
                        }
                    });
                }
                Some(status) => {
                    ui.label(widgets::muted(view, format!("slskd недоступен: {}", status.error.clone().unwrap_or_default())));
                }
                None => {
                    ui.label(widgets::muted(view, "статус неизвестен"));
                }
            }
            if let Some(qbit) = self.sources.get().map(|sources| sources.qbittorrent) {
                ui.add_space(6.0);
                let text = if qbit.ok {
                    format!("qBittorrent {}", qbit.version.unwrap_or_default())
                } else {
                    format!("qBittorrent недоступен: {}", qbit.error.unwrap_or_default())
                };
                ui.label(widgets::muted(view, text));
            }
        });

        widgets::heading(ui, "Сервер");
        widgets::panel(ui, view.palette, |ui| {
            ui.label(widgets::muted(view, format!("Сейчас: {} ({})", view.api.base(), if view.backend_embedded { "встроенный" } else { "внешний" })));
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                ui.radio_value(&mut self.draft.use_remote, false, "Встроенный сервер");
                ui.radio_value(&mut self.draft.use_remote, true, "Удалённый сервер");
            });
            ui.add_space(6.0);
            if self.draft.use_remote {
                setting_row(ui, view, label_width, "Адрес сервера", |ui| {
                    widgets::text_input(ui, view, &mut self.draft.remote_url, "http://192.168.1.10:8765", field_width);
                });
            } else {
                setting_row(ui, view, label_width, "Папка с музыкой", |ui| {
                    widgets::text_input(ui, view, &mut self.draft.music_dir, "/home/user/Music", field_width);
                    if widgets::icon_button(ui, view, icons::FOLDER_OPEN, 17.0, false).clicked()
                        && let Some(folder) = rfd::FileDialog::new().set_directory(&self.draft.music_dir).pick_folder()
                    {
                        self.draft.music_dir = folder.to_string_lossy().into_owned();
                    }
                });
                setting_row(ui, view, label_width, "Папка загрузок", |ui| {
                    widgets::text_input(ui, view, &mut self.draft.downloads_dir, "", field_width);
                    if widgets::icon_button(ui, view, icons::FOLDER_OPEN, 17.0, false).clicked()
                        && let Some(folder) = rfd::FileDialog::new().set_directory(&self.draft.downloads_dir).pick_folder()
                    {
                        self.draft.downloads_dir = folder.to_string_lossy().into_owned();
                    }
                });
                setting_row(ui, view, label_width, "Порт", |ui| {
                    ui.add(egui::DragValue::new(&mut self.draft.port).range(1024..=65535));
                    ui.checkbox(&mut self.draft.lan_access, "доступ из локальной сети (для телефона)");
                });
                setting_row(ui, view, label_width, "", |ui| {
                    ui.checkbox(&mut self.draft.scan_on_startup, "сканировать при запуске");
                    ui.checkbox(&mut self.draft.musicbrainz_enabled, "MusicBrainz");
                });
                setting_row(ui, view, label_width, "qBittorrent", |ui| {
                    widgets::text_input(ui, view, &mut self.draft.qbit_url, "http://127.0.0.1:8766", 200.0);
                    widgets::text_input(ui, view, &mut self.draft.qbit_username, "логин", 90.0);
                    widgets::password_input(ui, view, &mut self.draft.qbit_password, "пароль", 90.0);
                });
                setting_row(ui, view, label_width, "slskd", |ui| {
                    widgets::text_input(ui, view, &mut self.draft.slskd_url, "http://127.0.0.1:5030", 200.0);
                    widgets::password_input(ui, view, &mut self.draft.slskd_api_key, "API key", 196.0);
                });
            }
        });

        widgets::heading(ui, "Приложение");
        widgets::panel(ui, view.palette, |ui| {
            ui.checkbox(&mut self.draft.close_to_tray, "Закрытие окна сворачивает в трей (музыка продолжает играть)");
            ui.checkbox(&mut self.draft.start_hidden, "Запускать свёрнутым в трей");
            ui.checkbox(&mut self.draft.cover_theme, "Цвета интерфейса по обложке");
            if ui.checkbox(&mut self.autostart, "Запускать вместе с системой").changed()
                && let Err(error) = crate::shell::set_autostart(self.autostart)
            {
                view.actions.push(Action::Toast(format!("Автозапуск: {error}")));
                self.autostart = crate::shell::autostart_enabled();
            }
        });

        ui.add_space(14.0);
        let changed = self.draft != *view.config;
        let restart = self.draft.needs_restart(view.running);
        ui.horizontal(|ui| {
            if changed && widgets::pill(ui, view, icons::CHECK, "Сохранить", true).clicked() {
                *view.config = self.draft.clone();
                match view.config.save() {
                    Ok(()) => view.actions.push(Action::Toast("Настройки сохранены".into())),
                    Err(error) => view.actions.push(Action::Toast(format!("Не удалось сохранить: {error}"))),
                }
            }
            if !changed && view.config.needs_restart(view.running) {
                ui.label(widgets::muted(view, "Изменения сервера применятся после перезапуска."));
                if widgets::pill(ui, view, icons::ARROWS_CLOCKWISE, "Перезапустить", true).clicked() {
                    view.actions.push(Action::Restart);
                }
            } else if changed && restart {
                ui.label(widgets::muted(view, "потребуется перезапуск"));
            }
        });
        ui.add_space(30.0);
    }
}

fn setting_row(ui: &mut Ui, view: &View, label_width: f32, label: &str, add: impl FnOnce(&mut Ui)) {
    ui.horizontal(|ui| {
        ui.allocate_ui_with_layout(vec2(label_width, 30.0), Layout::left_to_right(Align::Center), |ui| {
            ui.label(RichText::new(label).color(view.palette.subtext1));
        });
        add(ui);
    });
    ui.add_space(4.0);
}

fn now_playing(ui: &mut Ui, view: &mut View) {
    let rect = ui.max_rect();
    let Some(track) = view.track.clone() else {
        ui.centered_and_justified(|ui| ui.label(widgets::muted(view, "Ничего не играет")));
        return;
    };
    let bands = view.bands.clone();
    let side = (rect.height() - 190.0).min(rect.width() * 0.6).clamp(160.0, 560.0);
    let cover_rect = Rect::from_center_size(pos2(rect.center().x, rect.top() + 24.0 + side / 2.0), Vec2::splat(side));
    let bars = bands.len().max(1);
    let gap = 4.0;
    let spectrum_width = rect.width() - 40.0;
    let bar_width = (spectrum_width - gap * (bars as f32 - 1.0)) / bars as f32;
    let bottom = rect.bottom() - 8.0;
    for (index, level) in bands.iter().enumerate() {
        let height = 6.0 + level * (rect.height() * 0.38);
        let x = rect.left() + 20.0 + index as f32 * (bar_width + gap);
        let bar = Rect::from_min_max(pos2(x, bottom - height), pos2(x + bar_width, bottom));
        ui.painter().rect_filled(bar, CornerRadius::same(3), view.palette.accent.gamma_multiply(0.16 + level * 0.3));
    }
    widgets::paint_cover(ui, view, track.cover().as_deref(), cover_rect, 18.0, icons::VINYL_RECORD);
    let mut y = cover_rect.bottom() + 20.0;
    let title = widgets::elided(ui, &track.title, theme::display(24.0), view.palette.text, rect.width() - 80.0);
    ui.painter().galley(pos2(rect.center().x - title.size().x / 2.0, y), title.clone(), view.palette.text);
    y += title.size().y + 6.0;
    let subtitle = if track.album.is_empty() { track.artist.clone() } else { format!("{} · {}", track.artist, track.album) };
    let sub = widgets::elided(ui, &subtitle, FontId::proportional(15.0), view.palette.subtext1, rect.width() - 80.0);
    ui.painter().galley(pos2(rect.center().x - sub.size().x / 2.0, y), sub.clone(), view.palette.subtext1);
    y += sub.size().y + 6.0;
    ui.painter().text(pos2(rect.center().x, y), Align2::CENTER_TOP, track.quality(), FontId::proportional(12.0), view.palette.overlay1);
    let response = ui.allocate_rect(cover_rect, Sense::click());
    if response.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
        view.actions.push(Action::TogglePlay);
    }
}
