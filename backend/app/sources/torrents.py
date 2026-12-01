import base64
import logging
import time
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from .. import downloads
from ..library_import import import_into_library
from .bencode import BencodeError, torrent_info
from .qbit import COMPLETED_STATES, ERROR_STATES, QbitError, qbit

log = logging.getLogger("ponos.torrents")

SOURCE = "torrent"
MISSING_GRACE_SECONDS = 120

service_error: str | None = None


def parse_magnet(magnet: str) -> tuple[str, str]:
    parsed = urlparse(magnet.strip())
    if parsed.scheme != "magnet":
        raise ValueError("это не magnet-ссылка")
    params = parse_qs(parsed.query)
    info_hash = None
    for xt in params.get("xt", []):
        if xt.lower().startswith("urn:btih:"):
            info_hash = xt[9:]
    if not info_hash:
        raise ValueError("в magnet-ссылке нет btih-хэша")
    if len(info_hash) == 32:
        info_hash = base64.b32decode(info_hash.upper()).hex()
    if len(info_hash) != 40:
        raise ValueError("неверный хэш в magnet-ссылке")
    title = params.get("dn", [info_hash])[0]
    return info_hash.lower(), title


def add_magnet(magnet: str) -> dict:
    info_hash, title = parse_magnet(magnet)
    qbit.add_magnet(magnet.strip())
    return downloads.create(SOURCE, info_hash, title, {"magnet": magnet.strip()})


def add_torrent_file(filename: str, data: bytes) -> dict:
    try:
        info_hash, title = torrent_info(data)
    except BencodeError as exc:
        raise ValueError(f"не удалось прочитать .torrent: {exc}") from exc
    qbit.add_file(filename or "upload.torrent", data)
    return downloads.create(SOURCE, info_hash, title)


def remove(info_hash: str, delete_files: bool) -> None:
    qbit.delete(info_hash, delete_files)


def sync() -> None:
    global service_error
    items = downloads.active(SOURCE)
    if not items:
        return
    try:
        torrents = {t["hash"].lower(): t for t in qbit.torrents()}
        service_error = None
    except QbitError as exc:
        service_error = str(exc)
        return

    for item in items:
        torrent = torrents.get(item["ref"])
        if torrent is None:
            if time.time() - item["created_at"] > MISSING_GRACE_SECONDS:
                downloads.mark_error(item["id"], "торрент пропал из qBittorrent")
            continue

        state = torrent["state"]
        if state in ERROR_STATES:
            downloads.mark_error(item["id"], f"qBittorrent: {state}")
            continue

        title = torrent.get("name") or item["title"]
        progress = float(torrent.get("progress", 0))
        done = progress >= 1.0 and state in COMPLETED_STATES
        if not done:
            downloads.update(
                item["id"],
                status="downloading" if state != "metaDL" else "queued",
                title=title,
                progress=progress,
                size=torrent.get("total_size") or torrent.get("size"),
                speed=torrent.get("dlspeed", 0),
                eta=torrent.get("eta") if torrent.get("eta", 8640000) < 8640000 else None,
            )
            continue

        downloads.update(item["id"], status="importing", title=title, progress=1.0, speed=0, eta=None)
        try:
            destination = import_into_library(Path(torrent["content_path"]), title, move=False)
        except Exception as exc:
            downloads.mark_error(item["id"], f"импорт не удался: {exc}")
            continue
        downloads.update(item["id"], status="done", library_dir=str(destination), finished_at=time.time())
        downloads.request_scan()


downloads.register_syncer(sync)
