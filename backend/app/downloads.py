import json
import logging
import threading
import time
from typing import Callable

from . import scanner
from .db import session

log = logging.getLogger("ponos.downloads")

ACTIVE_STATUSES = ("queued", "downloading", "importing")
POLL_INTERVAL = 3.0

_syncers: list[Callable[[], None]] = []
_scan_requested = threading.Event()
_started = False


def register_syncer(syncer: Callable[[], None]) -> None:
    _syncers.append(syncer)


def request_scan() -> None:
    _scan_requested.set()


def create(source: str, ref: str, title: str, meta: dict | None = None) -> dict:
    with session() as conn:
        existing = conn.execute("SELECT * FROM downloads WHERE source = ? AND ref = ?", (source, ref)).fetchone()
        if existing is not None:
            if existing["status"] == "error":
                conn.execute(
                    "UPDATE downloads SET status = 'queued', error = NULL, progress = 0 WHERE id = ?", (existing["id"],)
                )
            return dict(conn.execute("SELECT * FROM downloads WHERE id = ?", (existing["id"],)).fetchone())
        download_id = conn.execute(
            """INSERT INTO downloads (source, ref, title, status, meta, created_at)
               VALUES (?, ?, ?, 'queued', ?, ?)""",
            (source, ref, title, json.dumps(meta or {}, ensure_ascii=False), time.time()),
        ).lastrowid
        return dict(conn.execute("SELECT * FROM downloads WHERE id = ?", (download_id,)).fetchone())


def active(source: str) -> list[dict]:
    with session() as conn:
        rows = conn.execute(
            f"SELECT * FROM downloads WHERE source = ? AND status IN ({','.join('?' * len(ACTIVE_STATUSES))})",
            (source, *ACTIVE_STATUSES),
        ).fetchall()
    result = []
    for row in rows:
        item = dict(row)
        item["meta"] = json.loads(item["meta"] or "{}")
        result.append(item)
    return result


def update(download_id: int, **fields) -> None:
    if "meta" in fields:
        fields["meta"] = json.dumps(fields["meta"], ensure_ascii=False)
    assignments = ", ".join(f"{key} = ?" for key in fields)
    with session() as conn:
        conn.execute(f"UPDATE downloads SET {assignments} WHERE id = ?", (*fields.values(), download_id))


def mark_error(download_id: int, message: str) -> None:
    log.warning("download %s failed: %s", download_id, message)
    update(download_id, status="error", error=message, speed=0, eta=None)


def _loop() -> None:
    while True:
        for syncer in _syncers:
            try:
                syncer()
            except Exception:
                log.exception("sync failed in %s", getattr(syncer, "__name__", syncer))
        if _scan_requested.is_set() and scanner.scan_in_background():
            _scan_requested.clear()
        time.sleep(POLL_INTERVAL)


def start() -> None:
    global _started
    if _started:
        return
    _started = True
    threading.Thread(target=_loop, name="downloads-poller", daemon=True).start()
