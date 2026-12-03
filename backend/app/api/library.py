import re
import sqlite3
from dataclasses import asdict

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import Response

from .. import artist_info, artist_photos, covers, musicbrainz, scanner
from ..library_build import album_base_key
from ..db import get_db, normalize

router = APIRouter(prefix="/api", tags=["library"])

TRANSLIT = str.maketrans({
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ж": "zh", "з": "z", "и": "i", "й": "y",
    "к": "k", "л": "l", "м": "m", "н": "n", "о": "o", "п": "p", "р": "r", "с": "s", "т": "t", "у": "u",
    "ф": "f", "х": "h", "ц": "c", "ч": "ch", "ш": "sh", "щ": "sch", "ъ": "", "ы": "y", "ь": "", "э": "e",
    "ю": "yu", "я": "ya",
})
VOLUME_RE = re.compile(r"(vol(ume)?|част[ьи]|pt|part)(?=\d)")

ALBUM_COLUMNS = """
    a.id, a.title, a.year, a.has_cover, substr(a.key, 1, 10) AS cover_v, a.added_at, a.artist_id,
    a.artist_credit AS artist,
    a.edition_count, a.group_key, a.mb_release_group_id,
    (SELECT COUNT(*) FROM tracks t WHERE t.album_id = a.id) AS track_count,
    (SELECT COALESCE(SUM(t.duration), 0) FROM tracks t WHERE t.album_id = a.id) AS duration
"""

TRACK_COLUMNS = """
    t.id, t.title, t.artist, t.track_no, t.disc_no, t.duration, t.format, t.bitrate, t.sample_rate, t.bit_depth,
    t.duplicate_of, a.id AS album_id, a.title AS album, a.has_cover, substr(a.key, 1, 10) AS cover_v,
    a.artist_id AS album_artist_id,
    a.artist_credit AS album_artist
"""

TRACK_FROM = "FROM tracks t JOIN albums a ON a.id = t.album_id"

ARTIST_COVER_FROM = """FROM album_artists aa2 JOIN albums a2 ON a2.id = aa2.album_id
    WHERE aa2.artist_id = ar.id AND a2.has_cover = 1 ORDER BY a2.is_primary DESC, a2.year DESC LIMIT 1"""
ARTIST_COVER = f"""(SELECT a2.id {ARTIST_COVER_FROM}) AS cover_album_id,
    (SELECT substr(a2.key, 1, 10) {ARTIST_COVER_FROM})"""

ALBUM_ORDER = "COALESCE(t.disc_no, 1), t.track_no IS NULL, t.track_no, t.path"


def _rows(cursor) -> list[dict]:
    return [dict(row) for row in cursor.fetchall()]


def _album_artists(db: sqlite3.Connection, album_id: int) -> list[dict]:
    return _rows(db.execute(
        """SELECT ar.id, ar.name FROM album_artists aa JOIN artists ar ON ar.id = aa.artist_id
           WHERE aa.album_id = ? ORDER BY aa.position""",
        (album_id,),
    ))


@router.get("/stats")
def stats(db: sqlite3.Connection = Depends(get_db)) -> dict:
    row = db.execute(
        """SELECT (SELECT COUNT(DISTINCT artist_id) FROM album_artists) AS artists,
           (SELECT COUNT(*) FROM albums WHERE is_primary = 1) AS albums,
           (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NULL) AS tracks,
           (SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NOT NULL) AS duplicates,
           (SELECT COALESCE(SUM(duration), 0) FROM tracks WHERE duplicate_of IS NULL) AS duration,
           (SELECT COALESCE(SUM(size), 0) FROM tracks) AS size"""
    ).fetchone()
    return dict(row)


def _with_photos(artists: list[dict]) -> list[dict]:
    artist_photos.ensure([artist["name"] for artist in artists])
    for artist in artists:
        artist["has_photo"] = artist_photos.has_photo(artist["name"])
    return artists


@router.get("/artists")
def list_artists(db: sqlite3.Connection = Depends(get_db)) -> list[dict]:
    return _with_photos(_rows(db.execute(
        f"""SELECT ar.id, ar.name, COUNT(DISTINCT a.group_key) AS album_count, {ARTIST_COVER} AS cover_v
           FROM artists ar JOIN album_artists aa ON aa.artist_id = ar.id JOIN albums a ON a.id = aa.album_id
           GROUP BY ar.id ORDER BY ar.name COLLATE NOCASE"""
    )))


@router.get("/artist-photo")
def artist_photo_by_name(name: str) -> Response:
    path = artist_photos.photo_path(name)
    if path is None and artist_photos.fetch_if_unknown(name):
        path = artist_photos.photo_path(name)
    if path is None:
        raise HTTPException(404, "no photo")
    data = path.read_bytes()
    return Response(data, media_type=covers.sniff_media_type(data), headers={"Cache-Control": "public, max-age=86400"})


@router.get("/artists/{artist_id}/photo")
def artist_photo(artist_id: int, db: sqlite3.Connection = Depends(get_db)) -> Response:
    artist = db.execute("SELECT name FROM artists WHERE id = ?", (artist_id,)).fetchone()
    if artist is None:
        raise HTTPException(404, "artist not found")
    return artist_photo_by_name(artist["name"])


@router.get("/artists/{artist_id}")
def get_artist(artist_id: int, db: sqlite3.Connection = Depends(get_db)) -> dict:
    artist = db.execute("SELECT id, name, mbid FROM artists WHERE id = ?", (artist_id,)).fetchone()
    if artist is None:
        raise HTTPException(404, "artist not found")
    own_groups = [r["group_key"] for r in db.execute(
        "SELECT DISTINCT a.group_key FROM album_artists aa JOIN albums a ON a.id = aa.album_id WHERE aa.artist_id = ?",
        (artist_id,),
    )]
    feature_groups = [r["group_key"] for r in db.execute(
        """SELECT DISTINCT a.group_key FROM track_artists ta JOIN tracks t ON t.id = ta.track_id
           JOIN albums a ON a.id = t.album_id WHERE ta.artist_id = ?""",
        (artist_id,),
    ) if r["group_key"] not in own_groups]

    def primary_albums(groups: list[str]) -> list[dict]:
        if not groups:
            return []
        marks = ",".join("?" * len(groups))
        return _rows(db.execute(
            f"SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 AND a.group_key IN ({marks}) "
            "ORDER BY a.year IS NULL, a.year DESC, a.title",
            groups,
        ))

    return {
        **dict(artist),
        "has_photo": artist_photos.has_photo(artist["name"]),
        "albums": primary_albums(own_groups),
        "appears_on": primary_albums(feature_groups),
    }


@router.get("/artists/{artist_id}/external")
def artist_external(artist_id: int, refresh: bool = False, db: sqlite3.Connection = Depends(get_db)) -> dict:
    artist = db.execute("SELECT mbid FROM artists WHERE id = ?", (artist_id,)).fetchone()
    if artist is None:
        raise HTTPException(404, "artist not found")
    if not artist["mbid"]:
        return {"available": False}
    info, fetched_at = artist_info.get(artist["mbid"], force=refresh)
    if info is None:
        return {"available": False}
    local = db.execute(
        """SELECT DISTINCT a.title, a.mb_release_group_id FROM albums a
           WHERE a.id IN (SELECT album_id FROM album_artists WHERE artist_id = ?)
              OR a.id IN (SELECT t.album_id FROM tracks t JOIN track_artists ta ON ta.track_id = t.id WHERE ta.artist_id = ?)""",
        (artist_id, artist_id),
    ).fetchall()
    group_ids = {row["mb_release_group_id"] for row in local if row["mb_release_group_id"]}
    title_keys = {_release_key(row["title"]) for row in local}
    releases = [
        {**release, "owned": release["id"] in group_ids or _release_key(release["title"]) in title_keys}
        for release in info["releases"]
    ]
    return {**info, "available": True, "releases": releases, "fetched_at": fetched_at}


def _release_key(title: str) -> str:
    return VOLUME_RE.sub("", album_base_key(title).translate(TRANSLIT))


@router.get("/mb/cover/{release_group_id}")
def release_group_cover(release_group_id: str) -> Response:
    data = artist_info.cover(release_group_id)
    if data is None:
        raise HTTPException(404, "no cover")
    return Response(data, media_type=covers.sniff_media_type(data), headers={"Cache-Control": "public, max-age=604800"})


@router.get("/artists/{artist_id}/tracks")
def artist_tracks(artist_id: int, db: sqlite3.Connection = Depends(get_db)) -> list[dict]:
    return _rows(db.execute(
        f"""SELECT {TRACK_COLUMNS} {TRACK_FROM}
            WHERE t.duplicate_of IS NULL AND (
                a.id IN (SELECT album_id FROM album_artists WHERE artist_id = ?)
                OR t.id IN (SELECT track_id FROM track_artists WHERE artist_id = ?))
            ORDER BY a.year IS NULL, a.year, a.id, {ALBUM_ORDER}""",
        (artist_id, artist_id),
    ))


@router.get("/albums")
def list_albums(
    sort: str = Query("added", pattern="^(added|title|artist|year)$"),
    limit: int = Query(500, le=5000),
    offset: int = 0,
    db: sqlite3.Connection = Depends(get_db),
) -> list[dict]:
    order = {
        "added": "a.added_at DESC",
        "title": "a.title COLLATE NOCASE",
        "artist": "a.artist_credit COLLATE NOCASE, a.year",
        "year": "a.year IS NULL, a.year DESC",
    }[sort]
    return _rows(db.execute(
        f"SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 ORDER BY {order} LIMIT ? OFFSET ?",
        (limit, offset),
    ))


@router.get("/albums/{album_id}")
def get_album(album_id: int, db: sqlite3.Connection = Depends(get_db)) -> dict:
    album = db.execute(f"SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.id = ?", (album_id,)).fetchone()
    if album is None:
        raise HTTPException(404, "album not found")
    tracks = _rows(db.execute(f"SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE a.id = ? ORDER BY {ALBUM_ORDER}", (album_id,)))
    editions = _rows(db.execute(
        """SELECT a.id, a.title, a.year, a.is_primary, a.quality,
           (SELECT COUNT(*) FROM tracks t WHERE t.album_id = a.id) AS track_count,
           (SELECT GROUP_CONCAT(DISTINCT UPPER(t.format)) FROM tracks t WHERE t.album_id = a.id) AS formats,
           (SELECT MAX(t.bit_depth) FROM tracks t WHERE t.album_id = a.id) AS bit_depth,
           (SELECT MAX(t.sample_rate) FROM tracks t WHERE t.album_id = a.id) AS sample_rate
           FROM albums a WHERE a.group_key = ? ORDER BY a.is_primary DESC, a.quality DESC, a.id""",
        (album["group_key"],),
    ))
    return {**dict(album), "artists": _album_artists(db, album_id), "tracks": tracks, "editions": editions}


@router.get("/albums/{album_id}/cover")
def album_cover(album_id: int) -> Response:
    path = covers.cover_path(album_id)
    if not path.exists():
        raise HTTPException(404, "no cover")
    data = path.read_bytes()
    return Response(
        data, media_type=covers.sniff_media_type(data), headers={"Cache-Control": "public, max-age=31536000, immutable"}
    )


@router.get("/tracks/random")
def random_tracks(limit: int = Query(50, le=500), db: sqlite3.Connection = Depends(get_db)) -> list[dict]:
    return _rows(db.execute(
        f"SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL ORDER BY RANDOM() LIMIT ?", (limit,)
    ))


@router.get("/search")
def search(q: str = Query(min_length=1), limit: int = Query(20, le=100), db: sqlite3.Connection = Depends(get_db)) -> dict:
    words = normalize(q).split()
    if not words:
        return {"artists": [], "albums": [], "tracks": []}

    def where(column: str) -> tuple[str, list[str]]:
        return " AND ".join(f"{column} LIKE ?" for _ in words), [f"%{w}%" for w in words]

    artist_sql, artist_args = where("ar.search")
    album_sql, album_args = where("a.search")
    track_sql, track_args = where("t.search")
    return {
        "artists": _with_photos(_rows(db.execute(
            f"""SELECT ar.id, ar.name, {ARTIST_COVER} AS cover_v FROM artists ar
                WHERE {artist_sql} AND (EXISTS (SELECT 1 FROM album_artists aa WHERE aa.artist_id = ar.id)
                    OR EXISTS (SELECT 1 FROM track_artists ta WHERE ta.artist_id = ar.id))
                ORDER BY EXISTS (SELECT 1 FROM album_artists aa WHERE aa.artist_id = ar.id) DESC, ar.name LIMIT ?""",
            (*artist_args, limit),
        ))),
        "albums": _rows(db.execute(
            f"SELECT {ALBUM_COLUMNS} FROM albums a WHERE a.is_primary = 1 AND {album_sql} ORDER BY a.title LIMIT ?",
            (*album_args, limit),
        )),
        "tracks": _rows(db.execute(
            f"SELECT {TRACK_COLUMNS} {TRACK_FROM} WHERE t.duplicate_of IS NULL AND {track_sql} ORDER BY t.title LIMIT ?",
            (*track_args, limit),
        )),
    }


@router.post("/library/scan")
def start_scan(full: bool = False) -> dict:
    return {"started": scanner.scan_in_background(full)}


@router.get("/musicbrainz/status")
def musicbrainz_status() -> dict:
    return musicbrainz.summary()


@router.post("/musicbrainz/sync")
def musicbrainz_sync(force: bool = False) -> dict:
    return {"started": musicbrainz.run_in_background(force)}


@router.get("/library/status")
def scan_status() -> dict:
    data = asdict(scanner.status)
    data["errors"] = data["errors"][-20:]
    return data
