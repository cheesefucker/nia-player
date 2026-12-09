use std::collections::HashMap;
use std::fmt::Write;

use serde::{Deserialize, Serialize};

pub const BANDS: usize = 4;
const SIZE: f32 = 640.0;
const BLUR_RADIUS: i32 = 3;
const EDGE_PERCENTILE: f32 = 0.88;
const MIN_STROKE: usize = 40;
const MIN_POINTS: usize = 10;
const SMOOTH_RADIUS: usize = 2;
const SIMPLIFY_EPSILON: f32 = 0.6;
const TIER_LIMITS: [f32; 2] = [0.45, 0.75];
const CLUSTERS: usize = 8;
const CLUSTER_ITERATIONS: usize = 10;
const FIELD_SIZE: f32 = 112.0;
const FIELD_BLUR: i32 = 2;
const MIN_SHAPE_POINTS: usize = 8;
const MAX_SHAPES: usize = 140;
const GRAY_SATURATION: f32 = 0.1;
pub const BACKDROP_ALPHA: f32 = 0.34;
const BACKDROP_SHAPE_ALPHA: f32 = 0.3;
const OPAQUE_SHAPE_MIX: f32 = BACKDROP_ALPHA * BACKDROP_SHAPE_ALPHA * 0.8;
const NEIGHBORS: [(i32, i32); 8] = [(1, 0), (0, 1), (-1, 0), (0, -1), (1, 1), (-1, 1), (-1, -1), (1, -1)];

pub type Rgb = [f32; 3];
type Point = [f32; 2];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Shape {
    pub d: String,
    pub fill: Option<[u8; 3]>,
    pub band: usize,
    pub cluster: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StrokeGroup {
    pub d: String,
    pub stroke: Option<[u8; 3]>,
    pub tier: u8,
    pub band: usize,
    pub cluster: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CoverLines {
    pub width: u32,
    pub height: u32,
    pub shapes: Vec<Shape>,
    pub strokes: Vec<StrokeGroup>,
    pub colors: Vec<[u8; 3]>,
    pub centers: Vec<Rgb>,
    pub weights: Vec<f32>,
    pub dominant: usize,
}

struct EdgeMap {
    strength: Vec<f32>,
    rgb: Vec<u8>,
    width: usize,
    height: usize,
}

struct Chain {
    points: Vec<Point>,
    weight: f32,
    color: Rgb,
}

pub fn to_hsl(color: Rgb) -> (f32, f32, f32) {
    let r = color[0] / 255.0;
    let g = color[1] / 255.0;
    let b = color[2] / 255.0;
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let l = (max + min) / 2.0;
    let d = max - min;
    if d == 0.0 {
        return (0.0, 0.0, l);
    }
    let s = d / (1.0 - (2.0 * l - 1.0).abs());
    let h = if max == r {
        ((g - b) / d) % 6.0
    } else if max == g {
        (b - r) / d + 2.0
    } else {
        (r - g) / d + 4.0
    };
    ((h * 60.0 + 360.0) % 360.0, s, l)
}

pub fn hsl_rgb(h: f32, s: f32, l: f32) -> [u8; 3] {
    let s = s.clamp(0.0, 1.0);
    let l = l.clamp(0.0, 1.0);
    let k = |n: f32| (n + h / 30.0) % 12.0;
    let a = s * l.min(1.0 - l);
    let channel = |n: f32| ((l - a * (k(n) - 3.0).min(9.0 - k(n)).clamp(-1.0, 1.0)) * 255.0).round().clamp(0.0, 255.0) as u8;
    [channel(0.0), channel(8.0), channel(4.0)]
}

pub fn hex(color: [u8; 3]) -> String {
    format!("#{:02x}{:02x}{:02x}", color[0], color[1], color[2])
}

pub fn display_color(color: Rgb, lightness: [f32; 2]) -> Option<[u8; 3]> {
    let (h, s, l) = to_hsl(color);
    if s < GRAY_SATURATION {
        return None;
    }
    Some(hsl_rgb(h, (s * 1.4).clamp(0.5, 0.95), l.clamp(lightness[0], lightness[1])))
}

fn blur(source: &[f32], width: usize, height: usize, radius: i32) -> Vec<f32> {
    let sigma = radius as f32 * 0.7;
    let kernel: Vec<f32> = (-radius..=radius).map(|i| (-((i * i) as f32) / (2.0 * sigma * sigma)).exp()).collect();
    let sum: f32 = kernel.iter().sum();
    let normalized: Vec<f32> = kernel.iter().map(|weight| weight / sum).collect();
    let mut horizontal = vec![0.0; source.len()];
    let mut result = vec![0.0; source.len()];
    for y in 0..height {
        for x in 0..width {
            let mut acc = 0.0;
            for k in -radius..=radius {
                let sx = (x as i32 + k).clamp(0, width as i32 - 1) as usize;
                acc += source[y * width + sx] * normalized[(k + radius) as usize];
            }
            horizontal[y * width + x] = acc;
        }
    }
    for y in 0..height {
        for x in 0..width {
            let mut acc = 0.0;
            for k in -radius..=radius {
                let sy = (y as i32 + k).clamp(0, height as i32 - 1) as usize;
                acc += horizontal[sy * width + x] * normalized[(k + radius) as usize];
            }
            result[y * width + x] = acc;
        }
    }
    result
}

fn remove_short_strokes(strength: &mut [f32], width: usize, height: usize) {
    let mut visited = vec![false; strength.len()];
    let mut stack: Vec<usize> = Vec::new();
    let mut component: Vec<usize> = Vec::new();
    for start in 0..strength.len() {
        if visited[start] || strength[start] == 0.0 {
            continue;
        }
        stack.push(start);
        visited[start] = true;
        component.clear();
        while let Some(index) = stack.pop() {
            component.push(index);
            let x = (index % width) as i32;
            let y = (index / width) as i32;
            for dy in -1..=1 {
                for dx in -1..=1 {
                    let nx = x + dx;
                    let ny = y + dy;
                    if nx < 0 || ny < 0 || nx >= width as i32 || ny >= height as i32 {
                        continue;
                    }
                    let next = ny as usize * width + nx as usize;
                    if !visited[next] && strength[next] > 0.0 {
                        visited[next] = true;
                        stack.push(next);
                    }
                }
            }
        }
        if component.len() < MIN_STROKE {
            for index in &component {
                strength[*index] = 0.0;
            }
        }
    }
}

fn trace_edges(image: &image::RgbaImage) -> Option<EdgeMap> {
    let ratio = image.width() as f32 / image.height().max(1) as f32;
    let (width, height) = if ratio >= 1.0 { (SIZE as u32, (SIZE / ratio).round() as u32) } else { ((SIZE * ratio).round() as u32, SIZE as u32) };
    if width < 4 || height < 4 {
        return None;
    }
    let resized = image::imageops::resize(image, width, height, image::imageops::FilterType::Triangle);
    let (width, height) = (width as usize, height as usize);
    let rgb = resized.into_raw();
    let luma: Vec<f32> =
        (0..width * height).map(|i| (rgb[i * 4] as f32 * 0.299 + rgb[i * 4 + 1] as f32 * 0.587 + rgb[i * 4 + 2] as f32 * 0.114) / 255.0).collect();
    let smooth = blur(&luma, width, height, BLUR_RADIUS);
    let mut magnitude = vec![0.0f32; width * height];
    let mut direction = vec![0u8; width * height];
    for y in 1..height - 1 {
        for x in 1..width - 1 {
            let at = |dx: i32, dy: i32| smooth[(y as i32 + dy) as usize * width + (x as i32 + dx) as usize];
            let gx = at(1, -1) + 2.0 * at(1, 0) + at(1, 1) - at(-1, -1) - 2.0 * at(-1, 0) - at(-1, 1);
            let gy = at(-1, 1) + 2.0 * at(0, 1) + at(1, 1) - at(-1, -1) - 2.0 * at(0, -1) - at(1, -1);
            let index = y * width + x;
            magnitude[index] = gx.hypot(gy);
            let angle = (gy.atan2(gx).to_degrees() + 180.0) % 180.0;
            direction[index] = if !(22.5..157.5).contains(&angle) {
                0
            } else if angle < 67.5 {
                1
            } else if angle < 112.5 {
                2
            } else {
                3
            };
        }
    }
    let mut sorted = magnitude.clone();
    sorted.sort_by(|a, b| a.total_cmp(b));
    let threshold = sorted[(sorted.len() as f32 * EDGE_PERCENTILE) as usize].max(0.04);
    let mut strength = vec![0.0f32; width * height];
    let offsets: [(i32, i32); 4] = [(1, 0), (1, 1), (0, 1), (-1, 1)];
    for y in 1..height - 1 {
        for x in 1..width - 1 {
            let index = y * width + x;
            let m = magnitude[index];
            if m < threshold * 0.5 {
                continue;
            }
            let (dx, dy) = offsets[direction[index] as usize];
            let forward = (index as i32 + dy * width as i32 + dx) as usize;
            let backward = (index as i32 - dy * width as i32 - dx) as usize;
            if m < magnitude[forward] || m < magnitude[backward] {
                continue;
            }
            strength[index] = ((m - threshold * 0.5) / threshold).min(1.0);
        }
    }
    remove_short_strokes(&mut strength, width, height);
    Some(EdgeMap { strength, rgb, width, height })
}

fn walk_chains(map: &EdgeMap) -> Vec<Chain> {
    let EdgeMap { strength, rgb, width, height } = map;
    let (width, height) = (*width as i32, *height as i32);
    let mut visited = vec![false; strength.len()];
    let mut chains = Vec::new();
    let is_edge = |x: i32, y: i32| x >= 0 && y >= 0 && x < width && y < height && strength[(y * width + x) as usize] > 0.0;
    let degree = |x: i32, y: i32| NEIGHBORS.iter().filter(|(dx, dy)| is_edge(x + dx, y + dy)).count();
    let mut walk = |start: usize, visited: &mut Vec<bool>| {
        let mut points: Vec<Point> = Vec::new();
        let mut weight = 0.0;
        let mut color = [0.0f32; 3];
        let mut index = start as i64;
        while index >= 0 {
            let at = index as usize;
            visited[at] = true;
            let x = at as i32 % width;
            let y = at as i32 / width;
            points.push([x as f32, y as f32]);
            weight += strength[at];
            color[0] += rgb[at * 4] as f32;
            color[1] += rgb[at * 4 + 1] as f32;
            color[2] += rgb[at * 4 + 2] as f32;
            let mut next = -1i64;
            for (dx, dy) in NEIGHBORS {
                let nx = x + dx;
                let ny = y + dy;
                if is_edge(nx, ny) && !visited[(ny * width + nx) as usize] {
                    next = (ny * width + nx) as i64;
                    break;
                }
            }
            index = next;
        }
        if points.len() >= MIN_POINTS {
            let count = points.len() as f32;
            chains.push(Chain { weight: weight / count, color: [color[0] / count, color[1] / count, color[2] / count], points });
        }
    };
    for index in 0..strength.len() {
        let x = index as i32 % width;
        let y = index as i32 / width;
        if strength[index] > 0.0 && !visited[index] && degree(x, y) == 1 {
            walk(index, &mut visited);
        }
    }
    for index in 0..strength.len() {
        if strength[index] > 0.0 && !visited[index] {
            walk(index, &mut visited);
        }
    }
    chains
}

fn smooth_points(points: &[Point]) -> Vec<Point> {
    let last = points.len() - 1;
    points
        .iter()
        .enumerate()
        .map(|(i, point)| {
            if i == 0 || i == last {
                return *point;
            }
            let from = i.saturating_sub(SMOOTH_RADIUS);
            let to = (i + SMOOTH_RADIUS).min(last);
            let count = (to - from + 1) as f32;
            let (sx, sy) = points[from..=to].iter().fold((0.0, 0.0), |(sx, sy), p| (sx + p[0], sy + p[1]));
            [sx / count, sy / count]
        })
        .collect()
}

fn simplify(points: &[Point]) -> Vec<Point> {
    if points.len() < 3 {
        return points.to_vec();
    }
    let mut keep = vec![false; points.len()];
    keep[0] = true;
    keep[points.len() - 1] = true;
    let mut stack = vec![(0usize, points.len() - 1)];
    while let Some((first, last)) = stack.pop() {
        let [ax, ay] = points[first];
        let [bx, by] = points[last];
        let length = (bx - ax).hypot(by - ay);
        let length = if length == 0.0 { 1.0 } else { length };
        let mut farthest = None;
        let mut distance = SIMPLIFY_EPSILON;
        for (i, point) in points.iter().enumerate().take(last).skip(first + 1) {
            let d = ((by - ay) * point[0] - (bx - ax) * point[1] + bx * ay - by * ax).abs() / length;
            if d > distance {
                distance = d;
                farthest = Some(i);
            }
        }
        if let Some(farthest) = farthest {
            keep[farthest] = true;
            stack.push((first, farthest));
            stack.push((farthest, last));
        }
    }
    points.iter().zip(keep).filter(|(_, keep)| *keep).map(|(point, _)| *point).collect()
}

fn fixed(value: f32) -> String {
    let rounded = (value * 10.0).round() / 10.0;
    let text = format!("{rounded:.1}");
    if text == "-0.0" { "0.0".into() } else { text }
}

fn to_path(points: &[Point]) -> String {
    let mut d = format!("M{} {}", fixed(points[0][0]), fixed(points[0][1]));
    for i in 0..points.len() - 1 {
        let p0 = if i == 0 { points[i] } else { points[i - 1] };
        let p1 = points[i];
        let p2 = points[i + 1];
        let p3 = points.get(i + 2).copied().unwrap_or(p2);
        let _ = write!(
            d,
            "C{} {} {} {} {} {}",
            fixed(p1[0] + (p2[0] - p0[0]) / 6.0),
            fixed(p1[1] + (p2[1] - p0[1]) / 6.0),
            fixed(p2[0] - (p3[0] - p1[0]) / 6.0),
            fixed(p2[1] - (p3[1] - p1[1]) / 6.0),
            fixed(p2[0]),
            fixed(p2[1])
        );
    }
    d
}

fn to_closed_path(points: &[Point], scale: f32) -> String {
    let f = |n: f32| fixed(n * scale);
    let count = points.len();
    let mut d = format!("M{} {}", f(points[0][0]), f(points[0][1]));
    for i in 0..count {
        let p0 = points[(i + count - 1) % count];
        let p1 = points[i];
        let p2 = points[(i + 1) % count];
        let p3 = points[(i + 2) % count];
        let _ = write!(
            d,
            "C{} {} {} {} {} {}",
            f(p1[0] + (p2[0] - p0[0]) / 6.0),
            f(p1[1] + (p2[1] - p0[1]) / 6.0),
            f(p2[0] - (p3[0] - p1[0]) / 6.0),
            f(p2[1] - (p3[1] - p1[1]) / 6.0),
            f(p2[0]),
            f(p2[1])
        );
    }
    d.push('Z');
    d
}

struct Field {
    colors: Vec<Rgb>,
    width: usize,
    height: usize,
    scale: f32,
}

fn sample_field(map: &EdgeMap) -> Field {
    let scale = map.width.max(map.height) as f32 / FIELD_SIZE;
    let width = ((map.width as f32 / scale).round() as usize).max(2);
    let height = ((map.height as f32 / scale).round() as usize).max(2);
    let mut colors = Vec::with_capacity(width * height);
    for y in 0..height {
        for x in 0..width {
            let sx = (((x as f32 + 0.5) * scale).floor() as usize).min(map.width - 1);
            let sy = (((y as f32 + 0.5) * scale).floor() as usize).min(map.height - 1);
            let index = (sy * map.width + sx) * 4;
            colors.push([map.rgb[index] as f32, map.rgb[index + 1] as f32, map.rgb[index + 2] as f32]);
        }
    }
    Field { colors, width, height, scale: map.width as f32 / width as f32 }
}

pub fn distance(a: Rgb, b: Rgb) -> f32 {
    (a[0] - b[0]).powi(2) + (a[1] - b[1]).powi(2) + (a[2] - b[2]).powi(2)
}

pub fn nearest(color: Rgb, centers: &[Rgb]) -> usize {
    let mut best = 0;
    for i in 1..centers.len() {
        if distance(color, centers[i]) < distance(color, centers[best]) {
            best = i;
        }
    }
    best
}

fn cluster(colors: &[Rgb]) -> (Vec<Rgb>, Vec<u8>) {
    let mut centers: Vec<Rgb> = vec![colors[colors.len() / 2]];
    let mut closest: Vec<f32> = colors.iter().map(|color| distance(*color, centers[0])).collect();
    while centers.len() < CLUSTERS {
        let mut farthest = 0;
        for i in 1..colors.len() {
            if closest[i] > closest[farthest] {
                farthest = i;
            }
        }
        let center = colors[farthest];
        centers.push(center);
        for (i, color) in colors.iter().enumerate() {
            closest[i] = closest[i].min(distance(*color, center));
        }
    }
    let mut labels = vec![0u8; colors.len()];
    for _ in 0..CLUSTER_ITERATIONS {
        let mut sums = vec![[0.0f32; 4]; centers.len()];
        for (i, color) in colors.iter().enumerate() {
            let label = nearest(*color, &centers);
            labels[i] = label as u8;
            sums[label][0] += color[0];
            sums[label][1] += color[1];
            sums[label][2] += color[2];
            sums[label][3] += 1.0;
        }
        centers = centers
            .iter()
            .enumerate()
            .map(|(i, center)| if sums[i][3] > 0.0 { [sums[i][0] / sums[i][3], sums[i][1] / sums[i][3], sums[i][2] / sums[i][3]] } else { *center })
            .collect();
    }
    (centers, labels)
}

fn trace_contours(field: &[f32], width: usize, height: usize) -> Vec<Vec<Point>> {
    let gw = width as i64 + 2;
    let gh = height as i64 + 2;
    let at = |x: i64, y: i64| if x <= 0 || y <= 0 || x > width as i64 || y > height as i64 { 0.0 } else { field[(y - 1) as usize * width + (x - 1) as usize] };
    let h_id = |x: i64, y: i64| (y * (gw + 1) + x) * 2;
    let v_id = |x: i64, y: i64| (y * (gw + 1) + x) * 2 + 1;
    let mut positions: HashMap<i64, Point> = HashMap::new();
    let mut links: HashMap<i64, Vec<i64>> = HashMap::new();
    let mut order: Vec<i64> = Vec::new();
    let crossing = |a: f32, b: f32| (0.5 - a) / (b - a);
    let table = |code: u8| -> &'static [(char, char)] {
        match code {
            1 => &[('L', 'B')],
            2 => &[('B', 'R')],
            3 => &[('L', 'R')],
            4 => &[('T', 'R')],
            5 => &[('L', 'T'), ('B', 'R')],
            6 => &[('T', 'B')],
            7 => &[('L', 'T')],
            8 => &[('L', 'T')],
            9 => &[('T', 'B')],
            10 => &[('T', 'R'), ('L', 'B')],
            11 => &[('T', 'R')],
            12 => &[('L', 'R')],
            13 => &[('B', 'R')],
            14 => &[('L', 'B')],
            _ => &[],
        }
    };
    for y in 0..gh - 1 {
        for x in 0..gw - 1 {
            let code = (if at(x, y) > 0.5 { 8 } else { 0 })
                | (if at(x + 1, y) > 0.5 { 4 } else { 0 })
                | (if at(x + 1, y + 1) > 0.5 { 2 } else { 0 })
                | (if at(x, y + 1) > 0.5 { 1 } else { 0 });
            let segments = table(code);
            if segments.is_empty() {
                continue;
            }
            let mut resolve = |edge: char| -> i64 {
                let (id, px, py, horizontal) = match edge {
                    'T' => (h_id(x, y), x, y, true),
                    'B' => (h_id(x, y + 1), x, y + 1, true),
                    'L' => (v_id(x, y), x, y, false),
                    _ => (v_id(x + 1, y), x + 1, y, false),
                };
                positions.entry(id).or_insert_with(|| {
                    if horizontal {
                        [px as f32 + crossing(at(px, py), at(px + 1, py)) - 1.0, py as f32 - 1.0]
                    } else {
                        [px as f32 - 1.0, py as f32 + crossing(at(px, py), at(px, py + 1)) - 1.0]
                    }
                });
                id
            };
            for (a, b) in segments {
                let a = resolve(*a);
                let b = resolve(*b);
                for (from, to) in [(a, b), (b, a)] {
                    let entry = links.entry(from).or_insert_with(|| {
                        order.push(from);
                        Vec::new()
                    });
                    entry.push(to);
                }
            }
        }
    }
    let mut visited = std::collections::HashSet::new();
    let mut loops = Vec::new();
    for start in order {
        if visited.contains(&start) {
            continue;
        }
        let mut contour = Vec::new();
        let mut previous = -1i64;
        let mut current = start;
        while current >= 0 && !visited.contains(&current) {
            visited.insert(current);
            contour.push(positions[&current]);
            let next = links.get(&current).and_then(|ids| ids.iter().copied().find(|id| *id != previous && !visited.contains(id)));
            previous = current;
            current = next.unwrap_or(-1);
        }
        if contour.len() >= MIN_SHAPE_POINTS {
            loops.push(contour);
        }
    }
    loops
}

fn polygon_area(contour: &[Point]) -> f32 {
    let mut area = 0.0;
    for i in 0..contour.len() {
        let [x1, y1] = contour[i];
        let [x2, y2] = contour[(i + 1) % contour.len()];
        area += x1 * y2 - x2 * y1;
    }
    area.abs() / 2.0
}

fn contains(contour: &[Point], point: Point) -> bool {
    let [px, py] = point;
    let mut inside = false;
    let mut j = contour.len() - 1;
    for i in 0..contour.len() {
        let [xi, yi] = contour[i];
        let [xj, yj] = contour[j];
        if (yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi {
            inside = !inside;
        }
        j = i;
    }
    inside
}

fn luminance_bands(centers: &[Rgb]) -> Vec<usize> {
    let mut order: Vec<(usize, f32)> = centers.iter().enumerate().map(|(i, c)| (i, c[0] * 0.299 + c[1] * 0.587 + c[2] * 0.114)).collect();
    order.sort_by(|a, b| a.1.total_cmp(&b.1));
    let mut bands = vec![0; centers.len()];
    for (rank, (i, _)) in order.into_iter().enumerate() {
        bands[i] = (BANDS - 1).min(rank * BANDS / centers.len());
    }
    bands
}

fn build_shapes(centers: &[Rgb], bands: &[usize], labels: &[u8], field: &Field) -> Vec<Shape> {
    let counts: Vec<usize> = (0..centers.len()).map(|i| labels.iter().filter(|label| **label as usize == i).count()).collect();
    let dominant = dominant_index(&counts);
    struct Candidate {
        shape: Shape,
        area: f32,
    }
    let mut candidates: Vec<Candidate> = Vec::new();
    for (i, center) in centers.iter().enumerate() {
        if i == dominant || counts[i] == 0 {
            continue;
        }
        let fill = display_color(*center, [0.35, 0.6]);
        let mask: Vec<f32> = labels.iter().map(|label| if *label as usize == i { 1.0 } else { 0.0 }).collect();
        let blurred = blur(&mask, field.width, field.height, FIELD_BLUR);
        let mut contours: Vec<(Vec<Point>, f32)> = trace_contours(&blurred, field.width, field.height)
            .iter()
            .map(|contour| simplify(contour))
            .filter(|contour| contour.len() >= 3)
            .map(|contour| {
                let area = polygon_area(&contour);
                (contour, area)
            })
            .collect();
        contours.sort_by(|a, b| b.1.total_cmp(&a.1));
        let mut outers: Vec<(Vec<Point>, f32, String)> = Vec::new();
        for (contour, area) in contours {
            let path = to_closed_path(&contour, field.scale);
            match outers.iter_mut().find(|outer| contains(&outer.0, contour[0])) {
                Some(parent) => parent.2.push_str(&path),
                None => outers.push((contour, area, path)),
            }
        }
        for (_, area, d) in outers {
            candidates.push(Candidate { shape: Shape { d, fill, band: bands[i], cluster: i }, area });
        }
    }
    candidates.sort_by(|a, b| b.area.total_cmp(&a.area));
    candidates.into_iter().take(MAX_SHAPES).map(|candidate| candidate.shape).collect()
}

fn dominant_index(counts: &[usize]) -> usize {
    let max = counts.iter().copied().max().unwrap_or(0);
    counts.iter().position(|count| *count == max).unwrap_or(0)
}

fn vectorize(map: &EdgeMap) -> CoverLines {
    let field = sample_field(map);
    let (centers, labels) = cluster(&field.colors);
    let bands = luminance_bands(&centers);
    let counts: Vec<usize> = (0..centers.len()).map(|i| labels.iter().filter(|label| **label as usize == i).count()).collect();
    let mut order: Vec<(usize, u8)> = Vec::new();
    let mut groups: HashMap<(usize, u8), StrokeGroup> = HashMap::new();
    for chain in walk_chains(map) {
        let tier = if chain.weight < TIER_LIMITS[0] {
            0
        } else if chain.weight < TIER_LIMITS[1] {
            1
        } else {
            2
        };
        let label = nearest(chain.color, &centers);
        let key = (label, tier);
        let group = groups.entry(key).or_insert_with(|| {
            order.push(key);
            StrokeGroup { d: String::new(), stroke: display_color(centers[label], [0.62, 0.8]), tier, band: bands[label], cluster: label }
        });
        group.d.push_str(&to_path(&simplify(&smooth_points(&chain.points))));
    }
    let mut strokes: Vec<StrokeGroup> = order.into_iter().filter_map(|key| groups.remove(&key)).collect();
    strokes.sort_by_key(|stroke| stroke.tier);
    let mut palette: Vec<([u8; 3], f32)> =
        centers.iter().filter_map(|center| display_color(*center, [0.55, 0.72]).map(|color| (color, center[0] + center[1] + center[2]))).collect();
    palette.sort_by(|a, b| a.1.total_cmp(&b.1));
    let total = labels.len().max(1) as f32;
    CoverLines {
        width: map.width as u32,
        height: map.height as u32,
        shapes: build_shapes(&centers, &bands, &labels, &field),
        strokes,
        colors: palette.into_iter().map(|(color, _)| color).collect(),
        weights: counts.iter().map(|count| *count as f32 / total).collect(),
        dominant: dominant_index(&counts),
        centers,
    }
}

pub fn vectorize_image(image: &image::RgbaImage) -> Option<CoverLines> {
    trace_edges(image).map(|map| vectorize(&map))
}

fn features(centers: &[Rgb]) -> Vec<(f32, f32)> {
    let raw: Vec<(f32, f32)> =
        centers.iter().map(|[r, g, b]| (r * 0.299 + g * 0.587 + b * 0.114, r.max(*g).max(*b) - r.min(*g).min(*b))).collect();
    let rank = |values: Vec<f32>| -> Vec<f32> {
        let mut order: Vec<(usize, f32)> = values.iter().copied().enumerate().collect();
        order.sort_by(|a, b| a.1.total_cmp(&b.1));
        let mut ranks = vec![0.0; values.len()];
        for (position, (i, _)) in order.into_iter().enumerate() {
            ranks[i] = if values.len() > 1 { position as f32 / (values.len() - 1) as f32 } else { 0.0 };
        }
        ranks
    };
    let luma = rank(raw.iter().map(|f| f.0).collect());
    let chroma = rank(raw.iter().map(|f| f.1).collect());
    luma.into_iter().zip(chroma).collect()
}

pub fn match_clusters(source: &[Rgb], weights: &[f32], target: &[Rgb]) -> Vec<usize> {
    let from = features(source);
    let to = features(target);
    let cost: Vec<Vec<f32>> = from.iter().map(|a| to.iter().map(|b| (a.0 - b.0).powi(2) + 1.3 * (a.1 - b.1).powi(2)).collect()).collect();
    struct Search<'a> {
        cost: &'a [Vec<f32>],
        weights: &'a [f32],
        targets: usize,
        best: Vec<usize>,
        best_cost: f32,
        used: Vec<bool>,
        current: Vec<usize>,
    }
    fn search(state: &mut Search, index: usize, total: f32) {
        if total >= state.best_cost {
            return;
        }
        if index == state.cost.len() {
            state.best_cost = total;
            state.best = state.current.clone();
            return;
        }
        for j in 0..state.targets {
            if state.used[j] {
                continue;
            }
            state.used[j] = true;
            state.current.push(j);
            let step = state.cost[index][j] * (0.3 + state.weights.get(index).copied().unwrap_or(0.0));
            search(state, index + 1, total + step);
            state.current.pop();
            state.used[j] = false;
        }
    }
    let mut state = Search {
        cost: &cost,
        weights,
        targets: target.len(),
        best: (0..source.len()).map(|i| i % target.len().max(1)).collect(),
        best_cost: f32::INFINITY,
        used: vec![false; target.len()],
        current: Vec::new(),
    };
    search(&mut state, 0, 0.0);
    state.best
}

pub fn mini_svg(lines: &CoverLines, target: &[Rgb], width: f32, height: f32) -> String {
    const FALLBACK: [u8; 3] = [0x8c, 0x8c, 0x8c];
    let mapping = match_clusters(&lines.centers, &lines.weights, target);
    let background = target[mapping[lines.dominant]];
    let (h, s, _) = to_hsl(background);
    let fills: Vec<String> = mapping.iter().map(|m| hex(display_color(target[*m], [0.3, 0.55]).unwrap_or(FALLBACK))).collect();
    let strokes: Vec<String> = mapping.iter().map(|m| hex(display_color(target[*m], [0.62, 0.82]).unwrap_or(FALLBACK))).collect();
    let mut svg = format!(
        r#"<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {} {}" preserveAspectRatio="xMidYMid slice"><rect x="-10000" y="-10000" width="30000" height="30000" fill="{}"/><g opacity="0.78">"#,
        lines.width,
        lines.height,
        hex(hsl_rgb(h, s.min(0.5), 0.14))
    );
    for shape in &lines.shapes {
        let _ = write!(svg, r#"<path d="{}" fill="{}" fill-rule="evenodd"/>"#, shape.d, fills[shape.cluster]);
    }
    svg.push_str(r#"</g><g fill="none" stroke-linecap="round" stroke-linejoin="round">"#);
    for stroke in lines.strokes.iter().filter(|stroke| stroke.tier > 0) {
        let (stroke_width, opacity) = if stroke.tier == 1 { (1.0, 0.75) } else { (1.5, 1.0) };
        let _ = write!(
            svg,
            r#"<path d="{}" stroke="{}" stroke-width="{}" stroke-opacity="{opacity}"/>"#,
            stroke.d,
            strokes[stroke.cluster],
            stroke_width
        );
    }
    svg.push_str("</g></svg>");
    svg
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum LayerKind {
    Shapes,
    Strokes,
}

pub fn layer_svg(lines: &CoverLines, band: usize, kind: LayerKind, accent: [u8; 3], opaque: Option<[u8; 3]>, width: f32, height: f32) -> Option<String> {
    let scale = (width / lines.width as f32).max(height / lines.height as f32);
    let mix = |color: [u8; 3]| -> [u8; 3] {
        match opaque {
            Some(base) => {
                let channel = |a: u8, b: u8| (a as f32 * OPAQUE_SHAPE_MIX + b as f32 * (1.0 - OPAQUE_SHAPE_MIX)).round() as u8;
                [channel(color[0], base[0]), channel(color[1], base[1]), channel(color[2], base[2])]
            }
            None => color,
        }
    };
    let mut body = String::new();
    match kind {
        LayerKind::Shapes => {
            for shape in lines.shapes.iter().filter(|shape| shape.band == band) {
                let _ = write!(body, r#"<path d="{}" fill="{}" fill-rule="evenodd"/>"#, shape.d, hex(mix(shape.fill.unwrap_or(accent))));
            }
        }
        LayerKind::Strokes => {
            for stroke in lines.strokes.iter().filter(|stroke| stroke.band == band) {
                let (stroke_width, alpha) = match stroke.tier {
                    0 => (1.4, 0.5),
                    1 => (2.0, 0.72),
                    _ => (2.6, 0.9),
                };
                let _ = write!(
                    body,
                    r#"<path d="{}" stroke="{}" stroke-width="{}" stroke-opacity="{alpha}"/>"#,
                    stroke.d,
                    hex(stroke.stroke.unwrap_or(accent)),
                    stroke_width / scale
                );
            }
        }
    }
    if body.is_empty() {
        return None;
    }
    let group = match kind {
        LayerKind::Shapes if opaque.is_none() => format!(r#"<g opacity="{BACKDROP_SHAPE_ALPHA}">"#),
        LayerKind::Shapes => "<g>".to_string(),
        LayerKind::Strokes => r#"<g fill="none" stroke-linecap="round" stroke-linejoin="round">"#.to_string(),
    };
    Some(format!(
        r#"<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {} {}" preserveAspectRatio="xMidYMid slice">{group}{body}</g></svg>"#,
        lines.width, lines.height
    ))
}
