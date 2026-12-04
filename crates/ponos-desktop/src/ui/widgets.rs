use std::sync::Arc;

use egui::text::{LayoutJob, TextWrapping};
use egui::{Align2, Color32, CornerRadius, FontFamily, FontId, Galley, Rect, Response, RichText, Sense, Stroke, Ui, Vec2, pos2, vec2};
use egui_phosphor::regular as icons;

use super::{Action, Route, View};
use crate::api::{Album, Artist, Track, format_duration};
use crate::theme::{self, ICONS};

pub fn glyph(text: &str, size: f32) -> RichText {
    RichText::new(text).size(size)
}

pub fn elided(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32) -> Arc<Galley> {
    let mut job = LayoutJob::simple_singleline(text.to_string(), font, color);
    job.wrap = TextWrapping { max_width: width.max(1.0), max_rows: 1, break_anywhere: true, overflow_character: Some('…') };
    ui.painter().layout_job(job)
}

pub fn wrapped(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32, rows: usize) -> Arc<Galley> {
    let mut job = LayoutJob::simple(text.to_string(), font, color, width.max(1.0));
    job.wrap.max_rows = rows;
    job.wrap.overflow_character = Some('…');
    ui.painter().layout_job(job)
}

pub fn icon_button(ui: &mut Ui, view: &View, icon: &str, size: f32, active: bool) -> Response {
    let side = size + 14.0;
    let (rect, response) = ui.allocate_exact_size(vec2(side, side), Sense::click());
    if ui.is_rect_visible(rect) {
        if response.hovered() {
            ui.painter().circle_filled(rect.center(), side / 2.0, view.palette.surface0);
        }
        let color = if active {
            view.palette.accent
        } else if response.hovered() {
            view.palette.text
        } else {
            view.palette.subtext0
        };
        ui.painter().text(rect.center(), Align2::CENTER_CENTER, icon, FontId::proportional(size), color);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn pill(ui: &mut Ui, view: &View, icon: &str, label: &str, primary: bool) -> Response {
    let font = FontId::proportional(13.5);
    let text = if icon.is_empty() {
        label.to_string()
    } else if label.is_empty() {
        icon.to_string()
    } else {
        format!("{icon}  {label}")
    };
    let color = if primary { view.palette.on_accent } else { view.palette.text };
    let galley = ui.painter().layout_no_wrap(text, font, color);
    let size = vec2(galley.size().x + 28.0, 36.0);
    let (rect, response) = ui.allocate_exact_size(size, Sense::click());
    if ui.is_rect_visible(rect) {
        let fill = match (primary, response.hovered()) {
            (true, false) => view.palette.accent,
            (true, true) => theme::mix_colors(view.palette.accent, view.palette.text, 0.85),
            (false, false) => view.palette.surface0,
            (false, true) => view.palette.surface1,
        };
        ui.painter().rect_filled(rect, CornerRadius::same(18), fill);
        ui.painter().galley(rect.center() - galley.size() / 2.0, galley, color);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn chip(ui: &mut Ui, view: &View, label: &str, selected: bool) -> Response {
    let font = FontId::proportional(12.5);
    let color = if selected { view.palette.on_accent } else { view.palette.subtext1 };
    let galley = ui.painter().layout_no_wrap(label.to_string(), font, color);
    let (rect, response) = ui.allocate_exact_size(vec2(galley.size().x + 22.0, 28.0), Sense::click());
    if ui.is_rect_visible(rect) {
        let fill = if selected {
            view.palette.accent
        } else if response.hovered() {
            view.palette.surface1
        } else {
            view.palette.surface0
        };
        ui.painter().rect_filled(rect, CornerRadius::same(14), fill);
        ui.painter().galley(rect.center() - galley.size() / 2.0, galley, color);
    }
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn heading(ui: &mut Ui, text: &str) {
    ui.add_space(14.0);
    ui.label(RichText::new(text).font(theme::display(17.0)));
    ui.add_space(8.0);
}

pub fn title(ui: &mut Ui, text: &str) {
    ui.label(RichText::new(text).font(theme::display(30.0)));
}

pub fn muted(view: &View, text: impl Into<String>) -> RichText {
    RichText::new(text.into()).color(view.palette.subtext0)
}

fn center_crop(texture_size: Vec2, target: Vec2) -> Rect {
    let texture_aspect = texture_size.x / texture_size.y.max(1.0);
    let target_aspect = target.x / target.y.max(1.0);
    if texture_aspect > target_aspect {
        let width = target_aspect / texture_aspect;
        return Rect::from_min_max(pos2((1.0 - width) / 2.0, 0.0), pos2((1.0 + width) / 2.0, 1.0));
    }
    let height = texture_aspect / target_aspect;
    Rect::from_min_max(pos2(0.0, (1.0 - height) / 2.0), pos2(1.0, (1.0 + height) / 2.0))
}

pub fn paint_cover(ui: &Ui, view: &mut View, url: Option<&str>, rect: Rect, radius: f32, placeholder: &str) {
    let texture = url.and_then(|url| view.images.texture(url));
    match texture {
        Some(texture) => {
            let uv = center_crop(texture.resolution_vec2(), rect.size());
            egui::Image::new(&texture).uv(uv).corner_radius(CornerRadius::same(radius.min(255.0) as u8)).paint_at(ui, rect);
        }
        None => {
            let fill = theme::mix_colors(view.palette.surface1, view.palette.surface0, 0.5);
            ui.painter().rect_filled(rect, CornerRadius::same(radius.min(255.0) as u8), fill);
            let size = (rect.width() * 0.32).clamp(10.0, 72.0);
            ui.painter().text(rect.center(), Align2::CENTER_CENTER, placeholder, FontId::proportional(size), view.palette.overlay0);
        }
    }
}

pub fn cover(ui: &mut Ui, view: &mut View, url: Option<&str>, side: f32, radius: f32) -> Response {
    let (rect, response) = ui.allocate_exact_size(Vec2::splat(side), Sense::click());
    if ui.is_rect_visible(rect) {
        paint_cover(ui, view, url, rect, radius, icons::VINYL_RECORD);
    }
    response
}

pub struct CardResponse {
    pub open: bool,
    pub play: bool,
    pub response: Response,
}

pub fn card(ui: &mut Ui, view: &mut View, url: Option<&str>, title: &str, subtitle: &str, width: f32, round: bool) -> CardResponse {
    let height = width + 46.0;
    let (rect, response) = ui.allocate_exact_size(vec2(width, height), Sense::click());
    let mut play = false;
    if ui.is_rect_visible(rect) {
        let image = Rect::from_min_size(rect.min, Vec2::splat(width));
        let radius = if round { width / 2.0 } else { 10.0 };
        paint_cover(ui, view, url, image, radius, if round { icons::USER } else { icons::VINYL_RECORD });
        if response.hovered() {
            ui.painter().rect_filled(image, CornerRadius::same(radius.min(255.0) as u8), Color32::from_black_alpha(40));
            if !round {
                let center = image.right_bottom() - vec2(28.0, 28.0);
                let button = Rect::from_center_size(center, Vec2::splat(40.0));
                let hovered = ui.rect_contains_pointer(button);
                let fill = if hovered { theme::mix_colors(view.palette.accent, view.palette.text, 0.85) } else { view.palette.accent };
                ui.painter().circle_filled(center, 20.0, fill);
                ui.painter().text(
                    center + vec2(1.0, 0.0),
                    Align2::CENTER_CENTER,
                    egui_phosphor::fill::PLAY,
                    FontId::new(18.0, FontFamily::Name(ICONS.into())),
                    view.palette.on_accent,
                );
                play = hovered && response.clicked();
            }
        }
        let text_x = if round { rect.center().x } else { rect.left() };
        let align = if round { Align2::CENTER_TOP } else { Align2::LEFT_TOP };
        let name = elided(ui, title, FontId::proportional(13.5), view.palette.text, width);
        let name_pos = align
            .align_size_within_rect(
                name.size(),
                Rect::from_min_size(pos2(text_x - if round { width / 2.0 } else { 0.0 }, image.bottom() + 8.0), vec2(width, 18.0)),
            )
            .min;
        ui.painter().galley(name_pos, name, view.palette.text);
        if !subtitle.is_empty() {
            let sub = elided(ui, subtitle, FontId::proportional(12.0), view.palette.subtext0, width);
            let sub_pos = align
                .align_size_within_rect(
                    sub.size(),
                    Rect::from_min_size(pos2(text_x - if round { width / 2.0 } else { 0.0 }, image.bottom() + 27.0), vec2(width, 16.0)),
                )
                .min;
            ui.painter().galley(sub_pos, sub, view.palette.subtext0);
        }
    }
    let response = response.on_hover_cursor(egui::CursorIcon::PointingHand);
    CardResponse { open: response.clicked() && !play, play, response }
}

pub fn grid<T>(ui: &mut Ui, items: &[T], min_width: f32, extra: f32, mut draw: impl FnMut(&mut Ui, &T, f32)) {
    if items.is_empty() {
        return;
    }
    let gap = 18.0;
    let available = ui.available_width();
    let columns = ((available + gap) / (min_width + gap)).floor().max(1.0) as usize;
    let width = ((available - gap * (columns as f32 - 1.0)) / columns as f32).floor();
    for chunk in items.chunks(columns) {
        let row = Rect::from_min_size(ui.cursor().min, vec2(available, width + extra));
        if !ui.is_rect_visible(row) {
            ui.allocate_space(vec2(available, width + extra));
            ui.add_space(gap - ui.spacing().item_spacing.y);
            continue;
        }
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = gap;
            for item in chunk {
                draw(ui, item, width);
            }
        });
        ui.add_space(gap - ui.spacing().item_spacing.y);
    }
}

pub fn album_grid(ui: &mut Ui, view: &mut View, albums: &[Album], min_width: f32) {
    grid(ui, albums, min_width, 46.0, |ui, album, width| {
        let subtitle = match album.year {
            Some(year) => format!("{} · {year}", album.artist),
            None => album.artist.clone(),
        };
        let card = card(ui, view, album.cover().as_deref(), &album.title, &subtitle, width, false);
        if card.open {
            view.actions.push(Action::Open(Route::Album(album.id)));
        }
        if card.play {
            view.actions.push(Action::PlayAlbum(album.id, false));
        }
        card.response.context_menu(|ui| {
            if ui.button(format!("{}  Играть", icons::PLAY)).clicked() {
                view.actions.push(Action::PlayAlbum(album.id, false));
                ui.close();
            }
            if ui.button(format!("{}  Перемешать", icons::SHUFFLE)).clicked() {
                view.actions.push(Action::PlayAlbum(album.id, true));
                ui.close();
            }
            if ui.button(format!("{}  В очередь", icons::LIST_PLUS)).clicked() {
                view.actions.push(Action::EnqueueAlbum(album.id));
                ui.close();
            }
            if ui.button(format!("{}  Артист", icons::USER)).clicked() {
                view.actions.push(Action::Open(Route::Artist(album.artist_id)));
                ui.close();
            }
        });
    });
}

pub fn artist_grid(ui: &mut Ui, view: &mut View, artists: &[Artist], min_width: f32) {
    grid(ui, artists, min_width, 46.0, |ui, artist, width| {
        let subtitle = match artist.album_count {
            Some(count) if count > 0 => format!("{count} альб."),
            _ => String::new(),
        };
        let card = card(ui, view, artist.image().as_deref(), &artist.name, &subtitle, width, true);
        if card.open {
            view.actions.push(Action::Open(Route::Artist(artist.id)));
        }
        card.response.context_menu(|ui| {
            if ui.button(format!("{}  Играть все треки", icons::PLAY)).clicked() {
                view.actions.push(Action::PlayArtist(artist.id, false));
                ui.close();
            }
            if ui.button(format!("{}  Перемешать", icons::SHUFFLE)).clicked() {
                view.actions.push(Action::PlayArtist(artist.id, true));
                ui.close();
            }
        });
    });
}

#[derive(Clone, Copy)]
pub struct TrackColumns {
    pub cover: bool,
    pub album: bool,
    pub numbers: bool,
}

pub fn track_list(ui: &mut Ui, view: &mut View, tracks: &[Track], columns: TrackColumns) {
    let row_height = if columns.cover { 52.0 } else { 44.0 };
    let width = ui.available_width();
    for (index, track) in tracks.iter().enumerate() {
        let (rect, response) = ui.allocate_exact_size(vec2(width, row_height), Sense::click());
        if !ui.is_rect_visible(rect) {
            continue;
        }
        let current = view.current.as_deref() == Some(track.key().as_str());
        let painter = ui.painter_at(rect.expand(2.0));
        if response.hovered() || current {
            let fill = if current { view.palette.accent_soft() } else { view.palette.surface0.gamma_multiply(0.7) };
            painter.rect_filled(rect, CornerRadius::same(8), fill);
        }
        let mut x = rect.left() + 8.0;
        let number_width = 30.0;
        let number_center = pos2(x + number_width / 2.0, rect.center().y);
        if current {
            let icon = if view.playing { icons::WAVEFORM } else { icons::PAUSE };
            painter.text(number_center, Align2::CENTER_CENTER, icon, FontId::proportional(15.0), view.palette.accent);
        } else if response.hovered() {
            painter.text(number_center, Align2::CENTER_CENTER, egui_phosphor::fill::PLAY, FontId::new(14.0, FontFamily::Name(ICONS.into())), view.palette.text);
        } else {
            let number = if columns.numbers { track.track_no.map(|number| number.to_string()).unwrap_or_default() } else { (index + 1).to_string() };
            painter.text(number_center, Align2::CENTER_CENTER, number, FontId::proportional(12.5), view.palette.overlay1);
        }
        x += number_width + 6.0;
        if columns.cover {
            let image = Rect::from_min_size(pos2(x, rect.center().y - 19.0), Vec2::splat(38.0));
            paint_cover(ui, view, track.cover().as_deref(), image, 6.0, icons::MUSIC_NOTE);
            x += 38.0 + 12.0;
        }
        let duration = format_duration(track.duration);
        let duration_galley = painter.layout_no_wrap(duration, FontId::proportional(12.5), view.palette.subtext0);
        let right = rect.right() - 12.0;
        painter.galley(
            pos2(right - duration_galley.size().x, rect.center().y - duration_galley.size().y / 2.0),
            duration_galley.clone(),
            view.palette.subtext0,
        );
        let mut text_right = right - duration_galley.size().x - 16.0;
        if track.is_youtube() {
            let badge = painter.layout_no_wrap("YT".into(), FontId::new(10.0, FontFamily::Name("bold".into())), Color32::from_rgb(0xf3, 0x8b, 0xa8));
            let badge_rect = Rect::from_min_size(pos2(text_right - badge.size().x - 8.0, rect.center().y - 8.0), vec2(badge.size().x + 8.0, 16.0));
            painter.rect_stroke(badge_rect, CornerRadius::same(4), Stroke::new(1.0, Color32::from_rgb(0xf3, 0x8b, 0xa8)), egui::StrokeKind::Inside);
            painter.galley(badge_rect.center() - badge.size() / 2.0, badge, Color32::WHITE);
            text_right = badge_rect.left() - 10.0;
        }
        let available = (text_right - x).max(40.0);
        let (title_width, album_x) = if columns.album && available > 520.0 { (available * 0.58, Some(x + available * 0.62)) } else { (available, None) };
        let title_color = if current { view.palette.accent } else { view.palette.text };
        let title = elided(ui, &track.title, FontId::proportional(13.5), title_color, title_width);
        let subtitle = elided(ui, &track.artist, FontId::proportional(12.0), view.palette.subtext0, title_width);
        let top = rect.center().y - (title.size().y + subtitle.size().y + 2.0) / 2.0;
        painter.galley(pos2(x, top), title.clone(), title_color);
        painter.galley(pos2(x, top + title.size().y + 2.0), subtitle, view.palette.subtext0);
        if let Some(album_x) = album_x {
            let album = elided(ui, &track.album, FontId::proportional(12.5), view.palette.subtext0, text_right - album_x);
            painter.galley(pos2(album_x, rect.center().y - album.size().y / 2.0), album, view.palette.subtext0);
        }
        let response = response.on_hover_cursor(egui::CursorIcon::PointingHand);
        if response.clicked() {
            view.actions.push(Action::Play(tracks.to_vec(), index));
        }
        track_menu(&response, view, track);
    }
}

pub fn track_menu(response: &Response, view: &mut View, track: &Track) {
    response.context_menu(|ui| {
        if ui.button(format!("{}  Играть следующим", icons::PLAY)).clicked() {
            view.actions.push(Action::PlayNext(vec![track.clone()]));
            ui.close();
        }
        if ui.button(format!("{}  В очередь", icons::LIST_PLUS)).clicked() {
            view.actions.push(Action::Enqueue(vec![track.clone()]));
            ui.close();
        }
        if ui.button(format!("{}  Радио по треку", icons::RADIO)).clicked() {
            view.actions.push(Action::Radio(track.clone()));
            ui.close();
        }
        if track.is_youtube() {
            if ui.button(format!("{}  Скачать в библиотеку", icons::DOWNLOAD_SIMPLE)).clicked() {
                view.actions.push(Action::DownloadYoutube(track.clone()));
                ui.close();
            }
        } else {
            if track.album_id > 0 && ui.button(format!("{}  Альбом", icons::VINYL_RECORD)).clicked() {
                view.actions.push(Action::Open(Route::Album(track.album_id)));
                ui.close();
            }
            if track.album_artist_id > 0 && ui.button(format!("{}  Артист", icons::USER)).clicked() {
                view.actions.push(Action::Open(Route::Artist(track.album_artist_id)));
                ui.close();
            }
        }
        ui.separator();
        ui.label(RichText::new(track.quality()).small().color(view.palette.subtext0));
    });
}

pub fn spinner(ui: &mut Ui, view: &View) {
    ui.add_space(24.0);
    ui.horizontal(|ui| {
        ui.add(egui::Spinner::new().size(18.0).color(view.palette.subtext0));
        ui.label(muted(view, "загрузка…"));
    });
}

pub fn error(ui: &mut Ui, message: &str) {
    ui.add_space(16.0);
    ui.label(RichText::new(format!("{}  {message}", icons::WARNING)).color(Color32::from_rgb(0xf3, 0x8b, 0xa8)));
}

pub fn text_input(ui: &mut Ui, view: &View, text: &mut String, hint: &str, width: f32) -> Response {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .corner_radius(CornerRadius::same(10))
        .inner_margin(egui::Margin::symmetric(12, 3))
        .stroke(Stroke::new(1.0, view.palette.surface0))
        .show(ui, |ui| ui.add(egui::TextEdit::singleline(text).hint_text(hint).frame(egui::Frame::new()).desired_width(width).align(Align2::LEFT_CENTER)))
        .inner
}

pub fn password_input(ui: &mut Ui, view: &View, text: &mut String, hint: &str, width: f32) -> Response {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .corner_radius(CornerRadius::same(10))
        .inner_margin(egui::Margin::symmetric(12, 3))
        .stroke(Stroke::new(1.0, view.palette.surface0))
        .show(ui, |ui| {
            ui.add(egui::TextEdit::singleline(text).hint_text(hint).password(true).frame(egui::Frame::new()).desired_width(width).align(Align2::LEFT_CENTER))
        })
        .inner
}

pub fn panel(ui: &mut Ui, palette: crate::theme::Palette, add: impl FnOnce(&mut Ui)) {
    egui::Frame::new().fill(palette.elevated()).corner_radius(CornerRadius::same(12)).inner_margin(egui::Margin::same(16)).show(ui, |ui| {
        ui.set_width(ui.available_width());
        add(ui);
    });
}

pub fn progress(ui: &mut Ui, view: &View, fraction: f32, width: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(width, 6.0), Sense::hover());
    ui.painter().rect_filled(rect, CornerRadius::same(3), view.palette.surface1);
    let filled = Rect::from_min_size(rect.min, vec2(rect.width() * fraction.clamp(0.0, 1.0), rect.height()));
    ui.painter().rect_filled(filled, CornerRadius::same(3), view.palette.accent);
}
