import hashlib
import json
import logging
import threading
import time
import unicodedata
from pathlib import Path

from .config import settings
from .sources import youtube

log = logging.getLogger("ponos.artist_top")

REFRESH_AFTER = 7 * 24 * 3600
RETRY_AFTER = 6 * 3600
SONG_SEARCH_LIMIT = 50
PLAYLIST_LIMIT = 100

TRANSLIT = str.maketrans({
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ж": "zh", "з": "z", "и": "i", "й": "y",
    "к": "k", "л": "l", "м": "m", "н": "n", "о": "o", "п": "p", "р": "r", "с": "s", "т": "t", "у": "u",
    "ф": "f", "х": "h", "ц": "c", "ч": "ch", "ш": "sh", "щ": "sch", "ъ": "", "ы": "y", "ь": "", "э": "e",
    "ю": "yu", "я": "ya", "ё": "e",
})

_locks: dict[str, threading.Lock] = {}
_locks_guard = threading.Lock()


def latin_key(text: str) -> str:
    folded = unicodedata.normalize("NFKC", text.casefold()).translate(TRANSLIT)
    return "".join(ch for ch in folded if ch.isalnum())


def _cache_file(name: str) -> Path:
    directory = settings.data_dir / "artist_top"
    directory.mkdir(parents=True, exist_ok=True)
    return directory / f"{hashlib.sha1(latin_key(name).encode()).hexdigest()}.json"


def _lock(key: str) -> threading.Lock:
    with _locks_guard:
        return _locks.setdefault(key, threading.Lock())


def _artist_titles(name: str) -> list[str]:
    music = youtube._music()
    key = latin_key(name)
    for result in music.search(name, filter="artists", limit=5) or []:
        if latin_key(result.get("artist") or "") != key or not result.get("browseId"):
            continue
        artist = music.get_artist(result["browseId"])
        songs = artist.get("songs") or {}
        items = songs.get("results") or []
        if songs.get("browseId"):
            try:
                items = (music.get_playlist(songs["browseId"], limit=PLAYLIST_LIMIT) or {}).get("tracks") or items
            except Exception as error:
                log.warning("top songs playlist %s: %s", name, error)
        return [item["title"] for item in items if item.get("title")]
    return []


def _song_titles(name: str) -> list[str]:
    key = latin_key(name)
    titles = []
    for song in youtube._music().search(name, filter="songs", limit=SONG_SEARCH_LIMIT) or []:
        artists = [latin_key(artist.get("name") or "") for artist in song.get("artists") or []]
        if key in artists and song.get("title"):
            titles.append(song["title"])
    return titles


def _fetch(name: str) -> list[str]:
    titles: list[str] = []
    seen: set[str] = set()
    for title in _artist_titles(name) + _song_titles(name):
        title_key = latin_key(title)
        if title_key and title_key not in seen:
            seen.add(title_key)
            titles.append(title)
    return titles


def top_titles(name: str) -> list[str]:
    if not latin_key(name):
        return []
    path = _cache_file(name)
    with _lock(latin_key(name)):
        cached = None
        if path.exists():
            try:
                cached = json.loads(path.read_text())
            except ValueError:
                cached = None
        if cached is not None:
            age = time.time() - cached.get("fetched_at", 0)
            limit = REFRESH_AFTER if cached.get("titles") else RETRY_AFTER
            if age < limit:
                return cached["titles"]
        try:
            titles = _fetch(name)
        except Exception as error:
            log.warning("artist top %s: %s", name, error)
            return cached["titles"] if cached else []
        path.write_text(json.dumps({"fetched_at": time.time(), "titles": titles}, ensure_ascii=False))
        return titles
