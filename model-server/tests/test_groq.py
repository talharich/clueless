"""GroqReader: model order, Groq's two kinds of 429, bad JSON, big images. All HTTP is mocked."""

import base64
import datetime
import io
import json
import os

import httpx
from fastapi.testclient import TestClient
from PIL import Image

from app.groq_reader import MAX_IMAGE_BYTES, GroqReader
from app.main import create_app
from app.sign_reader import PROMPT
from tests.fakes import FakeClip, FakeOpenRouter, error, fast_limiter, ok, reply, tiny_png

A, B = "qwen/qwen3.8-27b", "vendor/other-vision"
GOOD = reply(signs=[{"text_original": "Jazz", "text_latin": "Jazz", "script": "English"}])
RPD = ("Rate limit reached for model `qwen/qwen3.8-27b` in organization `org_x` service tier `on_demand` "
       "on requests per day (RPD): Limit 100, Used 100, Requested 1. Please try again in 14m24s.")
TPM = ("Rate limit reached for model `qwen/qwen3.8-27b` in organization `org_x` service tier `on_demand` "
       "on tokens per minute (TPM): Limit 8000, Used 6000, Requested 2300. Please try again in 4.5s.")


def app_with(script, models=(A,), today=None, sleeps=None):
    router = FakeOpenRouter(script)
    limiter = fast_limiter()
    kwargs = {"today": today} if today else {}
    if sleeps is not None:
        kwargs["sleep"] = sleeps.append
    reader = GroqReader(router.client(), models, limiter, **kwargs)
    client = TestClient(create_app(clip=FakeClip(), sign_reader=reader, limiter=limiter))
    return client, router


def read(client, image=None):
    return client.post("/read-signs", json={"image": image or tiny_png()})


class TestAnswers:
    def test_reads_the_signs_and_sends_the_shared_prompt_and_the_image(self):
        client, router = app_with({A: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 200
        assert r.json()["signs"][0]["text_latin"] == "Jazz"
        body = json.loads(router.requests[0].content)
        assert body["model"] == A and body["temperature"] == 0
        parts = body["messages"][0]["content"]
        assert parts[0]["text"].startswith(PROMPT)
        assert parts[1]["image_url"]["url"].startswith("data:image/png;base64,")

    def test_asks_for_at_most_the_output_tokens_groq_allows_a_minute(self):
        # Groq's on-demand tier allows 1000 output tokens a minute; asking for the model's default
        # 2048 is refused outright ("Request too large ... (OTPM)"), so cap the reply below that
        client, router = app_with({A: [ok(GOOD)]})
        read(client)
        body = json.loads(router.requests[0].content)
        assert body["max_tokens"] == GroqReader.max_output_tokens
        assert 0 < GroqReader.max_output_tokens <= 1000

    def test_health_names_groq(self):
        client, _ = app_with({A: [ok(GOOD)]})
        assert client.get("/health").json()["sign_reader"]["name"] == "groq"


class TestLimits:
    def test_tokens_per_minute_429_is_503_but_not_for_the_whole_day(self):
        day = datetime.date(2026, 12, 21)
        long_wait = TPM.replace("4.5s", "40s")   # too long to wait out inside one request
        client, router = app_with({A: [error(429, long_wait), ok(GOOD)]}, today=lambda: day)
        r = read(client)
        assert r.status_code == 503
        assert "rate-limited" in r.json()["detail"]
        assert read(client, tiny_png(10)).status_code == 200   # asked again: a minute limit passes
        assert router.models_called == [A, A]

    def test_requests_per_day_429_stops_until_tomorrow(self):
        day = [datetime.date(2026, 12, 21)]
        client, router = app_with({A: [error(429, RPD), ok(GOOD)]}, today=lambda: day[0])
        r = read(client)
        assert r.status_code == 503
        assert "daily limit reached" in r.json()["detail"]
        assert read(client, tiny_png(10)).status_code == 503
        assert router.models_called == [A]                        # no call made that day
        day[0] = datetime.date(2026, 12, 22)
        assert read(client, tiny_png(20)).status_code == 200
        assert router.models_called == [A, A]

    def test_a_limited_model_moves_to_the_next(self):
        client, router = app_with({A: [error(429, TPM.replace("4.5s", "40s"))], B: [ok(GOOD)]}, models=(A, B))
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_5xx_and_timeouts_move_on(self):
        client, router = app_with({A: [error(503)], B: [httpx.ReadTimeout("slow")]}, models=(A, B))
        assert read(client).status_code == 503
        assert router.models_called == [A, B]


class TestShortWaits:
    def test_a_minute_limit_that_clears_in_under_five_seconds_is_waited_out_once(self):
        sleeps = []
        client, router = app_with({A: [error(429, TPM), ok(GOOD)]}, sleeps=sleeps)
        assert read(client).status_code == 200
        assert router.models_called == [A, A]
        assert sleeps == [4.5 + 0.5]

    def test_milliseconds_are_understood(self):
        sleeps = []
        msg = TPM.replace("4.5s", "480ms")
        client, _ = app_with({A: [error(429, msg), ok(GOOD)]}, sleeps=sleeps)
        assert read(client).status_code == 200
        assert sleeps == [0.48 + 0.5]

    def test_only_one_wait_per_model(self):
        sleeps = []
        client, router = app_with({A: [error(429, TPM), error(429, TPM)]}, sleeps=sleeps)
        assert read(client).status_code == 503
        assert router.models_called == [A, A]
        assert len(sleeps) == 1

    def test_a_long_wait_is_not_waited_out(self):
        sleeps = []
        msg = TPM.replace("4.5s", "40s")
        client, router = app_with({A: [error(429, msg)]}, sleeps=sleeps)
        assert read(client).status_code == 503
        assert sleeps == [] and router.models_called == [A]

    def test_the_daily_limit_is_never_waited_out(self):
        sleeps = []
        client, router = app_with({A: [error(429, RPD)]}, sleeps=sleeps)
        assert read(client).status_code == 503
        assert sleeps == []


class TestRefusals:
    def test_bad_key_is_502_with_groqs_reason(self):
        client, _ = app_with({A: [error(401, "Invalid API Key")]})
        r = read(client)
        assert r.status_code == 502
        assert "Invalid API Key" in r.json()["detail"] and "Groq" in r.json()["detail"]

    def test_bad_json_twice_is_502(self):
        client, router = app_with({A: [ok("not json")], B: [ok("still not")]}, models=(A, B))
        assert read(client).status_code == 502
        assert router.models_called == [A, B]


def _noise_png(side: int) -> bytes:
    """A PNG of random pixels: it does not compress, so it is big."""
    img = Image.frombytes("RGB", (side, side), os.urandom(side * side * 3))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class TestImageSize:
    def test_a_small_image_is_sent_as_it_is(self):
        client, router = app_with({A: [ok(GOOD)]})
        image = tiny_png()
        read(client, image)
        url = json.loads(router.requests[0].content)["messages"][0]["content"][1]["image_url"]["url"]
        assert url == "data:image/png;base64," + image

    def test_a_big_image_is_shrunk_to_a_jpeg_under_the_limit(self):
        big = _noise_png(1500)
        assert len(big) > MAX_IMAGE_BYTES
        client, router = app_with({A: [ok(GOOD)]})
        assert read(client, base64.b64encode(big).decode()).status_code == 200
        url = json.loads(router.requests[0].content)["messages"][0]["content"][1]["image_url"]["url"]
        assert url.startswith("data:image/jpeg;base64,")
        sent = base64.b64decode(url.split(",", 1)[1])
        assert len(sent) <= MAX_IMAGE_BYTES
        assert Image.open(io.BytesIO(sent)).format == "JPEG"
