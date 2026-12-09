use std::time::{Duration, Instant};

use egui::text::{LayoutJob, TextFormat};
use egui::{Color32, CornerRadius, CursorIcon, Rect, Sense, Stroke, StrokeKind, Ui, Vec2, pos2, vec2};
use rand::seq::SliceRandom;
use serde_json::json;

use super::background::Background;
use super::pages::{self, Pending, SearchTab};
use super::widgets::{self, EASE_OUT, SPRING, TagKind, TrackColumns, bezier};
use super::{Action, Route, View};
use crate::api::{Album, Api, Fetch, SearchResult, SoulseekCandidate, SoulseekSearch, Track, YtmSearch, encode, format_bytes, format_long_duration};
use crate::i18n::{t, tf, tn};
use crate::theme::{self, alpha, mix_colors};

const GAP: f32 = 12.0;
const TARGET_TILE: f32 = 200.0;
const BOTTOM_SPACE: f32 = 16.0;
const SHAPES: [(usize, usize, f32); 4] = [(2, 2, 0.08), (2, 1, 0.12), (1, 2, 0.12), (1, 1, 0.68)];

#[derive(Clone, Copy, PartialEq)]
enum Reason {
    Played,
    Related,
    Random,
}

#[derive(Clone, Copy, PartialEq)]
enum TileKind {
    Big,
    Wide,
    Tall,
    Small,
}

#[derive(Clone, Copy)]
struct Placement {
    column: usize,
    row: usize,
    width: usize,
    height: usize,
    delay: f64,
}

impl Placement {
    fn kind(&self) -> TileKind {
        match (self.width > 1, self.height > 1) {
            (true, true) => TileKind::Big,
            (true, false) => TileKind::Wide,
            (false, true) => TileKind::Tall,
            (false, false) => TileKind::Small,
        }
    }
}

struct Mulberry(u32);

impl Mulberry {
    fn next(&mut self) -> f64 {
        self.0 = self.0.wrapping_add(0x6d2b_79f5);
        let state = self.0;
        let mut t = (state ^ (state >> 15)).wrapping_mul(1 | state);
        t = (t.wrapping_add((t ^ (t >> 7)).wrapping_mul(61 | t))) ^ t;
        (t ^ (t >> 14)) as f64 / 4_294_967_296.0
    }
}

fn pack(columns: usize, rows: usize, seed: u32) -> Vec<Placement> {
    let mut random = Mulberry(seed);
    let mut taken = vec![vec![false; columns]; rows];
    let fits = |taken: &Vec<Vec<bool>>, column: usize, row: usize, width: usize, height: usize| {
        if column + width > columns || row + height > rows {
            return false;
        }
        (row..row + height).all(|y| (column..column + width).all(|x| !taken[y][x]))
    };
    let mut placements = Vec::new();
    let hero = if columns >= 8 && rows >= 4 { 3 } else { 2 };
    for row in 0..rows {
        for column in 0..columns {
            if taken[row][column] {
                continue;
            }
            let mut chosen = (1, 1);
            if placements.is_empty() && rows >= hero && fits(&taken, column, row, hero, hero) {
                chosen = (hero, hero);
            } else {
                let roll = random.next() as f32;
                let mut accumulated = 0.0;
                let shape = SHAPES.iter().find(|(_, _, weight)| {
                    accumulated += weight;
                    roll < accumulated
                });
                if let Some((width, height, _)) = shape
                    && fits(&taken, column, row, *width, *height)
                {
                    chosen = (*width, *height);
                }
            }
            let (width, height) = chosen;
            for line in taken.iter_mut().skip(row).take(height) {
                for cell in line.iter_mut().skip(column).take(width) {
                    *cell = true;
                }
            }
            placements.push(Placement { column, row, width, height, delay: (random.next() * 600.0).round() / 1000.0 });
        }
    }
    placements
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
    soulseek_expanded: Option<String>,
    picks: Vec<(Album, Reason)>,
    seed: u32,
    random: Option<Fetch<Vec<Track>>>,
}

impl HomePage {
    pub fn new(query: String, tab: SearchTab) -> HomePage {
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
            soulseek_expanded: None,
            picks: Vec::new(),
            seed: rand::random::<u32>() >> 1,
            random: None,
        }
    }

    pub fn fits(&self) -> bool {
        self.query.trim().is_empty()
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let albums = view.library.albums.get();
        let covers: Vec<String> = albums.as_ref().map(|albums| albums.iter().take(16).filter_map(|album| album.cover()).collect()).unwrap_or_default();
        let query = self.query.trim().to_string();
        view.background = Background::Mosaic { covers, opacity: if query.is_empty() { 0.16 } else { 0.06 } };
        self.search_box(ui, view);
        if query.is_empty() {
            ui.add_space(14.0 - ui.spacing().item_spacing.y);
            self.footer(ui, view);
            ui.add_space(22.0 - ui.spacing().item_spacing.y);
            self.wall(ui, view, albums);
            return;
        }
        ui.add_space(22.0 - ui.spacing().item_spacing.y);
        let settled = self.edited.elapsed() > Duration::from_millis(250);
        if !settled {
            ui.ctx().request_repaint_after(Duration::from_millis(260));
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
                    if library_results(ui, view, &fetch, &query) {
                        self.tab = SearchTab::Youtube;
                    }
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
                    pages::ytm_results(ui, view, &fetch);
                }
            }
            SearchTab::Soulseek => self.soulseek_results(ui, view, &query),
        }
    }

    fn search_box(&mut self, ui: &mut Ui, view: &mut View) {
        let width = ui.available_width();
        let height = 67.0;
        let (outer, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
        let id = egui::Id::unique("home-search");
        let focused = ui.memory(|memory| memory.has_focus(id));
        let focus = ui.ctx().animate_bool_with_time(id.with("focus"), focused, 0.35);
        let rect = outer.translate(vec2(0.0, -2.0 * bezier(EASE_OUT, focus)));
        let click = ui.interact(rect, id.with("box"), Sense::click());
        let palette = view.palette;
        widgets::shadow(ui, rect, 20.0, 20.0, 50.0, Color32::from_black_alpha(77));
        if focus > 0.0 {
            ui.painter().rect_stroke(rect.expand(2.0), CornerRadius::same(22), Stroke::new(4.0, alpha(palette.accent_soft(), focus)), StrokeKind::Outside);
        }
        let border = mix_colors(palette.accent, alpha(palette.text, 0.14), focus);
        ui.painter().rect(rect, CornerRadius::same(20), alpha(palette.base, 0.82), Stroke::new(1.5, border), StrokeKind::Inside);
        let icon_color = mix_colors(palette.accent, palette.muted(), focus);
        widgets::paint_icon(ui, view, "search", pos2(rect.left() + 22.0 + 11.0, rect.center().y), 22.0, icon_color);

        let tabs = [(SearchTab::Library, t("Библиотека")), (SearchTab::Youtube, "YouTube"), (SearchTab::Soulseek, "Soulseek")];
        let font = theme::mono(14.0, 600);
        let galleys: Vec<_> = tabs.iter().map(|(tab, label)| {
            let color = if *tab == self.tab { palette.on_accent } else { palette.muted() };
            (*tab, widgets::galley(ui, label, font.clone(), color, 0.0))
        }).collect();
        let tabs_width: f32 = galleys.iter().map(|(_, galley)| galley.size().x + 28.0).sum::<f32>() + 4.0 * (galleys.len() as f32 - 1.0) + 8.0;
        let tab_height = galleys[0].1.size().y + 18.0;
        let pill = Rect::from_min_size(pos2(rect.right() - 8.0 - tabs_width, rect.center().y - (tab_height + 8.0) / 2.0), vec2(tabs_width, tab_height + 8.0));
        ui.painter().rect_filled(pill, CornerRadius::same(14), alpha(palette.text, 0.07));
        let mut x = pill.left() + 4.0;
        for (tab, galley) in galleys {
            let button = Rect::from_min_size(pos2(x, pill.top() + 4.0), vec2(galley.size().x + 28.0, tab_height));
            x = button.right() + 4.0;
            let response = ui.interact(button, id.with(("tab", tab as u8)), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
            let active = tab == self.tab;
            if active {
                ui.painter().rect_filled(button, CornerRadius::same(10), palette.accent);
            }
            let color = if active {
                palette.on_accent
            } else if response.hovered() {
                palette.text
            } else {
                palette.muted()
            };
            ui.painter().galley(button.center() - galley.size() / 2.0, galley, color);
            if response.clicked() {
                self.tab = tab;
            }
        }
        let mut right = pill.left() - 14.0;
        if !self.query.is_empty() {
            let clear = Rect::from_min_max(pos2(right - 20.0, rect.top()), pos2(right, rect.bottom()));
            let response = ui.interact(clear, id.with("clear"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
            let color = if response.hovered() { palette.text } else { palette.muted() };
            let galley = widgets::galley(ui, "×", theme::mono(26.0, 400), color, 0.0);
            ui.painter().galley(clear.center() - galley.size() / 2.0, galley, color);
            if response.clicked() {
                self.query.clear();
            }
            right = clear.left() - 14.0;
        }
        let input_left = rect.left() + 22.0 + 22.0 + 14.0;
        let input = Rect::from_min_max(pos2(input_left, rect.top() + 8.0), pos2(right, rect.bottom() - 8.0));
        let mut child = ui.new_child(egui::UiBuilder::new().max_rect(input).layout(egui::Layout::left_to_right(egui::Align::Center)));
        let font = theme::mono(20.0, 400);
        let hint = egui::RichText::new(t("артист, альбом или трек")).font(font.clone()).color(palette.faint());
        let edit = child.add_sized(
            input.size(),
            egui::TextEdit::singleline(&mut self.query).id(id).hint_text(hint).font(font).text_color(palette.text).frame(egui::Frame::NONE).margin(egui::Margin::ZERO).align(egui::Align2::LEFT_CENTER),
        );
        if click.clicked() || self.focus {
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
            self.start_soulseek(ui.ctx(), view);
        }
    }

    fn footer(&mut self, ui: &mut Ui, view: &mut View) {
        let width = ui.available_width();
        let palette = view.palette;
        let font = theme::mono(15.0, 400);
        let bold = theme::mono(15.0, 700);
        let mut job = LayoutJob::default();
        if let Some(stats) = view.library.stats.get() {
            let size = format!("{:.1}", stats.size / 1024f64.powi(3));
            let parts: [(String, String); 5] = [
                (stats.artists.to_string(), format!(" {} · ", tn("артистов", stats.artists as u64))),
                (stats.albums.to_string(), format!(" {} · ", tn("альбомов", stats.albums as u64))),
                (stats.tracks.to_string(), format!(" {} · ", tn("треков", stats.tracks as u64))),
                (format_long_duration(stats.duration), " · ".to_string()),
                (size, format!(" {}", t("ГБ"))),
            ];
            for (number, text) in parts {
                job.append(&number, 0.0, TextFormat { font_id: bold.clone(), color: palette.accent, extra_letter_spacing: 0.15, ..Default::default() });
                job.append(&text, 0.0, TextFormat { font_id: font.clone(), color: palette.muted(), extra_letter_spacing: 0.15, ..Default::default() });
            }
        }
        let (rect, _) = ui.allocate_exact_size(vec2(width, 36.0), Sense::hover());
        if !job.sections.is_empty() {
            let galley = ui.painter().layout_job(job);
            ui.painter().galley(pos2(rect.left(), rect.center().y - galley.size().y / 2.0), galley, palette.muted());
        }
        let loading = self.random.as_ref().is_some_and(|fetch| fetch.is_loading());
        let label = widgets::galley(ui, t("микс"), theme::mono(14.0, 600), palette.accent, 0.0);
        let button_size = vec2(14.0 + 18.0 + 8.0 + label.size().x + 14.0, label.size().y + 16.0 + 2.0);
        let button = Rect::from_min_size(pos2(rect.right() - button_size.x, rect.center().y - button_size.y / 2.0), button_size);
        let response = ui.interact(button, ui.scope_id().with("home-random"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
        let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), response.hovered(), 0.15);
        let fill = alpha(palette.accent, hover);
        let color = mix_colors(palette.on_accent, palette.accent, hover);
        ui.painter().rect(button, CornerRadius::same(255), fill, Stroke::new(1.0, palette.accent_line()), StrokeKind::Inside);
        widgets::paint_icon(ui, view, "dice", pos2(button.left() + 14.0 + 9.0, button.center().y), 18.0, color);
        ui.painter().galley(pos2(button.left() + 14.0 + 18.0 + 8.0, button.center().y - label.size().y / 2.0), label, color);
        if response.clicked() && !loading {
            let api = view.api.clone();
            self.random = Some(Fetch::spawn(ui.ctx(), move || api.get("/api/tracks/random?limit=100")));
        }
        if let Some(tracks) = self.random.as_ref().and_then(|fetch| fetch.get()) {
            view.actions.push(Action::Play(tracks, 0));
            self.random = None;
        }
    }

    fn recommend(&mut self, albums: &[Album], history: &[i64]) {
        let mut rng = rand::rng();
        let mut used = std::collections::HashSet::new();
        let mut result = Vec::new();
        let played: Vec<&Album> = history.iter().filter_map(|id| albums.iter().find(|album| album.id == *id)).collect();
        for album in &played {
            if used.insert(album.id) {
                result.push(((*album).clone(), Reason::Played));
            }
        }
        let artists: std::collections::HashSet<i64> = played.iter().map(|album| album.artist_id).collect();
        let mut related: Vec<&Album> = albums.iter().filter(|album| artists.contains(&album.artist_id)).collect();
        related.shuffle(&mut rng);
        for album in related {
            if used.insert(album.id) {
                result.push((album.clone(), Reason::Related));
            }
        }
        let mut rest: Vec<&Album> = albums.iter().collect();
        rest.shuffle(&mut rng);
        for album in rest {
            if used.insert(album.id) {
                result.push((album.clone(), Reason::Random));
            }
        }
        self.picks = result;
    }

    fn wall(&mut self, ui: &mut Ui, view: &mut View, albums: Option<Vec<Album>>) {
        let Some(albums) = albums else {
            if let Some(error) = view.library.albums.error() {
                widgets::error(ui, view, &error);
            }
            return;
        };
        if albums.is_empty() {
            widgets::muted(ui, view, t("Библиотека пустая. Проверь папку с музыкой в настройках."));
            return;
        }
        if self.picks.is_empty() {
            self.recommend(&albums, view.history);
        }
        let width = ui.available_width();
        let height = (ui.available_height() - BOTTOM_SPACE).max(0.0);
        let columns = (((width + GAP) / (TARGET_TILE + GAP)).round() as usize).max(3);
        let cell = (width - GAP * (columns as f32 - 1.0)) / columns as f32;
        let rows = (((height + GAP) / (cell + GAP)).round() as usize).max(2);
        let row_height = (height - GAP * (rows as f32 - 1.0)) / rows as f32;
        let (area, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
        let placements = pack(columns, rows, self.seed);
        let picks = self.picks.clone();
        for (placement, (album, reason)) in placements.iter().zip(picks.iter()) {
            let rect = Rect::from_min_size(
                pos2(area.left() + placement.column as f32 * (cell + GAP), area.top() + placement.row as f32 * (row_height + GAP)),
                vec2(cell * placement.width as f32 + GAP * (placement.width as f32 - 1.0), row_height * placement.height as f32 + GAP * (placement.height as f32 - 1.0)),
            );
            tile(ui, view, rect, placement, album, *reason);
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
        let current = self.soulseek_id.as_ref().is_some_and(|pending| pending.query == query);
        if !current {
            ui.horizontal(|ui| {
                widgets::muted(ui, view, t("Поиск по сети Soulseek занимает до минуты."));
                if widgets::Button::new(Some("search"), t("Искать в Soulseek")).accent().show(ui, view).clicked() {
                    self.start_soulseek(ui.ctx(), view);
                }
            });
            return;
        }
        let Some(pending) = &self.soulseek_id else {
            return;
        };
        if let Some(error) = pending.fetch.error() {
            widgets::error(ui, view, &error);
            return;
        }
        let Some(id) = pending.fetch.get() else {
            widgets::loading(ui, view, t("Запускаю поиск…"));
            return;
        };
        let complete = self.soulseek.as_ref().and_then(|fetch| fetch.get()).is_some_and(|search| search.complete);
        let idle = self.soulseek.as_ref().is_none_or(|fetch| !fetch.is_busy());
        if !complete && idle && (self.soulseek.is_none() || self.soulseek_polled.elapsed() > Duration::from_millis(1500)) {
            let api = view.api.clone();
            let path = format!("/api/soulseek/search/{id}");
            self.soulseek_polled = Instant::now();
            match &self.soulseek {
                Some(fetch) => fetch.reload(ui.ctx(), move || api.get(&path)),
                None => self.soulseek = Some(Fetch::spawn(ui.ctx(), move || api.get(&path))),
            }
        }
        if !complete {
            ui.ctx().request_repaint_after(Duration::from_millis(500));
        }
        let Some(search) = self.soulseek.as_ref().and_then(|fetch| fetch.get()) else {
            widgets::loading(ui, view, t("Ищу…"));
            return;
        };
        let state = if search.complete { t("поиск завершён") } else { t("идёт поиск") };
        widgets::small(ui, view, &tf("{} · ответов: {} · вариантов: {}", &[&state, &search.response_count, &search.results.len()]));
        ui.add_space(8.0);
        let mut expanded = self.soulseek_expanded.clone();
        for candidate in search.results.iter().take(150) {
            let key = format!("{}|{}", candidate.username, candidate.directory);
            let open = expanded.as_deref() == Some(key.as_str());
            egui::Frame::new()
                .fill(view.palette.elevated())
                .stroke(Stroke::new(1.0, view.palette.border()))
                .corner_radius(CornerRadius::same(12))
                .inner_margin(egui::Margin::symmetric(16, 12))
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.horizontal(|ui| {
                        let details = ui.vertical(|ui| {
                            ui.set_width((ui.available_width() - 170.0).max(200.0));
                            widgets::label(ui, &candidate.name, theme::mono(15.0, 600), view.palette.text);
                            ui.horizontal_wrapped(|ui| {
                                widgets::tag(ui, view, &candidate.format, TagKind::Normal);
                                if let Some(depth) = candidate.bit_depth.filter(|depth| *depth > 16) {
                                    widgets::tag(ui, view, &format!("{depth} bit"), TagKind::Accent);
                                }
                                if let Some(bitrate) = candidate.bitrate {
                                    widgets::tag(ui, view, &format!("{bitrate} kbps"), TagKind::Dim);
                                }
                                widgets::small(
                                    ui,
                                    view,
                                    &format!(
                                        "{} · {} · {} · {}{}",
                                        candidate.username,
                                        tf("{} тр.", &[&candidate.track_count]),
                                        format_bytes(Some(candidate.size)),
                                        if candidate.free_slot { t("свободный слот") } else { t("очередь") },
                                        if candidate.in_library { format!(" · {}", t("уже в библиотеке")) } else { String::new() }
                                    ),
                                );
                            });
                            if !candidate.parent.is_empty() {
                                widgets::label(ui, &candidate.parent, theme::mono(13.0, 400), view.palette.faint());
                            }
                        });
                        let toggle = ui
                            .interact(details.response.rect, ui.scope_id().with(("soulseek-candidate", &key)), Sense::click())
                            .on_hover_cursor(CursorIcon::PointingHand);
                        if toggle.clicked() {
                            expanded = if open { None } else { Some(key.clone()) };
                        }
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if widgets::Button::new(Some("download"), t("Скачать")).accent().enabled(!candidate.in_library).show(ui, view).clicked() {
                                let body = json!({"username": candidate.username, "directory": candidate.directory, "title": candidate.name});
                                view.actions.push(Action::Background(Box::new(move |api: &Api| {
                                    let _: serde_json::Value = api.post("/api/soulseek/download", Some(body))?;
                                    Ok(t("Загрузка из Soulseek добавлена").into())
                                })));
                            }
                        });
                    });
                    if open {
                        ui.add_space(10.0);
                        soulseek_tracks(ui, view, candidate);
                    }
                });
            ui.add_space(4.0);
        }
        self.soulseek_expanded = expanded;
    }
}

fn soulseek_tracks(ui: &mut Ui, view: &View, candidate: &SoulseekCandidate) {
    let columns = if ui.available_width() > 700.0 { 2 } else { 1 };
    let rows = candidate.tracks.len().div_ceil(columns);
    let font = theme::mono(14.0, 400);
    ui.columns(columns, |cells| {
        for (column, cell) in cells.iter_mut().enumerate() {
            for (index, track) in candidate.tracks.iter().enumerate().skip(column * rows).take(rows) {
                widgets::label(cell, &format!("{:>2}. {track}", index + 1), font.clone(), view.palette.muted());
            }
        }
    });
    let hidden = candidate.track_count - candidate.tracks.len() as i64;
    if hidden > 0 {
        widgets::label(ui, &tf("… и ещё {}", &[&hidden]), font, view.palette.faint());
    }
}

fn tile(ui: &mut Ui, view: &mut View, rect: Rect, placement: &Placement, album: &Album, reason: Reason) {
    let response = ui.interact(rect, ui.scope_id().with(("tile", album.id)), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
    if !ui.is_rect_visible(rect) {
        return;
    }
    let kind = placement.kind();
    let palette = view.palette;
    let pop = widgets::progress(view, view.opened, placement.delay, 0.5);
    if pop <= 0.0 {
        return;
    }
    let pop_scale = 0.82 + 0.18 * bezier(SPRING, pop);
    let fade = pop.min(1.0);
    let rect = Rect::from_center_size(rect.center(), rect.size() * pop_scale);
    let hovered = response.hovered();
    let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.35);
    widgets::shadow(ui, rect, 12.0, 10.0, 30.0, Color32::from_black_alpha((0.35 * 255.0 * fade) as u8));
    ui.painter().rect_filled(rect, CornerRadius::same(12), alpha(alpha(palette.surface0, 0.85), fade));
    let art = match kind {
        TileKind::Wide => Rect::from_min_size(rect.min, Vec2::splat(rect.height())),
        TileKind::Tall => Rect::from_min_size(rect.min, Vec2::splat(rect.width())),
        _ => rect,
    };
    let art_radius = 12.0;
    let zoom = 1.0 + 0.05 * bezier(EASE_OUT, hover);
    let cover = album.cover();
    let clip = ui.painter().with_clip_rect(art.intersect(ui.clip_rect()));
    let mut child = ui.new_child(egui::UiBuilder::new().max_rect(art));
    child.set_clip_rect(clip.clip_rect());
    let art_rect = match kind {
        TileKind::Wide => Rect::from_min_max(art.min, pos2(art.right() + art_radius, art.bottom())),
        TileKind::Tall => Rect::from_min_max(art.min, pos2(art.right(), art.bottom() + art_radius)),
        _ => art,
    };
    widgets::paint_cover_zoom(&child, view, cover.as_deref(), art_rect, art_radius, &album.title, zoom, fade);
    if let Some(url) = &cover
        && view.stylized
        && fade >= 1.0
    {
        let hidden = ui.ctx().animate_bool_with_time(response.id.with("mini"), hovered, 0.28);
        widgets::paint_mini(&child, view, url, art_rect, art_radius, hidden, None);
    }
    if matches!(kind, TileKind::Big | TileKind::Small) {
        let mut mesh = egui::Mesh::default();
        let stops = [(1.0f32, 0.82f32), (0.62, 0.25), (0.40, 0.0)];
        for (fraction, opacity) in stops {
            let y = rect.top() + rect.height() * fraction;
            let color = Color32::from_black_alpha((opacity * 255.0 * fade) as u8);
            mesh.colored_vertex(pos2(rect.left(), y), color);
            mesh.colored_vertex(pos2(rect.right(), y), color);
        }
        for step in 0..2u32 {
            let i = step * 2;
            mesh.add_triangle(i, i + 1, i + 3);
            mesh.add_triangle(i, i + 3, i + 2);
        }
        ui.painter().with_clip_rect(rect.shrink(0.5).intersect(ui.clip_rect())).add(egui::Shape::mesh(mesh));
    }
    let outline_base = if matches!(kind, TileKind::Wide | TileKind::Tall) { alpha(palette.text, 0.10) } else { alpha(palette.text, 0.08) };
    ui.painter().rect_stroke(rect, CornerRadius::same(12), Stroke::new(1.0, alpha(mix_colors(palette.accent, outline_base, hover), fade)), StrokeKind::Inside);

    if reason != Reason::Random {
        let label = if reason == Reason::Played { t("СЛУШАЛ") } else { t("ПОХОЖЕЕ") };
        let (offset, size) = if kind == TileKind::Big { (16.0, 12.0) } else { (10.0, 11.0) };
        let galley = widgets::galley(ui, label, theme::mono(size, 700), palette.on_accent, 0.06);
        let badge = Rect::from_min_size(rect.min + Vec2::splat(offset), galley.size() + vec2(16.0, 6.0));
        ui.painter().rect_filled(badge, CornerRadius::same(6), alpha(palette.accent, fade));
        ui.painter().galley(badge.min + vec2(8.0, 3.0), galley, alpha(palette.on_accent, fade));
    }

    let meta = {
        let mut parts = Vec::new();
        if let Some(year) = album.year {
            parts.push(year.to_string());
        }
        parts.push(tf("{} тр.", &[&album.track_count]));
        parts.push(format_long_duration(album.duration));
        parts.join(" · ")
    };
    let white = |amount: f32| Color32::from_white_alpha((amount * 255.0 * fade) as u8);
    let (play_size, play_offset, icon_size, always) = match kind {
        TileKind::Big => (56.0, 18.0, 26.0, true),
        TileKind::Small => (40.0, 10.0, 18.0, false),
        _ => (40.0, 10.0, 18.0, true),
    };
    match kind {
        TileKind::Small | TileKind::Big => {
            let big = kind == TileKind::Big;
            let (left, right, bottom) = if big { (20.0, 84.0, 18.0) } else { (12.0, 56.0, 10.0) };
            let width = rect.width() - left - right;
            let mut lines = Vec::new();
            if big {
                let size = (view.viewport.width() * 0.02).clamp(20.0, 34.0);
                lines.push((widgets::wrapped_lines(ui, &album.title.to_uppercase(), theme::display(size, 800), white(1.0), width, 2, 0.0, size * 1.05), 0.0));
                lines.push((widgets::elided(ui, &album.artist, theme::mono(14.0, 400), white(0.72), width), 2.0));
                lines.push((widgets::elided(ui, &meta, theme::mono(13.0, 400), white(0.6), width), 6.0));
            } else {
                lines.push((widgets::elided(ui, &album.title, theme::mono(13.0, 700), white(1.0), width), 0.0));
                lines.push((widgets::elided(ui, &album.artist, theme::mono(11.0, 400), white(0.72), width), 2.0));
            }
            let total: f32 = lines.iter().map(|(galley, gap)| galley.size().y + gap).sum();
            let mut y = rect.bottom() - bottom - total;
            for (galley, gap) in lines {
                y += gap;
                let height = galley.size().y;
                ui.painter().galley(pos2(rect.left() + left, y), galley, Color32::WHITE);
                y += height;
            }
        }
        TileKind::Wide | TileKind::Tall => {
            let info = if kind == TileKind::Wide {
                Rect::from_min_max(pos2(art.right() + 16.0, rect.top() + 14.0), pos2(rect.right() - 56.0, rect.bottom() - 14.0))
            } else {
                Rect::from_min_max(pos2(rect.left() + 16.0, art.bottom() + 14.0), pos2(rect.right() - 14.0, rect.bottom() - 14.0))
            };
            let width = info.width().max(10.0);
            let title = widgets::wrapped_lines(ui, &album.title.to_uppercase(), theme::display(17.0, 800), alpha(palette.text, fade), width, 3, 0.0, 17.0 * 1.1);
            let artist = widgets::elided(ui, &album.artist, theme::mono(12.0, 400), alpha(palette.accent, fade), width);
            let meta = widgets::elided(ui, &meta, theme::mono(11.0, 400), alpha(palette.muted(), fade), width);
            let total = title.size().y + 2.0 + 6.0 + artist.size().y + 2.0 + 4.0 + meta.size().y;
            let mut y = if kind == TileKind::Wide { info.center().y - total / 2.0 } else { info.top() };
            let title_height = title.size().y;
            ui.painter().galley(pos2(info.left(), y), title, palette.text);
            y += title_height + 8.0;
            let artist_height = artist.size().y;
            ui.painter().galley(pos2(info.left(), y), artist, palette.accent);
            y += artist_height + 6.0;
            ui.painter().galley(pos2(info.left(), y), meta, palette.muted());
        }
    }
    let appear = if always { 1.0 } else { ui.ctx().animate_bool_with_time(response.id.with("play"), hovered, 0.25) };
    let mut play_clicked = false;
    if appear > 0.0 {
        let center = pos2(rect.right() - play_offset - play_size / 2.0, rect.bottom() - play_offset - play_size / 2.0);
        let button = Rect::from_center_size(center, Vec2::splat(play_size * (0.85 + 0.15 * appear)));
        let play = ui.interact(button, response.id.with("play-button"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand);
        ui.painter().circle_filled(center, button.width() / 2.0, alpha(palette.accent, appear * fade));
        widgets::paint_icon(ui, view, "play", center, icon_size, alpha(palette.on_accent, appear * fade));
        if play.clicked() {
            play_clicked = true;
            match &album.origin {
                Some(origin) => view.actions.push(Action::PlayPeerAlbum(origin.clone(), album.id, false)),
                None => view.actions.push(Action::PlayAlbum(album.id, false)),
            }
        }
    }
    if response.clicked() && !play_clicked {
        match &album.origin {
            Some(origin) => view.actions.push(Action::Open(Route::PeerAlbum(origin.clone(), album.id))),
            None => view.actions.push(Action::Open(Route::Album(album.id))),
        }
    }
    widgets::album_menu(&response, view, album);
}

fn library_results(ui: &mut Ui, view: &mut View, fetch: &Fetch<SearchResult>, query: &str) -> bool {
    let Some(result) = fetch.get() else {
        if let Some(error) = fetch.error() {
            widgets::error(ui, view, &error);
        }
        return false;
    };
    if result.artists.is_empty() && result.albums.is_empty() && result.tracks.is_empty() {
        widgets::muted(ui, view, t("В библиотеке ничего нет — можно поискать в YouTube Music или скачать ниже."));
    }
    if !result.artists.is_empty() {
        widgets::h2(ui, view, t("Артисты"));
        egui::ScrollArea::horizontal().id_salt("artist-shelf").show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 20.0;
                for artist in &result.artists {
                    let url = widgets::artist_url(view, artist);
                    let badge = artist.origin.as_ref().map(|origin| origin.peer_name.clone());
                    let card = widgets::album_card(
                        ui,
                        view,
                        url.as_deref(),
                        &artist.name,
                        184.0,
                        widgets::CardOptions { artist: true, subtitle: String::new(), badge, stylized: false, remap: None, play: false, pop: None },
                    );
                    if card.open && artist.origin.is_none() {
                        view.actions.push(Action::Open(Route::Artist(artist.id)));
                    }
                }
            });
            ui.add_space(14.0);
        });
    }
    if !result.tracks.is_empty() {
        widgets::h2(ui, view, t("Треки"));
        widgets::track_list(ui, view, &result.tracks, TrackColumns { cover: true, album: true, header: false, origin: true });
    }
    if !result.albums.is_empty() {
        widgets::h2(ui, view, t("Альбомы"));
        widgets::album_grid(ui, view, &result.albums, widgets::GridOptions { show_artist: true, stylized: true, pop: false, remap: None });
    }
    let mut switch = false;
    if query.chars().count() >= 3 {
        ui.add_space(24.0 - ui.spacing().item_spacing.y);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            widgets::small(ui, view, t("Нет нужного? "));
            if widgets::link(ui, t("Поищи в YouTube Music"), theme::mono(14.0, 400), view.palette.accent, view.palette.accent).clicked() {
                switch = true;
            }
            widgets::small(ui, view, t(" — там вся дискография артистов."));
        });
    }
    switch
}
