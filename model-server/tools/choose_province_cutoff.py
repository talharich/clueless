"""Chooses how sure StreetCLIP must be before its province guess becomes a clue, and scores it.

The rule, fixed before any cut-off was computed: the lowest cut-off, in steps of 0.01, from which
at least TARGET of the answers are right at that cut-off and at every higher one that still has
AT_LEAST answers.

- Scored by cross-validation: the non-test photos are cut into the usual folds, which keep uploaders,
  capture sequences and sample points together (tools/photo_split.py). Each fold's photos are
  answered with a cut-off chosen on the other folds only, so the printed figures are for photos that
  had no say in their own cut-off. StreetCLIP itself is never trained on any of them.
- The cut-off to use in the app is then chosen the same way on all the non-test photos.
- The test photos are never looked at.

Prints right / total, the average over provinces, 95% ranges from resampling uploaders and the
most-common baseline (tools/scoring.py). StreetCLIP's scores are kept in data/cache/. Run from
model-server/:
    .venv\\Scripts\\python -m tools.choose_province_cutoff
"""

from __future__ import annotations

import csv
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.append(str(ROOT / "tools"))   # photo_split and scoring, shared with the photo tools
import photo_split  # noqa: E402
import scoring  # noqa: E402

from app.streetclip import LABELS, PROVINCES  # noqa: E402
from tools.train_province_probe import FEATURE_CACHE, cached_features  # noqa: E402

TARGET = 0.80
AT_LEAST = 30
CACHE_NAME = "StreetCLIP-province-logits"


def pick(answers: list[tuple[float, bool]], target: float = TARGET, at_least: int = AT_LEAST) -> float | None:
    """The cut-off for (how sure from 0 to 1, whether right) answers, by the rule in the module
    comment; an answer exactly at the cut-off counts. None if there is no such cut-off."""
    found = None
    for step in range(100, -1, -1):
        cut = step / 100
        kept = [right for sure, right in answers if sure >= cut]
        if len(kept) < at_least:
            continue
        if sum(kept) < target * len(kept) - 1e-9:
            break
        found = cut
    return found


def held_out(answers: list[tuple[float, bool]], folds: list[int], target: float = TARGET,
             at_least: int = AT_LEAST) -> dict[int, float | None]:
    """For every fold, the cut-off picked from the answers in the other folds only."""
    return {f: pick([a for a, g in zip(answers, folds) if g != f], target, at_least) for f in sorted(set(folds))}


def _rows(path: Path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    from PIL import Image

    from app.clip_scorer import ClipScorer
    from app.config import load_settings
    from app.main import softmax

    folder = ROOT / "data" / "photos"
    photos, truth = _rows(folder / "photos.csv"), _rows(folder / "ground-truth.csv")
    province = {t["id"]: t["province"] for t in truth}
    fold_of = photo_split.folds(photos, truth)   # train photos only
    rows = [r for r in photos if r["id"] in fold_of]
    model = None

    def logits(image):
        nonlocal model
        model = model or ClipScorer(str(load_settings().province_model))
        with Image.open(image) as img:
            return model.logits_for(img.convert("RGB"), LABELS)

    guesses = []
    for i, r in enumerate(rows):
        p = softmax(cached_features(folder / r["file"], FEATURE_CACHE, CACHE_NAME, logits))
        guesses.append((PROVINCES[p.index(max(p))], max(p)))
        if i % 50 == 49:
            print(f"  scored {i + 1}/{len(rows)}", flush=True)
    folds = [fold_of[r["id"]] for r in rows]
    right = [g == province[r["id"]] for r, (g, _) in zip(rows, guesses)]
    answers = [(sure, ok) for (_, sure), ok in zip(guesses, right)]

    def items(keep):
        return [scoring.Item(province[r["id"]], photo_split.uploader_key(r["author"]) or r["id"], ok)
                for r, ok, k in zip(rows, right, keep) if k]

    cuts = held_out(answers, folds)
    final = pick(answers)
    given = [cuts[f] is not None and sure >= cuts[f] for f, (sure, _) in zip(folds, answers)]
    print(f"{len(rows)} non-test photos from {len({i.uploader for i in items([True] * len(rows))})} uploaders")
    print("\n".join(scoring.lines("every photo answered", scoring.score(items([True] * len(rows))))))
    print("cut-off per fold, chosen on the other folds: "
          + ", ".join(f"{f}: {'none' if c is None else f'{c:.2f}'}" for f, c in cuts.items()))
    print("\n".join(scoring.lines("cross-validated, sure enough", scoring.score(items(given)))))
    for name in PROVINCES:
        said = [ok for (g, _), ok, k in zip(guesses, right, given) if k and g == name]
        print(f"  said {name}: right {sum(said)} of {len(said)}; photos there {sum(province[r['id']] == name for r in rows)}")
    print("cut-off for the app, chosen on all of them: " + ("none reaches the target" if final is None else f"{final:.2f}"))
    if final is not None:
        kept = [ok for sure, ok in answers if sure >= final]
        print(f"  on the photos it was chosen on: right {sum(kept)} of {len(kept)}, answering {len(kept)} of {len(rows)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
