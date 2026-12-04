use std::sync::Arc;

use rustfft::num_complex::Complex32;
use rustfft::{Fft, FftPlanner};

const SIZE: usize = 2048;
const LOW: f32 = 40.0;
const HIGH: f32 = 16000.0;

pub struct Spectrum {
    fft: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    buffer: Vec<Complex32>,
    samples: Vec<f32>,
    pub bands: Vec<f32>,
}

impl Spectrum {
    pub fn new(count: usize) -> Spectrum {
        let fft = FftPlanner::new().plan_fft_forward(SIZE);
        let window = (0..SIZE).map(|index| 0.5 - 0.5 * (2.0 * std::f32::consts::PI * index as f32 / (SIZE - 1) as f32).cos()).collect();
        Spectrum { fft, window, buffer: vec![Complex32::default(); SIZE], samples: Vec::new(), bands: vec![0.0; count] }
    }

    pub fn update(&mut self, player: &crate::player::Player, active: bool, dt: f32) {
        if !active {
            for band in self.bands.iter_mut() {
                *band = (*band - dt * 1.5).max(0.0);
            }
            return;
        }
        player.spectrum_samples(&mut self.samples);
        let rate = player.sample_rate() as f32;
        let start = self.samples.len().saturating_sub(SIZE);
        for (index, slot) in self.buffer.iter_mut().enumerate() {
            let sample = self.samples.get(start + index).copied().unwrap_or(0.0);
            *slot = Complex32::new(sample * self.window[index], 0.0);
        }
        self.fft.process(&mut self.buffer);
        let count = self.bands.len();
        let resolution = rate / SIZE as f32;
        for band in 0..count {
            let from = LOW * (HIGH / LOW).powf(band as f32 / count as f32);
            let to = LOW * (HIGH / LOW).powf((band + 1) as f32 / count as f32);
            let first = ((from / resolution) as usize).clamp(1, SIZE / 2 - 1);
            let last = ((to / resolution) as usize).clamp(first + 1, SIZE / 2);
            let peak = self.buffer[first..last].iter().map(|bin| bin.norm()).fold(0.0f32, f32::max);
            let decibels = 20.0 * (peak / (SIZE as f32 / 4.0)).max(1e-6).log10();
            let tilt = 9.0 * (band as f32 / count as f32);
            let level = ((decibels + tilt + 52.0) / 50.0).clamp(0.0, 1.0);
            let current = self.bands[band];
            self.bands[band] = if level > current { current + (level - current) * 0.6 } else { (current - dt * 1.8).max(level) };
        }
    }
}
