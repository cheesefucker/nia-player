use std::time::{Duration, Instant};

use egui::{Align, Color32, CornerRadius, CursorIcon, Layout, Rect, Sense, Stroke, Ui, Vec2, pos2, vec2};
use serde_json::json;

use super::background::Background;
use super::home::HomePage;
use super::widgets::{self, Button, CardOptions, GridOptions, IconState, TagKind, TrackColumns};
use super::{Action, Collection, Route, Theme, View, menu};
use crate::api::{
    Album, AlbumDetails, Api, Artist, ArtistDetails, ArtistExternal, ArtistTop, Download, Edition, Fetch, MbStatus, PeerOrigin, PeersData, ScanStatus, SourcesStatus, Track, YtmAlbum,
    YtmAlbumCard, YtmArtist, YtmArtistCard, YtmSearch, encode, format_bytes, format_duration, format_long_duration, peer_album_tracks, remote_image,
};
use crate::config::DesktopConfig;
use crate::discovery::FoundServer;
use crate::i18n::{self, t, tf, tm, tn};
use crate::theme::{self, DANGER};

pub enum Page {
    Home(Box<HomePage>),
    Albums(AlbumsPage),
    Artists(ArtistsPage),
    Album(Box<AlbumPage>),
    Artist(Box<ArtistPage>),
    PeerAlbum(Box<PeerAlbumPage>),
    YtmArtist(YtmArtistPage),
    YtmAlbum(YtmAlbumPage),
    Downloads(DownloadsPage),
    Peers(PeersPage),
    Settings(Box<SettingsPage>),
}

impl Page {
    pub fn open(route: &Route, ctx: &egui::Context, api: &Api, config: &DesktopConfig) -> Page {
        match route {
            Route::Home | Route::NowPlaying => Page::Home(Box::new(HomePage::new(String::new(), SearchTab::Library))),
            Route::Search(query, tab) => {
                let mut page = HomePage::new(query.clone(), *tab);
                page.focus = true;
                Page::Home(Box::new(page))
            }
            Route::Albums => Page::Albums(AlbumsPage::new(ctx, api)),
            Route::Artists => Page::Artists(ArtistsPage { filter: String::new() }),
            Route::Album(id) => Page::Album(Box::new(AlbumPage::new(ctx, api, *id))),
            Route::Artist(id) => Page::Artist(Box::new(ArtistPage::new(ctx, api, *id))),
            Route::PeerAlbum(origin, id) => Page::PeerAlbum(Box::new(PeerAlbumPage::new(ctx, api, origin, *id))),
            Route::YtmArtist(id) => Page::YtmArtist(YtmArtistPage::new(ctx, api, id)),
            Route::YtmAlbum(id) => Page::YtmAlbum(YtmAlbumPage::new(ctx, api, id)),
            Route::Downloads => Page::Downloads(DownloadsPage::new(ctx, api)),
            Route::Peers => Page::Peers(PeersPage::new(ctx, api)),
            Route::Settings => Page::Settings(Box::new(SettingsPage::new(ctx, api, config))),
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
            Page::PeerAlbum(page) => Route::PeerAlbum(page.origin.clone(), page.album_id),
            Page::YtmArtist(page) => Route::YtmArtist(page.id.clone()),
            Page::YtmAlbum(page) => Route::YtmAlbum(page.id.clone()),
            Page::Downloads(_) => Route::Downloads,
            Page::Peers(_) => Route::Peers,
            Page::Settings(_) => Route::Settings,
        }
    }

    pub fn section(&self) -> Route {
        match self {
            Page::Home(_) | Page::YtmArtist(_) | Page::YtmAlbum(_) => Route::Home,
            Page::Albums(_) | Page::Album(_) | Page::PeerAlbum(_) => Route::Albums,
            Page::Artists(_) | Page::Artist(_) => Route::Artists,
            Page::Downloads(_) => Route::Downloads,
            Page::Peers(_) => Route::Peers,
            Page::Settings(_) => Route::Settings,
        }
    }

    pub fn fits(&self) -> bool {
        match self {
            Page::Home(page) => page.fits(),
            _ => false,
        }
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        match self {
            Page::Home(page) => page.show(ui, view),
            Page::Albums(page) => page.show(ui, view),
            Page::Artists(page) => page.show(ui, view),
            Page::Album(page) => page.show(ui, view),
            Page::Artist(page) => page.show(ui, view),
            Page::PeerAlbum(page) => page.show(ui, view),
            Page::YtmArtist(page) => page.show(ui, view),
            Page::YtmAlbum(page) => page.show(ui, view),
            Page::Downloads(page) => page.show(ui, view),
            Page::Peers(page) => page.show(ui, view),
            Page::Settings(page) => page.show(ui, view),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchTab {
    Library,
    Youtube,
    Soulseek,
}

pub struct Pending<T> {
    pub query: String,
    pub fetch: Fetch<T>,
}

fn pending_or_error<T: Clone + Send + 'static>(ui: &mut Ui, view: &View, fetch: &Fetch<T>) -> Option<T> {
    match fetch.get() {
        Some(data) => Some(data),
        None => {
            if let Some(error) = fetch.error() {
                widgets::error(ui, view, &error);
            }
            None
        }
    }
}

fn header_row(ui: &mut Ui, view: &View, title: &str, count: Option<usize>, right: impl FnOnce(&mut Ui)) {
    ui.horizontal(|ui| {
        widgets::h1(ui, view, title, count);
        ui.with_layout(Layout::right_to_left(Align::Center), right);
    });
    ui.add_space(14.0 + 8.0 - ui.spacing().item_spacing.y);
}

fn ytm_album_grid(ui: &mut Ui, view: &mut View, albums: &[YtmAlbumCard]) {
    widgets::grid(ui, albums, 176.0, vec2(22.0, 28.0), widgets::card_height, |ui, _, album, width| {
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
        let url = remote_image(album.thumbnail.as_deref());
        let card = widgets::album_card(
            ui,
            view,
            url.as_deref(),
            &album.title,
            width,
            CardOptions { artist: false, subtitle: subtitle.join(" · "), badge: None, stylized: false, remap: None, play: false, pop: None },
        );
        if card.open {
            view.actions.push(Action::Open(Route::YtmAlbum(album.browse_id.clone())));
        }
        ytm_album_menu(&card.response, view, album, url.as_deref());
    });
}

pub fn ytm_album_menu(response: &egui::Response, view: &mut View, album: &YtmAlbumCard, cover: Option<&str>) {
    let header = menu::Header { cover, title: &album.title, subtitle: &album.artist, round: false };
    menu::show(response, view, header, |ui, view| {
        menu::collection(ui, view, &Collection::YtmAlbum(album.browse_id.clone()));
        menu::separator(ui, view);
        if menu::item(ui, view, "albums", t("К альбому")) {
            view.actions.push(Action::Open(Route::YtmAlbum(album.browse_id.clone())));
        }
        menu::find(ui, view, &format!("{} {}", album.artist, album.title), true);
    });
}

fn ytm_artist_grid(ui: &mut Ui, view: &mut View, artists: &[YtmArtistCard]) {
    widgets::grid(ui, artists, 176.0, vec2(22.0, 28.0), widgets::card_height, |ui, _, artist, width| {
        let url = remote_image(artist.thumbnail.as_deref());
        let card = widgets::album_card(
            ui,
            view,
            url.as_deref(),
            &artist.name,
            width,
            CardOptions { artist: true, subtitle: String::new(), badge: None, stylized: false, remap: None, play: false, pop: None },
        );
        if card.open {
            view.actions.push(Action::Open(Route::YtmArtist(artist.browse_id.clone())));
        }
        let header = menu::Header { cover: url.as_deref(), title: &artist.name, subtitle: "YouTube Music", round: true };
        menu::show(&card.response, view, header, |ui, view| {
            menu::collection(ui, view, &Collection::YtmArtist(artist.browse_id.clone()));
            menu::separator(ui, view);
            if menu::item(ui, view, "artists", t("К артисту")) {
                view.actions.push(Action::Open(Route::YtmArtist(artist.browse_id.clone())));
            }
            menu::find(ui, view, &artist.name, true);
        });
    });
}

pub fn ytm_results(ui: &mut Ui, view: &mut View, fetch: &Fetch<YtmSearch>) {
    let Some(result) = pending_or_error(ui, view, fetch) else {
        widgets::loading(ui, view, t("Ищу в YouTube Music…"));
        return;
    };
    if !result.songs.is_empty() {
        widgets::h2(ui, view, t("Треки"));
        widgets::track_list(ui, view, &result.songs, TrackColumns { cover: true, album: true, header: false, origin: false });
    }
    if !result.artists.is_empty() {
        widgets::h2(ui, view, t("Артисты"));
        ytm_artist_grid(ui, view, &result.artists);
    }
    if !result.albums.is_empty() {
        widgets::h2(ui, view, t("Альбомы"));
        ytm_album_grid(ui, view, &result.albums);
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AlbumSort {
    Added,
    Artist,
    Title,
    Year,
}

impl AlbumSort {
    fn key(self) -> &'static str {
        match self {
            AlbumSort::Added => "added",
            AlbumSort::Artist => "artist",
            AlbumSort::Title => "title",
            AlbumSort::Year => "year",
        }
    }
}

pub struct AlbumsPage {
    sort: AlbumSort,
    albums: Fetch<Vec<Album>>,
    opened: f64,
}

impl AlbumsPage {
    fn new(ctx: &egui::Context, api: &Api) -> AlbumsPage {
        AlbumsPage { sort: AlbumSort::Added, albums: fetch_albums(ctx, api, AlbumSort::Added), opened: 0.0 }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let recent: Vec<String> = view.library.albums.get().map(|albums| albums.iter().take(16).filter_map(|album| album.cover()).collect()).unwrap_or_default();
        view.background = Background::Mosaic { covers: recent, opacity: 0.2 };
        let albums = self.albums.get();
        let mut chosen = None;
        header_row(ui, view, t("Альбомы"), albums.as_ref().map(Vec::len), |ui| {
            ui.spacing_mut().item_spacing.x = 6.0;
            for (sort, label) in [(AlbumSort::Year, t("Год")), (AlbumSort::Title, t("Название")), (AlbumSort::Artist, t("Артист")), (AlbumSort::Added, t("Новые"))] {
                if widgets::chip(ui, view, label, self.sort == sort).clicked() && self.sort != sort {
                    chosen = Some(sort);
                }
            }
        });
        if let Some(sort) = chosen {
            self.sort = sort;
            self.albums = fetch_albums(ui.ctx(), view.api, sort);
            self.opened = view.time;
        }
        let Some(albums) = albums else {
            if let Some(error) = self.albums.error() {
                widgets::error(ui, view, &error);
            }
            return;
        };
        let saved = view.opened;
        if self.opened > 0.0 {
            view.opened = self.opened;
        }
        widgets::album_grid(ui, view, &albums, GridOptions { show_artist: true, stylized: true, pop: true, remap: None });
        view.opened = saved;
    }
}

fn fetch_albums(ctx: &egui::Context, api: &Api, sort: AlbumSort) -> Fetch<Vec<Album>> {
    let api = api.clone();
    let path = format!("/api/albums?sort={}&limit=5000", sort.key());
    Fetch::spawn(ctx, move || api.get(&path))
}

pub struct ArtistsPage {
    filter: String,
}

impl ArtistsPage {
    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let artists = view.library.artists.get();
        let covers: Vec<String> = artists
            .as_ref()
            .map(|artists| {
                artists
                    .iter()
                    .filter_map(|artist| artist.cover_album_id.and_then(|id| crate::api::cover_url(id, artist.cover_v.as_deref())))
                    .take(16)
                    .collect()
            })
            .unwrap_or_default();
        view.background = Background::Mosaic { covers, opacity: 0.2 };
        let query = self.filter.trim().to_lowercase();
        let visible: Vec<Artist> =
            artists.as_ref().map(|artists| artists.iter().filter(|artist| query.is_empty() || artist.name.to_lowercase().contains(&query)).cloned().collect()).unwrap_or_default();
        let count = artists.as_ref().map(|_| visible.len());
        let filter = &mut self.filter;
        header_row(ui, view, t("Артисты"), count, |ui| {
            widgets::input(ui, view, filter, t("Фильтр"), 220.0, true, false);
        });
        if artists.is_none() {
            if let Some(error) = view.library.artists.error() {
                widgets::error(ui, view, &error);
            }
            return;
        }
        widgets::artist_grid(ui, view, &visible, true);
    }
}

pub struct AlbumPage {
    pub id: i64,
    confirm_delete: bool,
    data: Fetch<AlbumDetails>,
    artist: Option<Fetch<ArtistDetails>>,
}

fn edition_label(edition: &Edition) -> String {
    let mut parts = vec![edition.formats.clone().unwrap_or_else(|| "?".into())];
    if let Some(depth) = edition.bit_depth.filter(|depth| *depth > 16) {
        parts.push(format!("{depth}/{}", (edition.sample_rate.unwrap_or(44100) as f64 / 1000.0).round()));
    }
    parts.push(tf("{} тр.", &[&edition.track_count]));
    let title = edition.title.trim_end();
    if let Some(close) = title.chars().last().filter(|ch| *ch == ')' || *ch == ']') {
        let open = if close == ')' { '(' } else { '[' };
        if let Some(start) = title.rfind(open) {
            let inner = &title[start + 1..title.len() - 1];
            if !inner.is_empty() {
                parts.insert(0, inner.to_string());
            }
        }
    }
    parts.join(" · ")
}

pub fn detail_title(ui: &mut Ui, view: &View, text: &str, width: f32) {
    let size = (view.viewport.width() * 0.038).clamp(30.0, 68.0);
    ui.add_space(6.0);
    let galley = widgets::wrapped_lines(ui, &text.to_uppercase(), theme::display(size, 900), view.palette.text, width, 4, -0.025, size * 0.98);
    let (rect, _) = ui.allocate_exact_size(galley.size(), Sense::hover());
    ui.painter().galley(rect.min, galley, view.palette.text);
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
}

fn detail_cover(ui: &mut Ui, view: &mut View, url: Option<&str>, title: &str, round: bool) -> f32 {
    let side = (view.viewport.width() * 0.18).clamp(180.0, 300.0);
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(side), Sense::hover());
    let radius = if round { side / 2.0 } else { 14.0 };
    widgets::shadow(ui, rect, radius, 24.0, 64.0, Color32::from_black_alpha(115));
    widgets::paint_cover(ui, view, url, rect, radius, title);
    side
}

impl AlbumPage {
    fn new(ctx: &egui::Context, api: &Api, id: i64) -> AlbumPage {
        let api = api.clone();
        AlbumPage { id, confirm_delete: false, data: Fetch::spawn(ctx, move || api.get(&format!("/api/albums/{id}"))), artist: None }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(details) = self.data.get() else {
            if self.data.error().is_some() {
                widgets::muted(ui, view, t("Альбом не найден"));
            }
            return;
        };
        let album = &details.album;
        let cover = album.cover();
        view.theme = Some(cover.clone().map(Theme::Cover).unwrap_or(Theme::Neutral));
        if let Some(url) = &cover {
            view.background = Background::Backdrop(url.clone());
        }
        if self.artist.is_none() {
            let artist_id = details.artists.first().map(|artist| artist.id).unwrap_or(album.artist_id);
            let api = view.api.clone();
            self.artist = Some(Fetch::spawn(ui.ctx(), move || api.get(&format!("/api/artists/{artist_id}"))));
        }
        ui.add_space(16.0);
        let width = ui.available_width();
        let gap = (view.viewport.width() * 0.03).clamp(24.0, 44.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            let side = detail_cover(ui, view, cover.as_deref(), &album.title, false);
            ui.add_space(gap);
            let meta_width = width - side - gap;
            widgets::bottom_aligned(ui, "detail-meta", vec2(meta_width, side), |ui| {
                {
                    ui.spacing_mut().item_spacing.y = 0.0;
                    widgets::eyebrow(ui, view, t("Альбом"));
                    detail_title(ui, view, &album.title, meta_width);
                    let mut formats: Vec<String> = Vec::new();
                    for track in &details.tracks {
                        let format = track.format.to_uppercase();
                        if !formats.contains(&format) {
                            formats.push(format);
                        }
                    }
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing.x = 0.0;
                        let font = theme::mono(15.0, 400);
                        if details.artists.is_empty() {
                            widgets::label(ui, &album.artist, theme::mono(15.0, 600), view.palette.text);
                        }
                        let count = details.artists.len();
                        for (index, artist) in details.artists.iter().enumerate() {
                            if index > 0 {
                                widgets::label(ui, if index == count - 1 { " & " } else { ", " }, font.clone(), view.palette.muted());
                            }
                            if widgets::link(ui, &artist.name, theme::mono(15.0, 600), view.palette.text, view.palette.text).clicked() {
                                view.actions.push(Action::Open(Route::Artist(artist.id)));
                            }
                        }
                        let mut meta = String::new();
                        if let Some(year) = album.year {
                            meta.push_str(&format!(" · {year}"));
                        }
                        meta.push_str(&format!(" · {} · {} · {}", tn("{} треков", album.track_count as u64), format_long_duration(album.duration), formats.join(", ")));
                        widgets::label(ui, &meta, font, view.palette.muted());
                    });
                    if details.editions.len() > 1 {
                        ui.add_space(14.0);
                        ui.horizontal_wrapped(|ui| {
                            ui.spacing_mut().item_spacing = vec2(6.0, 6.0);
                            widgets::small(ui, view, t("Издания:"));
                            for edition in &details.editions {
                                let response = widgets::chip_sized(ui, view, &edition_label(edition), edition.id == album.id, 13.0).on_hover_text(&edition.title);
                                if response.clicked() && edition.id != album.id {
                                    view.actions.push(Action::Open(Route::Album(edition.id)));
                                }
                            }
                        });
                    }
                    ui.add_space(24.0);
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
                        if Button::new(Some("play"), t("Играть")).accent().padding(26.0, 12.0).show(ui, view).clicked() {
                            view.actions.push(Action::Play(details.tracks.clone(), 0));
                        }
                        if Button::new(Some("shuffle"), t("Вперемешку")).show(ui, view).clicked() {
                            view.actions.push(Action::Shuffle(details.tracks.clone()));
                        }
                        if Button::new(Some("next"), t("Следующим")).icon_size(16.0).show(ui, view).clicked() {
                            view.actions.push(Action::PlayNext(details.tracks.clone()));
                        }
                        if Button::new(Some("plus"), t("В очередь")).show(ui, view).clicked() {
                            view.actions.push(Action::Enqueue(details.tracks.clone()));
                        }
                        if !self.confirm_delete && Button::new(Some("trash"), t("Удалить")).show(ui, view).clicked() {
                            self.confirm_delete = true;
                        }
                    });
                    if self.confirm_delete {
                        ui.add_space(14.0);
                        widgets::label(ui, t("Удалить альбом из библиотеки вместе с файлами на диске? Это нельзя отменить."), theme::mono(15.0, 500), DANGER);
                        ui.add_space(8.0);
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = 10.0;
                            if Button::new(Some("trash"), t("Да, удалить")).accent().show(ui, view).clicked() {
                                self.confirm_delete = false;
                                view.actions.push(Action::DeleteAlbum(album.id, album.title.clone()));
                            }
                            if Button::new(None, t("Отмена")).show(ui, view).clicked() {
                                self.confirm_delete = false;
                            }
                        });
                    }
                }
            });
        });
        ui.add_space(36.0);
        widgets::track_list(ui, view, &details.tracks, TrackColumns { cover: false, album: false, header: true, origin: false });
        let Some(artist) = self.artist.as_ref().and_then(|fetch| fetch.get()) else {
            return;
        };
        let more: Vec<Album> = artist.albums.iter().filter(|other| other.id != album.id).cloned().collect();
        if more.is_empty() {
            return;
        }
        ui.add_space(48.0);
        widgets::section_header(ui, view, &tf("Ещё от {}", &[&artist.name]), |ui, view| {
            if widgets::link(ui, t("Все альбомы"), theme::mono(14.0, 400), view.palette.muted(), view.palette.text).clicked() {
                view.actions.push(Action::Open(Route::Artist(artist.id)));
            }
        });
        let remap = cover.as_deref().and_then(|url| view.vectors.lines(url)).map(|lines| lines.centers.clone());
        widgets::album_grid(ui, view, &more, GridOptions { show_artist: false, stylized: true, pop: false, remap: remap.as_deref() });
    }
}

pub struct PeerAlbumPage {
    pub origin: PeerOrigin,
    pub album_id: i64,
    data: Fetch<serde_json::Value>,
    pulling: bool,
}

impl PeerAlbumPage {
    fn new(ctx: &egui::Context, api: &Api, origin: &PeerOrigin, album_id: i64) -> PeerAlbumPage {
        let api = api.clone();
        let url = origin.url.clone();
        PeerAlbumPage { origin: origin.clone(), album_id, data: Fetch::spawn(ctx, move || api.get(&format!("{}/api/sync/manifest", url))), pulling: false }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(manifest) = self.data.get() else {
            if self.data.error().is_some() {
                widgets::muted(ui, view, t("Альбом недоступен"));
            }
            return;
        };
        let mut album = manifest
            .get("albums")
            .and_then(|albums| albums.as_array())
            .and_then(|albums| albums.iter().find(|row| row.get("id").and_then(|id| id.as_i64()) == Some(self.album_id)))
            .and_then(|row| serde_json::from_value::<Album>(row.clone()).ok());
        let Some(album) = &mut album else {
            widgets::muted(ui, view, t("Альбом недоступен"));
            return;
        };
        album.origin = Some(self.origin.clone());
        let tracks = peer_album_tracks(&manifest, self.album_id, &self.origin);
        if tracks.is_empty() {
            widgets::muted(ui, view, t("Нет треков"));
            return;
        }
        let cover = album.cover();
        view.theme = Some(cover.clone().map(Theme::Cover).unwrap_or(Theme::Neutral));
        if let Some(url) = &cover {
            view.background = Background::Backdrop(url.clone());
        }
        ui.add_space(16.0);
        let width = ui.available_width();
        let gap = (view.viewport.width() * 0.03).clamp(24.0, 44.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            let side = detail_cover(ui, view, cover.as_deref(), &album.title, false);
            ui.add_space(gap);
            let meta_width = width - side - gap;
            widgets::bottom_aligned(ui, "peer-detail-meta", vec2(meta_width, side), |ui| {
                {
                    ui.spacing_mut().item_spacing.y = 0.0;
                    widgets::eyebrow(ui, view, t("Альбом"));
                    detail_title(ui, view, &album.title, meta_width);
                    let mut meta = vec![album.artist.clone(), tf("с устройства {}", &[&self.origin.peer_name])];
                    if let Some(year) = album.year {
                        meta.push(year.to_string());
                    }
                    meta.push(tn("{} треков", album.track_count.max(tracks.len() as i64) as u64));
                    widgets::label(ui, &meta.join(" · "), theme::mono(15.0, 600), view.palette.text);
                    ui.add_space(24.0);
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
                        if Button::new(Some("play"), t("Играть")).accent().padding(26.0, 12.0).show(ui, view).clicked() {
                            view.actions.push(Action::Play(tracks.clone(), 0));
                        }
                        if Button::new(Some("shuffle"), t("Вперемешку")).show(ui, view).clicked() {
                            view.actions.push(Action::Shuffle(tracks.clone()));
                        }
                        if Button::new(Some("next"), t("Следующим")).icon_size(16.0).show(ui, view).clicked() {
                            view.actions.push(Action::PlayNext(tracks.clone()));
                        }
                        if Button::new(Some("plus"), t("В очередь")).show(ui, view).clicked() {
                            view.actions.push(Action::Enqueue(tracks.clone()));
                        }
                        let label = if self.pulling { t("Скачивается…") } else { t("Скачать на этот компьютер") };
                        if Button::new(Some("download"), label).show(ui, view).clicked() && !self.pulling {
                            self.pulling = true;
                            let api = view.api.clone();
                            let path = format!("/api/peers/{}/pull?album_id={}", encode(&self.origin.peer_id), self.album_id);
                            std::thread::spawn(move || {
                                if let Err(error) = api.post::<serde_json::Value>(&path, None) {
                                    log::warn!("peer pull: {error:#}");
                                }
                            });
                        }
                    });
                }
            });
        });
        ui.add_space(36.0);
        widgets::track_list(ui, view, &tracks, TrackColumns { cover: false, album: false, header: true, origin: false });
    }
}

pub struct PeersPage {
    data: Fetch<PeersData>,
    refreshing: bool,
    polled: Instant,
}

impl PeersPage {
    fn new(ctx: &egui::Context, api: &Api) -> PeersPage {
        let api = api.clone();
        PeersPage { data: Fetch::spawn(ctx, move || api.get("/api/peers")), refreshing: false, polled: Instant::now() }
    }

    fn reload(&mut self, ctx: &egui::Context, api: &Api, delay: Duration) {
        self.polled = Instant::now();
        let fetch = self.data.clone();
        let api = api.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            std::thread::sleep(delay);
            fetch.reload(&ctx, move || api.get("/api/peers"));
        });
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        if self.refreshing && !self.data.is_busy() {
            self.refreshing = false;
        }
        let Some(data) = self.data.get() else {
            if let Some(error) = self.data.error() {
                widgets::error(ui, view, &error);
            }
            widgets::loading(ui, view, t("Загружаю устройства…"));
            return;
        };
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let mut refresh_clicked = false;
        ui.horizontal(|ui| {
            widgets::h1(ui, view, t("Устройства"), Some(data.peers.len()));
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if !self.refreshing && Button::new(Some("next"), t("Обновить")).show(ui, view).clicked() {
                    refresh_clicked = true;
                }
            });
        });
        ui.add_space(14.0 + 8.0 - ui.spacing().item_spacing.y);
        if refresh_clicked {
            self.refreshing = true;
            let starter = api.clone();
            std::thread::spawn(move || {
                let _: Result<serde_json::Value, anyhow::Error> = starter.post("/api/peers/refresh", None);
            });
            self.reload(&ctx, &api, Duration::from_secs(4));
        }
        let syncing = data.peers.iter().any(|peer| peer.sync_state.running);
        let interval = if syncing { Duration::from_secs(2) } else { Duration::from_secs(15) };
        if !self.data.is_busy() && self.polled.elapsed() >= interval {
            self.reload(&ctx, &api, Duration::ZERO);
        }
        ui.ctx().request_repaint_after(interval);
        if data.peers.is_empty() {
            widgets::muted(ui, view, t("Других устройств в сети не найдено. Установите Ponos Music на другом устройстве в этой сети."));
            return;
        }
        widgets::muted(ui, view, t("Синхронизация скачивает на этот компьютер треки, которых здесь нет. Удалённые у себя треки повторно не скачиваются."));
        ui.add_space(8.0);
        let mut toggled: Option<(String, bool)> = None;
        for peer in &data.peers {
            let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 64.0), Sense::hover());
            ui.add_space(-ui.spacing().item_spacing.y);
            let center_y = rect.center().y;
            let name = widgets::elided(ui, &peer.name, theme::mono(16.0, 700), view.palette.text, rect.width() * 0.45);
            ui.painter().galley(pos2(rect.left() + 12.0, center_y - name.size().y / 2.0 - 10.0), name, view.palette.text);
            let url = widgets::elided(ui, &peer.base_url, theme::mono(13.0, 400), view.palette.muted(), rect.width() * 0.45);
            ui.painter().galley(pos2(rect.left() + 12.0, center_y - url.size().y / 2.0 + 10.0), url, view.palette.muted());
            let switch_rect = Rect::from_min_size(pos2(rect.right() - 12.0 - 46.0, center_y - 13.0), vec2(46.0, 26.0));
            let mut enabled = peer.sync;
            let mut child = ui.new_child(egui::UiBuilder::new().max_rect(switch_rect).id_salt(("peer-sync", &peer.id)));
            if widgets::switch(&mut child, view, &mut enabled).changed() {
                toggled = Some((peer.id.clone(), enabled));
            }
            let right = switch_rect.left() - 18.0;
            let count = tn("{} треков", peer.track_count.max(0) as u64);
            let count_width = widgets::elided(ui, &count, theme::mono(14.0, 500), view.palette.text, 260.0);
            ui.painter().galley(pos2(right - count_width.size().x, center_y - count_width.size().y / 2.0 - 8.0), count_width, view.palette.text);
            let state = &peer.sync_state;
            let (note, note_color) = if state.running {
                (tf("Синхронизация: {} из {}", &[&state.done, &state.total]), view.palette.accent)
            } else if let Some(error) = state.last_error.as_ref().or(peer.last_error.as_ref()) {
                (tm(error), DANGER)
            } else if peer.sync && state.last_sync > 0 {
                (t("Синхронизировано").to_string(), view.palette.muted())
            } else {
                (t("В сети").to_string(), view.palette.muted())
            };
            let note_galley = widgets::elided(ui, &note, theme::mono(12.0, 400), note_color, 260.0);
            ui.painter().galley(pos2(right - note_galley.size().x, center_y + 6.0), note_galley, note_color);
        }
        if let Some((id, enabled)) = toggled {
            let poster = api.clone();
            std::thread::spawn(move || {
                let _: Result<serde_json::Value, anyhow::Error> = poster.post(&format!("/api/peers/{}/sync?enabled={enabled}", encode(&id)), None);
            });
            self.reload(&ctx, &api, Duration::from_millis(400));
        }
    }
}

pub struct ArtistPage {
    pub id: i64,
    data: Fetch<ArtistDetails>,
    tracks: Fetch<Vec<Track>>,
    external: Fetch<ArtistExternal>,
    top: Option<Fetch<ArtistTop>>,
    popular_open: bool,
    albums_open: bool,
    appears_open: bool,
    bio_open: bool,
}

fn title_key(text: &str) -> String {
    let lower = text.to_lowercase();
    let cut = lower.split(['(', '[']).next().unwrap_or("").to_string();
    cut.chars().filter(|ch| ch.is_alphanumeric()).collect()
}

fn by_popularity(tracks: &[Track], titles: &[String]) -> Vec<Track> {
    let mut seen = std::collections::HashSet::new();
    let mut result = Vec::new();
    for title in titles {
        let key = title_key(title);
        if key.is_empty() {
            continue;
        }
        if let Some(track) = tracks.iter().find(|track| title_key(&track.title) == key)
            && seen.insert(track.id)
        {
            result.push(track.clone());
        }
    }
    for track in tracks {
        if seen.insert(track.id) {
            result.push(track.clone());
        }
    }
    result
}

fn stat(ui: &mut Ui, view: &View, value: &str, label: &str) {
    let value_galley = widgets::galley(ui, value, theme::display(20.0, 700), view.palette.accent, -0.01);
    let label_galley = widgets::galley(ui, &label.to_uppercase(), theme::mono(13.0, 400), view.palette.muted(), 0.12);
    let width = value_galley.size().x.max(label_galley.size().x).max(108.0 - 32.0) + 32.0 + 2.0;
    let height = value_galley.size().y + 2.0 + label_galley.size().y + 24.0 + 2.0;
    let (rect, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
    ui.painter().rect(rect, CornerRadius::same(14), theme::alpha(view.palette.base, 0.72), Stroke::new(1.0, theme::alpha(view.palette.text, 0.10)), egui::StrokeKind::Inside);
    let top = rect.top() + 13.0;
    let value_height = value_galley.size().y;
    ui.painter().galley(pos2(rect.left() + 17.0, top), value_galley, view.palette.accent);
    ui.painter().galley(pos2(rect.left() + 17.0, top + value_height + 2.0), label_galley, view.palette.muted());
}

fn panel_toggle(ui: &mut Ui, view: &mut View, expanded: bool, total: usize) -> bool {
    let width = ui.available_width();
    let (rect, response) = ui.allocate_exact_size(vec2(width, 40.0), Sense::click());
    let hovered = response.hovered();
    if hovered {
        ui.painter().rect_filled(rect, CornerRadius::same(12), theme::alpha(view.palette.text, 0.06));
    }
    let color = if hovered { view.palette.text } else { view.palette.muted() };
    let text = if expanded { t("Свернуть").to_string() } else { tf("Показать все {}", &[&total]) };
    let galley = widgets::galley(ui, &text, theme::mono(14.0, 400), color, 0.0);
    let total_width = galley.size().x + 6.0 + 16.0;
    let left = rect.center().x - total_width / 2.0;
    let galley_height = galley.size().y;
    ui.painter().galley(pos2(left, rect.center().y - galley_height / 2.0), galley, color);
    widgets::paint_icon(ui, view, if expanded { "up" } else { "down" }, pos2(left + total_width - 8.0, rect.center().y), 16.0, color);
    response.on_hover_cursor(CursorIcon::PointingHand).clicked()
}

fn count_header(ui: &mut Ui, view: &mut View, title: &str, count: usize, top: f32) {
    ui.add_space(top);
    ui.horizontal(|ui| {
        widgets::h2_inline(ui, view, title);
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            widgets::small(ui, view, &count.to_string());
        });
    });
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
}

impl ArtistPage {
    fn new(ctx: &egui::Context, api: &Api, id: i64) -> ArtistPage {
        let (details_api, tracks_api, external_api) = (api.clone(), api.clone(), api.clone());
        ArtistPage {
            id,
            data: Fetch::spawn(ctx, move || details_api.get(&format!("/api/artists/{id}"))),
            tracks: Fetch::spawn(ctx, move || tracks_api.get(&format!("/api/artists/{id}/tracks"))),
            external: Fetch::spawn(ctx, move || external_api.get(&format!("/api/artists/{id}/external"))),
            top: None,
            popular_open: false,
            albums_open: false,
            appears_open: false,
            bio_open: false,
        }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        view.theme = Some(Theme::Neutral);
        let Some(details) = self.data.get() else {
            if let Some(error) = self.data.error() {
                widgets::error(ui, view, &error);
            }
            return;
        };
        let own: Vec<String> = details.albums.iter().filter_map(|album| album.cover()).collect();
        let covers = if own.is_empty() { details.appears_on.iter().filter_map(|album| album.cover()).collect() } else { own };
        view.background = Background::Mosaic { covers, opacity: 0.2 };
        if self.top.is_none() {
            let api = view.api.clone();
            let name = details.name.clone();
            self.top = Some(Fetch::spawn(ui.ctx(), move || api.get(&format!("/api/artist-top?name={}", encode(&name)))));
        }
        let tracks = self.tracks.get();
        let top = self.top.as_ref().and_then(|fetch| fetch.get()).unwrap_or_default();
        let external = self.external.get().filter(|external| external.available);
        let all: Vec<&Album> = details.albums.iter().chain(details.appears_on.iter()).collect();
        let years: Vec<i64> = all.iter().filter_map(|album| album.year).collect();
        let track_count = tracks.as_ref().map(|tracks| tracks.len() as i64).unwrap_or_else(|| details.albums.iter().map(|album| album.track_count).sum());
        let duration: f64 =
            tracks.as_ref().map(|tracks| tracks.iter().map(|track| track.duration.unwrap_or(0.0)).sum()).unwrap_or_else(|| details.albums.iter().map(|album| album.duration).sum());

        ui.add_space(24.0);
        ui.spacing_mut().item_spacing.y = 0.0;
        widgets::eyebrow(ui, view, t("Артист"));
        ui.add_space(6.0);
        let size = (view.viewport.width() * 0.064).clamp(40.0, 108.0);
        let width = ui.available_width();
        let name = widgets::wrapped_lines(ui, &details.name.to_uppercase(), theme::display(size, 900), view.palette.text, width, 3, -0.025, size * 0.98);
        let (rect, _) = ui.allocate_exact_size(name.size(), Sense::hover());
        ui.painter().galley(rect.min, name, view.palette.text);
        ui.add_space(22.0);
        if let Some(external) = &external {
            let mut facts = vec![];
            if let Some(country) = &external.country {
                facts.push(country.clone());
            }
            match (external.begin, external.end) {
                (Some(begin), Some(end)) => facts.push(format!("{begin}–{end}")),
                (Some(begin), None) => facts.push(tf("с {}", &[&begin])),
                _ => {}
            }
            facts.extend(external.genres.iter().take(4).cloned());
            if !facts.is_empty() {
                widgets::muted(ui, view, &facts.join(" · "));
                ui.add_space(16.0);
            }
        }
        ui.horizontal_wrapped(|ui| {
            ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
            let albums = details.albums.len() as i64;
            stat(ui, view, &albums.to_string(), &tn("альбомов", albums as u64));
            stat(ui, view, &track_count.to_string(), &tn("треков", track_count as u64));
            stat(ui, view, &format_long_duration(duration), t("музыки"));
            if let (Some(first), Some(last)) = (years.iter().min(), years.iter().max()) {
                let value = if first == last { first.to_string() } else { format!("{first}–{last}") };
                stat(ui, view, &value, t("годы"));
            }
        });
        ui.add_space(26.0);
        ui.horizontal_wrapped(|ui| {
            ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
            let list = tracks.clone().unwrap_or_default();
            if Button::new(Some("play"), t("Играть всё")).accent().large().enabled(tracks.is_some()).show(ui, view).clicked() {
                view.actions.push(Action::Play(list.clone(), 0));
            }
            if Button::new(Some("shuffle"), t("Вперемешку")).large().enabled(tracks.is_some()).show(ui, view).clicked() {
                view.actions.push(Action::Shuffle(list));
            }
        });
        ui.add_space(40.0);
        if let Some(bio) = external.as_ref().and_then(|external| external.bio.clone()) {
            let width = ui.available_width().min(900.0);
            let rows = if self.bio_open { 100 } else { 4 };
            let galley = widgets::wrapped(ui, &bio.text, theme::mono(15.0, 400), view.palette.muted(), width, rows, 0.0);
            let truncated = galley.rows.len() >= rows && !self.bio_open;
            let (rect, response) = ui.allocate_exact_size(galley.size(), Sense::click());
            ui.painter().galley(rect.min, galley, view.palette.muted());
            if truncated && response.on_hover_cursor(CursorIcon::PointingHand).clicked() {
                self.bio_open = true;
            }
            ui.add_space(44.0);
        }
        ui.spacing_mut().item_spacing.y = 10.0;
        if let Some(tracks) = &tracks
            && !tracks.is_empty()
        {
            let popular = by_popularity(tracks, &top.titles);
            egui::Frame::new()
                .fill(theme::alpha(view.palette.base, 0.8))
                .stroke(Stroke::new(1.0, theme::alpha(view.palette.text, 0.08)))
                .corner_radius(CornerRadius::same(20))
                .inner_margin(egui::Margin { left: 20, right: 20, top: 18, bottom: 12 })
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    count_header(ui, view, t("Популярные треки"), popular.len(), 0.0);
                    let count = if self.popular_open { popular.len() } else { popular.len().min(5) };
                    let shown: Vec<Track> = popular.iter().take(count).cloned().collect();
                    widgets::track_list(ui, view, &shown, TrackColumns { cover: true, album: true, header: false, origin: false });
                    if popular.len() > 5 && panel_toggle(ui, view, self.popular_open, popular.len()) {
                        self.popular_open = !self.popular_open;
                    }
                });
            ui.add_space(44.0);
        }
        for (title, albums, show_artist) in [(t("Альбомы"), &details.albums, false), (t("Участвует в"), &details.appears_on, true)] {
            if albums.is_empty() {
                continue;
            }
            let mut sorted: Vec<Album> = albums.clone();
            sorted.sort_by(|a, b| b.year.unwrap_or(0).cmp(&a.year.unwrap_or(0)).then(b.added_at.total_cmp(&a.added_at)));
            count_header(ui, view, title, sorted.len(), 0.0);
            let expanded = if show_artist { self.appears_open } else { self.albums_open };
            let shown: Vec<Album> = if expanded { sorted.clone() } else { sorted.iter().take(6).cloned().collect() };
            discography(ui, view, &shown, show_artist);
            if sorted.len() > 6 && panel_toggle(ui, view, expanded, sorted.len()) {
                if show_artist {
                    self.appears_open = !self.appears_open;
                } else {
                    self.albums_open = !self.albums_open;
                }
            }
            ui.add_space(44.0);
        }
        if let Some(external) = &external {
            let missing: Vec<_> = external.releases.iter().filter(|release| !release.owned).collect();
            if !missing.is_empty() {
                count_header(ui, view, t("Нет в библиотеке"), missing.len(), 0.0);
                for release in missing.iter().take(40) {
                    ui.horizontal(|ui| {
                        widgets::label(ui, &release.title, theme::mono(15.0, 600), view.palette.text);
                        let mut meta = vec![];
                        if let Some(kind) = &release.kind {
                            meta.push(kind.clone());
                        }
                        if let Some(year) = release.year {
                            meta.push(year.to_string());
                        }
                        widgets::small(ui, view, &meta.join(" · "));
                        if widgets::icon_button(ui, view, "search", 16.0, IconState { size: Some(30.0), ..Default::default() }).on_hover_text(t("Найти")).clicked() {
                            view.actions.push(Action::Open(Route::Search(format!("{} {}", details.name, release.title), SearchTab::Youtube)));
                        }
                    });
                }
            }
            if !external.links.is_empty() {
                ui.add_space(16.0);
                ui.horizontal_wrapped(|ui| {
                    ui.spacing_mut().item_spacing.x = 14.0;
                    for link in &external.links {
                        if widgets::link(ui, &link.label, theme::mono(14.0, 400), view.palette.muted(), view.palette.accent).clicked() {
                            ui.ctx().open_url(egui::OpenUrl::new_tab(&link.url));
                        }
                    }
                });
            }
        }
    }
}

fn discography(ui: &mut Ui, view: &mut View, albums: &[Album], show_artist: bool) {
    widgets::grid(ui, albums, 300.0, vec2(18.0, 4.0), |_| 80.0, |ui, _, album, width| {
        let (rect, response) = ui.allocate_exact_size(vec2(width, 80.0), Sense::click());
        let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), response.hovered(), 0.15);
        if hover > 0.0 {
            ui.painter().rect_filled(rect, CornerRadius::same(12), theme::alpha(view.palette.text, 0.06 * hover));
        }
        let cover = Rect::from_min_size(pos2(rect.left() + 8.0, rect.center().y - 32.0), Vec2::splat(64.0));
        widgets::paint_cover(ui, view, album.cover().as_deref(), cover, 8.0, &album.title);
        let left = cover.right() + 14.0;
        let mut parts = vec![];
        if show_artist {
            parts.push(album.artist.clone());
        }
        if let Some(year) = album.year {
            parts.push(year.to_string());
        }
        if album.track_count > 0 {
            parts.push(tn("{} треков", album.track_count as u64));
        }
        if album.duration > 0.0 {
            parts.push(format_long_duration(album.duration));
        }
        let available = rect.right() - left - 8.0;
        let title = widgets::elided(ui, &album.title, theme::mono(16.0, 700), view.palette.text, available);
        let meta = widgets::elided(ui, &parts.join(" · "), theme::mono(14.0, 400), view.palette.muted(), available);
        let top = rect.center().y - (title.size().y + meta.size().y + 4.0) / 2.0;
        let title_height = title.size().y;
        ui.painter().galley(pos2(left, top), title, view.palette.text);
        ui.painter().galley(pos2(left, top + title_height + 4.0), meta, view.palette.muted());
        let response = response.on_hover_cursor(CursorIcon::PointingHand);
        if response.clicked() {
            view.actions.push(Action::Open(Route::Album(album.id)));
        }
        widgets::album_menu(&response, view, album);
    });
}

pub struct YtmArtistPage {
    pub id: String,
    songs_open: bool,
    data: Fetch<YtmArtist>,
}

impl YtmArtistPage {
    fn new(ctx: &egui::Context, api: &Api, id: &str) -> YtmArtistPage {
        let api = api.clone();
        let path = format!("/api/ytm/artist/{id}");
        YtmArtistPage { id: id.to_string(), songs_open: false, data: Fetch::spawn(ctx, move || api.get(&path)) }
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let Some(artist) = pending_or_error(ui, view, &self.data) else {
            return;
        };
        let thumbnail = remote_image(artist.thumbnail.as_deref());
        view.theme = thumbnail.clone().map(Theme::Cover);
        ui.add_space(16.0);
        let width = ui.available_width();
        let gap = (view.viewport.width() * 0.03).clamp(24.0, 44.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            let side = detail_cover(ui, view, thumbnail.as_deref(), &artist.name, true);
            ui.add_space(gap);
            let meta_width = width - side - gap;
            widgets::bottom_aligned(ui, "detail-meta", vec2(meta_width, side), |ui| {
                {
                    ui.spacing_mut().item_spacing.y = 0.0;
                    widgets::eyebrow(ui, view, &format!("{} · YouTube Music", t("Артист")));
                    detail_title(ui, view, &artist.name, meta_width);
                    if let Some(listeners) = &artist.monthly_listeners {
                        widgets::label(ui, &tf("{} слушателей в месяц", &[&listeners]), theme::mono(15.0, 400), view.palette.muted());
                    }
                    ui.add_space(24.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 10.0;
                        if Button::new(Some("play"), t("Играть")).accent().padding(26.0, 12.0).enabled(!artist.songs.is_empty()).show(ui, view).clicked() {
                            view.actions.push(Action::Play(artist.songs.clone(), 0));
                        }
                        if let Some(first) = artist.songs.first()
                            && Button::new(Some("radio"), t("Радио")).show(ui, view).clicked()
                        {
                            view.actions.push(Action::Radio(first.clone()));
                        }
                    });
                }
            });
        });
        if let Some(description) = &artist.description {
            ui.add_space(20.0);
            let width = ui.available_width().min(900.0);
            let galley = widgets::wrapped(ui, description, theme::mono(15.0, 400), view.palette.muted(), width, 4, 0.0);
            let (rect, _) = ui.allocate_exact_size(galley.size(), Sense::hover());
            ui.painter().galley(rect.min, galley, view.palette.muted());
        }
        if !artist.songs.is_empty() {
            widgets::h2(ui, view, t("Треки"));
            let count = if self.songs_open { artist.songs.len() } else { artist.songs.len().min(10) };
            widgets::track_list(ui, view, &artist.songs[..count], TrackColumns { cover: true, album: true, header: false, origin: false });
            if artist.songs.len() > 10 && panel_toggle(ui, view, self.songs_open, artist.songs.len()) {
                self.songs_open = !self.songs_open;
            }
        }
        for (title, albums) in [(t("Альбомы"), &artist.albums), (t("Синглы и EP"), &artist.singles)] {
            if !albums.is_empty() {
                widgets::h2(ui, view, title);
                ytm_album_grid(ui, view, albums);
            }
        }
        if !artist.related.is_empty() {
            widgets::h2(ui, view, t("Похожие артисты"));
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
        let Some(album) = pending_or_error(ui, view, &self.data) else {
            return;
        };
        let thumbnail = remote_image(album.thumbnail.as_deref());
        view.theme = thumbnail.clone().map(Theme::Cover);
        ui.add_space(16.0);
        let width = ui.available_width();
        let gap = (view.viewport.width() * 0.03).clamp(24.0, 44.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            let side = detail_cover(ui, view, thumbnail.as_deref(), &album.title, false);
            ui.add_space(gap);
            let meta_width = width - side - gap;
            widgets::bottom_aligned(ui, "detail-meta", vec2(meta_width, side), |ui| {
                {
                    ui.spacing_mut().item_spacing.y = 0.0;
                    let kind = album.kind.clone().unwrap_or_else(|| t("Альбом").into());
                    widgets::eyebrow(ui, view, &format!("{kind} · YouTube Music"));
                    detail_title(ui, view, &album.title, meta_width);
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing.x = 0.0;
                        match &album.artist_browse_id {
                            Some(browse_id) => {
                                if widgets::link(ui, &album.artist, theme::mono(15.0, 600), view.palette.text, view.palette.text).clicked() {
                                    view.actions.push(Action::Open(Route::YtmArtist(browse_id.clone())));
                                }
                            }
                            None => {
                                widgets::label(ui, &album.artist, theme::mono(15.0, 600), view.palette.text);
                            }
                        }
                        let mut meta = String::new();
                        if let Some(year) = &album.year {
                            meta.push_str(&format!(" · {year}"));
                        }
                        meta.push_str(&format!(" · {}", tf("{} тр.", &[&album.tracks.len()])));
                        if let Some(duration) = album.duration {
                            meta.push_str(&format!(" · {}", format_long_duration(duration)));
                        }
                        widgets::label(ui, &meta, theme::mono(15.0, 400), view.palette.muted());
                    });
                    if album.local_count > 0 {
                        ui.add_space(8.0);
                        widgets::label(ui, &format!("✓ {}", tf("{} треков уже в библиотеке", &[&album.local_count])), theme::mono(14.0, 600), view.palette.accent);
                    }
                    ui.add_space(24.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 10.0;
                        if Button::new(Some("play"), t("Играть")).accent().padding(26.0, 12.0).show(ui, view).clicked() {
                            view.actions.push(Action::Play(album.tracks.clone(), 0));
                        }
                        if Button::new(Some("shuffle"), t("Вперемешку")).show(ui, view).clicked() {
                            view.actions.push(Action::Shuffle(album.tracks.clone()));
                        }
                        if Button::new(Some("download"), t("Скачать альбом")).show(ui, view).clicked() {
                            let path = format!("/api/ytm/album/{}/download", self.id);
                            view.actions.push(Action::Background(Box::new(move |api: &Api| {
                                let _: serde_json::Value = api.post(&path, None)?;
                                Ok(t("Альбом добавлен в загрузки").into())
                            })));
                        }
                    });
                }
            });
        });
        ui.add_space(36.0);
        widgets::track_list(ui, view, &album.tracks, TrackColumns { cover: false, album: false, header: true, origin: false });
    }
}

pub struct DownloadsPage {
    magnet: String,
    list: Fetch<Vec<Download>>,
    shown: Option<Vec<Download>>,
    polled: Instant,
}

fn status_label(status: &str) -> &str {
    match status {
        "queued" => t("В очереди"),
        "downloading" => t("Качается"),
        "importing" => t("Импорт"),
        "done" => t("В библиотеке"),
        "error" => t("Ошибка"),
        other => other,
    }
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
        widgets::h1(ui, view, t("Загрузки"), None);
        widgets::card(ui, view, t("Добавить с RuTracker"), |ui, view| {
            widgets::muted(ui, view, t("Найди раздачу в браузере и вставь magnet-ссылку, перетащи сюда .torrent или на телефоне нажми «Поделиться» → ponos music."));
            ui.add_space(12.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                let width = (ui.available_width() - 300.0).max(200.0);
                let edit = widgets::input(ui, view, &mut self.magnet, "magnet:?xt=urn:btih:…", width, false, false);
                let submit = edit.lost_focus() && ui.input(|input| input.key_pressed(egui::Key::Enter));
                if (Button::new(Some("download"), t("Скачать")).accent().show(ui, view).clicked() || submit) && !self.magnet.trim().is_empty() {
                    let body = json!({"magnet": self.magnet.trim()});
                    self.magnet.clear();
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        let _: serde_json::Value = api.post("/api/downloads/magnet", Some(body))?;
                        Ok(t("Торрент добавлен").into())
                    })));
                }
                if Button::new(None, ".torrent").show(ui, view).clicked() {
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        let Some(file) = rfd::FileDialog::new().add_filter("torrent", &["torrent"]).pick_file() else {
                            return Ok(String::new());
                        };
                        api.upload("/api/downloads/torrent", &file)?;
                        Ok(t("Торрент добавлен").into())
                    })));
                }
            });
        });
        let Some(downloads) = self.shown.clone() else {
            if let Some(error) = self.list.error() {
                widgets::error(ui, view, &error);
            }
            return;
        };
        let (active, finished): (Vec<&Download>, Vec<&Download>) = downloads.iter().partition(|download| !matches!(download.status.as_str(), "done" | "error"));
        if downloads.is_empty() {
            ui.add_space(20.0);
            widgets::muted(ui, view, t("Пока ничего не качали."));
            return;
        }
        for (title, list) in [(t("Активные"), active), (t("Готово"), finished)] {
            if list.is_empty() {
                continue;
            }
            widgets::h2(ui, view, title);
            for download in list {
                download_row(ui, view, download);
            }
        }
    }
}

fn download_row(ui: &mut Ui, view: &mut View, download: &Download) {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .stroke(Stroke::new(1.0, view.palette.border()))
        .corner_radius(CornerRadius::same(12))
        .inner_margin(egui::Margin::symmetric(16, 14))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 12.0;
                let main_width = (ui.available_width() - 36.0 - 12.0).max(200.0);
                ui.vertical(|ui| {
                    ui.set_width(main_width);
                    ui.spacing_mut().item_spacing.y = 0.0;
                    let title = widgets::elided(ui, &download.title, theme::mono(16.0, 600), view.palette.text, main_width);
                    let sense = if download.status == "done" { Sense::click() } else { Sense::hover() };
                    let (rect, response) = ui.allocate_exact_size(title.size(), sense);
                    ui.painter().galley(rect.min, title, view.palette.text);
                    if response.on_hover_cursor(if download.status == "done" { CursorIcon::PointingHand } else { CursorIcon::Default }).clicked() {
                        view.actions.push(Action::Open(Route::Albums));
                    }
                    ui.add_space(6.0);
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing.x = 8.0;
                        let source = match download.source.as_str() {
                            "torrent" => t("Торрент"),
                            "youtube" => "YouTube",
                            _ => "Soulseek",
                        };
                        widgets::tag(ui, view, source, TagKind::Plain);
                        let color = match download.status.as_str() {
                            "done" => view.palette.accent,
                            "error" => DANGER,
                            "downloading" | "importing" => view.palette.text,
                            _ => view.palette.muted(),
                        };
                        widgets::label(ui, status_label(&download.status), theme::mono(14.0, 600), color);
                        let percent = (download.progress * 100.0).round();
                        if download.status == "downloading" {
                            let mut text = format!("{percent}% · {} · {}", format_bytes(download.size), tf("{}/с", &[&format_bytes(download.speed)]));
                            if let Some(eta) = download.eta.filter(|eta| *eta > 0.0) {
                                text.push_str(&format!(" · {}", tf("ещё {}", &[&format_duration(Some(eta))])));
                            }
                            widgets::label(ui, &text, theme::mono(14.0, 400), view.palette.muted());
                        }
                        if download.status == "queued" && download.source == "torrent" {
                            widgets::label(ui, t("получаю метаданные…"), theme::mono(14.0, 400), view.palette.muted());
                        }
                        if download.status == "error"
                            && let Some(error) = &download.error
                        {
                            widgets::label(ui, &tm(error), theme::mono(14.0, 400), DANGER);
                        }
                    });
                    if matches!(download.status.as_str(), "downloading" | "queued" | "importing") {
                        ui.add_space(10.0);
                        widgets::bar(ui, view, download.progress as f32, main_width);
                    }
                });
                let done = download.status == "done";
                let hint = if done { t("Убрать из списка (файлы останутся)") } else { t("Отменить и удалить скачанное") };
                if widgets::icon_button(ui, view, if done { "close" } else { "trash" }, 18.0, IconState::default()).on_hover_text(hint).clicked() {
                    let id = download.id;
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        api.delete(&format!("/api/downloads/{id}"))?;
                        Ok(String::new())
                    })));
                }
            });
        });
    ui.add_space(8.0 - ui.spacing().item_spacing.y);
}

pub struct SettingsPage {
    draft: DesktopConfig,
    sources: Fetch<SourcesStatus>,
    scan: Fetch<ScanStatus>,
    musicbrainz: Fetch<MbStatus>,
    found: Fetch<Vec<FoundServer>>,
    searched: bool,
    polled: Instant,
    soulseek_user: String,
    soulseek_password: String,
    soulseek_editing: bool,
    autostart: bool,
}

fn folder_row(ui: &mut Ui, view: &mut View, label: &str, path: &str) -> Option<String> {
    let mut picked = None;
    setting_row(ui, view, label, |ui, view| {
        ui.spacing_mut().item_spacing.x = 12.0;
        if Button::new(None, t("Выбрать папку…")).show(ui, view).clicked() {
            let mut dialog = rfd::FileDialog::new();
            if !path.is_empty() {
                dialog = dialog.set_directory(path);
            }
            picked = dialog.pick_folder().map(|folder| folder.to_string_lossy().into_owned());
        }
        let shown = if path.is_empty() { t("не выбрана") } else { path };
        widgets::label(ui, shown, theme::mono(15.0, 400), view.palette.text);
    });
    picked
}

fn save_folders(view: &mut View) {
    if let Err(error) = view.config.save() {
        view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error])));
    }
}

fn setting_row(ui: &mut Ui, view: &mut View, label: &str, add: impl FnOnce(&mut Ui, &mut View)) {
    ui.horizontal(|ui| {
        ui.allocate_ui_with_layout(vec2(190.0, 36.0), Layout::left_to_right(Align::Center), |ui| {
            widgets::label(ui, label, theme::mono(15.0, 500), view.palette.muted());
        });
        add(ui, view);
    });
    ui.add_space(4.0);
}

fn switch_row(ui: &mut Ui, view: &View, value: &mut bool, title: &str, hint: &str) -> bool {
    let mut changed = false;
    ui.horizontal(|ui| {
        let width = ui.available_width();
        ui.vertical(|ui| {
            ui.set_width((width - 46.0 - 16.0).max(100.0));
            ui.spacing_mut().item_spacing.y = 2.0;
            widgets::label(ui, title, theme::mono(16.0, 700), view.palette.text);
            if !hint.is_empty() {
                widgets::label(ui, hint, theme::mono(14.0, 400), view.palette.muted());
            }
        });
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            changed = widgets::switch(ui, view, value).changed();
        });
    });
    ui.add_space(8.0);
    changed
}

fn range_row(ui: &mut Ui, view: &mut View, value: &mut f32, title: &str, hint: &str, id: egui::Id) -> (bool, bool) {
    let mut changed = false;
    let mut released = false;
    ui.horizontal(|ui| {
        let width = ui.available_width();
        ui.vertical(|ui| {
            ui.set_width((width - 280.0 - 16.0).max(100.0));
            ui.spacing_mut().item_spacing.y = 2.0;
            widgets::label(ui, title, theme::mono(16.0, 700), view.palette.text);
            if !hint.is_empty() {
                widgets::label(ui, hint, theme::mono(14.0, 400), view.palette.muted());
            }
        });
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            ui.spacing_mut().item_spacing.x = 12.0;
            let (rect, _) = ui.allocate_exact_size(vec2(220.0, 24.0), Sense::hover());
            let output = widgets::range(ui, view, rect, *value, id);
            widgets::label(ui, &format!("{}%", (value.clamp(0.0, 1.0) * 100.0).round()), theme::mono(14.0, 500), view.palette.muted());
            if let Some(dragged) = output.value {
                *value = dragged.clamp(0.0, 1.0);
                changed = true;
            }
            released = output.released;
        });
    });
    ui.add_space(8.0);
    (changed, released)
}

fn local_time(seconds: f64) -> String {
    use chrono::TimeZone;
    match chrono::Local.timestamp_opt(seconds as i64, 0).single() {
        Some(time) => time.format("%d.%m.%Y, %H:%M:%S").to_string(),
        None => String::new(),
    }
}

impl SettingsPage {
    fn new(ctx: &egui::Context, api: &Api, config: &DesktopConfig) -> SettingsPage {
        let (sources_api, scan_api, mb_api) = (api.clone(), api.clone(), api.clone());
        SettingsPage {
            draft: config.clone(),
            sources: Fetch::spawn(ctx, move || sources_api.get("/api/sources/status")),
            scan: Fetch::spawn(ctx, move || scan_api.get("/api/library/status")),
            musicbrainz: Fetch::spawn(ctx, move || mb_api.get("/api/musicbrainz/status")),
            found: Fetch::spawn(ctx, || Ok(Vec::new())),
            searched: false,
            polled: Instant::now(),
            soulseek_user: String::new(),
            soulseek_password: String::new(),
            soulseek_editing: false,
            autostart: crate::shell::autostart_enabled(),
        }
    }

    fn refresh(&mut self, ctx: &egui::Context, api: &Api) {
        let (sources_api, scan_api, mb_api) = (api.clone(), api.clone(), api.clone());
        self.sources.reload(ctx, move || sources_api.get("/api/sources/status"));
        self.scan.reload(ctx, move || scan_api.get("/api/library/status"));
        self.musicbrainz.reload(ctx, move || mb_api.get("/api/musicbrainz/status"));
        self.polled = Instant::now();
    }

    fn show(&mut self, ui: &mut Ui, view: &mut View) {
        self.draft.show_queue = view.config.show_queue;
        let busy = self.scan.get().is_some_and(|scan| scan.running) || self.musicbrainz.get().is_some_and(|mb| mb.running);
        let interval = if busy { Duration::from_secs(1) } else { Duration::from_secs(5) };
        if self.polled.elapsed() > interval && !self.scan.is_busy() {
            self.refresh(ui.ctx(), view.api);
        }
        ui.ctx().request_repaint_after(interval);
        widgets::h1(ui, view, t("Настройки"), None);
        let field_width = 420.0f32.min(ui.available_width() - 260.0).max(200.0);

        widgets::card(ui, view, t("Внешний вид"), |ui, view| {
            let mut stylized = view.config.stylized_covers;
            if switch_row(ui, view, &mut stylized, t("Стилизованные обложки"), t("Векторные версии на главной, в альбомах и артистах. Оригинал — при наведении.")) {
                view.config.stylized_covers = stylized;
                self.draft.stylized_covers = stylized;
                let _ = view.config.save();
            }
            let mut opacity = view.config.background_opacity;
            let (changed, released) = range_row(ui, view, &mut opacity, t("Прозрачность фона"), t("Насколько прозрачен фон плеера: при уменьшении сквозь окна виден рабочий стол."), egui::Id::unique("appearance-background-opacity"));
            if changed {
                view.config.background_opacity = opacity;
                self.draft.background_opacity = opacity;
                if released {
                    let _ = view.config.save();
                }
            }
            let mut art_opacity = view.config.art_opacity;
            let (changed, released) = range_row(ui, view, &mut art_opacity, t("Прозрачность векторного арта"), t("Насколько прозрачны векторные версии обложек на фоне и на экране воспроизведения."), egui::Id::unique("appearance-art-opacity"));
            if changed {
                view.config.art_opacity = art_opacity;
                self.draft.art_opacity = art_opacity;
                if released {
                    let _ = view.config.save();
                }
            }
            switch_row(ui, view, &mut self.draft.cover_theme, t("Цвета по обложке"), t("Интерфейс подстраивается под обложку играющего альбома."));
            ui.add_space(6.0);
            widgets::label(ui, t("Язык"), theme::mono(16.0, 400), view.palette.text);
            ui.add_space(8.0);
            ui.horizontal_wrapped(|ui| {
                ui.spacing_mut().item_spacing = vec2(8.0, 8.0);
                let current = view.config.language.clone();
                let choices = std::iter::once((String::new(), t("Как в системе").to_string())).chain(i18n::Lang::ALL.iter().map(|lang| (lang.code().to_string(), lang.native_name().to_string())));
                for (code, label) in choices {
                    if widgets::chip(ui, view, &label, current == code).clicked() && current != code {
                        i18n::set_language(&code);
                        view.config.language = code.clone();
                        self.draft.language = code;
                        let _ = view.config.save();
                        ui.ctx().request_repaint();
                    }
                }
            });
        });

        widgets::card(ui, view, t("Библиотека"), |ui, view| {
            if self.draft.use_remote {
                widgets::muted(ui, view, t("Папки с музыкой задаются на удалённом сервере."));
                ui.add_space(12.0);
            } else {
                let music = view.config.music_dir.clone();
                if let Some(folder) = folder_row(ui, view, t("Папка с музыкой"), &music) {
                    self.draft.music_dir = folder.clone();
                    view.config.music_dir = folder;
                    save_folders(view);
                }
                let downloads = view.config.downloads_dir.clone();
                if let Some(folder) = folder_row(ui, view, t("Папка загрузок"), &downloads) {
                    self.draft.downloads_dir = folder.clone();
                    view.config.downloads_dir = folder;
                    save_folders(view);
                }
                if view.config.needs_restart(view.running) {
                    ui.add_space(6.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 12.0;
                        widgets::muted(ui, view, t("Новые папки подключатся после перезапуска."));
                        if Button::new(Some("repeat"), t("Перезапустить")).accent().show(ui, view).clicked() {
                            view.actions.push(Action::Restart);
                        }
                    });
                }
                ui.add_space(12.0);
            }
            let running = self.scan.get().is_some_and(|scan| scan.running);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                if Button::new(None, t("Пересканировать")).accent().enabled(!running).show(ui, view).clicked() {
                    view.actions.push(Action::Background(Box::new(|api: &Api| {
                        let _: serde_json::Value = api.post("/api/library/scan?full=false", None)?;
                        Ok(t("Сканирование запущено").into())
                    })));
                }
                if Button::new(None, t("Полное пересканирование")).enabled(!running).show(ui, view).clicked() {
                    view.actions.push(Action::Background(Box::new(|api: &Api| {
                        let _: serde_json::Value = api.post("/api/library/scan?full=true", None)?;
                        Ok(t("Полное сканирование запущено").into())
                    })));
                }
            });
            match self.scan.get() {
                Some(scan) if scan.running => {
                    ui.add_space(6.0);
                    widgets::label(ui, &tf("Сканирую… {} / {} папок", &[&scan.processed, &scan.total]), theme::mono(16.0, 400), view.palette.text);
                }
                Some(scan) => {
                    if let Some(finished) = scan.finished_at {
                        ui.add_space(6.0);
                        widgets::muted(ui, view, &tf("Последний скан: {} · добавлено {}, обновлено {}, удалено {}", &[&local_time(finished), &scan.added, &scan.updated, &scan.removed]));
                    }
                    if !scan.errors.is_empty() {
                        ui.add_space(6.0);
                        widgets::label(ui, &tf("Ошибки ({})", &[&scan.errors.len()]), theme::mono(14.0, 600), DANGER);
                        for error in scan.errors.iter().take(5) {
                            widgets::label(ui, error, theme::mono(13.0, 400), view.palette.muted());
                        }
                    }
                }
                None => {}
            }
        });

        widgets::card(ui, view, "MusicBrainz", |ui, view| {
            widgets::small(
                ui,
                view,
                t("Сверка альбомов с открытой музыкальной базой: канонические имена артистов, точный состав совместных релизов и группировка изданий. В MusicBrainz отправляются только названия альбомов и имена артистов."),
            );
            let running = self.musicbrainz.get().is_some_and(|mb| mb.running);
            if let Some(mb) = self.musicbrainz.get() {
                ui.add_space(6.0);
                let text = if mb.running {
                    tf("Сверяю… {} из {}", &[&mb.processed, &mb.total])
                } else {
                    tf("Сверено {} из {} альбомов, найдено в базе {}", &[&mb.checked, &mb.albums, &mb.matched])
                };
                widgets::label(ui, &text, theme::mono(16.0, 400), view.palette.text);
            }
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                for (label, force, accent) in [(t("Сверить новые"), false, true), (t("Перепроверить ненайденные"), true, false)] {
                    let button = Button::new(None, label).enabled(!running);
                    let button = if accent { button.accent() } else { button };
                    if button.show(ui, view).clicked() {
                        view.actions.push(Action::Background(Box::new(move |api: &Api| {
                            let _: serde_json::Value = api.post(&format!("/api/musicbrainz/sync?force={force}"), None)?;
                            Ok(t("Сверка MusicBrainz запущена").into())
                        })));
                    }
                }
            });
        });

        widgets::card(ui, view, "Soulseek", |ui, view| {
            let soulseek = self.sources.get().and_then(|sources| sources.soulseek);
            let Some(status) = soulseek else {
                widgets::muted(ui, view, t("Проверяю…"));
                return;
            };
            if !status.ok {
                widgets::notice(ui, view, &tf("slskd недоступен: {}", &[&tm(&status.error.clone().unwrap_or_default())]), true);
                return;
            }
            let online = status.logged_in == Some(true);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 0.0;
                widgets::dot(ui, if online { view.palette.accent } else { DANGER });
                match (&status.username, online) {
                    (Some(name), true) => {
                        widgets::label(ui, t("Подключён как "), theme::mono(16.0, 400), view.palette.text);
                        widgets::label(ui, name, theme::mono(16.0, 700), view.palette.text);
                    }
                    (Some(name), false) => {
                        widgets::label(ui, &tf("Не подключён (ник {})", &[&name]), theme::mono(16.0, 400), view.palette.text);
                    }
                    _ => {
                        widgets::label(ui, t("Не подключён"), theme::mono(16.0, 400), view.palette.text);
                    }
                }
            });
            ui.add_space(8.0);
            if online && !self.soulseek_editing {
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 10.0;
                    if Button::new(None, t("Искать музыку")).accent().show(ui, view).clicked() {
                        view.actions.push(Action::Open(Route::Search(String::new(), SearchTab::Soulseek)));
                    }
                    if Button::new(None, t("Сменить аккаунт")).show(ui, view).clicked() {
                        self.soulseek_editing = true;
                    }
                    if Button::new(None, t("Отключить")).show(ui, view).clicked() {
                        view.actions.push(Action::Background(Box::new(|api: &Api| {
                            let _: serde_json::Value = api.post("/api/soulseek/disconnect", None)?;
                            Ok(t("Soulseek отключён").into())
                        })));
                    }
                });
                return;
            }
            widgets::small(ui, view, t("Аккаунт Soulseek создаётся при первом входе: придумайте ник и пароль."));
            ui.add_space(8.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                widgets::input(ui, view, &mut self.soulseek_user, t("ник"), 200.0, true, false);
                widgets::input(ui, view, &mut self.soulseek_password, t("пароль"), 200.0, true, true);
                let ready = !self.soulseek_user.trim().is_empty() && !self.soulseek_password.is_empty();
                if Button::new(None, t("Подключиться")).accent().enabled(ready).show(ui, view).clicked() {
                    let body = json!({"username": self.soulseek_user.trim(), "password": self.soulseek_password});
                    self.soulseek_editing = false;
                    view.actions.push(Action::Background(Box::new(move |api: &Api| {
                        let _: serde_json::Value = api.post("/api/soulseek/connect", Some(body))?;
                        Ok(t("Подключение к Soulseek…").into())
                    })));
                }
                if online && Button::new(None, t("Отмена")).show(ui, view).clicked() {
                    self.soulseek_editing = false;
                }
            });
        });

        widgets::card(ui, view, t("Торренты"), |ui, view| {
            let Some(torrents) = self.sources.get().map(|sources| sources.qbittorrent) else {
                widgets::muted(ui, view, t("Проверяю…"));
                return;
            };
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 0.0;
                widgets::dot(ui, if torrents.ok { view.palette.accent } else { DANGER });
                widgets::label(ui, t("Движок "), theme::mono(16.0, 400), view.palette.text);
                let detail = if torrents.ok { tm(&torrents.version.unwrap_or_default()) } else { tm(&torrents.error.unwrap_or_default()) };
                widgets::label(ui, &detail, theme::mono(16.0, 400), view.palette.muted());
            });
        });

        widgets::card(ui, view, t("Сервер"), |ui, view| {
            widgets::muted(ui, view, &tf("Сейчас: {} ({})", &[&view.api.base(), &if view.backend_embedded { t("встроенный") } else { t("внешний") }]));
            ui.add_space(12.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 6.0;
                if widgets::chip(ui, view, t("Встроенный сервер"), !self.draft.use_remote).clicked() {
                    self.draft.use_remote = false;
                }
                if widgets::chip(ui, view, t("Удалённый сервер"), self.draft.use_remote).clicked() {
                    self.draft.use_remote = true;
                }
            });
            ui.add_space(12.0);
            if self.draft.use_remote {
                setting_row(ui, view, t("Адрес сервера"), |ui, view| {
                    widgets::input(ui, view, &mut self.draft.remote_url, "http://192.168.1.10:8765", field_width, true, false);
                });
                ui.add_space(4.0);
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 10.0;
                    let scanning = self.found.is_busy();
                    if Button::new(None, t("Найти серверы в сети")).enabled(!scanning).show(ui, view).clicked() {
                        self.searched = true;
                        self.found.reload(ui.ctx(), crate::discovery::scan);
                    }
                    if scanning {
                        widgets::small(ui, view, t("Ищу серверы в сети…"));
                    }
                });
                if self.searched && !self.found.is_busy() {
                    match self.found.get() {
                        Some(servers) if servers.is_empty() => {
                            ui.add_space(8.0);
                            widgets::muted(ui, view, t("Серверов не найдено"));
                        }
                        Some(servers) => {
                            ui.add_space(8.0);
                            widgets::label(ui, t("Серверы в сети"), theme::mono(15.0, 500), view.palette.muted());
                            for server in servers {
                                ui.add_space(4.0);
                                ui.horizontal(|ui| {
                                    ui.spacing_mut().item_spacing.x = 10.0;
                                    widgets::label(ui, &server.name, theme::mono(16.0, 700), view.palette.text);
                                    widgets::label(ui, &server.url, theme::mono(14.0, 400), view.palette.muted());
                                    if Button::new(None, t("Подключиться")).show(ui, view).clicked() {
                                        self.draft.remote_url = server.url.clone();
                                        let api = Api::new(&server.url);
                                        let name = server.name.clone();
                                        view.actions.push(Action::Background(Box::new(move |_: &Api| {
                                            if api.health() {
                                                Ok(tf("Сервер найден: {} — сохраните и перезапустите", &[&name]).into())
                                            } else {
                                                Err(anyhow::anyhow!(crate::i18n::tm(t("Сервер не отвечает"))))
                                            }
                                        })));
                                    }
                                });
                            }
                        }
                        None => {}
                    }
                }
                return;
            }
            setting_row(ui, view, t("Порт"), |ui, _| {
                ui.add(egui::DragValue::new(&mut self.draft.port).range(1024..=65535));
            });
            switch_row(ui, view, &mut self.draft.lan_access, t("Доступ из локальной сети"), t("Для телефона и других устройств"));
            switch_row(ui, view, &mut self.draft.scan_on_startup, t("Сканировать при запуске"), "");
            switch_row(ui, view, &mut self.draft.musicbrainz_enabled, "MusicBrainz", t("Сопоставлять альбомы с базой MusicBrainz"));
        });

        widgets::card(ui, view, t("Приложение"), |ui, view| {
            switch_row(ui, view, &mut self.draft.close_to_tray, t("Сворачивать в трей"), t("Закрытие окна не останавливает музыку"));
            switch_row(ui, view, &mut self.draft.start_hidden, t("Запускать свёрнутым"), "");
            let mut autostart = self.autostart;
            if switch_row(ui, view, &mut autostart, t("Запускать вместе с системой"), "") {
                match crate::shell::set_autostart(autostart) {
                    Ok(()) => self.autostart = autostart,
                    Err(error) => view.actions.push(Action::Toast(tf("Автозапуск: {}", &[&error]))),
                }
            }
        });

        widgets::card(ui, view, t("Обновления"), |ui, view| {
            let snapshot = crate::update::snapshot();
            widgets::label(ui, &tf("Версия {}", &[&crate::update::CURRENT]), theme::mono(16.0, 400), view.palette.text);
            ui.add_space(8.0);
            if switch_row(ui, view, &mut self.draft.check_updates, t("Проверять обновления"), t("Раз в несколько часов смотреть новые версии на GitHub.")) {
                crate::update::set_auto(self.draft.check_updates);
                view.config.check_updates = self.draft.check_updates;
                let _ = view.config.save();
            }
            match (&snapshot.available, &snapshot.phase) {
                (_, crate::update::Phase::Checking) => {
                    widgets::muted(ui, view, t("Проверяю…"));
                }
                (Some(release), phase) => {
                    widgets::label(ui, &tf("Доступна версия {}", &[&release.version]), theme::mono(16.0, 700), view.palette.accent);
                    ui.add_space(8.0);
                    super::updates::actions(ui, view, release, phase, false);
                }
                (None, crate::update::Phase::Failed(message)) => {
                    widgets::label(ui, message, theme::mono(14.0, 400), DANGER);
                }
                (None, _) => {
                    if let Some(checked) = snapshot.checked_at {
                        widgets::muted(ui, view, &tf("Установлена последняя версия · проверено {}", &[&local_time(checked)]));
                    }
                }
            }
            if !matches!(snapshot.phase, crate::update::Phase::Checking | crate::update::Phase::Downloading(_) | crate::update::Phase::Installing) {
                ui.add_space(8.0);
                if Button::new(Some("repeat"), t("Проверить обновления")).show(ui, view).clicked() {
                    crate::update::check_now();
                }
            }
        });

        ui.add_space(20.0);
        let changed = self.draft != *view.config;
        let restart = self.draft.needs_restart(view.running);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 12.0;
            if changed && Button::new(Some("check"), t("Сохранить")).accent().show(ui, view).clicked() {
                *view.config = self.draft.clone();
                match view.config.save() {
                    Ok(()) => view.actions.push(Action::Toast(t("Настройки сохранены").into())),
                    Err(error) => view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error]))),
                }
            }
            if !changed && view.config.needs_restart(view.running) {
                widgets::muted(ui, view, t("Изменения сервера применятся после перезапуска."));
                if Button::new(Some("repeat"), t("Перезапустить")).accent().show(ui, view).clicked() {
                    view.actions.push(Action::Restart);
                }
            } else if changed && restart {
                widgets::muted(ui, view, t("потребуется перезапуск"));
            }
        });
        ui.add_space(30.0);
    }
}
