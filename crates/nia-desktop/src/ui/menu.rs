use egui::{CornerRadius, CursorIcon, Rect, Response, Sense, Stroke, Ui, Vec2, pos2, vec2};

use super::{Action, Collection, Mode, Route, SearchTab, View, widgets};
use crate::api::Track;
use crate::i18n::t;
use crate::theme::{self, alpha};

const WIDTH: f32 = 280.0;
const ROW: f32 = 34.0;
const COVER: f32 = 52.0;

pub struct Header<'a> {
    pub cover: Option<&'a str>,
    pub title: &'a str,
    pub subtitle: &'a str,
    pub round: bool,
}

/// Styled context menu: a header with the cover and title, then rows with icons.
pub fn show(response: &Response, view: &mut View, header: Header, body: impl FnOnce(&mut Ui, &mut View)) {
    response.context_menu(|ui| {
        content(ui, view, header, body);
    });
}

pub fn content(ui: &mut Ui, view: &mut View, header: Header, body: impl FnOnce(&mut Ui, &mut View)) {
    ui.set_width(WIDTH);
    ui.spacing_mut().item_spacing.y = 2.0;
    paint_header(ui, view, &header);
    separator(ui, view);
    body(ui, view);
}

fn paint_header(ui: &mut Ui, view: &mut View, header: &Header) {
    let (rect, _) = ui.allocate_exact_size(vec2(WIDTH, COVER + 12.0), Sense::hover());
    let cover = Rect::from_min_size(pos2(rect.left() + 6.0, rect.center().y - COVER / 2.0), Vec2::splat(COVER));
    let radius = if header.round { COVER / 2.0 } else { 8.0 };
    widgets::paint_cover(ui, view, header.cover, cover, radius, header.title);
    let left = cover.right() + 12.0;
    let width = rect.right() - left - 6.0;
    let title = widgets::elided(ui, header.title, theme::display(15.0, 700), view.palette.text, width);
    let subtitle = widgets::elided(ui, header.subtitle, theme::mono(13.0, 400), view.palette.muted(), width);
    let top = rect.center().y - (title.size().y + subtitle.size().y + 2.0) / 2.0;
    let title_height = title.size().y;
    ui.painter().galley(pos2(left, top), title, view.palette.text);
    ui.painter().galley(pos2(left, top + title_height + 2.0), subtitle, view.palette.muted());
}

pub fn separator(ui: &mut Ui, view: &View) {
    let (rect, _) = ui.allocate_exact_size(vec2(WIDTH, 9.0), Sense::hover());
    ui.painter().line_segment([pos2(rect.left() + 6.0, rect.center().y), pos2(rect.right() - 6.0, rect.center().y)], Stroke::new(1.0, view.palette.border()));
}

/// One menu row; returns true when clicked and closes the menu.
pub fn item(ui: &mut Ui, view: &mut View, icon: &str, label: &str) -> bool {
    let (rect, response) = ui.allocate_exact_size(vec2(WIDTH, ROW), Sense::click());
    let hovered = response.hovered();
    if hovered {
        ui.painter().rect_filled(rect, CornerRadius::same(8), view.palette.accent_soft());
    }
    let icon_color = if hovered { view.palette.accent } else { alpha(view.palette.accent, 0.8) };
    widgets::paint_icon(ui, view, icon, pos2(rect.left() + 20.0, rect.center().y), 18.0, icon_color);
    let text_color = if hovered { view.palette.text } else { alpha(view.palette.text, 0.9) };
    let galley = widgets::elided(ui, label, theme::mono(14.0, 500), text_color, rect.width() - 52.0);
    let galley_height = galley.size().y;
    ui.painter().galley(pos2(rect.left() + 40.0, rect.center().y - galley_height / 2.0), galley, text_color);
    let clicked = response.on_hover_cursor(CursorIcon::PointingHand).clicked();
    if clicked {
        ui.close();
    }
    clicked
}

/// A row of a single-choice list: a check mark marks the selected value.
pub fn choice(ui: &mut Ui, view: &mut View, label: &str, selected: bool) -> bool {
    let (rect, response) = ui.allocate_exact_size(vec2(WIDTH, ROW), Sense::click());
    let hovered = response.hovered();
    if hovered || selected {
        ui.painter().rect_filled(rect, CornerRadius::same(8), view.palette.accent_soft());
    }
    if selected {
        widgets::paint_icon(ui, view, "check", pos2(rect.left() + 20.0, rect.center().y), 18.0, view.palette.accent);
    }
    let text_color = if hovered || selected { view.palette.text } else { alpha(view.palette.text, 0.9) };
    let galley = widgets::elided(ui, label, theme::mono(14.0, 500), text_color, rect.width() - 52.0);
    let galley_height = galley.size().y;
    ui.painter().galley(pos2(rect.left() + 40.0, rect.center().y - galley_height / 2.0), galley, text_color);
    let clicked = response.on_hover_cursor(CursorIcon::PointingHand).clicked();
    if clicked {
        ui.close();
    }
    clicked
}

pub fn note(ui: &mut Ui, view: &View, text: &str) {
    let galley = widgets::elided(ui, text, theme::mono(12.0, 400), view.palette.faint(), WIDTH - 12.0);
    let (rect, _) = ui.allocate_exact_size(vec2(WIDTH, galley.size().y + 6.0), Sense::hover());
    ui.painter().galley(pos2(rect.left() + 8.0, rect.top() + 3.0), galley, view.palette.faint());
}

/// Search for something found here elsewhere: YouTube results look on Soulseek, the rest on YouTube.
pub fn find(ui: &mut Ui, view: &mut View, query: &str, from_youtube: bool) {
    if item(ui, view, "search", t("Найти")) {
        let tab = if from_youtube { SearchTab::Soulseek } else { SearchTab::Youtube };
        view.actions.push(Action::Open(Route::Search(query.trim().to_string(), tab)));
    }
}

/// Play / shuffle / play next / queue rows for an album, an artist or a YouTube page.
pub fn collection(ui: &mut Ui, view: &mut View, source: &Collection) {
    for (icon, label, mode) in [("play", t("Играть"), Mode::Play), ("shuffle", t("Вперемешку"), Mode::Shuffle), ("next", t("Играть следующим"), Mode::Next), ("plus", t("В очередь"), Mode::Queue)] {
        if item(ui, view, icon, label) {
            view.actions.push(Action::PlayCollection(source.clone(), mode));
        }
    }
}

pub fn track_query(track: &Track) -> String {
    format!("{} {}", track.artist, track.title)
}
