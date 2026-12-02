from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="PONOS_", env_file=".env")

    music_dir: Path = Path("/mnt/data/music")
    data_dir: Path = Path(__file__).resolve().parent.parent / "data"
    frontend_dir: Path = Path(__file__).resolve().parent.parent.parent / "frontend" / "dist"
    scan_on_startup: bool = True
    musicbrainz_enabled: bool = True
    serve_frontend: bool = True
    downloads_dir: Path = Path("/mnt/data/downloads")

    qbit_url: str = "http://127.0.0.1:8766"
    qbit_username: str = "ponos"
    qbit_password: str = ""

    slskd_url: str = "http://127.0.0.1:5030"
    slskd_api_key: str = ""

    @property
    def db_path(self) -> Path:
        return self.data_dir / "ponos.db"

    @property
    def torrents_dir(self) -> Path:
        return self.downloads_dir / "torrents"

    @property
    def soulseek_dir(self) -> Path:
        return self.downloads_dir / "soulseek"

    @property
    def segments_dir(self) -> Path:
        return self.data_dir / "cache" / "segments"

    @property
    def covers_dir(self) -> Path:
        return self.data_dir / "covers"


settings = Settings()
