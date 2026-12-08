use std::net::UdpSocket;
use std::time::{Duration, Instant};

use egui::{Align, Id, Layout, Ui, vec2};
use serde::Deserialize;
use serde_json::json;

use super::pages::switch_row;
use super::pairing::{code_block, edit_permissions, modal_frame, permission_list};
use super::widgets::{self, Button, GridOptions, TagKind};
use super::{Action, Route, View};
use crate::api::{Album, Api, Fetch, NearbyDevice, OutgoingPairings, PeerInfo, PeerOrigin, PeersData, encode};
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
    Finished(String, Option<String>),
}

struct OutgoingDialog {
    name: String,
    url: String,
    grant: Vec<String>,
    stage: Stage,
}

pub struct PeersPage {
    data: Fetch<PeersData>,
    refreshing: bool,
    polled: Instant,
    address: Option<String>,
    dialog: Option<OutgoingDialog>,
    editing: Option<String>,
    unpairing: Option<String>,
    manual_url: String,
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
            editing: None,
            unpairing: None,
            manual_url: String::new(),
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
        let mut search_clicked = false;
        ui.horizontal(|ui| {
            widgets::h1(ui, view, t("Устройства"), count);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let label = if self.refreshing { t("Ищу…") } else { t("Найти устройства") };
                if Button::new(Some("search"), label).accent().enabled(!self.refreshing && !view.running.use_remote).show(ui, view).clicked() {
                    search_clicked = true;
                }
            });
        });
        widgets::muted(
            ui,
            view,
            t("Спаренные устройства объединяются в общую сеть: их библиотеки видны в поиске и альбомах, треки играют напрямую, а синхронизация копирует недостающие треки к себе. Спаривать можно и свои устройства, и устройства друзей — каждому выдаются свои права."),
        );
        if search_clicked {
            self.search(&ctx, &api);
        }
        self.this_device(ui, view, data.as_ref());
        if view.running.use_remote {
            widgets::notice(
                ui,
                view,
                &tf("Приложение подключено к серверу {} как клиент. Устройства спариваются на самом сервере; чтобы этот компьютер стал отдельным устройством сети, отключите подключение к серверу в настройках.", &[&view.api.base()]),
                false,
            );
            return;
        }
        let Some(data) = data else {
            match self.data.error() {
                Some(error) => widgets::error(ui, view, &error),
                None => widgets::loading(ui, view, t("Загружаю устройства…")),
            }
            return;
        };
        let busy = data.devices.iter().any(|peer| peer.sync_state.running) || self.dialog.is_some();
        let interval = if busy { Duration::from_secs(2) } else { Duration::from_secs(10) };
        if !self.data.is_busy() && self.polled.elapsed() >= interval {
            self.reload(&ctx, &api, Duration::ZERO);
        }
        ui.ctx().request_repaint_after(interval);
        self.outgoing_dialog(&ctx, view);
        if view.backend_embedded && !view.running.lan_access {
            widgets::notice(ui, view, t("Сеть устройств выключена. Включите участие в сети выше, чтобы спариваться с другими устройствами."), false);
            return;
        }
        widgets::h2(ui, view, t("Спаренные устройства"));
        if data.devices.is_empty() {
            widgets::muted(ui, view, t("Пока нет спаренных устройств. Нажмите «Найти устройства», чтобы подключить своё устройство или устройство друга."));
        }
        for peer in &data.devices {
            self.peer_card(ui, view, peer);
        }
        self.nearby(ui, view, &data.nearby);
        ui.add_space(30.0);
    }

    fn this_device(&mut self, ui: &mut Ui, view: &mut View, data: Option<&PeersData>) {
        let name = data.map(|data| data.own_name.clone()).filter(|name| !name.is_empty()).unwrap_or_else(|| {
            hostname::get().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
        });
        let own_id = data.map(|data| data.own_id.clone()).unwrap_or_default();
        let address = self.address.clone();
        widgets::card(ui, view, t("Это устройство"), |ui, view| {
            widgets::label(ui, &name, theme::mono(18.0, 700), view.palette.text);
            if !view.backend_embedded {
                widgets::muted(ui, view, &view.api.base());
                return;
            }
            let mut details = Vec::new();
            if let (true, Some(address)) = (view.running.lan_access, &address) {
                details.push(format!("http://{address}:{}", view.running.port));
            }
            if !own_id.is_empty() {
                details.push(format!("id {}", own_id.chars().take(8).collect::<String>()));
            }
            if !details.is_empty() {
                widgets::muted(ui, view, &details.join(" · "));
            }
            ui.add_space(12.0);
            let mut sharing = view.config.lan_access;
            if switch_row(ui, view, &mut sharing, t("Участвовать в сети устройств"), t("Этот компьютер виден в локальной сети и может спариваться с другими устройствами. Без спаривания к библиотеке никто не получит доступ.")) {
                view.config.lan_access = sharing;
                if let Err(error) = view.config.save() {
                    view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error])));
                }
            }
            let mut open = view.config.lan_open;
            if switch_row(ui, view, &mut open, t("Открытый доступ без спаривания"), t("Любое устройство в локальной сети получит полный доступ без подтверждения — это нужно для веб-интерфейса и приложений, подключённых к этому компьютеру как к серверу. Не включайте в чужих сетях.")) {
                view.config.lan_open = open;
                if let Err(error) = view.config.save() {
                    view.actions.push(Action::Toast(tf("Не удалось сохранить: {}", &[&error])));
                }
            }
            if view.config.needs_restart(view.running) {
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 12.0;
                    widgets::muted(ui, view, t("Изменения сервера применятся после перезапуска."));
                    if Button::new(Some("repeat"), t("Перезапустить")).accent().show(ui, view).clicked() {
                        view.actions.push(Action::Restart);
                    }
                });
            }
        });
    }

    fn nearby(&mut self, ui: &mut Ui, view: &mut View, nearby: &[NearbyDevice]) {
        widgets::h2(ui, view, t("Рядом"));
        if nearby.is_empty() {
            let text = if self.refreshing { t("Ищу устройства в сети…") } else { t("Новых устройств в сети не найдено. На другом устройстве должен быть запущен ponos с включённым участием в сети.") };
            widgets::muted(ui, view, text);
        }
        let mut connect: Option<(String, String)> = None;
        for device in nearby {
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                ui.vertical(|ui| {
                    ui.set_width((ui.available_width() - 180.0).max(160.0));
                    ui.spacing_mut().item_spacing.y = 2.0;
                    widgets::label(ui, &device.name, theme::mono(16.0, 700), view.palette.text);
                    let hint = if device.pairable { device.base_url.clone() } else { tf("{} · старая версия ponos — обновите, чтобы спарить", &[&device.base_url]) };
                    widgets::small(ui, view, &hint);
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if Button::new(Some("plus"), t("Подключить")).enabled(device.pairable).show(ui, view).clicked() {
                        connect = Some((device.name.clone(), device.base_url.clone()));
                    }
                });
            });
        }
        ui.add_space(14.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 10.0;
            widgets::input(ui, view, &mut self.manual_url, t("Адрес устройства, например 192.168.1.20:8765"), 360.0, true, false);
            let valid = !self.manual_url.trim().is_empty();
            if Button::new(Some("plus"), t("Подключить по адресу")).enabled(valid).show(ui, view).clicked() {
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
        if let Some((name, url)) = connect {
            self.dialog = Some(OutgoingDialog { name, url, grant: vec!["listen".to_string()], stage: Stage::Choose });
        }
    }

    fn outgoing_dialog(&mut self, ctx: &egui::Context, view: &mut View) {
        let Some(dialog) = &mut self.dialog else {
            return;
        };
        advance(dialog, ctx, view.api);
        let mut close = false;
        let mut start = false;
        egui::Modal::new(Id::unique("pairing-outgoing")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(460.0);
            widgets::eyebrow(ui, view, t("Спаривание"));
            ui.add_space(6.0);
            widgets::label(ui, &dialog.name, theme::mono(22.0, 700), view.palette.text);
            widgets::muted(ui, view, &dialog.url);
            ui.add_space(14.0);
            match &dialog.stage {
                Stage::Choose => {
                    widgets::label(ui, t("Разрешить этому устройству:"), theme::mono(16.0, 700), view.palette.text);
                    ui.add_space(8.0);
                    edit_permissions(ui, view, &mut dialog.grant);
                    widgets::small(ui, view, t("На другом устройстве появится окно с кодом сверки — там решат, какие права дать вам."));
                    ui.add_space(12.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
                        if Button::new(Some("check"), t("Отправить запрос")).accent().show(ui, view).clicked() {
                            start = true;
                        }
                        if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                            close = true;
                        }
                    });
                }
                Stage::Starting(_) => {
                    widgets::loading(ui, view, t("Отправляю запрос…"));
                }
                Stage::Waiting { started, .. } => {
                    code_block(ui, view, &started.code);
                    widgets::muted(ui, view, t("Подтвердите запрос на другом устройстве и сверьте код. Окно закроется само."));
                    ui.add_space(12.0);
                    if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                        close = true;
                    }
                }
                Stage::Finished(state, error) => {
                    let (text, failed) = match state.as_str() {
                        "accepted" => (tf("Готово: {} спарено.", &[&dialog.name]), false),
                        "rejected" => (t("Запрос отклонён на другом устройстве.").to_string(), true),
                        "expired" => (t("Запрос истёк — на другом устройстве его не подтвердили.").to_string(), true),
                        _ => (error.as_deref().map(tm).unwrap_or_else(|| t("Не удалось спарить устройства.").to_string()), true),
                    };
                    widgets::label(ui, &text, theme::mono(16.0, 600), if failed { DANGER } else { view.palette.accent });
                    ui.add_space(12.0);
                    if Button::new(Some("check"), t("Закрыть")).accent().show(ui, view).clicked() {
                        close = true;
                    }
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

    fn peer_card(&mut self, ui: &mut Ui, view: &mut View, peer: &PeerInfo) {
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let mut toggled: Option<bool> = None;
        let mut sync_now = false;
        let mut new_grant: Option<Vec<String>> = None;
        let mut unpair = false;
        let editing = self.editing.as_deref() == Some(peer.id.as_str());
        let confirming = self.unpairing.as_deref() == Some(peer.id.as_str());
        let mut toggle_edit = false;
        let mut toggle_confirm = false;
        widgets::card(ui, view, "", |ui, view| {
            let online = peer.online;
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 6.0;
                widgets::dot(ui, if online { view.palette.accent } else { view.palette.muted() });
                widgets::label(ui, &peer.name, theme::mono(18.0, 700), view.palette.text);
                widgets::tag(ui, view, if online { t("в сети") } else { t("не в сети") }, if online { TagKind::Accent } else { TagKind::Dim });
            });
            let mut meta = vec![peer.base_url.clone()];
            if online {
                meta.push(tn("{} треков", peer.track_count.max(0) as u64));
                meta.push(tn("{} альбомов", peer.album_count.max(0) as u64));
            } else if peer.last_seen > 0 {
                meta.push(tf("был в сети {}", &[&format_time(peer.last_seen as u64)]));
            }
            widgets::muted(ui, view, &meta.join(" · "));
            if let Some(error) = &peer.last_error {
                widgets::label(ui, &tm(error), theme::mono(14.0, 400), DANGER);
            }
            ui.add_space(10.0);
            widgets::small(ui, view, &tf("Вы разрешаете: {}", &[&permission_list(&peer.granted)]));
            widgets::small(ui, view, &tf("Устройство разрешает вам: {}", &[&permission_list(&peer.received)]));
            if editing {
                ui.add_space(10.0);
                let mut grant = peer.granted.clone();
                if edit_permissions(ui, view, &mut grant) {
                    new_grant = Some(grant);
                }
            }
            ui.add_space(12.0);
            if peer.can("download") {
                let mut enabled = peer.sync;
                if switch_row(ui, view, &mut enabled, t("Синхронизация"), t("Скачивать на этот компьютер треки этого устройства, которых здесь нет. Удалённые здесь треки повторно не скачиваются.")) {
                    toggled = Some(enabled);
                }
            }
            let state = &peer.sync_state;
            if state.running {
                let fraction = if state.total > 0 { state.done as f32 / state.total as f32 } else { 0.0 };
                let template = match state.mode.as_str() {
                    "push" => t("Отправляю «{}» — {} из {}"),
                    "delete" => t("Удаляю «{}» — {} из {}"),
                    _ => t("Скачиваю «{}» — {} из {}"),
                };
                widgets::label(ui, &tf(template, &[&state.current, &(state.done + 1).min(state.total), &state.total]), theme::mono(14.0, 500), view.palette.accent);
                ui.add_space(6.0);
                widgets::bar(ui, view, fraction, ui.available_width());
                ui.add_space(6.0);
            } else if state.last_sync > 0 {
                let mut parts = vec![tf("Последняя операция: {}", &[&format_time(state.last_sync)])];
                if state.downloaded > 0 {
                    let done = match state.mode.as_str() {
                        "push" => tn("отправлено {} треков", state.downloaded),
                        "delete" => tn("удалено {} треков", state.downloaded),
                        _ => tn("скачано {} треков", state.downloaded),
                    };
                    parts.push(done);
                }
                widgets::small(ui, view, &parts.join(" · "));
            }
            if let (false, Some(error)) = (state.running, &state.last_error) {
                let text = if state.errors > 1 { tf("Ошибок: {}. Последняя: {}", &[&state.errors, error]) } else { error.clone() };
                widgets::label(ui, &text, theme::mono(13.0, 400), DANGER);
            }
            ui.add_space(10.0);
            ui.horizontal_wrapped(|ui| {
                ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
                let origin = PeerOrigin { peer_id: peer.id.clone(), peer_name: peer.name.clone(), url: peer.base_url.clone(), auth: String::new() };
                if Button::new(Some("albums"), t("Библиотека устройства")).enabled(online && peer.can("listen")).show(ui, view).clicked() {
                    view.actions.push(Action::Open(Route::PeerLibrary(origin)));
                }
                if peer.can("download") {
                    let label = if state.running { t("Синхронизируется…") } else { t("Синхронизировать сейчас") };
                    if Button::new(Some("download"), label).enabled(online && !state.running).show(ui, view).clicked() {
                        sync_now = true;
                    }
                }
                let edit_label = if editing { t("Готово") } else { t("Изменить права") };
                if Button::new(Some("check"), edit_label).show(ui, view).clicked() {
                    toggle_edit = true;
                }
                if confirming {
                    if Button::new(Some("trash"), t("Да, разорвать пару")).accent().show(ui, view).clicked() {
                        unpair = true;
                    }
                    if Button::new(Some("close"), t("Отмена")).show(ui, view).clicked() {
                        toggle_confirm = true;
                    }
                } else if Button::new(Some("trash"), t("Разорвать пару")).show(ui, view).clicked() {
                    toggle_confirm = true;
                }
            });
        });
        if toggle_edit {
            self.editing = if editing { None } else { Some(peer.id.clone()) };
        }
        if toggle_confirm {
            self.unpairing = if confirming { None } else { Some(peer.id.clone()) };
        }
        if let Some(grant) = new_grant {
            Self::post(&api, format!("/api/pair/devices/{}/grant", encode(&peer.id)), Some(json!({"grant": grant})));
            self.reload(&ctx, &api, Duration::from_millis(300));
        }
        if unpair {
            self.unpairing = None;
            Self::post(&api, format!("/api/pair/devices/{}/remove", encode(&peer.id)), None);
            view.actions.push(Action::Toast(tf("Пара с {} разорвана", &[&peer.name])));
            self.reload(&ctx, &api, Duration::from_millis(1500));
        }
        if let Some(enabled) = toggled {
            Self::post(&api, format!("/api/peers/{}/sync?enabled={enabled}", encode(&peer.id)), None);
            self.reload(&ctx, &api, Duration::from_millis(500));
        }
        if sync_now {
            Self::post(&api, format!("/api/peers/{}/pull", encode(&peer.id)), None);
            self.reload(&ctx, &api, Duration::from_millis(800));
        }
    }
}

fn advance(dialog: &mut OutgoingDialog, ctx: &egui::Context, api: &Api) {
    let next = match &mut dialog.stage {
        Stage::Starting(fetch) => match (fetch.get(), fetch.error()) {
            (Some(started), _) => {
                let status_api = api.clone();
                Some(Stage::Waiting { started, status: Fetch::spawn(ctx, move || status_api.get("/api/pair/outgoing")), polled: Instant::now() })
            }
            (None, Some(error)) => Some(Stage::Finished("failed".into(), Some(error))),
            _ => None,
        },
        Stage::Waiting { started, status, polled } => {
            let current = status.get().and_then(|list| list.pairings.into_iter().find(|item| item.pairing_id == started.pairing_id));
            match current {
                Some(item) if item.state != "waiting" => Some(Stage::Finished(item.state, item.error)),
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

pub fn push_targets(ui: &mut Ui, view: &mut View, peers: Option<&PeersData>, album_id: i64) -> bool {
    let Some(data) = peers else {
        widgets::small(ui, view, t("Загружаю устройства…"));
        return false;
    };
    let targets: Vec<&PeerInfo> = data.devices.iter().filter(|peer| peer.online && peer.can("upload")).collect();
    if targets.is_empty() {
        widgets::small(ui, view, t("Нет устройств в сети, которые разрешили добавлять треки."));
        return false;
    }
    let mut sent = false;
    ui.horizontal_wrapped(|ui| {
        ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
        for peer in targets {
            if Button::new(Some("radio"), &peer.name).show(ui, view).clicked() {
                PeersPage::post(view.api, format!("/api/peers/{}/push?album_id={album_id}", encode(&peer.id)), None);
                view.actions.push(Action::Toast(tf("Альбом отправляется на {} — прогресс на странице «Устройства».", &[&peer.name])));
                sent = true;
            }
        }
    });
    sent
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
