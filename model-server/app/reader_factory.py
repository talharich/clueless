"""Builds the sign reader that SIGN_READER asks for."""

from .config import Settings
from .rate_limiter import RateLimiter
from .sign_reader import SignReader


def build_sign_reader(settings: Settings, limiter: RateLimiter) -> tuple[SignReader | None, str]:
    """Returns (reader, description). The reader is None when its key or model list is missing;
    the description then says what to set, and /read-signs answers 503 with it.
    Makes no network call. Never raises for missing settings.
    """
    if settings.sign_reader == "gemini":
        if not settings.gemini_api_key:
            return None, "GEMINI_API_KEY is not set (SIGN_READER=gemini)"
        from google import genai  # only needed when Gemini is chosen
        from .gemini_reader import GeminiReader
        reader = GeminiReader(genai.Client(api_key=settings.gemini_api_key), settings.gemini_model, limiter)
        return reader, f"gemini, model {settings.gemini_model}"
    if settings.sign_reader == "groq":
        if not settings.groq_api_key:
            return None, "GROQ_API_KEY is not set (SIGN_READER=groq)"
        from .groq_reader import GroqReader, make_groq_client
        reader = GroqReader(make_groq_client(settings.groq_api_key), settings.groq_models, limiter)
        return reader, "groq, models " + ", ".join(settings.groq_models)
    if not settings.openrouter_api_key:
        return None, "OPENROUTER_API_KEY is not set (SIGN_READER=openrouter)"
    if not settings.openrouter_models:
        return None, ("OPENROUTER_MODELS is empty: list free vision models, see "
                      "tools/list_free_vision_models.py")
    from .openrouter_reader import OpenRouterReader, make_http_client
    reader = OpenRouterReader(make_http_client(settings.openrouter_api_key), settings.openrouter_models, limiter)
    return reader, "openrouter, models " + ", ".join(settings.openrouter_models)
