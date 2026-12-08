use std::net::UdpSocket;
use std::time::{Duration, Instant};

use egui::{Align, CornerRadius, Id, Layout, Stroke, Ui, vec2};
use serde::Deserialize;
use serde_json::json;

use super::pages::switch_row;
use super::pairing::{self, appear, avatar, code_block, dialog_header, dialog_header_icon, modal_frame, ordered, permission_icons, permission_tiles, radar, waiting_dots};
use super::widgets::{self, Button, GridOptions, IconState, SPRING, bezier};
use super::{Action, Route, View};
use crate::api::{Album, Api, Fetch, NearbyDevice, OutgoingPairings, PeerInfo, PeerOrigin, PeersData, SyncPreview, encode, format_bytes};
use crate::i18n::{t, tf, tm, tn};
use crate::theme::{self, DANGER};

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
struct StartedPairing {
    pairing_id: String,
    code: String,
    name: String,
}

enum Stage {
    Choose,
    Starting(Fetch<StartedPairing>),
    Waiting { started: StartedPairing, status: Fetch<OutgoingPairings>, polled: Instant },
    Finished(String, Option<String>, f64),
}

struct OutgoingDialog {
    name: String,
    url: String,
    grant: Vec<String>,
    stage: Stage,
}

struct SyncConfirm {
    id: String,
    name: String,
    preview: Fetch<SyncPreview>,
}

pub struct PeersPage {
    data: Fetch<PeersData>,
    refreshing: bool,
    polled: Instant,
    address: Option<String>,
    dialog: Option<OutgoingDialog>,
    unpairing: Option<String>,
    sync_confirm: Option<SyncConfirm>,
    manual_url: String,
    manual_open: bool,
    advanced: bool,
}

fn card_frame(view: &View) -> egui::Frame {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .stroke(Stroke::new(1.0, view.palette.border()))
        .corner_radius(CornerRadius::same(18))
        .inner_margin(egui::Margin::same(18))
}

/// Плавное появление блока: прозрачность и небольшой сдвиг снизу вверх.
fn appearing(ui: &mut Ui, view: &mut View, id: Id, delay: f64, add: impl FnOnce(&mut Ui, &mut View)) {
    let amount = appear(ui, view, id, delay);
    ui.scope(|ui| {
        ui.multiply_opacity(amount);
        ui.add_space(12.0 * (1.0 - amount));
        add(ui, view);
    });
}

impl PeersPage {
    pub fn new(ctx: &egui::Context, api: &Api) -> PeersPage {
        let api = api.clone();
        PeersPage {
            data: Fetch::spawn(ctx, move || api.get("/api/peers")),
            refreshing: false,
            polled: Instant::now(),
            address: lan_address(),
            dialog: None,
            unpairing: None,
            sync_confirm: None,
            manual_url: String::new(),
            manual_open: false,
            advanced: false,
        }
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

    fn post(api: &Api, path: String, body: Option<serde_json::Value>) {
        let api = api.clone();
        std::thread::spawn(move || {
            if let Err(error) = api.post::<serde_json::Value>(&path, body) {
                log::warn!("peers: POST {path}: {error:#}");
            }
        });
    }

    fn search(&mut self, ctx: &egui::Context, api: &Api) {
        self.refreshing = true;
        Self::post(api, "/api/peers/refresh".to_string(), None);
        self.reload(ctx, api, Duration::from_secs(4));
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        if self.refreshing && !self.data.is_busy() && self.polled.elapsed() > Duration::from_secs(4) {
            self.refreshing = false;
        }
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let data = self.data.get();
        let count = data.as_ref().map(|data| data.devices.len());
        let network = !view.backend_embedded || view.running.lan_access;
        let mut search_clicked = false;
        ui.horizontal(|ui| {
            widgets::h1(ui, view, t("Устройства"), count.filter(|count| *count > 0));
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let label = if self.refreshing { t("Ищу…") } else { t("Найти") };
                if network && Button::new(Some("search"), label).accent().enabled(!self.refreshing).show(ui, view).clicked() {
                    search_clicked = true;
                }
            });
        });
        if search_clicked {
            self.search(&ctx, &api);
        }
        ui.add_space(8.0);
        self.this_device(ui, view, data.as_ref());
        let Some(data) = data else {
            match self.data.error() {
                Some(error) => widgets::error(ui, view, &error),
                None => widgets::loading(ui, view, t("Загружаю устройства…")),
            }
            return;
        };
        let busy = data.devices.iter().any(|peer| peer.sync_state.running || peer.proposed.is_some()) || self.dialog.is_some();
        let interval = if busy { Duration::from_secs(2) } else { Duration::from_secs(8) };
        if !self.data.is_busy() && self.polled.elapsed() >= interval {
            self.reload(&ctx, &api, Duration::ZERO);
        }
        ui.ctx().request_repaint_after(interval);
        self.outgoing_dialog(&ctx, view);
        self.sync_dialog(&ctx, view);
        if !network {
            return;
        }
        if data.devices.is_empty() {
            self.empty(ui, view);
        } else {
            widgets::h2(ui, view, t("Мои устройства"));
            for (index, peer) in data.devices.iter().enumerate() {
                appearing(ui, view, Id::unique(("peer-card", &peer.id)), index as f64 * 0.05, |ui, view| self.peer_card(ui, view, peer));
                ui.add_space(10.0);
            }
        }
        self.nearby(ui, view, &data.nearby);
        ui.add_space(30.0);
    }

    fn empty(&mut self, ui: &mut Ui, view: &mut View) {
        appearing(ui, view, Id::unique("peers-empty"), 0.0, |ui, view| {
            ui.add_space(18.0);
            ui.vertical_centered(|ui| {
                avatar(ui, view, 72.0, "link", false);
                ui.add_space(12.0);
                widgets::label(ui, t("Пока ни одного устройства"), theme::mono(17.0, 700), view.palette.text);
                widgets::small(ui, view, t("Найдите телефон или компьютер рядом и подключите его"));
            });
            ui.add_space(8.0);
        });
    }

    fn this_device(&mut self, ui: &mut Ui, view: &mut View, data: Option<&PeersData>) {
        let name = data.map(|data| data.own_name.clone()).filter(|name| !name.is_empty()).unwrap_or_else(|| {
            hostname::get().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
        });
        let address = self.address.clone();
        let sharing_now = view.running.lan_access;
        appearing(ui, view, Id::unique("this-device"), 0.0, |ui, view| {
            card_frame(view).show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 16.0;
                    avatar(ui, view, 56.0, "wifi", view.backend_embedded && sharing_now);
                    ui.vertical(|ui| {
                        ui.spacing_mut().item_spacing.y = 3.0;
                        widgets::label(ui, &name, theme::mono(19.0, 700), view.palette.text);
                        let line = match (view.backend_embedded, sharing_now, &address) {
                            (false, _, _) => view.api.base(),
                            (true, true, Some(address)) => tf("виден в сети · {}:{}", &[address, &view.running.port]),
                            (true, true, None) => t("виден в сети").to_string(),
                            (true, false, _) => t("скрыт от других устройств").to_string(),
                        };
                        widgets::small(ui, view, &line);
                    });
                    if view.backend_embedded {
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            let mut sharing = view.config.lan_access;
                            if widgets::switch(ui, view, &mut sharing).on_hover_text(t("Участвовать в сети устройств")).changed() {
                                view.config.lan_access = sharing;
                                if let Err(error) = view.config.save() {
                                    view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error])));
                                }
                            }
                        });
                    }
                });
                if !view.backend_embedded {
                    return;
                }
                if view.config.needs_restart(view.running) {
                    ui.add_space(12.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 12.0;
                        widgets::small(ui, view, t("Применится после перезапуска"));
                        if Button::new(Some("repeat"), t("Перезапустить")).accent().show(ui, view).clicked() {
                            view.actions.push(Action::Restart);
                        }
                    });
                }
                ui.add_space(10.0);
                let label = if self.advanced { t("Скрыть дополнительное") } else { t("Дополнительно") };
                if widgets::link(ui, label, theme::mono(13.0, 500), view.palette.muted(), view.palette.text).clicked() {
                    self.advanced = !self.advanced;
                }
                let open = ui.ctx().animate_bool_with_time(Id::unique("devices-advanced"), self.advanced, 0.25);
                if open > 0.0 {
                    ui.scope(|ui| {
                        ui.multiply_opacity(open);
                        ui.add_space(10.0);
                        let mut lan_open = view.config.lan_open;
                        if switch_row(ui, view, &mut lan_open, t("Открытый доступ"), t("Пускать всех в сети без спаривания. Только для своей сети.")) {
                            view.config.lan_open = lan_open;
                            if let Err(error) = view.config.save() {
                                view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error])));
                            }
                        }
                    });
                }
            });
        });
    }

    fn nearby(&mut self, ui: &mut Ui, view: &mut View, nearby: &[NearbyDevice]) {
        ui.add_space(14.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 10.0;
            widgets::h2_inline(ui, view, t("Рядом"));
            if self.refreshing {
                radar(ui, view, 22.0);
            }
        });
        ui.add_space(6.0);
        let mut connect: Option<(String, String)> = None;
        if nearby.is_empty() {
            let text = if self.refreshing { t("Ищу устройства в сети…") } else { t("Никого не видно. На другом устройстве должен быть открыт ponos.") };
            widgets::small(ui, view, text);
        }
        for (index, device) in nearby.iter().enumerate() {
            appearing(ui, view, Id::unique(("nearby", &device.base_url)), index as f64 * 0.05, |ui, view| {
                card_frame(view).inner_margin(egui::Margin::symmetric(16, 12)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 14.0;
                        avatar(ui, view, 40.0, "peer", false);
                        ui.vertical(|ui| {
                            ui.spacing_mut().item_spacing.y = 2.0;
                            widgets::label(ui, &device.name, theme::mono(16.0, 700), view.palette.text);
                            let hint = if device.pairable { t("готово к подключению") } else { t("старая версия — обновите ponos") };
                            widgets::small(ui, view, hint);
                        });
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            if Button::new(Some("link"), t("Подключить")).accent().enabled(device.pairable).show(ui, view).clicked() {
                                connect = Some((device.name.clone(), device.base_url.clone()));
                            }
                        });
                    });
                });
            });
            ui.add_space(8.0);
        }
        ui.add_space(8.0);
        let label = if self.manual_open { t("Скрыть") } else { t("Подключить по адресу") };
        if widgets::link(ui, label, theme::mono(13.0, 500), view.palette.muted(), view.palette.text).clicked() {
            self.manual_open = !self.manual_open;
        }
        if self.manual_open {
            ui.add_space(8.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                widgets::input(ui, view, &mut self.manual_url, "192.168.1.20:8765", 260.0, true, false);
                let valid = !self.manual_url.trim().is_empty();
                if Button::new(Some("link"), t("Подключить")).enabled(valid).show(ui, view).clicked() {
                    let raw = self.manual_url.trim().trim_end_matches('/').to_string();
                    let with_scheme = if raw.starts_with("http://") || raw.starts_with("https://") { raw } else { format!("http://{raw}") };
                    let url = if with_scheme.rsplit_once(':').is_some_and(|(head, tail)| head.contains("//") && tail.chars().all(|ch| ch.is_ascii_digit())) {
                        with_scheme
                    } else {
                        format!("{with_scheme}:8765")
                    };
                    connect = Some((url.clone(), url));
                }
            });
        }
        if let Some((name, url)) = connect {
            self.dialog = Some(OutgoingDialog { name, url, grant: vec!["listen".to_string(), "download".to_string()], stage: Stage::Choose });
        }
    }

    fn outgoing_dialog(&mut self, ctx: &egui::Context, view: &mut View) {
        let Some(dialog) = &mut self.dialog else {
            return;
        };
        advance(dialog, ctx, view);
        let mut close = false;
        let mut start = false;
        egui::Modal::new(Id::unique("pairing-outgoing")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(480.0);
            let waiting = matches!(dialog.stage, Stage::Waiting { .. });
            dialog_header(ui, view, t("Подключение"), &dialog.name, waiting);
            match &dialog.stage {
                Stage::Choose => {
                    widgets::label(ui, t("Общий доступ"), theme::mono(15.0, 700), view.palette.text);
                    widgets::small(ui, view, t("Одинаков для обоих устройств"));
                    ui.add_space(10.0);
                    let all: Vec<String> = pairing::PERMISSIONS.iter().map(|item| item.to_string()).collect();
                    permission_tiles(ui, view, Id::unique(("outgoing-tiles", &dialog.url)), &all, &mut dialog.grant);
                    ui.add_space(20.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
                        if Button::new(Some("link"), t("Отправить запрос")).accent().show(ui, view).clicked() {
                            start = true;
                        }
                        if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                            close = true;
                        }
                    });
                }
                Stage::Starting(_) => {
                    waiting_dots(ui, view, t("Связываюсь с устройством"));
                }
                Stage::Waiting { started, .. } => {
                    let code = started.code.clone();
                    code_block(ui, view, &code);
                    waiting_dots(ui, view, t("Подтвердите на другом устройстве"));
                    ui.add_space(16.0);
                    if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                        close = true;
                    }
                }
                Stage::Finished(state, error, at) => {
                    let (text, failed) = match state.as_str() {
                        "accepted" => (t("Готово, устройства связаны").to_string(), false),
                        "rejected" => (t("Запрос отклонён").to_string(), true),
                        "expired" => (t("Время ожидания вышло").to_string(), true),
                        _ => (error.as_deref().map(tm).unwrap_or_else(|| t("Не удалось подключиться").to_string()), true),
                    };
                    let amount = bezier(SPRING, ((view.time - at) / 0.5).clamp(0.0, 1.0) as f32);
                    if view.time - at < 0.5 {
                        ui.ctx().request_repaint_after(Duration::from_millis(16));
                    }
                    ui.vertical_centered(|ui| {
                        let (rect, _) = ui.allocate_exact_size(vec2(64.0, 64.0), egui::Sense::hover());
                        let color = if failed { DANGER } else { view.palette.accent };
                        ui.painter().circle_filled(rect.center(), 30.0 * amount, theme::alpha(color, 0.18));
                        widgets::paint_icon_scaled(ui, view, if failed { "close" } else { "check" }, rect.center(), 30.0, amount, 0.0, color);
                        ui.add_space(10.0);
                        widgets::label(ui, &text, theme::mono(16.0, 600), view.palette.text);
                    });
                    ui.add_space(16.0);
                    ui.vertical_centered(|ui| {
                        if Button::new(Some("check"), t("Закрыть")).accent().show(ui, view).clicked() {
                            close = true;
                        }
                    });
                }
            }
        });
        if start {
            let api = view.api.clone();
            let body = json!({"url": dialog.url, "grant": dialog.grant});
            dialog.stage = Stage::Starting(Fetch::spawn(ctx, move || api.post("/api/pair/start", Some(body))));
        }
        if close {
            if let Stage::Waiting { started, .. } = &dialog.stage {
                Self::post(view.api, format!("/api/pair/outgoing/{}/dismiss", encode(&started.pairing_id)), None);
            }
            self.dialog = None;
            self.reload(ctx, view.api, Duration::from_millis(300));
        }
    }

    fn sync_dialog(&mut self, ctx: &egui::Context, view: &mut View) {
        let Some(confirm) = &self.sync_confirm else {
            return;
        };
        let mut close = false;
        let mut start = false;
        egui::Modal::new(Id::unique("sync-confirm")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(460.0);
            dialog_header_icon(ui, view, "sync", t("Синхронизация"), &confirm.name, true);
            widgets::label(ui, &tf("Всё, чего нет на этом компьютере, скачается с {}. Новые треки будут докачиваться сами, пока синхронизация включена.", &[&confirm.name]), theme::mono(14.0, 400), view.palette.muted());
            ui.add_space(18.0);
            let preview = confirm.preview.get();
            egui::Frame::new().fill(view.palette.accent_soft()).corner_radius(CornerRadius::same(14)).inner_margin(egui::Margin::symmetric(18, 14)).show(ui, |ui| {
                ui.set_width(ui.available_width());
                match (&preview, confirm.preview.error()) {
                    (Some(preview), _) if preview.tracks == 0 => {
                        widgets::label(ui, t("Всё уже есть здесь"), theme::mono(18.0, 700), view.palette.accent);
                        widgets::small(ui, view, t("Будут скачиваться только новые треки"));
                    }
                    (Some(preview), _) => {
                        widgets::label(ui, &tn("{} треков", preview.tracks), theme::mono(24.0, 700), view.palette.accent);
                        widgets::small(ui, view, &tf("≈ {} на диске", &[&format_bytes(Some(preview.bytes as f64))]));
                    }
                    (None, Some(error)) => {
                        widgets::label(ui, &tm(&error), theme::mono(14.0, 500), DANGER);
                    }
                    (None, None) => waiting_dots(ui, view, t("Считаю, что скачать")),
                }
            });
            ui.add_space(20.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                let ready = preview.is_some();
                if Button::new(Some("download"), t("Синхронизировать")).accent().enabled(ready).show(ui, view).clicked() {
                    start = true;
                }
                if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                    close = true;
                }
            });
        });
        if start {
            let id = encode(&confirm.id);
            Self::post(view.api, format!("/api/peers/{id}/sync?enabled=true"), None);
            close = true;
        }
        if close {
            self.sync_confirm = None;
            self.reload(ctx, view.api, Duration::from_millis(500));
        }
    }

    fn peer_card(&mut self, ui: &mut Ui, view: &mut View, peer: &PeerInfo) {
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let mut toggled: Option<bool> = None;
        let mut new_permissions: Option<Vec<String>> = None;
        let mut reject_offer = false;
        let mut unpair = false;
        let mut stop = false;
        let confirming = self.unpairing.as_deref() == Some(peer.id.as_str());
        let mut toggle_confirm = false;
        let online = peer.online;
        let state = &peer.sync_state;
        card_frame(view).show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 14.0;
                avatar(ui, view, 48.0, "peer", online);
                ui.vertical(|ui| {
                    ui.spacing_mut().item_spacing.y = 3.0;
                    widgets::label(ui, &peer.name, theme::mono(17.0, 700), view.palette.text);
                    let status = if online {
                        if peer.library { tf("в сети · {}", &[&tn("{} треков", peer.track_count.max(0) as u64)]) } else { t("в сети").to_string() }
                    } else if peer.last_seen > 0 {
                        tf("был в сети {}", &[&format_time(peer.last_seen as u64)])
                    } else {
                        t("не в сети").to_string()
                    };
                    widgets::label(ui, &status, theme::mono(13.0, 500), if online { view.palette.accent } else { view.palette.muted() });
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ui.spacing_mut().item_spacing.x = 4.0;
                    if widgets::icon_button(ui, view, "unlink", 18.0, IconState { on: confirming, ..Default::default() }).on_hover_text(t("Разорвать пару")).clicked() {
                        toggle_confirm = true;
                    }
                    if peer.can("download") {
                        let state_icon = IconState { on: peer.sync, busy: state.running, ..Default::default() };
                        let hint = if peer.sync { t("Синхронизация включена") } else { t("Синхронизация выключена") };
                        if widgets::icon_button(ui, view, "sync", 18.0, state_icon).on_hover_text(hint).clicked() {
                            toggled = Some(!peer.sync);
                        }
                    }
                    if peer.can("listen") && peer.library {
                        if widgets::icon_button(ui, view, "albums", 18.0, IconState::default()).on_hover_text(t("Библиотека устройства")).clicked() {
                            let origin = PeerOrigin { peer_id: peer.id.clone(), peer_name: peer.name.clone(), url: peer.base_url.clone(), auth: String::new() };
                            view.actions.push(Action::Open(Route::PeerLibrary(origin)));
                        }
                    }
                });
            });
            ui.add_space(12.0);
            let pending: Vec<String> = peer.proposed.clone().unwrap_or_default();
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                if let Some(permission) = permission_icons(ui, view, Id::unique(("peer-permissions", &peer.id)), &peer.permissions, &pending) {
                    let base = peer.proposed.clone().unwrap_or_else(|| peer.permissions.clone());
                    let mut next: Vec<String> = base.into_iter().filter(|item| *item != permission).collect();
                    let had = peer.permissions.contains(&permission) || pending.contains(&permission);
                    if !had {
                        next.push(permission.clone());
                    }
                    new_permissions = Some(ordered(&next));
                }
                if peer.proposed.is_some() {
                    widgets::small(ui, view, t("ждёт подтверждения"));
                }
            });
            if let Some(offered) = &peer.offered {
                ui.add_space(12.0);
                egui::Frame::new().fill(view.palette.accent_soft()).corner_radius(CornerRadius::same(12)).inner_margin(egui::Margin::symmetric(14, 10)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 8.0;
                        widgets::label(ui, t("Предлагает:"), theme::mono(14.0, 600), view.palette.accent);
                        for permission in pairing::PERMISSIONS.iter().filter(|permission| offered.iter().any(|item| item == *permission)) {
                            let (rect, _) = ui.allocate_exact_size(vec2(22.0, 22.0), egui::Sense::hover());
                            widgets::paint_icon(ui, view, pairing::permission_icon(permission), rect.center(), 18.0, view.palette.accent);
                        }
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            ui.spacing_mut().item_spacing.x = 8.0;
                            if Button::new(Some("close"), t("Нет")).show(ui, view).clicked() {
                                reject_offer = true;
                            }
                            if Button::new(Some("check"), t("Принять")).accent().show(ui, view).clicked() {
                                new_permissions = Some(ordered(offered));
                            }
                        });
                    });
                });
            }
            if state.running {
                ui.add_space(12.0);
                let fraction = if state.total > 0 { state.done as f32 / state.total as f32 } else { 0.0 };
                let template = match state.mode.as_str() {
                    "push" => t("Отправляю «{}» — {} из {}"),
                    "delete" => t("Удаляю «{}» — {} из {}"),
                    _ => t("Скачиваю «{}» — {} из {}"),
                };
                ui.horizontal(|ui| {
                    widgets::label(ui, &tf(template, &[&state.current, &(state.done + 1).min(state.total), &state.total]), theme::mono(13.0, 500), view.palette.accent);
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if Button::new(Some("close"), t("Остановить")).show(ui, view).clicked() {
                            stop = true;
                        }
                    });
                });
                ui.add_space(6.0);
                let shown = ui.ctx().animate_value_with_time(Id::unique(("sync-bar", &peer.id)), fraction, 0.4);
                widgets::bar(ui, view, shown, ui.available_width());
            }
            if !state.running && state.cancelled {
                ui.add_space(10.0);
                let summary = match state.mode.as_str() {
                    "push" => tf("Остановлено — отправлено {} из {}", &[&state.downloaded, &state.total]),
                    "delete" => tf("Остановлено — удалено {} из {}", &[&state.downloaded, &state.total]),
                    _ => tf("Остановлено — скачано {} из {}", &[&state.downloaded, &state.total]),
                };
                widgets::small(ui, view, &summary);
            }
            let error = peer.last_error.clone().or_else(|| if state.running { None } else { state.last_error.clone() });
            if let (true, Some(error)) = (online, error) {
                ui.add_space(8.0);
                widgets::label(ui, &tm(&error), theme::mono(13.0, 400), DANGER);
            }
            if confirming {
                ui.add_space(12.0);
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 10.0;
                    widgets::label(ui, t("Разорвать пару?"), theme::mono(14.0, 600), view.palette.text);
                    if Button::new(Some("unlink"), t("Разорвать")).accent().show(ui, view).clicked() {
                        unpair = true;
                    }
                    if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                        toggle_confirm = true;
                    }
                });
            }
        });
        if toggle_confirm {
            self.unpairing = if confirming { None } else { Some(peer.id.clone()) };
        }
        if let Some(permissions) = new_permissions {
            let adds = permissions.iter().any(|item| !peer.permissions.contains(item));
            Self::post(&api, format!("/api/pair/devices/{}/permissions", encode(&peer.id)), Some(json!({"permissions": permissions})));
            if adds && peer.offered.is_none() {
                view.actions.push(Action::Toast(tf("Предложение отправлено — права появятся, когда {} согласится", &[&peer.name])));
            }
            self.reload(&ctx, &api, Duration::from_millis(400));
        }
        if reject_offer {
            Self::post(&api, format!("/api/pair/devices/{}/offer/reject", encode(&peer.id)), None);
            self.reload(&ctx, &api, Duration::from_millis(400));
        }
        if unpair {
            self.unpairing = None;
            Self::post(&api, format!("/api/pair/devices/{}/remove", encode(&peer.id)), None);
            view.actions.push(Action::Toast(tf("Пара с {} разорвана", &[&peer.name])));
            self.reload(&ctx, &api, Duration::from_millis(1500));
        }
        if stop {
            Self::post(&api, format!("/api/peers/{}/cancel", encode(&peer.id)), None);
            view.actions.push(Action::Toast(t("Останавливаю…").to_string()));
            self.reload(&ctx, &api, Duration::from_millis(600));
        }
        match toggled {
            Some(true) => {
                let preview_api = api.clone();
                let path = format!("/api/peers/{}/preview", encode(&peer.id));
                self.sync_confirm = Some(SyncConfirm { id: peer.id.clone(), name: peer.name.clone(), preview: Fetch::spawn(&ctx, move || preview_api.get(&path)) });
            }
            Some(false) => {
                Self::post(&api, format!("/api/peers/{}/sync?enabled=false", encode(&peer.id)), None);
                if state.running && state.mode == "pull" {
                    Self::post(&api, format!("/api/peers/{}/cancel", encode(&peer.id)), None);
                }
                self.reload(&ctx, &api, Duration::from_millis(500));
            }
            None => {}
        }
    }
}

fn advance(dialog: &mut OutgoingDialog, ctx: &egui::Context, view: &View) {
    let api = view.api;
    let next = match &mut dialog.stage {
        Stage::Starting(fetch) => match (fetch.get(), fetch.error()) {
            (Some(started), _) => {
                let status_api = api.clone();
                Some(Stage::Waiting { started, status: Fetch::spawn(ctx, move || status_api.get("/api/pair/outgoing")), polled: Instant::now() })
            }
            (None, Some(error)) => Some(Stage::Finished("failed".into(), Some(error), view.time)),
            _ => None,
        },
        Stage::Waiting { started, status, polled } => {
            let current = status.get().and_then(|list| list.pairings.into_iter().find(|item| item.pairing_id == started.pairing_id));
            match current {
                Some(item) if item.state != "waiting" => Some(Stage::Finished(item.state, item.error, view.time)),
                _ => {
                    if !status.is_busy() && polled.elapsed() >= Duration::from_millis(1500) {
                        *polled = Instant::now();
                        let status_api = api.clone();
                        status.reload(ctx, move || status_api.get("/api/pair/outgoing"));
                    }
                    ctx.request_repaint_after(Duration::from_millis(500));
                    None
                }
            }
        }
        _ => None,
    };
    if let Some(stage) = next {
        if let Stage::Waiting { started, .. } = &stage {
            if !started.name.is_empty() {
                dialog.name = started.name.clone();
            }
        }
        dialog.stage = stage;
    }
}

pub struct PeerLibraryPage {
    pub origin: PeerOrigin,
    albums: Fetch<Vec<Album>>,
    filter: String,
    queued: bool,
}

impl PeerLibraryPage {
    pub fn new(ctx: &egui::Context, api: &Api, origin: &PeerOrigin) -> PeerLibraryPage {
        let api = api.clone();
        let path = format!("/api/peers/{}/albums", encode(&origin.peer_id));
        PeerLibraryPage { origin: origin.clone(), albums: Fetch::spawn(ctx, move || api.get(&path)), filter: String::new(), queued: false }
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        let albums = self.albums.get();
        ui.horizontal(|ui| {
            widgets::h1(ui, view, &self.origin.peer_name, albums.as_ref().map(Vec::len));
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let label = if self.queued { t("Скачивание запущено") } else { t("Скачать всё на этот компьютер") };
                if Button::new(Some("download"), label).enabled(!self.queued).show(ui, view).clicked() {
                    self.queued = true;
                    PeersPage::post(view.api, format!("/api/peers/{}/pull", encode(&self.origin.peer_id)), None);
                    view.actions.push(Action::Toast(t("Недостающие треки скачиваются — прогресс на странице «Устройства».").into()));
                }
            });
        });
        widgets::muted(ui, view, &tf("Библиотека устройства {} · {}", &[&self.origin.peer_name, &self.origin.url]));
        ui.add_space(12.0);
        let Some(albums) = albums else {
            match self.albums.error() {
                Some(error) => widgets::error(ui, view, &error),
                None => widgets::loading(ui, view, t("Загружаю библиотеку устройства…")),
            }
            return;
        };
        if albums.is_empty() {
            widgets::muted(ui, view, t("На устройстве нет альбомов"));
            return;
        }
        widgets::input(ui, view, &mut self.filter, t("Фильтр по альбомам и артистам"), 360.0, true, false);
        ui.add_space(16.0);
        let words: Vec<String> = self.filter.to_lowercase().split_whitespace().map(str::to_string).collect();
        let shown: Vec<Album> = albums
            .into_iter()
            .filter(|album| {
                let text = format!("{} {}", album.title, album.artist).to_lowercase();
                words.iter().all(|word| text.contains(word.as_str()))
            })
            .collect();
        widgets::album_grid(ui, view, &shown, GridOptions { show_artist: true, stylized: view.stylized, pop: false, remap: None });
        ui.add_space(30.0);
    }
}

/// Попап «Отправить на устройство»: список спаренных устройств с понятным статусом каждого.
pub struct PushDialog {
    peers: Fetch<PeersData>,
    album_id: i64,
    title: String,
    sent: Option<(String, f64)>,
}

impl PushDialog {
    pub fn new(ctx: &egui::Context, api: &Api, album_id: i64, title: &str) -> PushDialog {
        let api = api.clone();
        PushDialog { peers: Fetch::spawn(ctx, move || api.get("/api/peers")), album_id, title: title.to_string(), sent: None }
    }

    /// Возвращает false, когда попап нужно закрыть.
    pub fn show(&mut self, ctx: &egui::Context, view: &mut View) -> bool {
        let mut open = true;
        let mut send: Option<PeerInfo> = None;
        let response = egui::Modal::new(Id::unique(("push-dialog", self.album_id))).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(440.0);
            dialog_header_icon(ui, view, "upload", t("Отправить на устройство"), &self.title, false);
            let Some(data) = self.peers.get() else {
                match self.peers.error() {
                    Some(error) => widgets::error(ui, view, &error),
                    None => waiting_dots(ui, view, t("Загружаю устройства")),
                }
                return;
            };
            if data.devices.is_empty() {
                widgets::small(ui, view, t("Нет спаренных устройств. Подключите их на странице «Устройства»."));
            }
            for (index, peer) in data.devices.iter().enumerate() {
                let amount = appear(ui, view, Id::unique(("push-row", self.album_id, &peer.id)), index as f64 * 0.05);
                let ready = peer.online && peer.can("upload");
                let done = self.sent.as_ref().filter(|(id, _)| *id == peer.id).map(|(_, at)| *at);
                ui.scope(|ui| {
                    ui.multiply_opacity(amount * if ready { 1.0 } else { 0.55 });
                    let frame = egui::Frame::new().fill(view.palette.hover()).corner_radius(CornerRadius::same(14)).inner_margin(egui::Margin::symmetric(14, 10));
                    frame.show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = 12.0;
                            avatar(ui, view, 38.0, "peer", peer.online);
                            ui.vertical(|ui| {
                                ui.spacing_mut().item_spacing.y = 2.0;
                                widgets::label(ui, &peer.name, theme::mono(15.0, 700), view.palette.text);
                                let status = if !peer.online {
                                    t("не в сети")
                                } else if !peer.can("upload") {
                                    t("не разрешает добавлять")
                                } else {
                                    t("в сети")
                                };
                                widgets::label(ui, status, theme::mono(12.0, 500), if ready { view.palette.accent } else { view.palette.muted() });
                            });
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                if let Some(at) = done {
                                    let pop = bezier(SPRING, ((view.time - at) / 0.45).clamp(0.0, 1.0) as f32);
                                    let (rect, _) = ui.allocate_exact_size(vec2(34.0, 34.0), egui::Sense::hover());
                                    ui.painter().circle_filled(rect.center(), 16.0 * pop, view.palette.accent);
                                    widgets::paint_icon_scaled(ui, view, "check", rect.center(), 18.0, pop, 0.0, view.palette.on_accent);
                                    ui.ctx().request_repaint();
                                } else if Button::new(Some("upload"), t("Отправить")).accent().enabled(ready).show(ui, view).clicked() {
                                    send = Some(peer.clone());
                                }
                            });
                        });
                    });
                });
                ui.add_space(8.0);
            }
            ui.add_space(10.0);
            if let Some((_, at)) = &self.sent {
                if view.time - at > 1.1 {
                    open = false;
                }
                ui.ctx().request_repaint();
            }
            ui.vertical_centered(|ui| {
                if Button::new(Some("close"), t("Закрыть")).show(ui, view).clicked() {
                    open = false;
                }
            });
        });
        if response.should_close() {
            open = false;
        }
        if let Some(peer) = send {
            PeersPage::post(view.api, format!("/api/peers/{}/push?album_id={}", encode(&peer.id), self.album_id), None);
            view.actions.push(Action::Toast(tf("Альбом отправляется на {} — прогресс на странице «Устройства».", &[&peer.name])));
            self.sent = Some((peer.id.clone(), view.time));
        }
        open
    }
}

fn lan_address() -> Option<String> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("192.168.255.255:9").ok()?;
    let address = socket.local_addr().ok()?.ip();
    if address.is_unspecified() || address.is_loopback() {
        return None;
    }
    Some(address.to_string())
}

fn format_time(timestamp: u64) -> String {
    let Some(moment) = chrono::DateTime::from_timestamp(timestamp as i64, 0) else {
        return String::new();
    };
    let local = moment.with_timezone(&chrono::Local);
    if local.date_naive() == chrono::Local::now().date_naive() {
        return local.format("%H:%M").to_string();
    }
    local.format("%d.%m %H:%M").to_string()
}
