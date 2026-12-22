"""OpenRouterReader: model fallback, bad-JSON handling, limits and privacy. All HTTP is mocked."""

import base64
import datetime
import json

import httpx
import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.openrouter_reader import OpenRouterReader
from app.sign_reader import PROMPT
from tests.fakes import FakeClip, FakeOpenRouter, error, fast_limiter, ok, reply, tiny_png

A, B, C = "vendor/model-a:free", "vendor/model-b:free", "vendor/model-c:free"
MODELS = (A, B, C)
GOOD = reply(landmarks=["Liaquat Bagh"])


def app_with(script, models=MODELS, today=None):
    """A test app whose /read-signs goes to a scripted fake OpenRouter."""
    router = FakeOpenRouter(script)
    limiter = fast_limiter()
    kwargs = {"today": today} if today else {}
    reader = OpenRouterReader(router.client(), models, limiter, **kwargs)
    client = TestClient(create_app(clip=FakeClip(), sign_reader=reader, limiter=limiter))
    return client, router


def read(client, image=None):
    return client.post("/read-signs", json={"image": image or tiny_png()})


class TestFirstModelAnswers:
    def test_one_call_and_the_parsed_reply(self):
        client, router = app_with({A: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 200
        assert r.json()["landmarks"] == ["Liaquat Bagh"]
        assert router.models_called == [A]

    def test_reply_wrapped_in_a_markdown_fence_is_accepted(self):
        client, _ = app_with({A: [ok("```json\n" + GOOD + "\n```")]})
        assert read(client).json()["landmarks"] == ["Liaquat Bagh"]

    def test_a_single_model_list_works(self):
        client, router = app_with({A: [ok(GOOD)]}, models=(A,))
        assert read(client).status_code == 200
        assert router.models_called == [A]


class TestFallbackToTheNextModel:
    def test_429_moves_to_the_next_model(self):
        client, router = app_with({A: [error(429, "rate limited upstream")], B: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 200
        assert router.models_called == [A, B]

    @pytest.mark.parametrize("status", [500, 502, 503, 599])
    def test_5xx_moves_to_the_next_model(self, status):
        client, router = app_with({A: [error(status)], B: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_a_timeout_moves_to_the_next_model(self):
        client, router = app_with({A: [httpx.ReadTimeout("slow")], B: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_a_model_that_no_longer_exists_moves_to_the_next(self):
        client, router = app_with({A: [error(404, "No endpoints found")], B: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_an_error_inside_a_200_body_is_treated_by_its_code(self):
        # OpenRouter can send a 200 whose body is an error from the provider
        client, router = app_with({A: [httpx.Response(200, json={"error": {"code": 429, "message": "busy"}})],
                                   B: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_a_model_that_answered_429_is_never_asked_again_in_that_read(self):
        # each model is scripted with exactly one reply: a second call to A or B would fail the test
        client, router = app_with({A: [error(429)], B: [error(429)], C: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B, C]

    def test_4xx_that_is_not_a_limit_stops_with_502_and_the_reason(self):
        client, router = app_with({A: [error(401, "No auth credentials found")], B: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 502
        assert "No auth credentials found" in r.json()["detail"]
        assert router.models_called == [A]


class TestBadJson:
    def test_bad_json_is_retried_once_on_the_next_model(self):
        client, router = app_with({A: [ok("not json at all")], B: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 200
        assert r.json()["landmarks"] == ["Liaquat Bagh"]
        assert router.models_called == [A, B]

    def test_wrong_shape_counts_as_bad_json(self):
        client, router = app_with({A: [ok('{"signs": "wrong shape"}')], B: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B]

    def test_bad_json_twice_is_502_and_the_third_model_is_not_asked(self):
        client, router = app_with({A: [ok("nope")], B: [ok("still nope")], C: [ok(GOOD)]})
        assert read(client).status_code == 502
        assert router.models_called == [A, B]

    def test_bad_json_on_the_only_model_is_502(self):
        client, router = app_with({A: [ok("nope")]}, models=(A,))
        assert read(client).status_code == 502
        assert router.models_called == [A]

    def test_a_limit_between_the_two_bad_replies_does_not_use_up_the_retry(self):
        client, router = app_with({A: [ok("nope")], B: [error(429)], C: [ok(GOOD)]})
        assert read(client).status_code == 200
        assert router.models_called == [A, B, C]


class TestEveryModelOut:
    def test_all_429_is_503_daily_free_limit_reached(self):
        client, router = app_with({A: [error(429)], B: [error(429)], C: [error(429)]})
        r = read(client)
        assert r.status_code == 503
        assert "daily free limit reached" in r.json()["detail"]
        assert router.models_called == [A, B, C]

    def test_all_5xx_is_503(self):
        client, _ = app_with({A: [error(500)], B: [error(502)], C: [error(503)]})
        assert read(client).status_code == 503

    def test_the_providers_own_reason_is_in_the_detail(self):
        # OpenRouter's message is often just "Provider returned error"; the reason is in metadata.raw
        upstream = httpx.Response(429, json={"error": {
            "code": 429, "message": "Provider returned error",
            "metadata": {"raw": "model-a is temporarily rate-limited upstream", "provider_name": "SomeHost"}}})
        client, _ = app_with({A: [upstream]}, models=(A,))
        detail = read(client).json()["detail"]
        assert "temporarily rate-limited upstream" in detail
        assert "SomeHost" in detail

    def test_the_account_wide_daily_limit_stops_at_once(self):
        msg = "Rate limit exceeded: free-models-per-day. Add 10 credits to unlock 1000 free model requests per day"
        client, router = app_with({A: [error(429, msg)], B: [ok(GOOD)]})
        r = read(client)
        assert r.status_code == 503
        assert "daily free limit reached" in r.json()["detail"]
        assert router.models_called == [A]  # every free model shares that limit, so B would fail too

    def test_after_the_daily_limit_later_reads_make_no_call_that_day(self):
        day = datetime.date(2026, 12, 21)
        client, router = app_with({A: [error(429, "free-models-per-day")]}, today=lambda: day)
        read(client)
        r = read(client, tiny_png(shade=10))
        assert r.status_code == 503
        assert router.models_called == [A]

    def test_the_next_day_models_are_asked_again(self):
        day = [datetime.date(2026, 12, 21)]
        client, router = app_with({A: [error(429, "free-models-per-day"), ok(GOOD)]}, today=lambda: day[0])
        read(client)
        day[0] = datetime.date(2026, 12, 22)
        assert read(client, tiny_png(shade=10)).status_code == 200
        assert router.models_called == [A, A]


class TestRequestSent:
    def test_image_goes_as_a_base64_data_url_with_the_ethics_prompt(self):
        client, router = app_with({A: [ok(GOOD)]})
        image = tiny_png()
        read(client, image)
        request = router.requests[0]
        assert request.url.path.endswith("/chat/completions")
        content = json.loads(request.content)["messages"][0]["content"]
        text = next(part["text"] for part in content if part["type"] == "text")
        url = next(part["image_url"]["url"] for part in content if part["type"] == "image_url")
        assert text.startswith(PROMPT)
        assert url == "data:image/png;base64," + image
        assert base64.b64decode(url.split(",", 1)[1]) == base64.b64decode(image)


class TestPrivacyWithOpenRouter:
    def test_plate_numbers_are_stripped(self):
        body = reply(signs=[{"text_original": "LHV 1787", "text_latin": "LHV 1787", "script": "English"},
                            {"text_original": "Digital Links", "text_latin": "Digital Links", "script": "English"}],
                     plate_cities=["Lahore LHV 1787", "LHV-1787 Punjab"])
        client, _ = app_with({A: [ok(body)]})
        r = read(client)
        assert "1787" not in r.text and "LHV" not in r.text
        assert r.json()["plate_cities"] == ["Lahore", "Punjab"]
        assert [s["text_latin"] for s in r.json()["signs"]] == ["Digital Links"]

    def test_phone_numbers_are_cut_and_area_codes_kept(self):
        body = reply(signs=[{"text_original": "Digital Links 051-5551234", "text_latin": "Digital Links 051-5551234",
                             "script": "English"}], phone_codes=["051", "051-5551234"])
        client, _ = app_with({A: [ok(body)]})
        r = read(client).json()
        assert r["phone_codes"] == ["051"]
        assert "5551234" not in r["signs"][0]["text_latin"]

    def test_extra_fields_about_people_are_dropped(self):
        client, _ = app_with({A: [ok(reply(people=["a man on a motorbike"]))]})
        assert set(read(client).json()) == {"signs", "phone_codes", "landmarks", "plate_cities"}


class TestConstruction:
    def test_an_empty_model_list_is_refused(self):
        with pytest.raises(ValueError):
            OpenRouterReader(FakeOpenRouter({}).client(), (), fast_limiter())

    def test_the_model_list_is_copied(self):
        models = [A, B]
        reader = OpenRouterReader(FakeOpenRouter({}).client(), models, fast_limiter())
        models.append(C)
        assert reader.models == (A, B)


def test_openrouter_requests_set_no_output_token_cap():
    client, router = app_with({MODELS[0]: [ok(reply())]})
    client.post("/read-signs", json={"image": tiny_png()})
    assert "max_tokens" not in json.loads(router.requests[0].content)
