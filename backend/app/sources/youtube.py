import logging
import re
import shutil
import threading
import time
import zlib
from pathlib import Path

import base64

import httpx
import yt_dlp
from mutagen.flac import Picture
from mutagen.oggopus import OggOpus
from ytmusicapi import YTMusic

from .. import downloads
from ..config import settings
from ..db import normalize, session
from ..library_import import safe_name

log = logging.getLogger("ponos.youtube")

SOURCE = "youtube"
STREAM_FORMAT = "bestaudio[acodec=opus]/bestaudio[ext=m4a]/bestaudio"
URL_TTL_SECONDS = 3 * 3600
PLAYER_CLIENTS = ["visionos", "default"]
BRACKETS_RE = re.compile(r"\s*[\(\[][^\)\]]*[\)\]]")
NOISE_BRACKETS_RE = re.compile(
    r"\s*[\(\[][^\)\]]*(remaster|digital master|anniversary|deluxe|bonus|explicit|version|mono|stereo)[^\)\]]*[\)\]]",
    re.IGNORECASE,
)
SUFFIX_RE = re.compile(r"\s+-\s+.*(remaster|version|edit|mix|live|mono|stereo).*$", re.IGNORECASE)

_ytm: YTMusic | None = None
_ytm_lock = threading.Lock()
_url_cache: dict[str, tuple[float, dict]] = {}
_url_lock = threading.Lock()


def _music() -> YTMusic:
    global _ytm
    with _ytm_lock:
        if _ytm is None:
            _ytm = YTMusic()
        return _ytm


def _ydl_options(extra: dict | None = None) -> dict:
    options = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "extractor_args": {"youtube": {"player_client": PLAYER_CLIENTS}},
    }
    if not shutil.which("deno") and shutil.which("node"):
        options["js_runtimes"] = {"node": {}}
    options.update(extra or {})
    return options


def display_title(title: str) -> str:
    return SUFFIX_RE.sub("", NOISE_BRACKETS_RE.sub("", title)).strip() or title


def clean_title(title: str) -> str:
    return normalize(SUFFIX_RE.sub("", BRACKETS_RE.sub("", title))).strip() or normalize(title)


def _youtube_id(video_id: str) -> int:
    return -(zlib.crc32(video_id.encode()) & 0x7FFFFFFF) - 1


def _thumbnail(item: dict) -> str | None:
    thumbnails = item.get("thumbnail") or item.get("thumbnails") or []
    if not thumbnails:
        return None
    url = thumbnails[-1].get("url")
    if url and "googleusercontent.com" in url:
        url = re.sub(r"=w\d+-h\d+.*$", "=w544-h544-l90-rj", url)
    return url


def _duration(text: str | None) -> float | None:
    if not text:
        return None
    total = 0
    for part in text.split(":"):
        if not part.isdigit():
            return None
        total = total * 60 + int(part)
    return float(total)


def youtube_track(item: dict) -> dict:
    artists = ", ".join(a["name"] for a in item.get("artists") or [] if a.get("name")) or "Unknown Artist"
    raw_album = item.get("album")
    album = raw_album.get("name") or "" if isinstance(raw_album, dict) else raw_album or ""
    return {
        "id": _youtube_id(item["videoId"]),
        "source": "youtube",
        "video_id": item["videoId"],
        "title": item.get("title") or item["videoId"],
        "artist": artists,
        "album": album,
        "album_id": 0,
        "album_artist_id": 0,
        "album_artist": artists,
        "has_cover": 0,
        "thumbnail": _thumbnail(item),
        "duration": item.get("duration_seconds") or _duration(item.get("length") or item.get("duration")),
        "track_no": None,
        "disc_no": None,
        "format": "youtube",
        "bitrate": None,
        "sample_rate": None,
    }


def _match_local(conn, title: str, artist: str, local_query) -> dict | None:
    title_key = clean_title(title)
    artist_words = normalize(re.split(r",|&| feat", artist, maxsplit=1)[0]).split()
    title_words = title_key.split()
    if not title_words:
        return None
    words = title_words[:4] + artist_words[:2]
    rows = local_query(conn, words)
    for row in rows:
        if clean_title(row["title"]) == title_key:
            return row
    return None


def find_video_id(title: str, artist: str) -> str | None:
    results = _music().search(f"{artist} {display_title(title)}", filter="songs", limit=5)
    title_key = clean_title(title)
    for result in results:
        if clean_title(result.get("title", "")) == title_key and result.get("videoId"):
            return result["videoId"]
    return results[0]["videoId"] if results and results[0].get("videoId") else None


def radio(video_id: str, local_query, limit: int = 50) -> list[dict]:
    playlist = _music().get_watch_playlist(video_id, radio=True, limit=limit)
    items = []
    seen: set[str] = set()
    with session() as conn:
        for entry in playlist.get("tracks", []):
            if not entry.get("videoId") or entry["videoId"] in seen:
                continue
            seen.add(entry["videoId"])
            track = youtube_track(entry)
            local = _match_local(conn, track["title"], track["artist"], local_query)
            if local is not None:
                items.append({**dict(local), "source": "local", "video_id": entry["videoId"]})
            else:
                items.append(track)
    return items


def resolve_stream(video_id: str) -> dict:
    with _url_lock:
        cached = _url_cache.get(video_id)
        if cached and cached[0] > time.time():
            return cached[1]
    with yt_dlp.YoutubeDL(_ydl_options({"format": STREAM_FORMAT, "skip_download": True})) as ydl:
        info = ydl.extract_info(f"https://music.youtube.com/watch?v={video_id}", download=False)
    stream = {
        "url": info["url"],
        "ext": info.get("ext"),
        "mime": "audio/webm" if info.get("ext") == "webm" else "audio/mp4",
        "size": info.get("filesize") or info.get("filesize_approx"),
        "headers": info.get("http_headers") or {},
    }
    with _url_lock:
        _url_cache[video_id] = (time.time() + URL_TTL_SECONDS, stream)
    return stream


def forget_stream(video_id: str) -> None:
    with _url_lock:
        _url_cache.pop(video_id, None)


def _fetch_cover(url: str | None) -> bytes | None:
    if not url:
        return None
    try:
        response = httpx.get(url, timeout=20, follow_redirects=True)
    except httpx.HTTPError:
        return None
    if response.status_code != 200 or not response.headers.get("content-type", "").startswith("image/"):
        return None
    return response.content


def _tag(
    path: Path,
    title: str,
    artist: str,
    album: str,
    cover: bytes | None,
    album_artist: str | None = None,
    track_no: int | None = None,
    year: str | None = None,
) -> None:
    try:
        audio = OggOpus(path)
    except Exception:
        return
    if cover:
        picture = Picture()
        picture.type = 3
        picture.mime = "image/png" if cover.startswith(b"\x89PNG") else "image/jpeg"
        picture.data = cover
        audio["metadata_block_picture"] = [base64.b64encode(picture.write()).decode("ascii")]
    audio["title"] = title
    audio["artist"] = artist
    audio["albumartist"] = album_artist or artist.split(",")[0].strip()
    if album:
        audio["album"] = album
    if track_no:
        audio["tracknumber"] = str(track_no)
    if year:
        audio["date"] = str(year)
    audio.save()


def _fetch_audio(video_id: str, target_dir: Path, base_name: str, on_progress) -> Path:
    target_dir.mkdir(parents=True, exist_ok=True)
    last_update = 0.0

    def progress(state: dict) -> None:
        nonlocal last_update
        if state.get("status") != "downloading" or time.time() - last_update < 1:
            return
        last_update = time.time()
        total = state.get("total_bytes") or state.get("total_bytes_estimate") or 0
        on_progress((state.get("downloaded_bytes") or 0) / total if total else 0, int(state.get("speed") or 0), state.get("eta"))

    options = _ydl_options({
        "format": "bestaudio[acodec=opus]/bestaudio",
        "outtmpl": str(target_dir / f"{base_name}.%(ext)s"),
        "progress_hooks": [progress],
        "postprocessors": [{"key": "FFmpegExtractAudio", "preferredcodec": "opus"}],
    })
    with yt_dlp.YoutubeDL(options) as ydl:
        ydl.download([f"https://music.youtube.com/watch?v={video_id}"])
    result = target_dir / f"{base_name}.opus"
    if not result.exists():
        raise FileNotFoundError("yt-dlp не создал файл")
    return result


def _primary(artist: str) -> str:
    return artist.split(",")[0].strip() or "Unknown Artist"


def _download_worker(download_id: int, video_id: str, title: str, artist: str, album: str, thumbnail: str | None) -> None:
    target_dir = settings.music_dir / "YouTube" / safe_name(_primary(artist))
    base_name = safe_name(f"{_primary(artist)} - {display_title(title) or title}")

    def progress(fraction: float, speed: int, eta) -> None:
        downloads.update(download_id, status="downloading", progress=fraction, speed=speed, eta=eta)

    try:
        downloads.update(download_id, status="downloading")
        result = _fetch_audio(video_id, target_dir, base_name, progress)
        _tag(result, display_title(title) or title, artist, album, _fetch_cover(thumbnail))
        downloads.update(
            download_id, status="done", progress=1.0, speed=0, eta=None,
            library_dir=str(result), finished_at=time.time(),
        )
        downloads.request_scan()
    except Exception as exc:
        downloads.mark_error(download_id, f"YouTube: {exc}")


def download(video_id: str, title: str, artist: str, album: str, thumbnail: str | None) -> dict:
    record = downloads.create(
        SOURCE, video_id, f"{artist} — {display_title(title) or title}",
        {"title": title, "artist": artist, "album": album, "thumbnail": thumbnail},
    )
    if record["status"] in ("queued",):
        threading.Thread(
            target=_download_worker,
            args=(record["id"], video_id, title, artist, album, thumbnail),
            name=f"yt-{video_id}",
            daemon=True,
        ).start()
    return record


def _thumb_url(thumbnails: list[dict] | None) -> str | None:
    return _thumbnail({"thumbnails": thumbnails or []})


def _artist_names(artists: list[dict] | None) -> str:
    return ", ".join(a["name"] for a in artists or [] if a.get("name"))


def _album_card(item: dict, fallback_artist: str = "") -> dict:
    return {
        "browse_id": item.get("browseId"),
        "title": item.get("title"),
        "artist": _artist_names(item.get("artists")) or fallback_artist,
        "year": item.get("year"),
        "type": item.get("type"),
        "thumbnail": _thumb_url(item.get("thumbnails")),
    }


def _with_local(tracks: list[dict], local_query) -> list[dict]:
    result = []
    with session() as conn:
        for track in tracks:
            local = _match_local(conn, track["title"], track["artist"], local_query)
            if local is not None:
                result.append({**dict(local), "source": "local", "video_id": track["video_id"]})
            else:
                result.append(track)
    return result


def catalog_search(query: str, local_query) -> dict:
    music = _music()
    artists = music.search(query, filter="artists", limit=8)
    albums = music.search(query, filter="albums", limit=20)
    songs = music.search(query, filter="songs", limit=12)
    return {
        "artists": [
            {"browse_id": a["browseId"], "name": a.get("artist"), "thumbnail": _thumb_url(a.get("thumbnails"))}
            for a in artists if a.get("browseId")
        ][:8],
        "albums": [_album_card(a) for a in albums if a.get("browseId")],
        "songs": _with_local([youtube_track(s) for s in songs if s.get("videoId")], local_query),
    }


def artist_page(browse_id: str, local_query) -> dict:
    music = _music()
    data = music.get_artist(browse_id)
    name = data.get("name") or ""

    def section(key: str) -> list[dict]:
        block = data.get(key) or {}
        items = block.get("results") or []
        if block.get("browseId") and block.get("params"):
            try:
                items = music.get_artist_albums(block["browseId"], block["params"]) or items
            except Exception as exc:
                log.warning("full %s list failed for %s: %s", key, browse_id, exc)
        return [_album_card(i, name) for i in items if i.get("browseId")]

    songs = []
    for song in (data.get("songs") or {}).get("results") or []:
        if song.get("videoId"):
            songs.append(youtube_track(song))
    related = [
        {"browse_id": r.get("browseId"), "name": r.get("title"), "thumbnail": _thumb_url(r.get("thumbnails"))}
        for r in (data.get("related") or {}).get("results") or [] if r.get("browseId")
    ]
    return {
        "browse_id": browse_id,
        "name": name,
        "description": data.get("description"),
        "thumbnail": (data.get("thumbnails") or [{}])[-1].get("url"),
        "monthly_listeners": data.get("monthlyListeners"),
        "albums": section("albums"),
        "singles": section("singles"),
        "songs": _with_local(songs, local_query),
        "related": related,
    }


def album_page(browse_id: str, local_query) -> dict:
    data = _music().get_album(browse_id)
    artist = _artist_names(data.get("artists"))
    artist_id = next((a.get("id") for a in data.get("artists") or [] if a.get("id")), None)
    cover = _thumb_url(data.get("thumbnails"))
    tracks = []
    local_count = 0
    with session() as conn:
        for index, item in enumerate(data.get("tracks") or [], 1):
            if not item.get("videoId"):
                continue
            track = youtube_track(item)
            track["album"] = data.get("title") or ""
            track["thumbnail"] = cover
            track["track_no"] = item.get("trackNumber") or index
            track["available"] = item.get("isAvailable", True)
            local = _match_local(conn, track["title"], track["artist"], local_query)
            if local is not None:
                local_count += 1
                tracks.append({**dict(local), "source": "local", "video_id": item["videoId"], "track_no": track["track_no"]})
            else:
                tracks.append(track)
    return {
        "browse_id": browse_id,
        "title": data.get("title"),
        "type": data.get("type"),
        "year": data.get("year"),
        "artist": artist,
        "artist_browse_id": artist_id,
        "thumbnail": cover,
        "duration": data.get("duration_seconds"),
        "tracks": tracks,
        "local_count": local_count,
    }


def _album_worker(download_id: int, album: dict) -> None:
    artist = _primary(album["artist"])
    folder = f"{album['year']} - {album['title']}" if album.get("year") else album["title"]
    target_dir = settings.music_dir / "YouTube" / safe_name(artist) / safe_name(folder)
    cover = _fetch_cover(album.get("thumbnail"))
    tracks = album["tracks"]
    failed = []
    for position, track in enumerate(tracks):
        number = track.get("track_no") or position + 1
        title = display_title(track["title"]) or track["title"]
        base_name = safe_name(f"{number:02d} - {title}")
        if (target_dir / f"{base_name}.opus").exists():
            continue

        def progress(fraction: float, speed: int, eta, position=position) -> None:
            downloads.update(
                download_id,
                status="downloading",
                progress=(position + fraction) / len(tracks),
                speed=speed,
                eta=None,
            )

        try:
            result = _fetch_audio(track["video_id"], target_dir, base_name, progress)
            _tag(result, title, track["artist"], album["title"], cover, artist, number, album.get("year"))
        except Exception as exc:
            log.warning("album track %s failed: %s", track["video_id"], exc)
            failed.append(title)
        downloads.update(download_id, progress=(position + 1) / len(tracks))

    if len(failed) == len(tracks):
        downloads.mark_error(download_id, "не скачался ни один трек")
        return
    downloads.update(
        download_id,
        status="done" if not failed else "error",
        error=f"не скачались: {', '.join(failed)}" if failed else None,
        progress=1.0, speed=0, eta=None, library_dir=str(target_dir), finished_at=time.time(),
    )
    downloads.request_scan()


def download_album(browse_id: str) -> dict:
    data = _music().get_album(browse_id)
    tracks = []
    for index, item in enumerate(data.get("tracks") or [], 1):
        if item.get("videoId") and item.get("isAvailable", True):
            tracks.append({
                "video_id": item["videoId"],
                "title": item.get("title") or item["videoId"],
                "artist": _artist_names(item.get("artists")) or _artist_names(data.get("artists")),
                "track_no": item.get("trackNumber") or index,
            })
    if not tracks:
        raise ValueError("в альбоме нет доступных треков")
    album = {
        "title": data.get("title") or browse_id,
        "artist": _artist_names(data.get("artists")) or tracks[0]["artist"],
        "year": data.get("year"),
        "thumbnail": _thumb_url(data.get("thumbnails")),
        "tracks": tracks,
    }
    record = downloads.create(
        SOURCE, f"album:{browse_id}", f"{_primary(album['artist'])} — {album['title']}",
        {"browse_id": browse_id, "tracks": len(tracks)},
    )
    if record["status"] == "queued":
        threading.Thread(target=_album_worker, args=(record["id"], album), name=f"yt-album-{browse_id}", daemon=True).start()
    return record


def recover_interrupted() -> None:
    for item in downloads.active(SOURCE):
        downloads.mark_error(item["id"], "прервано перезапуском сервера, нажми ещё раз")
