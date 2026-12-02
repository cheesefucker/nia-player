import logging
import time
from dataclasses import asdict
from pathlib import Path

import mutagen
from fastapi import APIRouter, Depends, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse

from .. import covers, scanner
from ..config import settings
from ..db import get_db, normalize, session
from ..library_build import rebuild
from ..textfix import clean_text
from .stream import _segment_file

router = APIRouter(prefix="/api/sync", tags=["sync"])

log = logging.getLogger("ponos.sync")

MAX_UPLOAD_SIZE = 1024 * 1024 * 1024
MAX_COVER_SIZE = 24 * 1024 * 1024
ALLOWED_AUDIO_EXTS = {".mp3", ".flac", ".ogg", ".opus", ".m4a", ".aac", ".wav", ".wv", ".ape", ".aiff"}
ALLOWED_IMAGE_EXTS = {".jpg", ".jpeg", ".png", ".webp"}


def _clean(text: str | None) -> str | None:
    if text is None:
        return None
    cleaned = clean_text(text).strip()
    return cleaned or None


def _unique_target(directory: Path, name: str) -> Path:
    candidate = directory / name
    if not candidate.exists():
        return candidate
    stem, suffix = Path(name).stem, Path(name).suffix
    counter = 2
    while True:
        candidate = directory / f"{stem} ({counter}){suffix}"
        if not candidate.exists():
            return candidate
        counter += 1


def _read_upload(upload: UploadFile, limit: int) -> bytes:
    data = upload.file.read(limit + 1)
    if len(data) > limit:
        raise HTTPException(400, "файл слишком большой")
    return data


def _write_track(conn, file: Path, meta: dict) -> int:
    stats = file.stat()
    audio = mutagen.File(file)
    info = audio.info if audio is not None else None
    tags = audio.tags if audio is not None else None
    values = {
        "title": _clean(meta.get("title")),
        "artist": _clean(meta.get("artist")),
        "album": _clean(meta.get("album")),
        "album_artist": _clean(meta.get("album_artist")) or _clean(meta.get("artist")),
        "year": meta.get("year"),
        "track_no": meta.get("track_no"),
        "disc_no": meta.get("disc_no"),
        "duration": getattr(info, "length", None) or meta.get("duration"),
        "bitrate": getattr(info, "bitrate", None),
        "sample_rate": getattr(info, "sample_rate", None),
        "bit_depth": getattr(info, "bits_per_sample", None),
    }
    for key in ("title", "artist", "album", "album_artist"):
        if tags is not None:
            try:
                items = tags.get(key)
            except Exception:
                items = None
            if items:
                values[key] = _clean(str(items[0])) or values[key]
    if values["bitrate"] is not None:
        values["bitrate"] = values["bitrate"] // 1000
    values["title"] = values["title"] or file.stem
    values["artist"] = values["artist"] or "Unknown Artist"
    values["album"] = values["album"] or file.parent.name
    values["album_artist"] = values["album_artist"] or values["artist"]
    existing = conn.execute("SELECT id FROM tracks WHERE file = ?", (str(file),)).fetchone()
    track_id = existing["id"] if existing else None
    row = (
        str(file), None, None, stats.st_mtime, stats.st_size, values["title"], values["artist"], values["album"],
        values["album_artist"], str(file.parent), values["year"], values["track_no"], values["disc_no"],
        values["duration"], file.suffix.lower().lstrip("."), values["bitrate"], values["sample_rate"],
        values["bit_depth"], normalize(values["title"], values["artist"], values["album"]),
    )
    if track_id is None:
        conn.execute(
            """INSERT INTO tracks (file, start, end, mtime, size, title, artist, album_title, album_artist,
               album_dir, year, track_no, disc_no, duration, format, bitrate, sample_rate, bit_depth, search,
               path, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            (*row, str(file), time.time()),
        )
        track_id = conn.execute("SELECT last_insert_rowid()").fetchone()[0]
    else:
        conn.execute(
            """UPDATE tracks SET mtime = ?, size = ?, title = ?, artist = ?, album_title = ?, album_artist = ?,
               album_dir = ?, year = ?, track_no = ?, disc_no = ?, duration = ?, format = ?, bitrate = ?,
               sample_rate = ?, bit_depth = ?, search = ? WHERE id = ?""",
            (
                stats.st_mtime, stats.st_size, values["title"], values["artist"], values["album"],
                values["album_artist"], str(file.parent), values["year"], values["track_no"], values["disc_no"],
                values["duration"], file.suffix.lower().lstrip("."), values["bitrate"], values["sample_rate"],
                values["bit_depth"], normalize(values["title"], values["artist"], values["album"]), track_id,
            ),
        )
    return track_id


def _save_cover(album_id: int, data: bytes) -> None:
    settings.covers_dir.mkdir(parents=True, exist_ok=True)
    covers.cover_path(album_id).write_bytes(data)


def _track_response(conn, track_id: int) -> dict:
    row = conn.execute(
        """SELECT t.id, t.title, t.artist, t.track_no, t.disc_no, t.duration, t.format, t.bitrate,
           t.sample_rate, t.bit_depth, t.duplicate_of, t.size, t.added_at, t.file,
           a.id AS album_id, a.title AS album, a.has_cover, substr(a.key, 1, 10) AS cover_v,
           a.artist_id AS album_artist_id, a.artist_credit AS album_artist
           FROM tracks t JOIN albums a ON a.id = t.album_id WHERE t.id = ?""",
        (track_id,),
    ).fetchone()
    if row is None:
        raise HTTPException(404, "track not found")
    return dict(row)


@router.get("/manifest")
def manifest(db=Depends(get_db)) -> dict:
    tracks = [
        {
            "id": r["id"], "title": r["title"], "artist": r["artist"], "album": r["album"],
            "album_artist": r["album_artist"], "track_no": r["track_no"], "disc_no": r["disc_no"],
            "duration": r["duration"], "format": r["format"], "bitrate": r["bitrate"],
            "sample_rate": r["sample_rate"], "bit_depth": r["bit_depth"], "size": r["size"],
            "mtime": r["mtime"], "added_at": r["added_at"], "duplicate_of": r["duplicate_of"],
            "album_id": r["album_id"], "has_cover": r["has_cover"], "cover_v": r["cover_v"],
            "cue": r["start"] is not None, "cue_start": r["start"], "cue_end": r["end"],
            "rel_path": str(Path(r["file"]).relative_to(settings.music_dir))
            if str(r["file"]).startswith(str(settings.music_dir)) else None,
        }
        for r in db.execute(
            """SELECT t.id, t.title, t.artist, t.track_no, t.disc_no, t.duration, t.format, t.bitrate,
               t.sample_rate, t.bit_depth, t.size, t.mtime, t.added_at, t.duplicate_of, t.start, t.end, t.file,
               a.id AS album_id, a.title AS album, a.has_cover, substr(a.key, 1, 10) AS cover_v,
               a.artist_credit AS album_artist
               FROM tracks t JOIN albums a ON a.id = t.album_id"""
        )
    ]
    albums = [
        {
            "id": r["id"], "title": r["title"], "artist": r["artist_credit"], "year": r["year"],
            "has_cover": r["has_cover"], "cover_v": r["cover_v"], "is_primary": r["is_primary"],
            "edition_count": r["edition_count"], "group_key": r["group_key"],
        }
        for r in db.execute(
            """SELECT id, title, artist_credit, year, has_cover, substr(key, 1, 10) AS cover_v, is_primary,
               edition_count, group_key FROM albums"""
        )
    ]
    artists = [
        {"id": r["id"], "name": r["name"]}
        for r in db.execute("SELECT id, name FROM artists ORDER BY name COLLATE NOCASE")
    ]
    stats_row = db.execute(
        """SELECT (SELECT COUNT(DISTINCT artist_id) FROM album_artists) AS artists,
           (SELECT COUNT(*) FROM albums WHERE is_primary = 1) AS albums,
           (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NULL) AS tracks,
           (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NOT NULL) AS duplicates,
           (SELECT COALESCE(SUM(duration), 0) FROM tracks WHERE duplicate_of IS NULL) AS duration,
           (SELECT COALESCE(SUM(size), 0) FROM tracks) AS size"""
    ).fetchone()
    return {
        "schema": 1,
        "music_dir": str(settings.music_dir),
        "generated_at": time.time(),
        "stats": dict(stats_row),
        "artists": artists,
        "albums": albums,
        "tracks": tracks,
    }


@router.get("/track/{track_id}/file")
def track_file(track_id: int, db=Depends(get_db)):
    row = db.execute(
        "SELECT id, file, start, end, mtime, format, title, artist FROM tracks WHERE id = ?", (track_id,)
    ).fetchone()
    if row is None:
        raise HTTPException(404, "track not found")
    source = Path(row["file"])
    if not source.exists():
        raise HTTPException(410, "file is gone, rescan library")
    if row["start"] is not None:
        target = _segment_file(track_id, row)
        filename = f"{row['artist']} - {row['title']}.flac"
    else:
        target = source
        filename = source.name
    return FileResponse(
        target,
        media_type="application/octet-stream",
        filename=filename,
        headers={"Content-Disposition": f'attachment; filename="{filename}"'},
    )


@router.get("/album/{album_id}/cover")
def album_cover(album_id: int):
    path = covers.cover_path(album_id)
    if not path.exists():
        raise HTTPException(404, "no cover")
    data = path.read_bytes()
    filename = f"album_{album_id}.{path.suffix.lstrip('.') or 'jpg'}"
    return FileResponse(
        path,
        media_type=covers.sniff_media_type(data),
        filename=filename,
        headers={"Content-Disposition": f'attachment; filename="{filename}"'},
    )


@router.post("/upload/track")
async def upload_track(
    file: UploadFile = File(...),
    cover: UploadFile | None = File(None),
    title: str = Form(""),
    artist: str = Form(""),
    album: str = Form(""),
    album_artist: str | None = Form(None),
    year: int | None = Form(None),
    track_no: int | None = Form(None),
    disc_no: int | None = Form(None),
    duration: float | None = Form(None),
    directory: str = Form(""),
) -> dict:
    data = _read_upload(file, MAX_UPLOAD_SIZE)
    suffix = Path(file.filename or "track.flac").suffix.lower()
    if suffix not in ALLOWED_AUDIO_EXTS:
        raise HTTPException(400, f"формат {suffix or 'неизвестный'} не поддерживается")
    base_name = Path(file.filename or "track.flac").stem or f"Track {track_no or 1}"
    if directory.strip():
        target_dir = settings.music_dir / directory.strip().strip("/")
    else:
        target_dir = settings.music_dir / (artist.strip() or "Unknown Artist") / (album.strip() or "Unknown Album")
    if not str(target_dir).startswith(str(settings.music_dir)):
        raise HTTPException(400, "каталог вне музыкальной библиотеки")
    target_dir.mkdir(parents=True, exist_ok=True)
    target = _unique_target(target_dir, f"{base_name}{suffix}")
    target.write_bytes(data)

    cover_data = None
    if cover is not None and cover.filename:
        cover_ext = Path(cover.filename).suffix.lower()
        if cover_ext in ALLOWED_IMAGE_EXTS:
            cover_data = _read_upload(cover, MAX_COVER_SIZE)
            if cover_data and not target_dir.joinpath("cover" + (cover_ext or ".jpg")).exists():
                target_dir.joinpath("cover" + (cover_ext or ".jpg")).write_bytes(cover_data)

    meta = {
        "title": title, "artist": artist, "album": album, "album_artist": album_artist,
        "year": year, "track_no": track_no, "disc_no": disc_no, "duration": duration,
    }
    with session() as conn:
        track_id = _write_track(conn, target, meta)
        rebuild(conn)
        result = _track_response(conn, track_id)
        if cover_data is not None:
            cover_path = covers.cover_path(result["album_id"])
            if not cover_path.exists() or cover_path.read_bytes() != cover_data:
                _save_cover(result["album_id"], cover_data)
                conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", (result["album_id"],))
    return result


@router.post("/upload/cover")
def upload_cover(
    file: UploadFile = File(...),
    album_id: int = Form(...),
) -> dict:
    data = _read_upload(file, MAX_COVER_SIZE)
    with session() as conn:
        row = conn.execute("SELECT id FROM albums WHERE id = ?", (album_id,)).fetchone()
        if row is None:
            raise HTTPException(404, "album not found")
        _save_cover(album_id, data)
        conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", (album_id,))
    return {"saved": True, "album_id": album_id}


@router.post("/delete/track/{track_id}")
def delete_track(track_id: int) -> dict:
    with session() as conn:
        row = conn.execute(
            """SELECT id, file, start, duplicate_of,
               (SELECT COUNT(*) FROM tracks t2 WHERE t2.file = t.file AND t2.id <> t.id) AS siblings
               FROM tracks t WHERE id = ?""",
            (track_id,),
        ).fetchone()
        if row is None:
            raise HTTPException(404, "track not found")
        conn.execute("DELETE FROM tracks WHERE id = ?", (track_id,))
        if row["start"] is None and row["siblings"] == 0:
            target = Path(row["file"])
            if target.exists() and str(target).startswith(str(settings.music_dir)):
                target.unlink()
        rebuild(conn)
    return {"deleted": True}


@router.post("/scan")
def start_scan(full: bool = False) -> dict:
    return {"started": scanner.scan_in_background(full)}


@router.get("/status")
def status() -> dict:
    data = asdict(scanner.status)
    data["errors"] = data["errors"][-10:]
    return data
