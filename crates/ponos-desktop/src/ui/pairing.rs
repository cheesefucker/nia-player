use std::time::{Duration, Instant};

use egui::{CornerRadius, CursorIcon, Id, Pos2, Rect, Sense, Stroke, StrokeKind, Ui, pos2, vec2};
use serde_json::json;

use super::widgets::{self, Button, EASE_OUT, SPRING, bezier};
use super::{Action, View};
use crate::api::{Api, Fetch, PairingRequest, PendingPairings, PermissionChange, encode};
use crate::i18n::{t, tf};
use crate::theme::{self, alpha, mix_colors};

pub const PERMISSIONS: [&str; 4] = ["listen", "download", "upload", "delete"];

const POLL_INTERVAL: Duration = Duration::from_secs(2);
const FRAME: Duration = Duration::from_millis(16);

pub fn permission_label(permission: &str) -> &'static str {
    match permission {
        "listen" => t("Слушать"),
        "download" => t("Скачивать"),
        "upload" => t("Добавлять"),
        "delete" => t("Удалять"),
        _ => "",
    }
}

pub fn permission_hint(permission: &str) -> &'static str {
    match permission {
        "listen" => t("Видеть и слушать библиотеку"),
        "download" => t("Скачивать треки"),
        "upload" => t("Добавлять треки"),
        "delete" => t("Удалять треки"),
        _ => "",
    }
}

pub fn permission_icon(permission: &str) -> &'static str {
    match permission {
        "listen" => "headphones",
        "download" => "download",
        "upload" => "upload",
        "delete" => "trash",
        _ => "check",
    }
}

pub fn ordered(permissions: &[String]) -> Vec<String> {
    PERMISSIONS.iter().filter(|permission| permissions.iter().any(|item| item == *permission)).map(|item| item.to_string()).collect()
}

pub fn modal_frame(view: &View) -> egui::Frame {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .stroke(Stroke::new(1.0, view.palette.border()))
        .corner_radius(CornerRadius::same(22))
        .inner_margin(egui::Margin::same(28))
}

/// Время первого показа элемента: от него считаются анимации появления.
pub fn appear_start(ui: &Ui, view: &View, id: Id) -> f64 {
    ui.ctx().data_mut(|data| *data.get_temp_mut_or_insert_with(id.with("appear"), || view.time))
}

pub fn appear(ui: &Ui, view: &View, id: Id, delay: f64) -> f32 {
    let start = appear_start(ui, view, id);
    let elapsed = view.time - start - delay;
    if elapsed < 0.45 {
        ui.ctx().request_repaint_after(FRAME);
    }
    bezier(EASE_OUT, (elapsed / 0.45).clamp(0.0, 1.0) as f32)
}

/// Круглая «аватарка» устройства; у устройства в сети — мягко пульсирующее кольцо.
pub fn avatar(ui: &mut Ui, view: &mut View, size: f32, icon: &str, live: bool) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    paint_avatar(ui, view, rect.center(), size / 2.0, icon, live);
}

pub fn paint_avatar(ui: &Ui, view: &mut View, center: Pos2, radius: f32, icon: &str, live: bool) {
    let painter = ui.painter();
    if live {
        let phase = (view.time % 2.4 / 2.4) as f32;
        let ring = radius * (1.0 + 0.45 * bezier(EASE_OUT, phase));
        painter.circle_stroke(center, ring, Stroke::new(1.5, alpha(view.palette.accent, 0.5 * (1.0 - phase))));
        ui.ctx().request_repaint_after(Duration::from_millis(33));
    }
    let fill = if live { view.palette.accent_soft() } else { view.palette.hover() };
    painter.circle_filled(center, radius, fill);
    let color = if live { view.palette.accent } else { view.palette.muted() };
    widgets::paint_icon(ui, view, icon, center, radius * 0.95, color);
}

/// Бегущие круги «радара» на время поиска устройств.
pub fn radar(ui: &mut Ui, view: &mut View, size: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    let center = rect.center();
    for index in 0..3 {
        let phase = ((view.time / 1.8 + index as f64 / 3.0) % 1.0) as f32;
        let radius = size / 2.0 * bezier(EASE_OUT, phase);
        ui.painter().circle_stroke(center, radius, Stroke::new(1.5, alpha(view.palette.accent, 0.8 * (1.0 - phase))));
    }
    ui.painter().circle_filled(center, 4.0, view.palette.accent);
    ui.ctx().request_repaint_after(Duration::from_millis(33));
}

/// Плитки прав с иконками: выбранные подсвечены. Показываются только права из `available`.
pub fn permission_tiles(ui: &mut Ui, view: &mut View, id: Id, available: &[String], selected: &mut Vec<String>) -> bool {
    let mut changed = false;
    let shown: Vec<&str> = PERMISSIONS.iter().copied().filter(|permission| available.iter().any(|item| item == permission)).collect();
    if shown.is_empty() {
        return false;
    }
    let gap = 10.0;
    let width = ((ui.available_width() - gap * (shown.len() as f32 - 1.0)) / shown.len() as f32).clamp(84.0, 120.0);
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = gap;
        for permission in shown {
            let on = selected.iter().any(|item| item == permission);
            let (rect, response) = ui.allocate_exact_size(vec2(width, 84.0), Sense::click());
            let response = response.on_hover_text(permission_hint(permission)).on_hover_cursor(CursorIcon::PointingHand);
            if response.clicked() {
                if on {
                    selected.retain(|item| item != permission);
                } else {
                    selected.push(permission.to_string());
                }
                *selected = ordered(selected);
                changed = true;
            }
            let amount = ui.ctx().animate_bool_with_time(id.with(permission), on, 0.25);
            let hover = ui.ctx().animate_bool_with_time(id.with(permission).with("hover"), response.hovered(), 0.15);
            let pressed = if response.is_pointer_button_down_on() { 0.97 } else { 1.0 };
            let tile = Rect::from_center_size(rect.center(), rect.size() * pressed);
            let base = mix_colors(view.palette.elevated(), view.palette.hover(), 0.4 + 0.6 * hover);
            let fill = mix_colors(base, theme::over(view.palette.accent_soft(), view.palette.elevated()), amount);
            let stroke = mix_colors(view.palette.border(), view.palette.accent_line(), amount);
            ui.painter().rect(tile, CornerRadius::same(14), fill, Stroke::new(1.0, stroke), StrokeKind::Inside);
            let icon_color = mix_colors(view.palette.muted(), view.palette.accent, amount);
            let lift = 3.0 * bezier(SPRING, amount);
            widgets::paint_icon_scaled(ui, view, permission_icon(permission), pos2(tile.center().x, tile.top() + 30.0 - lift), 24.0, 1.0 + 0.08 * amount, 0.0, icon_color);
            let label_color = mix_colors(view.palette.muted(), view.palette.text, amount);
            let galley = widgets::galley(ui, permission_label(permission), theme::mono(13.0, 600), label_color, 0.0);
            ui.painter().galley(pos2(tile.center().x - galley.size().x / 2.0, tile.bottom() - 28.0), galley, label_color);
            if amount > 0.01 {
                let badge = pos2(tile.right() - 14.0, tile.top() + 14.0);
                ui.painter().circle_filled(badge, 7.0 * bezier(SPRING, amount), view.palette.accent);
                widgets::paint_icon(ui, view, "check", badge, 10.0 * amount, view.palette.on_accent);
            }
        }
    });
    changed
}

/// Компактные иконки прав в карточке устройства. Возвращает право, по которому кликнули.
pub fn permission_icons(ui: &mut Ui, view: &mut View, id: Id, permissions: &[String], pending: &[String]) -> Option<String> {
    let mut clicked = None;
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        for permission in PERMISSIONS {
            let on = permissions.iter().any(|item| item == permission);
            let waiting = !on && pending.iter().any(|item| item == permission);
            let (rect, response) = ui.allocate_exact_size(vec2(34.0, 34.0), Sense::click());
            let hint = if waiting {
                tf("{} — ждёт подтверждения", &[&permission_hint(permission)])
            } else if on {
                tf("{} — нажмите, чтобы отозвать", &[&permission_hint(permission)])
            } else {
                tf("{} — нажмите, чтобы предложить", &[&permission_hint(permission)])
            };
            let response = response.on_hover_text(hint).on_hover_cursor(CursorIcon::PointingHand);
            if response.clicked() {
                clicked = Some(permission.to_string());
            }
            let amount = ui.ctx().animate_bool_with_time(id.with(permission), on, 0.25);
            let hover = ui.ctx().animate_bool_with_time(id.with(permission).with("hover"), response.hovered(), 0.15);
            let center = rect.center();
            let mut fill = alpha(view.palette.hover(), hover * (1.0 - amount));
            let mut color = mix_colors(view.palette.faint(), view.palette.accent, amount);
            if waiting {
                let pulse = ((view.time * std::f64::consts::PI).sin() as f32 * 0.5 + 0.5) * 0.6 + 0.25;
                color = alpha(view.palette.accent, pulse);
                ui.painter().circle_stroke(center, 15.0, Stroke::new(1.0, alpha(view.palette.accent, pulse * 0.6)));
                ui.ctx().request_repaint_after(Duration::from_millis(33));
            }
            fill = mix_colors(fill, view.palette.accent_soft(), amount);
            ui.painter().circle_filled(center, 16.0 * (1.0 + 0.05 * hover), fill);
            widgets::paint_icon(ui, view, permission_icon(permission), center, 18.0, color);
        }
    });
    clicked
}

/// Код сверки крупными цифрами в ячейках, цифры появляются по очереди.
pub fn code_block(ui: &mut Ui, view: &mut View, code: &str) {
    widgets::small(ui, view, t("Код должен совпасть на обоих устройствах"));
    ui.add_space(8.0);
    let id = Id::unique(("pairing-code", code));
    let start = appear_start(ui, view, id);
    let cell = vec2(46.0, 58.0);
    let gap = 8.0;
    let width = cell.x * 6.0 + gap * 5.0 + 14.0;
    let (rect, _) = ui.allocate_exact_size(vec2(width, cell.y), Sense::hover());
    for (index, digit) in code.chars().take(6).enumerate() {
        let shift = if index >= 3 { 14.0 } else { 0.0 };
        let left = rect.left() + index as f32 * (cell.x + gap) + shift;
        let elapsed = view.time - start - index as f64 * 0.07;
        let amount = bezier(SPRING, (elapsed / 0.4).clamp(0.0, 1.0) as f32);
        if elapsed < 0.4 {
            ui.ctx().request_repaint_after(FRAME);
        }
        let box_rect = Rect::from_min_size(pos2(left, rect.top() + 10.0 * (1.0 - amount)), cell);
        ui.painter().rect(box_rect, CornerRadius::same(12), view.palette.accent_soft(), Stroke::new(1.0, alpha(view.palette.accent_line(), amount)), StrokeKind::Inside);
        let color = alpha(view.palette.accent, amount.clamp(0.0, 1.0));
        let galley = widgets::galley(ui, &digit.to_string(), theme::mono(32.0, 700), color, 0.0);
        ui.painter().galley(box_rect.center() - galley.size() / 2.0, galley, color);
    }
    ui.add_space(14.0);
}

/// Три точки «ожидания».
pub fn waiting_dots(ui: &mut Ui, view: &View, text: &str) {
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        widgets::label(ui, text, theme::mono(15.0, 500), view.palette.muted());
        let (rect, _) = ui.allocate_exact_size(vec2(30.0, 16.0), Sense::hover());
        for index in 0..3 {
            let phase = ((view.time * 1.6 - index as f64 * 0.2) % 1.0) as f32;
            let lift = (phase * std::f32::consts::PI).sin().max(0.0);
            let center = pos2(rect.left() + 5.0 + index as f32 * 9.0, rect.center().y + 2.0 - 4.0 * lift);
            ui.painter().circle_filled(center, 2.5, alpha(view.palette.accent, 0.4 + 0.6 * lift));
        }
        ui.ctx().request_repaint_after(Duration::from_millis(33));
    });
}

pub fn dialog_header(ui: &mut Ui, view: &mut View, eyebrow: &str, name: &str, live: bool) {
    dialog_header_icon(ui, view, "peer", eyebrow, name, live);
}

pub fn dialog_header_icon(ui: &mut Ui, view: &mut View, icon: &str, eyebrow: &str, name: &str, live: bool) {
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 14.0;
        avatar(ui, view, 52.0, icon, live);
        ui.vertical(|ui| {
            ui.spacing_mut().item_spacing.y = 2.0;
            widgets::eyebrow(ui, view, eyebrow);
            widgets::label(ui, name, theme::mono(20.0, 700), view.palette.text);
        });
    });
    ui.add_space(18.0);
}

enum Decision {
    Accept,
    Reject,
}

pub struct Inbox {
    fetch: Option<Fetch<PendingPairings>>,
    polled: Instant,
    handled: Vec<String>,
    current: String,
    grant: Vec<String>,
}

impl Inbox {
    pub fn new() -> Inbox {
        Inbox { fetch: None, polled: Instant::now(), handled: Vec::new(), current: String::new(), grant: Vec::new() }
    }

    fn poll(&mut self, ctx: &egui::Context, api: &Api) {
        if self.fetch.as_ref().is_some_and(Fetch::is_busy) || (self.fetch.is_some() && self.polled.elapsed() < POLL_INTERVAL) {
            return;
        }
        self.polled = Instant::now();
        let api = api.clone();
        match &self.fetch {
            Some(fetch) => fetch.reload(ctx, move || api.get("/api/pair/pending")),
            None => self.fetch = Some(Fetch::spawn(ctx, move || api.get("/api/pair/pending"))),
        }
    }

    pub fn show(&mut self, ctx: &egui::Context, view: &mut View) {
        self.poll(ctx, view.api);
        ctx.request_repaint_after(POLL_INTERVAL);
        let Some(pending) = self.fetch.as_ref().and_then(Fetch::get) else {
            return;
        };
        if let Some(request) = pending.requests.iter().find(|request| !self.handled.contains(&request.request_id)) {
            self.show_request(ctx, view, request.clone());
            return;
        }
        if let Some(change) = pending.changes.iter().find(|change| !self.handled.contains(&change_key(change))) {
            self.show_change(ctx, view, change.clone());
        }
    }

    fn select(&mut self, key: &str, initial: &[String]) {
        if self.current != key {
            self.current = key.to_string();
            self.grant = ordered(initial);
        }
    }

    fn show_request(&mut self, ctx: &egui::Context, view: &mut View, request: PairingRequest) {
        self.select(&request.request_id, &request.offered);
        let mut decision: Option<Decision> = None;
        egui::Modal::new(Id::unique("pairing-inbox")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(480.0);
            dialog_header(ui, view, t("Запрос на спаривание"), &request.name, true);
            code_block(ui, view, &request.code);
            if request.offered.is_empty() {
                widgets::small(ui, view, t("Устройство не предлагает общих прав — останется только связь."));
            } else {
                widgets::label(ui, t("Общий доступ"), theme::mono(15.0, 700), view.palette.text);
                widgets::small(ui, view, t("Одинаков для обоих устройств — снимите лишнее"));
                ui.add_space(10.0);
                permission_tiles(ui, view, Id::unique(("inbox-tiles", &request.request_id)), &request.offered, &mut self.grant);
            }
            ui.add_space(20.0);
            decision = buttons(ui, view, t("Спарить"));
        });
        let Some(decision) = decision else {
            return;
        };
        self.handled.push(request.request_id.clone());
        let accepted = matches!(decision, Decision::Accept);
        let grant = self.grant.clone();
        let name = request.name.clone();
        let path = format!("/api/pair/pending/{}/{}", encode(&request.request_id), if accepted { "accept" } else { "reject" });
        view.actions.push(Action::Background(Box::new(move |api: &Api| {
            api.post::<serde_json::Value>(&path, Some(json!({"grant": grant})))?;
            Ok(if accepted { tf("Устройство {} спарено", &[&name]) } else { tf("Запрос от {} отклонён", &[&name]) })
        })));
    }

    fn show_change(&mut self, ctx: &egui::Context, view: &mut View, change: PermissionChange) {
        let key = change_key(&change);
        self.select(&key, &change.offered);
        let mut decision: Option<Decision> = None;
        egui::Modal::new(Id::unique("pairing-change")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(480.0);
            dialog_header(ui, view, t("Новые права"), &change.name, true);
            widgets::muted(ui, view, t("Устройство предлагает изменить общий доступ:"));
            ui.add_space(12.0);
            permission_tiles(ui, view, Id::unique(("change-tiles", &key)), &change.offered, &mut self.grant);
            ui.add_space(20.0);
            decision = buttons(ui, view, t("Принять"));
        });
        let Some(decision) = decision else {
            return;
        };
        self.handled.push(key);
        let name = change.name.clone();
        let (path, body) = match decision {
            Decision::Accept => (format!("/api/pair/devices/{}/permissions", encode(&change.id)), Some(json!({"permissions": self.grant}))),
            Decision::Reject => (format!("/api/pair/devices/{}/offer/reject", encode(&change.id)), None),
        };
        let accepted = matches!(decision, Decision::Accept);
        view.actions.push(Action::Background(Box::new(move |api: &Api| {
            api.post::<serde_json::Value>(&path, body)?;
            Ok(if accepted { tf("Права с {} обновлены", &[&name]) } else { tf("Предложение {} отклонено", &[&name]) })
        })));
    }
}

fn change_key(change: &PermissionChange) -> String {
    format!("change:{}:{}", change.id, change.offered.join(","))
}

fn buttons(ui: &mut Ui, view: &mut View, accept: &str) -> Option<Decision> {
    let mut decision = None;
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
        if Button::new(Some("check"), accept).accent().show(ui, view).clicked() {
            decision = Some(Decision::Accept);
        }
        if Button::new(Some("close"), t("Отклонить")).show(ui, view).clicked() {
            decision = Some(Decision::Reject);
        }
    });
    decision
}
