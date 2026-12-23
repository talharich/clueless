"""Rebuilds the photo set so that no uploader, capture sequence or sample point is in two splits
(see photo_split.py), then fetches more photos from new uploaders.

First run only (when TRAIN_ONLY_FILE is not there yet):
  - the old test set is retired: it was split by sample point only, and 41 of its 45 photos shared
    an uploader with the training photos, so it can no longer measure anything fairly;
  - every remaining photo goes to train, and every uploader of the old set (test included) is
    train-only from now on, listed in TRAIN_ONLY_FILE;
  - at most photo_split.MAX_PER_UPLOADER photos per uploader are kept.
  Dropped photos are listed in rejected.csv with the reason, and their files are deleted.
Every run: fetch_photos.run with the uploader split and the cap (and the ground-level photo check
when given). The run ends with an error if any uploader, sequence or sample point is in two splits.

Run:  python rebuild_photos.py [--points-per-district 8] [--mapillary 3] [--wikimedia 6]
      (needs the model server for the photo check, like fetch_photos.py)
"""

from __future__ import annotations

import argparse
import csv
import sys
from pathlib import Path

import fetch_photos as fp
import photo_check
import photo_split as ps

ROOT = Path(__file__).resolve().parent.parent
TRAIN_ONLY_FILE = "train-only-uploaders.txt"


def _read(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def prepare(out_dir: Path, log=print) -> set[str]:
    """Prepares the existing set once (see the module comment); returns the train-only uploaders."""
    marker = out_dir / TRAIN_ONLY_FILE
    if marker.exists():
        return set(marker.read_text(encoding="utf-8").split("\n")) - {""}
    photos = _read(out_dir / "photos.csv")
    truth = _read(out_dir / "ground-truth.csv")
    kept, dropped, train_only = ps.prepare(photos)
    kept_ids = {r["id"] for r in kept}
    fp._write_csv(out_dir / "photos.csv", fp.MANIFEST_COLUMNS, kept)
    fp._write_csv(out_dir / "ground-truth.csv", fp.TRUTH_COLUMNS, [t for t in truth if t["id"] in kept_ids])
    photo_check.add_rejected(out_dir, [{"id": r["id"], "split": r["split"], "source": r["source"],
                                        "reason": r["reason"], "ground_share": ""} for r in dropped])
    for r in dropped:
        (out_dir / r["file"]).unlink(missing_ok=True)
    marker.write_text("\n".join(sorted(train_only)) + "\n", encoding="utf-8")
    log(f"prepared the old set: kept {len(kept)}, retired {sum(r['split'] == 'test' for r in dropped)} old test "
        f"photos, dropped {sum(r['split'] != 'test' for r in dropped)} over the cap; "
        f"{len(train_only)} uploaders are train-only")
    return train_only


def drop_validation(out_dir: Path) -> int:
    """Moves the photos of the old fixed validation split to train (scores now come from
    cross-validation, see photo_split.folds) and returns how many there were. Test is not touched."""
    photos = _read(Path(out_dir) / "photos.csv")
    old = [r for r in photos if r["split"] == "validation"]
    for r in old:
        r["split"] = "train"
    if old:
        fp._write_csv(Path(out_dir) / "photos.csv", fp.MANIFEST_COLUMNS, photos)
    return len(old)


def rebuild(out_dir: Path, data_dir: Path, web, check, sources, points_per_district: int, mapillary_per_point: int,
            wikimedia_per_district: int, token: str = "", progress: bool = True, log=print,
            wikimedia_points_per_district: int = 1) -> list[str]:
    """Prepares (first run only), fetches, and returns the split problems (empty when all is well)."""
    out_dir = Path(out_dir)
    drop_validation(out_dir)
    train_only = prepare(out_dir, log)
    fp.run(data_dir, out_dir, web, points_per_district, mapillary_per_point, wikimedia_per_district, sources, token,
           progress=progress, log=log, check=check,
           uploader_split=lambda key: ps.split_of_uploader(key, train_only), max_per_uploader=ps.MAX_PER_UPLOADER,
           wikimedia_points_per_district=wikimedia_points_per_district)
    return ps.problems(_read(out_dir / "photos.csv"), _read(out_dir / "ground-truth.csv"))


def wikimedia_reachable(web) -> bool:
    """True if Wikimedia Commons answers a small query."""
    try:
        web.json(fp.WIKIMEDIA_URL, {"action": "query", "format": "json", "meta": "siteinfo"})
        return True
    except Exception:
        return False


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Rebuild the photo set split by uploader.")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--out-dir", type=Path, default=ROOT / "data" / "photos")
    parser.add_argument("--points-per-district", type=int, default=8)
    parser.add_argument("--mapillary", type=int, default=3, help="photos kept per sample point")
    parser.add_argument("--wikimedia", type=int, default=6, help="photos kept per Wikimedia search")
    parser.add_argument("--wikimedia-points", type=int, default=1,
                        help="sample points per district where Wikimedia is searched (each search takes about 10 s)")
    parser.add_argument("--model-server", default=photo_check.DEFAULT_SERVER)
    parser.add_argument("--no-progress", action="store_true")
    parser.add_argument("--no-fetch", action="store_true",
                        help="only move the old validation photos to train and print the counts")
    args = parser.parse_args(argv)
    if args.no_fetch:
        print(f"moved {drop_validation(args.out_dir)} validation photos to train")
        return report(args.out_dir)
    web = fp.Web()
    token = fp.mapillary_token()
    sources = tuple(s for s, ok in (("mapillary", bool(token)), ("wikimedia", wikimedia_reachable(web))) if ok)
    print(f"sources: {', '.join(sources) or 'none'}"
          + ("" if "wikimedia" in sources else " (Wikimedia Commons did not answer: skipped)"))
    scorer = photo_check.ModelServerScorer(args.model_server)
    rebuild(args.out_dir, args.data_dir, web, lambda row, path: photo_check.check(row, path, scorer),
            sources, args.points_per_district, args.mapillary, args.wikimedia, token,
            progress=not args.no_progress, wikimedia_points_per_district=args.wikimedia_points)
    return report(args.out_dir)


def report(out_dir: Path) -> int:
    """Prints photos and uploaders per province and split; returns 1 if anything is in two splits."""
    photos, truth = _read(out_dir / "photos.csv"), _read(out_dir / "ground-truth.csv")
    problems = ps.problems(photos, truth)
    print("photos / uploaders per province and split:")
    print(f"  {'province':30} {'train':>12} {'test':>12}")
    for prov, by_split in ps.summary(photos, truth).items():
        print(f"  {prov:30} " + " ".join(f"{by_split[s][0]:>5} / {by_split[s][1]:<4}" for s in ps.SPLITS))
    if problems:
        print("in two splits (this must be fixed):")
        for p in problems:
            print("  " + p)
        return 1
    print("no uploader, sequence or sample point is in two splits")
    return 0


if __name__ == "__main__":
    sys.exit(main())
