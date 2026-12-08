use std::time::{Duration, Instant};

use egui::{CornerRadius, Id, Stroke, Ui, vec2};
use serde_json::json;

use super::pages::switch_row;
use super::widgets::{self, Button};
use super::{Action, View};
use crate::api::{Api, Fetch, PairingRequest, PendingPairings, encode};
use crate::i18n::{t, tf};
use crate::theme;

pub const PERMISSIONS: [&str; 4] = ["listen", "download", "upload", "delete"];

const POLL_INTERVAL: Duration = Duration::from_secs(2);

pub fn permission_label(permission: &str) -> &'static str {
    match permission {
        "listen" => t("Видеть и слушать библиотеку"),
        "download" => t("Скачивать треки"),
        "upload" => t("Добавлять треки"),
        "delete" => t("Удалять треки"),
        _ => "",
    }
}

pub fn permission_list(permissions: &[String]) -> String {
    let labels: Vec<String> = PERMISSIONS
        .iter()
        .filter(|permission| permissions.iter().any(|item| item == *permission))
        .map(|permission| permission_label(permission).to_lowercase())
        .collect();
    if labels.is_empty() {
        return t("ничего").to_string();
    }
    labels.join(", ")
}

pub fn edit_permissions(ui: &mut Ui, view: &View, grant: &mut Vec<String>) -> bool {
    let mut changed = false;
    for permission in PERMISSIONS {
        let mut enabled = grant.iter().any(|item| item == permission);
        if switch_row(ui, view, &mut enabled, permission_label(permission), "") {
            changed = true;
            if enabled {
                grant.push(permission.to_string());
            } else {
                grant.retain(|item| item != permission);
            }
        }
    }
    if changed {
        let ordered: Vec<String> = PERMISSIONS.iter().filter(|permission| grant.iter().any(|item| item == *permission)).map(|item| item.to_string()).collect();
        *grant = ordered;
    }
    changed
}

pub fn format_code(code: &str) -> String {
    if code.len() == 6 {
        return format!("{} {}", &code[..3], &code[3..]);
    }
    code.to_string()
}

pub fn modal_frame(view: &View) -> egui::Frame {
    egui::Frame::new()
        .fill(view.palette.elevated())
        .stroke(Stroke::new(1.0, view.palette.border()))
        .corner_radius(CornerRadius::same(18))
        .inner_margin(egui::Margin::same(28))
}

pub fn code_block(ui: &mut Ui, view: &View, code: &str) {
    widgets::muted(ui, view, t("Код сверки должен совпадать на обоих устройствах:"));
    ui.add_space(4.0);
    widgets::label(ui, &format_code(code), theme::mono(36.0, 700), view.palette.accent);
    ui.add_space(10.0);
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
        let request = self
            .fetch
            .as_ref()
            .and_then(Fetch::get)
            .and_then(|pending| pending.requests.into_iter().find(|request| !self.handled.contains(&request.request_id)));
        let Some(request) = request else {
            return;
        };
        if self.current != request.request_id {
            self.current = request.request_id.clone();
            self.grant = vec!["listen".to_string()];
        }
        let mut decision: Option<bool> = None;
        egui::Modal::new(Id::unique("pairing-inbox")).frame(modal_frame(view)).show(ctx, |ui| {
            ui.set_width(460.0);
            self.request_body(ui, view, &request, &mut decision);
        });
        let Some(accepted) = decision else {
            return;
        };
        self.handled.push(request.request_id.clone());
        let grant = self.grant.clone();
        let name = request.name.clone();
        let path = format!("/api/pair/pending/{}/{}", encode(&request.request_id), if accepted { "accept" } else { "reject" });
        view.actions.push(Action::Background(Box::new(move |api: &Api| {
            api.post::<serde_json::Value>(&path, Some(json!({"grant": grant})))?;
            Ok(if accepted { tf("Устройство {} спарено", &[&name]) } else { tf("Запрос от {} отклонён", &[&name]) })
        })));
    }

    fn request_body(&mut self, ui: &mut Ui, view: &mut View, request: &PairingRequest, decision: &mut Option<bool>) {
        widgets::eyebrow(ui, view, t("Запрос на спаривание"));
        ui.add_space(6.0);
        widgets::label(ui, &request.name, theme::mono(22.0, 700), view.palette.text);
        widgets::muted(ui, view, &request.url);
        if request.known {
            widgets::small(ui, view, t("Это устройство уже спарено — подтверждение заменит прежнюю пару."));
        }
        ui.add_space(14.0);
        code_block(ui, view, &request.code);
        widgets::muted(ui, view, &tf("Устройство разрешает вам: {}", &[&permission_list(&request.offered)]));
        ui.add_space(14.0);
        widgets::label(ui, t("Разрешить этому устройству:"), theme::mono(16.0, 700), view.palette.text);
        ui.add_space(8.0);
        edit_permissions(ui, view, &mut self.grant);
        ui.add_space(8.0);
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing = vec2(10.0, 10.0);
            if Button::new(Some("check"), t("Подтвердить")).accent().show(ui, view).clicked() {
                *decision = Some(true);
            }
            if Button::new(Some("close"), t("Отклонить")).show(ui, view).clicked() {
                *decision = Some(false);
            }
        });
    }
}
