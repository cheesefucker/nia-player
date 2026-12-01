import sqlite3
import subprocess
import threading
from collections import defaultdict
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import FileResponse, StreamingResponse

from ..config import settings
from ..db import get_db

router = APIRouter(prefix="/api", tags=["stream"])

MEDIA_TYPES = {
    "mp3": "audio/mpeg",
    "flac": "audio/flac",
    "ogg": "audio/ogg",
    "opus": "audio/ogg",
    "m4a": "audio/mp4",
    "aac": "audio/aac",
    "wav": "audio/wav",
}
OPUS_BITRATES = {"high": "160k", "low": "64k"}

_segment_locks: dict[int, threading.Lock] = defaultdict(threading.Lock)


def _time_args(start: float | None, end: float | None) -> list[str]:
    args = []
    if start:
        args += ["-ss", f"{start:.3f}"]
    if end:
        args += ["-to", f"{end:.3f}"]
    return args


def _segment_file(track_id: int, row: sqlite3.Row) -> Path:
    target = settings.segments_dir / f"{track_id}.flac"
    with _segment_locks[track_id]:
        if target.exists() and target.stat().st_mtime >= row["mtime"]:
            return target
        settings.segments_dir.mkdir(parents=True, exist_ok=True)
        partial = target.with_suffix(".part.flac")
        command = [
            "ffmpeg", "-nostdin", "-y", "-loglevel", "error",
            *_time_args(row["start"], row["end"]), "-i", row["file"],
            "-map", "0:a:0", "-c:a", "flac", partial.as_posix(),
        ]
        result = subprocess.run(command, capture_output=True)
        if result.returncode != 0:
            partial.unlink(missing_ok=True)
            raise HTTPException(500, f"ffmpeg failed: {result.stderr.decode(errors='replace')[-300:]}")
        partial.replace(target)
        return target


def _transcode(source: Path, start: float | None, end: float | None, bitrate: str) -> StreamingResponse:
    command = [
        "ffmpeg", "-nostdin", "-loglevel", "error", *_time_args(start, end), "-i", str(source),
        "-map", "0:a:0", "-c:a", "libopus", "-b:a", bitrate, "-f", "ogg", "pipe:1",
    ]
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

    def chunks():
        try:
            while chunk := process.stdout.read(64 * 1024):
                yield chunk
        finally:
            process.kill()
            process.wait()

    return StreamingResponse(chunks(), media_type="audio/ogg")


@router.get("/tracks/{track_id}/stream")
def stream(
    track_id: int,
    quality: str = Query("original", pattern="^(original|high|low)$"),
    db: sqlite3.Connection = Depends(get_db),
):
    row = db.execute("SELECT file, start, end, mtime, format FROM tracks WHERE id = ?", (track_id,)).fetchone()
    if row is None:
        raise HTTPException(404, "track not found")
    source = Path(row["file"])
    if not source.exists():
        raise HTTPException(410, "file is gone, rescan library")

    is_segment = row["start"] is not None
    if quality != "original":
        return _transcode(source, row["start"], row["end"], OPUS_BITRATES[quality])
    if is_segment:
        return FileResponse(_segment_file(track_id, row), media_type="audio/flac")
    if row["format"] in MEDIA_TYPES:
        return FileResponse(source, media_type=MEDIA_TYPES[row["format"]])
    return _transcode(source, None, None, OPUS_BITRATES["high"])
