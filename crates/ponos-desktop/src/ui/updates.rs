use egui::{CornerRadius, Ui};

use super::View;
use super::widgets::{self, Button};
use crate::i18n::{t, tf};
use crate::theme::{self, DANGER};
use crate::update::{self, Method, Phase, Release};

pub fn banner_visible(config_skipped: &str) -> bool {
    let snapshot = update::snapshot();
    match snapshot.available {
        Some(release) => release.version != config_skipped || matches!(snapshot.phase, Phase::Downloading(_) | Phase::Installing),
        None => false,
    }
}

pub fn banner(ui: &mut Ui, view: &mut View) {
    let snapshot = update::snapshot();
    let Some(release) = snapshot.available else {
        return;
    };
    ui.add_space(14.0 - ui.spacing().item_spacing.y);
    egui::Frame::new().fill(view.palette.accent_soft()).corner_radius(CornerRadius::same(8)).inner_margin(egui::Margin::symmetric(16, 12)).show(ui, |ui| {
        ui.set_width(ui.available_width());
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 0.0;
            widgets::label(ui, &tf("Доступна новая версия ponos {}", &[&release.version]), theme::mono(16.0, 700), view.palette.text);
            widgets::label(ui, &tf(" · сейчас {}", &[&update::CURRENT]), theme::mono(15.0, 400), view.palette.muted());
        });
        ui.add_space(8.0);
        actions(ui, view, &release, &snapshot.phase, true);
    });
    ui.add_space(6.0);
}

pub fn actions(ui: &mut Ui, view: &mut View, release: &Release, phase: &Phase, dismissable: bool) {
    match phase {
        Phase::Downloading(fraction) => {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 12.0;
                widgets::bar(ui, view, *fraction, 260.0);
                widgets::label(ui, &tf("Скачиваю обновление… {}%", &[&((fraction * 100.0) as u32)]), theme::mono(15.0, 400), view.palette.text);
            });
        }
        Phase::Installing => {
            widgets::label(ui, t("Устанавливаю… ponos перезапустится сам."), theme::mono(15.0, 400), view.palette.text);
        }
        _ => {
            if let Phase::Failed(message) = phase {
                widgets::label(ui, message, theme::mono(14.0, 400), DANGER);
                ui.add_space(6.0);
            }
            let method = update::method();
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                let size = if release.asset.size > 0 { format!(" · {}", tf("{} МБ", &[&(release.asset.size / (1024 * 1024))])) } else { String::new() };
                let label = if method == Method::Manual { t("Скачать").to_string() } else { format!("{}{size}", tf("Обновить до {}", &[&release.version])) };
                if Button::new(Some("download"), &label).accent().show(ui, view).clicked() {
                    update::install();
                }
                if Button::new(None, t("Что нового")).show(ui, view).clicked() {
                    update::open_page();
                }
                if dismissable && Button::new(None, t("Позже")).show(ui, view).clicked() {
                    view.config.skipped_update = release.version.clone();
                    let _ = view.config.save();
                }
            });
            if method == Method::Manual {
                ui.add_space(6.0);
                widgets::small(ui, view, t("ponos установлен пакетом или собран из исходников — обновите его тем же способом."));
            }
        }
    }
}
