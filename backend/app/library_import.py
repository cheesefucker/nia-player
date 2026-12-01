import errno
import logging
import os
import re
import shutil
from pathlib import Path

from .config import settings

log = logging.getLogger("ponos.import")

JUNK_NAMES = {"thumbs.db", ".ds_store", "desktop.ini"}
JUNK_SUFFIXES = {".url", ".lnk", ".torrent", ".!qb", ".part"}
INVALID_CHARS_RE = re.compile(r'[\\/:*?"<>|\x00-\x1f]')


def safe_name(name: str) -> str:
    cleaned = INVALID_CHARS_RE.sub("_", name).strip(" .")
    return cleaned[:180] or "Unknown"


def _unique_dir(base: Path) -> Path:
    if not base.exists():
        return base
    counter = 2
    while True:
        candidate = base.with_name(f"{base.name} [{counter}]")
        if not candidate.exists():
            return candidate
        counter += 1


def _is_junk(path: Path) -> bool:
    return path.name.casefold() in JUNK_NAMES or path.suffix.casefold() in JUNK_SUFFIXES


def _link_or_copy(source: Path, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    try:
        os.link(source, target)
    except OSError as exc:
        if exc.errno not in (errno.EXDEV, errno.EPERM, errno.EMLINK):
            raise
        shutil.copy2(source, target)


def import_into_library(source: Path, title: str, move: bool) -> Path:
    if not source.exists():
        raise FileNotFoundError(f"downloaded content not found: {source}")
    folder_name = safe_name(source.name if source.is_dir() else (title or source.stem))
    destination = _unique_dir(settings.music_dir / folder_name)

    if source.is_file():
        files = [(source, destination / source.name)]
    else:
        files = [(path, destination / path.relative_to(source)) for path in source.rglob("*") if path.is_file()]

    copied = 0
    for file_source, file_target in files:
        if _is_junk(file_source):
            continue
        if move:
            file_target.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(file_source, file_target)
        else:
            _link_or_copy(file_source, file_target)
        copied += 1

    if copied == 0:
        raise ValueError("no files to import")
    if move and source.is_dir():
        shutil.rmtree(source, ignore_errors=True)
    log.info("imported %d files into %s", copied, destination)
    return destination
