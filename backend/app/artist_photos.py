import hashlib
import logging
import queue
import re
import threading
import time
import unicodedata
from pathlib import Path

import httpx

from .config import settings

log = logging.getLogger("ponos.artist_photos")

SEARCH_URL = "https://api.deezer.com/search/artist"
MISSING_TTL = 14 * 24 * 3600
ERROR_RETRY = 6 * 3600
REQUEST_GAP = 0.3
EMPTY_PICTURE = "/artist//"
EMPTY_HASH = "d41d8cd98f00b204e9800998ecf8427e"
SPLIT_RE = re.compile(r"\s*(?:,|&|/|;|\bfeat\.?|\bft\.?|\bx\b|\bvs\.?)\s+", re.IGNORECASE)

_client = httpx.Client(timeout=15, follow_redirects=True, headers={"User-Agent": "ponos-music/0.1"})
_queue: "queue.Queue[str]" = queue.Queue()
_pending: set[str] = set()
_failed: dict[str, float] = {}
_lock = threading.Lock()
_worker: threading.Thread | None = None


def name_key(name: str) -> str:
    folded = unicodedata.normalize("NFKD", name.casefold())
    return "".join(ch for ch in folded if ch.isalnum())


def _directory() -> Path:
    path = settings.data_dir / "artist_photos"
    path.mkdir(parents=True, exist_ok=True)
    return path


def _base(name: str) -> Path | None:
    key = name_key(name)
    if not key:
        return None
    return _directory() / hashlib.sha1(key.encode()).hexdigest()


def photo_path(name: str) -> Path | None:
    base = _base(name)
    if base is None:
        return None
    path = base.with_suffix(".jpg")
    return path if path.exists() else None


def has_photo(name: str) -> bool:
    return photo_path(name) is not None


def _known(name: str) -> bool:
    base = _base(name)
    if base is None:
        return True
    if base.with_suffix(".jpg").exists():
        return True
    missing = base.with_suffix(".none")
    if missing.exists() and time.time() - missing.stat().st_mtime < MISSING_TTL:
        return True
    failed_at = _failed.get(name_key(name))
    return failed_at is not None and time.time() - failed_at < ERROR_RETRY


def _pick(name: str, candidates: list[dict]) -> str | None:
    key = name_key(name)
    best = None
    for candidate in candidates:
        if name_key(candidate.get("name") or "") != key:
            continue
        picture = candidate.get("picture_xl") or candidate.get("picture_big") or ""
        if not picture or EMPTY_PICTURE in picture or EMPTY_HASH in picture:
            continue
        if best is None or (candidate.get("nb_fan") or 0) > (best[0] or 0):
            best = (candidate.get("nb_fan") or 0, picture)
    return best[1] if best else None


def fetch(name: str) -> bool:
    base = _base(name)
    if base is None:
        return False
    names = [name]
    parts = [part for part in SPLIT_RE.split(name) if part.strip()]
    if len(parts) > 1:
        names.append(parts[0])
    try:
        for query in names:
            response = _client.get(SEARCH_URL, params={"q": query, "limit": 10})
            response.raise_for_status()
            picture = _pick(query, response.json().get("data") or [])
            if picture is None:
                continue
            image = _client.get(picture)
            image.raise_for_status()
            if EMPTY_HASH in str(image.url) or len(image.content) < 1024:
                continue
            temp = base.with_suffix(".tmp")
            temp.write_bytes(image.content)
            temp.replace(base.with_suffix(".jpg"))
            base.with_suffix(".none").unlink(missing_ok=True)
            return True
    except (httpx.HTTPError, ValueError) as error:
        log.warning("artist photo %s: %s", name, error)
        _failed[name_key(name)] = time.time()
        return False
    base.with_suffix(".none").touch()
    return False


def fetch_if_unknown(name: str) -> bool:
    if _known(name):
        return False
    return fetch(name)


def ensure(names: list[str]) -> None:
    global _worker
    with _lock:
        for name in names:
            key = name_key(name)
            if not key or key in _pending or _known(name):
                continue
            _pending.add(key)
            _queue.put(name)
        if _worker is None or not _worker.is_alive():
            _worker = threading.Thread(target=_run, name="artist-photos", daemon=True)
            _worker.start()


def _run() -> None:
    while True:
        name = _queue.get()
        try:
            if not _known(name):
                fetch(name)
        except Exception:
            log.exception("artist photo %s", name)
        finally:
            with _lock:
                _pending.discard(name_key(name))
        time.sleep(REQUEST_GAP)
