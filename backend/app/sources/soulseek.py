import logging
import re
import time
import uuid
from collections import defaultdict
from pathlib import Path

import httpx
import yaml

from .. import downloads
from ..config import settings
from ..db import session as db_session
from ..library_build import album_base_key, compact, library_index
from ..library_import import import_into_library

log = logging.getLogger("ponos.soulseek")

SOURCE = "soulseek"
AUDIO_EXTS = {"flac", "mp3", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "alac", "aiff"}
EXTRA_EXTS = {"jpg", "jpeg", "png", "webp", "cue", "log"}
LOSSLESS_EXTS = {"flac", "wav", "wv", "ape", "alac", "aiff"}
FAILED_STATES = ("Errored", "Rejected", "TimedOut", "Cancelled", "Aborted")
MAX_EXTRA_FILE_SIZE = 30 * 1024 * 1024

service_error: str | None = None


class SoulseekError(RuntimeError):
    pass


class SlskdClient:
    def __init__(self) -> None:
        self._client = httpx.Client(
            base_url=settings.slskd_url,
            timeout=30,
            headers={"X-API-Key": settings.slskd_api_key},
        )

    def request(self, method: str, path: str, **kwargs) -> httpx.Response:
        try:
            response = self._client.request(method, f"/api/v0{path}", **kwargs)
        except httpx.HTTPError as exc:
            raise SoulseekError(f"slskd недоступен: {exc}") from exc
        if response.status_code == 409 and "logged in" in response.text:
            raise SoulseekError("Soulseek не подключён — подключи его в Настройках")
        if response.status_code >= 400:
            raise SoulseekError(f"slskd {path}: {response.status_code} {response.text[:200]}")
        return response


client = SlskdClient()


def _extension(filename: str) -> str:
    return filename.rsplit(".", 1)[-1].lower() if "." in filename else ""


def _split(remote_path: str) -> tuple[str, str]:
    directory, _, name = remote_path.rpartition("\\")
    return directory, name


def _config_path() -> Path:
    return settings.data_dir / "slskd" / "slskd.yml"


def _read_config() -> dict:
    path = _config_path()
    if not path.exists():
        raise SoulseekError(f"не найден конфиг slskd: {path}")
    return yaml.safe_load(path.read_text()) or {}


def _write_config(config: dict) -> None:
    path = _config_path()
    temporary = path.with_suffix(".tmp")
    temporary.write_text(yaml.safe_dump(config, sort_keys=False, allow_unicode=True))
    temporary.chmod(0o600)
    temporary.replace(path)


def configured_username() -> str | None:
    try:
        return (_read_config().get("soulseek") or {}).get("username") or None
    except (SoulseekError, yaml.YAMLError, OSError):
        return None


def server_status() -> dict:
    data = client.request("GET", "/application").json().get("server", {})
    return {
        "ok": True,
        "connected": bool(data.get("isConnected")),
        "logged_in": bool(data.get("isLoggedIn")),
        "connecting": bool(data.get("isConnecting") or data.get("isLoggingIn")),
        "state": data.get("state"),
        "username": configured_username(),
    }


def _wait_for_option(username: str | None, timeout: float = 15) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        options = client.request("GET", "/options").json()
        if (options.get("soulseek") or {}).get("username") == username:
            return
        time.sleep(0.5)
    raise SoulseekError("slskd не подхватил новые настройки")


def _disconnect() -> None:
    try:
        client.request("DELETE", "/server", json="ponos: switching account")
    except SoulseekError:
        pass


def connect(username: str, password: str) -> dict:
    username = username.strip()
    if not username or not password:
        raise ValueError("нужны ник и пароль")
    if len(username) > 30:
        raise ValueError("ник слишком длинный (максимум 30 символов)")
    config = _read_config()
    config.setdefault("soulseek", {})
    config["soulseek"]["username"] = username
    config["soulseek"]["password"] = password
    _write_config(config)
    _wait_for_option(username)

    if server_status()["connected"]:
        _disconnect()
        time.sleep(1)
    try:
        client.request("PUT", "/server")
    except SoulseekError as exc:
        return {**server_status(), "error": str(exc)}

    deadline = time.time() + 20
    status = server_status()
    while time.time() < deadline:
        status = server_status()
        if status["logged_in"]:
            return status
        if not status["connecting"] and not status["connected"] and time.time() > deadline - 15:
            break
        time.sleep(1)
    reason = "не удалось войти: неверный пароль для этого ника или сервер Soulseek недоступен"
    return {**status, "error": reason}


def disconnect() -> dict:
    _disconnect()
    config = _read_config()
    soulseek_config = config.get("soulseek") or {}
    soulseek_config.pop("username", None)
    soulseek_config.pop("password", None)
    config["soulseek"] = soulseek_config
    _write_config(config)
    try:
        _wait_for_option(None, timeout=5)
    except SoulseekError:
        pass
    return server_status()


def start_search(query: str) -> str:
    search_id = str(uuid.uuid4())
    client.request(
        "POST",
        "/searches",
        json={
            "id": search_id,
            "searchText": query,
            "searchTimeout": 15000,
            "filterResponses": True,
            "minimumResponseFileCount": 1,
            "responseLimit": 200,
            "fileLimit": 20000,
        },
    )
    return search_id


def _score(candidate: dict) -> float:
    score = 0.0
    if candidate["format"] in LOSSLESS_EXTS:
        score += 1000
    elif candidate["format"] == "mp3" and (candidate["bitrate"] or 0) >= 300:
        score += 600
    elif candidate["format"] == "mp3":
        score += 300
    if candidate["free_slot"]:
        score += 400
    score -= min(candidate["queue_length"], 50) * 5
    score += min(candidate["upload_speed"] / 1024 / 1024, 10) * 30
    score += min(candidate["track_count"], 30) * 3
    return score


def _in_library(candidate: dict, index: list[tuple[str, str]]) -> bool:
    title_part = re.split(r"\s+-\s+", candidate["name"])[-1]
    title_part = re.sub(r"^\s*[\(\[]?\d{4}[\)\]]?\s*[-.]?\s*", "", title_part)
    base = album_base_key(title_part)
    path = compact(candidate["directory"])
    return any(base == album_key and artist and artist in path for album_key, artist in index)


def search_results(search_id: str) -> dict:
    state = client.request("GET", f"/searches/{search_id}").json()
    responses = client.request("GET", f"/searches/{search_id}/responses").json()

    candidates = []
    for response in responses:
        by_dir: dict[str, list[dict]] = defaultdict(list)
        for file in response.get("files", []):
            directory, _ = _split(file["filename"])
            by_dir[directory].append(file)
        for directory, files in by_dir.items():
            audio = [f for f in files if _extension(f["filename"]) in AUDIO_EXTS]
            if not audio:
                continue
            formats = defaultdict(int)
            for f in audio:
                formats[_extension(f["filename"])] += 1
            main_format = max(formats, key=formats.get)
            bitrates = [f.get("bitRate") for f in audio if f.get("bitRate")]
            sample = next((f for f in audio if f.get("sampleRate")), {})
            parts = [p for p in directory.split("\\") if p]
            candidates.append({
                "username": response["username"],
                "directory": directory,
                "name": parts[-1] if parts else directory,
                "parent": parts[-2] if len(parts) > 1 else "",
                "track_count": len(audio),
                "size": sum(f.get("size", 0) for f in audio),
                "duration": sum(f.get("length") or 0 for f in audio),
                "format": main_format,
                "bitrate": round(sum(bitrates) / len(bitrates)) if bitrates else None,
                "bit_depth": sample.get("bitDepth"),
                "sample_rate": sample.get("sampleRate"),
                "free_slot": bool(response.get("hasFreeUploadSlot")),
                "upload_speed": response.get("uploadSpeed") or 0,
                "queue_length": response.get("queueLength") or 0,
                "tracks": [_split(f["filename"])[1] for f in sorted(audio, key=lambda f: f["filename"])][:40],
            })

    with db_session() as conn:
        index = library_index(conn)
    for candidate in candidates:
        candidate["score"] = _score(candidate)
        candidate["in_library"] = _in_library(candidate, index)
    candidates.sort(key=lambda c: c["score"], reverse=True)
    return {
        "id": search_id,
        "complete": bool(state.get("isComplete")),
        "response_count": state.get("responseCount", len(responses)),
        "results": candidates[:80],
    }


def _directory_files(username: str, directory: str) -> list[dict]:
    listing = client.request("POST", f"/users/{username}/directory", json={"directory": directory}).json()
    files = []
    for entry in listing:
        base = entry.get("name") or directory
        for file in entry.get("files", []):
            name = file["filename"]
            full = name if "\\" in name else f"{base}\\{name}"
            files.append({"filename": full, "size": file.get("size", 0)})
    return files


def download(username: str, directory: str, title: str | None) -> dict:
    try:
        files = _directory_files(username, directory)
    except SoulseekError as exc:
        raise SoulseekError(f"не удалось открыть папку у {username}: {exc}") from exc
    wanted = [
        f for f in files
        if _extension(f["filename"]) in AUDIO_EXTS
        or (_extension(f["filename"]) in EXTRA_EXTS and f["size"] <= MAX_EXTRA_FILE_SIZE)
    ]
    if not any(_extension(f["filename"]) in AUDIO_EXTS for f in wanted):
        raise SoulseekError("в папке нет аудиофайлов")
    client.request("POST", f"/transfers/downloads/{username}", json=wanted)
    name = title or [p for p in directory.split("\\") if p][-1]
    return downloads.create(
        SOURCE,
        f"{username}|{directory}",
        name,
        {"username": username, "directory": directory, "files": [f["filename"] for f in wanted]},
    )


def remove(meta: dict) -> None:
    transfers = client.request("GET", f"/transfers/downloads/{meta['username']}").json()
    wanted = set(meta.get("files", []))
    for directory in transfers.get("directories", []):
        for transfer in directory.get("files", []):
            if transfer["filename"] in wanted:
                try:
                    client.request("DELETE", f"/transfers/downloads/{meta['username']}/{transfer['id']}", params={"remove": "true"})
                except SoulseekError:
                    pass


def _local_dir(directory: str, files: list[str]) -> Path | None:
    name = [p for p in directory.split("\\") if p][-1]
    candidate = settings.soulseek_dir / name
    if candidate.is_dir():
        return candidate
    first = _split(files[0])[1] if files else None
    if first:
        for path in settings.soulseek_dir.rglob(first):
            return path.parent
    return None


def sync() -> None:
    global service_error
    items = downloads.active(SOURCE)
    if not items:
        return
    try:
        users = client.request("GET", "/transfers/downloads").json()
        service_error = None
    except SoulseekError as exc:
        service_error = str(exc)
        return

    transfers: dict[tuple[str, str], dict] = {}
    for user in users:
        for directory in user.get("directories", []):
            for transfer in directory.get("files", []):
                transfers[(user["username"], transfer["filename"])] = transfer

    for item in items:
        meta = item["meta"]
        files = meta.get("files", [])
        matched = [transfers.get((meta["username"], f)) for f in files]
        known = [t for t in matched if t]
        if not known:
            if time.time() - item["created_at"] > 120:
                downloads.mark_error(item["id"], "загрузки пропали из slskd")
            continue

        total = sum(t.get("size", 0) for t in known) or 1
        transferred = sum(t.get("bytesTransferred", 0) for t in known)
        succeeded = [t for t in known if "Succeeded" in t.get("state", "")]
        failed = [t for t in known if any(s in t.get("state", "") for s in FAILED_STATES)]
        finished = len(succeeded) + len(failed) == len(files) and len(known) == len(files)
        in_progress = [t for t in known if "InProgress" in t.get("state", "")]
        speed = int(sum(t.get("averageSpeed") or 0 for t in in_progress))
        remaining = total - transferred

        if not finished:
            downloads.update(
                item["id"],
                status="downloading" if in_progress or transferred else "queued",
                progress=transferred / total,
                size=total,
                speed=speed,
                eta=int(remaining / speed) if speed else None,
            )
            continue

        audio_ok = [t for t in succeeded if _extension(t["filename"]) in AUDIO_EXTS]
        audio_failed = [t for t in failed if _extension(t["filename"]) in AUDIO_EXTS]
        if not audio_ok or audio_failed:
            downloads.mark_error(
                item["id"],
                f"не скачалось {len(audio_failed)} из {len(audio_failed) + len(audio_ok)} треков (пользователь отклонил или отвалился)",
            )
            continue

        downloads.update(item["id"], status="importing", progress=1.0, speed=0, eta=None)
        local = _local_dir(meta["directory"], files)
        if local is None:
            downloads.mark_error(item["id"], "не нашёл скачанную папку на диске")
            continue
        try:
            destination = import_into_library(local, item["title"], move=True)
        except Exception as exc:
            downloads.mark_error(item["id"], f"импорт не удался: {exc}")
            continue
        downloads.update(item["id"], status="done", library_dir=str(destination), finished_at=time.time())
        downloads.request_scan()


downloads.register_syncer(sync)
