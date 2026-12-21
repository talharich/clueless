"""Reading signs with Groq's vision models (SIGN_READER=groq).

Groq speaks the same OpenAI-compatible chat completions API as OpenRouter, so GroqReader uses
the same loop (ChatCompletionsReader: models in order, 429/5xx/timeouts move on, one retry on bad
JSON, other errors give 502). What differs:
- Limits. On the free tier a vision model allows about 100 requests a day and 8,000 tokens a
  minute, and one photo is about 2,300 tokens. A 429 that names "requests per day" means the day
  is used up: answer 503 and make no call until the next UTC day. A 429 for tokens per minute
  only means "not this minute": 503 now, try again on the next photo. The server spaces calls
  20 seconds apart for Groq (SIGN_MIN_INTERVAL_S), so the minute limit is rarely hit.
- Image size. Groq takes base64 images of at most 4 MB, so a photo bigger than MAX_IMAGE_BYTES
  is sent as a smaller JPEG: at most MAX_SIDE pixels on its long side, then lower quality,
  then smaller again until it fits.
"""

import io

import httpx
from PIL import Image

from .openrouter_reader import REQUEST_TIMEOUT_S, ChatCompletionsReader

GROQ_BASE_URL = "https://api.groq.com/openai/v1"
MAX_IMAGE_BYTES = 2_800_000   # raw bytes; base64 makes it about 3.7 MB, under Groq's 4 MB
MAX_SIDE = 2048


class GroqReader(ChatCompletionsReader):
    """Asks Groq's vision models, in order, to read the signs in an image. See
    ChatCompletionsReader for the abstraction function, rep invariant and thread safety; this
    class adds no state."""

    name = "groq"
    service = "Groq"
    models_setting = "GROQ_MODELS"
    daily_limit_mark = "requests per day"
    out_today_message = ("daily limit reached: Groq said so earlier today; no more calls until the next "
                         "UTC day (photos already read are still answered from the cache)")
    daily_lead = "daily limit reached"
    daily_tail = "Groq's free tier allows about 100 photos a day on a vision model"
    limited_lead = "every model in GROQ_MODELS is rate-limited right now"
    all_out_tail = "try again in a minute, or raise SIGN_MIN_INTERVAL_S"

    def _image_payload(self, image_bytes: bytes, mime_type: str) -> tuple[bytes, str]:
        """The image itself if it is at most MAX_IMAGE_BYTES, else a JPEG of it that is."""
        if len(image_bytes) <= MAX_IMAGE_BYTES:
            return image_bytes, mime_type
        img = Image.open(io.BytesIO(image_bytes)).convert("RGB")
        img.thumbnail((MAX_SIDE, MAX_SIDE))
        while True:
            for quality in (85, 70, 55):
                buf = io.BytesIO()
                img.save(buf, format="JPEG", quality=quality)
                if buf.tell() <= MAX_IMAGE_BYTES:
                    return buf.getvalue(), "image/jpeg"
            img.thumbnail((max(1, img.width * 3 // 4), max(1, img.height * 3 // 4)))


def make_groq_client(api_key: str) -> httpx.Client:
    """An httpx client for the Groq API that sends the key. Needs a non-empty key."""
    return httpx.Client(base_url=GROQ_BASE_URL, timeout=REQUEST_TIMEOUT_S,
                        headers={"Authorization": f"Bearer {api_key}"})
