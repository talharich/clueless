"""Reading signs with Google Gemini (SIGN_READER=gemini). Needs a Gemini key with API access."""

import logging

from .rate_limiter import RateLimiter
from .sign_reader import PROMPT, RESPONSE_SCHEMA, BadModelReply, SignsReply, UnusableReply, parse_reply

log = logging.getLogger(__name__)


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
        retried once (Gemini has a single model). A refused call raises BadModelReply at once,
        without a retry, since a refusal won't change a moment later."""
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
            raise BadModelReply(f"Gemini call failed: {reason}") from None
        return response.text or ""
