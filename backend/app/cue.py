import re
from dataclasses import dataclass, field
from pathlib import Path

from .textfix import clean_text

COMMAND_RE = re.compile(r'^\s*(REM\s+)?(\w+)\s+(.*?)\s*$')
INDEX_RE = re.compile(r"(\d+):(\d{2}):(\d{2})")


@dataclass
class CueTrack:
    number: int
    title: str | None = None
    performer: str | None = None
    start: float = 0.0


@dataclass
class CueSheet:
    path: Path
    title: str | None = None
    performer: str | None = None
    date: str | None = None
    files: list[str] = field(default_factory=list)
    tracks: list[CueTrack] = field(default_factory=list)


def _read_text(path: Path) -> str:
    raw = path.read_bytes()
    for encoding in ("utf-8-sig", "cp1251"):
        try:
            return raw.decode(encoding)
        except UnicodeDecodeError:
            pass
    return raw.decode("latin-1")


def _unquote(text: str) -> str:
    text = text.strip()
    if len(text) >= 2 and text[0] == '"':
        end = text.rfind('"')
        return text[1:end] if end > 0 else text[1:]
    return text


def parse_cue(path: Path) -> CueSheet | None:
    try:
        text = _read_text(path)
    except OSError:
        return None
    sheet = CueSheet(path=path)
    current: CueTrack | None = None
    for line in text.splitlines():
        match = COMMAND_RE.match(line)
        if not match:
            continue
        command = match.group(2).upper()
        argument = match.group(3)
        if command == "FILE":
            name = argument.rsplit(" ", 1)[0] if not argument.endswith('"') else argument
            sheet.files.append(_unquote(name))
        elif command == "TRACK":
            number = re.match(r"\d+", argument)
            current = CueTrack(number=int(number.group()) if number else len(sheet.tracks) + 1)
            sheet.tracks.append(current)
        elif command == "TITLE":
            if current is None:
                sheet.title = clean_text(_unquote(argument))
            else:
                current.title = clean_text(_unquote(argument))
        elif command == "PERFORMER":
            if current is None:
                sheet.performer = clean_text(_unquote(argument))
            else:
                current.performer = clean_text(_unquote(argument))
        elif command == "DATE" and current is None:
            sheet.date = _unquote(argument)
        elif command == "INDEX" and current is not None:
            parts = argument.split()
            index = INDEX_RE.search(argument)
            if parts and int(parts[0]) == 1 and index:
                minutes, seconds, frames = (int(g) for g in index.groups())
                current.start = minutes * 60 + seconds + frames / 75
    if not sheet.tracks:
        return None
    return sheet


def resolve_image(sheet: CueSheet, audio_files: list[Path]) -> Path | None:
    if len(set(sheet.files)) != 1 or len(sheet.tracks) < 2:
        return None
    referenced = sheet.files[0]
    by_name = {p.name.casefold(): p for p in audio_files}
    by_stem = {p.stem.casefold(): p for p in audio_files}
    direct = by_name.get(Path(referenced).name.casefold())
    if direct is not None:
        return direct
    same_stem = by_stem.get(Path(referenced).stem.casefold())
    if same_stem is not None:
        return same_stem
    return by_stem.get(sheet.path.stem.casefold())
