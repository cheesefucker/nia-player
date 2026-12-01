import threading

import httpx

from ..config import settings

COMPLETED_STATES = {"uploading", "stalledUP", "pausedUP", "stoppedUP", "queuedUP", "forcedUP", "checkingUP"}
ERROR_STATES = {"error", "missingFiles"}
CATEGORY = "ponos"


class QbitError(RuntimeError):
    pass


class QbitClient:
    def __init__(self) -> None:
        self._client = httpx.Client(base_url=settings.qbit_url, timeout=15)
        self._lock = threading.Lock()
        self._logged_in = False

    def _login(self) -> None:
        response = self._client.post(
            "/api/v2/auth/login",
            data={"username": settings.qbit_username, "password": settings.qbit_password},
            headers={"Referer": settings.qbit_url},
        )
        success = response.status_code == 204 or (response.status_code == 200 and response.text.strip() == "Ok.")
        if not success:
            raise QbitError(f"qBittorrent login failed: {response.status_code} {response.text.strip()}")
        self._logged_in = True

    def _request(self, method: str, path: str, **kwargs) -> httpx.Response:
        with self._lock:
            try:
                if not self._logged_in:
                    self._login()
                response = self._client.request(method, path, **kwargs)
                if response.status_code == 403:
                    self._login()
                    response = self._client.request(method, path, **kwargs)
            except httpx.HTTPError as exc:
                self._logged_in = False
                raise QbitError(f"qBittorrent unavailable: {exc}") from exc
        if response.status_code >= 400:
            raise QbitError(f"qBittorrent {path}: {response.status_code} {response.text.strip()}")
        return response

    def ensure_category(self) -> None:
        categories = self._request("GET", "/api/v2/torrents/categories").json()
        if CATEGORY not in categories:
            self._request(
                "POST",
                "/api/v2/torrents/createCategory",
                data={"category": CATEGORY, "savePath": str(settings.torrents_dir)},
            )

    def add_magnet(self, magnet: str) -> None:
        self.ensure_category()
        self._request(
            "POST",
            "/api/v2/torrents/add",
            data={"urls": magnet, "category": CATEGORY, "savepath": str(settings.torrents_dir)},
        )

    def add_file(self, filename: str, data: bytes) -> None:
        self.ensure_category()
        self._request(
            "POST",
            "/api/v2/torrents/add",
            data={"category": CATEGORY, "savepath": str(settings.torrents_dir)},
            files={"torrents": (filename, data, "application/x-bittorrent")},
        )

    def torrents(self) -> list[dict]:
        return self._request("GET", "/api/v2/torrents/info", params={"category": CATEGORY}).json()

    def delete(self, info_hash: str, delete_files: bool) -> None:
        self._request(
            "POST",
            "/api/v2/torrents/delete",
            data={"hashes": info_hash, "deleteFiles": "true" if delete_files else "false"},
        )

    def version(self) -> str:
        return self._request("GET", "/api/v2/app/version").text


qbit = QbitClient()
