import json
import logging
import re
import threading
import time
from dataclasses import asdict, dataclass, field

import httpx

from .db import session
from .library_build import album_base_key, album_base_title, compact, rebuild, split_credit

log = logging.getLogger("ponos.musicbrainz")

API_ROOT = "https://musicbrainz.org/ws/2/"
USER_AGENT = "ponos-music/0.1 ( self-hosted personal music library )"
REQUEST_INTERVAL = 1.6
MIN_SCORE = 90
LUCENE_SPECIAL_RE = re.compile(r'([+\-&|!(){}\[\]^"~*?:\\/])')


@dataclass
class MbStatus:
    running: bool = False
    processed: int = 0
    total: int = 0
    matched: int = 0
    started_at: float | None = None
    finished_at: float | None = None
    errors: list[str] = field(default_factory=list)


status = MbStatus()
_lock = threading.Lock()
_request_lock = threading.Lock()
_last_request = 0.0
_client = httpx.Client(timeout=30, headers={"User-Agent": USER_AGENT, "Accept": "application/json"})


def _escape(text: str) -> str:
    return LUCENE_SPECIAL_RE.sub(r"\\\1", text)


def get_json(path: str, params: dict) -> dict:
    global _last_request
    with _request_lock:
        for attempt in range(4):
            wait = REQUEST_INTERVAL - (time.time() - _last_request)
            if wait > 0:
                time.sleep(wait)
            _last_request = time.time()
            response = _client.get(API_ROOT + path, params={**params, "fmt": "json"})
            if response.status_code == 503:
                time.sleep(5 * (attempt + 1))
                continue
            response.raise_for_status()
            return response.json()
    raise RuntimeError("MusicBrainz перегружен (503)")


def _get(params: dict) -> dict:
    return get_json("release/", params)


def _credits(release: dict) -> list[dict]:
    result = []
    for credit in release.get("artist-credit") or []:
        artist = credit.get("artist") or {}
        if not artist.get("id"):
            continue
        result.append({
            "mbid": artist["id"],
            "name": artist.get("name") or credit.get("name"),
            "credited_as": credit.get("name") or artist.get("name"),
            "joinphrase": credit.get("joinphrase", ""),
        })
    return result


def _year(release: dict) -> int | None:
    match = re.match(r"(\d{4})", release.get("date") or "")
    return int(match.group(1)) if match else None


def lookup(title: str, credit: str, track_count: int) -> dict | None:
    names = split_credit(credit)
    primary = names[0] if names else credit
    base = album_base_title(title)
    query = f'release:"{_escape(base)}"'
    if primary and primary.lower() not in ("unknown artist", "various artists"):
        query += f' AND artist:"{_escape(primary)}"'
    data = _get({"query": query, "limit": 10})

    local_title = album_base_key(title)
    local_artists = {compact(n) for n in names}
    best = None
    best_rank = None
    for release in data.get("releases") or []:
        score = int(release.get("score") or 0)
        if score < MIN_SCORE:
            continue
        if album_base_key(release.get("title") or "") != local_title:
            continue
        credits = _credits(release)
        mb_names = {compact(c["name"]) for c in credits} | {compact(c["credited_as"]) for c in credits}
        artist_ok = bool(local_artists & mb_names) or score == 100
        if not artist_ok:
            continue
        mb_tracks = release.get("track-count") or 0
        diff = abs(mb_tracks - track_count)
        if diff > max(3, track_count // 4):
            continue
        rank = (diff == 0, bool(local_artists & mb_names), score, -diff)
        if best_rank is None or rank > best_rank:
            best, best_rank = release, rank
    if best is None:
        return None
    return {
        "release_id": best["id"],
        "release_group_id": (best.get("release-group") or {}).get("id"),
        "title": best.get("title"),
        "year": _year(best),
        "credits": _credits(best),
    }


def _pending(conn, force: bool) -> list[dict]:
    if force:
        conn.execute("DELETE FROM mb_cache WHERE status != 'matched'")
    rows = conn.execute(
        """SELECT a.key, a.title, MAX(t.album_artist) AS credit, COUNT(t.id) AS track_count
           FROM albums a JOIN tracks t ON t.album_id = a.id
           WHERE a.key NOT IN (SELECT album_key FROM mb_cache WHERE status != 'error')
           GROUP BY a.id ORDER BY a.added_at DESC"""
    ).fetchall()
    return [dict(r) for r in rows]


def _run(force: bool) -> None:
    global status
    status = MbStatus(running=True, started_at=time.time())
    with session() as conn:
        pending = _pending(conn, force)
        conn.commit()
        status.total = len(pending)
        for album in pending:
            try:
                match = lookup(album["title"], album["credit"] or "", album["track_count"])
                if match:
                    status.matched += 1
                    conn.execute(
                        """INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status, release_id,
                           release_group_id, title, year, credits) VALUES (?, ?, 'matched', ?, ?, ?, ?, ?)""",
                        (album["key"], time.time(), match["release_id"], match["release_group_id"], match["title"],
                         match["year"], json.dumps(match["credits"], ensure_ascii=False)),
                    )
                else:
                    conn.execute(
                        "INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status) VALUES (?, ?, 'none')",
                        (album["key"], time.time()),
                    )
            except Exception as exc:
                log.warning("musicbrainz lookup failed for %s: %s", album["title"], exc)
                status.errors.append(f"{album['title']}: {exc}")
                conn.execute(
                    "INSERT OR REPLACE INTO mb_cache (album_key, checked_at, status) VALUES (?, ?, 'error')",
                    (album["key"], time.time()),
                )
            conn.commit()
            status.processed += 1
        if status.total:
            rebuild(conn)


def run(force: bool = False) -> None:
    if not _lock.acquire(blocking=False):
        return
    try:
        _run(force)
    except Exception as exc:
        log.exception("musicbrainz sync failed")
        status.errors.append(str(exc))
    finally:
        status.running = False
        status.finished_at = time.time()
        _lock.release()


def run_in_background(force: bool = False) -> bool:
    if _lock.locked():
        return False
    threading.Thread(target=run, args=(force,), name="musicbrainz", daemon=True).start()
    return True


def summary() -> dict:
    with session() as conn:
        row = conn.execute(
            """SELECT (SELECT COUNT(*) FROM albums) AS albums,
               (SELECT COUNT(*) FROM mb_cache WHERE status = 'matched'
                   AND album_key IN (SELECT key FROM albums)) AS matched,
               (SELECT COUNT(*) FROM mb_cache WHERE album_key IN (SELECT key FROM albums)) AS checked"""
        ).fetchone()
    return {**asdict(status), "errors": status.errors[-10:], **dict(row)}
