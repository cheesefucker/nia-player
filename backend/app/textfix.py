import re

INVISIBLE_RE = re.compile(r"[​-‏⁠﻿­]")
LATIN1_HIGH_RE = re.compile(r"[À-ÿ]")
NON_LATIN1_RE = re.compile(r"[^\u0000-ÿ]")
CYRILLIC_RE = re.compile(r"[Ѐ-ӿ]")
LETTER_RE = re.compile(r"[^\W\d_]")


def fix_mojibake(text: str) -> str:
    if NON_LATIN1_RE.search(text) or not LATIN1_HIGH_RE.search(text):
        return text
    letters = len(LETTER_RE.findall(text))
    if letters == 0 or len(LATIN1_HIGH_RE.findall(text)) / letters < 0.5:
        return text
    try:
        decoded = text.encode("latin-1").decode("cp1251")
    except (UnicodeEncodeError, UnicodeDecodeError):
        return text
    if len(CYRILLIC_RE.findall(decoded)) / letters < 0.5:
        return text
    return decoded


def clean_text(text: str | None) -> str | None:
    if text is None:
        return None
    result = fix_mojibake(INVISIBLE_RE.sub("", text))
    result = re.sub(r"\s+", " ", result).strip()
    return result or None
