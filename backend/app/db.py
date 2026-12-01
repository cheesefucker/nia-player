import sqlite3
from contextlib import contextmanager
from typing import Iterator

from .config import settings

SCHEMA_VERSION = 2

LIBRARY_TABLES = ("tracks", "albums", "artists", "album_artists", "track_artists")

SCHEMA = """
CREATE TABLE IF NOT EXISTS artists (
    id INTEGER PRIMARY KEY,
    key TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    mbid TEXT,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS albums (
    id INTEGER PRIMARY KEY,
    key TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL,
    artist_id INTEGER,
    artist_credit TEXT NOT NULL,
    year INTEGER,
    dir TEXT NOT NULL,
    has_cover INTEGER NOT NULL DEFAULT 0,
    added_at REAL NOT NULL,
    group_key TEXT NOT NULL,
    is_primary INTEGER NOT NULL DEFAULT 1,
    edition_count INTEGER NOT NULL DEFAULT 1,
    quality REAL NOT NULL DEFAULT 0,
    mb_release_id TEXT,
    mb_release_group_id TEXT,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS album_artists (
    album_id INTEGER NOT NULL,
    artist_id INTEGER NOT NULL,
    position INTEGER NOT NULL,
    PRIMARY KEY (album_id, artist_id)
);

CREATE TABLE IF NOT EXISTS track_artists (
    track_id INTEGER NOT NULL,
    artist_id INTEGER NOT NULL,
    PRIMARY KEY (track_id, artist_id)
);

CREATE TABLE IF NOT EXISTS tracks (
    id INTEGER PRIMARY KEY,
    path TEXT NOT NULL UNIQUE,
    file TEXT NOT NULL,
    start REAL,
    end REAL,
    mtime REAL NOT NULL,
    size INTEGER NOT NULL,
    title TEXT NOT NULL,
    artist TEXT NOT NULL,
    album_title TEXT NOT NULL,
    album_artist TEXT NOT NULL,
    album_dir TEXT NOT NULL,
    year INTEGER,
    album_id INTEGER,
    duplicate_of INTEGER,
    track_no INTEGER,
    disc_no INTEGER,
    duration REAL,
    format TEXT NOT NULL,
    bitrate INTEGER,
    sample_rate INTEGER,
    bit_depth INTEGER,
    added_at REAL NOT NULL,
    search TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS artist_info (
    mbid TEXT PRIMARY KEY,
    fetched_at REAL NOT NULL,
    data TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS mb_cache (
    album_key TEXT PRIMARY KEY,
    checked_at REAL NOT NULL,
    status TEXT NOT NULL,
    release_id TEXT,
    release_group_id TEXT,
    title TEXT,
    year INTEGER,
    credits TEXT
);

CREATE TABLE IF NOT EXISTS downloads (
    id INTEGER PRIMARY KEY,
    source TEXT NOT NULL,
    ref TEXT NOT NULL,
    title TEXT NOT NULL,
    status TEXT NOT NULL,
    progress REAL NOT NULL DEFAULT 0,
    size INTEGER,
    speed INTEGER,
    eta INTEGER,
    error TEXT,
    library_dir TEXT,
    meta TEXT,
    created_at REAL NOT NULL,
    finished_at REAL,
    UNIQUE (source, ref)
);

CREATE INDEX IF NOT EXISTS idx_tracks_album ON tracks(album_id);
CREATE INDEX IF NOT EXISTS idx_tracks_file ON tracks(file);
CREATE INDEX IF NOT EXISTS idx_tracks_duplicate ON tracks(duplicate_of);
CREATE INDEX IF NOT EXISTS idx_albums_group ON albums(group_key);
CREATE INDEX IF NOT EXISTS idx_album_artists_artist ON album_artists(artist_id);
CREATE INDEX IF NOT EXISTS idx_track_artists_artist ON track_artists(artist_id);
"""


def connect() -> sqlite3.Connection:
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(settings.db_path, timeout=30, check_same_thread=False)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA journal_mode=WAL")
    return conn


def init_db() -> None:
    conn = connect()
    try:
        version = conn.execute("PRAGMA user_version").fetchone()[0]
        if version < SCHEMA_VERSION:
            for table in LIBRARY_TABLES:
                conn.execute(f"DROP TABLE IF EXISTS {table}")
            if settings.covers_dir.exists():
                for cover in settings.covers_dir.glob("*.img"):
                    cover.unlink(missing_ok=True)
        conn.executescript(SCHEMA)
        conn.execute(f"PRAGMA user_version = {SCHEMA_VERSION}")
        conn.commit()
    finally:
        conn.close()


@contextmanager
def session() -> Iterator[sqlite3.Connection]:
    conn = connect()
    try:
        yield conn
        conn.commit()
    finally:
        conn.close()


def get_db() -> Iterator[sqlite3.Connection]:
    with session() as conn:
        yield conn


def normalize(*parts: str | None) -> str:
    return " ".join(p for p in parts if p).casefold().replace("ё", "е")
