"""Settings, read from model-server/.env and the environment."""

import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

SIGN_READERS = ("openrouter", "gemini")
DEFAULT_SIGN_READER = "openrouter"
DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
DEFAULT_CLIP_MODEL = "openai/clip-vit-base-patch32"
DEFAULT_PORT = 8765

_SERVER_DIR = Path(__file__).resolve().parent.parent
DEFAULT_ENV_FILE = _SERVER_DIR / ".env"
# data/ at the repo root, which git ignores
DEFAULT_SIGN_CACHE_DIR = _SERVER_DIR.parent / "data" / "cache" / "signs"


@dataclass(frozen=True)
class Settings:
    """All server settings. Immutable; openrouter_models is a tuple."""

    sign_reader: str
    openrouter_api_key: str
    openrouter_models: tuple[str, ...]
    gemini_api_key: str
    gemini_model: str
    sign_cache_dir: Path
    clip_model: str
    port: int


def load_settings(env_file: Path | None = DEFAULT_ENV_FILE) -> Settings:
    """Reads env_file (if it exists; values already in the environment win), then the environment.
    Empty values mean "use the default".

    Raises ValueError if SIGN_READER is not one of openrouter or gemini, or if OPENROUTER_MODELS
    names a model that is not free (its id must end in ":free").
    """
    if env_file is not None:
        load_dotenv(env_file)
    reader = _get("SIGN_READER").lower() or DEFAULT_SIGN_READER
    if reader not in SIGN_READERS:
        raise ValueError(f"SIGN_READER must be one of {', '.join(SIGN_READERS)}, not {reader!r}")
    models = tuple(m.strip() for m in _get("OPENROUTER_MODELS").split(",") if m.strip())
    paid = [m for m in models if not m.endswith(":free")]
    if paid:
        raise ValueError(f"OPENROUTER_MODELS may only list free models (ids ending in ':free'): {', '.join(paid)}")
    cache_dir = _get("SIGN_CACHE_DIR")
    return Settings(
        sign_reader=reader,
        openrouter_api_key=_get("OPENROUTER_API_KEY"),
        openrouter_models=models,
        gemini_api_key=_get("GEMINI_API_KEY"),
        gemini_model=_get("GEMINI_MODEL") or DEFAULT_GEMINI_MODEL,
        sign_cache_dir=Path(cache_dir) if cache_dir else DEFAULT_SIGN_CACHE_DIR,
        clip_model=_get("CLIP_MODEL") or DEFAULT_CLIP_MODEL,
        port=int(_get("PORT") or DEFAULT_PORT),
    )


def _get(name: str) -> str:
    return os.getenv(name, "").strip()
