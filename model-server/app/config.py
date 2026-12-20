"""Settings, read from model-server/.env and the environment."""

import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
DEFAULT_CLIP_MODEL = "openai/clip-vit-base-patch32"
DEFAULT_PORT = 8765


@dataclass(frozen=True)
class Settings:
    gemini_api_key: str
    gemini_model: str
    clip_model: str
    port: int


def load_settings() -> Settings:
    """Reads .env next to this package (if present), then the environment. Empty values mean "use the default"."""
    load_dotenv(Path(__file__).resolve().parent.parent / ".env")
    return Settings(
        gemini_api_key=os.getenv("GEMINI_API_KEY", "").strip(),
        gemini_model=os.getenv("GEMINI_MODEL", "").strip() or DEFAULT_GEMINI_MODEL,
        clip_model=os.getenv("CLIP_MODEL", "").strip() or DEFAULT_CLIP_MODEL,
        port=int(os.getenv("PORT", "").strip() or DEFAULT_PORT),
    )
