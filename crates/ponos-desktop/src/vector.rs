use std::collections::HashMap;
use std::fmt::Write;
use std::hash::{Hash, Hasher};
use std::path::PathBuf;
use std::sync::Arc;

use egui::{Color32, ColorImage, TextureHandle, TextureOptions, Vec2, vec2};
use parking_lot::{Condvar, Mutex};
use skrifa::instance::Size;
use skrifa::outline::{DrawSettings, OutlinePen};
use skrifa::{FontRef, MetadataProvider};

use crate::api::Api;
use crate::art::{self, CoverLines, LayerKind, Rgb};

const WORKERS: usize = 3;
const KEEP_TEXTURES: usize = 600;
const DISPLAY_FONT: &[u8] = include_bytes!("../assets/fonts/Unbounded.ttf");
const LOGO: &str = include_str!("../assets/logo.svg");

const ICONS: [(&str, &str); 36] = [
    ("play", "M8 5.5v13a1 1 0 0 0 1.5.86l10.5-6.5a1 1 0 0 0 0-1.72L9.5 4.64A1 1 0 0 0 8 5.5z"),
    ("pause", "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z"),
    ("next", "M6 5.5v13l9-6.5zM16 5h2.5v14H16z"),
    ("prev", "M18 5.5v13l-9-6.5zM5.5 5H8v14H5.5z"),
    ("shuffle", "M16 4h4v4M4 20 20 4M20 16v4h-4M15 15l5 5M4 4l5 5"),
    ("repeat", "M17 2l3 3-3 3M4 11V9a4 4 0 0 1 4-4h12M7 22l-3-3 3-3M20 13v2a4 4 0 0 1-4 4H4"),
    ("queue", "M4 6h12M4 12h12M4 18h8M18 14v6l4-3z"),
    ("volume", "M4 9v6h4l5 4V5L8 9zM16 8.5a5 5 0 0 1 0 7M18.5 6a8.5 8.5 0 0 1 0 12"),
    ("home", "M3 11 12 3l9 8M5 9.5V21h5v-6h4v6h5V9.5"),
    ("albums", "M4 4h16v16H4zM12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8z"),
    ("artists", "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21a8 8 0 0 1 16 0"),
    ("search", "M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4"),
    (
        "settings",
        "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM4 12h2M18 12h2M12 4v2M12 18v2M6.3 6.3l1.4 1.4M16.3 16.3l1.4 1.4M6.3 17.7l1.4-1.4M16.3 7.7l1.4-1.4",
    ),
    ("close", "M6 6l12 12M18 6 6 18"),
    ("plus", "M12 5v14M5 12h14"),
    ("down", "M6 9l6 6 6-6"),
    ("up", "M6 15l6-6 6 6"),
    ("expand", "M15 4h5v5M9 20H4v-5M20 4l-6 6M4 20l6-6"),
    ("mute", "M4 9v6h4l5 4V5L8 9zM17 9l5 6M22 9l-5 6"),
    ("clock", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7v5l3 2"),
    ("download", "M12 4v11M7 10l5 5 5-5M5 20h14"),
    ("check", "M5 12l5 5 9-10"),
    ("trash", "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"),
    (
        "radio",
        "M4.9 19.1a10 10 0 0 1 0-14.2M19.1 4.9a10 10 0 0 1 0 14.2M7.8 16.2a6 6 0 0 1 0-8.4M16.2 7.8a6 6 0 0 1 0 8.4M12 11a1 1 0 1 0 0 2 1 1 0 0 0 0-2z",
    ),
    ("dice", "M5 4h14a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM8.5 8.5h.01M15.5 15.5h.01M12 12h.01"),
    ("back", "M15 6l-6 6 6 6"),
    ("forward", "M9 6l6 6-6 6"),
    ("more", "M5 12h.01M12 12h.01M19 12h.01"),
    ("grip", "M9 5h.01M15 5h.01M9 12h.01M15 12h.01M9 19h.01M15 19h.01"),
    ("headphones", "M4 15v-3a8 8 0 0 1 16 0v3M4 15h3v5H5a1 1 0 0 1-1-1zM20 15h-3v5h2a1 1 0 0 0 1-1z"),
    ("upload", "M12 20V9M7 14l5-5 5 5M5 4h14"),
    ("peer", "M3 5h12v8H3zM7 17h4M9 13v4M16 8h5v12h-5M18.5 17h.01"),
    ("sync", "M20 7a8 8 0 0 0-14.3-2.3L4 7M4 3v4h4M4 17a8 8 0 0 0 14.3 2.3L20 17M20 21v-4h-4"),
    ("unlink", "M15 5.6l.7-.7a4 4 0 0 1 5.6 5.6l-.7.7M9 18.4l-.7.7a4 4 0 0 1-5.6-5.6l.7-.7M4 4l16 16"),
    ("wifi", "M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01"),
    ("link", "M10 14a4 4 0 0 0 5.66 0l3-3a4 4 0 0 0-5.66-5.66l-1 1M14 10a4 4 0 0 0-5.66 0l-3 3a4 4 0 0 0 5.66 5.66l1-1"),
];
const FILLED: [&str; 4] = ["play", "pause", "next", "prev"];

enum Job {
    Lines(String),
    Raster { key: String, svg: String },
    Text { key: String, text: String, size: f32, stroke: f32, spacing: f32, stretch: Vec2 },
}

enum Done {
    Lines(String, Option<Arc<CoverLines>>),
    Image(String, Option<(ColorImage, Vec2)>),
}

#[derive(Default)]
struct Queue {
    jobs: Vec<Job>,
    done: Vec<Done>,
}

enum Slot<T> {
    Pending,
    Ready(T),
    Failed,
}

struct Texture {
    slot: Slot<(TextureHandle, Vec2)>,
    used: u64,
}

pub struct Vectors {
    ctx: egui::Context,
    shared: Arc<(Mutex<Queue>, Condvar)>,
    lines: HashMap<String, Slot<Arc<CoverLines>>>,
    textures: HashMap<String, Texture>,
    metrics: Mutex<HashMap<(String, u32, u32), TextMetrics>>,
    frame: u64,
}

impl Vectors {
    pub fn new(ctx: &egui::Context, api: &Api, cache: PathBuf) -> Vectors {
        let shared: Arc<(Mutex<Queue>, Condvar)> = Arc::new((Mutex::new(Queue::default()), Condvar::new()));
        let _ = std::fs::create_dir_all(&cache);
        for _ in 0..WORKERS {
            let shared = shared.clone();
            let api = api.clone();
            let ctx = ctx.clone();
            let cache = cache.clone();
            std::thread::spawn(move || worker(shared, api, ctx, cache));
        }
        Vectors { ctx: ctx.clone(), shared, lines: HashMap::new(), textures: HashMap::new(), metrics: Mutex::new(HashMap::new()), frame: 0 }
    }

    pub fn begin_frame(&mut self) {
        self.frame += 1;
        let done: Vec<Done> = std::mem::take(&mut self.shared.0.lock().done);
        for result in done {
            match result {
                Done::Lines(url, lines) => {
                    self.lines.insert(url, lines.map(Slot::Ready).unwrap_or(Slot::Failed));
                }
                Done::Image(key, image) => {
                    let slot = match image {
                        Some((image, size)) => Slot::Ready((self.ctx.load_texture(&key, image, TextureOptions::LINEAR), size)),
                        None => Slot::Failed,
                    };
                    let used = self.textures.get(&key).map(|texture| texture.used).unwrap_or(self.frame);
                    self.textures.insert(key, Texture { slot, used });
                }
            }
        }
        if self.textures.len() > KEEP_TEXTURES {
            let frame = self.frame;
            self.textures.retain(|_, texture| texture.used + 90 > frame || matches!(texture.slot, Slot::Pending));
        }
    }

    fn push(&self, job: Job) {
        let (queue, signal) = &*self.shared;
        queue.lock().jobs.push(job);
        signal.notify_one();
    }

    pub fn lines(&mut self, url: &str) -> Option<Arc<CoverLines>> {
        match self.lines.get(url) {
            Some(Slot::Ready(lines)) => Some(lines.clone()),
            Some(_) => None,
            None => {
                self.lines.insert(url.to_string(), Slot::Pending);
                self.push(Job::Lines(url.to_string()));
                None
            }
        }
    }

    fn texture(&mut self, key: &str, make: impl FnOnce() -> Option<Job>) -> Option<(TextureHandle, Vec2)> {
        let frame = self.frame;
        if let Some(texture) = self.textures.get_mut(key) {
            texture.used = frame;
            return match &texture.slot {
                Slot::Ready(ready) => Some(ready.clone()),
                _ => None,
            };
        }
        let job = make()?;
        self.textures.insert(key.to_string(), Texture { slot: Slot::Pending, used: frame });
        self.push(job);
        None
    }

    pub fn icon(&mut self, name: &str, size: f32) -> Option<TextureHandle> {
        let pixels = (size * self.ctx.pixels_per_point()).round().max(4.0) as u32;
        let key = format!("icon|{name}|{pixels}");
        let frame = self.frame;
        if let Some(texture) = self.textures.get_mut(&key) {
            texture.used = frame;
            return match &texture.slot {
                Slot::Ready((handle, _)) => Some(handle.clone()),
                _ => None,
            };
        }
        let path = ICONS.iter().find(|(icon, _)| *icon == name).map(|(_, path)| *path)?;
        let paint = if FILLED.contains(&name) {
            r##"fill="#fff" stroke="none""##
        } else {
            r##"fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round""##
        };
        let svg = format!(r#"<svg xmlns="http://www.w3.org/2000/svg" width="{pixels}" height="{pixels}" viewBox="0 0 24 24"><path d="{path}" {paint}/></svg>"#);
        let image = rasterize(&svg)?;
        let handle = self.ctx.load_texture(&key, image, TextureOptions::LINEAR);
        self.textures.insert(key, Texture { slot: Slot::Ready((handle.clone(), Vec2::splat(size))), used: frame });
        Some(handle)
    }

    pub fn logo(&mut self, size: Vec2) -> Option<TextureHandle> {
        let ppp = self.ctx.pixels_per_point();
        let (width, height) = ((size.x * ppp).round() as u32, (size.y * ppp).round() as u32);
        let key = format!("logo|{width}x{height}");
        if let Some(texture) = self.textures.get_mut(&key) {
            texture.used = self.frame;
            if let Slot::Ready((handle, _)) = &texture.slot {
                return Some(handle.clone());
            }
            return None;
        }
        let svg = LOGO.replacen("<svg ", &format!(r#"<svg width="{width}" height="{height}" preserveAspectRatio="xMidYMax meet" "#), 1);
        let image = rasterize(&svg)?;
        let handle = self.ctx.load_texture(&key, image, TextureOptions::LINEAR);
        self.textures.insert(key, Texture { slot: Slot::Ready((handle.clone(), size)), used: self.frame });
        Some(handle)
    }

    pub fn mini(&mut self, url: &str, size: Vec2, target: Option<&[Rgb]>) -> Option<TextureHandle> {
        let lines = self.lines(url)?;
        let ppp = self.ctx.pixels_per_point();
        let bucket = |value: f32| ((value * ppp / 32.0).ceil() * 32.0).max(32.0);
        let (width, height) = (bucket(size.x), bucket(size.y));
        let target: Vec<Rgb> = match target {
            Some(target) if target.len() == lines.centers.len() => target.to_vec(),
            _ => lines.centers.clone(),
        };
        let mut hasher = std::collections::hash_map::DefaultHasher::new();
        for color in &target {
            for channel in color {
                (channel.round() as i32).hash(&mut hasher);
            }
        }
        let key = format!("mini|{url}|{width}x{height}|{:x}", hasher.finish());
        self.texture(&key, || Some(Job::Raster { key: key.clone(), svg: art::mini_svg(&lines, &target, width, height) })).map(|(handle, _)| handle)
    }

    pub fn layers(&mut self, url: &str, size: Vec2, accent: Color32, opaque: Option<Color32>) -> Option<Vec<(usize, LayerKind, TextureHandle)>> {
        let lines = self.lines(url)?;
        let ppp = self.ctx.pixels_per_point();
        let scale = (1920.0 / (size.x.max(size.y) * ppp)).min(1.0) * ppp;
        let bucket = |value: f32| ((value * scale / 64.0).ceil() * 64.0).max(64.0);
        let (width, height) = (bucket(size.x), bucket(size.y));
        let accent = [accent.r(), accent.g(), accent.b()];
        let base = opaque.map(|color| [color.r(), color.g(), color.b()]);
        let mut result = Vec::new();
        let mut ready = true;
        for kind in [LayerKind::Shapes, LayerKind::Strokes] {
            for band in 0..art::BANDS {
                let key = format!(
                    "layer|{url}|{band}|{}|{width}x{height}|{}|{}",
                    kind == LayerKind::Shapes,
                    art::hex(accent),
                    base.map(art::hex).unwrap_or_default()
                );
                let job = || art::layer_svg(&lines, band, kind, accent, base, width, height).map(|svg| Job::Raster { key: key.clone(), svg });
                match self.texture(&key, job) {
                    Some((handle, _)) => result.push((band, kind, handle)),
                    None => {
                        if matches!(self.textures.get(&key).map(|texture| &texture.slot), Some(Slot::Pending)) {
                            ready = false;
                        }
                    }
                }
            }
        }
        ready.then_some(result)
    }

    /// Outline texture of `text`; `stretch` scales the glyph geometry itself, so the stroke keeps its width.
    pub fn outline_text(&mut self, text: &str, size: f32, stroke: f32, spacing: f32, stretch: Vec2) -> Option<(TextureHandle, Vec2)> {
        let ppp = self.ctx.pixels_per_point();
        let size = (size * ppp).round() / ppp;
        let stretch = vec2((stretch.x * 100.0).round() / 100.0, (stretch.y * 100.0).round() / 100.0);
        let key = format!("text|{text}|{size}|{stroke}|{spacing}|{}|{}|{ppp}", stretch.x, stretch.y);
        let text = text.to_string();
        self.texture(&key, || Some(Job::Text { key: key.clone(), text, size: size * ppp, stroke: stroke * ppp, spacing, stretch }))
            .map(|(handle, size)| (handle, size / ppp))
    }

    /// Width and the vertical extent of the glyph ink, measured from the top of the text canvas.
    pub fn text_metrics(&self, text: &str, size: f32, spacing: f32) -> TextMetrics {
        let key = (text.to_string(), size.to_bits(), spacing.to_bits());
        if let Some(metrics) = self.metrics.lock().get(&key) {
            return *metrics;
        }
        let metrics = measure_text(text, size, spacing);
        self.metrics.lock().insert(key, metrics);
        metrics
    }

    pub fn text_advance(&self, text: &str, size: f32, spacing: f32) -> f32 {
        layout_text(text, size, spacing, Vec2::splat(1.0)).advance
    }
}

fn worker(shared: Arc<(Mutex<Queue>, Condvar)>, api: Api, ctx: egui::Context, cache: PathBuf) {
    loop {
        let job = {
            let (queue, signal) = &*shared;
            let mut guard = queue.lock();
            while guard.jobs.is_empty() {
                signal.wait(&mut guard);
            }
            guard.jobs.pop()
        };
        let Some(job) = job else {
            continue;
        };
        let done = match job {
            Job::Lines(url) => Done::Lines(url.clone(), load_lines(&api, &cache, &url).map(Arc::new)),
            Job::Raster { key, svg } => Done::Image(key, rasterize(&svg).map(|image| (image, Vec2::ZERO))),
            Job::Text { key, text, size, stroke, spacing, stretch } => Done::Image(key, render_text(&text, size, stroke, spacing, stretch)),
        };
        shared.0.lock().done.push(done);
        ctx.request_repaint();
    }
}

fn cache_path(cache: &std::path::Path, url: &str) -> PathBuf {
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    url.hash(&mut hasher);
    cache.join(format!("{:016x}.json", hasher.finish()))
}

fn load_lines(api: &Api, cache: &std::path::Path, url: &str) -> Option<CoverLines> {
    let path = cache_path(cache, url);
    if let Ok(bytes) = std::fs::read(&path)
        && let Ok(lines) = serde_json::from_slice::<CoverLines>(&bytes)
    {
        return Some(lines);
    }
    let bytes = api.bytes(url).ok()?;
    let image = image::load_from_memory(&bytes).ok()?.to_rgba8();
    let lines = art::vectorize_image(&image)?;
    if let Ok(bytes) = serde_json::to_vec(&lines) {
        let _ = std::fs::write(&path, bytes);
    }
    Some(lines)
}

pub fn rasterize(svg: &str) -> Option<ColorImage> {
    let options = resvg::usvg::Options::default();
    let tree = resvg::usvg::Tree::from_str(svg, &options).ok()?;
    let size = tree.size().to_int_size();
    let mut pixmap = resvg::tiny_skia::Pixmap::new(size.width(), size.height())?;
    resvg::render(&tree, resvg::tiny_skia::Transform::default(), &mut pixmap.as_mut());
    Some(ColorImage::from_rgba_premultiplied([size.width() as usize, size.height() as usize], pixmap.data()))
}

#[derive(Clone, Copy)]
pub struct TextMetrics {
    pub width: f32,
    pub ink_left: f32,
    pub ink_right: f32,
    pub ink_top: f32,
    pub ink_bottom: f32,
}

struct TextLayout {
    path: String,
    width: f32,
    advance: f32,
    ink_left: f32,
    ink_right: f32,
    ink_top: f32,
    ink_bottom: f32,
}

struct SvgPen {
    path: String,
    x: f32,
    baseline: f32,
    stretch: Vec2,
    ink_left: f32,
    ink_right: f32,
    ink_top: f32,
    ink_bottom: f32,
}

impl SvgPen {
    fn point(&mut self, x: f32, y: f32) -> (f32, f32) {
        let py = (self.baseline - y) * self.stretch.y;
        self.ink_top = self.ink_top.min(py);
        self.ink_bottom = self.ink_bottom.max(py);
        let px = (self.x + x) * self.stretch.x;
        self.ink_left = self.ink_left.min(px);
        self.ink_right = self.ink_right.max(px);
        (px, py)
    }
}

impl OutlinePen for SvgPen {
    fn move_to(&mut self, x: f32, y: f32) {
        let (px, py) = self.point(x, y);
        let _ = write!(self.path, "M{px:.2} {py:.2}");
    }

    fn line_to(&mut self, x: f32, y: f32) {
        let (px, py) = self.point(x, y);
        let _ = write!(self.path, "L{px:.2} {py:.2}");
    }

    fn quad_to(&mut self, cx0: f32, cy0: f32, x: f32, y: f32) {
        let (cx, cy) = self.point(cx0, cy0);
        let (px, py) = self.point(x, y);
        let _ = write!(self.path, "Q{cx:.2} {cy:.2} {px:.2} {py:.2}");
    }

    fn curve_to(&mut self, cx0: f32, cy0: f32, cx1: f32, cy1: f32, x: f32, y: f32) {
        let (ax, ay) = self.point(cx0, cy0);
        let (bx, by) = self.point(cx1, cy1);
        let (px, py) = self.point(x, y);
        let _ = write!(self.path, "C{ax:.2} {ay:.2} {bx:.2} {by:.2} {px:.2} {py:.2}");
    }

    fn close(&mut self) {
        self.path.push('Z');
    }
}

fn layout_text(text: &str, size: f32, spacing: f32, stretch: Vec2) -> TextLayout {
    let Ok(font) = FontRef::new(DISPLAY_FONT) else {
        return TextLayout { path: String::new(), width: 0.0, advance: 0.0, ink_left: 0.0, ink_right: 0.0, ink_top: 0.0, ink_bottom: 0.0 };
    };
    let location = font.axes().location([("wght", 900.0)]);
    let metrics = font.metrics(Size::new(size), &location);
    let glyphs = font.glyph_metrics(Size::new(size), &location);
    let outlines = font.outline_glyphs();
    let charmap = font.charmap();
    let leading = (size - (metrics.ascent - metrics.descent)) / 2.0;
    let mut pen = SvgPen {
        path: String::new(),
        x: 0.0,
        baseline: leading + metrics.ascent,
        stretch,
        ink_left: f32::INFINITY,
        ink_right: f32::NEG_INFINITY,
        ink_top: f32::INFINITY,
        ink_bottom: f32::NEG_INFINITY,
    };
    let spacing = spacing * size;
    for character in text.to_uppercase().chars() {
        let glyph = charmap.map(character).unwrap_or_default();
        if let Some(outline) = outlines.get(glyph) {
            let _ = outline.draw(DrawSettings::unhinted(Size::new(size), &location), &mut pen);
        }
        pen.x += glyphs.advance_width(glyph).unwrap_or(0.0) + spacing;
    }
    let width = (pen.x - spacing).max(0.0) * stretch.x;
    let advance = pen.x * stretch.x;
    if pen.ink_top > pen.ink_bottom {
        pen.ink_top = 0.0;
        pen.ink_bottom = 0.0;
        pen.ink_left = 0.0;
        pen.ink_right = 0.0;
    }
    TextLayout { path: pen.path, width, advance, ink_left: pen.ink_left, ink_right: pen.ink_right, ink_top: pen.ink_top, ink_bottom: pen.ink_bottom }
}

/// Width and the extent of the glyph ink, measured from the top left corner of the text canvas.
pub fn measure_text(text: &str, size: f32, spacing: f32) -> TextMetrics {
    let layout = layout_text(text, size, spacing, Vec2::splat(1.0));
    TextMetrics { width: layout.width, ink_left: layout.ink_left, ink_right: layout.ink_right, ink_top: layout.ink_top, ink_bottom: layout.ink_bottom }
}

#[cfg(test)]
pub fn outline_path(text: &str, size: f32, spacing: f32, stretch: Vec2) -> String {
    layout_text(text, size, spacing, stretch).path
}

/// Outer outline of the glyphs: a doubled stroke masked by the glyph fill, so only its outer half stays
/// and the lines where the font's contours overlap inside a letter disappear.
pub fn outline_markup(path: &str, stroke: f32, color: &str, id: &str) -> String {
    format!(
        r##"<mask id="{id}" maskUnits="userSpaceOnUse" x="-100000" y="-100000" width="200000" height="200000"><rect x="-100000" y="-100000" width="200000" height="200000" fill="#fff"/><path d="{path}" fill="#000"/></mask><path d="{path}" fill="none" stroke="{color}" stroke-width="{}" stroke-linejoin="round" mask="url(#{id})"/>"##,
        stroke * 2.0
    )
}

fn render_text(text: &str, size: f32, stroke: f32, spacing: f32, stretch: Vec2) -> Option<(ColorImage, Vec2)> {
    let layout = layout_text(text, size, spacing, stretch);
    if layout.path.is_empty() {
        return None;
    }
    let path = layout.path;
    let pad = stroke.ceil() + 2.0;
    let canvas = vec2(layout.width + pad * 2.0, size * stretch.y + pad * 2.0);
    let svg = format!(
        r##"<svg xmlns="http://www.w3.org/2000/svg" width="{}" height="{}"><g transform="translate({pad} {pad})">{}</g></svg>"##,
        canvas.x.ceil(),
        canvas.y.ceil(),
        outline_markup(&path, stroke, "#fff", "glyphs")
    );
    rasterize(&svg).map(|image| (image, vec2(canvas.x.ceil(), canvas.y.ceil())))
}

pub fn text_padding(stroke: f32) -> f32 {
    stroke.ceil() + 2.0
}
