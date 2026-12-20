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
"""

import base64
import datetime
import json
import logging
import threading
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


class OpenRouterReader:
    """Asks OpenRouter's free vision models, in order, to read the signs in an image.

    Abstraction function: a reader over the model list _models, which knows the daily free limit
    was used up on UTC day _out_on (None if not known to be used up).
    Rep invariant: _models is a non-empty tuple of non-empty strings.

    Thread safety: request threads share one reader. The only mutable field, _out_on, is read
    and written while holding _lock. The httpx client and the limiter are safe to share.
    """

    name = "openrouter"

    def __init__(self, http: httpx.Client, models: Sequence[str], limiter: RateLimiter,
                 today: Callable[[], datetime.date] = utc_today):
        """Needs an httpx client whose base URL is the OpenRouter API and that sends the key,
        a non-empty list of model ids (copied), and the shared limiter. Raises ValueError if the
        model list is empty."""
        self._models = tuple(m for m in models)
        if not self._models or not all(self._models):
            raise ValueError("OpenRouterReader needs at least one model")
        self._http = http
        self._limiter = limiter
        self._today = today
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
            raise FreeLimitReached("daily free limit reached: OpenRouter said so earlier today; "
                                   "it resets at midnight UTC")
        data_url = f"data:{mime_type};base64,{base64.b64encode(image_bytes).decode('ascii')}"
        failures: list[str] = []
        any_out = False
        any_limited = False
        bad_json_seen = False
        for model in self._models:
            self._limiter.acquire()
            status, message, content = self._ask(model, data_url)
            if status == 200:
                try:
                    parsed = parse_reply(content)
                except UnusableReply:
                    log.warning("OpenRouter model %s gave a reply that was not valid JSON", model)
                    if bad_json_seen:
                        raise BadModelReply("no valid JSON after a retry on the next model ("
                                            + "; ".join(failures + [f"{model}: bad JSON"]) + ")") from None
                    bad_json_seen = True
                    failures.append(f"{model}: bad JSON")
                    continue
                log.info("signs read by OpenRouter model %s", model)
                self._check_rep()
                return parsed
            if status == 429 and _DAILY_LIMIT_MARK in message:
                log.warning("OpenRouter daily free limit reached (at model %s)", model)
                self._mark_out_today()
                raise FreeLimitReached(f"daily free limit reached: {message}. "
                                       "Free use is 50 requests a day, failed attempts included; "
                                       "it resets at midnight UTC")
            if status in _MOVE_ON or status == _NO_ANSWER or status >= 500:
                log.warning("OpenRouter model %s is out (%s: %s); trying the next one", model,
                            status or "no answer", message)
                any_out = True
                any_limited = any_limited or status == 429
                failures.append(f"{model}: {status or 'no answer'} {message}".strip())
                continue
            log.warning("OpenRouter refused the call (%d: %s)", status, message)
            raise BadModelReply(f"OpenRouter refused the call ({status}): {message}")
        summary = "; ".join(failures)
        if any_out:
            lead = ("daily free limit reached: every model in OPENROUTER_MODELS is rate-limited or unavailable"
                    if any_limited else "every model in OPENROUTER_MODELS is unavailable right now")
            raise FreeLimitReached(f"{lead} ({summary}). Free use is 50 requests a day, failed attempts "
                                   "included; try again later, or add another free model to OPENROUTER_MODELS")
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
