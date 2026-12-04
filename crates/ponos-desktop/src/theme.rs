use std::f32::consts::PI;

use egui::epaint::text::{FontTweak, VariationCoords};
use egui::{Color32, CornerRadius, FontFamily, FontId, Stroke, TextStyle, Visuals};

pub const DANGER: Color32 = Color32::from_rgb(0xf3, 0x8b, 0xa8);
const MONO_BYTES: &[u8] = include_bytes!("../assets/fonts/JetBrainsMono-Variable.ttf");
const DISPLAY_BYTES: &[u8] = include_bytes!("../assets/fonts/Unbounded.ttf");
const MONO_WEIGHTS: [u16; 5] = [400, 500, 600, 700, 800];
const DISPLAY_WEIGHTS: [u16; 4] = [600, 700, 800, 900];

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Palette {
    pub base: Color32,
    pub crust: Color32,
    pub mantle: Color32,
    pub surface0: Color32,
    pub surface1: Color32,
    pub surface2: Color32,
    pub overlay0: Color32,
    pub overlay1: Color32,
    pub overlay2: Color32,
    pub subtext0: Color32,
    pub subtext1: Color32,
    pub text: Color32,
    pub accent: Color32,
    pub on_accent: Color32,
}

fn hsl(hue: f32, saturation: f32, lightness: f32) -> Color32 {
    let hue = (hue % 360.0 + 360.0) % 360.0;
    let chroma = (1.0 - (2.0 * lightness - 1.0).abs()) * saturation;
    let x = chroma * (1.0 - ((hue / 60.0) % 2.0 - 1.0).abs());
    let m = lightness - chroma / 2.0;
    let (r, g, b) = match hue {
        hue if hue < 60.0 => (chroma, x, 0.0),
        hue if hue < 120.0 => (x, chroma, 0.0),
        hue if hue < 180.0 => (0.0, chroma, x),
        hue if hue < 240.0 => (0.0, x, chroma),
        hue if hue < 300.0 => (x, 0.0, chroma),
        _ => (chroma, 0.0, x),
    };
    let channel = |part: f32| ((part + m) * 255.0).round().clamp(0.0, 255.0) as u8;
    Color32::from_rgb(channel(r), channel(g), channel(b))
}

fn offset(hue: f32, saturation: f32, lightness: f32, factor: f32) -> Color32 {
    hsl(hue, (saturation * factor).clamp(0.0, 1.0), (0.1 + lightness).clamp(0.0, 1.0))
}

impl Palette {
    pub fn build(hue: f32, base_saturation: f32, accent_hue: f32, accent_saturation: f32) -> Palette {
        let tint = (base_saturation * 0.6).min(0.42);
        Palette {
            base: offset(hue, tint, 0.0, 1.0),
            crust: offset(hue, tint, -0.045, 1.0),
            mantle: offset(hue, tint, -0.025, 1.0),
            surface0: offset(hue, tint, 0.07, 1.0),
            surface1: offset(hue, tint, 0.12, 1.0),
            surface2: offset(hue, tint, 0.18, 0.8),
            overlay0: offset(hue, tint, 0.30, 0.6),
            overlay1: offset(hue, tint, 0.37, 0.55),
            overlay2: offset(hue, tint, 0.44, 0.5),
            subtext0: offset(hue, tint, 0.53, 0.45),
            subtext1: offset(hue, tint, 0.62, 0.4),
            text: offset(hue, tint, 0.72, 0.35),
            accent: hsl(accent_hue, accent_saturation, 0.72),
            on_accent: hsl(accent_hue, accent_saturation * 0.6, 0.08),
        }
    }

    pub fn neutral() -> Palette {
        Palette::build(0.0, 0.0, 0.0, 0.0)
    }

    pub fn from_rgba(pixels: &[u8]) -> Palette {
        const BUCKETS: usize = 18;
        let mut weight = [0f32; BUCKETS];
        let mut vivid = [0f32; BUCKETS];
        let mut x = [0f32; BUCKETS];
        let mut y = [0f32; BUCKETS];
        let mut saturation_sum = [0f32; BUCKETS];
        let mut total = 0usize;
        for pixel in pixels.as_chunks::<4>().0 {
            if pixel[3] >= 128 {
                let (hue, saturation, lightness) = rgb_to_hsl(pixel[0], pixel[1], pixel[2]);
                let chroma = saturation * (1.0 - (2.0 * lightness - 1.0).abs());
                let sample_weight = 0.15 + chroma;
                let bucket = ((hue / (360.0 / BUCKETS as f32)) as usize) % BUCKETS;
                let radians = hue * PI / 180.0;
                weight[bucket] += sample_weight;
                vivid[bucket] += chroma * chroma * (1.0 - (lightness - 0.55).abs());
                x[bucket] += radians.cos() * sample_weight;
                y[bucket] += radians.sin() * sample_weight;
                saturation_sum[bucket] += saturation * sample_weight;
                total += 1;
            }
        }
        if total == 0 {
            return Palette::build(0.0, 0.0, 0.0, 0.0);
        }
        let dominant = (0..BUCKETS).fold(0, |best, bucket| if weight[bucket] > weight[best] { bucket } else { best });
        let brightest = (0..BUCKETS).fold(0, |best, bucket| if vivid[bucket] > vivid[best] { bucket } else { best });
        let circular = |bucket: usize| (y[bucket].atan2(x[bucket]) * 180.0 / PI + 360.0) % 360.0;
        let base_hue = circular(dominant);
        let base_saturation = if weight[dominant] > 0.0 { saturation_sum[dominant] / weight[dominant] } else { 0.0 };
        let colorful = vivid[brightest] / total as f32 > 0.004;
        let accent_hue = if colorful { circular(brightest) } else { base_hue };
        let accent_saturation = if colorful { (saturation_sum[brightest] / weight[brightest]).clamp(0.6, 0.9) } else { 0.12 };
        Palette::build(base_hue, base_saturation, accent_hue, accent_saturation)
    }

    pub fn lerp(&self, target: &Palette, t: f32) -> Palette {
        let mix = |from: Color32, to: Color32| {
            let channel = |a: u8, b: u8| (a as f32 + (b as f32 - a as f32) * t).round() as u8;
            Color32::from_rgb(channel(from.r(), to.r()), channel(from.g(), to.g()), channel(from.b(), to.b()))
        };
        Palette {
            base: mix(self.base, target.base),
            crust: mix(self.crust, target.crust),
            mantle: mix(self.mantle, target.mantle),
            surface0: mix(self.surface0, target.surface0),
            surface1: mix(self.surface1, target.surface1),
            surface2: mix(self.surface2, target.surface2),
            overlay0: mix(self.overlay0, target.overlay0),
            overlay1: mix(self.overlay1, target.overlay1),
            overlay2: mix(self.overlay2, target.overlay2),
            subtext0: mix(self.subtext0, target.subtext0),
            subtext1: mix(self.subtext1, target.subtext1),
            text: mix(self.text, target.text),
            accent: mix(self.accent, target.accent),
            on_accent: mix(self.on_accent, target.on_accent),
        }
    }

    pub fn elevated(&self) -> Color32 {
        mix_colors(self.surface0, self.base, 0.55)
    }

    pub fn hover(&self) -> Color32 {
        self.surface0
    }

    pub fn border(&self) -> Color32 {
        self.surface0
    }

    pub fn muted(&self) -> Color32 {
        self.subtext0
    }

    pub fn faint(&self) -> Color32 {
        self.overlay1
    }

    pub fn accent_soft(&self) -> Color32 {
        alpha(self.accent, 0.16)
    }

    pub fn accent_line(&self) -> Color32 {
        alpha(self.accent, 0.45)
    }

    pub fn glass(&self) -> Color32 {
        alpha(self.mantle, 0.9)
    }

}

pub fn alpha(color: Color32, amount: f32) -> Color32 {
    let amount = amount.clamp(0.0, 1.0);
    Color32::from_rgba_unmultiplied(color.r(), color.g(), color.b(), (color.a() as f32 * amount).round() as u8)
}

pub fn over(top: Color32, bottom: Color32) -> Color32 {
    let [r, g, b, a] = top.to_srgba_unmultiplied();
    mix_colors(Color32::from_rgb(r, g, b), bottom, a as f32 / 255.0)
}

pub fn mix_colors(first: Color32, second: Color32, amount: f32) -> Color32 {
    let channel = |a: u8, b: u8| (a as f32 * amount + b as f32 * (1.0 - amount)).round() as u8;
    Color32::from_rgb(channel(first.r(), second.r()), channel(first.g(), second.g()), channel(first.b(), second.b()))
}

fn rgb_to_hsl(red: u8, green: u8, blue: u8) -> (f32, f32, f32) {
    let r = red as f32 / 255.0;
    let g = green as f32 / 255.0;
    let b = blue as f32 / 255.0;
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let lightness = (max + min) / 2.0;
    if max == min {
        return (0.0, 0.0, lightness);
    }
    let delta = max - min;
    let saturation = if lightness > 0.5 { delta / (2.0 - max - min) } else { delta / (max + min) };
    let mut hue = if max == r {
        ((g - b) / delta + if g < b { 6.0 } else { 0.0 }) * 60.0
    } else if max == g {
        ((b - r) / delta + 2.0) * 60.0
    } else {
        ((r - g) / delta + 4.0) * 60.0
    };
    if hue < 0.0 {
        hue += 360.0;
    }
    (hue, saturation, lightness)
}

pub fn install_fonts(ctx: &egui::Context) {
    let mut fonts = egui::FontDefinitions::default();
    let fallback: Vec<String> = fonts.families[&FontFamily::Proportional].clone();
    let mut register = |name: String, bytes: &'static [u8], weight: u16| {
        let tweak = FontTweak { coords: VariationCoords::new([("wght", weight as f32)]), ..FontTweak::default() };
        fonts.font_data.insert(name.clone(), egui::FontData::from_static(bytes).tweak(tweak).into());
        let mut family = vec![name.clone()];
        family.extend(fallback.iter().cloned());
        fonts.families.insert(FontFamily::Name(name.into()), family);
    };
    for weight in MONO_WEIGHTS {
        register(format!("mono{weight}"), MONO_BYTES, weight);
    }
    for weight in DISPLAY_WEIGHTS {
        register(format!("display{weight}"), DISPLAY_BYTES, weight);
    }
    fonts.families.entry(FontFamily::Proportional).or_default().insert(0, "mono400".into());
    fonts.families.entry(FontFamily::Monospace).or_default().insert(0, "mono400".into());
    ctx.set_fonts(fonts);
}

fn nearest(weights: &[u16], weight: u16) -> u16 {
    weights.iter().copied().min_by_key(|candidate| candidate.abs_diff(weight)).unwrap_or(weights[0])
}

pub fn mono(size: f32, weight: u16) -> FontId {
    FontId::new(size, FontFamily::Name(format!("mono{}", nearest(&MONO_WEIGHTS, weight)).into()))
}

pub fn display(size: f32, weight: u16) -> FontId {
    FontId::new(size, FontFamily::Name(format!("display{}", nearest(&DISPLAY_WEIGHTS, weight)).into()))
}

pub fn apply(ctx: &egui::Context, palette: &Palette) {
    let mut visuals = Visuals::dark();
    visuals.override_text_color = Some(palette.text);
    visuals.panel_fill = palette.base;
    visuals.window_fill = palette.surface0;
    visuals.extreme_bg_color = palette.elevated();
    visuals.faint_bg_color = palette.elevated();
    visuals.hyperlink_color = palette.accent;
    visuals.selection.bg_fill = alpha(palette.accent, 0.35);
    visuals.selection.stroke = Stroke::new(1.0, palette.accent);
    visuals.text_cursor.stroke = Stroke::new(2.0, palette.accent);
    visuals.window_stroke = Stroke::new(1.0, palette.border());
    visuals.window_corner_radius = CornerRadius::same(12);
    visuals.menu_corner_radius = CornerRadius::same(10);
    visuals.popup_shadow = egui::Shadow { offset: [0, 8], blur: 24, spread: 0, color: Color32::from_black_alpha(110) };
    let radius = CornerRadius::same(8);
    visuals.widgets.noninteractive.bg_fill = palette.base;
    visuals.widgets.noninteractive.weak_bg_fill = palette.base;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, palette.border());
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0, palette.text);
    visuals.widgets.noninteractive.corner_radius = radius;
    visuals.widgets.inactive.bg_fill = palette.surface0;
    visuals.widgets.inactive.weak_bg_fill = Color32::TRANSPARENT;
    visuals.widgets.inactive.bg_stroke = Stroke::NONE;
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0, palette.text);
    visuals.widgets.inactive.corner_radius = radius;
    visuals.widgets.hovered.bg_fill = palette.surface1;
    visuals.widgets.hovered.weak_bg_fill = palette.hover();
    visuals.widgets.hovered.bg_stroke = Stroke::NONE;
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0, palette.text);
    visuals.widgets.hovered.corner_radius = radius;
    visuals.widgets.active.bg_fill = palette.surface2;
    visuals.widgets.active.weak_bg_fill = palette.surface1;
    visuals.widgets.active.bg_stroke = Stroke::NONE;
    visuals.widgets.active.fg_stroke = Stroke::new(1.0, palette.text);
    visuals.widgets.active.corner_radius = radius;
    visuals.widgets.open = visuals.widgets.active;
    ctx.set_visuals(visuals);
}

pub fn install_styles(ctx: &egui::Context) {
    ctx.all_styles_mut(|style| {
        style.text_styles.insert(TextStyle::Body, mono(16.0, 400));
        style.text_styles.insert(TextStyle::Button, mono(15.0, 500));
        style.text_styles.insert(TextStyle::Small, mono(14.0, 400));
        style.text_styles.insert(TextStyle::Heading, display(19.0, 700));
        style.text_styles.insert(TextStyle::Monospace, mono(15.0, 400));
        style.spacing.item_spacing = egui::vec2(10.0, 10.0);
        style.spacing.button_padding = egui::vec2(12.0, 8.0);
        style.spacing.menu_margin = egui::Margin::same(6);
        style.spacing.interact_size.y = 32.0;
        style.spacing.scroll = egui::style::ScrollStyle::thin();
        style.interaction.selectable_labels = false;
    });
}
