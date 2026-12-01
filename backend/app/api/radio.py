import hashlib
import sqlite3
from urllib.parse import urlparse

import httpx
from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel
from starlette.background import BackgroundTask

from ..config import settings
from ..db import get_db
from ..sources import youtube
from .library import TRACK_COLUMNS, TRACK_FROM

router = APIRouter(prefix="/api", tags=["radio"])

PASS_HEADERS = ("content-length", "content-range", "accept-ranges", "content-type")
_http = httpx.AsyncClient(timeout=httpx.Timeout(30, read=60), follow_redirects=True)


class RadioRequest(BaseModel):
    track_id: int | None = None
    video_id: str | None = None
    title: str | None = None
    artist: str | None = None


class YoutubeDownloadRequest(BaseModel):
    video_id: str
    title: str
    artist: str
    album: str = ""
    thumbnail: str | None = None


def local_query(conn: sqlite3.Connection, words: list[str]) -> list[sqlite3.Row]:
    where = " AND ".join("t.search LIKE ?" for _ in words)
    return conn.execute(
        f"SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL AND {where} LIMIT 20",
        [f"%{w}%" for w in words]
    ).fetchall()


@router.post("/radio")
async def start_radio(request: RadioRequest, db: sqlite3.Connection = Depends(get_db)) -> dict:
    seed_local = None
    video_id = request.video_id
    if request.track_id is not None and request.track_id > 0:
        seed_local = db.execute(f"SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.id = ?", (request.track_id,)).fetchone()
        if seed_local is None:
            raise HTTPException(404, "track not found")
        seed_local = {**dict(seed_local), "source": "local"}
    try:
        if not video_id:
            title = seed_local["title"] if seed_local else request.title
            artist = seed_local["artist"] if seed_local else request.artist
            if not title:
                raise HTTPException(400, "нужен трек")
            video_id = await run_in_threadpool(youtube.find_video_id, title, artist or "")
            if not video_id:
                raise HTTPException(404, "не нашёл этот трек в YouTube Music")
        items = await run_in_threadpool(youtube.radio, video_id, local_query)
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(502, f"YouTube Music: {exc}") from exc

    if seed_local is not None:
        items = [seed_local] + [i for i in items if i.get("video_id") != video_id and i.get("id") != seed_local["id"]]
    return {"video_id": video_id, "tracks": items}


@router.get("/youtube/{video_id}/stream")
async def youtube_stream(video_id: str, request: Request) -> StreamingResponse:
    headers = {}
    if "range" in request.headers:
        headers["Range"] = request.headers["range"]
    for attempt in range(2):
        try:
            stream = await run_in_threadpool(youtube.resolve_stream, video_id)
        except Exception as exc:
            raise HTTPException(502, f"YouTube: {exc}") from exc
        upstream_request = _http.build_request(
            "GET", stream["url"], headers={**stream["headers"], **headers, "Accept-Encoding": "identity"}
        )
        upstream = await _http.send(upstream_request, stream=True)
        if upstream.status_code in (403, 410) and attempt == 0:
            await upstream.aclose()
            youtube.forget_stream(video_id)
            continue
        if upstream.status_code >= 400:
            await upstream.aclose()
            raise HTTPException(502, f"YouTube stream: {upstream.status_code}")
        response_headers = {k: v for k, v in upstream.headers.items() if k.lower() in PASS_HEADERS}
        response_headers["content-type"] = stream["mime"]
        response_headers.setdefault("accept-ranges", "bytes")
        return StreamingResponse(
            upstream.aiter_raw(),
            status_code=upstream.status_code,
            headers=response_headers,
            background=BackgroundTask(upstream.aclose),
        )
    raise HTTPException(502, "YouTube stream unavailable")


@router.post("/youtube/download")
def youtube_download(request: YoutubeDownloadRequest) -> dict:
    return youtube.download(request.video_id, request.title, request.artist, request.album, request.thumbnail)


@router.get("/ytm/search")
async def ytm_search(q: str) -> dict:
    if not q.strip():
        return {"artists": [], "albums": [], "songs": []}
    try:
        return await run_in_threadpool(youtube.catalog_search, q.strip(), local_query)
    except Exception as exc:
        raise HTTPException(502, f"YouTube Music: {exc}") from exc


@router.get("/ytm/artist/{browse_id}")
async def ytm_artist(browse_id: str) -> dict:
    try:
        return await run_in_threadpool(youtube.artist_page, browse_id, local_query)
    except Exception as exc:
        raise HTTPException(502, f"YouTube Music: {exc}") from exc


@router.get("/ytm/album/{browse_id}")
async def ytm_album(browse_id: str) -> dict:
    try:
        return await run_in_threadpool(youtube.album_page, browse_id, local_query)
    except Exception as exc:
        raise HTTPException(502, f"YouTube Music: {exc}") from exc


@router.post("/ytm/album/{browse_id}/download")
async def ytm_album_download(browse_id: str) -> dict:
    try:
        return await run_in_threadpool(youtube.download_album, browse_id)
    except ValueError as exc:
        raise HTTPException(400, str(exc)) from exc
    except Exception as exc:
        raise HTTPException(502, f"YouTube Music: {exc}") from exc


IMAGE_HOSTS = (".googleusercontent.com", ".ytimg.com", ".ggpht.com")


@router.get("/ytm/image")
async def ytm_image(url: str) -> Response:
    host = urlparse(url).hostname or ""
    if urlparse(url).scheme != "https" or not host.endswith(IMAGE_HOSTS):
        raise HTTPException(400, "unsupported image host")
    cache_dir = settings.data_dir / "cache" / "images"
    key = hashlib.sha1(url.encode()).hexdigest()
    path = cache_dir / key
    headers = {"Cache-Control": "public, max-age=2592000"}
    if path.exists():
        data = path.read_bytes()
    else:
        try:
            upstream = await _http.get(url)
        except httpx.HTTPError as exc:
            raise HTTPException(502, f"image fetch failed: {exc}") from exc
        if upstream.status_code != 200 or not upstream.headers.get("content-type", "").startswith("image/"):
            raise HTTPException(502, f"image fetch failed: {upstream.status_code}")
        data = upstream.content
        cache_dir.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
    media_type = "image/png" if data.startswith(b"\x89PNG") else "image/webp" if data[8:12] == b"WEBP" else "image/jpeg"
    return Response(data, media_type=media_type, headers=headers)
