use egui::{Color32, CornerRadius, CursorIcon, Mesh, Pos2, Rect, Sense, Ui, Vec2, pos2, vec2};

use super::glitch::GlitchText;
use super::widgets::{self, EASE_OUT, IconState, bezier};
use super::{Action, Route, View, menu};
use crate::api::{AlbumDetails, Fetch, Track};
use crate::art::{self, BANDS, LayerKind};
use crate::i18n::t;
use crate::player::Player;
use crate::theme::{self, alpha, mix_colors};
use crate::vector::text_padding;

pub const SPECTRUM_BARS: usize = 28;
const WALL_REPETITIONS: usize = 6;
const WALL_GAP: f32 = 0.95;
const BAND_BASE: f32 = 100.0;
const BAND_SIDE: f32 = 32.0;
const DOCK_BASE: f32 = 560.0;
const LAYER_SCALE: f32 = 0.035;
const DOCK_EDGE: f32 = 90.0;
const WAVE_TOP_ALPHA: f32 = 0.2;
const WAVE_BOTTOM_ALPHA: f32 = 0.02;
const WAVE_STEP: f32 = 6.0;
const WAVE_MIN: f32 = 0.004;

#[derive(Default)]
pub struct NowState {
    dock_visible: bool,
    dock_changed: f64,
    hide_at: Option<f64>,
    seek_drag: Option<f32>,
    opened: Option<f64>,
    artist: GlitchText,
    title: GlitchText,
}

impl NowState {
    pub fn reset(&mut self) {
        let artist = std::mem::take(&mut self.artist);
        let title = std::mem::take(&mut self.title);
        *self = NowState { artist, title, ..NowState::default() };
    }
}

#[derive(Default)]
pub struct MetaState {
    album: Option<(i64, Fetch<AlbumDetails>)>,
}

fn rgb(color: [u8; 3]) -> Color32 {
    Color32::from_rgb(color[0], color[1], color[2])
}

fn paint_outline(ui: &Ui, view: &mut View, text: &str, top_left: Pos2, size: f32, stroke: f32, spacing: f32, color: Color32) {
    if text.trim().is_empty() || size < 2.0 {
        return;
    }
    let Some((texture, canvas)) = view.vectors.outline_text(text, size, stroke, spacing) else {
        return;
    };
    let ppp = ui.ctx().pixels_per_point();
    let pad = text_padding(stroke * ppp) / ppp;
    let rect = Rect::from_min_size(top_left - Vec2::splat(pad), canvas);
    ui.painter().image(texture.id(), rect, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), color);
}

fn wall(ui: &Ui, view: &mut View, rect: Rect, text: &str) {
    if text.trim().is_empty() {
        return;
    }
    let size = (rect.width() * 0.135).clamp(90.0, 204.0).round();
    let row = size * WALL_GAP;
    let segment = format!("{}  ·  ", text.to_uppercase());
    let advance = view.vectors.text_advance(&segment, size, -0.02);
    if advance <= 0.0 {
        return;
    }
    let lines = (rect.height() / row).ceil() as usize + 1;
    let color = alpha(view.palette.accent, 0.10 * view.config.art_opacity.clamp(0.0, 1.0));
    for line in 0..lines {
        let y = rect.top() + line as f32 * row - (1.0 - WALL_GAP) * size / 2.0;
        let start = rect.left() - if line % 2 == 1 { 1.6 * size } else { 0.0 };
        for repeat in 0..WALL_REPETITIONS {
            let x = start + repeat as f32 * advance;
            if x > rect.right() {
                break;
            }
            if x + advance < rect.left() {
                continue;
            }
            paint_outline(ui, view, &segment, pos2(x, y), size, 1.0, -0.02, color);
        }
    }
}

fn spectrum(ui: &Ui, view: &View, rect: Rect, colors: &[[u8; 3]]) {
    let count = view.spectrum.bars.len();
    if count == 0 {
        return;
    }
    let base = view.palette.base;
    let mix = |color: Color32| mix_colors(color, base, 0.22);
    let (bottom, top) = if colors.len() > 1 {
        (mix(rgb(colors[0])), mix(rgb(colors[colors.len() - 1])))
    } else {
        (mix(view.palette.accent), mix(view.palette.accent))
    };
    let width = rect.width();
    let gap = width * 0.006;
    let pad = width * 0.003;
    let bar_width = (width - pad * 2.0 - gap * (count as f32 - 1.0)) / count as f32;
    let height = rect.height();
    let mask = |y: f32| {
        let fraction = (rect.bottom() - y) / height;
        if fraction <= 0.3 { 1.0 } else { (1.0 - (fraction - 0.3) / 0.65).clamp(0.0, 1.0) }
    };
    let mut mesh = Mesh::default();
    for (index, level) in view.spectrum.bars.iter().enumerate() {
        let scale = (level * 0.92).max(0.004);
        let bar_height = height * scale;
        let left = rect.left() + pad + index as f32 * (bar_width + gap);
        let right = left + bar_width;
        let bar_bottom = rect.bottom();
        let bar_top = bar_bottom - bar_height;
        let mut stops = vec![(bar_bottom, 0.0f32)];
        let knee = rect.bottom() - height * 0.3;
        if knee > bar_top {
            stops.push((knee, (bar_bottom - knee) / bar_height));
        }
        stops.push((bar_top, 1.0));
        let first = mesh.vertices.len() as u32;
        for (y, along) in &stops {
            let color = alpha(mix_colors(top, bottom, *along), mask(*y));
            mesh.colored_vertex(pos2(left, *y), color);
            mesh.colored_vertex(pos2(right, *y), color);
        }
        for step in 0..stops.len() as u32 - 1 {
            let i = first + step * 2;
            mesh.add_triangle(i, i + 1, i + 3);
            mesh.add_triangle(i, i + 3, i + 2);
        }
    }
    ui.painter().add(egui::Shape::mesh(mesh));
}

pub fn wave(ui: &Ui, view: &View, rect: Rect, height_share: f32) {
    let bars = &view.spectrum.bars;
    let count = bars.len();
    if count < 2 || bars.iter().all(|level| *level < WAVE_MIN) {
        return;
    }
    let level = |index: isize| bars[index.clamp(0, count as isize - 1) as usize];
    let samples = (rect.width() / WAVE_STEP).ceil().max(1.0) as usize;
    let top_color = alpha(view.palette.accent, WAVE_TOP_ALPHA);
    let bottom_color = alpha(view.palette.accent, WAVE_BOTTOM_ALPHA);
    let mut mesh = Mesh::default();
    for sample in 0..=samples {
        let along = sample as f32 / samples as f32;
        let position = along * (count - 1) as f32;
        let index = position.floor() as isize;
        let fraction = position - index as f32;
        let value = catmull_rom(level(index - 1), level(index), level(index + 1), level(index + 2), fraction).clamp(WAVE_MIN, 1.0);
        let x = rect.left() + rect.width() * along;
        let y = rect.bottom() - rect.height() * height_share * value;
        mesh.colored_vertex(pos2(x, y), top_color);
        mesh.colored_vertex(pos2(x, rect.bottom()), bottom_color);
        if sample > 0 {
            let last = (sample * 2) as u32;
            mesh.add_triangle(last - 2, last - 1, last + 1);
            mesh.add_triangle(last - 2, last + 1, last);
        }
    }
    ui.painter().add(egui::Shape::mesh(mesh));
}

fn catmull_rom(p0: f32, p1: f32, p2: f32, p3: f32, t: f32) -> f32 {
    let t2 = t * t;
    let t3 = t2 * t;
    0.5 * (2.0 * p1 + (p2 - p0) * t + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 + (3.0 * p1 - p0 - 3.0 * p2 + p3) * t3)
}

pub fn paint_layers(ui: &Ui, view: &mut View, url: &str, rect: Rect, opaque: bool, opacity: f32) -> bool {
    let base = opaque.then_some(view.palette.base);
    let Some(layers) = view.vectors.layers(url, rect.size(), view.palette.accent, base) else {
        return false;
    };
    let levels = view.spectrum.levels;
    for kind in [LayerKind::Shapes, LayerKind::Strokes] {
        for (band, layer_kind, texture) in &layers {
            if *layer_kind != kind {
                continue;
            }
            let level = levels[*band];
            let scale = 1.0 + level * LAYER_SCALE;
            let shown = Rect::from_center_size(rect.center(), rect.size() * scale);
            let layer_opacity = match (opaque, kind) {
                (true, LayerKind::Shapes) => view.config.background_opacity.clamp(0.0, 1.0),
                (true, LayerKind::Strokes) => (0.72 + level * 0.28) * art::BACKDROP_ALPHA,
                _ => 0.72 + level * 0.28,
            };
            let tint = Color32::from_white_alpha((255.0 * layer_opacity * opacity).round() as u8);
            ui.painter().image(texture.id(), shown, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), tint);
        }
    }
    true
}

fn band_tint(colors: &[[u8; 3]], band: usize) -> Option<Color32> {
    if colors.is_empty() {
        return None;
    }
    let index = ((((band as f32 + 0.5) * colors.len() as f32) / BANDS as f32).floor() as usize).min(colors.len() - 1);
    Some(rgb(colors[index]))
}

fn title_band(ui: &Ui, view: &mut View, state: &mut NowState, rect: Rect, track: &Track, colors: &[[u8; 3]]) {
    let available = rect.width() - BAND_SIDE * 2.0;
    let dock_reserve = DOCK_BASE.min(available * 0.4);
    let limit = (2.6 * BAND_BASE).min(0.16 * available).min(0.13 * rect.height()).max(2.0);
    let now = ui.input(|input| input.time);
    let artist_target = track.artist.to_uppercase();
    let title_target = track.title.to_uppercase();
    let artist = state.artist.frame(&artist_target, now);
    let title = state.title.frame(&title_target, now);
    if state.artist.running(now) || state.title.running(now) {
        ui.ctx().request_repaint();
    }
    let artist_width = view.vectors.text_width(&artist_target, BAND_BASE, -0.03);
    let title_width = view.vectors.text_width(&title_target, BAND_BASE, -0.03);
    let artist_size = limit.min(BAND_BASE * (available - dock_reserve / 2.0) / artist_width.max(1.0)).round().max(2.0);
    let title_size = limit.min(BAND_BASE * (available - dock_reserve) / title_width.max(1.0)).round().max(2.0);
    let artist_shown = view.vectors.text_width(&artist, artist_size, -0.03);
    let title_shown = view.vectors.text_width(&title, title_size, -0.03);
    let artist_at = pos2(rect.left() + BAND_SIDE, rect.top() + 14.0);
    let title_at = pos2(rect.right() - BAND_SIDE - title_shown, rect.bottom() - 28.0 - title_size);
    let _ = artist_shown;
    for band in 0..BANDS {
        let Some(tint) = band_tint(colors, band) else {
            break;
        };
        let offset = view.spectrum.levels[band] * (6.0 + band as f32 * 4.0);
        let color = alpha(tint, 0.4);
        paint_outline(ui, view, &artist, artist_at - Vec2::splat(offset), artist_size, 1.0, -0.03, color);
        paint_outline(ui, view, &title, title_at + Vec2::splat(offset), title_size, 1.0, -0.03, color);
    }
    let color = alpha(view.palette.accent, 0.35);
    paint_outline(ui, view, &artist, artist_at, artist_size, 1.5, -0.03, color);
    paint_outline(ui, view, &title, title_at, title_size, 1.5, -0.03, color);
}

/// Экран «Сейчас играет». `progress` — положение анимации открытия (0…1): фон проявляется и
/// приподнимается, обложка перелетает из мини-плеера (`origin`) в центр, элементы управления появляются последними.
#[allow(clippy::too_many_arguments)]
pub fn show(ctx: &egui::Context, view: &mut View, state: &mut NowState, track: &Track, player: &Player, open: bool, progress: f32, origin: Option<Rect>) {
    let screen = ctx.content_rect();
    let progress = progress.clamp(0.0, 1.0);
    let backdrop = bezier(EASE_OUT, progress / 0.75);
    let chrome = bezier(EASE_OUT, (progress - 0.4) / 0.6);
    let lift = 48.0 * (1.0 - backdrop);
    if progress < 1.0 {
        view.repaint.set(true);
    }
    let opened = *state.opened.get_or_insert(view.time);
    egui::Area::new(egui::Id::unique("now-playing")).order(egui::Order::Middle).fixed_pos(screen.min).interactable(open).show(ctx, |ui| {
        let rect = screen;
        let (_, _) = ui.allocate_exact_size(screen.size(), Sense::click());
        ui.set_clip_rect(screen);
        let cover_url = track.cover();
        let lines = cover_url.as_deref().and_then(|url| view.vectors.lines(url));
        let colors: Vec<[u8; 3]> = lines.as_ref().map(|lines| lines.colors.clone()).unwrap_or_default();
        ui.scope(|ui| {
            ui.set_opacity(backdrop);
            let layer = rect.translate(vec2(0.0, lift));
            ui.painter().rect_filled(rect, CornerRadius::ZERO, alpha(view.palette.base, view.config.background_opacity.clamp(0.0, 1.0)));
            wall(ui, view, layer, &track.album);
            spectrum(ui, view, layer, &colors);
            if let Some(url) = &cover_url {
                paint_layers(ui, view, url, layer, true, view.config.art_opacity.clamp(0.0, 1.0));
            }
        });
        let side = (rect.height() * 0.68).min(rect.width() * 0.44).min(760.0);
        ui.scope(|ui| {
            ui.set_opacity(chrome);
            title_band(ui, view, state, rect.translate(vec2(0.0, 24.0 * (1.0 - chrome))), track, &colors);
        });
        ui.set_opacity(chrome);

        let horizontal = (rect.width() * 0.03).clamp(16.0, 40.0);
        let down = Rect::from_min_size(pos2(rect.left() + horizontal, rect.top() + 16.0), Vec2::splat(36.0));
        let header_color = alpha(view.palette.text, 0.4);
        let down_response = ui.interact(down, ui.scope_id().with("np-down"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Свернуть (Esc)"));
        widgets::paint_icon_button(ui, view, &down_response, down, "down", 26.0, IconState { color: Some(header_color), ..Default::default() });
        if down_response.clicked() {
            view.actions.push(Action::CloseNowPlaying);
        }
        let queue = Rect::from_min_size(pos2(rect.right() - horizontal - 36.0, rect.top() + 16.0), Vec2::splat(36.0));
        let queue_response = ui.interact(queue, ui.scope_id().with("np-queue"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Информация и очередь"));
        widgets::paint_icon_button(ui, view, &queue_response, queue, "queue", 22.0, IconState { color: Some(header_color), ..Default::default() });
        if queue_response.clicked() {
            view.actions.push(Action::ToggleQueue);
        }
        let more = queue.translate(vec2(-44.0, 0.0));
        let more_response = ui.interact(more, ui.scope_id().with("np-more"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Ещё"));
        widgets::paint_icon_button(ui, view, &more_response, more, "more", 22.0, IconState { color: Some(header_color), ..Default::default() });
        let track_cover = track.cover();
        egui::Popup::menu(&more_response).show(|ui| {
            let header = menu::Header { cover: track_cover.as_deref(), title: &track.title, subtitle: &track.artist, round: false };
            menu::content(ui, view, header, |ui, view| {
                widgets::track_menu_body(ui, view, track, false);
            });
        });

        ui.set_opacity(1.0);
        let intro = if origin.is_some() { 1.0 } else { bezier(EASE_OUT, widgets::progress(view, opened, 0.05, 0.6)) };
        let paused = ui.ctx().animate_bool_with_time(ui.scope_id().with("np-paused"), !view.playing, 0.5);
        let scale = (0.9 + 0.1 * intro) * (1.0 - 0.06 * bezier(EASE_OUT, paused));
        let target = Rect::from_center_size(rect.center(), Vec2::splat(side * scale));
        let (cover, radius, shown) = match origin {
            Some(origin) => (lerp_rect(origin, target, progress), 10.0 + 8.0 * progress, (progress / 0.15).min(1.0)),
            None => (target, 18.0, progress),
        };
        let glow = shown * backdrop * intro;
        widgets::shadow(ui, cover, radius, 40.0 * backdrop, 100.0, Color32::from_black_alpha((0.55 * 255.0 * glow) as u8));
        let title = if track.album.is_empty() { track.title.clone() } else { track.album.clone() };
        widgets::paint_cover_zoom(ui, view, cover_url.as_deref(), cover, radius, &title, 1.0, shown * intro);
        ui.painter().rect_stroke(cover, CornerRadius::same(radius as u8), egui::Stroke::new(1.0, Color32::from_white_alpha((0.06 * 255.0 * glow) as u8)), egui::StrokeKind::Outside);
        ui.set_opacity(chrome);

        let pointer = ui.input(|input| input.pointer.hover_pos());
        let dock_width = 520.0f32.min(rect.width() * 0.4);
        let dock_height = 18.0 + 10.0 + 72.0;
        let dock = Rect::from_min_size(pos2(rect.center().x - dock_width / 2.0, rect.bottom() - 22.0 - dock_height), vec2(dock_width, dock_height));
        let near = pointer.is_some_and(|pointer| pointer.y >= screen.bottom() - DOCK_EDGE || dock.contains(pointer));
        if near {
            state.hide_at = None;
            if !state.dock_visible {
                state.dock_visible = true;
                state.dock_changed = view.time;
            }
        } else if state.dock_visible {
            let hide_at = *state.hide_at.get_or_insert(view.time + 0.4);
            if view.time >= hide_at {
                state.dock_visible = false;
                state.dock_changed = view.time;
                state.hide_at = None;
            } else {
                ui.ctx().request_repaint_after(std::time::Duration::from_secs_f64(hide_at - view.time));
            }
        }
        let since = view.time - state.dock_changed;
        let (slide, fade) = if state.dock_visible {
            (bezier(EASE_OUT, (since / 0.4) as f32), (since / 0.25).min(1.0) as f32)
        } else {
            (1.0 - bezier(EASE_OUT, (since / 0.4) as f32), 1.0 - (since / 0.25).min(1.0) as f32)
        };
        if since < 0.4 {
            view.repaint.set(true);
        }
        if fade > 0.0 {
            let shift = (dock_height + 48.0) * (1.0 - slide);
            let dock = dock.translate(vec2(0.0, shift));
            let mut child = ui.new_child(egui::UiBuilder::new().max_rect(dock).id_salt("np-dock"));
            child.set_opacity(fade * chrome);
            let duration = track.duration.unwrap_or(0.0);
            let position = player.position().min(duration.max(0.0));
            let progress = Rect::from_min_size(dock.min, vec2(dock.width(), 18.0));
            state.seek_drag = super::progress_bar(&mut child, view, progress, position, duration, state.seek_drag, player);
            let flags = player.with(|state| (state.playing, state.shuffle, state.repeat));
            super::controls(&mut child, view, dock.center().x, dock.bottom() - 36.0, true, flags, player);
        }
    });
}

fn lerp_rect(from: Rect, to: Rect, amount: f32) -> Rect {
    Rect::from_min_max(from.min.lerp(to.min, amount), from.max.lerp(to.max, amount))
}

pub fn track_meta(ui: &mut Ui, view: &mut View, state: &mut MetaState) {
    let Some(track) = view.track.clone() else {
        return;
    };
    let youtube = track.is_youtube();
    let peer = track.origin.clone();
    let album_id = (!youtube && peer.is_none() && track.album_id > 0).then_some(track.album_id);
    if album_id != state.album.as_ref().map(|(id, _)| *id) {
        state.album = album_id.map(|id| {
            let api = view.api.clone();
            (id, Fetch::spawn(ui.ctx(), move || api.get(&format!("/api/albums/{id}"))))
        });
    }
    let album = state.album.as_ref().and_then(|(_, fetch)| fetch.get());
    let position = album.as_ref().and_then(|album| album.tracks.iter().position(|item| item.id == track.id).map(|index| (index + 1, album.album.track_count)));
    let year = album.as_ref().and_then(|album| album.album.year);
    let width = ui.available_width();
    let actions_width = if youtube { 88.0 } else { 44.0 };
    let text_width = width - actions_width - 12.0 - 18.0;
    let top = ui.cursor().min;
    let palette = view.palette;
    let mut y = top.y;
    let left = top.x + 18.0;
    let mut x = left;
    if let Some((index, total)) = position {
        let text = format!("{index:02}/{total:02}");
        let galley = widgets::galley(ui, &text, theme::mono(12.0, 700), palette.on_accent, 0.04);
        let badge = Rect::from_min_size(pos2(x, y), galley.size() + vec2(16.0, 4.0));
        ui.painter().rect_filled(badge, CornerRadius::same(6), palette.accent);
        ui.painter().galley(badge.min + vec2(8.0, 2.0), galley, palette.on_accent);
        x = badge.right() + 12.0;
    }
    let quality = track.quality().to_uppercase();
    let quality = widgets::elided_spaced(ui, &quality, theme::mono(12.0, 400), palette.muted(), left + text_width - x, 0.04);
    let row = quality.size().y + 4.0;
    ui.painter().galley(pos2(x, y + 2.0), quality, palette.muted());
    y += row + 4.0 + 4.0;
    let title = widgets::elided(ui, &track.title.to_uppercase(), theme::mono(18.0, 800), palette.text, text_width);
    let title_height = 18.0 * 1.2;
    ui.painter().galley(pos2(left, y), title, palette.text);
    y += title_height + 4.0 + 2.0;
    let mut cx = left;
    let credits_font = theme::mono(13.0, 400);
    let mut part = |ui: &mut Ui, view: &mut View, text: &str, font: egui::FontId, color: Color32, hover: Option<Color32>, route: Option<Route>| -> f32 {
        let remaining = left + text_width - cx;
        if remaining < 10.0 {
            return 0.0;
        }
        let galley = widgets::elided_spaced(ui, &text.to_uppercase(), font, color, remaining, 0.02);
        let rect = Rect::from_min_size(pos2(cx, y), galley.size());
        let response = ui.interact(rect, ui.scope_id().with(("meta", text, cx as i32)), if route.is_some() { Sense::click() } else { Sense::hover() });
        let shown = if response.hovered() && route.is_some() { hover.unwrap_or(palette.accent) } else { color };
        ui.painter().galley(rect.min, galley, shown);
        if let Some(route) = route
            && response.on_hover_cursor(CursorIcon::PointingHand).clicked()
        {
            view.actions.push(Action::Open(route));
        }
        cx += rect.width() + 10.0;
        rect.height()
    };
    let artist_route = (!youtube && peer.is_none() && track.album_artist_id > 0).then_some(Route::Artist(track.album_artist_id));
    let height = part(ui, view, &track.artist, theme::mono(13.0, 700), palette.text, None, artist_route);
    if !track.album.is_empty() {
        part(ui, view, "/", credits_font.clone(), alpha(palette.accent, 0.7), None, None);
        let album_route = match &peer {
            Some(origin) if track.album_id > 0 => Some(Route::PeerAlbum(origin.clone(), track.album_id)),
            None if !youtube && track.album_id > 0 => Some(Route::Album(track.album_id)),
            _ => None,
        };
        part(ui, view, &track.album, credits_font.clone(), palette.muted(), None, album_route);
    }
    if let Some(year) = year {
        part(ui, view, "/", credits_font.clone(), alpha(palette.accent, 0.7), None, None);
        part(ui, view, &year.to_string(), credits_font, palette.muted(), None, None);
    }
    y += height;
    ui.painter().rect_filled(Rect::from_min_max(top, pos2(top.x + 2.0, y)), CornerRadius::ZERO, palette.accent);
    let mut bx = top.x + width - 44.0;
    if peer.is_none() {
        let radio = Rect::from_min_size(pos2(bx, top.y), Vec2::splat(44.0));
        let radio_response = ui.interact(radio, ui.scope_id().with("meta-radio"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Радио по треку"));
        ui.painter().circle_filled(radio.center(), 22.0, alpha(palette.text, 0.08));
        widgets::paint_icon_button(ui, view, &radio_response, radio, "radio", 20.0, IconState { color: Some(palette.text), ..Default::default() });
        if radio_response.clicked() {
            view.actions.push(Action::Radio(track.clone()));
        }
    }
    if youtube {
        bx -= 48.0;
        let save = Rect::from_min_size(pos2(bx, top.y), Vec2::splat(44.0));
        let save_response = ui.interact(save, ui.scope_id().with("meta-save"), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(t("Скачать в библиотеку"));
        ui.painter().circle_filled(save.center(), 22.0, alpha(palette.text, 0.08));
        widgets::paint_icon_button(ui, view, &save_response, save, "download", 20.0, IconState { color: Some(palette.text), ..Default::default() });
        if save_response.clicked() {
            view.actions.push(Action::DownloadYoutube(track.clone()));
        }
    }
    ui.allocate_exact_size(vec2(width, (y - top.y).max(44.0)), Sense::hover());
}
