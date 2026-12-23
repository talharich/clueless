"""Reading signs with Google Gemini (SIGN_READER=gemini, the default). Needs a Gemini key with API access.

Limits: each call may take GEMINI_TIMEOUT_S and is tried at most GEMINI_ATTEMPTS times. Without
them the SDK kept retrying a 503 ("high demand") with backoff, and a request hung for minutes.
A busy (503) or rate-limited (429) Gemini is answered 503, try later; any other failure 502.
"""

import logging

from .rate_limiter import RateLimiter
from .sign_reader import (PROMPT, RESPONSE_SCHEMA, BadModelReply, FreeLimitReached, SignsReply, UnusableReply,
                          parse_reply)

GEMINI_TIMEOUT_S = 60    # one call; a reading normally takes under 10 s
GEMINI_ATTEMPTS = 2      # the first try and one retry for a passing blip
_TRY_LATER = (429, 503)  # rate-limited or busy: the next photo may get through

log = logging.getLogger(__name__)


def make_gemini_client(api_key: str):
    """A google-genai client with a time limit of GEMINI_TIMEOUT_S per call and at most
    GEMINI_ATTEMPTS tries. Makes no network call."""
    from google import genai
    from google.genai import types

    return genai.Client(api_key=api_key, http_options=types.HttpOptions(
        timeout=GEMINI_TIMEOUT_S * 1000, retry_options=types.HttpRetryOptions(attempts=GEMINI_ATTEMPTS)))


class GeminiReader:
    """Calls Gemini through a google-genai client (or a fake with the same shape).

    Holds no mutable state of its own; the client and the limiter are safe to share between
    request threads.
    """

    name = "gemini"

    def __init__(self, client, model: str, limiter: RateLimiter):
        """Needs a google-genai Client (or fake), a model id, and the shared limiter."""
        self._client = client
        self._model = model
        self._limiter = limiter

    def read(self, image_bytes: bytes, mime_type: str) -> SignsReply:
        """Reads the signs in one image; see SignReader.read. A reply that isn't valid JSON is
        retried once (Gemini has a single model). A busy or rate-limited Gemini raises
        FreeLimitReached, any other failed call BadModelReply, both at once without a retry here."""
        for attempt in (1, 2):
            try:
                return parse_reply(self._ask(image_bytes, mime_type))
            except UnusableReply:
                log.warning("Gemini reply was not valid JSON in the expected shape (attempt %d of 2)", attempt)
        raise BadModelReply("Gemini did not return valid JSON after a retry")

    def _ask(self, image_bytes: bytes, mime_type: str) -> str:
        from google.genai import types  # imported here so tests with a fake client stay light

        self._limiter.acquire()
        try:
            response = self._client.models.generate_content(
                model=self._model,
                contents=[types.Part.from_bytes(data=image_bytes, mime_type=mime_type), PROMPT],
                config=types.GenerateContentConfig(response_mime_type="application/json",
                                                   response_json_schema=RESPONSE_SCHEMA, temperature=0.0),
            )
        except Exception as e:  # the SDK raises several types (API errors, network errors)
            # The message comes from Google and holds no image data; it is cut short in case it is long.
            reason = str(e)[:300]
            log.warning("Gemini call failed: %s", reason)
            if getattr(e, "code", None) in _TRY_LATER:
                raise FreeLimitReached(f"Gemini is busy or rate-limited right now: {reason}") from None
            raise BadModelReply(f"Gemini call failed: {reason}") from None
        return response.text or ""
