"""The Gemini client's limits, and how Gemini's errors are answered. No real calls are made.

Partitions: client timeout and retries | Gemini busy (503) | rate-limited (429) | refused (403)
| an error with no code.
"""

from fastapi.testclient import TestClient

from app import gemini_reader
from app.gemini_reader import GeminiReader
from app.main import create_app
from tests.fakes import FakeClip, fast_limiter, tiny_png


class TestClient_:
    def test_client_has_a_timeout_and_few_attempts(self, monkeypatch):
        made = {}

        class FakeGenaiClient:
            def __init__(self, **kwargs):
                made.update(kwargs)

        monkeypatch.setattr("google.genai.Client", FakeGenaiClient)
        gemini_reader.make_gemini_client("k")
        options = made["http_options"]
        assert made["api_key"] == "k"
        assert options.timeout == gemini_reader.GEMINI_TIMEOUT_S * 1000   # the SDK counts milliseconds
        assert 0 < gemini_reader.GEMINI_TIMEOUT_S <= 120
        assert options.retry_options.attempts == gemini_reader.GEMINI_ATTEMPTS
        assert 1 <= gemini_reader.GEMINI_ATTEMPTS <= 2


class APIError(Exception):
    """Like google.genai.errors.APIError: carries the HTTP status as .code."""

    def __init__(self, code, message):
        super().__init__(f"{code} {message}")
        self.code = code


class RaisingModels:
    def __init__(self, error):
        self.error, self.calls = error, 0

    def generate_content(self, model, contents, config=None):
        self.calls += 1
        raise self.error


class RaisingClient:
    def __init__(self, error):
        self.models = RaisingModels(error)


def read_with(error):
    gemini = RaisingClient(error)
    reader = GeminiReader(gemini, model="test-model", limiter=fast_limiter())
    client = TestClient(create_app(clip=FakeClip(), sign_reader=reader))
    return client.post("/read-signs", json={"image": tiny_png()}), gemini


class TestErrors:
    def test_busy_model_is_503_try_later(self):
        r, gemini = read_with(APIError(503, "UNAVAILABLE. This model is currently experiencing high demand."))
        assert r.status_code == 503
        assert "high demand" in r.json()["detail"]
        assert gemini.models.calls == 1

    def test_rate_limit_is_503(self):
        r, _ = read_with(APIError(429, "RESOURCE_EXHAUSTED. Quota exceeded."))
        assert r.status_code == 503

    def test_refusal_is_502(self):
        r, _ = read_with(APIError(403, "PERMISSION_DENIED. The Gemini API free tier is not available."))
        assert r.status_code == 502
        assert "PERMISSION_DENIED" in r.json()["detail"]

    def test_error_without_a_code_is_502(self):
        r, _ = read_with(RuntimeError("connection reset"))
        assert r.status_code == 502
