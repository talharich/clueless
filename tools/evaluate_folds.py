"""Scores the whole system on the non-test photos by cross-validation: each fold is evaluated with a
looks-like cut-off chosen on the other folds, so no photo had a say in the cut-off used on it.

Give it the cut-offs that model-server/tools/choose_province_cutoff.py prints, fold 0 first. The model
server must be running. Folds keep uploaders, capture sequences and sample points together
(photo_split.py). Test and sign-label photos are never touched.

    .venv\\Scripts\\python evaluate_folds.py 0.83,0.84,0.82,0.78,0.86

Runs `clueless evaluate` once per fold, writes every photo's result to data/eval/folds-results.csv and
prints right / total, the average over provinces, the baseline and 95% ranges (scoring.py).
"""

from __future__ import annotations

import argparse
import csv
import os
import shutil
import subprocess
import sys
from collections import Counter
from pathlib import Path

import photo_split as ps
import scoring

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "data" / "eval" / "train-results.csv"   # where the evaluator writes


def cut_offs(text: str) -> list[float]:
    """The cut-offs in a comma-separated list. Raises ValueError unless there is one from 0 to 1 per fold."""
    out = [float(x) for x in text.split(",")]
    if len(out) != ps.FOLDS or not all(0 <= x <= 1 for x in out):
        raise ValueError(f"need {ps.FOLDS} cut-offs from 0 to 1, got {text!r}")
    return out


def _rows(path: Path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def _write(path: Path, rows: list[dict]) -> None:
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


def write_fold(out: Path, photos_dir: Path, photos: list[dict], truth: list[dict], fold_of: dict[str, int],
               fold: int) -> None:
    """Makes out a photo folder for the evaluator with only this fold's photos. The images stay where
    they are; the file column points to them."""
    out.mkdir(parents=True, exist_ok=True)
    mine = [p for p in photos if fold_of.get(p["id"]) == fold]
    ids = {p["id"] for p in mine}
    _write(out / "photos.csv", [dict(p, file=Path(os.path.relpath(photos_dir / p["file"], out)).as_posix()) for p in mine])
    _write(out / "ground-truth.csv", [t for t in truth if t["id"] in ids])


def summary(rows: list[dict], uploader_of: dict[str, str]) -> list[str]:
    """The evaluator's per-photo rows of all folds together, as plain lines. A photo with no best guess
    counts as a miss."""
    def share(k, n):
        return f"{k} of {n} ({k / n:.0%})" if n else "0 of 0 (-)"

    def scored(name, right):
        return scoring.lines(name, scoring.score([scoring.Item(r["true_province"], uploader_of[r["id"]], bool(right(r)))
                                                  for r in rows]))

    status = Counter(r["status"] for r in rows)
    answered = [r for r in rows if r["status"] in ("LOCKED", "PARTIAL")]
    correct = sum(r["province_right"] == "true" for r in answered)
    out = [f"photos: {len(rows)} by {len({uploader_of[r['id']] for r in rows})} uploaders",
           ", ".join(f"{s} {status[s]}" for s in ("LOCKED", "PARTIAL", "UNKNOWN", "REFUSED")),
           f"photos with a warning: {share(sum(r['warnings'] != '0' for r in rows), len(rows))}",
           f"got an answer: {share(len(answered), len(rows))}",
           f"right province among the answers: {share(correct, len(answered))}"]
    lines = scored("answered with the right province", lambda r: r["province_right"] == "true")
    baseline = lines[1].strip()
    out.append(lines[0])
    for level, truth in (("province", "true_province"), ("district", "true_district")):
        for k in (1, 3):
            out.append(scored(f"best guess, {level} top-{k}",
                              lambda r: r[truth] in r[f"guess_{level}s"].split(";")[:k])[0])
    return out + [baseline]


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Cross-validated evaluation of the whole system.")
    parser.add_argument("cutoffs", type=cut_offs, help="one per fold, comma-separated, fold 0 first")
    parser.add_argument("--model-server", default="http://127.0.0.1:8765")
    args = parser.parse_args()
    folder = ROOT / "data" / "photos"
    photos, truth = _rows(folder / "photos.csv"), _rows(folder / "ground-truth.csv")
    fold_of = ps.folds(photos, truth)
    done = []
    for fold, cut in enumerate(args.cutoffs):
        where = ROOT / "data" / "eval" / "folds" / str(fold)
        write_fold(where, folder, photos, truth, fold_of, fold)
        relative = where.relative_to(ROOT).as_posix()   # no spaces, whatever folder the project is in
        subprocess.run([shutil.which("mvn"), "-o", "-q", "compile", "exec:java",
                        f"-Dexec.args=evaluate --split train --photos {relative} --look-min {cut} --workers 4 "
                        f"--timeout 60 --model-server {args.model_server}"],
                       cwd=ROOT, check=True, stdout=subprocess.DEVNULL)
        done += [dict(r, fold=fold, cut_off=cut) for r in _rows(RESULTS)]
        print(f"fold {fold} done, cut-off {cut:.2f}: {len(done)} of {len(fold_of)} photos", flush=True)
    if {r["id"] for r in done} != set(fold_of):
        raise SystemExit("some photos have no result")
    _write(RESULTS.with_name("folds-results.csv"), done)
    print("\n".join(summary(done, {p["id"]: ps.uploader_key(p["author"]) or p["id"] for p in photos})))
    return 0


if __name__ == "__main__":
    sys.exit(main())
