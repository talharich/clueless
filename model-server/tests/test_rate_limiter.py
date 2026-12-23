"""RateLimiter: spacing between requests, counting today's requests, thread safety."""

import datetime
import threading
import time

import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.openrouter_reader import OpenRouterReader
from app.rate_limiter import RateLimiter
from tests.fakes import FakeClip, FakeClock, FakeOpenRouter, error, fast_limiter, ok, reply, tiny_png


class TestSpacing:
    def test_the_first_request_does_not_wait(self):
        clock = FakeClock()
        fast_limiter(clock).acquire()
        assert clock.sleeps == []

    def test_a_request_straight_after_another_waits_the_full_interval(self):
        clock = FakeClock()
        limiter = fast_limiter(clock)
        limiter.acquire()
        limiter.acquire()
        assert clock.sleeps == [pytest.approx(3.0)]

    def test_a_request_one_second_later_waits_the_remaining_two(self):
        clock = FakeClock()
        limiter = fast_limiter(clock)
        limiter.acquire()
        clock.now += 1.0
        limiter.acquire()
        assert clock.sleeps == [pytest.approx(2.0)]

    def test_exactly_the_interval_later_does_not_wait(self):
        clock = FakeClock()
        limiter = fast_limiter(clock)
        limiter.acquire()
        clock.now += 3.0
        limiter.acquire()
        assert clock.sleeps == []

    def test_long_after_does_not_wait(self):
        clock = FakeClock()
        limiter = fast_limiter(clock)
        limiter.acquire()
        clock.now += 60.0
        limiter.acquire()
        assert clock.sleeps == []

    def test_a_zero_interval_never_waits(self):
        clock = FakeClock()
        limiter = fast_limiter(clock, min_interval_s=0.0)
        for _ in range(3):
            limiter.acquire()
        assert clock.sleeps == []

    def test_a_negative_interval_is_refused(self):
        with pytest.raises(ValueError):
            RateLimiter(min_interval_s=-1.0)

    def test_fallback_attempts_inside_one_read_are_spaced_too(self):
        clock = FakeClock()
        limiter = fast_limiter(clock)
        router = FakeOpenRouter({"m/a:free": [error(429)], "m/b:free": [error(503)], "m/c:free": [ok(reply())]})
        OpenRouterReader(router.client(), ("m/a:free", "m/b:free", "m/c:free"), limiter).read(b"x", "image/png")
        assert clock.sleeps == [pytest.approx(3.0), pytest.approx(3.0)]

    def test_threads_are_spaced_with_a_real_clock(self):
        limiter = RateLimiter(min_interval_s=0.1)
        starts = []
        lock = threading.Lock()

        def go():
            limiter.acquire()
            with lock:
                starts.append(time.monotonic())

        threads = [threading.Thread(target=go) for _ in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        starts.sort()
        gaps = [b - a for a, b in zip(starts, starts[1:])]
        assert all(g >= 0.09 for g in gaps), gaps


class TestRequestsToday:
    def test_starts_at_zero(self):
        assert fast_limiter().requests_today() == 0

    def test_counts_every_request(self):
        limiter = fast_limiter()
        for _ in range(3):
            limiter.acquire()
        assert limiter.requests_today() == 3

    def test_starts_again_from_zero_on_a_new_utc_day(self):
        day = [datetime.date(2026, 12, 21)]
        clock = FakeClock()
        limiter = RateLimiter(min_interval_s=3.0, clock=clock.time, sleep=clock.sleep, today=lambda: day[0])
        limiter.acquire()
        limiter.acquire()
        day[0] = datetime.date(2026, 12, 22)
        assert limiter.requests_today() == 0
        limiter.acquire()
        assert limiter.requests_today() == 1

    def test_failed_attempts_count_and_health_shows_them(self):
        limiter = fast_limiter()
        router = FakeOpenRouter({"m/a:free": [error(429)], "m/b:free": [error(500)], "m/c:free": [ok(reply())]})
        reader = OpenRouterReader(router.client(), ("m/a:free", "m/b:free", "m/c:free"), limiter)
        client = TestClient(create_app(clip=FakeClip(), sign_reader=reader, limiter=limiter))
        client.post("/read-signs", json={"image": tiny_png()})
        health = client.get("/health").json()
        assert health["sign_reader"] == {"name": "openrouter", "requests_today": 3}
