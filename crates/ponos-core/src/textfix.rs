use std::sync::LazyLock;

use regex::Regex;

static INVISIBLE_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new("[\u{200b}-\u{200f}\u{2060}\u{feff}\u{ad}]").unwrap());
static SPACES_RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s+").unwrap());

fn is_latin1_high(ch: char) -> bool {
    ('\u{c0}'..='\u{ff}').contains(&ch)
}

fn is_cyrillic(ch: char) -> bool {
    ('\u{400}'..='\u{4ff}').contains(&ch)
}

fn is_letter(ch: char) -> bool {
    ch.is_alphabetic() && !ch.is_numeric()
}

pub fn fix_mojibake(text: &str) -> String {
    if text.chars().any(|ch| ch as u32 > 0xff) || !text.chars().any(is_latin1_high) {
        return text.to_string();
    }
    let letters = text.chars().filter(|ch| is_letter(*ch)).count();
    if letters == 0 {
        return text.to_string();
    }
    let high = text.chars().filter(|ch| is_latin1_high(*ch)).count();
    if (high as f64) / (letters as f64) < 0.5 {
        return text.to_string();
    }
    let bytes: Vec<u8> = text.chars().map(|ch| ch as u32 as u8).collect();
    let (decoded, _, had_errors) = encoding_rs::WINDOWS_1251.decode(&bytes);
    if had_errors {
        return text.to_string();
    }
    let cyrillic = decoded.chars().filter(|ch| is_cyrillic(*ch)).count();
    if (cyrillic as f64) / (letters as f64) < 0.5 {
        return text.to_string();
    }
    decoded.into_owned()
}

pub fn clean_text(text: &str) -> Option<String> {
    let without_invisible = INVISIBLE_RE.replace_all(text, "");
    let fixed = fix_mojibake(&without_invisible);
    let result = SPACES_RE.replace_all(&fixed, " ").trim().to_string();
    if result.is_empty() { None } else { Some(result) }
}

pub fn clean_opt(text: Option<&str>) -> Option<String> {
    text.and_then(clean_text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fixes_cp1251_mojibake() {
        let broken: String = encoding_rs::WINDOWS_1251.encode("Кино").0.iter().map(|byte| *byte as char).collect();
        assert_eq!(fix_mojibake(&broken), "Кино");
        assert_eq!(fix_mojibake("Café"), "Café");
    }

    #[test]
    fn cleans_spaces() {
        assert_eq!(clean_text("  a\u{200b}  b "), Some("a b".to_string()));
        assert_eq!(clean_text("   "), None);
    }
}
