"""Reading signs with OpenRouter's free vision models (SIGN_READER=openrouter, the default).

Uses the OpenAI-compatible chat completions API with the image as a base64 data URL. The models
in OPENROUTER_MODELS are tried in order:
- 429, 5xx, a timeout or connection error, 404 (model gone) or 408: move to the next model.
  A model that answered 429 is never asked again in the same read.
- A 429 saying the account's daily free limit is used up ("free-models-per-day"): stop at once,
  since every free model shares that limit, and answer 503 without calling again until the
  next UTC day.
- A reply that isn't valid JSON: retried once, on the next model, never the same one. A second
  bad reply gives 502.
- Any other error (401 bad key, 402, 403, 400): 502 with OpenRouter's reason, no retry.
- Every model out: 503.
Every attempt goes through the shared RateLimiter, so attempts start at least 3 seconds apart.

The loop lives in ChatCompletionsReader, which GroqReader (groq_reader.py) also uses: both
services speak the same API and differ only in their limits and how they word them.
"""

import base64
import datetime
import json
import logging
import threading
import time
from collections.abc import Callable, Sequence

import httpx

from .rate_limiter import RateLimiter, utc_today
from .sign_reader import PROMPT, BadModelReply, FreeLimitReached, SignsReply, UnusableReply, parse_reply

log = logging.getLogger(__name__)

OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"
REQUEST_TIMEOUT_S = 120.0

# Not every free model supports response_format, so the shape is spelled out in the prompt
# instead and the reply is checked in code. The ethics prompt itself is the same as Gemini's.
FORMAT_NOTE = (
    "\n\nReply with one JSON object and nothing else, in exactly this shape:\n"
    + json.dumps({"signs": [{"text_original": "...", "text_latin": "...", "script": "..."}],
                  "phone_codes": ["..."], "landmarks": ["..."], "plate_cities": ["..."]})
)

_DAILY_LIMIT_MARK = "free-models-per-day"
_MOVE_ON = {404, 408, 429}
_NO_ANSWER = 0  # status used when the request never got an HTTP answer (timeout, connection error)


class ChatCompletionsReader:
    """Asks vision models behind an OpenAI-compatible chat completions API, in order, to read the
    signs in an image. Subclasses name the service and word its limit messages; the order of
    models, the fallbacks and the single bad-JSON retry are the same for every service (see the
    module notes).

    Abstraction function: a reader over the model list _models, which knows the service's daily
    limit was used up on UTC day _out_on (None if not known to be used up).
    Rep invariant: _models is a non-empty tuple of non-empty strings.

    Thread safety: request threads share one reader. The only mutable field, _out_on, is read
    and written while holding _lock. The httpx client and the limiter are safe to share.
    """

    name = "chat"
    service = "the service"
    models_setting = "the model list"
    daily_limit_mark = ""          # text in a 429 that means the whole day's limit is used up
    out_today_message = "daily limit reached earlier today; try again tomorrow (UTC)"
    daily_lead = "daily limit reached"
    daily_tail = "it resets at midnight UTC"
    limited_lead = "every model is rate-limited or unavailable"
    all_out_tail = "try again later"
    max_output_tokens: int | None = None  # sent as max_tokens when set; None leaves the service's default

    def _short_wait(self, message: str) -> float | None:
        """Seconds to wait before asking the same model once more after a 429 that is not the daily
        limit, or None to move on to the next model straight away. Subclasses may override."""
        return None

    def _image_payload(self, image_bytes: bytes, mime_type: str) -> tuple[bytes, str]:
        """The image as it is sent; subclasses may shrink it. Returns (bytes, MIME type)."""
        return image_bytes, mime_type

    def __init__(self, http: httpx.Client, models: Sequence[str], limiter: RateLimiter,
                 today: Callable[[], datetime.date] = utc_today, sleep: Callable[[float], None] = time.sleep):
        """Needs an httpx client whose base URL is the service's API and that sends the key,
        a non-empty list of model ids (copied), and the shared limiter. Raises ValueError if the
        model list is empty."""
        self._models = tuple(m for m in models)
        if not self._models or not all(self._models):
            raise ValueError(f"{type(self).__name__} needs at least one model")
        self._http = http
        self._limiter = limiter
        self._today = today
        self._sleep = sleep
        self._lock = threading.Lock()
        self._out_on: datetime.date | None = None
        self._check_rep()

    @property
    def models(self) -> tuple[str, ...]:
        """The models tried, in order (an immutable tuple)."""
        return self._models

    def read(self, image_bytes: bytes, mime_type: str) -> SignsReply:
        """Reads the signs in one image; see SignReader.read and the module notes for which
        failures move on, give 502 (BadModelReply) or give 503 (FreeLimitReached)."""
        self._check_rep()
        if self._out_today():
            raise FreeLimitReached(self.out_today_message)
        image_bytes, mime_type = self._image_payload(image_bytes, mime_type)
        data_url = f"data:{mime_type};base64,{base64.b64encode(image_bytes).decode('ascii')}"
        failures: list[str] = []
        any_out = False
        any_limited = False
        bad_json_seen = False
        for model in self._models:
            waited = False
            while True:
                self._limiter.acquire()
                status, message, content = self._ask(model, data_url)
                daily = bool(self.daily_limit_mark) and self.daily_limit_mark in message
                wait = self._short_wait(message) if status == 429 and not daily and not waited else None
                if wait is None:
                    break
                log.info("%s model %s is limited for %.1f s; waiting once", self.service, model, wait)
                waited = True
                self._sleep(wait)
            if status == 200:
                try:
                    parsed = parse_reply(content)
                except UnusableReply:
                    log.warning("%s model %s gave a reply that was not valid JSON", self.service, model)
                    if bad_json_seen:
                        raise BadModelReply("no valid JSON after a retry on the next model ("
                                            + "; ".join(failures + [f"{model}: bad JSON"]) + ")") from None
                    bad_json_seen = True
                    failures.append(f"{model}: bad JSON")
                    continue
                log.info("signs read by %s model %s", self.service, model)
                self._check_rep()
                return parsed
            if status == 429 and self.daily_limit_mark and self.daily_limit_mark in message:
                log.warning("%s daily limit reached (at model %s)", self.service, model)
                self._mark_out_today()
                raise FreeLimitReached(f"{self.daily_lead}: {message}. {self.daily_tail}")
            if status in _MOVE_ON or status == _NO_ANSWER or status >= 500:
                log.warning("%s model %s is out (%s: %s); trying the next one", self.service, model,
                            status or "no answer", message)
                any_out = True
                any_limited = any_limited or status == 429
                failures.append(f"{model}: {status or 'no answer'} {message}".strip())
                continue
            log.warning("%s refused the call (%d: %s)", self.service, status, message)
            raise BadModelReply(f"{self.service} refused the call ({status}): {message}")
        summary = "; ".join(failures)
        if any_out:
            lead = (self.limited_lead if any_limited
                    else f"every model in {self.models_setting} is unavailable right now")
            raise FreeLimitReached(f"{lead} ({summary}). {self.all_out_tail}")
        raise BadModelReply(f"no valid JSON and no model left to retry on ({summary})")

    def _ask(self, model: str, data_url: str) -> tuple[int, str, str | None]:
        """One attempt. Returns (status, error message, reply text). Status 0 means no answer
        came back. An error object inside a 200 reply is reported with its own code."""
        body = {
            "model": model,
            "temperature": 0,
            "messages": [{"role": "user", "content": [
                {"type": "text", "text": PROMPT + FORMAT_NOTE},
                {"type": "image_url", "image_url": {"url": data_url}},
            ]}],
        }
        if self.max_output_tokens is not None:
            body["max_tokens"] = self.max_output_tokens
        try:
            resp = self._http.post("/chat/completions", json=body)
        except httpx.TransportError as e:
            return _NO_ANSWER, type(e).__name__, None
        try:
            payload = resp.json()
        except ValueError:
            payload = None
        payload = payload if isinstance(payload, dict) else {}
        err = payload.get("error")
        if resp.status_code != 200 or err:
            status = resp.status_code
            message = ""
            if isinstance(err, dict):
                message = str(err.get("message") or "") + _provider_reason(err.get("metadata"))
                if status == 200:
                    status = err.get("code") if isinstance(err.get("code"), int) else 502
            return status, (message or resp.reason_phrase or "")[:300], None
        try:
            content = payload["choices"][0]["message"]["content"]
        except (KeyError, IndexError, TypeError):
            return 200, "", None
        if isinstance(content, list):  # some providers send a list of text parts
            content = "".join(p.get("text", "") for p in content if isinstance(p, dict))
        return 200, "", content if isinstance(content, str) else None

    def _out_today(self) -> bool:
        with self._lock:
            return self._out_on == self._today()

    def _mark_out_today(self) -> None:
        with self._lock:
            self._out_on = self._today()

    def _check_rep(self) -> None:
        assert isinstance(self._models, tuple) and self._models
        assert all(isinstance(m, str) and m for m in self._models)


class OpenRouterReader(ChatCompletionsReader):
    """Asks OpenRouter's free vision models, in order, to read the signs in an image. See
    ChatCompletionsReader for the abstraction function, rep invariant and thread safety."""

    name = "openrouter"
    service = "OpenRouter"
    models_setting = "OPENROUTER_MODELS"
    daily_limit_mark = _DAILY_LIMIT_MARK
    out_today_message = "daily free limit reached: OpenRouter said so earlier today; it resets at midnight UTC"
    daily_lead = "daily free limit reached"
    daily_tail = "Free use is 50 requests a day, failed attempts included; it resets at midnight UTC"
    limited_lead = "daily free limit reached: every model in OPENROUTER_MODELS is rate-limited or unavailable"
    all_out_tail = ("Free use is 50 requests a day, failed attempts included; try again later, or add another "
                    "free model to OPENROUTER_MODELS")


def _provider_reason(metadata) -> str:
    """The upstream provider's own words from an error's metadata, as " (provider: reason)",
    or "" if there are none. OpenRouter's top-level message is often just "Provider returned error"."""
    if not isinstance(metadata, dict):
        return ""
    provider = str(metadata.get("provider_name") or "").strip()
    raw = metadata.get("raw")
    raw = raw if isinstance(raw, str) else json.dumps(raw) if raw else ""
    raw = " ".join(raw.split())[:200]
    if not (provider or raw):
        return ""
    return f" ({provider}: {raw})" if provider and raw else f" ({provider or raw})"


def make_http_client(api_key: str) -> httpx.Client:
    """An httpx client for the OpenRouter API that sends the key. Needs a non-empty key."""
    return httpx.Client(base_url=OPENROUTER_BASE_URL, timeout=REQUEST_TIMEOUT_S,
                        headers={"Authorization": f"Bearer {api_key}"})
