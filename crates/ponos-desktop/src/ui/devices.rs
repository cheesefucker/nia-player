use std::net::UdpSocket;
use std::time::{Duration, Instant};

use egui::{Align, Layout, Ui, vec2};

use super::pages::switch_row;
use super::widgets::{self, Button, GridOptions};
use super::{Action, Route, View};
use crate::api::{Album, Api, Fetch, PeerInfo, PeerOrigin, PeersData, encode};
use crate::i18n::{t, tf, tm, tn};
use crate::theme::{self, DANGER};

pub struct PeersPage {
    data: Fetch<PeersData>,
    refreshing: bool,
    polled: Instant,
    address: Option<String>,
}

impl PeersPage {
    pub fn new(ctx: &egui::Context, api: &Api) -> PeersPage {
        let api = api.clone();
        PeersPage { data: Fetch::spawn(ctx, move || api.get("/api/peers")), refreshing: false, polled: Instant::now(), address: lan_address() }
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

    fn post(api: &Api, path: String) {
        let api = api.clone();
        std::thread::spawn(move || {
            if let Err(error) = api.post::<serde_json::Value>(&path, None) {
                log::warn!("peers: POST {path}: {error:#}");
            }
        });
    }

    pub fn show(&mut self, ui: &mut Ui, view: &mut View) {
        if self.refreshing && !self.data.is_busy() {
            self.refreshing = false;
        }
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let data = self.data.get();
        let count = data.as_ref().map(|data| data.peers.len());
        let mut refresh_clicked = false;
        ui.horizontal(|ui| {
            widgets::h1(ui, view, t("Устройства"), count);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let label = if self.refreshing { t("Ищу…") } else { t("Обновить") };
                if Button::new(Some("repeat"), label).enabled(!self.refreshing).show(ui, view).clicked() {
                    refresh_clicked = true;
                }
            });
        });
        widgets::muted(
            ui,
            view,
            t("Устройства с ponos в одной локальной сети объединяются в общую сеть: их библиотеки видны в поиске и альбомах, чужие треки играют напрямую, а синхронизация копирует недостающие треки к себе."),
        );
        if refresh_clicked {
            self.refreshing = true;
            Self::post(&api, "/api/peers/refresh".to_string());
            self.reload(&ctx, &api, Duration::from_secs(4));
        }
        self.this_device(ui, view, data.as_ref());
        let Some(data) = data else {
            if let Some(error) = self.data.error() {
                widgets::error(ui, view, &error);
            } else {
                widgets::loading(ui, view, t("Загружаю устройства…"));
            }
            return;
        };
        let syncing = data.peers.iter().any(|peer| peer.sync_state.running);
        let interval = if syncing { Duration::from_secs(2) } else { Duration::from_secs(10) };
        if !self.data.is_busy() && self.polled.elapsed() >= interval {
            self.reload(&ctx, &api, Duration::ZERO);
        }
        ui.ctx().request_repaint_after(interval);
        if view.backend_embedded && !view.running.lan_access {
            widgets::notice(ui, view, t("Сеть устройств выключена. Включите раздачу библиотеки выше, чтобы видеть другие устройства."), false);
            return;
        }
        if data.peers.is_empty() {
            widgets::card(ui, view, "", |ui, view| {
                widgets::muted(ui, view, t("Других устройств в сети не найдено. Установите Ponos Music на другом устройстве в этой сети."));
            });
            return;
        }
        for peer in &data.peers {
            self.peer_card(ui, view, peer);
        }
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
                widgets::muted(ui, view, &tf("Приложение подключено к серверу {} — сеть устройств работает на нём.", &[&view.api.base()]));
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
            if switch_row(ui, view, &mut sharing, t("Раздавать библиотеку в сети"), t("Другие устройства увидят библиотеку этого компьютера, смогут слушать и синхронизировать её. Без этого сеть устройств выключена.")) {
                view.config.lan_access = sharing;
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

    fn peer_card(&mut self, ui: &mut Ui, view: &mut View, peer: &PeerInfo) {
        let api = view.api.clone();
        let ctx = ui.ctx().clone();
        let mut toggled: Option<bool> = None;
        let mut sync_now = false;
        widgets::card(ui, view, "", |ui, view| {
            let online = peer.last_error.is_none();
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 4.0;
                widgets::dot(ui, if online { view.palette.accent } else { DANGER });
                widgets::label(ui, &peer.name, theme::mono(18.0, 700), view.palette.text);
            });
            let mut meta = vec![peer.base_url.clone()];
            if online {
                meta.push(tn("{} треков", peer.track_count.max(0) as u64));
                meta.push(tn("{} альбомов", peer.album_count.max(0) as u64));
            }
            widgets::muted(ui, view, &meta.join(" · "));
            if let Some(error) = &peer.last_error {
                widgets::label(ui, &tm(error), theme::mono(14.0, 400), DANGER);
            }
            ui.add_space(12.0);
            let mut enabled = peer.sync;
            if switch_row(ui, view, &mut enabled, t("Синхронизация"), t("Скачивать на этот компьютер треки этого устройства, которых здесь нет. Удалённые здесь треки повторно не скачиваются.")) {
                toggled = Some(enabled);
            }
            let state = &peer.sync_state;
            if state.running {
                let fraction = if state.total > 0 { state.done as f32 / state.total as f32 } else { 0.0 };
                widgets::label(ui, &tf("Скачиваю «{}» — {} из {}", &[&state.current, &(state.done + 1).min(state.total), &state.total]), theme::mono(14.0, 500), view.palette.accent);
                ui.add_space(6.0);
                widgets::bar(ui, view, fraction, ui.available_width());
                ui.add_space(6.0);
            } else if state.last_sync > 0 {
                let mut parts = vec![tf("Последняя синхронизация: {}", &[&format_time(state.last_sync)])];
                if state.downloaded > 0 {
                    parts.push(tn("скачано {} треков", state.downloaded));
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
                let origin = PeerOrigin { peer_id: peer.id.clone(), peer_name: peer.name.clone(), url: peer.base_url.clone() };
                if Button::new(Some("albums"), t("Библиотека устройства")).enabled(online).show(ui, view).clicked() {
                    view.actions.push(Action::Open(Route::PeerLibrary(origin)));
                }
                let label = if state.running { t("Синхронизируется…") } else { t("Синхронизировать сейчас") };
                if Button::new(Some("download"), label).enabled(online && !state.running).show(ui, view).clicked() {
                    sync_now = true;
                }
            });
        });
        if let Some(enabled) = toggled {
            Self::post(&api, format!("/api/peers/{}/sync?enabled={enabled}", encode(&peer.id)));
            self.reload(&ctx, &api, Duration::from_millis(500));
        }
        if sync_now {
            Self::post(&api, format!("/api/peers/{}/pull", encode(&peer.id)));
            self.reload(&ctx, &api, Duration::from_millis(800));
        }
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
                    PeersPage::post(view.api, format!("/api/peers/{}/pull", encode(&self.origin.peer_id)));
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
