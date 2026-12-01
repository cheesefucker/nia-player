import logging
import re
import threading
import time
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import mutagen

from .config import settings
from .cue import parse_cue, resolve_image
from .db import normalize, session
from .library_build import rebuild
from .textfix import clean_text

log = logging.getLogger("ponos.scanner")

AUDIO_EXTS = {".mp3", ".flac", ".ogg", ".opus", ".m4a", ".aac", ".wav", ".wv", ".ape", ".aiff"}
YEAR_RE = re.compile(r"(19|20)\d{2}")
TRACK_PREFIX_RE = re.compile(r"^\s*(\d{1,3})\s*[-._)]?\s*")
DISC_DIR_RE = re.compile(r"^(cd|disc|disk|диск)\s*[-_]?\s*\d+\b", re.IGNORECASE)
ARTIST_SPLIT_RE = re.compile(r"\s*(?:\bfeat\.?|\bft\.?|\bfeaturing\b|,|;|&|/|\bx\b|\+)\s*", re.IGNORECASE)
UNKNOWN_ARTIST = "Unknown Artist"
UNKNOWN_ALBUM = "Unknown Album"
VARIOUS_ARTISTS = "Various Artists"


@dataclass
class ScanStatus:
    running: bool = False
    started_at: float | None = None
    finished_at: float | None = None
    processed: int = 0
    total: int = 0
    added: int = 0
    updated: int = 0
    removed: int = 0
    errors: list[str] = field(default_factory=list)
    summary: dict = field(default_factory=dict)


@dataclass
class Entry:
    key: str
    file: Path
    mtime: float
    size: int
    start: float | None = None
    end: float | None = None
    title: str | None = None
    artist: str | None = None
    album_artist: str | None = None
    album: str | None = None
    year: int | None = None
    track_no: int | None = None
    disc_no: int | None = None
    duration: float | None = None
    bitrate: int | None = None
    sample_rate: int | None = None
    bit_depth: int | None = None


status = ScanStatus()
_lock = threading.Lock()


def _first(tags, key: str) -> str | None:
    if not tags:
        return None
    try:
        items = tags.get(key)
    except Exception:
        return None
    if not items:
        return None
    return clean_text(str(items[0]))


def _int_prefix(text: str | None) -> int | None:
    if not text:
        return None
    match = re.search(r"\d+", text)
    return int(match.group()) if match else None


def _year(text: str | None) -> int | None:
    if not text:
        return None
    match = YEAR_RE.search(text)
    return int(match.group()) if match else None


def _clean_name(text: str) -> str:
    return clean_text(text.replace("_", " ")) or text


def _album_dir(directory: Path) -> Path:
    if DISC_DIR_RE.match(directory.name) and directory != settings.music_dir:
        return directory.parent
    return directory


def _guess_from_dir(album_dir: Path) -> tuple[str | None, str | None, int | None]:
    name = album_dir.name
    year = _year(name)
    name = re.sub(r"[\(\[]\s*(19|20)\d{2}[^\)\]]*[\)\]]", "", name)
    parts = re.split(r"_-_|\s+-\s+|_-|-_", name, maxsplit=1)
    if len(parts) == 2:
        return _clean_name(parts[0]), _clean_name(parts[1]), year
    return None, _clean_name(name), year


def _guess_title(path: Path) -> tuple[str, int | None]:
    stem = path.stem
    match = TRACK_PREFIX_RE.match(stem)
    number = int(match.group(1)) if match else None
    title = _clean_name(stem[match.end():] if match else stem)
    return title or _clean_name(stem), number


def _primary_artist(artist: str) -> str:
    return ARTIST_SPLIT_RE.split(artist, maxsplit=1)[0].strip() or artist


def _decide_album_artist(entries: list[Entry], dir_artist: str | None) -> str:
    tagged = [e.album_artist for e in entries if e.album_artist]
    if tagged:
        return Counter(tagged).most_common(1)[0][0]
    artists = [e.artist for e in entries if e.artist]
    if not artists:
        return dir_artist or UNKNOWN_ARTIST
    full, full_count = Counter(artists).most_common(1)[0]
    if full_count * 2 >= len(artists):
        return full
    primary, primary_count = Counter(_primary_artist(a) for a in artists).most_common(1)[0]
    if primary_count * 2 >= len(artists):
        return primary
    return dir_artist or VARIOUS_ARTISTS


def _read_file(path: Path, stat) -> Entry:
    audio = mutagen.File(path, easy=True)
    tags = audio.tags if audio is not None else None
    info = audio.info if audio is not None else None
    file_title, file_no = _guess_title(path)
    bitrate = getattr(info, "bitrate", None)
    return Entry(
        key=str(path),
        file=path,
        mtime=stat.st_mtime,
        size=stat.st_size,
        title=_first(tags, "title") or file_title,
        artist=_first(tags, "artist"),
        album_artist=_first(tags, "albumartist"),
        album=_first(tags, "album"),
        year=_year(_first(tags, "date") or _first(tags, "originaldate")),
        track_no=_int_prefix(_first(tags, "tracknumber")) or file_no,
        disc_no=_int_prefix(_first(tags, "discnumber")),
        duration=getattr(info, "length", None),
        bitrate=bitrate // 1000 if bitrate else None,
        sample_rate=getattr(info, "sample_rate", None),
        bit_depth=getattr(info, "bits_per_sample", None),
    )


def _read_cue_image(cue_path: Path, image: Path) -> list[Entry]:
    sheet = parse_cue(cue_path)
    if sheet is None:
        return []
    audio = mutagen.File(image)
    info = audio.info if audio is not None else None
    total = getattr(info, "length", None) or 0.0
    bitrate = getattr(info, "bitrate", None)
    image_stat = image.stat()
    mtime = max(image_stat.st_mtime, cue_path.stat().st_mtime)
    entries = []
    for index, track in enumerate(sheet.tracks):
        end = sheet.tracks[index + 1].start if index + 1 < len(sheet.tracks) else total
        duration = max(end - track.start, 0.0)
        entries.append(Entry(
            key=f"{image}#{track.number:02d}",
            file=image,
            mtime=mtime,
            size=int(image_stat.st_size * duration / total) if total else 0,
            start=track.start,
            end=end if index + 1 < len(sheet.tracks) else None,
            title=track.title or f"Track {track.number}",
            artist=track.performer or sheet.performer,
            album_artist=sheet.performer,
            album=sheet.title,
            year=_year(sheet.date),
            track_no=track.number,
            duration=duration,
            bitrate=bitrate // 1000 if bitrate else None,
            sample_rate=getattr(info, "sample_rate", None),
            bit_depth=getattr(info, "bits_per_sample", None),
        ))
    return entries


def _collect(root: Path) -> dict[Path, dict[str, list[Path]]]:
    groups: dict[Path, dict[str, list[Path]]] = defaultdict(lambda: {"audio": [], "cue": []})
    for path in root.rglob("*"):
        suffix = path.suffix.lower()
        if suffix in AUDIO_EXTS:
            kind = "audio"
        elif suffix == ".cue":
            kind = "cue"
        else:
            kind = None
        if kind is not None and path.is_file():
            groups[_album_dir(path.parent)][kind].append(path)
    return {d: g for d, g in groups.items() if g["audio"]}


def _read_group(group: dict[str, list[Path]]) -> list[Entry]:
    entries: list[Entry] = []
    consumed: set[Path] = set()
    for cue_path in group["cue"]:
        siblings = [p for p in group["audio"] if p.parent == cue_path.parent]
        sheet = parse_cue(cue_path)
        image = resolve_image(sheet, siblings) if sheet else None
        if image is None or image in consumed:
            continue
        cue_entries = _read_cue_image(cue_path, image)
        if cue_entries:
            entries.extend(cue_entries)
            consumed.add(image)
    for path in group["audio"]:
        if path not in consumed:
            entries.append(_read_file(path, path.stat()))
    return entries


def _group_mtime(group: dict[str, list[Path]]) -> float:
    return max(path.stat().st_mtime for path in group["audio"] + group["cue"])


def _save_track(conn, entry: Entry, album_title: str, album_artist: str, album_dir: Path, year, existing_id) -> None:
    artist = entry.artist or album_artist or UNKNOWN_ARTIST
    values = (
        str(entry.file), entry.start, entry.end, entry.mtime, entry.size, entry.title, artist, album_title,
        album_artist, str(album_dir), year, entry.track_no, entry.disc_no, entry.duration,
        entry.file.suffix.lower().lstrip("."), entry.bitrate, entry.sample_rate, entry.bit_depth,
        normalize(entry.title, artist, album_title),
    )
    if existing_id is None:
        conn.execute(
            """INSERT INTO tracks (file, start, end, mtime, size, title, artist, album_title, album_artist, album_dir,
               year, track_no, disc_no, duration, format, bitrate, sample_rate, bit_depth, search, path, added_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            (*values, entry.key, time.time()),
        )
    else:
        conn.execute(
            """UPDATE tracks SET file = ?, start = ?, end = ?, mtime = ?, size = ?, title = ?, artist = ?,
               album_title = ?, album_artist = ?, album_dir = ?, year = ?, track_no = ?, disc_no = ?, duration = ?,
               format = ?, bitrate = ?, sample_rate = ?, bit_depth = ?, search = ? WHERE id = ?""",
            (*values, existing_id),
        )


def _store_group(conn, album_dir: Path, entries: list[Entry], known: dict[str, tuple[int, float]]) -> None:
    dir_artist, dir_album, dir_year = _guess_from_dir(album_dir)
    by_album: dict[str, list[Entry]] = defaultdict(list)
    for entry in entries:
        by_album[entry.album or dir_album or UNKNOWN_ALBUM].append(entry)
    for album_title, album_entries in by_album.items():
        album_artist = _decide_album_artist(album_entries, dir_artist)
        year = next((e.year for e in album_entries if e.year), None) or dir_year
        for entry in album_entries:
            existing = known.get(entry.key)
            _save_track(conn, entry, album_title, album_artist, album_dir, year, existing[0] if existing else None)
            if existing:
                status.updated += 1
            else:
                status.added += 1


def _needs_rebuild(conn) -> bool:
    return conn.execute("SELECT 1 FROM tracks WHERE album_id IS NULL LIMIT 1").fetchone() is not None


def _run_scan(full: bool) -> None:
    global status
    status = ScanStatus(running=True, started_at=time.time())
    root = settings.music_dir
    log.info("scan started: %s (full=%s)", root, full)

    groups = _collect(root)
    status.total = len(groups)

    with session() as conn:
        known = {row["path"]: (row["id"], row["mtime"]) for row in conn.execute("SELECT id, path, mtime FROM tracks")}
        known_by_file: dict[str, list[str]] = defaultdict(list)
        for row in conn.execute("SELECT path, file FROM tracks"):
            known_by_file[row["file"]].append(row["path"])
        seen: set[str] = set()

        for index, (album_dir, group) in enumerate(sorted(groups.items()), 1):
            status.processed = index
            try:
                group_mtime = _group_mtime(group)
                known_keys = [k for f in group["audio"] for k in known_by_file.get(str(f), [])]
                unchanged = (
                    not full
                    and all(str(f) in known_by_file for f in group["audio"])
                    and all(known[k][1] == group_mtime for k in known_keys)
                )
                if unchanged:
                    seen.update(known_keys)
                    continue
                entries = _read_group(group)
                for entry in entries:
                    entry.mtime = group_mtime
                seen.update(e.key for e in entries)
                _store_group(conn, album_dir, entries, known)
                conn.commit()
            except Exception as exc:
                log.warning("failed to read %s: %s", album_dir, exc)
                status.errors.append(f"{album_dir}: {exc}")
                seen.update(k for f in group["audio"] for k in known_by_file.get(str(f), []))

        missing = [(track_id,) for path, (track_id, _) in known.items() if path not in seen]
        conn.executemany("DELETE FROM tracks WHERE id = ?", missing)
        status.removed = len(missing)
        conn.commit()
        if full or status.added or status.updated or status.removed or _needs_rebuild(conn):
            status.summary = rebuild(conn)

    status.finished_at = time.time()
    log.info(
        "scan finished in %.1fs: +%d ~%d -%d, errors %d",
        status.finished_at - status.started_at, status.added, status.updated, status.removed, len(status.errors),
    )


def scan(full: bool = False) -> None:
    if not _lock.acquire(blocking=False):
        return
    try:
        _run_scan(full)
    except Exception as exc:
        log.exception("scan failed")
        status.errors.append(f"scan failed: {exc}")
    finally:
        status.running = False
        status.finished_at = status.finished_at or time.time()
        _lock.release()
    if settings.musicbrainz_enabled:
        from . import musicbrainz

        musicbrainz.run_in_background()


def scan_in_background(full: bool = False) -> bool:
    if _lock.locked():
        return False
    threading.Thread(target=scan, args=(full,), name="library-scan", daemon=True).start()
    return True
