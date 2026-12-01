import json
import re
import sqlite3

from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile
from fastapi.responses import RedirectResponse
from pydantic import BaseModel

from ..db import get_db
from ..sources import soulseek, torrents
from ..sources.qbit import QbitError, qbit

router = APIRouter(tags=["downloads"])

MAGNET_RE = re.compile(r"magnet:\?[^\s\"'<>]+", re.IGNORECASE)
MAX_TORRENT_SIZE = 10 * 1024 * 1024


class MagnetRequest(BaseModel):
    magnet: str


class SoulseekSearchRequest(BaseModel):
    query: str


class SoulseekCredentials(BaseModel):
    username: str
    password: str


class SoulseekDownloadRequest(BaseModel):
    username: str
    directory: str
    title: str | None = None


def _row(row: sqlite3.Row) -> dict:
    item = dict(row)
    item["meta"] = json.loads(item["meta"] or "{}")
    return item


def _wrap(action):
    try:
        return action()
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    except (QbitError, soulseek.SoulseekError) as exc:
        raise HTTPException(503, str(exc)) from exc


@router.get("/api/downloads")
def list_downloads(db: sqlite3.Connection = Depends(get_db)) -> list[dict]:
    rows = db.execute(
        """SELECT * FROM downloads ORDER BY
           CASE WHEN status IN ('queued', 'downloading', 'importing') THEN 0 ELSE 1 END, created_at DESC LIMIT 200"""
    ).fetchall()
    return [_row(r) for r in rows]


@router.post("/api/downloads/magnet")
def add_magnet(request: MagnetRequest) -> dict:
    match = MAGNET_RE.search(request.magnet)
    if not match:
        raise HTTPException(400, "не нашёл magnet-ссылку")
    return _wrap(lambda: torrents.add_magnet(match.group()))


@router.post("/api/downloads/torrent")
async def add_torrent(file: UploadFile = File(...)) -> dict:
    data = await file.read(MAX_TORRENT_SIZE + 1)
    if len(data) > MAX_TORRENT_SIZE:
        raise HTTPException(400, "файл слишком большой для .torrent")
    return _wrap(lambda: torrents.add_torrent_file(file.filename or "upload.torrent", data))


@router.delete("/api/downloads/{download_id}")
def delete_download(download_id: int, db: sqlite3.Connection = Depends(get_db)) -> dict:
    row = db.execute("SELECT * FROM downloads WHERE id = ?", (download_id,)).fetchone()
    if row is None:
        raise HTTPException(404, "download not found")
    if row["source"] == torrents.SOURCE and row["status"] != "done":
        try:
            torrents.remove(row["ref"], delete_files=True)
        except QbitError:
            pass
    if row["source"] == soulseek.SOURCE and row["status"] != "done":
        try:
            soulseek.remove(json.loads(row["meta"] or "{}"))
        except soulseek.SoulseekError:
            pass
    db.execute("DELETE FROM downloads WHERE id = ?", (download_id,))
    return {"deleted": True}


@router.get("/api/sources/status")
def sources_status() -> dict:
    try:
        qbit_status = {"ok": True, "version": qbit.version()}
    except QbitError as exc:
        qbit_status = {"ok": False, "error": str(exc)}
    try:
        soulseek_status = soulseek.server_status()
    except soulseek.SoulseekError as exc:
        soulseek_status = {"ok": False, "error": str(exc)}
    return {"qbittorrent": qbit_status, "soulseek": soulseek_status}


@router.post("/api/soulseek/connect")
def soulseek_connect(credentials: SoulseekCredentials) -> dict:
    return _wrap(lambda: soulseek.connect(credentials.username, credentials.password))


@router.post("/api/soulseek/disconnect")
def soulseek_disconnect() -> dict:
    return _wrap(soulseek.disconnect)


@router.post("/api/soulseek/search")
def soulseek_search(request: SoulseekSearchRequest) -> dict:
    query = request.query.strip()
    if len(query) < 3:
        raise HTTPException(400, "слишком короткий запрос")
    return _wrap(lambda: {"id": soulseek.start_search(query)})


@router.get("/api/soulseek/search/{search_id}")
def soulseek_results(search_id: str) -> dict:
    return _wrap(lambda: soulseek.search_results(search_id))


@router.post("/api/soulseek/download")
def soulseek_download(request: SoulseekDownloadRequest) -> dict:
    return _wrap(lambda: soulseek.download(request.username, request.directory, request.title))


@router.post("/share", include_in_schema=False)
async def share_target(
    title: str = Form(""),
    text: str = Form(""),
    url: str = Form(""),
    torrent: list[UploadFile] | None = File(None),
) -> RedirectResponse:
    errors = []
    added = 0
    for upload in torrent or []:
        data = await upload.read(MAX_TORRENT_SIZE + 1)
        if not data or len(data) > MAX_TORRENT_SIZE:
            continue
        try:
            torrents.add_torrent_file(upload.filename or "shared.torrent", data)
            added += 1
        except (ValueError, QbitError) as exc:
            errors.append(str(exc))
    for magnet in MAGNET_RE.findall(" ".join((title, text, url))):
        try:
            torrents.add_magnet(magnet)
            added += 1
        except (ValueError, QbitError) as exc:
            errors.append(str(exc))
    if added:
        return RedirectResponse("/downloads?shared=1", status_code=303)
    reason = errors[0] if errors else "no-magnet"
    return RedirectResponse(f"/downloads?share_error={reason}", status_code=303)
