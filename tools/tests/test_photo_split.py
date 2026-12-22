"""Tests for photo_split.py, on small hand-written rows.

Partitions:
  uploader key   case and spaces ignored | no name gives no key
  split          an uploader already in the set is train | new uploaders: stable, about 20% each to
                 validation and test
  cap            at most N per uploader, the same photos every time | rows without an uploader dropped
  problems       none | an uploader in two splits | a sequence in two splits | a sample point in two
                 splits | an empty sequence is not a shared sequence
  summary        photos and uploaders per province per split
  prepare        the old test set retired | the rest all train | capped | the reasons recorded
  real set       the photo set in data/photos, if it is there, has no uploader, sequence or sample
                 point in two splits
"""

import csv
from pathlib import Path

import pytest

import photo_split as ps

ROOT = Path(__file__).resolve().parents[2]


def photo(id_, author, split, source="mapillary"):
    return {"id": id_, "file": f"{source}/{id_}.jpg", "source": source, "licence": "CC BY-SA 4.0",
            "author": author, "page_url": "", "captured": "", "split": split}


def truth(id_, province="Punjab", point="Lahore|Lahore", sequence=""):
    return {"id": id_, "lat": "31.5", "lon": "74.3", "province": province, "district": "Lahore",
            "point": point, "sequence": sequence}


class TestUploaderKey:
    def test_case_and_spaces_are_ignored(self):
        assert ps.uploader_key("  Road  Roid ") == ps.uploader_key("road roid")

    def test_no_name_gives_no_key(self):
        assert ps.uploader_key("") is None
        assert ps.uploader_key("   ") is None


class TestSplitOfUploader:
    def test_an_uploader_already_in_the_set_is_train(self):
        assert ps.split_of_uploader("roadroid", {"roadroid"}) == "train"

    def test_new_uploaders_are_stable_and_about_a_fifth_each(self):
        splits = [ps.split_of_uploader(f"user{i}", set()) for i in range(2000)]
        assert splits == [ps.split_of_uploader(f"user{i}", set()) for i in range(2000)]
        assert set(splits) == {"train", "validation", "test"}
        assert 320 < splits.count("validation") < 480
        assert 320 < splits.count("test") < 480


class TestCap:
    def test_at_most_n_per_uploader_and_stable(self):
        rows = [photo(f"a{i}", "Ann", "train") for i in range(15)] + [photo("b1", "Bob", "train")]
        kept, dropped = ps.cap(rows, 10)
        assert sum(r["author"] == "Ann" for r in kept) == 10
        assert sum(r["author"] == "Ann" for r in dropped) == 5
        assert any(r["id"] == "b1" for r in kept)
        again, _ = ps.cap(list(reversed(rows)), 10)
        assert {r["id"] for r in again} == {r["id"] for r in kept}   # the same photos whatever the order

    def test_rows_without_an_uploader_are_dropped(self):
        kept, dropped = ps.cap([photo("x", "", "train")], 10)
        assert kept == [] and [r["id"] for r in dropped] == ["x"]


class TestProblems:
    def test_none(self):
        photos = [photo("1", "Ann", "train"), photo("2", "Bob", "test")]
        truths = [truth("1", point="P1", sequence="s1"), truth("2", point="P2", sequence="s2")]
        assert ps.problems(photos, truths) == []

    def test_an_uploader_in_two_splits(self):
        photos = [photo("1", "Ann", "train"), photo("2", " ann ", "validation")]
        truths = [truth("1", point="P1"), truth("2", point="P2")]
        assert any("uploader" in p and "ann" in p for p in ps.problems(photos, truths))

    def test_a_sequence_in_two_splits(self):
        photos = [photo("1", "Ann", "train"), photo("2", "Bob", "test")]
        truths = [truth("1", point="P1", sequence="s1"), truth("2", point="P2", sequence="s1")]
        assert any("sequence" in p and "s1" in p for p in ps.problems(photos, truths))

    def test_a_sample_point_in_two_splits(self):
        photos = [photo("1", "Ann", "train"), photo("2", "Bob", "test")]
        truths = [truth("1", point="Lahore|Muridke"), truth("2", point="Lahore|Muridke")]
        assert any("sample point" in p and "Muridke" in p for p in ps.problems(photos, truths))

    def test_empty_sequences_are_not_shared(self):
        photos = [photo("1", "Ann", "train", "wikimedia"), photo("2", "Bob", "test", "wikimedia")]
        truths = [truth("1", point="P1"), truth("2", point="P2")]
        assert ps.problems(photos, truths) == []


class TestSummary:
    def test_photos_and_uploaders_per_province_per_split(self):
        photos = [photo("1", "Ann", "train"), photo("2", "Ann", "train"), photo("3", "Bob", "test")]
        truths = [truth("1"), truth("2", point="P2"), truth("3", province="Sindh", point="P3")]
        s = ps.summary(photos, truths)
        assert s["Punjab"]["train"] == (2, 1)
        assert s["Sindh"]["test"] == (1, 1)
        assert s["Sindh"]["train"] == (0, 0)


class TestPrepare:
    def test_retires_the_old_test_set_makes_the_rest_train_and_caps(self):
        photos = ([photo(f"a{i}", "Ann", "train") for i in range(12)] + [photo("b1", "Bob", "test"),
                  photo("c1", "Cat", "train")])
        kept, dropped, train_only = ps.prepare(photos, cap=10)
        assert {r["split"] for r in kept} == {"train"}
        assert sum(r["author"] == "Ann" for r in kept) == 10
        assert not any(r["id"] == "b1" for r in kept)
        reasons = {r["id"]: r["reason"] for r in dropped}
        assert reasons["b1"].startswith("old test set retired")
        assert sum(v.startswith("over the cap") for v in reasons.values()) == 2
        assert train_only == {"ann", "bob", "cat"}   # every uploader in the old set, the retired test set's too


def test_the_real_photo_set_has_no_uploader_sequence_or_point_in_two_splits():
    folder = ROOT / "data" / "photos"
    if not (folder / "photos.csv").exists():
        pytest.skip("no photo set in data/photos (it is never committed)")
    photos = list(csv.DictReader(open(folder / "photos.csv", encoding="utf-8")))
    truths = list(csv.DictReader(open(folder / "ground-truth.csv", encoding="utf-8")))
    assert ps.problems(photos, truths) == []
