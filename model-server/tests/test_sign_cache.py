"""SignCache and its use by /read-signs: a cached photo costs no request, and no image is stored."""

import base64
import hashlib
import json

from fastapi.testclient import TestClient

from app.main import create_app
from app.openrouter_reader import OpenRouterReader
from app.sign_cache import SignCache
from tests.fakes import FakeClip, FakeOpenRouter, error, fast_limiter, ok, reply, tiny_png

A = "vendor/model-a:free"
GOOD = reply(signs=[{"text_original": "ڈیجیٹل لنکس", "text_latin": "Digital Links", "script": "Urdu"}],
             phone_codes=["051"], plate_cities=["Lahore LHV 1787"])
CLEANED = {"signs": [{"text_original": "ڈیجیٹل لنکس", "text_latin": "Digital Links", "script": "Urdu"}],
           "phone_codes": ["051"], "landmarks": [], "plate_cities": ["Lahore"]}


def app_with(script, cache_dir, reader=True):
    router = FakeOpenRouter(script)
    limiter = fast_limiter()
    sign_reader = OpenRouterReader(router.client(), (A,), limiter) if reader else None
    client = TestClient(create_app(clip=FakeClip(), sign_reader=sign_reader, limiter=limiter,
                                   cache=SignCache(cache_dir)))
    return client, router


def read(client, image):
    return client.post("/read-signs", json={"image": image})


class TestCacheHit:
    def test_the_second_read_of_the_same_photo_makes_no_http_call(self, tmp_path):
        client, router = app_with({A: [ok(GOOD)]}, tmp_path)  # only one reply scripted
        image = tiny_png()
        first = read(client, image)
        second = read(client, image)
        assert second.status_code == 200
        assert second.json() == first.json() == CLEANED
        assert router.models_called == [A]

    def test_a_hit_does_not_count_as_a_request_today(self, tmp_path):
        client, _ = app_with({A: [ok(GOOD)]}, tmp_path)
        image = tiny_png()
        read(client, image)
        read(client, image)
        assert client.get("/health").json()["sign_reader"]["requests_today"] == 1

    def test_the_cache_outlives_the_server(self, tmp_path):
        image = tiny_png()
        first, _ = app_with({A: [ok(GOOD)]}, tmp_path)
        read(first, image)
        restarted, router = app_with({}, tmp_path)
        assert read(restarted, image).json() == CLEANED
        assert router.models_called == []

    def test_a_cached_photo_is_served_even_without_a_reader(self, tmp_path):
        image = tiny_png()
        first, _ = app_with({A: [ok(GOOD)]}, tmp_path)
        read(first, image)
        no_key, _ = app_with({}, tmp_path, reader=False)
        assert read(no_key, image).status_code == 200


class TestCacheMiss:
    def test_a_different_photo_is_a_miss(self, tmp_path):
        client, router = app_with({A: [ok(GOOD), ok(GOOD)]}, tmp_path)
        read(client, tiny_png(shade=1))
        read(client, tiny_png(shade=2))
        assert router.models_called == [A, A]

    def test_a_failed_read_is_not_cached(self, tmp_path):
        client, _ = app_with({A: [error(429)]}, tmp_path)
        assert read(client, tiny_png()).status_code == 503
        assert list(tmp_path.iterdir()) == []

    def test_a_damaged_cache_file_is_a_miss_and_is_replaced(self, tmp_path):
        image = tiny_png()
        key = hashlib.sha256(base64.b64decode(image)).hexdigest()
        (tmp_path / f"{key}.json").write_text("{half a fi", encoding="utf-8")
        client, router = app_with({A: [ok(GOOD)]}, tmp_path)
        assert read(client, image).json() == CLEANED
        assert router.models_called == [A]
        assert json.loads((tmp_path / f"{key}.json").read_text(encoding="utf-8")) == CLEANED

    def test_the_folder_is_made_when_first_needed(self, tmp_path):
        folder = tmp_path / "data" / "cache" / "signs"
        client, _ = app_with({A: [ok(GOOD)]}, folder)
        read(client, tiny_png())
        assert len(list(folder.iterdir())) == 1


class TestWhatIsStored:
    def test_one_file_named_by_the_sha256_of_the_image_bytes(self, tmp_path):
        image = tiny_png()
        client, _ = app_with({A: [ok(GOOD)]}, tmp_path)
        read(client, image)
        key = hashlib.sha256(base64.b64decode(image)).hexdigest()
        assert [p.name for p in tmp_path.iterdir()] == [f"{key}.json"]

    def test_only_the_cleaned_reply_is_stored_never_the_image(self, tmp_path):
        image = tiny_png()
        raw = base64.b64decode(image)
        client, _ = app_with({A: [ok(GOOD)]}, tmp_path)
        read(client, image)
        (stored,) = tmp_path.iterdir()
        data = stored.read_bytes()
        assert raw not in data
        assert image.encode() not in data
        assert json.loads(data.decode("utf-8")) == CLEANED
        assert b"1787" not in data  # the plate number was cleaned out before storing

    def test_get_returns_a_copy_the_caller_cannot_use_to_change_the_cache(self, tmp_path):
        cache = SignCache(tmp_path)
        cache.put(b"image", CLEANED)
        got = cache.get(b"image")
        got["phone_codes"].append("042")
        assert cache.get(b"image") == CLEANED

    def test_get_of_an_unknown_image_is_none(self, tmp_path):
        assert SignCache(tmp_path).get(b"never seen") is None
