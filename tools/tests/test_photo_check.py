"""Tests for photo_check.py, with a fake scene scorer (no model server).

Partitions:
  metadata     NASA astronaut photo by file name | by credit | ordinary Wikimedia photo | Mapillary photo
  scene        ground-level share exactly at the minimum | just below | top reason among reject labels
               | a label missing from the scores
  check        metadata reject never asks the scorer | otherwise the scorer is asked once
  clean        rejected rows leave both CSVs and their files are deleted | every split is checked
               | rejected.csv lists id, split, source, reason | a second run changes nothing
               | dry run changes nothing | a missing image is kept with a warning
  reviewed     listed photo kept by clean and never scored | file with a missing reason, a repeated id or
               no file | the committed list
  scorer       sends the image and every label to /looks-like, returns label -> score
  fetch        a rejected new photo is not kept, its file is deleted, it is never fetched again
"""

import base64
import csv
import io
import json

import pytest

import fetch_photos as fp
import photo_check as pc
from test_fetch_photos import PLACES, FakeWeb, mly

GROUND = pc.GROUND_LABELS
REJECT = list(pc.REJECT_LABELS)


def scores(ground_share, top_reject=None):
    """Scores over every label: ground_share split over the ground labels, the rest on one reject label."""
    out = {label: ground_share / len(GROUND) for label in GROUND}
    rest = 1.0 - ground_share
    for label in REJECT:
        out[label] = 0.0
    out[top_reject or REJECT[0]] = rest
    return out


def row(id_, source="mapillary", split="train", author="someone", page_url="https://www.mapillary.com/x"):
    return {"id": id_, "file": f"{source}/{id_}.jpg", "source": source, "licence": "CC BY-SA 4.0",
            "author": author, "page_url": page_url, "captured": "", "split": split}


class TestMetadata:
    def test_astronaut_photo_by_file_name(self):
        r = row("wikimedia-1", "wikimedia", page_url="https://commons.wikimedia.org/wiki/File:ISS053-E-171551_-_View_of_Earth.jpg")
        assert pc.metadata_reason(r) == "from space"

    def test_astronaut_photo_by_credit(self):
        r = row("wikimedia-2", "wikimedia", author="Earth Science and Remote Sensing Unit, NASA Johnson Space Center")
        assert pc.metadata_reason(r) == "from space"

    def test_ordinary_photos_pass(self):
        assert pc.metadata_reason(row("wikimedia-3", "wikimedia",
                                      page_url="https://commons.wikimedia.org/wiki/File:Mall_Road.jpg")) is None
        assert pc.metadata_reason(row("mapillary-4")) is None


class TestSceneReason:
    def test_ground_share_exactly_at_the_minimum_is_kept(self):
        assert pc.scene_reason(scores(pc.MIN_GROUND_SHARE)) is None

    def test_just_below_the_minimum_is_rejected(self):
        assert pc.scene_reason(scores(pc.MIN_GROUND_SHARE - 0.01)) is not None

    def test_reason_comes_from_the_top_reject_label(self):
        selfie = next(label for label, why in pc.REJECT_LABELS.items() if why == "person")
        assert pc.scene_reason(scores(0.1, selfie)) == "person"

    def test_missing_label_is_an_error(self):
        s = scores(0.9)
        del s[GROUND[0]]
        with pytest.raises(ValueError):
            pc.scene_reason(s)


class FakeScorer:
    def __init__(self, by_name):
        self.by_name, self.asked = by_name, []

    def __call__(self, path):
        self.asked.append(path.name)
        return self.by_name.get(path.name, scores(0.9))


class TestCheck:
    def test_metadata_reject_never_asks_the_scorer(self, tmp_path):
        scorer = FakeScorer({})
        r = row("wikimedia-1", "wikimedia", page_url="https://x/File:ISS031-E-9933_-_View_of_Earth.jpg")
        assert pc.check(r, tmp_path / "w.jpg", scorer) == "from space"
        assert scorer.asked == []

    def test_otherwise_the_scorer_decides(self, tmp_path):
        scorer = FakeScorer({"a.jpg": scores(0.2, REJECT[0])})
        assert pc.check(row("mapillary-1"), tmp_path / "a.jpg", scorer) == pc.REJECT_LABELS[REJECT[0]]
        assert pc.check(row("mapillary-2"), tmp_path / "b.jpg", scorer) is None
        assert scorer.asked == ["a.jpg", "b.jpg"]


def photo_set(tmp_path, rows):
    out = tmp_path / "photos"
    for r in rows:
        (out / r["file"]).parent.mkdir(parents=True, exist_ok=True)
        (out / r["file"]).write_bytes(b"\xff\xd8 fake")
    fp._write_csv(out / "photos.csv", fp.MANIFEST_COLUMNS, rows)
    fp._write_csv(out / "ground-truth.csv", fp.TRUTH_COLUMNS,
                  [{"id": r["id"], "lat": 31.5, "lon": 74.3, "province": "Punjab", "district": "Lahore",
                    "point": "Lahore|Lahore", "sequence": ""} for r in rows])
    return out


def read(path):
    return list(csv.DictReader(open(path, encoding="utf-8")))


class TestReviewed:
    HEADER = "id,file,reason\n"

    def listed(self, tmp_path, text):
        f = tmp_path / "reviewed.csv"
        f.write_text(self.HEADER + text, encoding="utf-8")
        return pc.reviewed(f)

    def test_reads_id_and_reason(self, tmp_path):
        assert self.listed(tmp_path, 'x-1,a.jpg,"a bridge, seen from its end"\n') == {"x-1": "a bridge, seen from its end"}

    def test_no_file_means_nothing_is_listed(self, tmp_path):
        assert pc.reviewed(tmp_path / "none.csv") == {}

    @pytest.mark.parametrize("text", ["x-1,a.jpg,\n", "x-1,a.jpg,  \n", ",a.jpg,why\n", "x-1,a.jpg,why\nx-1,b.jpg,why\n"])
    def test_a_missing_reason_or_id_or_a_repeat_is_an_error(self, tmp_path, text):
        with pytest.raises(ValueError):
            self.listed(tmp_path, text)

    def test_the_committed_list_has_the_six_reviewed_photos(self):
        rows = read(pc.REVIEWED_FILE)
        assert [r["file"] for r in rows] == ["P1_01.jpg", "P1_11.jpg", "P1_13.jpg", "P2_05.jpg", "P2_11.jpg", "P3_03.jpg"]
        assert len(pc.reviewed()) == 6

    def test_clean_keeps_a_listed_photo_without_scoring_it(self, tmp_path):
        out = photo_set(tmp_path, [row("mapillary-1"), row("mapillary-2")])
        scorer = FakeScorer({"mapillary-1.jpg": scores(0.1), "mapillary-2.jpg": scores(0.1)})
        pc.clean(out, scorer, log=lambda *_: None, allowed={"mapillary-1": "a street"})
        assert [r["id"] for r in read(out / "photos.csv")] == ["mapillary-1"]
        assert scorer.asked == ["mapillary-2.jpg"]


class TestClean:
    def setup_rows(self):
        selfie = next(label for label, why in pc.REJECT_LABELS.items() if why == "person")
        rows = [row("mapillary-1"), row("mapillary-2", split="test"), row("mapillary-3"),
                row("wikimedia-4", "wikimedia", page_url="https://x/File:ISS042-E-46674_-_View_of_Earth.jpg")]
        scorer = FakeScorer({"mapillary-2.jpg": scores(0.1, selfie)})
        return rows, scorer

    def test_rejected_rows_leave_both_csvs_and_their_files_go(self, tmp_path):
        rows, scorer = self.setup_rows()
        out = photo_set(tmp_path, rows)
        summary = pc.clean(out, scorer, log=lambda *_: None)
        assert [r["id"] for r in read(out / "photos.csv")] == ["mapillary-1", "mapillary-3"]
        assert [r["id"] for r in read(out / "ground-truth.csv")] == ["mapillary-1", "mapillary-3"]
        assert not (out / "mapillary" / "mapillary-2.jpg").exists()
        assert not (out / "wikimedia" / "wikimedia-4.jpg").exists()
        assert (out / "mapillary" / "mapillary-1.jpg").exists()
        assert summary.rejected == {"person": 1, "from space": 1}

    def test_every_split_is_checked_and_listed(self, tmp_path):
        rows, scorer = self.setup_rows()
        out = photo_set(tmp_path, rows)
        pc.clean(out, scorer, log=lambda *_: None)
        rejected = read(out / "rejected.csv")
        assert [(r["id"], r["split"], r["source"], r["reason"]) for r in rejected] == [
            ("mapillary-2", "test", "mapillary", "person"), ("wikimedia-4", "train", "wikimedia", "from space")]

    def test_second_run_changes_nothing(self, tmp_path):
        rows, scorer = self.setup_rows()
        out = photo_set(tmp_path, rows)
        pc.clean(out, scorer, log=lambda *_: None)
        before = [(out / f).read_text(encoding="utf-8") for f in ("photos.csv", "ground-truth.csv", "rejected.csv")]
        summary = pc.clean(out, scorer, log=lambda *_: None)
        after = [(out / f).read_text(encoding="utf-8") for f in ("photos.csv", "ground-truth.csv", "rejected.csv")]
        assert before == after and summary.rejected == {}

    def test_dry_run_changes_nothing_but_reports(self, tmp_path):
        rows, scorer = self.setup_rows()
        out = photo_set(tmp_path, rows)
        before = (out / "photos.csv").read_text(encoding="utf-8")
        summary = pc.clean(out, scorer, dry_run=True, log=lambda *_: None)
        assert (out / "photos.csv").read_text(encoding="utf-8") == before
        assert not (out / "rejected.csv").exists()
        assert (out / "mapillary" / "mapillary-2.jpg").exists()
        assert summary.rejected == {"person": 1, "from space": 1}
        assert [d.id for d in summary.decisions if d.reason] == ["mapillary-2", "wikimedia-4"]

    def test_missing_image_is_kept_with_a_warning(self, tmp_path):
        out = photo_set(tmp_path, [row("mapillary-1")])
        (out / "mapillary" / "mapillary-1.jpg").unlink()
        warnings = []
        pc.clean(out, FakeScorer({}), log=warnings.append)
        assert [r["id"] for r in read(out / "photos.csv")] == ["mapillary-1"]
        assert any("mapillary-1" in w for w in warnings)


class TestScorer:
    def test_sends_image_and_every_label_and_reads_scores(self, tmp_path, monkeypatch):
        img = tmp_path / "a.jpg"
        img.write_bytes(b"\xff\xd8 fake")
        sent = {}

        def fake_urlopen(req, timeout):
            sent["url"], sent["body"] = req.full_url, json.loads(req.data)
            reply = [{"label": label, "score": 1.0 / len(pc.ALL_LABELS)} for label in pc.ALL_LABELS]
            return io.BytesIO(json.dumps(reply).encode())

        monkeypatch.setattr(pc.urllib.request, "urlopen", fake_urlopen)
        got = pc.ModelServerScorer("http://127.0.0.1:8765")(img)
        assert sent["url"] == "http://127.0.0.1:8765/looks-like"
        assert sent["body"]["labels"] == pc.ALL_LABELS
        assert base64.b64decode(sent["body"]["image"]) == b"\xff\xd8 fake"
        assert set(got) == set(pc.ALL_LABELS)


def square(lon0, lat0, lon1, lat1):
    return {"type": "Polygon", "coordinates": [[[lon0, lat0], [lon1, lat0], [lon1, lat1], [lon0, lat1], [lon0, lat0]]]}


class TestFetchChecks:
    def setup_data(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        places = [p for p in PLACES if p["name"] in ("Pakistan", "Punjab", "Lahore")]
        (tmp_path / "places.json").write_text(json.dumps(places), encoding="utf-8")
        (tmp_path / "towns.json").write_text("[]", encoding="utf-8")

    def test_rejected_new_photo_is_dropped_and_never_fetched_again(self, tmp_path):
        self.setup_data(tmp_path)
        web = FakeWeb([mly("1", "S1"), mly("2", "S2")], {})
        out = tmp_path / "photos"
        asked = []

        def check(r, path):
            asked.append(r["id"])
            return "person" if r["id"] == "mapillary-2" else None

        fp.run(tmp_path, out, web, per_district_points=1, mapillary_per_point=2, wikimedia_per_district=0,
               sources=("mapillary",), progress=False, check=check)
        assert [r["id"] for r in read(out / "photos.csv")] == ["mapillary-1"]
        assert not (out / "mapillary" / "mapillary-2.jpg").exists()
        assert [(r["id"], r["reason"]) for r in read(out / "rejected.csv")] == [("mapillary-2", "person")]

        web2 = FakeWeb([mly("2", "S9")], {})
        fp.run(tmp_path, out, web2, per_district_points=1, mapillary_per_point=2, wikimedia_per_district=0,
               sources=("mapillary",), progress=False, check=check)
        assert web2.downloads == []
        assert asked == ["mapillary-1", "mapillary-2"]


def test_a_rejected_list_write_refused_for_a_moment_is_tried_again(tmp_path, monkeypatch):
    real, calls = pc.os.replace, []

    def flaky(src, dst):
        calls.append(dst)
        if len(calls) < 2:
            raise PermissionError(5, "Access is denied")
        real(src, dst)

    monkeypatch.setattr(pc.os, "replace", flaky)
    monkeypatch.setattr(pc.time, "sleep", lambda s: None)
    pc.add_rejected(tmp_path, [{"id": "x", "split": "train", "source": "mapillary", "reason": "person",
                                "ground_share": ""}])
    assert pc.rejected_ids(tmp_path) == {"x"}
