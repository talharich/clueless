"""Keeps the photo set's splits apart: no uploader, capture sequence or sample point may be in two
splits, so the system is never scored on an uploader, a drive or a street it was trained on.

- An uploader is known by their name, case and spacing ignored (uploader_key). A photo with no
  uploader name cannot be kept apart and is not used.
- Uploaders already in the set when it was rebuilt are train-only. A new uploader's split comes
  from a stable hash of their name: about VALIDATION_SHARE to validation, TEST_SHARE to test,
  the rest to train.
- At most MAX_PER_UPLOADER photos per uploader across the whole set, so no one uploader's camera
  or route dominates (one uploader once had 132 of 235 training photos).
- problems() lists every uploader, sequence or sample point found in two splits; the rebuild
  refuses to finish with any, and a test checks the real photo set.
"""

from __future__ import annotations

import hashlib
import re
from collections import defaultdict

VALIDATION_SHARE = 0.2
TEST_SHARE = 0.2
MAX_PER_UPLOADER = 10
SPLITS = ("train", "validation", "test")
OLD_TEST_REASON = ("old test set retired: split by sample point only, 41 of its 45 photos shared an "
                   "uploader with the training photos")
CAP_REASON = f"over the cap of {MAX_PER_UPLOADER} photos per uploader"


def _stable(text: str) -> float:
    """A number in [0, 1) that depends only on text."""
    return int(hashlib.sha1(text.encode("utf-8")).hexdigest(), 16) / 16 ** 40


def uploader_key(author: str) -> str | None:
    """The uploader's name, lower case, spaces collapsed; None if there is no name."""
    key = re.sub(r"\s+", " ", (author or "").strip()).lower()
    return key or None


def split_of_uploader(key: str, train_only: set[str]) -> str:
    """train for an uploader in train_only; else validation, test or train by a stable hash of the key."""
    if key in train_only:
        return "train"
    x = _stable("uploader-split|" + key)
    if x < VALIDATION_SHARE:
        return "validation"
    if x < VALIDATION_SHARE + TEST_SHARE:
        return "test"
    return "train"


def cap(rows: list[dict], limit: int) -> tuple[list[dict], list[dict]]:
    """(kept, dropped): at most limit photos per uploader, the same ones whatever the order (lowest
    stable hash of the photo id), in the input order. Photos with no uploader name are dropped."""
    by_uploader = defaultdict(list)
    for r in rows:
        key = uploader_key(r["author"])
        if key is not None:
            by_uploader[key].append(r)
    keep = set()
    for mine in by_uploader.values():
        keep |= {r["id"] for r in sorted(mine, key=lambda r: _stable("cap|" + r["id"]))[:limit]}
    return [r for r in rows if r["id"] in keep], [r for r in rows if r["id"] not in keep]


_cap = cap  # prepare() takes a cap number under the same name


def problems(photos: list[dict], truth: list[dict]) -> list[str]:
    """Every uploader, capture sequence or sample point that is in two or more splits, as plain
    lines; empty if there is none. Empty sequences (Wikimedia photos have none) are not compared."""
    by_id = {t["id"]: t for t in truth}
    seen = {"uploader": defaultdict(set), "sequence": defaultdict(set), "sample point": defaultdict(set)}
    for p in photos:
        t = by_id.get(p["id"], {})
        key = uploader_key(p["author"])
        if key:
            seen["uploader"][key].add(p["split"])
        if t.get("sequence"):
            seen["sequence"][t["sequence"]].add(p["split"])
        if t.get("point"):
            seen["sample point"][t["point"]].add(p["split"])
    out = []
    for what, groups in seen.items():
        for name, splits in sorted(groups.items()):
            if len(splits) > 1:
                out.append(f"{what} {name!r} is in {', '.join(sorted(splits))}")
    return out


def summary(photos: list[dict], truth: list[dict]) -> dict[str, dict[str, tuple[int, int]]]:
    """{province: {split: (photos, uploaders)}} for every province with a photo and every split."""
    by_id = {t["id"]: t for t in truth}
    counts = defaultdict(lambda: defaultdict(list))
    for p in photos:
        counts[by_id[p["id"]]["province"]][p["split"]].append(uploader_key(p["author"]))
    return {prov: {s: (len(by_split.get(s, [])), len(set(by_split.get(s, [])))) for s in SPLITS}
            for prov, by_split in sorted(counts.items())}


def prepare(photos: list[dict], cap: int = MAX_PER_UPLOADER) -> tuple[list[dict], list[dict], set[str]]:
    """Prepares an existing photo set for the uploader split: retires the old test set, puts every
    remaining photo in train, and applies the cap. Returns (kept, dropped, train_only), where
    dropped rows carry a "reason" and train_only holds every uploader of the old set, test included."""
    train_only = {k for k in (uploader_key(p["author"]) for p in photos) if k}
    retired = [dict(p, reason=OLD_TEST_REASON) for p in photos if p["split"] == "test"]
    rest = [dict(p, split="train") for p in photos if p["split"] != "test"]
    kept, over = _cap(rest, cap)
    dropped = retired + [dict(p, reason=CAP_REASON if uploader_key(p["author"]) else "no uploader name")
                         for p in over]
    return kept, dropped, train_only
