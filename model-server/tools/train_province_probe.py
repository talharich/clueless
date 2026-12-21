"""Trains the province classifier that /province-scores uses, from the photos fetched by
tools/fetch_photos.py (at the repo root).

- Only "train" photos are used. The test photos are never looked at.
- Of the train photos, the sample points with is_validation_point(point) (about a third) are held
  back: the classifier never sees them, and they are written to data/photos/validation/ so the
  whole system can be tuned on them (clueless evaluate --photos data/photos/validation --split all).
- Features are the CLIP image features the server computes (the same CLIP_MODEL), each scaled to
  length 1. The classifier is a softmax regression with L2 penalty LAMBDA, fitted by plain gradient
  descent; LAMBDA was chosen by leave-one-sample-point-out on the training photos.

Writes data/models/province-probe.json (ignored by git) and prints accuracy on the held-back
validation photos. Run from model-server/:
    .venv\\Scripts\\python -m tools.train_province_probe
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent.parent
LAMBDA = 1e-3
STEPS = 300
LEARNING_RATE = 2.0


def is_validation_point(point: str) -> bool:
    """About one sample point in three is held back for validation; stable across runs."""
    return int(hashlib.sha1(("validation|" + point).encode("utf-8")).hexdigest(), 16) % 3 == 0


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


def _rows(path: Path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def _write(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Train the province classifier on the train photos.")
    parser.add_argument("--photos", type=Path, default=ROOT / "data" / "photos")
    parser.add_argument("--out", type=Path, default=None, help="default: PROVINCE_PROBE_FILE")
    args = parser.parse_args(argv)

    from PIL import Image

    from app.clip_scorer import ClipScorer
    from app.config import load_settings
    from app.province_probe import ProvinceProbe

    settings = load_settings()
    out = args.out or settings.province_probe_file
    photos = [r for r in _rows(args.photos / "photos.csv") if r["split"] == "train"]
    truth = {r["id"]: r for r in _rows(args.photos / "ground-truth.csv")}
    fit_rows = [r for r in photos if not is_validation_point(truth[r["id"]]["point"])]
    val_rows = [r for r in photos if is_validation_point(truth[r["id"]]["point"])]
    print(f"train photos: {len(photos)} ({len(fit_rows)} to fit, {len(val_rows)} held back for validation)")

    clip = ClipScorer(settings.clip_model)

    def features(rows):
        out_ = []
        for i, r in enumerate(rows):
            with Image.open(args.photos / r["file"]) as img:
                out_.append(clip.image_features(img.convert("RGB")))
            if i % 50 == 49:
                print(f"  features {i + 1}/{len(rows)}", flush=True)
        return np.array(out_)

    classes = sorted({truth[r["id"]]["province"] for r in photos})
    X_fit = features(fit_rows)
    y_fit = np.array([classes.index(truth[r["id"]]["province"]) for r in fit_rows])
    W, b = fit(X_fit, y_fit, len(classes))
    probe = ProvinceProbe(classes, W.tolist(), b.tolist(), settings.clip_model,
                          {"trained_on": len(fit_rows), "lambda": LAMBDA,
                           "held_back": "train photos whose sample point is_validation_point"})
    probe.save(out)
    print(f"wrote {out}")

    if val_rows:
        X_val = features(val_rows)
        y_val = [truth[r["id"]]["province"] for r in val_rows]
        right, sure_right, sure = 0, 0, 0
        for x, t in zip(X_val, y_val):
            best, p = max(probe.scores(list(x)), key=lambda s: s[1])
            right += best == t
            if p >= 0.7:
                sure += 1
                sure_right += best == t
        print(f"validation: {right}/{len(val_rows)} right; when at least 70% sure: {sure_right}/{sure}")
        _write(args.photos / "validation" / "photos.csv",
               [{**r, "file": str((args.photos / r["file"]).resolve()).replace("\\", "/")} for r in val_rows])
        _write(args.photos / "validation" / "ground-truth.csv", [truth[r["id"]] for r in val_rows])
        print(f"validation set written to {args.photos / 'validation'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
