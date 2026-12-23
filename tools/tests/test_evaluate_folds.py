"""Tests for evaluate_folds.py: hand-written result rows, no model server and no Java.

Partitions:
  folder    only that fold's train photos, with files the evaluator can still find | test and
            sign-label photos never appear | truth only for those photos
  summary   LOCKED and PARTIAL count as answers, UNKNOWN and REFUSED don't | top-1 and top-3 | no best
            guess is a miss | photos with a warning are counted
  cut-offs  one per fold, in order | the wrong number | none
"""

import csv

import pytest

import evaluate_folds as ef


def photo(id_, split="train", author=None):
    return {"id": id_, "file": f"x/{id_}.jpg", "source": "mapillary", "licence": "", "author": author or id_,
            "page_url": "", "captured": "", "split": split}


def truth(id_, province="Punjab", district="Lahore"):
    return {"id": id_, "lat": "31.5", "lon": "74.3", "province": province, "district": district,
            "point": id_, "sequence": "", "precision": "gps"}


def result(id_, status, right="", provinces="", districts="", warnings="0", province="Punjab", district="Lahore"):
    return {"id": id_, "status": status, "province_right": right, "true_province": province, "true_district": district,
            "guess_provinces": provinces, "guess_districts": districts, "warnings": warnings}


class TestFoldFolder:
    def test_holds_only_that_folds_photos(self, tmp_path):
        photos = [photo("a"), photo("b"), photo("t", "test"), photo("s", "sign-label")]
        out = tmp_path / "f0"
        ef.write_fold(out, tmp_path / "photos", photos, [truth(p["id"]) for p in photos], {"a": 0, "b": 1}, 0)
        got = list(csv.DictReader(open(out / "photos.csv", encoding="utf-8")))
        assert [p["id"] for p in got] == ["a"]
        assert (out / got[0]["file"]).resolve() == (tmp_path / "photos" / "x" / "a.jpg").resolve()
        assert [t["id"] for t in csv.DictReader(open(out / "ground-truth.csv", encoding="utf-8"))] == ["a"]


class TestSummary:
    ROWS = [result("a", "LOCKED", "true", "Punjab", "Lahore"),
            result("b", "PARTIAL", "false", "Sindh;Punjab", "Karachi;Kasur;Lahore"),
            result("c", "UNKNOWN", "", "Sindh;Balochistan;Khyber Pakhtunkhwa", "", "1"),
            result("d", "REFUSED", "", "", "", "0", "Sindh", "Karachi")]

    def lines(self):
        return ef.summary(self.ROWS, {i: i for i in "abcd"})

    def test_answers(self):
        text = "\n".join(self.lines())
        assert "LOCKED 1, PARTIAL 1, UNKNOWN 1, REFUSED 1" in text
        assert "got an answer: 2 of 4 (50%)" in text and "right province among the answers: 1 of 2 (50%)" in text
        assert "photos with a warning: 1 of 4" in text

    def test_best_guesses(self):
        text = "\n".join(self.lines())
        assert "answered with the right province: 1 of 4 (25%)" in text
        assert "best guess, province top-1: 1 of 4 (25%)" in text
        assert "best guess, province top-3: 2 of 4 (50%)" in text
        assert "best guess, district top-1: 1 of 4 (25%)" in text
        assert "best guess, district top-3: 2 of 4 (50%)" in text
        assert "always guessing the most common province: 3 of 4 (75%)" in text


class TestCutOffs:
    def test_one_per_fold(self):
        assert ef.cut_offs("0.83,0.84, 0.82,0.78,0.86") == [0.83, 0.84, 0.82, 0.78, 0.86]

    @pytest.mark.parametrize("text", ["", "0.8", "0.8,0.8,0.8,0.8,x", "0.8,0.8,0.8,0.8,1.2"])
    def test_anything_else_is_refused(self, text):
        with pytest.raises(ValueError):
            ef.cut_offs(text)
