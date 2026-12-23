"""Spacing out calls to the sign-reading service, and counting today's calls.

OpenRouter's free models allow 20 requests a minute and 50 a day, and failed attempts count.
Starting requests at least 3 seconds apart keeps us under 20 a minute. The daily limit is left
to OpenRouter to report (a 429), since only it knows about requests made before a restart.
"""

import datetime
import threading
import time
from collections.abc import Callable

DEFAULT_MIN_INTERVAL_S = 3.0


def utc_today() -> datetime.date:
    """Today's date in UTC, the day OpenRouter's daily limits are counted on."""
    return datetime.datetime.now(datetime.timezone.utc).date()


class RateLimiter:
    """Makes request starts at least min_interval_s apart, and counts requests per UTC day.

    Abstraction function: the start times of every request granted so far, of which the latest
    is _last_start (None before the first), and _count requests granted on the UTC day _day.
    Rep invariant: _min_interval_s >= 0; _count >= 0; _count == 0 when _last_start is None.

    Thread safety: several request threads share one limiter. Every read and write of
    _last_start, _day and _count happens while holding _lock. A caller reserves its start slot
    under the lock and then sleeps outside it, so threads wait for their own slot in parallel
    and no slot is handed out twice.
    """

    def __init__(self, min_interval_s: float = DEFAULT_MIN_INTERVAL_S,
                 clock: Callable[[], float] = time.monotonic,
                 sleep: Callable[[float], None] = time.sleep,
                 today: Callable[[], datetime.date] = utc_today):
        """Needs min_interval_s >= 0; clock must never go backwards. Raises ValueError otherwise."""
        if min_interval_s < 0:
            raise ValueError("min_interval_s must be 0 or more")
        self._min_interval_s = min_interval_s
        self._clock = clock
        self._sleep = sleep
        self._today = today
        self._lock = threading.Lock()
        self._last_start: float | None = None
        self._day = today()
        self._count = 0
        self._check_rep()

    def acquire(self) -> None:
        """Waits until at least min_interval_s has passed since the previous request started,
        then counts this request for today. Call it once right before every HTTP attempt,
        including attempts that go on to fail. Never raises."""
        with self._lock:
            self._check_rep()
            now = self._clock()
            start = now if self._last_start is None else max(now, self._last_start + self._min_interval_s)
            self._last_start = start
            self._roll_day()
            self._count += 1
            self._check_rep()
        wait = start - now
        if wait > 0:
            self._sleep(wait)

    def requests_today(self) -> int:
        """How many requests this process has started on the current UTC day (0 or more)."""
        with self._lock:
            self._check_rep()
            self._roll_day()
            count = self._count
            self._check_rep()
            return count

    def _roll_day(self) -> None:
        # caller holds _lock
        today = self._today()
        if today != self._day:
            self._day = today
            self._count = 0

    def _check_rep(self) -> None:
        assert self._min_interval_s >= 0
        assert self._count >= 0
        assert self._last_start is not None or self._count == 0
