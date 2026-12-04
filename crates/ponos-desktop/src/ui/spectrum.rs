use std::sync::Arc;

use rustfft::num_complex::Complex32;
use rustfft::{Fft, FftPlanner};

use crate::art::BANDS;

const SIZE: usize = 2048;
const SMOOTHING: f32 = 0.72;
const MIN_DB: f32 = -100.0;
const MAX_DB: f32 = -30.0;
const BAND_EDGES: [f32; 5] = [30.0, 160.0, 700.0, 3000.0, 12000.0];
const MEAN_RATE: f32 = 0.03;
const ATTACK: f32 = 0.6;
const RELEASE: f32 = 0.12;
const BAR_MIN_HZ: f32 = 40.0;
const BAR_MAX_HZ: f32 = 12000.0;
const GRAVITY: f32 = 0.0035;
const MONSTERCAT: f32 = 1.6;

pub struct Spectrum {
    fft: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    buffer: Vec<Complex32>,
    samples: Vec<f32>,
    smoothed: Vec<f32>,
    pub data: Vec<u8>,
    pub bin_hz: f32,
    pub running: bool,
    means: [f32; BANDS],
    pub levels: [f32; BANDS],
    pub bars: Vec<f32>,
    fall: Vec<f32>,
}

impl Spectrum {
    pub fn new(bars: usize) -> Spectrum {
        let fft = FftPlanner::new().plan_fft_forward(SIZE);
        let window = (0..SIZE)
            .map(|index| {
                let x = 2.0 * std::f32::consts::PI * index as f32 / SIZE as f32;
                0.42 - 0.5 * x.cos() + 0.08 * (2.0 * x).cos()
            })
            .collect();
        Spectrum {
            fft,
            window,
            buffer: vec![Complex32::default(); SIZE],
            samples: Vec::new(),
            smoothed: vec![0.0; SIZE / 2],
            data: vec![0; SIZE / 2],
            bin_hz: 44100.0 / SIZE as f32,
            running: false,
            means: [0.0; BANDS],
            levels: [0.0; BANDS],
            bars: vec![0.0; bars],
            fall: vec![0.0; bars],
        }
    }

    pub fn update(&mut self, player: &crate::player::Player, active: bool, steps: u32) {
        self.running = active;
        if active {
            player.spectrum_samples(&mut self.samples);
            let rate = player.sample_rate().max(1) as f32;
            self.bin_hz = rate / SIZE as f32;
            let start = self.samples.len().saturating_sub(SIZE);
            for (index, slot) in self.buffer.iter_mut().enumerate() {
                let sample = self.samples.get(start + index).copied().unwrap_or(0.0);
                *slot = Complex32::new(sample * self.window[index], 0.0);
            }
            self.fft.process(&mut self.buffer);
            for bin in 0..SIZE / 2 {
                let magnitude = self.buffer[bin].norm() / SIZE as f32;
                self.smoothed[bin] = SMOOTHING * self.smoothed[bin] + (1.0 - SMOOTHING) * magnitude;
                let decibels = 20.0 * self.smoothed[bin].max(1e-12).log10();
                self.data[bin] = ((decibels - MIN_DB) / (MAX_DB - MIN_DB) * 255.0).clamp(0.0, 255.0) as u8;
            }
        }
        for _ in 0..steps.max(1) {
            self.meter_step(active);
            self.bars_step(active);
        }
    }

    pub fn average(&self, from: f32, to: f32) -> f32 {
        let last = self.data.len() - 1;
        let start = ((from / self.bin_hz).floor() as usize).max(1);
        let end = ((to / self.bin_hz).ceil() as usize).max(start).min(last);
        if end < start {
            return 0.0;
        }
        let sum: u32 = self.data[start..=end].iter().map(|value| *value as u32).sum();
        sum as f32 / (end - start + 1) as f32 / 255.0
    }

    fn meter_step(&mut self, active: bool) {
        for band in 0..BANDS {
            let raw = if active { self.average(BAND_EDGES[band], BAND_EDGES[band + 1]) } else { 0.0 };
            self.means[band] += (raw - self.means[band]) * MEAN_RATE;
            let target = ((raw - self.means[band] * 0.8) * 3.2).clamp(0.0, 1.0);
            let rate = if target > self.levels[band] { ATTACK } else { RELEASE };
            self.levels[band] += (target - self.levels[band]) * rate;
        }
    }

    fn bars_step(&mut self, active: bool) {
        let count = self.bars.len();
        let mut targets = vec![0.0f32; count];
        for (i, target) in targets.iter_mut().enumerate() {
            let from = BAR_MIN_HZ * (BAR_MAX_HZ / BAR_MIN_HZ).powf(i as f32 / count as f32);
            let to = BAR_MIN_HZ * (BAR_MAX_HZ / BAR_MIN_HZ).powf((i + 1) as f32 / count as f32);
            let raw = if active { self.average(from, to) } else { 0.0 };
            *target = ((raw - 0.15) / 0.85).max(0.0).powf(1.5);
        }
        for i in 0..count {
            for j in 0..count {
                if j != i {
                    targets[j] = targets[j].max(targets[i] / MONSTERCAT.powi((i as i32 - j as i32).abs()));
                }
            }
        }
        for i in 0..count {
            if targets[i] >= self.bars[i] {
                self.bars[i] = targets[i];
                self.fall[i] = 0.0;
            } else {
                self.fall[i] += GRAVITY;
                self.bars[i] = targets[i].max(self.bars[i] - self.fall[i]);
            }
        }
    }

    pub fn idle(&self) -> bool {
        self.levels.iter().all(|level| *level < 0.005) && self.bars.iter().sum::<f32>() < 0.01
    }
}
