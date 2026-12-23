"""Settings, read from model-server/.env and the environment."""

import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

SIGN_READERS = ("gemini", "openrouter", "groq")
DEFAULT_SIGN_READER = "gemini"
DEFAULT_GEMINI_MODEL = "gemini-3.1-flash-lite"
DEFAULT_GROQ_MODELS = ("qwen/qwen3.8-27b",)
# seconds between sign-reading calls: Groq's free tier allows 7,000 input tokens a minute and a
# photo is about 2,360, so fewer than 3 a minute; the others allow 20 requests a minute
DEFAULT_MIN_INTERVAL_S = {"groq": 25.0}
OTHER_MIN_INTERVAL_S = 3.0
DEFAULT_CLIP_MODEL = "openai/clip-vit-base-patch32"
DEFAULT_PORT = 8765

_SERVER_DIR = Path(__file__).resolve().parent.parent
DEFAULT_ENV_FILE = _SERVER_DIR / ".env"
# data/ at the repo root, which git ignores
DEFAULT_SIGN_CACHE_DIR = _SERVER_DIR.parent / "data" / "cache" / "signs"
# StreetCLIP, downloaded by hand (see README); data/ is ignored by git
DEFAULT_PROVINCE_MODEL = _SERVER_DIR.parent / "data" / "models" / "hf" / "StreetCLIP"
# written by tools/train_province_probe.py
DEFAULT_PROVINCE_PROBE_FILE = _SERVER_DIR.parent / "data" / "models" / "province-probe.json"


@dataclass(frozen=True)
class Settings:
    """All server settings. Immutable; openrouter_models is a tuple."""

    sign_reader: str
    openrouter_api_key: str
    openrouter_models: tuple[str, ...]
    gemini_api_key: str
    gemini_model: str
    groq_api_key: str
    groq_models: tuple[str, ...]
    sign_min_interval_s: float
    sign_cache_dir: Path
    province_model: Path
    province_probe_file: Path
    clip_model: str
    port: int


def load_settings(env_file: Path | None = DEFAULT_ENV_FILE) -> Settings:
    """Reads env_file (if it exists; values already in the environment win), then the environment.
    Empty values mean "use the default".

    Raises ValueError if SIGN_READER is not one of gemini, openrouter or groq, if OPENROUTER_MODELS
    names a model that is not free (its id must end in ":free"), or if SIGN_MIN_INTERVAL_S is not
    a number of seconds, 0 or more.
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
    groq_models = tuple(m.strip() for m in _get("GROQ_MODELS").split(",") if m.strip()) or DEFAULT_GROQ_MODELS
    interval_text = _get("SIGN_MIN_INTERVAL_S")
    try:
        interval = float(interval_text) if interval_text else DEFAULT_MIN_INTERVAL_S.get(reader, OTHER_MIN_INTERVAL_S)
    except ValueError:
        raise ValueError(f"SIGN_MIN_INTERVAL_S must be a number of seconds, not {interval_text!r}") from None
    if interval < 0:
        raise ValueError(f"SIGN_MIN_INTERVAL_S must be 0 or more, not {interval_text}")
    cache_dir = _get("SIGN_CACHE_DIR")
    return Settings(
        sign_reader=reader,
        openrouter_api_key=_get("OPENROUTER_API_KEY"),
        openrouter_models=models,
        gemini_api_key=_get("GEMINI_API_KEY"),
        gemini_model=_get("GEMINI_MODEL") or DEFAULT_GEMINI_MODEL,
        groq_api_key=_get("GROQ_API_KEY"),
        groq_models=groq_models,
        sign_min_interval_s=interval,
        sign_cache_dir=Path(cache_dir) if cache_dir else DEFAULT_SIGN_CACHE_DIR,
        province_model=Path(_get("PROVINCE_MODEL") or DEFAULT_PROVINCE_MODEL),
        province_probe_file=Path(_get("PROVINCE_PROBE_FILE") or DEFAULT_PROVINCE_PROBE_FILE),
        clip_model=_get("CLIP_MODEL") or DEFAULT_CLIP_MODEL,
        port=int(_get("PORT") or DEFAULT_PORT),
    )


def _get(name: str) -> str:
    return os.getenv(name, "").strip()
