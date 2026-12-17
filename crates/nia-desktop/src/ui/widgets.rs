use std::sync::{Arc, OnceLock};

use egui::text::{LayoutJob, TextFormat, TextWrapping};
use egui::{
    Align2, Color32, CornerRadius, CursorIcon, FontId, Galley, Id, Mesh, Pos2, Rect, Response, Sense, Shadow, Shape, Stroke, StrokeKind, TextureHandle, Ui,
    Vec2, pos2, vec2,
};

use super::{Action, Collection, Route, View, menu};
use crate::api::{Album, Artist, Track, encode, format_duration};
use crate::art::Rgb;
use crate::i18n::{t, tf};
use crate::theme::{self, DANGER, alpha, mix_colors};

pub const SPRING: [f32; 4] = [0.34, 1.56, 0.64, 1.0];
pub const EASE_OUT: [f32; 4] = [0.22, 1.0, 0.36, 1.0];

pub fn bezier(curve: [f32; 4], t: f32) -> f32 {
    let [x1, y1, x2, y2] = curve;
    let t = t.clamp(0.0, 1.0);
    let sample = |a: f32, b: f32, s: f32| 3.0 * a * s * (1.0 - s).powi(2) + 3.0 * b * s * s * (1.0 - s) + s.powi(3);
    let mut low = 0.0;
    let mut high = 1.0;
    let mut s = t;
    for _ in 0..24 {
        s = (low + high) / 2.0;
        if sample(x1, x2, s) < t {
            low = s;
        } else {
            high = s;
        }
    }
    sample(y1, y2, s)
}

pub fn progress(view: &View, start: f64, delay: f64, duration: f64) -> f32 {
    let elapsed = view.time - start - delay;
    if elapsed < duration {
        view.repaint.set(true);
    }
    (elapsed / duration).clamp(0.0, 1.0) as f32
}

pub fn job(text: &str, font: FontId, color: Color32, spacing: f32) -> LayoutJob {
    let mut job = LayoutJob::default();
    let letter = spacing * font.size;
    job.append(text, 0.0, TextFormat { font_id: font, color, extra_letter_spacing: letter, ..Default::default() });
    job
}

pub fn galley(ui: &Ui, text: &str, font: FontId, color: Color32, spacing: f32) -> Arc<Galley> {
    ui.painter().layout_job(job(text, font, color, spacing))
}

pub fn elided(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32) -> Arc<Galley> {
    elided_spaced(ui, text, font, color, width, 0.0)
}

pub fn elided_spaced(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32, spacing: f32) -> Arc<Galley> {
    let mut job = job(text, font, color, spacing);
    job.wrap = TextWrapping { max_width: width.max(1.0), max_rows: 1, break_anywhere: true, overflow_character: Some('…') };
    ui.painter().layout_job(job)
}

pub fn wrapped(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32, rows: usize, spacing: f32) -> Arc<Galley> {
    let mut job = job(text, font, color, spacing);
    job.wrap = TextWrapping { max_width: width.max(1.0), max_rows: rows, break_anywhere: false, overflow_character: Some('…') };
    ui.painter().layout_job(job)
}

pub fn wrapped_lines(ui: &Ui, text: &str, font: FontId, color: Color32, width: f32, rows: usize, spacing: f32, line_height: f32) -> Arc<Galley> {
    let mut job = LayoutJob::default();
    let letter = spacing * font.size;
    job.append(text, 0.0, TextFormat { font_id: font, color, extra_letter_spacing: letter, line_height: Some(line_height), ..Default::default() });
    job.wrap = TextWrapping { max_width: width.max(1.0), max_rows: rows, break_anywhere: false, overflow_character: Some('…') };
    ui.painter().layout_job(job)
}

pub fn label(ui: &mut Ui, text: &str, font: FontId, color: Color32) -> Response {
    let width = ui.available_width();
    let galley = wrapped(ui, text, font, color, width, usize::MAX, 0.0);
    let (rect, response) = ui.allocate_exact_size(galley.size(), Sense::hover());
    ui.painter().galley(rect.min, galley, color);
    response
}

pub fn muted(ui: &mut Ui, view: &View, text: &str) -> Response {
    label(ui, text, theme::mono(16.0, 400), view.palette.muted())
}

pub fn small(ui: &mut Ui, view: &View, text: &str) -> Response {
    label(ui, text, theme::mono(14.0, 400), view.palette.muted())
}

pub fn link(ui: &mut Ui, text: &str, font: FontId, color: Color32, hover: Color32) -> Response {
    let galley = galley(ui, text, font.clone(), color, 0.0);
    let (rect, response) = ui.allocate_exact_size(galley.size(), Sense::click());
    let hovered = response.hovered();
    ui.painter().galley(rect.min, galley, if hovered { hover } else { color });
    if hovered && hover == color {
        let y = rect.bottom() - 2.0;
        ui.painter().line_segment([pos2(rect.left(), y), pos2(rect.right(), y)], Stroke::new(1.0, color));
    }
    response.on_hover_cursor(CursorIcon::PointingHand)
}

pub fn paint_icon(ui: &Ui, view: &mut View, name: &str, center: Pos2, size: f32, color: Color32) {
    if let Some(texture) = view.vectors.icon(name, size) {
        let rect = Rect::from_center_size(center, Vec2::splat(size));
        ui.painter().image(texture.id(), rect, Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)), color);
    }
}

pub fn paint_icon_scaled(ui: &Ui, view: &mut View, name: &str, center: Pos2, size: f32, scale: f32, rotation: f32, color: Color32) {
    let Some(texture) = view.vectors.icon(name, size) else {
        return;
    };
    let half = size * scale / 2.0;
    let (sin, cos) = rotation.sin_cos();
    let corner = |x: f32, y: f32| center + vec2(x * cos - y * sin, x * sin + y * cos);
    let mut mesh = Mesh::with_texture(texture.id());
    mesh.vertices.push(egui::epaint::Vertex { pos: corner(-half, -half), uv: pos2(0.0, 0.0), color });
    mesh.vertices.push(egui::epaint::Vertex { pos: corner(half, -half), uv: pos2(1.0, 0.0), color });
    mesh.vertices.push(egui::epaint::Vertex { pos: corner(half, half), uv: pos2(1.0, 1.0), color });
    mesh.vertices.push(egui::epaint::Vertex { pos: corner(-half, half), uv: pos2(0.0, 1.0), color });
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    ui.painter().add(Shape::mesh(mesh));
}

#[derive(Default, Clone, Copy)]
pub struct IconState {
    pub on: bool,
    pub busy: bool,
    pub color: Option<Color32>,
    pub size: Option<f32>,
}

pub fn icon_button(ui: &mut Ui, view: &mut View, name: &str, icon_size: f32, state: IconState) -> Response {
    let side = state.size.unwrap_or(36.0);
    let (rect, response) = ui.allocate_exact_size(Vec2::splat(side), Sense::click());
    paint_icon_button(ui, view, &response, rect, name, icon_size, state);
    response.on_hover_cursor(CursorIcon::PointingHand)
}

pub fn paint_icon_button(ui: &Ui, view: &mut View, response: &Response, rect: Rect, name: &str, icon_size: f32, state: IconState) {
    if !ui.is_rect_visible(rect) {
        return;
    }
    let hovered = response.hovered();
    let pressed = response.is_pointer_button_down_on();
    let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.2);
    let scale = if pressed { 0.94 } else { 1.0 + 0.08 * bezier(SPRING, hover) };
    if hover > 0.0 && state.color.is_none() {
        let fill = alpha(view.palette.hover(), hover);
        ui.painter().circle_filled(rect.center(), rect.width() / 2.0 * scale, fill);
    }
    let base = state.color.unwrap_or(view.palette.muted());
    let mut color = if state.on {
        view.palette.accent
    } else if hovered {
        view.palette.text
    } else {
        base
    };
    if state.busy {
        color = alpha(view.palette.accent, 0.35 + 0.65 * ((view.time * std::f64::consts::PI * 2.0).cos() as f32 * 0.5 + 0.5));
        view.repaint.set(true);
    }
    paint_icon_scaled(ui, view, name, rect.center(), icon_size, scale, 0.0, color);
}

#[derive(Clone, Copy, PartialEq)]
pub enum Kind {
    Normal,
    Accent,
}

pub struct Button<'a> {
    pub icon: Option<&'a str>,
    pub label: &'a str,
    pub kind: Kind,
    pub large: bool,
    pub padding: Option<Vec2>,
    pub font: f32,
    pub enabled: bool,
    pub icon_size: f32,
}

impl<'a> Button<'a> {
    pub fn new(icon: Option<&'a str>, label: &'a str) -> Button<'a> {
        Button { icon, label, kind: Kind::Normal, large: false, padding: None, font: 15.0, enabled: true, icon_size: 20.0 }
    }

    pub fn accent(mut self) -> Self {
        self.kind = Kind::Accent;
        self
    }

    pub fn large(mut self) -> Self {
        self.large = true;
        self
    }

    pub fn padding(mut self, x: f32, y: f32) -> Self {
        self.padding = Some(vec2(x, y));
        self
    }

    pub fn enabled(mut self, enabled: bool) -> Self {
        self.enabled = enabled;
        self
    }

    pub fn icon_size(mut self, size: f32) -> Self {
        self.icon_size = size;
        self
    }

    pub fn show(self, ui: &mut Ui, view: &mut View) -> Response {
        let padding = self.padding.unwrap_or(if self.large { vec2(24.0, 13.0) } else { vec2(18.0, 10.0) });
        let font = theme::mono(self.font, 600);
        let text_color = match self.kind {
            Kind::Accent => view.palette.on_accent,
            Kind::Normal => view.palette.text,
        };
        let galley = galley(ui, self.label, font, text_color, 0.0);
        let icon_width = if self.icon.is_some() { self.icon_size + if self.label.is_empty() { 0.0 } else { 8.0 } } else { 0.0 };
        let content = vec2(icon_width + galley.size().x, galley.size().y.max(if self.icon.is_some() { self.icon_size } else { 0.0 }));
        let size = content + padding * 2.0 + Vec2::splat(2.0);
        let sense = if self.enabled { Sense::click() } else { Sense::hover() };
        let (rect, response) = ui.allocate_exact_size(size, sense);
        if !ui.is_rect_visible(rect) {
            return response;
        }
        let hovered = response.hovered() && self.enabled;
        let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.25);
        let pressed = response.is_pointer_button_down_on() && self.enabled;
        let lift = bezier(SPRING, hover) * 2.0;
        let scale = if pressed { 0.94 } else { 1.0 };
        let shown = Rect::from_center_size(rect.center() - vec2(0.0, lift), rect.size() * scale);
        let opacity = if self.enabled { 1.0 } else { 0.5 };
        let palette = view.palette;
        let (fill, stroke) = match self.kind {
            Kind::Accent => {
                let fill = mix_colors(palette.accent, mix_colors(palette.accent, palette.text, 0.85), 1.0 - hover);
                (fill, palette.accent)
            }
            Kind::Normal => (mix_colors(palette.hover(), palette.elevated(), hover), palette.border()),
        };
        if self.kind == Kind::Accent && hover > 0.0 {
            let shadow = Shadow { offset: [0, 10], blur: 28, spread: 0, color: alpha(palette.accent, 0.35 * hover) };
            ui.painter().add(shadow.as_shape(shown, CornerRadius::same(255)));
        }
        ui.painter().rect(shown, CornerRadius::same(255), alpha(fill, opacity), Stroke::new(1.0, alpha(stroke, opacity)), StrokeKind::Inside);
        let mut x = shown.center().x - content.x * scale / 2.0;
        if let Some(icon) = self.icon {
            paint_icon_scaled(ui, view, icon, pos2(x + self.icon_size * scale / 2.0, shown.center().y), self.icon_size, scale, 0.0, alpha(text_color, opacity));
            x += icon_width * scale;
        }
        let galley_size = galley.size();
        ui.painter().galley(pos2(x, shown.center().y - galley_size.y / 2.0), galley, alpha(text_color, opacity));
        if self.enabled { response.on_hover_cursor(CursorIcon::PointingHand) } else { response }
    }
}

pub fn chip(ui: &mut Ui, view: &View, label: &str, active: bool) -> Response {
    chip_sized(ui, view, label, active, 14.0)
}

pub fn chip_sized(ui: &mut Ui, view: &View, label: &str, active: bool, size: f32) -> Response {
    let color = if active { view.palette.on_accent } else { view.palette.muted() };
    let galley = galley(ui, label, theme::mono(size, 500), color, 0.0);
    let (rect, response) = ui.allocate_exact_size(galley.size() + vec2(30.0, 14.0), Sense::click());
    if ui.is_rect_visible(rect) {
        let pressed = response.is_pointer_button_down_on();
        let shown = Rect::from_center_size(rect.center(), rect.size() * if pressed { 0.94 } else { 1.0 });
        let (fill, stroke) = if active { (view.palette.accent, view.palette.accent) } else { (Color32::TRANSPARENT, view.palette.border()) };
        ui.painter().rect(shown, CornerRadius::same(255), fill, Stroke::new(1.0, stroke), StrokeKind::Inside);
        ui.painter().galley(shown.center() - galley.size() / 2.0, galley, color);
    }
    response.on_hover_cursor(CursorIcon::PointingHand)
}

pub fn input(ui: &mut Ui, view: &View, text: &mut String, hint: &str, width: f32, small: bool, password: bool) -> Response {
    let padding = if small { vec2(14.0, 8.0) } else { vec2(16.0, 12.0) };
    let font = theme::mono(16.0, 400);
    let height = ui.fonts_mut(|fonts| fonts.row_height(&font)) + padding.y * 2.0 + 2.0;
    let (rect, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
    let id = ui.make_persistent_id(("input", hint, rect.min.x as i32));
    let focused = ui.memory(|memory| memory.has_focus(id));
    let border = if focused { view.palette.accent } else { view.palette.border() };
    ui.painter().rect(rect, CornerRadius::same(12), view.palette.elevated(), Stroke::new(1.0, border), StrokeKind::Inside);
    let inner = rect.shrink2(padding + Vec2::splat(1.0));
    let mut child = ui.new_child(egui::UiBuilder::new().max_rect(inner));
    let hint = egui::RichText::new(hint).font(font.clone()).color(view.palette.faint());
    child
        .add_sized(
            inner.size(),
            egui::TextEdit::singleline(text).id(id).hint_text(hint).font(font).password(password).frame(egui::Frame::NONE).margin(egui::Margin::ZERO),
        )
        .on_hover_cursor(CursorIcon::Text)
}

pub fn h1(ui: &mut Ui, view: &View, text: &str, count: Option<usize>) -> Response {
    let mut job = job(text, theme::display(40.0, 800), view.palette.text, -0.02);
    if let Some(count) = count {
        job.append(
            &format!(" {count}"),
            0.0,
            TextFormat { font_id: theme::display(20.0, 600), color: view.palette.faint(), valign: egui::Align::Center, ..Default::default() },
        );
    }
    let galley = ui.painter().layout_job(job);
    let (rect, response) = ui.allocate_exact_size(vec2(galley.size().x, 44.0), Sense::hover());
    ui.painter().galley(pos2(rect.left(), rect.center().y - galley.size().y / 2.0), galley, view.palette.text);
    response
}

pub fn h2(ui: &mut Ui, view: &View, text: &str) {
    ui.add_space(28.0 - ui.spacing().item_spacing.y);
    h2_inline(ui, view, text);
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
}

pub fn h2_inline(ui: &mut Ui, view: &View, text: &str) -> Response {
    let galley = galley(ui, text, theme::display(19.0, 700), view.palette.text, -0.01);
    let (rect, response) = ui.allocate_exact_size(vec2(galley.size().x, 24.0), Sense::hover());
    ui.painter().galley(pos2(rect.left(), rect.center().y - galley.size().y / 2.0), galley, view.palette.text);
    response
}

pub fn section_header(ui: &mut Ui, view: &mut View, title: &str, right: impl FnOnce(&mut Ui, &mut View)) {
    ui.add_space(28.0 - ui.spacing().item_spacing.y);
    ui.horizontal(|ui| {
        h2_inline(ui, view, title);
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| right(ui, view));
    });
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
}

pub fn eyebrow(ui: &mut Ui, view: &View, text: &str) {
    let galley = galley(ui, &text.to_uppercase(), theme::mono(13.0, 700), view.palette.accent, 0.12);
    let (rect, _) = ui.allocate_exact_size(galley.size(), Sense::hover());
    ui.painter().galley(rect.min, galley, view.palette.accent);
}

pub fn card(ui: &mut Ui, view: &mut View, title: &str, add: impl FnOnce(&mut Ui, &mut View)) {
    ui.add_space(20.0 - ui.spacing().item_spacing.y);
    egui::Frame::new()
        .fill(view.palette.elevated())
        .stroke(Stroke::new(1.0, view.palette.border()))
        .corner_radius(CornerRadius::same(16))
        .inner_margin(egui::Margin { left: 24, right: 24, top: 14, bottom: 24 })
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            if !title.is_empty() {
                h2(ui, view, title);
            }
            add(ui, view);
        });
}

pub fn notice(ui: &mut Ui, view: &View, text: &str, error: bool) {
    let (fill, color) = if error { (alpha(DANGER, 0.14), DANGER) } else { (view.palette.accent_soft(), view.palette.accent) };
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
    egui::Frame::new().fill(fill).corner_radius(CornerRadius::same(8)).inner_margin(egui::Margin::symmetric(14, 10)).show(ui, |ui| {
        ui.set_width(ui.available_width());
        label(ui, text, theme::mono(15.0, 400), color);
    });
}

#[derive(Clone, Copy, PartialEq)]
pub enum TagKind {
    Plain,
    Normal,
    Accent,
    Dim,
}

pub fn tag(ui: &mut Ui, view: &View, text: &str, kind: TagKind) {
    let (color, border, upper) = match kind {
        TagKind::Plain => (view.palette.muted(), view.palette.border(), true),
        TagKind::Normal => (view.palette.text, view.palette.border(), true),
        TagKind::Accent => (view.palette.accent, view.palette.accent_line(), true),
        TagKind::Dim => (view.palette.muted(), view.palette.border(), false),
    };
    let shown = if upper { text.to_uppercase() } else { text.to_string() };
    let font = if kind == TagKind::Dim { theme::mono(12.0, 500) } else { theme::mono(12.0, 700) };
    let spacing = if upper { 0.04 } else { 0.0 };
    let galley = galley(ui, &shown, font, color, spacing);
    let (rect, _) = ui.allocate_exact_size(galley.size() + vec2(14.0, 4.0), Sense::hover());
    ui.painter().rect_stroke(rect, CornerRadius::same(4), Stroke::new(1.0, border), StrokeKind::Inside);
    ui.painter().galley(rect.center() - galley.size() / 2.0, galley, color);
}

pub fn dot(ui: &mut Ui, color: Color32) {
    let (rect, _) = ui.allocate_exact_size(vec2(16.0, 16.0), Sense::hover());
    ui.painter().circle_filled(pos2(rect.left() + 4.0, rect.center().y), 4.0, color);
}

pub fn switch(ui: &mut Ui, view: &View, value: &mut bool) -> Response {
    let (rect, mut response) = ui.allocate_exact_size(vec2(46.0, 26.0), Sense::click());
    if response.clicked() {
        *value = !*value;
        response.mark_changed();
    }
    let t = ui.ctx().animate_bool_with_time(response.id, *value, 0.3);
    let fill = mix_colors(view.palette.accent, theme::over(alpha(view.palette.text, 0.18), view.palette.elevated()), t);
    ui.painter().rect_filled(rect, CornerRadius::same(255), fill);
    let knob = pos2(rect.left() + 13.0 + 20.0 * bezier(SPRING, t), rect.center().y);
    ui.painter().circle_filled(knob, 10.0, mix_colors(view.palette.on_accent, view.palette.text, t));
    response.on_hover_cursor(CursorIcon::PointingHand)
}

pub fn bar(ui: &mut Ui, view: &View, fraction: f32, width: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(width, 4.0), Sense::hover());
    ui.painter().rect_filled(rect, CornerRadius::same(2), view.palette.border());
    let filled = Rect::from_min_size(rect.min, vec2(rect.width() * fraction.clamp(0.0, 1.0), rect.height()));
    ui.painter().rect_filled(filled, CornerRadius::same(2), view.palette.accent);
}

pub struct RangeOutput {
    pub value: Option<f32>,
    pub hovered: bool,
    pub dragging: bool,
    pub released: bool,
}

pub fn range(ui: &mut Ui, view: &View, rect: Rect, fraction: f32, id: Id) -> RangeOutput {
    let response = ui.interact(rect.expand2(vec2(0.0, 6.0)), id, Sense::click_and_drag());
    let hovered = response.hovered() || response.dragged();
    let pointer = response.interact_pointer_pos().map(|pointer| ((pointer.x - rect.left()) / rect.width()).clamp(0.0, 1.0));
    let dragging = response.dragged() || response.drag_started();
    let released = response.clicked() || response.drag_stopped();
    let value = if dragging || released { pointer } else { None };
    let shown = value.unwrap_or(fraction).clamp(0.0, 1.0);
    let track = Rect::from_center_size(rect.center(), vec2(rect.width(), 4.0));
    let rest = if hovered { view.palette.surface2 } else { view.palette.surface1 };
    ui.painter().rect_filled(track, CornerRadius::same(2), rest);
    ui.painter().rect_filled(Rect::from_min_size(track.min, vec2(track.width() * shown, 4.0)), CornerRadius::same(2), view.palette.accent);
    if hovered {
        ui.painter().circle_filled(pos2(track.left() + track.width() * shown, track.center().y), 6.0, view.palette.accent);
    }
    let _ = response.on_hover_cursor(CursorIcon::PointingHand);
    RangeOutput { value, hovered, dragging, released }
}

pub fn shadow(ui: &Ui, rect: Rect, radius: f32, offset: f32, blur: f32, color: Color32) {
    let shadow = Shadow { offset: [0, offset as i8], blur: blur.min(255.0) as u8, spread: 0, color };
    ui.painter().add(shadow.as_shape(rect, CornerRadius::same(radius.min(255.0) as u8)));
}

fn center_crop(texture_size: Vec2, target: Vec2, zoom: f32) -> Rect {
    let texture_aspect = texture_size.x / texture_size.y.max(1.0);
    let target_aspect = target.x / target.y.max(1.0);
    let (width, height) = if texture_aspect > target_aspect { (target_aspect / texture_aspect, 1.0) } else { (1.0, texture_aspect / target_aspect) };
    let (width, height) = (width / zoom, height / zoom);
    Rect::from_center_size(pos2(0.5, 0.5), vec2(width, height))
}

pub fn paint_texture(ui: &Ui, texture: &TextureHandle, rect: Rect, radius: f32, zoom: f32, tint: Color32) {
    let uv = center_crop(texture.resolution_vec2(), rect.size(), zoom);
    egui::Image::new(texture).uv(uv).corner_radius(CornerRadius::same(radius.min(255.0) as u8)).tint(tint).paint_at(ui, rect);
}

pub fn placeholder(ui: &Ui, view: &View, rect: Rect, radius: f32, title: &str, size: f32) {
    let fill = mix_colors(view.palette.surface1, view.palette.surface0, 0.5);
    ui.painter().rect_filled(rect, CornerRadius::same(radius.min(255.0) as u8), fill);
    let letter: String = title.trim().chars().next().map(|ch| ch.to_uppercase().collect()).unwrap_or_else(|| "♪".into());
    ui.painter().text(rect.center(), Align2::CENTER_CENTER, letter, theme::mono(size, 800), view.palette.muted());
}

pub fn paint_cover(ui: &Ui, view: &mut View, url: Option<&str>, rect: Rect, radius: f32, title: &str) {
    paint_cover_zoom(ui, view, url, rect, radius, title, 1.0, 1.0);
}

pub fn paint_cover_zoom(ui: &Ui, view: &mut View, url: Option<&str>, rect: Rect, radius: f32, title: &str, zoom: f32, opacity: f32) {
    if !ui.is_rect_visible(rect) {
        return;
    }
    match url.and_then(|url| view.images.texture(url)) {
        Some(texture) => paint_texture(ui, &texture, rect, radius, zoom, Color32::from_white_alpha((opacity * 255.0) as u8)),
        None => {
            if url.is_some_and(|url| !view.images.failed(url)) {
                ui.painter().rect_filled(rect, CornerRadius::same(radius.min(255.0) as u8), view.palette.hover());
            } else {
                placeholder(ui, view, rect, radius, title, 32.0f32.min(rect.width() * 0.3));
            }
        }
    }
}

fn noise() -> &'static (usize, Vec<f32>) {
    static NOISE: OnceLock<(usize, Vec<f32>)> = OnceLock::new();
    NOISE.get_or_init(|| {
        const SIZE: usize = 64;
        let mut field = vec![0.0f32; SIZE * SIZE];
        let mut seed: u32 = 0x9e37_79b9;
        let mut random = move || {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed as f32 / u32::MAX as f32
        };
        for (cells, weight) in [(5usize, 0.6f32), (11, 0.28), (23, 0.12)] {
            let grid: Vec<f32> = (0..(cells + 1) * (cells + 1)).map(|_| random()).collect();
            for y in 0..SIZE {
                for x in 0..SIZE {
                    let fx = x as f32 / SIZE as f32 * cells as f32;
                    let fy = y as f32 / SIZE as f32 * cells as f32;
                    let (ix, iy) = (fx as usize, fy as usize);
                    let (tx, ty) = (fx - ix as f32, fy - iy as f32);
                    let at = |gx: usize, gy: usize| grid[gy.min(cells) * (cells + 1) + gx.min(cells)];
                    let top = at(ix, iy) * (1.0 - tx) + at(ix + 1, iy) * tx;
                    let bottom = at(ix, iy + 1) * (1.0 - tx) + at(ix + 1, iy + 1) * tx;
                    field[y * SIZE + x] += (top * (1.0 - ty) + bottom * ty) * weight;
                }
            }
        }
        let mut sorted = field.clone();
        sorted.sort_by(|a, b| a.total_cmp(b));
        let low = sorted[sorted.len() / 100];
        let high = sorted[sorted.len() * 99 / 100];
        for value in field.iter_mut() {
            *value = ((*value - low) / (high - low)).clamp(0.0, 1.0);
        }
        (SIZE, field)
    })
}

fn rounded_alpha(point: Pos2, rect: Rect, radius: f32) -> f32 {
    let cx = point.x.clamp(rect.left() + radius, rect.right() - radius);
    let cy = point.y.clamp(rect.top() + radius, rect.bottom() - radius);
    let distance = point.distance(pos2(cx, cy));
    (radius + 0.5 - distance).clamp(0.0, 1.0)
}

pub fn paint_dissolve(ui: &Ui, texture: &TextureHandle, rect: Rect, radius: f32, hidden: f32) {
    if hidden >= 1.0 {
        return;
    }
    if hidden <= 0.0 {
        paint_texture(ui, texture, rect, radius, 1.0, Color32::WHITE);
        return;
    }
    const SOFTNESS: f32 = 24.0;
    const GRID: usize = 40;
    let edge = 0.5 / SOFTNESS + 0.01;
    let threshold = -edge + hidden * (1.0 + edge * 2.0);
    let (size, field) = noise();
    let uv = center_crop(texture.resolution_vec2(), rect.size(), 1.0);
    let mut mesh = Mesh::with_texture(texture.id());
    for y in 0..=GRID {
        for x in 0..=GRID {
            let fx = x as f32 / GRID as f32;
            let fy = y as f32 / GRID as f32;
            let sample = field[((fy * (*size - 1) as f32) as usize) * size + (fx * (*size - 1) as f32) as usize];
            let pos = pos2(rect.left() + rect.width() * fx, rect.top() + rect.height() * fy);
            let visible = ((sample - threshold) * SOFTNESS + 0.5).clamp(0.0, 1.0) * rounded_alpha(pos, rect, radius);
            mesh.vertices.push(egui::epaint::Vertex {
                pos,
                uv: pos2(uv.left() + uv.width() * fx, uv.top() + uv.height() * fy),
                color: Color32::from_white_alpha((visible * 255.0) as u8),
            });
        }
    }
    for y in 0..GRID {
        for x in 0..GRID {
            let i = (y * (GRID + 1) + x) as u32;
            let row = (GRID + 1) as u32;
            mesh.add_triangle(i, i + 1, i + row + 1);
            mesh.add_triangle(i, i + row + 1, i + row);
        }
    }
    ui.painter().add(Shape::mesh(mesh));
}

pub fn paint_mini(ui: &Ui, view: &mut View, url: &str, rect: Rect, radius: f32, hidden: f32, target: Option<&[Rgb]>) -> bool {
    match view.vectors.mini(url, rect.size(), target) {
        Some(texture) => {
            paint_dissolve(ui, &texture, rect, radius, hidden);
            true
        }
        None => false,
    }
}

pub struct CardOptions<'a> {
    pub artist: bool,
    pub subtitle: String,
    pub badge: Option<String>,
    pub stylized: bool,
    pub remap: Option<&'a [Rgb]>,
    pub play: bool,
    pub pop: Option<f64>,
}

pub struct CardResponse {
    pub open: bool,
    pub play: bool,
    pub response: Response,
}

pub fn card_height(width: f32) -> f32 {
    width + 10.0 + 20.0 + 3.0 + 18.0
}

pub fn album_card(ui: &mut Ui, view: &mut View, url: Option<&str>, title: &str, width: f32, options: CardOptions) -> CardResponse {
    let height = card_height(width);
    let (rect, response) = ui.allocate_exact_size(vec2(width, height), Sense::click());
    let mut play = false;
    if ui.is_rect_visible(rect) {
        let pop = options.pop.map(|delay| progress(view, view.opened, delay, 0.5)).unwrap_or(1.0);
        let pop_scale = 0.82 + 0.18 * bezier(SPRING, pop);
        let fade = pop.min(1.0);
        let hovered = response.hovered();
        let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.35);
        let eased = bezier(EASE_OUT, hover);
        let art = Rect::from_min_size(rect.min, Vec2::splat(width));
        let art = Rect::from_center_size(art.center() - vec2(0.0, 4.0 * eased), art.size() * (1.0 + 0.02 * eased) * pop_scale);
        if eased > 0.0 {
            shadow(ui, art, 12.0, 18.0, 40.0, Color32::from_black_alpha((0.45 * 255.0 * eased * fade) as u8));
        }
        let missing = url.is_none_or(|url| view.images.failed(url));
        if options.artist && missing {
            artist_placeholder(ui, view, title, art, 12.0);
        } else {
            paint_cover_zoom(ui, view, url, art, 12.0, title, 1.0, fade);
        }
        if let Some(url) = url
            && (options.stylized || options.remap.is_some())
        {
            let hidden = ui.ctx().animate_bool_with_time(response.id.with("mini"), hovered, 0.28);
            if fade >= 1.0 {
                paint_mini(ui, view, url, art, 12.0, hidden, options.remap);
            }
        }
        if let Some(badge) = &options.badge {
            let galley = galley(ui, badge, theme::mono(12.0, 700), view.palette.text, 0.0);
            let badge_rect = Rect::from_min_size(art.min + vec2(8.0, 8.0), galley.size() + vec2(16.0, 4.0));
            ui.painter().rect_filled(badge_rect, CornerRadius::same(255), alpha(view.palette.crust, 0.8));
            ui.painter().galley(badge_rect.center() - galley.size() / 2.0, galley, view.palette.text);
        }
        if options.play {
            let appear = ui.ctx().animate_bool_with_time(response.id.with("play"), hovered, 0.3);
            if appear > 0.0 {
                let center = pos2(art.right() - 32.0, art.bottom() - 32.0 + 6.0 * (1.0 - bezier(SPRING, appear)));
                let button = Rect::from_center_size(center, Vec2::splat(44.0));
                let over = ui.rect_contains_pointer(button);
                shadow(ui, button, 22.0, 6.0, 16.0, Color32::from_black_alpha((90.0 * appear) as u8));
                ui.painter().circle_filled(center, 22.0, alpha(view.palette.accent, appear));
                paint_icon(ui, view, "play", center, 22.0, alpha(view.palette.on_accent, appear));
                play = over && response.clicked();
            }
        }
        let text_top = rect.top() + width + 10.0;
        let name = elided_spaced(ui, title, theme::mono(15.0, 600), view.palette.text, width, -0.01);
        ui.painter().galley(pos2(rect.left(), text_top), name, alpha(view.palette.text, fade));
        if !options.subtitle.is_empty() {
            let sub = elided(ui, &options.subtitle, theme::mono(13.0, 400), view.palette.muted(), width);
            ui.painter().galley(pos2(rect.left(), text_top + 23.0), sub, alpha(view.palette.muted(), fade));
        }
    }
    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    CardResponse { open: response.clicked() && !play, play, response }
}

pub fn columns(available: f32, min_width: f32, gap: f32) -> (usize, f32) {
    let columns = ((available + gap) / (min_width + gap)).floor().max(1.0) as usize;
    let width = (available - gap * (columns as f32 - 1.0)) / columns as f32;
    (columns, width)
}

pub fn grid<T>(ui: &mut Ui, items: &[T], min_width: f32, gap: Vec2, height: impl Fn(f32) -> f32, mut draw: impl FnMut(&mut Ui, usize, &T, f32)) {
    if items.is_empty() {
        return;
    }
    let available = ui.available_width();
    let (count, width) = columns(available, min_width, gap.x);
    let row_height = height(width);
    let spacing = ui.spacing().item_spacing.y;
    for (row, chunk) in items.chunks(count).enumerate() {
        let top = ui.cursor().min.y;
        let row_rect = Rect::from_min_size(pos2(ui.cursor().min.x, top), vec2(available, row_height));
        if !ui.is_rect_visible(row_rect.expand(40.0)) {
            ui.allocate_space(vec2(available, row_height));
        } else {
            let mut child = ui.new_child(egui::UiBuilder::new().max_rect(row_rect).layout(egui::Layout::left_to_right(egui::Align::Min)));
            child.spacing_mut().item_spacing.x = gap.x;
            for (column, item) in chunk.iter().enumerate() {
                draw(&mut child, row * count + column, item, width);
            }
            ui.allocate_space(vec2(available, row_height));
        }
        ui.add_space(gap.y - spacing);
    }
}

fn pop_delay(id: i64) -> f64 {
    let mut value = (id as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15);
    value ^= value >> 29;
    (value % 600) as f64 / 1000.0
}

pub struct GridOptions<'a> {
    pub show_artist: bool,
    pub stylized: bool,
    pub pop: bool,
    pub remap: Option<&'a [Rgb]>,
}

pub fn album_grid(ui: &mut Ui, view: &mut View, albums: &[Album], options: GridOptions) {
    grid(ui, albums, 176.0, vec2(22.0, 28.0), card_height, |ui, _, album, width| {
        let subtitle = if options.show_artist {
            match album.year {
                Some(year) => format!("{} · {year}", album.artist),
                None => album.artist.clone(),
            }
        } else {
            album.year.map(|year| year.to_string()).unwrap_or_default()
        };
        let badge = match &album.origin {
            Some(origin) => Some(origin.peer_name.clone()),
            None => album.edition_count.filter(|count| *count > 1).map(|count| tf("{} изд.", &[&count])),
        };
        let card = album_card(
            ui,
            view,
            album.cover().as_deref(),
            &album.title,
            width,
            CardOptions {
                artist: false,
                subtitle,
                badge,
                stylized: options.stylized && view.stylized,
                remap: options.remap,
                play: true,
                pop: options.pop.then(|| pop_delay(album.id)),
            },
        );
        if card.open {
            if let Some(origin) = &album.origin {
                view.actions.push(Action::Open(Route::PeerAlbum(origin.clone(), album.id)));
            } else {
                view.actions.push(Action::Open(Route::Album(album.id)));
            }
        }
        if card.play {
            if let Some(origin) = &album.origin {
                view.actions.push(Action::PlayPeerAlbum(origin.clone(), album.id, false));
            } else {
                view.actions.push(Action::PlayAlbum(album.id, false));
            }
        }
        album_menu(&card.response, view, album);
    });
}

pub fn album_menu(response: &Response, view: &mut View, album: &Album) {
    let cover = album.cover();
    let subtitle = match album.year {
        Some(year) => format!("{} · {year}", album.artist),
        None => album.artist.clone(),
    };
    let header = menu::Header { cover: cover.as_deref(), title: &album.title, subtitle: &subtitle, round: false };
    menu::show(response, view, header, |ui, view| {
        if album.origin.is_some() {
            if menu::item(ui, view, "play", t("Играть")) {
                if let Some(origin) = &album.origin {
                    view.actions.push(Action::PlayPeerAlbum(origin.clone(), album.id, false));
                }
            }
            if menu::item(ui, view, "shuffle", t("Вперемешку")) {
                if let Some(origin) = &album.origin {
                    view.actions.push(Action::PlayPeerAlbum(origin.clone(), album.id, true));
                }
            }
            menu::separator(ui, view);
            if menu::item(ui, view, "albums", t("К альбому")) {
                if let Some(origin) = &album.origin {
                    view.actions.push(Action::Open(Route::PeerAlbum(origin.clone(), album.id)));
                }
            }
            menu::find(ui, view, &format!("{} {}", album.artist, album.title), false);
            return;
        }
        menu::collection(ui, view, &Collection::Album(album.id));
        menu::separator(ui, view);
        if menu::item(ui, view, "albums", t("К альбому")) {
            view.actions.push(Action::Open(Route::Album(album.id)));
        }
        if album.artist_id > 0 && menu::item(ui, view, "artists", t("К артисту")) {
            view.actions.push(Action::Open(Route::Artist(album.artist_id)));
        }
        menu::find(ui, view, &format!("{} {}", album.artist, album.title), false);
    });
}

pub fn artist_url(view: &View, artist: &Artist) -> Option<String> {
    if artist.origin.is_some() {
        let photo = format!("/api/artist-photo?name={}", encode(&artist.name));
        if artist.has_photo == Some(true) && !view.images.failed(&photo) {
            return Some(photo);
        }
        return None;
    }
    let photo = format!("/api/artists/{}/photo", artist.id);
    if artist.has_photo == Some(true) && !view.images.failed(&photo) {
        return Some(photo);
    }
    artist.cover_album_id.map(|id| match &artist.cover_v {
        Some(version) => format!("/api/albums/{id}/cover?v={version}"),
        None => format!("/api/albums/{id}/cover"),
    })
}

fn name_hue(name: &str) -> f32 {
    let mut hash: u32 = 0;
    for ch in name.chars() {
        hash = hash.wrapping_mul(31).wrapping_add(ch as u32);
    }
    (hash % 360) as f32
}

fn initials(name: &str) -> String {
    let cleaned: String = name.chars().map(|ch| if ch.is_alphanumeric() || ch.is_whitespace() { ch } else { ' ' }).collect();
    let words: Vec<&str> = cleaned.split_whitespace().collect();
    match words.as_slice() {
        [] => "♪".into(),
        [word] => word.chars().take(2).collect::<String>().to_uppercase(),
        [first, second, ..] => format!("{}{}", first.chars().next().unwrap_or(' '), second.chars().next().unwrap_or(' ')).to_uppercase(),
    }
}

pub fn artist_placeholder(ui: &Ui, _view: &mut View, name: &str, rect: Rect, radius: f32) {
    let hue = name_hue(name);
    let rgb = |h: f32, s: f32, l: f32| {
        let [r, g, b] = crate::art::hsl_rgb(h, s, l);
        Color32::from_rgb(r, g, b)
    };
    let top = mix_colors(rgb(hue, 0.45, 0.34), rgb(hue, 0.30, 0.22), 0.6);
    let bottom = rgb(hue + 40.0, 0.28, 0.12);
    let mut mesh = Mesh::default();
    let corners = [rect.left_top(), rect.right_top(), rect.right_bottom(), rect.left_bottom()];
    for (index, corner) in corners.iter().enumerate() {
        let color = if index < 2 { top } else { bottom };
        mesh.colored_vertex(*corner, color);
    }
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(0, 2, 3);
    if radius > 0.0 {
        ui.painter().rect_filled(rect, CornerRadius::same(radius.min(255.0) as u8), mix_colors(top, bottom, 0.5));
    } else {
        ui.painter().add(Shape::mesh(mesh));
    }
    let figure = alpha(rgb(hue, 0.4, 0.78), 0.16);
    let unit = rect.width() * 0.78 / 100.0;
    let origin = pos2(rect.center().x - 50.0 * unit, rect.bottom() - 100.0 * unit);
    ui.painter().circle_filled(origin + vec2(50.0, 40.0) * unit, 17.0 * unit, figure);
    let body: Vec<Pos2> = (0..=24)
        .map(|step| {
            let angle = std::f32::consts::PI * step as f32 / 24.0;
            origin + vec2(50.0 - 36.0 * angle.cos(), 100.0 - 35.0 * angle.sin()) * unit
        })
        .collect();
    ui.painter().add(Shape::convex_polygon(body, figure, Stroke::NONE));
    ui.painter().text(rect.min + vec2(12.0, 10.0), Align2::LEFT_TOP, initials(name), theme::mono(15.0, 700), alpha(rgb(hue, 0.5, 0.86), 0.75));
}

pub fn artist_grid(ui: &mut Ui, view: &mut View, artists: &[Artist], pop: bool) {
    grid(ui, artists, 176.0, vec2(22.0, 28.0), card_height, |ui, _, artist, width| {
        let url = artist_url(view, artist);
        let subtitle = tf("{} альб.", &[&artist.album_count.unwrap_or(0)]);
        let badge = artist.origin.as_ref().map(|origin| origin.peer_name.clone());
        let card = album_card(
            ui,
            view,
            url.as_deref(),
            &artist.name,
            width,
            CardOptions { artist: true, subtitle, badge, stylized: view.stylized && url.is_some(), remap: None, play: false, pop: pop.then(|| pop_delay(artist.id)) },
        );
        if card.open && artist.origin.is_none() {
            view.actions.push(Action::Open(Route::Artist(artist.id)));
        }
        let subtitle = tf("{} альб.", &[&artist.album_count.unwrap_or(0)]);
        let header = menu::Header { cover: url.as_deref(), title: &artist.name, subtitle: &subtitle, round: true };
        menu::show(&card.response, view, header, |ui, view| {
            if artist.origin.is_none() {
                menu::collection(ui, view, &Collection::Artist(artist.id));
                menu::separator(ui, view);
                if menu::item(ui, view, "artists", t("К артисту")) {
                    view.actions.push(Action::Open(Route::Artist(artist.id)));
                }
            }
            menu::find(ui, view, &artist.name, false);
        });
    });
}

#[derive(Clone, Copy, Default)]
pub struct TrackColumns {
    pub cover: bool,
    pub album: bool,
    pub header: bool,
    pub origin: bool,
}

fn equalizer(ui: &Ui, view: &View, center: Pos2) {
    for bar in 0..3 {
        let phase = (view.time / 0.9 + bar as f64 * (1.0 / 3.0)) % 1.0;
        let wave = 0.5 - 0.5 * (phase * std::f64::consts::TAU).cos();
        let height = 4.0 + 10.0 * wave as f32;
        let x = center.x - 5.5 + bar as f32 * 5.0;
        ui.painter().rect_filled(Rect::from_min_max(pos2(x, center.y + 7.0 - height), pos2(x + 3.0, center.y + 7.0)), CornerRadius::ZERO, view.palette.accent);
    }
    view.repaint.set(true);
}

pub fn track_list(ui: &mut Ui, view: &mut View, tracks: &[Track], columns: TrackColumns) {
    let width = ui.available_width();
    if columns.header {
        let (rect, _) = ui.allocate_exact_size(vec2(width, 27.0), Sense::hover());
        let color = view.palette.faint();
        let font = theme::mono(13.0, 600);
        let number = galley(ui, "#", font.clone(), color, 0.12);
        ui.painter().galley(pos2(rect.left() + 16.0 + 20.0 - number.size().x / 2.0, rect.top()), number, color);
        let title = galley(ui, t("НАЗВАНИЕ"), font, color, 0.12);
        ui.painter().galley(pos2(rect.left() + 16.0 + 40.0 + 14.0, rect.top()), title, color);
        paint_icon(ui, view, "clock", pos2(rect.right() - 16.0 - 8.0, rect.top() + 8.0), 16.0, color);
        ui.painter().line_segment([pos2(rect.left(), rect.bottom()), pos2(rect.right(), rect.bottom())], Stroke::new(1.0, view.palette.border()));
        ui.add_space(6.0 - ui.spacing().item_spacing.y);
    }
    let multi_disc = tracks.iter().map(|track| track.disc_no.unwrap_or(1)).collect::<std::collections::BTreeSet<_>>().len() > 1;
    let spacing = ui.spacing().item_spacing.y;
    for (index, track) in tracks.iter().enumerate() {
        let disc = track.disc_no.unwrap_or(1);
        if multi_disc && (index == 0 || tracks[index - 1].disc_no.unwrap_or(1) != disc) {
            let (rect, _) = ui.allocate_exact_size(vec2(width, 44.0), Sense::hover());
            ui.painter().text(pos2(rect.left() + 12.0, rect.bottom() - 6.0), Align2::LEFT_BOTTOM, tf("Диск {}", &[&disc]), theme::mono(14.0, 700), view.palette.muted());
            ui.add_space(-spacing);
        }
        let (rect, response) = ui.allocate_exact_size(vec2(width, 56.0), Sense::click());
        ui.add_space(-spacing);
        if !ui.is_rect_visible(rect) {
            continue;
        }
        let current = view.current.as_deref() == Some(track.key().as_str());
        let hovered = response.hovered();
        let hover = ui.ctx().animate_bool_with_time(response.id.with("hover"), hovered, 0.2);
        let shift = 4.0 * bezier(EASE_OUT, hover);
        let row = rect.translate(vec2(shift, 0.0));
        if current {
            ui.painter().rect_filled(row, CornerRadius::same(10), view.palette.accent_soft());
        } else if hover > 0.0 {
            ui.painter().rect_filled(row, CornerRadius::same(10), alpha(view.palette.hover(), hover));
        }
        let mut x = row.left() + 16.0;
        let center_y = row.center().y;
        let number_center = pos2(x + 20.0, center_y);
        if current && view.playing {
            equalizer(ui, view, number_center);
        } else if columns.cover {
            let cover = Rect::from_center_size(number_center, Vec2::splat(40.0));
            paint_cover(ui, view, track.cover().as_deref(), cover, 10.0, if track.album.is_empty() { &track.title } else { &track.album });
        } else {
            let number = track.track_no.unwrap_or(index as i64 + 1).to_string();
            ui.painter().text(number_center, Align2::CENTER_CENTER, number, theme::mono(15.0, 400), view.palette.muted());
        }
        x += 40.0 + 14.0;
        let right = row.right() - 16.0;
        let duration = if track.duration.unwrap_or(0.0) > 0.0 { format_duration(track.duration) } else { String::new() };
        let time = galley(ui, &duration, theme::mono(15.0, 400), view.palette.muted(), 0.0);
        ui.painter().galley(pos2(right - time.size().x, center_y - time.size().y / 2.0), time, view.palette.muted());
        let mut cursor = right - 64.0 - 14.0;
        let mut action_clicked = false;
        for (icon, kind) in [("plus", 1), ("radio", 0)] {
            if icon == "plus" || track.origin.is_none() {
                let button = Rect::from_min_size(pos2(cursor - 36.0, center_y - 18.0), Vec2::splat(36.0));
                let button_response = ui.interact(button, response.id.with(icon), Sense::click());
                if hovered || button_response.hovered() {
                    paint_icon_button(ui, view, &button_response, button, icon, 18.0, IconState::default());
                }
                if button_response.clicked() {
                    action_clicked = true;
                    if kind == 1 {
                        view.actions.push(Action::Enqueue(vec![track.clone()]));
                    } else {
                        view.actions.push(Action::Radio(track.clone()));
                    }
                }
            }
            cursor -= 36.0 + 14.0;
        }
        let youtube = track.is_youtube();
        let format = if youtube { "YT".to_string() } else { track.format.to_uppercase() };
        let (format_color, format_border) = if youtube { (DANGER, alpha(DANGER, 0.45)) } else { (view.palette.muted(), view.palette.border()) };
        let format_galley = galley(ui, &format, theme::mono(12.0, 700), format_color, 0.0);
        let format_rect = Rect::from_min_size(pos2(cursor - format_galley.size().x - 12.0, center_y - format_galley.size().y / 2.0 - 2.0), format_galley.size() + vec2(12.0, 4.0));
        ui.painter().rect_stroke(format_rect, CornerRadius::same(4), Stroke::new(1.0, format_border), StrokeKind::Inside);
        ui.painter().galley(format_rect.min + vec2(6.0, 2.0), format_galley, format_color);
        let text_right = format_rect.left() - 14.0;
        let title_color = if current { view.palette.accent } else { view.palette.text };
        let available = (text_right - x).max(40.0);
        let title = elided_spaced(ui, &track.title, theme::mono(15.0, 600), title_color, available, -0.01);
        let mut sub_text = if columns.album && !track.album.is_empty() { format!("{} · {}", track.artist, track.album) } else { track.artist.clone() };
        if columns.origin {
            if let Some(origin) = &track.origin {
                sub_text = format!("{} · {}", sub_text, origin.peer_name);
            }
        }
        let sub = elided(ui, &sub_text, theme::mono(13.0, 400), view.palette.muted(), available);
        let top = center_y - (title.size().y + sub.size().y) / 2.0;
        ui.painter().galley(pos2(x, top), title.clone(), title_color);
        ui.painter().galley(pos2(x, top + title.size().y), sub, view.palette.muted());
        let response = response.on_hover_cursor(CursorIcon::PointingHand);
        if response.clicked() && !action_clicked {
            view.actions.push(Action::Play(tracks.to_vec(), index));
        }
        track_menu(&response, view, track);
    }
    ui.add_space(spacing);
}

pub fn track_menu(response: &Response, view: &mut View, track: &Track) {
    let cover = track.cover();
    let header = menu::Header { cover: cover.as_deref(), title: &track.title, subtitle: &track.artist, round: false };
    menu::show(response, view, header, |ui, view| {
        track_menu_body(ui, view, track, true);
    });
}

pub fn track_menu_body(ui: &mut Ui, view: &mut View, track: &Track, queue_actions: bool) {
    if queue_actions {
        if menu::item(ui, view, "next", t("Играть следующим")) {
            view.actions.push(Action::PlayNext(vec![track.clone()]));
        }
        if menu::item(ui, view, "plus", t("В очередь")) {
            view.actions.push(Action::Enqueue(vec![track.clone()]));
        }
    }
    if track.origin.is_none() && menu::item(ui, view, "radio", t("Радио по треку")) {
        view.actions.push(Action::Radio(track.clone()));
    }
    if track.is_youtube() && menu::item(ui, view, "download", t("Скачать в библиотеку")) {
        view.actions.push(Action::DownloadYoutube(track.clone()));
    }
    menu::separator(ui, view);
    if let Some(origin) = &track.origin {
        if track.album_id > 0 && menu::item(ui, view, "albums", t("К альбому")) {
            view.actions.push(Action::Open(Route::PeerAlbum(origin.clone(), track.album_id)));
        }
    } else if !track.is_youtube() {
        if track.album_id > 0 && menu::item(ui, view, "albums", t("К альбому")) {
            view.actions.push(Action::Open(Route::Album(track.album_id)));
        }
        if track.album_artist_id > 0 && menu::item(ui, view, "artists", t("К артисту")) {
            view.actions.push(Action::Open(Route::Artist(track.album_artist_id)));
        }
    } else {
        if let Some(id) = &track.ytm_album_id
            && menu::item(ui, view, "albums", t("К альбому"))
        {
            view.actions.push(Action::Open(Route::YtmAlbum(id.clone())));
        }
        if let Some(id) = &track.ytm_artist_id
            && menu::item(ui, view, "artists", t("К артисту"))
        {
            view.actions.push(Action::Open(Route::YtmArtist(id.clone())));
        }
    }
    menu::find(ui, view, &menu::track_query(track), track.is_youtube());
    menu::separator(ui, view);
    menu::note(ui, view, &track.quality());
}

pub fn loading(ui: &mut Ui, view: &View, text: &str) {
    ui.add_space(8.0);
    muted(ui, view, text);
}

pub fn error(ui: &mut Ui, view: &View, message: &str) {
    notice(ui, view, message, true);
}

pub fn paint_grid(ui: &Ui, texture: egui::TextureId, rect: Rect, angle: f32, pivot: Pos2, radius: f32, tint: Color32, cells: usize, mask: &dyn Fn(Pos2) -> f32) {
    let (sin, cos) = angle.sin_cos();
    let rotate = |point: Pos2| {
        let offset = point - pivot;
        pivot + vec2(offset.x * cos - offset.y * sin, offset.x * sin + offset.y * cos)
    };
    let mut mesh = Mesh::with_texture(texture);
    let tint = egui::Rgba::from(tint);
    for y in 0..=cells {
        for x in 0..=cells {
            let fx = x as f32 / cells as f32;
            let fy = y as f32 / cells as f32;
            let local = pos2(rect.left() + rect.width() * fx, rect.top() + rect.height() * fy);
            let corner = if radius > 0.0 { rounded_alpha(local, rect, radius) } else { 1.0 };
            let position = rotate(local);
            let factor = corner * mask(position);
            mesh.vertices.push(egui::epaint::Vertex { pos: position, uv: pos2(fx, fy), color: Color32::from(tint * factor) });
        }
    }
    let row = (cells + 1) as u32;
    for y in 0..cells as u32 {
        for x in 0..cells as u32 {
            let i = y * row + x;
            mesh.add_triangle(i, i + 1, i + row + 1);
            mesh.add_triangle(i, i + row + 1, i + row);
        }
    }
    ui.painter().add(Shape::mesh(mesh));
}

pub fn bottom_aligned(ui: &mut Ui, salt: &str, size: Vec2, add: impl FnOnce(&mut Ui)) {
    let id = ui.make_persistent_id(("bottom-aligned", salt));
    let measured: f32 = ui.data(|data| data.get_temp(id)).unwrap_or(size.y);
    ui.allocate_ui_with_layout(size, egui::Layout::top_down(egui::Align::LEFT), |ui| {
        ui.set_width(size.x);
        ui.add_space((size.y - measured).max(0.0));
        let top = ui.cursor().min.y;
        add(ui);
        let height = ui.min_rect().bottom().max(ui.cursor().min.y) - top;
        let height = (ui.cursor().min.y - top).max(0.0).min(height.max(0.0));
        if (height - measured).abs() > 0.5 {
            ui.data_mut(|data| data.insert_temp(id, height));
            ui.ctx().request_repaint();
        }
    });
}
