import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from . import downloads, scanner
from .api import downloads as downloads_api
from .api import library, radio, stream, sync
from .sources import soulseek, torrents, youtube  # noqa: F401
from .config import settings
from .db import init_db

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")


@asynccontextmanager
async def lifespan(app: FastAPI):
    init_db()
    if settings.scan_on_startup:
        scanner.scan_in_background()
    settings.torrents_dir.mkdir(parents=True, exist_ok=True)
    youtube.recover_interrupted()
    downloads.start()
    yield


app = FastAPI(title="ponos-music", lifespan=lifespan)
app.include_router(library.router)
app.include_router(stream.router)
app.include_router(downloads_api.router)
app.include_router(radio.router)
app.include_router(sync.router)


@app.get("/api/health")
def health() -> dict:
    return {"ok": True, "music_dir": str(settings.music_dir)}


if settings.serve_frontend and settings.frontend_dir.exists():
    app.mount("/assets", StaticFiles(directory=settings.frontend_dir / "assets"), name="assets")

    @app.get("/{path:path}", include_in_schema=False)
    def spa(path: str) -> FileResponse:
        candidate = (settings.frontend_dir / path).resolve()
        if path and candidate.is_file() and settings.frontend_dir.resolve() in candidate.parents:
            return FileResponse(candidate)
        return FileResponse(settings.frontend_dir / "index.html")
