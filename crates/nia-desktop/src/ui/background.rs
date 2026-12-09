use egui::{Color32, Pos2, Rect, Ui, Vec2, pos2, vec2};

use super::View;
use super::widgets::{self, EASE_OUT, bezier};
use crate::art::LayerKind;

const MOSAIC_TILES: usize = 24;
const MOSAIC_COLUMNS: usize = 6;
const MOSAIC_GAP: f32 = 18.0;
const LAYER_SCALE: f32 = 0.035;

#[derive(Debug, Clone, PartialEq, Default)]
pub enum Background {
    #[default]
    None,
    Mosaic { covers: Vec<String>, opacity: f32 },
    Backdrop(String),
}

pub fn paint(ui: &Ui, view: &mut View, viewport: Rect, background: &Background, opened: f64) {
    match background {
        Background::None => {}
        Background::Mosaic { covers, opacity } => mosaic(ui, view, viewport, covers, *opacity, opened),
        Background::Backdrop(url) => backdrop(ui, view, viewport, url),
    }
}

fn mosaic(ui: &Ui, view: &mut View, viewport: Rect, covers: &[String], opacity: f32, opened: f64) {
    let opacity = opacity * view.config.background_opacity.clamp(0.0, 1.0);
    if covers.is_empty() || opacity <= 0.0 {
        return;
    }
    let width = viewport.width();
    let cell = (width - MOSAIC_GAP * 2.0 - MOSAIC_GAP * (MOSAIC_COLUMNS as f32 - 1.0)) / MOSAIC_COLUMNS as f32;
    let rows = MOSAIC_TILES.div_ceil(MOSAIC_COLUMNS);
    let grid = Rect::from_min_size(viewport.min, vec2(width, MOSAIC_GAP * 2.0 + cell * rows as f32 + MOSAIC_GAP * (rows as f32 - 1.0)));
    let pivot = grid.center();
    let angle = -8.0f32.to_radians();
    let scale = 1.3;
    let intro = bezier(EASE_OUT, widgets::progress(view, opened, 0.0, 0.9));
    let tile_scale = scale * (0.85 + 0.15 * intro);
    let height = viewport.height();
    let top = viewport.top();
    let mask = move |point: Pos2| {
        let fraction = ((point.y - top) / height).clamp(0.0, 1.0);
        let fade = if fraction <= 0.4 { 1.0 } else { 1.0 - 0.6 * (fraction - 0.4) / 0.6 };
        fade * opacity * intro
    };
    for index in 0..MOSAIC_TILES {
        let url = &covers[(index * 7 + index / covers.len()) % covers.len()];
        let column = index % MOSAIC_COLUMNS;
        let row = index / MOSAIC_COLUMNS;
        let local = pos2(
            grid.left() + MOSAIC_GAP + column as f32 * (cell + MOSAIC_GAP) + cell / 2.0,
            grid.top() + MOSAIC_GAP + row as f32 * (cell + MOSAIC_GAP) + cell / 2.0,
        );
        let offset = (local - pivot) * scale;
        let (sin, cos) = angle.sin_cos();
        let center = pivot + vec2(offset.x * cos - offset.y * sin, offset.x * sin + offset.y * cos);
        let size = Vec2::splat(cell * tile_scale);
        let Some(texture) = view.vectors.mini(url, size, None) else {
            continue;
        };
        let rect = Rect::from_center_size(center, size);
        widgets::paint_grid(ui, texture.id(), rect, angle, center, 14.0 * scale, Color32::WHITE, 16, &mask);
    }
}

fn backdrop(ui: &Ui, view: &mut View, viewport: Rect, url: &str) {
    let factor = view.config.art_opacity.clamp(0.0, 1.0);
    if factor <= 0.0 {
        return;
    }
    let Some(layers) = view.vectors.layers(url, viewport.size(), view.palette.accent, None) else {
        return;
    };
    let levels = view.spectrum.levels;
    let height = viewport.height();
    let top = viewport.top();
    for kind in [LayerKind::Shapes, LayerKind::Strokes] {
        for (band, layer_kind, texture) in &layers {
            if *layer_kind != kind {
                continue;
            }
            let level = levels[*band];
            let opacity = (0.72 + level * 0.28) * crate::art::BACKDROP_ALPHA * factor;
            let mask = move |point: Pos2| {
                let fraction = ((point.y - top) / height).clamp(0.0, 1.0);
                let fade = if fraction <= 0.55 { 1.0 } else { 1.0 - 0.45 * (fraction - 0.55) / 0.45 };
                fade * opacity
            };
            let rect = Rect::from_center_size(viewport.center(), viewport.size() * (1.0 + level * LAYER_SCALE));
            widgets::paint_grid(ui, texture.id(), rect, 0.0, rect.center(), 0.0, Color32::WHITE, 8, &mask);
        }
    }
}
