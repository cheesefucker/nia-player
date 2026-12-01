import json
import logging
import re
import threading
import time
from urllib.parse import quote

import httpx

from . import musicbrainz
from .config import settings
from .db import session

log = logging.getLogger("ponos.artist_info")

REFRESH_AFTER = 3 * 24 * 3600
RETRY_FAILED_AFTER = 6 * 3600
MISSING_COVER_TTL = 7 * 24 * 3600
BROWSE_LIMIT = 100
MAX_RELEASE_GROUPS = 300
BIO_LANGS = ("ru", "en")
COVER_URL = "https://coverartarchive.org/release-group/{}/front-250"
MBID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
WIKIDATA_RE = re.compile(r"wikidata\.org/wiki/(Q\d+)")
WIKIPEDIA_RE = re.compile(r"https?://(\w+)\.wikipedia\.org/wiki/(.+)$")

LINK_LABELS = {
    "official homepage": "Сайт",
    "wikipedia": "Википедия",
    "youtube": "YouTube",
    "bandcamp": "Bandcamp",
    "soundcloud": "SoundCloud",
    "last.fm": "Last.fm",
    "discogs": "Discogs",
    "genius": "Genius",
}
HOST_LABELS = {
    "open.spotify.com": "Spotify",
    "music.apple.com": "Apple Music",
    "music.yandex.ru": "Яндекс Музыка",
    "music.yandex.com": "Яндекс Музыка",
    "instagram.com": "Instagram",
    "vk.com": "VK",
    "t.me": "Telegram",
    "twitter.com": "X",
    "x.com": "X",
    "tiktok.com": "TikTok",
    "youtube.com": "YouTube",
    "music.youtube.com": "YouTube Music",
    "soundcloud.com": "SoundCloud",
    "genius.com": "Genius",
    "discogs.com": "Discogs",
    "last.fm": "Last.fm",
}

_refreshing: set[str] = set()
_refreshing_lock = threading.Lock()
_client = httpx.Client(timeout=20, follow_redirects=True, headers={"User-Agent": musicbrainz.USER_AGENT})


def _year(date: str | None) -> int | None:
    match = re.match(r"(\d{4})", date or "")
    return int(match.group(1)) if match else None


def _host(url: str) -> str:
    match = re.match(r"https?://(?:www\.)?([^/]+)", url)
    return match.group(1).lower() if match else ""


def _links(relations: list[dict]) -> list[dict]:
    links: list[dict] = []
    seen: set[str] = set()
    for relation in relations:
        url = (relation.get("url") or {}).get("resource")
        if not url or relation.get("ended"):
            continue
        host = _host(url)
        label = HOST_LABELS.get(host) or LINK_LABELS.get(relation.get("type") or "")
        if not label or label in seen:
            continue
        seen.add(label)
        links.append({"label": label, "url": url})
    return links


def _wikipedia_title(relations: list[dict]) -> tuple[str, str] | None:
    direct: dict[str, str] = {}
    wikidata = None
    for relation in relations:
        url = (relation.get("url") or {}).get("resource") or ""
        match = WIKIPEDIA_RE.match(url)
        if match:
            direct[match.group(1)] = match.group(2)
        match = WIKIDATA_RE.search(url)
        if match:
            wikidata = match.group(1)
    if wikidata:
        try:
            entity = _client.get(f"https://www.wikidata.org/wiki/Special:EntityData/{wikidata}.json").json()
            sitelinks = entity["entities"][wikidata].get("sitelinks") or {}
            for lang in BIO_LANGS:
                link = sitelinks.get(f"{lang}wiki")
                if link:
                    return lang, link["title"]
        except (httpx.HTTPError, KeyError, ValueError) as error:
            log.warning("wikidata %s: %s", wikidata, error)
    for lang in BIO_LANGS:
        if lang in direct:
            return lang, direct[lang]
    return None


def _bio(relations: list[dict]) -> dict | None:
    found = _wikipedia_title(relations)
    if not found:
        return None
    lang, title = found
    try:
        response = _client.get(f"https://{lang}.wikipedia.org/api/rest_v1/page/summary/{quote(title.replace(' ', '_'), safe='')}")
        response.raise_for_status()
        summary = response.json()
    except (httpx.HTTPError, ValueError) as error:
        log.warning("wikipedia %s:%s: %s", lang, title, error)
        return None
    text = (summary.get("extract") or "").strip()
    if not text:
        return None
    page = ((summary.get("content_urls") or {}).get("desktop") or {}).get("page")
    return {"text": text, "url": page, "lang": lang}


def _release_groups(mbid: str) -> list[dict]:
    groups: list[dict] = []
    offset = 0
    while offset < MAX_RELEASE_GROUPS:
        data = musicbrainz.get_json("release-group", {"artist": mbid, "limit": BROWSE_LIMIT, "offset": offset})
        page = data.get("release-groups") or []
        for group in page:
            groups.append({
                "id": group["id"],
                "title": group.get("title") or "",
                "type": group.get("primary-type"),
                "secondary": group.get("secondary-types") or [],
                "year": _year(group.get("first-release-date")),
            })
        offset += len(page)
        if not page or offset >= (data.get("release-group-count") or 0):
            break
    return groups


def _fetch(mbid: str) -> dict:
    artist = musicbrainz.get_json(f"artist/{mbid}", {"inc": "url-rels+genres"})
    relations = artist.get("relations") or []
    genres = sorted(artist.get("genres") or [], key=lambda g: -(g.get("count") or 0))
    life = artist.get("life-span") or {}
    return {
        "type": artist.get("type"),
        "country": (artist.get("area") or {}).get("name"),
        "begin_area": (artist.get("begin-area") or {}).get("name"),
        "begin": _year(life.get("begin")),
        "end": _year(life.get("end")) if life.get("ended") else None,
        "disambiguation": artist.get("disambiguation") or None,
        "genres": [g["name"] for g in genres[:6] if g.get("name")],
        "links": _links(relations),
        "bio": _bio(relations),
        "releases": _release_groups(mbid),
    }


def _read(mbid: str) -> tuple[float, dict | None] | None:
    with session() as conn:
        row = conn.execute("SELECT fetched_at, data FROM artist_info WHERE mbid = ?", (mbid,)).fetchone()
    return (row["fetched_at"], json.loads(row["data"])) if row else None


def _store(mbid: str, data: dict | None) -> None:
    with session() as conn:
        conn.execute(
            "INSERT OR REPLACE INTO artist_info (mbid, fetched_at, data) VALUES (?, ?, ?)",
            (mbid, time.time(), json.dumps(data, ensure_ascii=False)),
        )


def _refresh(mbid: str, previous: dict | None) -> dict | None:
    try:
        data = _fetch(mbid)
    except (httpx.HTTPError, RuntimeError, ValueError) as error:
        log.warning("artist info %s: %s", mbid, error)
        if previous is not None:
            return previous
        data = None
    _store(mbid, data)
    return data


def _refresh_in_background(mbid: str, previous: dict | None) -> None:
    with _refreshing_lock:
        if mbid in _refreshing:
            return
        _refreshing.add(mbid)

    def work() -> None:
        try:
            _refresh(mbid, previous)
        finally:
            with _refreshing_lock:
                _refreshing.discard(mbid)

    threading.Thread(target=work, name=f"artist-info-{mbid}", daemon=True).start()


def get(mbid: str, force: bool = False) -> tuple[dict | None, float]:
    cached = _read(mbid)
    if cached is None or force:
        data = _refresh(mbid, cached[1] if cached else None)
        return data, time.time()
    fetched_at, data = cached
    age = time.time() - fetched_at
    if age > (RETRY_FAILED_AFTER if data is None else REFRESH_AFTER):
        _refresh_in_background(mbid, data)
    return data, fetched_at


def cover(release_group_id: str) -> bytes | None:
    if not MBID_RE.match(release_group_id):
        return None
    directory = settings.data_dir / "mb_covers"
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{release_group_id}.img"
    missing = directory / f"{release_group_id}.none"
    if path.exists():
        return path.read_bytes()
    if missing.exists() and time.time() - missing.stat().st_mtime < MISSING_COVER_TTL:
        return None
    try:
        response = _client.get(COVER_URL.format(release_group_id))
    except httpx.HTTPError as error:
        log.warning("cover art %s: %s", release_group_id, error)
        return None
    if response.status_code != 200 or not response.content:
        missing.touch()
        return None
    path.write_bytes(response.content)
    return response.content
