"""Trains the province classifier that /province-scores uses, from the photos fetched by
tools/fetch_photos.py (at the repo root).

- Scored by cross-validation over all the non-test ("train") photos: each fold is scored by a
  classifier fitted on the other folds, and the folds keep uploaders, capture sequences and sample
  points together (tools/photo_split.py), so every photo is scored by a classifier that never saw
  its uploader, drive or street. The test photos are never looked at.
- The classifier that is saved is then fitted on all the non-test photos.
- Features are the CLIP image features the server computes (the same CLIP_MODEL), each scaled to
  length 1. The classifier is a softmax regression with L2 penalty LAMBDA, fitted by plain gradient
  descent.

Writes data/models/province-probe.json (ignored by git) and prints right / total, the average over
provinces, 95% ranges from resampling uploaders, and the baseline of always guessing the most
common province of the other folds (see tools/scoring.py), for all photos and for the photos where
it is at least SURE sure. Run from model-server/:
    .venv\\Scripts\\python -m tools.train_province_probe
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.append(str(ROOT / "tools"))   # photo_split and scoring, shared with the photo tools
import photo_split  # noqa: E402
import scoring  # noqa: E402

FEATURE_CACHE = ROOT / "data" / "cache" / "clip-features"
LAMBDA = 1e-3
STEPS = 300
LEARNING_RATE = 2.0
SURE = 0.7


def fit(X: np.ndarray, y: np.ndarray, n_classes: int, lam: float = LAMBDA, steps: int = STEPS,
        lr: float = LEARNING_RATE) -> tuple[np.ndarray, np.ndarray]:
    """Softmax regression with an L2 penalty, by gradient descent. Returns (W, b)."""
    W = np.zeros((X.shape[1], n_classes))
    b = np.zeros(n_classes)
    Y = np.eye(n_classes)[y]
    for _ in range(steps):
        z = X @ W + b
        z -= z.max(1, keepdims=True)
        p = np.exp(z)
        p /= p.sum(1, keepdims=True)
        g = p - Y
        W -= lr * (X.T @ g / len(y) + lam * W)
        b -= lr * g.mean(0)
    return W, b


def cross_validate(X: np.ndarray, provinces: list[str], folds: list[int]) -> list[tuple[str, float, str]]:
    """For every photo (a row of X), what a classifier fitted only on the other folds says: (its
    province, how sure it is from 0 to 1, the most common province of those other folds).
    Raises ValueError if there are fewer than two folds."""
    if len(set(folds)) < 2:
        raise ValueError("cross-validation needs photos in at least two folds")
    fold, out = np.array(folds), [None] * len(provinces)
    for f in sorted(set(folds)):
        rest = [p for p, g in zip(provinces, folds) if g != f]
        classes = sorted(set(rest))
        W, b = fit(X[fold != f], np.array([classes.index(p) for p in rest]), len(classes))
        common = max(classes, key=rest.count)
        for i in np.flatnonzero(fold == f):
            z = X[i] @ W + b
            p = np.exp(z - z.max())
            p /= p.sum()
            out[i] = (classes[int(p.argmax())], float(p.max()), common)
    return out


def _rows(path: Path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def cached_features(image: Path, cache: Path, model: str, compute) -> list[float]:
    """compute(image), remembered in cache/<model>/<SHA-256 of the image bytes>.json, so the slow CLIP
    pass runs once per image and model. The image itself is not stored."""
    file = Path(cache) / model.replace("/", "--") / (hashlib.sha256(Path(image).read_bytes()).hexdigest() + ".json")
    if file.is_file():
        return json.loads(file.read_text(encoding="utf-8"))
    features = [float(x) for x in compute(image)]
    file.parent.mkdir(parents=True, exist_ok=True)
    part = file.with_suffix(".part")
    part.write_text(json.dumps(features), encoding="utf-8")
    part.replace(file)
    return features


def report(name: str, rows: list[tuple[str, str, tuple[str, float, str]]]) -> list[str]:
    """tools/scoring.py's lines for (true province, uploader, cross_validate's answer) rows."""
    return scoring.lines(name, scoring.score([scoring.Item(t, u, g[0] == t, g[2] == t) for t, u, g in rows]))


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Cross-validate and train the province classifier.")
    parser.add_argument("--photos", type=Path, default=ROOT / "data" / "photos")
    parser.add_argument("--out", type=Path, default=None, help="default: PROVINCE_PROBE_FILE")
    parser.add_argument("--no-save", action="store_true", help="only cross-validate; leave the saved classifier alone")
    args = parser.parse_args(argv)

    from PIL import Image

    from app.clip_scorer import ClipScorer
    from app.config import load_settings
    from app.province_probe import ProvinceProbe

    settings = load_settings()
    photos = _rows(args.photos / "photos.csv")
    truth = _rows(args.photos / "ground-truth.csv")
    province = {t["id"]: t["province"] for t in truth}
    fold_of = photo_split.folds(photos, truth)
    rows = [r for r in photos if r["id"] in fold_of]
    provinces = [province[r["id"]] for r in rows]
    uploaders = [photo_split.uploader_key(r["author"]) or r["id"] for r in rows]
    print(f"{len(rows)} non-test photos from {len(set(uploaders))} uploaders in {photo_split.FOLDS} folds of "
          + ", ".join(str(list(fold_of.values()).count(f)) for f in range(photo_split.FOLDS)))

    clip = None

    def compute(image):
        nonlocal clip
        clip = clip or ClipScorer(settings.clip_model)   # loaded only if a photo is not cached yet
        with Image.open(image) as img:
            return clip.image_features(img.convert("RGB"))

    features = []
    for i, r in enumerate(rows):
        features.append(cached_features(args.photos / r["file"], FEATURE_CACHE, settings.clip_model, compute))
        if i % 50 == 49:
            print(f"  features {i + 1}/{len(rows)}", flush=True)
    X = np.array(features)

    answers = list(zip(provinces, uploaders, cross_validate(X, provinces, [fold_of[r["id"]] for r in rows])))
    for line in (report("province, all photos", answers)
                 + report(f"province, when at least {SURE:.0%} sure", [a for a in answers if a[2][1] >= SURE])):
        print(line)
    for name in sorted(set(provinces)):
        mine = [a for a in answers if a[0] == name]
        print(f"  {name}: {sum(a[2][0] == name for a in mine)} of {len(mine)}")

    if not args.no_save:
        classes = sorted(set(provinces))
        W, b = fit(X, np.array([classes.index(p) for p in provinces]), len(classes))
        out = args.out or settings.province_probe_file
        ProvinceProbe(classes, W.tolist(), b.tolist(), settings.clip_model,
                      {"trained_on": len(rows), "lambda": LAMBDA,
                       "split": "all non-test photos; scored by cross-validation grouped by uploader"}).save(out)
        print(f"wrote {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
