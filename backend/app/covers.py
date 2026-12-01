import re
from pathlib import Path

import base64

import mutagen
from mutagen.flac import FLAC, Picture
from mutagen.id3 import ID3
from mutagen.mp4 import MP4

from .config import settings

FOLDER_COVER_NAMES = ("cover", "folder", "front", "обложка", "album", "albumart")
SCANS_DIR_RE = re.compile(r"^(scans?|covers?|artwork|art|images?|сканы|скан|обложк[аи]|буклет)$", re.IGNORECASE)
IMAGE_EXTS = (".jpg", ".jpeg", ".png", ".webp")


def cover_path(album_id: int) -> Path:
    return settings.covers_dir / f"{album_id}.img"


def extract_embedded(track_path: Path) -> bytes | None:
    try:
        audio = mutagen.File(track_path)
    except Exception:
        return None
    if audio is None:
        return None
    if isinstance(audio, FLAC) and audio.pictures:
        front = [p for p in audio.pictures if p.type == 3]
        return (front or audio.pictures)[0].data
    if isinstance(audio, MP4):
        covr = audio.tags.get("covr") if audio.tags else None
        return bytes(covr[0]) if covr else None
    tags = audio.tags
    if tags is not None and hasattr(tags, "get") and not isinstance(tags, ID3):
        blocks = tags.get("metadata_block_picture") or []
        pictures = []
        for block in blocks:
            try:
                pictures.append(Picture(base64.b64decode(block)))
            except Exception:
                pass
        if pictures:
            front = [p for p in pictures if p.type == 3]
            return (front or pictures)[0].data
    if isinstance(tags, ID3):
        frames = tags.getall("APIC")
        if frames:
            front = [f for f in frames if f.type == 3]
            return (front or frames)[0].data
    return None


def _images_in(directory: Path) -> list[Path]:
    try:
        return [p for p in directory.iterdir() if p.is_file() and p.suffix.lower() in IMAGE_EXTS]
    except OSError:
        return []


def _pick(images: list[Path], allow_any: bool) -> Path | None:
    for name in FOLDER_COVER_NAMES:
        for image in images:
            if image.stem.casefold() == name:
                return image
    for name in FOLDER_COVER_NAMES:
        for image in images:
            if name in image.stem.casefold():
                return image
    if allow_any and images:
        return max(images, key=lambda p: p.stat().st_size)
    return None


def find_folder_image(album_dir: Path) -> Path | None:
    found = _pick(_images_in(album_dir), allow_any=True)
    if found is not None:
        return found
    try:
        scan_dirs = [d for d in album_dir.iterdir() if d.is_dir() and SCANS_DIR_RE.match(d.name)]
    except OSError:
        scan_dirs = []
    for directory in scan_dirs:
        found = _pick(_images_in(directory), allow_any=False)
        if found is not None:
            return found
    if album_dir.parent != settings.music_dir and album_dir != settings.music_dir:
        return _pick(_images_in(album_dir.parent), allow_any=False)
    return None


def store_cover(album_id: int, album_dir: Path, sample_track: Path) -> bool:
    settings.covers_dir.mkdir(parents=True, exist_ok=True)
    data = extract_embedded(sample_track)
    if data is None:
        image = find_folder_image(album_dir)
        if image is not None:
            data = image.read_bytes()
    if data is None:
        return False
    cover_path(album_id).write_bytes(data)
    return True


def sniff_media_type(data: bytes) -> str:
    if data.startswith(b"\x89PNG"):
        return "image/png"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return "image/jpeg"
