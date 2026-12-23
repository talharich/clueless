"""The one way results on our photos are reported, so no figure is shown without its context:

  right / total
  the average over provinces: each province's share right, every province counted once, so a
    province with most of the photos cannot hide the others
  the most-common baseline: what always guessing the most common province gets
  a 95% range from resampling whole uploaders: photos by one uploader (one camera, a few roads) are
    not independent, so uploaders, not photos, are drawn with replacement, DRAWS times, and the
    middle 95% of the results is the range

The Java evaluator does the same (pk.clueless.eval.Score). Standard library only.
"""

from __future__ import annotations

import random
from collections import Counter, defaultdict
from dataclasses import dataclass

DRAWS = 2000
SEED = 20261223


@dataclass(frozen=True)
class Item:
    """One scored photo: its true province, its uploader, whether the answer was right, and whether the
    baseline was right (None: use the most common province of the photos scored)."""
    province: str
    uploader: str
    right: bool
    baseline_right: bool | None = None


@dataclass(frozen=True)
class Score:
    """Shares are from 0 to 1; range and province_range are (low, high)."""
    right: int
    total: int
    province_average: float
    range: tuple[float, float]
    province_range: tuple[float, float]
    baseline_right: int
    baseline_province_average: float
    uploaders: int


def _average(counts: dict[str, list[int]]) -> float:
    return sum(r / n for r, n in counts.values()) / len(counts) if counts else 0.0


def _counts(items, right) -> dict[str, list[int]]:
    out: dict[str, list[int]] = {}
    for i in items:
        c = out.setdefault(i.province, [0, 0])
        c[0] += right(i)
        c[1] += 1
    return out


def _middle(values: list[float]) -> tuple[float, float]:
    """The 2.5th and 97.5th percentiles (nearest rank)."""
    values = sorted(values)
    n = len(values)
    return values[int(0.025 * (n - 1) + 0.5)], values[int(0.975 * (n - 1) + 0.5)]


def score(items: list[Item]) -> Score:
    """Scores the items; the same items in the same order always give the same ranges. In a draw that
    misses a province altogether, the average is over the provinces drawn. No items: all zeros."""
    if not items:
        return Score(0, 0, 0.0, (0.0, 0.0), (0.0, 0.0), 0, 0.0, 0)
    common = max(sorted(Counter(i.province for i in items).items()), key=lambda kv: kv[1])[0]

    def base(i):
        return i.province == common if i.baseline_right is None else i.baseline_right

    by_uploader = defaultdict(list)
    for i in items:
        by_uploader[i.uploader].append(i)
    groups = [_counts(by_uploader[u], lambda i: i.right) for u in sorted(by_uploader)]
    rng = random.Random(SEED)
    overall, averages = [], []
    for _ in range(DRAWS):
        total: dict[str, list[int]] = {}
        for g in rng.choices(groups, k=len(groups)):
            for province, (r, n) in g.items():
                c = total.setdefault(province, [0, 0])
                c[0] += r
                c[1] += n
        overall.append(sum(r for r, _ in total.values()) / sum(n for _, n in total.values()))
        averages.append(_average(total))
    return Score(sum(i.right for i in items), len(items), _average(_counts(items, lambda i: i.right)),
                 _middle(overall), _middle(averages), sum(base(i) for i in items),
                 _average(_counts(items, base)), len(groups))


def lines(name: str, s: Score) -> list[str]:
    """The score as two plain lines: the answers, then the baseline."""
    def of(k):
        return f"{k} of {s.total} ({k / s.total:.0%})" if s.total else "0 of 0 (-)"
    return [f"{name}: {of(s.right)}, 95% range {s.range[0]:.0%} to {s.range[1]:.0%}; "
            f"average over provinces {s.province_average:.0%}, 95% range {s.province_range[0]:.0%} to "
            f"{s.province_range[1]:.0%} (from resampling {s.uploaders} uploaders)",
            f"  always guessing the most common province: {of(s.baseline_right)}; "
            f"average over provinces {s.baseline_province_average:.0%}"]
