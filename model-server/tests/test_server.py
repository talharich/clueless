"""Tests for the model server with the Gemini reader. CLIP and Gemini are replaced by fakes:
no key, no download, no photos."""

import base64
import logging

import pytest
from fastapi.testclient import TestClient

from app.gemini_reader import GeminiReader
from app.images import MAX_IMAGE_BYTES
from app.main import create_app
from tests.fakes import FakeClip, fast_limiter, reply, tiny_png


class FakeGeminiResponse:
    def __init__(self, text):
        self.text = text


class FakeGeminiModels:
    def __init__(self, replies):
        self.replies = list(replies)
        self.calls = 0

    def generate_content(self, model, contents, config=None):
        self.calls += 1
        return FakeGeminiResponse(self.replies.pop(0))


class FakeGeminiClient:
    def __init__(self, replies):
        self.models = FakeGeminiModels(replies)


def client_with(gemini_replies=(), clip=None):
    gemini = FakeGeminiClient(gemini_replies)
    limiter = fast_limiter()
    reader = GeminiReader(gemini, model="test-model", limiter=limiter)
    app = create_app(clip=clip or FakeClip(), sign_reader=reader, limiter=limiter)
    return TestClient(app), gemini


# ---------- health ----------

def test_health_reports_models():
    client, _ = client_with()
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "ok", "models": {"clip": True, "sign_reader": True, "province_probe": False},
                        "sign_reader": {"name": "gemini", "requests_today": 0}}


def test_health_without_models_says_so():
    client = TestClient(create_app(clip=None, sign_reader=None, load_models=False))
    assert client.get("/health").json()["models"] == {"clip": False, "sign_reader": False, "province_probe": False}


# ---------- image checks ----------

@pytest.mark.parametrize("path,extra", [("/private-house", {}), ("/read-signs", {}),
                                        ("/looks-like", {"labels": ["a street"]})])
def test_image_over_ten_megabytes_is_413(path, extra):
    client, _ = client_with()
    too_big = base64.b64encode(b"\0" * (MAX_IMAGE_BYTES + 1)).decode()
    assert client.post(path, json={"image": too_big, **extra}).status_code == 413


def test_image_of_exactly_ten_megabytes_is_not_413():
    client, _ = client_with()
    exactly = base64.b64encode(b"\0" * MAX_IMAGE_BYTES).decode()
    # not a real image, so 400, but the size itself is allowed
    assert client.post("/private-house", json={"image": exactly}).status_code == 400


def test_bad_base64_is_400():
    client, _ = client_with()
    assert client.post("/private-house", json={"image": "not base64 !!!"}).status_code == 400


def test_bytes_that_are_not_an_image_are_400():
    client, _ = client_with()
    junk = base64.b64encode(b"definitely not an image").decode()
    assert client.post("/read-signs", json={"image": junk}).status_code == 400


def test_missing_image_field_is_422():
    client, _ = client_with()
    assert client.post("/private-house", json={}).status_code == 422


# ---------- private house ----------

def test_private_house_returns_a_score_between_0_and_1():
    from app.main import PRIVATE_PROMPTS
    clip = FakeClip({PRIVATE_PROMPTS[0]: 5.0})
    client, _ = client_with(clip=clip)
    r = client.post("/private-house", json={"image": tiny_png()})
    assert r.status_code == 200
    score = r.json()["private_house_score"]
    assert 0.5 < score <= 1.0


def test_private_house_uses_the_fixed_prompts():
    from app.main import PRIVATE_PROMPTS, PUBLIC_PROMPTS
    clip = FakeClip()
    client, _ = client_with(clip=clip)
    client.post("/private-house", json={"image": tiny_png()})
    assert clip.calls == [PRIVATE_PROMPTS + PUBLIC_PROMPTS]


# ---------- looks like ----------

def test_looks_like_returns_one_softmax_score_per_label():
    clip = FakeClip({"canal": 2.0, "desert": 1.0})
    client, _ = client_with(clip=clip)
    labels = ["canal", "desert", "mountains"]
    r = client.post("/looks-like", json={"image": tiny_png(), "labels": labels})
    assert r.status_code == 200
    body = r.json()
    assert [s["label"] for s in body] == labels
    assert sum(s["score"] for s in body) == pytest.approx(1.0)
    assert body[0]["score"] > body[1]["score"] > body[2]["score"]


def test_looks_like_needs_at_least_one_label():
    client, _ = client_with()
    assert client.post("/looks-like", json={"image": tiny_png(), "labels": []}).status_code == 422


# ---------- read signs ----------

def test_read_signs_returns_the_parsed_reply():
    client, _ = client_with([reply(signs=[{"text_original": "لیسکو", "text_latin": "LESCO", "script": "Urdu"}],
                                   phone_codes=["042"], landmarks=["Minar-e-Pakistan"])])
    r = client.post("/read-signs", json={"image": tiny_png()})
    assert r.status_code == 200
    assert r.json() == {"signs": [{"text_original": "لیسکو", "text_latin": "LESCO", "script": "Urdu"}],
                        "phone_codes": ["042"], "landmarks": ["Minar-e-Pakistan"], "plate_cities": []}


def test_plate_numbers_are_stripped_leaving_only_the_city():
    client, _ = client_with([reply(plate_cities=["Lahore LEA-1234", "ICT 5678", "Karachi"])])
    r = client.post("/read-signs", json={"image": tiny_png()})
    assert r.json()["plate_cities"] == ["Lahore", "Karachi"]


def test_a_sign_that_is_only_a_plate_number_is_dropped():
    client, _ = client_with([reply(signs=[{"text_original": "LEB 4521", "text_latin": "LEB 4521", "script": "English"},
                                          {"text_original": "G-9 Markaz", "text_latin": "G-9 Markaz", "script": "English"}])])
    texts = [s["text_latin"] for s in client.post("/read-signs", json={"image": tiny_png()}).json()["signs"]]
    assert texts == ["G-9 Markaz"]


@pytest.mark.parametrize("code", ["NA-125", "PP-160", "PS 12", "PK-30", "PB-5", "NA 1", "PP-297"])
def test_an_election_constituency_code_alone_is_kept(code):
    # posters show constituency codes, which look like short plate numbers but name a district
    client, _ = client_with([reply(signs=[{"text_original": code, "text_latin": code, "script": "English"}])])
    texts = [s["text_latin"] for s in client.post("/read-signs", json={"image": tiny_png()}).json()["signs"]]
    assert texts == [code]


def test_an_urdu_constituency_code_is_kept():
    client, _ = client_with([reply(signs=[{"text_original": "این اے 125", "text_latin": "NA-125", "script": "Urdu"}])])
    texts = [s["text_latin"] for s in client.post("/read-signs", json={"image": tiny_png()}).json()["signs"]]
    assert texts == ["NA-125"]


@pytest.mark.parametrize("plate", ["NA-1234", "NAB-125", "PPA 160", "LEB 452"])
def test_plates_that_only_look_a_bit_like_constituency_codes_are_still_dropped(plate):
    client, _ = client_with([reply(signs=[{"text_original": plate, "text_latin": plate, "script": "English"}])])
    assert client.post("/read-signs", json={"image": tiny_png()}).json()["signs"] == []


def test_the_prompt_asks_for_posters_and_constituency_codes():
    from app.sign_reader import PROMPT
    assert "poster" in PROMPT and "banner" in PROMPT
    assert "NA-125" in PROMPT and "PP-160" in PROMPT


def test_long_digit_runs_like_phone_numbers_are_removed_from_sign_text():
    client, _ = client_with([reply(signs=[{"text_original": "Ali Traders 0300-1234567",
                                           "text_latin": "Ali Traders 0300-1234567", "script": "English"}])])
    sign = client.post("/read-signs", json={"image": tiny_png()}).json()["signs"][0]
    assert "1234567" not in sign["text_latin"]
    assert "Ali Traders" in sign["text_latin"]


def test_phone_codes_keep_only_area_codes():
    client, _ = client_with([reply(phone_codes=["042", "021", "0300-1234567", "abc"])])
    assert client.post("/read-signs", json={"image": tiny_png()}).json()["phone_codes"] == ["042", "021"]


def test_four_digit_area_codes_are_kept_and_longer_runs_are_not():
    # PTCL codes are 2 to 4 digits after the 0: Bhimber (AJK) is 05828
    client, _ = client_with([reply(phone_codes=["05828", "0992", "058281", "05"])])
    assert client.post("/read-signs", json={"image": tiny_png()}).json()["phone_codes"] == ["05828", "0992"]


def test_extra_fields_about_people_are_dropped():
    client, _ = client_with([reply(people=["a man in a red shirt"], faces=1)])
    body = client.post("/read-signs", json={"image": tiny_png()}).json()
    assert set(body) == {"signs", "phone_codes", "landmarks", "plate_cities"}


def test_bad_json_is_retried_once_then_succeeds():
    client, gemini = client_with(["not json at all", reply(landmarks=["Badshahi Mosque"])])
    r = client.post("/read-signs", json={"image": tiny_png()})
    assert r.status_code == 200
    assert r.json()["landmarks"] == ["Badshahi Mosque"]
    assert gemini.models.calls == 2


def test_bad_json_twice_is_502():
    client, gemini = client_with(["not json", '{"signs": "wrong shape"}'])
    assert client.post("/read-signs", json={"image": tiny_png()}).status_code == 502
    assert gemini.models.calls == 2


class FailingGeminiModels:
    """Acts like the SDK when Google refuses the call (for example 403 billing, or 429 quota)."""

    def __init__(self):
        self.calls = 0

    def generate_content(self, model, contents, config=None):
        self.calls += 1
        raise RuntimeError("403 PERMISSION_DENIED. The Gemini API free tier is not available for this project.")


def test_gemini_api_error_is_502_with_the_reason_and_not_retried():
    gemini = FakeGeminiClient([])
    gemini.models = FailingGeminiModels()
    client = TestClient(create_app(clip=FakeClip(), sign_reader=GeminiReader(gemini, model="test-model",
                                                                                limiter=fast_limiter())))
    r = client.post("/read-signs", json={"image": tiny_png()})
    assert r.status_code == 502
    assert "403 PERMISSION_DENIED" in r.json()["detail"]
    assert gemini.models.calls == 1  # a refusal won't change on retry; only bad JSON is retried


def test_read_signs_without_a_key_is_503():
    client = TestClient(create_app(clip=FakeClip(), sign_reader=None, load_models=False))
    assert client.post("/read-signs", json={"image": tiny_png()}).status_code == 503


def test_sign_text_is_not_logged_at_info_level(caplog):
    client, _ = client_with([reply(signs=[{"text_original": "SECRET SHOP NAME", "text_latin": "SECRET SHOP NAME",
                                           "script": "English"}])])
    with caplog.at_level(logging.INFO):
        client.post("/read-signs", json={"image": tiny_png()})
    assert "SECRET SHOP NAME" not in caplog.text
