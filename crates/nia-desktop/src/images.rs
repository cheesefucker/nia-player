use std::collections::HashMap;
use std::sync::Arc;

use egui::{ColorImage, TextureHandle, TextureOptions};
use parking_lot::{Condvar, Mutex};

use crate::api::Api;
use crate::theme::Palette;

const WORKERS: usize = 6;
const MAX_SIDE: u32 = 480;
const KEEP: usize = 250;

struct Decoded {
    url: String,
    image: Option<(ColorImage, Palette)>,
}

#[derive(Default)]
struct Queue {
    stack: Vec<String>,
    done: Vec<Decoded>,
}

enum Slot {
    Pending,
    Ready(TextureHandle, Palette),
    Failed,
}

struct Entry {
    slot: Slot,
    used: u64,
}

pub struct Images {
    ctx: egui::Context,
    shared: Arc<(Mutex<Queue>, Condvar)>,
    entries: HashMap<String, Entry>,
    frame: u64,
}

impl Images {
    pub fn new(ctx: &egui::Context, api: &Api) -> Images {
        let shared: Arc<(Mutex<Queue>, Condvar)> = Arc::new((Mutex::new(Queue::default()), Condvar::new()));
        for _ in 0..WORKERS {
            let shared = shared.clone();
            let api = api.clone();
            let ctx = ctx.clone();
            std::thread::spawn(move || worker(shared, api, ctx));
        }
        Images { ctx: ctx.clone(), shared, entries: HashMap::new(), frame: 0 }
    }

    pub fn begin_frame(&mut self) {
        self.frame += 1;
        let done: Vec<Decoded> = std::mem::take(&mut self.shared.0.lock().done);
        for decoded in done {
            let slot = match decoded.image {
                Some((image, palette)) => {
                    let texture = self.ctx.load_texture(&decoded.url, image, TextureOptions::LINEAR);
                    Slot::Ready(texture, palette)
                }
                None => Slot::Failed,
            };
            self.entries.insert(decoded.url, Entry { slot, used: self.frame });
        }
        if self.entries.len() > KEEP {
            let mut ages: Vec<(u64, String)> = self.entries.iter().map(|(url, entry)| (entry.used, url.clone())).collect();
            ages.sort();
            let excess = self.entries.len() - KEEP;
            for (used, url) in ages.into_iter().take(excess) {
                if used + 2 < self.frame {
                    self.entries.remove(&url);
                }
            }
        }
    }

    fn request(&mut self, url: &str) {
        self.entries.insert(url.to_string(), Entry { slot: Slot::Pending, used: self.frame });
        let (queue, signal) = &*self.shared;
        queue.lock().stack.push(url.to_string());
        signal.notify_one();
    }

    pub fn texture(&mut self, url: &str) -> Option<TextureHandle> {
        self.entry(url).map(|(texture, _)| texture)
    }

    pub fn palette(&mut self, url: &str) -> Option<Palette> {
        self.entry(url).map(|(_, palette)| palette)
    }

    pub fn failed(&self, url: &str) -> bool {
        matches!(self.entries.get(url).map(|entry| &entry.slot), Some(Slot::Failed))
    }

    fn entry(&mut self, url: &str) -> Option<(TextureHandle, Palette)> {
        let frame = self.frame;
        match self.entries.get_mut(url) {
            Some(entry) => {
                entry.used = frame;
                match &entry.slot {
                    Slot::Ready(texture, palette) => Some((texture.clone(), *palette)),
                    _ => None,
                }
            }
            None => {
                self.request(url);
                None
            }
        }
    }
}

fn worker(shared: Arc<(Mutex<Queue>, Condvar)>, api: Api, ctx: egui::Context) {
    loop {
        let url = {
            let (queue, signal) = &*shared;
            let mut guard = queue.lock();
            while guard.stack.is_empty() {
                signal.wait(&mut guard);
            }
            guard.stack.pop().unwrap_or_default()
        };
        let image = api.bytes(&url).ok().and_then(|bytes| decode(&bytes));
        shared.0.lock().done.push(Decoded { url, image });
        ctx.request_repaint();
    }
}

fn decode(bytes: &[u8]) -> Option<(ColorImage, Palette)> {
    let image = image::load_from_memory(bytes).ok()?;
    let image = if image.width() > MAX_SIDE || image.height() > MAX_SIDE { image.thumbnail(MAX_SIDE, MAX_SIDE) } else { image };
    let rgba = image.to_rgba8();
    let small = image::imageops::resize(&rgba, 32, 32, image::imageops::FilterType::Triangle);
    let palette = Palette::from_rgba(small.as_raw());
    let size = [rgba.width() as usize, rgba.height() as usize];
    Some((ColorImage::from_rgba_unmultiplied(size, rgba.as_raw()), palette))
}
