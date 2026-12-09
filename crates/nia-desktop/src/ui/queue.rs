use std::ops::Range;

use egui::{Color32, CornerRadius, CursorIcon, Id, Order, Rect, Sense, Ui, pos2, vec2};

use super::{View, menu, widgets, yt_badge};
use crate::api::{Track, format_duration};
use crate::i18n::t;
use crate::player::Player;
use crate::theme::{self, DANGER, alpha};

pub const ROW: f32 = 52.0;
const GRIP: f32 = 28.0;
const PANEL_PAD: f32 = 8.0;
const EDGE: f32 = 48.0;
const EDGE_SPEED: f32 = 14.0;
const SHIFT_TIME: f32 = 0.12;
const SWIPE_REMOVE: f32 = 96.0;
const SWIPE_BACK_TIME: f32 = 0.18;

#[derive(Clone, Copy, Default)]
struct Drag {
    from: usize,
    target: usize,
    grab: f32,
}

fn drag_id() -> Id {
    Id::unique("queue-drag")
}

pub fn finish_drag(ctx: &egui::Context, player: &Player) {
    let Some(drag) = ctx.data(|data| data.get_temp::<Drag>(drag_id())) else {
        return;
    };
    let len = player.with(|state| state.queue.len());
    if drag.from < len && ctx.input(|input| input.pointer.primary_down()) {
        return;
    }
    ctx.data_mut(|data| data.remove_temp::<Drag>(drag_id()));
    if drag.from < len && drag.target != drag.from {
        player.move_track(drag.from, drag.target);
    }
}

pub fn rows(ui: &mut Ui, view: &mut View, queue: &[Track], range: Range<usize>, index: Option<usize>, player: &Player) {
    let ctx = ui.ctx().clone();
    let outer = ui.clip_rect();
    let panel = ui.max_rect().expand2(vec2(PANEL_PAD, 0.0));
    let clip = Rect::from_x_y_ranges(panel.x_range().intersection(outer.x_range()), outer.y_range());
    ui.set_clip_rect(clip);
    let origin = ui.cursor().top() - range.start as f32 * ROW;
    let mut drag = ctx.data(|data| data.get_temp::<Drag>(drag_id()));
    if let Some(state) = drag.as_mut() {
        if let Some(pointer) = ctx.pointer_latest_pos() {
            let top = pointer.y - state.grab;
            let slot = ((top - origin) / ROW).round().max(0.0) as usize;
            state.target = slot.min(queue.len().saturating_sub(1));
            let speed = if pointer.y < clip.top() + EDGE {
                EDGE_SPEED * ((clip.top() + EDGE - pointer.y) / EDGE).min(1.0)
            } else if pointer.y > clip.bottom() - EDGE {
                -EDGE_SPEED * ((pointer.y - (clip.bottom() - EDGE)) / EDGE).min(1.0)
            } else {
                0.0
            };
            if speed != 0.0 {
                ui.scroll_with_delta(vec2(0.0, speed));
            }
        }
        let state = *state;
        ctx.data_mut(|data| data.insert_temp(drag_id(), state));
        ctx.set_cursor_icon(CursorIcon::Grabbing);
        ctx.request_repaint();
    }
    let mut row_rect = None;
    for position in range {
        let target = drag.map_or(0.0, |state| shift(state, position));
        let time = if drag.is_some() { SHIFT_TIME } else { 0.0 };
        let offset = ctx.animate_value_with_time(Id::unique(("queue-shift", position)), target, time);
        let hidden = drag.is_some_and(|state| state.from == position);
        let slot = item(ui, view, &queue[position], position, index, player, offset, hidden, drag.is_some());
        row_rect = Some(slot);
    }
    if let (Some(state), Some(slot)) = (drag, row_rect)
        && state.from < queue.len()
        && let Some(pointer) = ctx.pointer_latest_pos()
    {
        let top = (pointer.y - state.grab).clamp(clip.top(), (clip.bottom() - ROW).max(clip.top()));
        let rect = Rect::from_min_size(pos2(slot.left(), top), slot.size());
        egui::Area::new(Id::unique("queue-drag-row")).order(Order::Tooltip).fixed_pos(rect.min).interactable(false).show(&ctx, |ui| {
            ui.set_clip_rect(clip.expand2(vec2(0.0, 24.0)));
            widgets::shadow(ui, rect, 8.0, 6.0, 24.0, Color32::from_black_alpha(110));
            ui.painter().rect_filled(rect, CornerRadius::same(8), view.palette.surface0);
            let current = Some(state.from) == index;
            paint_row(ui, view, &queue[state.from], rect, current, 1.0, true);
        });
    }
}

fn shift(drag: Drag, position: usize) -> f32 {
    if drag.target > drag.from && position > drag.from && position <= drag.target {
        return -ROW;
    }
    if drag.target < drag.from && position >= drag.target && position < drag.from {
        return ROW;
    }
    0.0
}

#[allow(clippy::too_many_arguments)]
fn item(ui: &mut Ui, view: &mut View, track: &Track, position: usize, index: Option<usize>, player: &Player, offset: f32, hidden: bool, reordering: bool) -> Rect {
    let width = ui.available_width();
    let (slot, _) = ui.allocate_exact_size(vec2(width, ROW), Sense::hover());
    let response = ui.interact(slot, Id::unique(("queue-row", position)), Sense::click_and_drag());
    let current = Some(position) == index;
    let past = index.is_some_and(|index| position < index);
    let opacity = if past { 0.45 } else { 1.0 };

    let grip = Rect::from_min_size(pos2(slot.right() - 8.0 - GRIP, slot.top()), vec2(GRIP, ROW));
    let grip_response = ui.interact(grip, response.id.with("grip"), Sense::drag()).on_hover_cursor(CursorIcon::Grab);
    if grip_response.drag_started()
        && !reordering
        && let Some(pointer) = ui.ctx().pointer_interact_pos()
    {
        let drag = Drag { from: position, target: position, grab: pointer.y - slot.top() };
        ui.ctx().data_mut(|data| data.insert_temp(drag_id(), drag));
    }

    let swipe_id = response.id.with("swipe");
    let mut swipe: f32 = ui.data(|data| data.get_temp(swipe_id)).unwrap_or(0.0);
    let swipable = !current && !reordering;
    let mut removed = false;
    if swipable && response.dragged() {
        swipe += response.drag_delta().x;
    }
    if response.drag_stopped() {
        if swipable && swipe.abs() >= SWIPE_REMOVE {
            removed = true;
            player.remove(position);
        }
        swipe = 0.0;
    }
    ui.data_mut(|data| data.insert_temp(swipe_id, swipe));
    let swipe_time = if response.dragged() || removed { 0.0 } else { SWIPE_BACK_TIME };
    let swipe_x = ui.ctx().animate_value_with_time(swipe_id.with("x"), swipe, swipe_time);

    if !hidden && !removed {
        if swipe_x != 0.0 {
            let armed = swipe_x.abs() >= SWIPE_REMOVE;
            let background = slot.translate(vec2(0.0, offset));
            ui.painter().rect_filled(background, CornerRadius::same(8), alpha(DANGER, if armed { 0.9 } else { 0.25 }));
            let icon_x = if swipe_x > 0.0 { background.left() + 24.0 } else { background.right() - 24.0 };
            let icon_color = if armed { view.palette.base } else { DANGER };
            widgets::paint_icon(ui, view, "trash", pos2(icon_x, background.center().y), 18.0, icon_color);
        }
        let rect = slot.translate(vec2(swipe_x, offset));
        if swipe_x != 0.0 {
            ui.painter().rect_filled(rect, CornerRadius::same(8), view.palette.surface0);
        } else if response.hovered() && !reordering {
            ui.painter().rect_filled(rect, CornerRadius::same(8), view.palette.hover());
        }
        let grip_hot = grip_response.hovered() && !reordering;
        paint_row(ui, view, track, rect, current, opacity, grip_hot);
    }

    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    if response.clicked() && !removed {
        player.jump(position);
    }
    let cover = track.cover();
    let header = menu::Header { cover: cover.as_deref(), title: &track.title, subtitle: &track.artist, round: false };
    menu::show(&response, view, header, |ui, view| {
        if !current {
            if menu::item(ui, view, "play", t("Играть")) {
                player.jump(position);
            }
            let next = index.is_some_and(|current| position == current + 1);
            if !next && menu::item(ui, view, "next", t("Играть следующим")) {
                if let Some(current) = index {
                    let target = if position > current { current + 1 } else { current };
                    player.move_track(position, target);
                }
            }
            if menu::item(ui, view, "close", t("Убрать из очереди")) {
                player.remove(position);
            }
            menu::separator(ui, view);
        }
        widgets::track_menu_body(ui, view, track, false);
        menu::separator(ui, view);
        if menu::item(ui, view, "trash", t("Очистить следующие")) {
            player.clear_upcoming();
        }
    });
    slot
}

fn paint_row(ui: &Ui, view: &mut View, track: &Track, rect: Rect, current: bool, opacity: f32, grip_hot: bool) {
    let cover = Rect::from_min_size(pos2(rect.left() + 8.0, rect.center().y - 20.0), egui::Vec2::splat(40.0));
    widgets::paint_cover_zoom(ui, view, track.cover().as_deref(), cover, 10.0, if track.album.is_empty() { &track.title } else { &track.album }, 1.0, opacity);
    let text_left = cover.right() + 10.0;
    let grip_center = pos2(rect.right() - 8.0 - GRIP / 2.0, rect.center().y);
    let grip_color = if grip_hot { view.palette.text } else { alpha(view.palette.muted(), 0.8) };
    widgets::paint_icon(ui, view, "grip", grip_center, 16.0, grip_color);
    let mut time_right = rect.right() - 8.0 - GRIP - 8.0;
    if current {
        let dot = pos2(time_right - 4.0, rect.center().y);
        ui.painter().circle_filled(dot, 4.0, view.palette.accent);
        time_right -= 8.0 + 10.0;
    }
    let muted = alpha(view.palette.muted(), opacity);
    let time = widgets::galley(ui, &format_duration(track.duration), theme::mono(13.0, 400), muted, 0.0);
    ui.painter().galley(pos2(time_right - time.size().x, rect.center().y - time.size().y / 2.0), time.clone(), muted);
    let text_right = time_right - time.size().x - 10.0;
    let title_color = alpha(if current { view.palette.accent } else { view.palette.text }, opacity);
    let title = widgets::elided(ui, &track.title, theme::mono(15.0, 500), title_color, text_right - text_left);
    let mut artist_x = text_left;
    let top = rect.center().y - title.size().y + 1.0;
    if track.is_youtube() {
        artist_x += yt_badge(ui, pos2(text_left, rect.center().y + 10.0)) + 6.0;
    }
    let artist = widgets::elided(ui, &track.artist, theme::mono(13.0, 400), muted, text_right - artist_x);
    ui.painter().galley(pos2(text_left, top), title, title_color);
    ui.painter().galley(pos2(artist_x, rect.center().y + 2.0), artist, muted);
}
