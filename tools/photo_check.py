"""Keeps only photos that show a place from the ground: a street, road, building or landscape.

Geotagged photos near a sample point are not all views of that place. NASA astronaut photos carry
the point on the ground below the station; selfies, portraits, paintings, close-ups of objects,
rooms and blank frames carry wherever the camera was. None of them can be located from what they
show, and photos of people are not ours to process at all.

Two checks, in order:
  1. Metadata: NASA astronaut photos are named "ISSnnn-E-..." and credited to the Earth Science and
     Remote Sensing Unit at the Johnson Space Center. Rejected without looking at the image.
  2. Scene: CLIP (through the model server's /looks-like) scores the photo against GROUND_LABELS
     (ground-level views of places) and REJECT_LABELS (everything else). The photo is kept when the
     ground labels together get at least MIN_GROUND_SHARE; otherwise its reason is the reason of
     the highest-scoring reject label.

A photo a person has looked at and found to be a real outdoor view, although the scene check refused it,
is listed with the reason in reviewed_photos.csv (id, file, reason) and is let past both checks. The
privacy gate is separate and still applies. The labels and the minimum are not tuned on those photos.

Run on an existing photo set (every split, so nobody has to look at the test photos):
    python photo_check.py [--photos DIR] [--model-server URL] [--dry-run] [--report CSV]
It removes rejected photos from photos.csv and ground-truth.csv, deletes their image files, and
lists them in rejected.csv (id, split, source, reason, ground_share), which fetch_photos.py reads so
it never fetches them again. --dry-run changes nothing and only reports. Needs the model server.
"""

from __future__ import annotations

import argparse
import base64
import csv
import json
import os
import re
import sys
import time
import urllib.request
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SERVER = "http://127.0.0.1:8765"
REVIEWED_FILE = Path(__file__).resolve().parent / "reviewed_photos.csv"

# ground-level views of a place: kept
GROUND_LABELS = [
    "a photo of a street with shops and buildings",
    "a photo of a road taken from inside a car",
    "a photo of a village street or a country road",
    "a photo of a building, mosque or monument seen from outside",
    "a photo of fields, hills or mountains taken from the ground",
]
# everything else, with the reason it is rejected
REJECT_LABELS = {
    "a photo of the Earth taken from space": "from space",
    "a satellite photo of land seen from high above": "from space",
    "a photo of city lights at night seen from space": "from space",
    "a selfie": "person",
    "a portrait photo of a person's face": "person",
    "a group photo of people posing": "person",
    "a photo of the inside of a room": "indoors",
    "a close-up photo of an object": "object or art",
    "a painting or a drawing": "object or art",
    "a close-up photo of a flower or a plant": "object or art",
    "a black or almost empty image": "blank",
    "a photo of only the sky and clouds": "sky only",
}
ALL_LABELS = GROUND_LABELS + list(REJECT_LABELS)
# the ground labels together need at least this share of CLIP's softmax; set on train photos only
MIN_GROUND_SHARE = 0.5

REJECTED_COLUMNS = ["id", "split", "source", "reason", "ground_share"]
_ISS_FILE = re.compile(r"ISS\d{3}-E-\d+")
_ISS_CREDIT = re.compile(r"Earth Science and Remote Sensing Unit", re.IGNORECASE)


def metadata_reason(row: dict) -> str | None:
    """'from space' for a NASA astronaut photo (by file name or credit), else None."""
    if _ISS_FILE.search(row.get("page_url", "")) or _ISS_CREDIT.search(row.get("author", "")):
        return "from space"
    return None


def ground_share(scores: dict[str, float]) -> float:
    """The ground labels' share of the scores. Raises ValueError if any label is missing."""
    missing = [label for label in ALL_LABELS if label not in scores]
    if missing:
        raise ValueError(f"no score for {missing}")
    return sum(scores[label] for label in GROUND_LABELS)


def scene_reason(scores: dict[str, float]) -> str | None:
    """None if the ground labels get at least MIN_GROUND_SHARE (with a little slack for rounding),
    else the reason of the highest-scoring reject label. Raises ValueError if a label is missing."""
    if ground_share(scores) >= MIN_GROUND_SHARE - 1e-9:
        return None
    top = max(REJECT_LABELS, key=lambda label: scores[label])
    return REJECT_LABELS[top]


def check(row: dict, image: Path, scorer) -> str | None:
    """Why the photo is not a ground-level view of a place, or None if it is. Metadata first, so a
    NASA photo never goes to the scorer."""
    return metadata_reason(row) or scene_reason(scorer(image))


def reviewed(path: Path = REVIEWED_FILE) -> dict[str, str]:
    """The hand-reviewed photos the check must not refuse: photo id -> reason. Empty if there is no
    file. Raises ValueError for a row without an id or a reason, or an id listed twice."""
    out: dict[str, str] = {}
    for r in _read(Path(path)):
        id_, reason = (r.get("id") or "").strip(), (r.get("reason") or "").strip()
        if not id_ or not reason or id_ in out:
            raise ValueError(f"{path}: every row needs its own id and a reason, got {r}")
        out[id_] = reason
    return out


class ModelServerScorer:
    """Scores an image against ALL_LABELS with the model server's /looks-like (CLIP, softmax)."""

    def __init__(self, url: str = DEFAULT_SERVER, timeout: float = 60):
        self.url, self.timeout = url.rstrip("/"), timeout

    def __call__(self, image: Path) -> dict[str, float]:
        body = json.dumps({"image": base64.b64encode(Path(image).read_bytes()).decode("ascii"),
                           "labels": ALL_LABELS}).encode("utf-8")
        req = urllib.request.Request(self.url + "/looks-like", data=body,
                                     headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            return {s["label"]: float(s["score"]) for s in json.load(resp)}


@dataclass
class Decision:
    id: str
    split: str
    source: str
    reason: str | None
    ground_share: float | None


@dataclass
class CleanSummary:
    checked: int = 0
    rejected: Counter = field(default_factory=Counter)
    decisions: list = field(default_factory=list)


def _read(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


REPLACE_TRIES = 10


def _write(path: Path, columns: list[str], rows: list[dict]) -> None:
    """Writes via a .part file; a replace refused by another program holding the file (Windows)
    is tried again, up to REPLACE_TRIES times, a moment apart."""
    tmp = path.with_suffix(".part")
    with open(tmp, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
        w.writeheader()
        w.writerows(rows)
    for attempt in range(REPLACE_TRIES):
        try:
            os.replace(tmp, path)
            return
        except PermissionError:
            if attempt == REPLACE_TRIES - 1:
                raise
            time.sleep(0.2 * (attempt + 1))


def add_rejected(photos_dir: Path, rows: list[dict]) -> None:
    """Appends rows (REJECTED_COLUMNS) to photos_dir/rejected.csv, creating it if needed."""
    path = Path(photos_dir) / "rejected.csv"
    _write(path, REJECTED_COLUMNS, _read(path) + rows)


def rejected_ids(photos_dir: Path) -> set[str]:
    """The ids listed in photos_dir/rejected.csv; empty if there is none."""
    return {r["id"] for r in _read(Path(photos_dir) / "rejected.csv")}


def clean(photos_dir: Path, scorer, dry_run: bool = False, log=print,
          allowed: dict[str, str] | None = None) -> CleanSummary:
    """Checks every photo in photos_dir/photos.csv, whatever its split.

    Rejected photos leave photos.csv and ground-truth.csv, their image files are deleted, and they
    are added to rejected.csv. A photo whose image is missing is kept, with a warning. A photo whose id
    is in allowed (see reviewed) is kept without being scored. With dry_run
    nothing is written or deleted. Returns how many were checked, the rejects by reason, and every
    decision in file order.
    """
    photos_dir = Path(photos_dir)
    manifest = _read(photos_dir / "photos.csv")
    truth = _read(photos_dir / "ground-truth.csv")
    summary = CleanSummary()
    keep, gone = [], []
    for r in manifest:
        if r["id"] in (allowed or {}):
            keep.append(r)
            continue
        image = photos_dir / r["file"]
        if not image.exists():
            log(f"  {r['id']}: image missing, kept unchecked")
            keep.append(r)
            continue
        reason = metadata_reason(r)
        share = None
        if reason is None:
            s = scorer(image)
            share = ground_share(s)
            reason = scene_reason(s)
        summary.checked += 1
        summary.decisions.append(Decision(r["id"], r["split"], r["source"], reason, share))
        if reason is None:
            keep.append(r)
        else:
            summary.rejected[reason] += 1
            gone.append({"id": r["id"], "split": r["split"], "source": r["source"], "reason": reason,
                         "ground_share": "" if share is None else f"{share:.3f}"})
    if dry_run or not gone:
        return summary
    kept_ids = {r["id"] for r in keep}
    _write(photos_dir / "photos.csv", list(manifest[0].keys()), keep)
    if truth:
        _write(photos_dir / "ground-truth.csv", list(truth[0].keys()), [t for t in truth if t["id"] in kept_ids])
    add_rejected(photos_dir, gone)
    for g in gone:
        f = next(r["file"] for r in manifest if r["id"] == g["id"])
        (photos_dir / f).unlink(missing_ok=True)
    return summary


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Keep only ground-level photos of places.")
    parser.add_argument("--photos", type=Path, default=ROOT / "data" / "photos")
    parser.add_argument("--model-server", default=DEFAULT_SERVER)
    parser.add_argument("--dry-run", action="store_true", help="report only; change nothing")
    parser.add_argument("--report", type=Path, help="also write every decision to this CSV")
    args = parser.parse_args(argv)
    s = clean(args.photos, ModelServerScorer(args.model_server), dry_run=args.dry_run, allowed=reviewed())
    if args.report:
        _write(args.report, ["id", "split", "source", "reason", "ground_share"],
               [{"id": d.id, "split": d.split, "source": d.source, "reason": d.reason or "",
                 "ground_share": "" if d.ground_share is None else f"{d.ground_share:.3f}"} for d in s.decisions])
    by_split = Counter(d.split for d in s.decisions if d.reason)
    print(f"checked: {s.checked}; rejected: {sum(s.rejected.values())} "
          f"({', '.join(f'{k} {v}' for k, v in s.rejected.most_common()) or 'none'}); "
          f"by split: {', '.join(f'{k} {v}' for k, v in sorted(by_split.items())) or 'none'}"
          + ("  (dry run: nothing changed)" if args.dry_run else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
