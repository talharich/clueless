"""Hand-written fakes shared by the tests. No network, no key, no photos, no model download."""

import base64
import io
import json

import httpx
from PIL import Image

from app.rate_limiter import RateLimiter


def tiny_png(shade: int = 128) -> str:
    """A 4x4 single-colour PNG made in memory, base64 encoded. Not a photo of anything.
    A different shade gives different bytes, so a different cache key."""
    buf = io.BytesIO()
    Image.new("RGB", (4, 4), (shade, shade, shade)).save(buf, format="PNG")
    return base64.b64encode(buf.getvalue()).decode()


def reply(signs=(), phone_codes=(), landmarks=(), plate_cities=(), **extra) -> str:
    """A sign-reading reply in the shape the prompt asks for, as JSON text."""
    body = {"signs": list(signs), "phone_codes": list(phone_codes), "landmarks": list(landmarks),
            "plate_cities": list(plate_cities)}
    body.update(extra)
    return json.dumps(body)


class FakeClip:
    """Gives fixed raw similarities per label; the server applies softmax."""

    def __init__(self, logits=None):
        self.logits = logits or {}
        self.calls = []

    def logits_for(self, image, labels):
        self.calls.append(list(labels))
        return [self.logits.get(label, 0.0) for label in labels]

    def image_features(self, image):
        """A fixed, already normalised feature vector: [1, 0, 0]."""
        self.calls.append("features")
        return [1.0, 0.0, 0.0]


class FakeClock:
    """A clock that only moves when the code under test sleeps (or a test moves it)."""

    def __init__(self):
        self.now = 1000.0
        self.sleeps = []

    def time(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.now += seconds


def fast_limiter(clock: FakeClock | None = None, min_interval_s: float = 3.0) -> RateLimiter:
    """A real limiter on a fake clock, so tests never actually wait."""
    clock = clock or FakeClock()
    return RateLimiter(min_interval_s=min_interval_s, clock=clock.time, sleep=clock.sleep)


# ---------- OpenRouter over a mocked transport ----------

def ok(content: str) -> httpx.Response:
    """A chat-completions reply whose message content is the given text."""
    return httpx.Response(200, json={"choices": [{"message": {"role": "assistant", "content": content}}]})


def error(status: int, message: str = "error") -> httpx.Response:
    """An OpenRouter error reply."""
    return httpx.Response(status, json={"error": {"code": status, "message": message}})


class FakeOpenRouter:
    """Answers POST /chat/completions from a script per model, and records every request.

    script maps a model id to the list of replies it gives, in order. A reply is an httpx.Response
    or an exception instance to raise (for example httpx.ReadTimeout). A model with no reply left
    fails the test, which is how "never retried" is checked.
    """

    def __init__(self, script: dict):
        self.script = {model: list(replies) for model, replies in script.items()}
        self.models_called = []
        self.requests = []

    def handle(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        self.requests.append(request)
        self.models_called.append(body["model"])
        replies = self.script.get(body["model"])
        assert replies, f"{body['model']} was called more often than scripted"
        nxt = replies.pop(0)
        if isinstance(nxt, Exception):
            raise nxt
        return nxt

    def client(self) -> httpx.Client:
        return httpx.Client(base_url="https://openrouter.test/api/v1", transport=httpx.MockTransport(self.handle),
                            headers={"Authorization": "Bearer test-key"})
