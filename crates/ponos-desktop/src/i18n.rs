use std::collections::HashMap;
use std::fmt::Display;
use std::sync::OnceLock;
use std::sync::atomic::{AtomicU8, Ordering};

const STRINGS: &str = include_str!("../../../i18n/strings.tsv");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Lang {
    Ru,
    En,
    Es,
    Ky,
}

impl Lang {
    pub const ALL: [Lang; 4] = [Lang::Ru, Lang::En, Lang::Es, Lang::Ky];

    pub fn code(self) -> &'static str {
        match self {
            Lang::Ru => "ru",
            Lang::En => "en",
            Lang::Es => "es",
            Lang::Ky => "ky",
        }
    }

    pub fn native_name(self) -> &'static str {
        match self {
            Lang::Ru => "Русский",
            Lang::En => "English",
            Lang::Es => "Español",
            Lang::Ky => "Кыргызча",
        }
    }

    pub fn from_code(code: &str) -> Option<Lang> {
        let code = code.trim().to_ascii_lowercase();
        Lang::ALL.into_iter().find(|lang| code == lang.code() || code.starts_with(&format!("{}-", lang.code())) || code.starts_with(&format!("{}_", lang.code())))
    }

    fn index(self) -> usize {
        self as usize
    }

    fn plural_form(self, count: u64) -> usize {
        match self {
            Lang::Ru => {
                let mod10 = count % 10;
                let mod100 = count % 100;
                if mod10 == 1 && mod100 != 11 {
                    0
                } else if (2..=4).contains(&mod10) && !(12..=14).contains(&mod100) {
                    1
                } else {
                    2
                }
            }
            Lang::En | Lang::Es => usize::from(count != 1),
            Lang::Ky => 0,
        }
    }
}

static CURRENT: AtomicU8 = AtomicU8::new(1);

struct Catalog {
    columns: [HashMap<&'static str, &'static str>; 4],
    templates: Vec<&'static str>,
}

fn catalog() -> &'static Catalog {
    static CATALOG: OnceLock<Catalog> = OnceLock::new();
    CATALOG.get_or_init(|| {
        let mut columns: [HashMap<&'static str, &'static str>; 4] = Default::default();
        let mut templates = Vec::new();
        for line in STRINGS.lines().skip(1) {
            if line.trim().is_empty() || line.starts_with('#') {
                continue;
            }
            let mut fields = line.split('\t');
            let Some(key) = fields.next() else {
                continue;
            };
            let key = unescape(key);
            for (column, text) in columns.iter_mut().zip(fields) {
                if !text.is_empty() {
                    column.insert(key, unescape(text));
                }
            }
            if key.contains("{}") && literal_len(key) >= 6 {
                templates.push(key);
            }
        }
        templates.sort_by_key(|key| std::cmp::Reverse(literal_len(key)));
        Catalog { columns, templates }
    })
}

fn unescape(text: &'static str) -> &'static str {
    if text.contains('\\') {
        return Box::leak(text.replace("\\n", "\n").replace("\\t", "\t").into_boxed_str());
    }
    text
}

fn literal_len(key: &str) -> usize {
    key.replace("{}", "").chars().count()
}

pub fn language() -> Lang {
    Lang::ALL[usize::from(CURRENT.load(Ordering::Relaxed)).min(3)]
}

pub fn system_language() -> Lang {
    sys_locale::get_locales().find_map(|locale| Lang::from_code(&locale)).unwrap_or(Lang::En)
}

/// Applies the language setting: a language code, or empty for the system language.
pub fn set_language(setting: &str) {
    let lang = Lang::from_code(setting).unwrap_or_else(system_language);
    CURRENT.store(lang.index() as u8, Ordering::Relaxed);
}

fn lookup(key: &'static str) -> &'static str {
    catalog().columns[language().index()].get(key).copied().unwrap_or(key)
}

/// Translates a fixed interface string; the Russian text is the key.
pub fn t(key: &'static str) -> &'static str {
    let text = lookup(key);
    text.split('|').next().unwrap_or(text)
}

/// Translates a template and fills its `{}` slots in order.
pub fn tf(key: &'static str, args: &[&dyn Display]) -> String {
    fill(t(key), args.iter().map(|arg| arg.to_string()))
}

/// Translates a counted phrase: the catalog holds `|`-separated plural forms.
pub fn tn(key: &'static str, count: u64) -> String {
    let forms: Vec<&str> = lookup(key).split('|').collect();
    let form = forms[language().plural_form(count).min(forms.len() - 1)];
    fill(form, std::iter::once(count.to_string()))
}

/// Translates a message produced by the server, matching catalog templates when it carries values.
pub fn tm(message: &str) -> String {
    let lang = language();
    let column = &catalog().columns[lang.index()];
    if let Some(text) = column.get(message) {
        return text.split('|').next().unwrap_or(text).to_string();
    }
    if lang == Lang::Ru {
        return message.to_string();
    }
    for key in &catalog().templates {
        if let Some(values) = match_template(key, message) {
            let Some(text) = column.get(key) else {
                continue;
            };
            return fill(text, values.into_iter().map(|value| tm(&value)));
        }
    }
    message.to_string()
}

fn match_template(key: &str, message: &str) -> Option<Vec<String>> {
    let parts: Vec<&str> = key.split("{}").collect();
    let mut rest = message.strip_prefix(parts[0])?;
    let last = parts[parts.len() - 1];
    rest = rest.strip_suffix(last)?;
    let mut values = Vec::new();
    for part in &parts[1..parts.len() - 1] {
        let at = rest.find(part)?;
        values.push(rest[..at].to_string());
        rest = &rest[at + part.len()..];
    }
    values.push(rest.to_string());
    if values.iter().any(String::is_empty) {
        return None;
    }
    Some(values)
}

fn fill(text: &str, mut values: impl Iterator<Item = String>) -> String {
    let mut out = String::with_capacity(text.len() + 16);
    let mut pieces = text.split("{}");
    out.push_str(pieces.next().unwrap_or_default());
    for piece in pieces {
        out.push_str(&values.next().unwrap_or_default());
        out.push_str(piece);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn templates_capture_values() {
        assert_eq!(match_template("импорт не удался: {}", "импорт не удался: нет места"), Some(vec!["нет места".to_string()]));
        assert_eq!(match_template("не скачалось {} из {} треков", "не скачалось 2 из 9 треков"), Some(vec!["2".to_string(), "9".to_string()]));
        assert_eq!(match_template("импорт не удался: {}", "другое"), None);
    }

    #[test]
    fn every_line_has_all_columns() {
        for line in STRINGS.lines().skip(1).filter(|line| !line.is_empty() && !line.starts_with('#')) {
            let fields: Vec<&str> = line.split('\t').collect();
            assert_eq!(fields.len(), 5, "{line}");
            for text in &fields[2..] {
                assert!(!text.is_empty(), "{line}");
                for form in text.split('|') {
                    assert_eq!(form.matches("{}").count(), fields[0].matches("{}").count(), "{line}");
                }
            }
        }
    }
}
