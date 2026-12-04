//! Text glitch for track changes, in two phases: first the whole line turns into random symbols
//! while its length moves to the new text's length, then the symbols settle on the new text one
//! letter per step, from the left.

const SYMBOLS: &[char] = &[
    'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K', 'L', 'M', 'N', 'P', 'Q', 'R', 'S', 'T', 'U', 'V', 'W', 'X', 'Y', 'Z', '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', '#', '$', '%', '&', '*', '+', '=', '?', '!', '<', '>', '/', 'Ж', 'Ф', 'Я', 'Ю', 'Ш', 'Д', 'Л', 'Б',
];
const SCRAMBLE_STEPS: usize = 6;
const SCRAMBLE_SECONDS: f64 = 0.05;
const REVEAL_SECONDS: f64 = 0.7;
const MIN_STEP: f64 = 0.025;
const MAX_STEP: f64 = 0.06;

#[derive(Default)]
pub struct GlitchText {
    from: usize,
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
                    self.from = shown.chars().count();
                    self.started = now;
                    self.salt = self.salt.wrapping_add(0x9e37_79b9_7f4a_7c15);
                }
                None => self.started = f64::NEG_INFINITY,
            }
        }
        self.frame_at(now)
    }

    pub fn running(&self, now: f64) -> bool {
        self.step_at(now) < self.total_steps()
    }

    fn total_steps(&self) -> usize {
        SCRAMBLE_STEPS + self.to.len()
    }

    fn reveal_seconds(&self) -> f64 {
        (REVEAL_SECONDS / self.to.len().max(1) as f64).clamp(MIN_STEP, MAX_STEP)
    }

    fn step_at(&self, now: f64) -> usize {
        if !self.started.is_finite() {
            return self.total_steps();
        }
        let elapsed = now - self.started;
        let scramble = SCRAMBLE_STEPS as f64 * SCRAMBLE_SECONDS;
        let step = if elapsed < scramble {
            (elapsed / SCRAMBLE_SECONDS).floor() as usize + 1
        } else {
            SCRAMBLE_STEPS + ((elapsed - scramble) / self.reveal_seconds()).floor() as usize + 1
        };
        step.min(self.total_steps())
    }

    fn frame_at(&self, now: f64) -> String {
        let step = self.step_at(now);
        if step >= self.total_steps() {
            return self.to.iter().collect();
        }
        frame(self.from, &self.to, step, self.salt)
    }
}

/// The text at `step`: steps up to SCRAMBLE_STEPS scramble and resize, the later ones settle letters.
pub fn frame(from: usize, to: &[char], step: usize, salt: u64) -> String {
    let (length, settled) = if step <= SCRAMBLE_STEPS {
        let progress = step as f64 / SCRAMBLE_STEPS as f64;
        ((from as f64 + (to.len() as f64 - from as f64) * progress).round() as usize, 0)
    } else {
        (to.len(), (step - SCRAMBLE_STEPS).min(to.len()))
    };
    (0..length)
        .map(|index| {
            if index < settled {
                return to[index];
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
    fn scrambles_to_the_new_length_then_settles() {
        let to: Vec<char> = "NEW".chars().collect();
        let first = frame(8, &to, 1, 7);
        assert_eq!(first.chars().count(), 7);
        assert!(!first.starts_with('N') || first != "NEW");
        assert_eq!(frame(8, &to, SCRAMBLE_STEPS, 7).chars().count(), 3);
        assert!(frame(8, &to, SCRAMBLE_STEPS + 1, 7).starts_with('N'));
        assert!(frame(8, &to, SCRAMBLE_STEPS + 2, 7).starts_with("NE"));
        assert_eq!(frame(8, &to, SCRAMBLE_STEPS + 3, 7), "NEW");
    }

    #[test]
    fn first_text_shows_without_glitch() {
        let mut glitch = GlitchText::default();
        assert_eq!(glitch.frame("HELLO", 10.0), "HELLO");
        let shown = glitch.frame("WORLD", 11.0);
        assert_eq!(shown.chars().count(), 5);
        assert_ne!(shown, "WORLD");
        assert_eq!(glitch.frame("WORLD", 13.0), "WORLD");
    }
}
