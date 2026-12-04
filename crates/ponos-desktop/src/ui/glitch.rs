//! Text glitch for track changes: every step the letters not yet settled turn into random symbols,
//! and one more letter, from the left, settles on the new text.

const SYMBOLS: &[char] = &[
    'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K', 'L', 'M', 'N', 'P', 'Q', 'R', 'S', 'T', 'U', 'V', 'W', 'X', 'Y', 'Z', '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', '#', '$', '%', '&', '*', '+', '=', '?', '!', '<', '>', '/', 'Ж', 'Ф', 'Я', 'Ю', 'Ш', 'Д', 'Л', 'Б',
];
const TOTAL_SECONDS: f64 = 0.8;
const MIN_STEP: f64 = 0.025;
const MAX_STEP: f64 = 0.06;

#[derive(Default)]
pub struct GlitchText {
    from: Vec<char>,
    to: Vec<char>,
    target: String,
    started: f64,
    salt: u64,
}

impl GlitchText {
    /// Returns the text to show at `now` (seconds); a change of `target` starts a new glitch.
    pub fn frame(&mut self, target: &str, now: f64) -> String {
        if target != self.target {
            let shown = if self.target.is_empty() { None } else { Some(self.frame_at(now)) };
            self.target = target.to_string();
            self.to = target.chars().collect();
            match shown {
                Some(shown) => {
                    self.from = shown.chars().collect();
                    self.started = now;
                    self.salt = self.salt.wrapping_add(0x9e37_79b9_7f4a_7c15);
                }
                None => {
                    self.from = self.to.clone();
                    self.started = f64::NEG_INFINITY;
                }
            }
        }
        self.frame_at(now)
    }

    pub fn running(&self, now: f64) -> bool {
        self.step_at(now) < self.to.len()
    }

    fn step_seconds(&self) -> f64 {
        (TOTAL_SECONDS / self.to.len().max(1) as f64).clamp(MIN_STEP, MAX_STEP)
    }

    fn step_at(&self, now: f64) -> usize {
        if !self.started.is_finite() {
            return self.to.len();
        }
        (((now - self.started) / self.step_seconds()).floor() as usize + 1).min(self.to.len())
    }

    fn frame_at(&self, now: f64) -> String {
        let step = self.step_at(now);
        if step >= self.to.len() {
            return self.to.iter().collect();
        }
        frame(&self.from, &self.to, step, self.salt)
    }
}

/// The text after `step` letters of `to` have settled.
pub fn frame(from: &[char], to: &[char], step: usize, salt: u64) -> String {
    let total = to.len().max(1);
    let progress = step as f64 / total as f64;
    let length = ((from.len() as f64 + (to.len() as f64 - from.len() as f64) * progress).round() as usize).max(step);
    (0..length)
        .map(|index| {
            if index < step {
                return to[index];
            }
            let space = to.get(index).or_else(|| from.get(index)).is_some_and(|ch| ch.is_whitespace());
            if space {
                return ' ';
            }
            SYMBOLS[(mix(salt ^ ((step as u64) << 32) ^ index as u64) % SYMBOLS.len() as u64) as usize]
        })
        .collect()
}

fn mix(mut value: u64) -> u64 {
    value = value.wrapping_add(0x9e37_79b9_7f4a_7c15);
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    value ^ (value >> 31)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_letter_settles_per_step() {
        let from: Vec<char> = "OLD SONG".chars().collect();
        let to: Vec<char> = "NEW".chars().collect();
        let first = frame(&from, &to, 1, 7);
        assert!(first.starts_with('N'));
        assert_eq!(frame(&from, &to, 2, 7).chars().take(2).collect::<String>(), "NE");
        assert_eq!(frame(&from, &to, 3, 7), "NEW");
    }

    #[test]
    fn first_text_shows_without_glitch() {
        let mut glitch = GlitchText::default();
        assert_eq!(glitch.frame("HELLO", 10.0), "HELLO");
        let shown = glitch.frame("WORLD", 11.0);
        assert!(shown.starts_with('W') && shown != "WORLD");
        assert_eq!(glitch.frame("WORLD", 13.0), "WORLD");
    }
}
