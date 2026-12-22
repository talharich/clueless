"""Trains the province classifier that /province-scores uses, from the photos fetched by
tools/fetch_photos.py (at the repo root).

- Fitted on the "train" photos and scored on the "validation" photos; the test photos are never
  looked at. The splits keep uploaders, capture sequences and sample points apart (see
  tools/photo_split.py), so the score is on photos from uploaders the classifier never saw.
- The validation photos are also written to data/photos/validation/ for tuning the whole system
  (clueless evaluate --photos data/photos/validation --split all).
- Features are the CLIP image features the server computes (the same CLIP_MODEL), each scaled to
  length 1. The classifier is a softmax regression with L2 penalty LAMBDA, fitted by plain gradient
  descent; LAMBDA was chosen by leave-one-sample-point-out on the training photos.

Writes data/models/province-probe.json (ignored by git) and prints, on the validation photos:
right out of total, the average over provinces of each province's share right, how often it is
right when at least SURE sure, and the same for always guessing the most common train province. Run from model-server/:
    .venv\\Scripts\\python -m tools.train_province_probe
"""

from __future__ import annotations

import argparse
import csv
import sys
from collections import Counter
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent.parent.parent
LAMBDA = 1e-3
STEPS = 300
LEARNING_RATE = 2.0
SURE = 0.7


def split_rows(photos: list[dict]) -> tuple[list[dict], list[dict]]:
    """(the photos to fit on, the photos to score on): the train and validation splits, in order.
    Test photos are in neither."""
    return [r for r in photos if r["split"] == "train"], [r for r in photos if r["split"] == "validation"]


def score_report(truth: list[str], guess: list[str], confidence: list[float], train_labels: list[str]) -> dict:
    """How the guesses did against the true provinces, and the baseline of always guessing the most
    common province among train_labels. per_province_average is the mean, over the provinces in
    truth, of the share of that province's photos guessed right."""
    def per_province(guesses):
        by = {}
        for t, g in zip(truth, guesses):
            right, n = by.get(t, (0, 0))
            by[t] = (right + (t == g), n + 1)
        return sum(r / n for r, n in by.values()) / len(by) if by else 0.0

    base = Counter(train_labels).most_common(1)[0][0]
    sure = [c >= SURE for c in confidence]
    return {"right": sum(t == g for t, g in zip(truth, guess)), "total": len(truth),
            "per_province_average": per_province(guess),
            "sure_right": sum(s and t == g for s, t, g in zip(sure, truth, guess)), "sure_total": sum(sure),
            "baseline_province": base, "baseline_right": sum(t == base for t in truth),
            "baseline_per_province_average": per_province([base] * len(truth))}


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
    photos = _rows(args.photos / "photos.csv")
    truth = {r["id"]: r for r in _rows(args.photos / "ground-truth.csv")}
    fit_rows, val_rows = split_rows(photos)
    print(f"fitting on {len(fit_rows)} train photos; scoring on {len(val_rows)} validation photos")

    clip = ClipScorer(settings.clip_model)

    def features(rows):
        out_ = []
        for i, r in enumerate(rows):
            with Image.open(args.photos / r["file"]) as img:
                out_.append(clip.image_features(img.convert("RGB")))
            if i % 50 == 49:
                print(f"  features {i + 1}/{len(rows)}", flush=True)
        return np.array(out_)

    classes = sorted({truth[r["id"]]["province"] for r in fit_rows})
    X_fit = features(fit_rows)
    y_fit = np.array([classes.index(truth[r["id"]]["province"]) for r in fit_rows])
    W, b = fit(X_fit, y_fit, len(classes))
    probe = ProvinceProbe(classes, W.tolist(), b.tolist(), settings.clip_model,
                          {"trained_on": len(fit_rows), "lambda": LAMBDA,
                           "split": "train photos; scored on validation photos from other uploaders"})
    probe.save(out)
    print(f"wrote {out}")

    if val_rows:
        X_val = features(val_rows)
        y_val = [truth[r["id"]]["province"] for r in val_rows]
        best = [max(probe.scores(list(x)), key=lambda s: s[1]) for x in X_val]
        r = score_report(y_val, [b[0] for b in best], [b[1] for b in best],
                         [truth[row["id"]]["province"] for row in fit_rows])
        print(f"validation: right {r['right']} of {r['total']}; average over provinces "
              f"{r['per_province_average']:.0%}; when at least {SURE:.0%} sure: {r['sure_right']} of {r['sure_total']}")
        print(f"always guessing {r['baseline_province']}: right {r['baseline_right']} of {r['total']}; "
              f"average over provinces {r['baseline_per_province_average']:.0%}")
        _write(args.photos / "validation" / "photos.csv",
               [{**r, "file": str((args.photos / r["file"]).resolve()).replace("\\", "/")} for r in val_rows])
        _write(args.photos / "validation" / "ground-truth.csv", [truth[r["id"]] for r in val_rows])
        print(f"validation set written to {args.photos / 'validation'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
