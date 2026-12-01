import hashlib
import json
import logging
import re
import time
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

from . import covers
from .db import normalize

log = logging.getLogger("ponos.build")

LOSSLESS_FORMATS = {"flac", "wav", "ape", "wv", "alac", "aiff"}
DUPLICATE_DURATION_TOLERANCE = 3.0
DUPLICATE_DURATION_RATIO = 0.25

PROTECTED_NAMES = {
    "simon & garfunkel",
    "earth, wind & fire",
    "tyler, the creator",
    "crosby, stills, nash & young",
    "crosby, stills & nash",
    "hall & oates",
    "daryl hall & john oates",
    "mumford & sons",
    "florence + the machine",
    "sly & the family stone",
    "kool & the gang",
    "ike & tina turner",
    "peter, paul and mary",
    "emerson, lake & palmer",
    "blood, sweat & tears",
    "nick cave & the bad seeds",
    "echo & the bunnymen",
    "siouxsie and the banshees",
    "tom petty and the heartbreakers",
    "bob marley & the wailers",
    "huey lewis & the news",
    "derek & the dominos",
    "prince & the revolution",
    "chase & status",
    "above & beyond",
    "brooke candy & friends",
    "god help the girl",
    "me & my monkey",
}

CREDIT_SPLIT_RE = re.compile(
    r"\s*(?:,|;|\s&\s|\s\+\s|\s/\s|\s(?:feat\.?|ft\.?|featuring|при\s+уч\.?|при\s+участии|x|×|vs\.?|with)\s)\s*",
    re.IGNORECASE,
)
FEAT_WORDS = r"(?:feat\.?|ft\.?|featuring|при\s+уч\.?|при\s+участии|w/)"
TITLE_FEAT_RE = re.compile(
    rf"\(\s*{FEAT_WORDS}\s+((?:[^()\[\]]|\[[^\]]*\])+)\)|\[\s*{FEAT_WORDS}\s+([^\[\]]+)\]", re.IGNORECASE
)
INNER_BRACKETS_RE = re.compile(r"\s*\[[^\]]*\]")
DISTINCT_WORDS_RE = re.compile(
    r"\b(?:live|demo|remix|rmx|mix|acoustic|instrumental|edit|take|session|rehearsal|reprise|cover|karaoke|"
    r"sped up|slowed|nightcore|a cappella|acapella|unplugged|orchestral|piano|radio)\b|"
    r"верси|ремикс|лайв|концерт|акустик|инструментал|демо|минус",
    re.IGNORECASE,
)
EDITION_WORDS = (
    r"remaster|remastered|deluxe|edition|anniversary|digital master|expanded|reissue|re-issue|maxicut|bonus|"
    r"version|mono|stereo|explicit|clean|special|collector|lp|vinyl|hi-?res|24[ -/]?bit|24[ -/]96|flac|mp3|web|"
    r"cd\d?|disc \d|pbthal|pressing|limited|super|legacy|restored|\d{4}"
)
EDITION_BRACKET_RE = re.compile(rf"\s*[\(\[][^\)\]]*\b(?:{EDITION_WORDS})\b[^\)\]]*[\)\]]", re.IGNORECASE)
EDITION_SUFFIX_RE = re.compile(rf"\s+[-–:]\s+[^-–:]*\b(?:{EDITION_WORDS})\b[^-–:]*$", re.IGNORECASE)
ANY_BRACKET_RE = re.compile(r"\s*[\(\[][^\)\]]*[\)\]]")
NON_WORD_RE = re.compile(r"[\W_]+", re.UNICODE)


def compact(text: str) -> str:
    return NON_WORD_RE.sub("", normalize(text))


def album_base_title(title: str) -> str:
    stripped = EDITION_SUFFIX_RE.sub("", EDITION_BRACKET_RE.sub("", title)).strip()
    return stripped or title.strip()


def album_base_key(title: str) -> str:
    return compact(album_base_title(title)) or compact(title)


def _strip_noise(match: re.Match) -> str:
    text = match.group(0)
    return text if DISTINCT_WORDS_RE.search(text) else ""


def track_title_key(title: str) -> str:
    without_feat = TITLE_FEAT_RE.sub("", title)
    stripped = EDITION_BRACKET_RE.sub(_strip_noise, without_feat)
    stripped = EDITION_SUFFIX_RE.sub(_strip_noise, stripped).strip()
    return compact(stripped) or compact(title)


def split_credit(credit: str | None) -> list[str]:
    if not credit:
        return []
    credit = credit.strip()
    if normalize(credit) in PROTECTED_NAMES:
        return [credit]
    parts = []
    for part in CREDIT_SPLIT_RE.split(credit):
        name = part.strip(" .-")
        if name and normalize(name) not in {normalize(p) for p in parts}:
            parts.append(name)
    return parts or [credit]


def title_features(title: str) -> list[str]:
    names = []
    for match in TITLE_FEAT_RE.finditer(title):
        credit = INNER_BRACKETS_RE.sub("", match.group(1) or match.group(2) or "")
        names.extend(split_credit(credit))
    return names


def name_key(name: str) -> str:
    return "n:" + (compact(name) or normalize(name))


def album_key(album_dir: str, album_title: str) -> str:
    return hashlib.sha1(f"{album_dir}\0{album_title}".encode()).hexdigest()


def track_quality(row) -> float:
    fmt = (row["format"] or "").lower()
    if fmt in LOSSLESS_FORMATS:
        return 2000 + (row["bit_depth"] or 16) * 10 + (row["sample_rate"] or 44100) / 1000
    bitrate = row["bitrate"] or 128
    if fmt in ("opus", "ogg"):
        bitrate *= 1.4
    return min(bitrate, 1500)


@dataclass
class AlbumDraft:
    key: str
    title: str
    dir: str
    credit: str
    year: int | None
    added_at: float
    tracks: list = field(default_factory=list)
    artist_keys: list[str] = field(default_factory=list)
    display_credit: str = ""
    group_key: str = ""
    quality: float = 0
    mb: dict | None = None


def _load_mb(conn) -> dict[str, dict]:
    result = {}
    for row in conn.execute("SELECT * FROM mb_cache WHERE status = 'matched'"):
        item = dict(row)
        item["credits"] = json.loads(item["credits"] or "[]")
        result[row["album_key"]] = item
    return result


def rebuild(conn) -> dict:
    started = time.time()
    tracks = conn.execute("SELECT * FROM tracks").fetchall()
    mb_matches = _load_mb(conn)

    drafts: dict[str, AlbumDraft] = {}
    for track in tracks:
        key = album_key(track["album_dir"], track["album_title"])
        draft = drafts.get(key)
        if draft is None:
            draft = AlbumDraft(
                key=key, title=track["album_title"], dir=track["album_dir"], credit=track["album_artist"],
                year=track["year"], added_at=track["added_at"],
            )
            drafts[key] = draft
        draft.tracks.append(track)
        draft.added_at = min(draft.added_at, track["added_at"])
        if draft.year is None and track["year"]:
            draft.year = track["year"]

    alias: dict[str, str] = {}
    artist_names: dict[str, Counter] = defaultdict(Counter)
    artist_mbid: dict[str, str] = {}

    for draft in drafts.values():
        credits = Counter(t["album_artist"] for t in draft.tracks)
        draft.credit = credits.most_common(1)[0][0]
        mb = mb_matches.get(draft.key)
        if not mb or not mb["credits"]:
            continue
        draft.mb = mb
        keys = []
        for credit in mb["credits"]:
            artist_key = f"mb:{credit['mbid']}"
            keys.append(artist_key)
            artist_names[artist_key][credit.get("credited_as") or credit["name"]] += 1000
            artist_names[artist_key][credit["name"]] += 1
            artist_mbid[artist_key] = credit["mbid"]
            alias[name_key(credit["name"])] = artist_key
            if credit.get("credited_as"):
                alias[name_key(credit["credited_as"])] = artist_key
        local_names = split_credit(draft.credit)
        if len(local_names) == len(keys):
            for local_name, artist_key in zip(local_names, keys):
                alias.setdefault(name_key(local_name), artist_key)
        draft.artist_keys = keys
        draft.display_credit = "".join(c["credited_as"] + c.get("joinphrase", "") for c in mb["credits"]).strip()

    def resolve(name: str) -> str:
        key = name_key(name)
        return alias.get(key, key)

    for draft in drafts.values():
        if draft.mb:
            continue
        names = split_credit(draft.credit)
        draft.artist_keys = []
        for name in names:
            artist_key = resolve(name)
            if artist_key not in draft.artist_keys:
                draft.artist_keys.append(artist_key)
            artist_names[artist_key][name] += len(draft.tracks)
        draft.display_credit = draft.credit

    track_artist_keys: dict[int, list[str]] = {}
    for track in tracks:
        names = split_credit(track["artist"]) + title_features(track["title"])
        keys = []
        for name in names:
            artist_key = resolve(name)
            if artist_key not in keys:
                keys.append(artist_key)
            artist_names[artist_key][name] += 1
        track_artist_keys[track["id"]] = keys

    parent: dict[str, str] = {}

    def find(item: str) -> str:
        parent.setdefault(item, item)
        while parent[item] != item:
            parent[item] = parent[parent[item]]
            item = parent[item]
        return item

    def union(first: str, second: str) -> None:
        root_first, root_second = find(first), find(second)
        if root_first != root_second:
            parent[max(root_first, root_second)] = min(root_first, root_second)

    for draft in drafts.values():
        draft.quality = max((track_quality(t) for t in draft.tracks), default=0)
        primary = draft.artist_keys[0] if draft.artist_keys else "n:unknown"
        base_node = f"b:{primary}:{album_base_key(draft.title)}"
        union(f"album:{draft.key}", base_node)
        if draft.mb and draft.mb.get("release_group_id"):
            union(f"album:{draft.key}", f"rg:{draft.mb['release_group_id']}")
    for draft in drafts.values():
        draft.group_key = find(f"album:{draft.key}")
        if draft.group_key.startswith("album:"):
            draft.group_key = "g:" + draft.group_key[6:]

    existing_artists = {row["key"]: row["id"] for row in conn.execute("SELECT id, key FROM artists")}
    used_artist_keys = set(artist_names)
    artist_ids: dict[str, int] = {}
    for artist_key in used_artist_keys:
        name = artist_names[artist_key].most_common(1)[0][0]
        mbid = artist_mbid.get(artist_key)
        if artist_key in existing_artists:
            artist_id = existing_artists[artist_key]
            conn.execute(
                "UPDATE artists SET name = ?, mbid = ?, search = ? WHERE id = ?",
                (name, mbid, normalize(name), artist_id),
            )
        else:
            artist_id = conn.execute(
                "INSERT INTO artists (key, name, mbid, search) VALUES (?, ?, ?, ?)",
                (artist_key, name, mbid, normalize(name)),
            ).lastrowid
        artist_ids[artist_key] = artist_id
    stale_artists = [(i,) for k, i in existing_artists.items() if k not in used_artist_keys]
    conn.executemany("DELETE FROM artists WHERE id = ?", stale_artists)

    existing_albums = {row["key"]: dict(row) for row in conn.execute("SELECT id, key, has_cover FROM albums")}
    album_ids: dict[str, int] = {}
    new_album_keys = []
    for draft in drafts.values():
        primary_id = artist_ids.get(draft.artist_keys[0]) if draft.artist_keys else None
        values = (
            draft.title, primary_id, draft.display_credit or draft.credit, draft.year, draft.dir,
            draft.group_key, draft.quality,
            draft.mb.get("release_id") if draft.mb else None,
            draft.mb.get("release_group_id") if draft.mb else None,
            normalize(draft.title, draft.display_credit or draft.credit),
        )
        if draft.key in existing_albums:
            album_id = existing_albums[draft.key]["id"]
            conn.execute(
                """UPDATE albums SET title = ?, artist_id = ?, artist_credit = ?, year = ?, dir = ?, group_key = ?,
                   quality = ?, mb_release_id = ?, mb_release_group_id = ?, search = ? WHERE id = ?""",
                (*values, album_id),
            )
        else:
            album_id = conn.execute(
                """INSERT INTO albums (title, artist_id, artist_credit, year, dir, group_key, quality, mb_release_id,
                   mb_release_group_id, search, key, added_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (*values, draft.key, draft.added_at),
            ).lastrowid
            new_album_keys.append(draft.key)
        album_ids[draft.key] = album_id

    stale_albums = [(row["id"],) for key, row in existing_albums.items() if key not in drafts]
    for (album_id,) in stale_albums:
        covers.cover_path(album_id).unlink(missing_ok=True)
    conn.executemany("DELETE FROM albums WHERE id = ?", stale_albums)

    conn.execute("DELETE FROM album_artists")
    conn.executemany(
        "INSERT OR IGNORE INTO album_artists (album_id, artist_id, position) VALUES (?, ?, ?)",
        [
            (album_ids[d.key], artist_ids[k], position)
            for d in drafts.values() for position, k in enumerate(d.artist_keys)
        ],
    )
    conn.execute("DELETE FROM track_artists")
    conn.executemany(
        "INSERT OR IGNORE INTO track_artists (track_id, artist_id) VALUES (?, ?)",
        [(track_id, artist_ids[k]) for track_id, keys in track_artist_keys.items() for k in keys],
    )
    conn.executemany(
        "UPDATE tracks SET album_id = ? WHERE id = ?",
        [(album_ids[d.key], t["id"]) for d in drafts.values() for t in d.tracks],
    )

    track_album = {t["id"]: d.key for d in drafts.values() for t in d.tracks}
    groups: dict[str, list[AlbumDraft]] = defaultdict(list)
    for draft in drafts.values():
        groups[draft.group_key].append(draft)
    primary_updates = []
    duplicate_updates = []
    duplicates = 0
    for group in groups.values():
        best = max(group, key=lambda d: (d.quality, len(d.tracks), -album_ids[d.key]))
        for draft in group:
            primary_updates.append((1 if draft is best else 0, len(group), album_ids[draft.key]))

        clusters: dict[str, list[list]] = defaultdict(list)
        ordered = sorted(
            (t for d in group for t in d.tracks),
            key=lambda t: (-track_quality(t), 0 if track_album[t["id"]] == best.key else 1, t["id"]),
        )
        for track in ordered:
            title_key = track_title_key(track["title"])
            placed = False
            for cluster in clusters[title_key]:
                head = cluster[0]
                same_album = any(track_album[t["id"]] == track_album[track["id"]] for t in cluster)
                if same_album:
                    continue
                if (
                    head["duration"] is None
                    or track["duration"] is None
                    or abs(head["duration"] - track["duration"])
                    <= max(DUPLICATE_DURATION_TOLERANCE, DUPLICATE_DURATION_RATIO * max(head["duration"], track["duration"]))
                ):
                    cluster.append(track)
                    placed = True
                    break
            if not placed:
                clusters[title_key].append([track])
        for cluster_list in clusters.values():
            for cluster in cluster_list:
                duplicate_updates.append((None, cluster[0]["id"]))
                for track in cluster[1:]:
                    duplicate_updates.append((cluster[0]["id"], track["id"]))
                    duplicates += 1
    conn.executemany("UPDATE albums SET is_primary = ?, edition_count = ? WHERE id = ?", primary_updates)
    conn.executemany("UPDATE tracks SET duplicate_of = ? WHERE id = ?", duplicate_updates)

    covers_needed = conn.execute("SELECT id, key FROM albums WHERE has_cover = 0").fetchall()
    for row in covers_needed:
        draft = drafts.get(row["key"])
        if draft is None or not draft.tracks:
            continue
        sample = Path(draft.tracks[0]["file"])
        if covers.store_cover(row["id"], Path(draft.dir), sample):
            conn.execute("UPDATE albums SET has_cover = 1 WHERE id = ?", (row["id"],))

    conn.commit()
    summary = {
        "albums": len(drafts),
        "groups": len(groups),
        "artists": len(used_artist_keys),
        "duplicates": duplicates,
        "mb_matched": sum(1 for d in drafts.values() if d.mb),
        "seconds": round(time.time() - started, 2),
    }
    log.info("library rebuilt: %s", summary)
    return summary


def library_index(conn) -> list[tuple[str, str]]:
    rows = conn.execute(
        """SELECT a.title, ar.name FROM albums a JOIN album_artists aa ON aa.album_id = a.id
           JOIN artists ar ON ar.id = aa.artist_id"""
    ).fetchall()
    return [(album_base_key(r["title"]), compact(r["name"])) for r in rows]
