//! Text glitch for track changes, in two phases. Scramble: every step one random letter of the old
//! text turns into a random symbol, and one random symbol is inserted at a random place (or one
//! random character is cut) until the line is all symbols and has the new text's length. Reveal:
//! every step the symbols change to other random symbols and one random position settles on the
//! new text's letter.

const SYMBOLS: &[char] = &[
    'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K', 'L', 'M', 'N', 'P', 'Q', 'R', 'S', 'T', 'U', 'V', 'W', 'X', 'Y', 'Z', '0', '1', '2', '3', '4', '5', '6', '7',
    '8', '9', '#', '$', '%', '&', '*', '+', '=', '?', '!', '<', '>', '/', 'Ж', 'Ф', 'Я', 'Ю', 'Ш', 'Д', 'Л', 'Б',
];
const SCRAMBLE_SECONDS: f64 = 0.5;
const REVEAL_SECONDS: f64 = 0.7;
const MIN_STEP: f64 = 0.025;
const MAX_STEP: f64 = 0.06;

fn step_seconds(total: f64, steps: usize) -> f64 {
    (total / steps.max(1) as f64).clamp(MIN_STEP, MAX_STEP)
}

struct Rng(u64);

impl Rng {
    fn below(&mut self, bound: usize) -> usize {
        self.0 = self.0.wrapping_add(0x9e37_79b9_7f4a_7c15);
        (mix(self.0) % bound.max(1) as u64) as usize
    }

    fn symbol(&mut self) -> char {
        SYMBOLS[self.below(SYMBOLS.len())]
    }
}

#[derive(Default)]
pub struct GlitchText {
    target: String,
    frames: Vec<String>,
    scramble: usize,
    started: f64,
    seed: u64,
}

impl GlitchText {
    /// Returns the text to show at `now` (seconds); a change of `target` starts a new glitch.
    pub fn frame(&mut self, target: &str, now: f64) -> String {
        if target != self.target {
            let shown = if self.target.is_empty() { None } else { Some(self.frame_at(now)) };
            self.target = target.to_string();
            self.frames.clear();
            if let Some(shown) = shown {
                self.seed = self.seed.wrapping_add(0x9e37_79b9_7f4a_7c15) ^ now.to_bits();
                let from: Vec<char> = shown.chars().collect();
                let to: Vec<char> = target.chars().collect();
                (self.frames, self.scramble) = frames(&from, &to, self.seed);
                self.started = now;
            }
        }
        self.frame_at(now)
    }

    pub fn running(&self, now: f64) -> bool {
        self.index_at(now) < self.frames.len()
    }

    fn index_at(&self, now: f64) -> usize {
        if self.frames.is_empty() {
            return 0;
        }
        let elapsed = (now - self.started).max(0.0);
        let scramble_step = step_seconds(SCRAMBLE_SECONDS, self.scramble);
        let scramble = self.scramble as f64 * scramble_step;
        if elapsed < scramble {
            return (elapsed / scramble_step) as usize;
        }
        self.scramble + ((elapsed - scramble) / step_seconds(REVEAL_SECONDS, self.frames.len() - self.scramble)) as usize
    }

    fn frame_at(&self, now: f64) -> String {
        match self.frames.get(self.index_at(now)) {
            Some(frame) => frame.clone(),
            None => self.target.clone(),
        }
    }
}

/// All frames of the glitch from `from` to `to`, and how many of them belong to the scramble phase.
pub fn frames(from: &[char], to: &[char], seed: u64) -> (Vec<String>, usize) {
    let mut rng = Rng(seed);
    let mut out = Vec::new();
    let mut cells: Vec<(char, bool)> = from.iter().map(|ch| (*ch, true)).collect();
    loop {
        let originals: Vec<usize> = (0..cells.len()).filter(|index| cells[*index].1).collect();
        if originals.is_empty() && cells.len() == to.len() {
            break;
        }
        if !originals.is_empty() {
            let index = originals[rng.below(originals.len())];
            cells[index] = (rng.symbol(), false);
        }
        if cells.len() < to.len() {
            let at = rng.below(cells.len() + 1);
            let symbol = rng.symbol();
            cells.insert(at, (symbol, false));
        } else if cells.len() > to.len() {
            let at = rng.below(cells.len());
            cells.remove(at);
        }
        out.push(cells.iter().map(|cell| cell.0).collect());
    }
    let scramble = out.len();
    let mut pending: Vec<usize> = (0..to.len()).collect();
    let mut settled = vec![false; to.len()];
    while !pending.is_empty() {
        let index = pending.swap_remove(rng.below(pending.len()));
        settled[index] = true;
        out.push((0..to.len()).map(|position| if settled[position] { to[position] } else { rng.symbol() }).collect());
    }
    (out, scramble)
}

fn mix(mut state: u64) -> u64 {
    state = state.wrapping_add(0x9e37_79b9_7f4a_7c15);
    state = (state ^ (state >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    state = (state ^ (state >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    state ^ (state >> 31)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chars(text: &str) -> Vec<char> {
        text.chars().collect()
    }

    #[test]
    fn scramble_changes_one_letter_and_length_by_one_per_step() {
        for (from, to) in [("ЧЁРНАЯ ДЫРА", "AC/DC"), ("KINO", "THE DARK SIDE"), ("SAME", "NEXT")] {
            let (frames, scramble) = frames(&chars(from), &chars(to), 42);
            assert!(scramble <= from.chars().count().max(from.chars().count().abs_diff(to.chars().count())));
            assert_eq!(frames.len(), scramble + to.chars().count());
            let mut previous = from.chars().count();
            for frame in &frames[..scramble] {
                let length = frame.chars().count();
                assert!(length.abs_diff(previous) <= 1);
                previous = length;
            }
            assert_eq!(previous, to.chars().count());
            for frame in &frames[scramble..] {
                assert_eq!(frame.chars().count(), to.chars().count());
            }
            assert_eq!(frames.last().unwrap(), to);
        }
    }

    #[test]
    fn first_text_shows_without_glitch() {
        let mut glitch = GlitchText::default();
        assert_eq!(glitch.frame("HELLO", 10.0), "HELLO");
        let shown = glitch.frame("WORLD", 11.0);
        assert_eq!(shown.chars().count(), 5);
        assert!(glitch.running(11.0));
        assert_eq!(glitch.frame("WORLD", 13.0), "WORLD");
        assert!(!glitch.running(13.0));
    }
}
