"""Tests for rebuild_photos.py, with a fake web (no network) and no photo check.

Partitions: first run prepares the old set (retires test, caps, records the reasons, deletes the
files, remembers the train-only uploaders) | new photos are split by uploader | a second run does
not prepare again | the result has nothing in two splits
"""

import csv
import json

import fetch_photos as fp
import photo_split as ps
import rebuild_photos as rb
from test_fetch_photos import PLACES, FakeWeb, mly, square


def read(path):
    return list(csv.DictReader(open(path, encoding="utf-8")))


def old_set(tmp_path):
    adm2 = {"type": "FeatureCollection", "features": [
        {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)}]}
    (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
    places = [p for p in PLACES if p["name"] in ("Pakistan", "Punjab", "Lahore")]
    (tmp_path / "places.json").write_text(json.dumps(places), encoding="utf-8")
    (tmp_path / "towns.json").write_text("[]", encoding="utf-8")
    out = tmp_path / "photos"
    rows = [{"id": f"mapillary-old{i}", "file": f"mapillary/mapillary-old{i}.jpg", "source": "mapillary",
             "licence": "CC BY-SA 4.0", "author": "roadroid", "page_url": "", "captured": "",
             "split": "test" if i == 0 else "train"} for i in range(13)]
    for r in rows:
        (out / r["file"]).parent.mkdir(parents=True, exist_ok=True)
        (out / r["file"]).write_bytes(b"\xff\xd8 fake")
    fp._write_csv(out / "photos.csv", fp.MANIFEST_COLUMNS, rows)
    fp._write_csv(out / "ground-truth.csv", fp.TRUTH_COLUMNS,
                  [{"id": r["id"], "lat": 31.5, "lon": 74.3, "province": "Punjab", "district": "Lahore",
                    "point": f"Lahore|old{i}", "sequence": f"old-seq{i}"} for i, r in enumerate(rows)])
    return out


def new_image(i, user):
    m = mly(f"n{i}", f"seq{i}")
    m["creator"] = {"username": user}
    return m


def test_first_run_prepares_then_fetches_split_by_uploader(tmp_path):
    out = old_set(tmp_path)
    users = [f"newuser{i}" for i in range(12)]
    web = FakeWeb([new_image(i, u) for i, u in enumerate(users)], {})
    rb.rebuild(out, tmp_path, web, check=None, sources=("mapillary",), points_per_district=1,
               mapillary_per_point=12, wikimedia_per_district=0, progress=False, log=lambda *_: None)
    photos, truth = read(out / "photos.csv"), read(out / "ground-truth.csv")
    old = [r for r in photos if r["author"] == "roadroid"]
    assert len(old) == 10 and {r["split"] for r in old} == {"train"}
    reasons = [r["reason"] for r in read(out / "rejected.csv")]
    assert sum(x.startswith("old test set retired") for x in reasons) == 1
    assert sum(x.startswith("over the cap") for x in reasons) == 2
    assert not (out / "mapillary" / "mapillary-old0.jpg").exists()
    assert (out / rb.TRAIN_ONLY_FILE).read_text(encoding="utf-8").split() == ["roadroid"]
    for r in photos:
        if r["author"] != "roadroid":
            assert r["split"] == ps.split_of_uploader(ps.uploader_key(r["author"]), {"roadroid"})
    assert ps.problems(photos, truth) == []


def test_second_run_does_not_prepare_again(tmp_path):
    out = old_set(tmp_path)
    for _ in range(2):
        rb.rebuild(out, tmp_path, FakeWeb([], {}), check=None, sources=("mapillary",), points_per_district=1,
                   mapillary_per_point=1, wikimedia_per_district=0, progress=False, log=lambda *_: None)
    assert len(read(out / "rejected.csv")) == 3
    assert len(read(out / "photos.csv")) == 10


def test_photos_of_the_dropped_validation_split_become_train_and_test_stays(tmp_path):
    out = old_set(tmp_path)
    (out / rb.TRAIN_ONLY_FILE).write_text("roadroid\n", encoding="utf-8")   # already prepared
    rows = read(out / "photos.csv")
    rows[1]["split"] = rows[2]["split"] = "validation"
    fp._write_csv(out / "photos.csv", fp.MANIFEST_COLUMNS, rows)
    assert rb.drop_validation(out) == 2
    after = {r["id"]: r["split"] for r in read(out / "photos.csv")}
    assert after == {r["id"]: "train" if r["split"] == "validation" else r["split"] for r in rows}
    assert list(after.values()).count("test") == 1
    assert rb.drop_validation(out) == 0
