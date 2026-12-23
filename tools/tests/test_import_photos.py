"""Tests for import_photos.py, with a small hand-written place tree, plain-colour images made on
the spot, and fake checks (no model server, no real photos).

Partitions:
  place text   district | town | area with its district | province only | unknown | two districts
               | parts that contradict each other | unknown part beside a district (reported)
               | unknown part beside an area only | province used only to narrow
  location     GPS in the photo | lat/lon in the CSV (exact, rounded, rounded near a district border,
               bad number, half missing) | place text | nothing | outside every district
               | photo GPS first | GPS and text agree | disagree | text unknown beside GPS
  status       no column | ok | ok with a note | leave out | check | label read from the sign, with
               and without "ok" in front
  folder       development | test | dev code not marked | code without a digit | no CSV | two CSVs
               | photo missing | photo not in the CSV | not an image
  checks       ground-level reject | private | the check itself fails: nothing is imported
               | reviewed photo: past the ground-level check, never past the privacy gate
  copy         no metadata left | upright | the original is untouched | the id does not give the name
  cap          at most 10 a person, counting earlier imports | the same photos every time
               | sign-label photos are not counted
  again        a second run adds nothing
  remove       a whole folder | one photo | cached readings go too | unknown code
"""

import csv
import hashlib
import json

import pytest
from PIL import Image

import fetch_photos as fp
import import_photos as ip
import photo_split as ps
from test_fetch_photos import square

PLACES = [
    {"name": "Pakistan", "level": "COUNTRY", "parent": None, "lat": 30, "lon": 70, "aliases": []},
    {"name": "Punjab", "level": "PROVINCE", "parent": "Pakistan", "lat": 31, "lon": 72, "aliases": ["پنجاب"]},
    {"name": "Sindh", "level": "PROVINCE", "parent": "Pakistan", "lat": 25, "lon": 68, "aliases": []},
    {"name": "Lahore", "level": "CITY", "parent": "Punjab", "lat": 31.5, "lon": 74.5, "aliases": ["لاہور"]},
    {"name": "Kasur", "level": "CITY", "parent": "Punjab", "lat": 30.5, "lon": 74.5, "aliases": []},
    {"name": "Karachi", "level": "CITY", "parent": "Sindh", "lat": 24.5, "lon": 67.5, "aliases": []},
    {"name": "Model Town", "level": "AREA", "parent": "Lahore", "lat": 31.48, "lon": 74.32, "aliases": []},
    {"name": "Model Town", "level": "AREA", "parent": "Karachi", "lat": 24.5, "lon": 67.4, "aliases": []},
    {"name": "Gulberg", "level": "AREA", "parent": "Lahore", "lat": 31.5, "lon": 74.35, "aliases": []},
]
TOWNS = [{"name": "Pattoki", "place": "town", "district": "Kasur", "lat": 30.6, "lon": 74.4, "aliases": []}]
SQUARES = {"Lahore": (74, 31, 75, 32), "Kasur": (74, 30, 75, 31), "Karachi": (67, 24, 68, 25)}


@pytest.fixture
def data(tmp_path):
    adm2 = {"type": "FeatureCollection", "features": [
        {"type": "Feature", "properties": {"shapeName": n}, "geometry": square(*s)} for n, s in SQUARES.items()]}
    (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
    (tmp_path / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
    (tmp_path / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
    (tmp_path / "incoming").mkdir()
    (tmp_path / "incoming" / "development.txt").write_text("dev1\n", encoding="utf-8")
    return tmp_path


def image(path, colour=(10, 120, 60), gps=None, size=(40, 20), orientation=None, extra=False):
    path.parent.mkdir(parents=True, exist_ok=True)
    exif = Image.Exif()
    if orientation:
        exif[0x0112] = orientation
    if extra:
        exif[0x0110] = "Some Phone"
        exif.get_ifd(0x8769)[0x9003] = "2024:05:06 07:08:09"
    if gps:
        lat, lon = gps
        ifd = exif.get_ifd(0x8825)
        ifd[1], ifd[3] = "N", "E"
        for tag, v in ((2, lat), (4, lon)):
            d = int(v)
            m = int((v - d) * 60)
            ifd[tag] = (float(d), float(m), round((v - d - m / 60) * 3600, 4))
    Image.new("RGB", size, colour).save(path, "JPEG", exif=exif, comment=b"a note" if extra else b"")


def folder(data, code, rows, columns="file,person,lat,lon,precision,place,status", photos=None):
    """Writes data/incoming/<code> with a CSV of rows and one distinct image per file named."""
    d = data / "incoming" / code
    (d / "photos").mkdir(parents=True)
    (d / "list.csv").write_text("﻿" + columns + "\n" + "\n".join(rows) + "\n", encoding="utf-8")
    for i, r in enumerate(rows):
        name = r.split(",")[0]
        if photos is None or name in photos:
            image(d / "photos" / name, colour=(i * 7 % 256, i * 13 % 256, 90 + i))
    return d


def run(data, code, ground=lambda p: None, private=lambda p: 0.1, allowed=None):
    return ip.import_folder(data / "incoming" / code, data, data / "photos", ground, private, allowed or {})


def read(data, name):
    p = data / "photos" / name
    return list(csv.DictReader(open(p, encoding="utf-8"))) if p.exists() else []


def outcome(report, file):
    return next(r for r in report.rows if r["file"] == file)


class TestPlaceText:
    @pytest.fixture
    def resolve(self):
        return ip.PlaceNames(PLACES, TOWNS)

    @pytest.mark.parametrize("text, district, precision", [
        ("Lahore", "Lahore", "district"), (" lahore , Punjab, Pakistan", "Lahore", "district"),
        ("لاہور", "Lahore", "district"), ("Pattoki", "Kasur", "area"),
        ("Gulberg", "Lahore", "area"), ("Model Town, Karachi", "Karachi", "area"),
        ("Model Town, Sindh", "Karachi", "area")])
    def test_one_place(self, resolve, text, district, precision):
        r = resolve(text)
        assert (r.district, r.precision, r.unmatched, r.problem) == (district, precision, [], None)

    @pytest.mark.parametrize("text, problem", [
        ("Punjab", "only a province"), ("Punjab, Pakistan", "only a province"), ("Pakistan", "only a province"),
        ("Atlantis", "unknown place"), ("Model Town", "ambiguous"), ("Gulberg, Karachi", "contradict"),
        ("Lahore, Sindh", "contradict"), ("", "no place"), (" , ", "no place")])
    def test_rejected(self, resolve, text, problem):
        r = resolve(text)
        assert r.district is None and problem in r.problem

    def test_an_unknown_part_beside_a_district_is_reported(self, resolve):
        r = resolve("Some Bridge, Lahore")
        assert (r.district, r.precision, r.unmatched) == ("Lahore", "area", ["Some Bridge"])

    def test_an_unknown_part_beside_only_an_area_is_rejected(self, resolve):
        # there may be a Gulberg in a city the tree does not list one for
        assert "no district named" in resolve("Some Bridge, Gulberg").problem


class TestLocation:
    def one(self, data, row, **kw):
        folder(data, "dev1", [row])
        if kw:
            image(data / "incoming" / "dev1" / "photos" / row.split(",")[0], **kw)
        report = run(data, "dev1")
        truth = read(data, "ground-truth.csv")
        return outcome(report, row.split(",")[0]), truth[0] if truth else None

    def test_gps_in_the_photo_comes_first(self, data):
        o, t = self.one(data, "a.jpg,P1,31.2,74.2,gps,,ok", gps=(31.6, 74.6))
        assert o["decision"] == "imported"
        assert float(t["lat"]) == pytest.approx(31.6, abs=1e-4) and float(t["lon"]) == pytest.approx(74.6, abs=1e-4)
        assert (t["precision"], t["district"], t["province"]) == ("gps", "Lahore", "Punjab")

    def test_csv_coordinates(self, data):
        _, t = self.one(data, "a.jpg,P1,30.5,74.5,gps,,ok")
        assert (t["lat"], t["precision"], t["district"]) == ("30.5", "gps", "Kasur")

    def test_rounded_coordinates_are_an_area_and_not_stored(self, data):
        _, t = self.one(data, "a.jpg,P1,31.5,74.5,area,,ok")
        assert (t["lat"], t["lon"], t["precision"], t["district"]) == ("", "", "area", "Lahore")

    def test_rounded_coordinates_near_a_border_are_rejected(self, data):
        o, t = self.one(data, "a.jpg,P1,31.01,74.5,area,,ok")
        assert o["decision"] == "rejected" and "Kasur" in o["reason"] and t is None

    @pytest.mark.parametrize("row, why", [("a.jpg,P1,31.5,,gps,,ok", "lat/lon"), ("a.jpg,P1,north,74,gps,,ok", "lat/lon"),
                                          ("a.jpg,P1,31.5,74.5,maybe,,ok", "precision"),
                                          ("a.jpg,P1,50,10,gps,,ok", "outside"), ("a.jpg,P1,,,,,ok", "no location")])
    def test_bad_or_missing_locations_are_rejected(self, data, row, why):
        o, t = self.one(data, row)
        assert o["decision"] == "rejected" and why in o["reason"] and t is None

    def test_place_text_only(self, data):
        _, t = self.one(data, 'a.jpg,P1,,,area,"Some Bridge, Lahore",ok')
        assert (t["lat"], t["precision"], t["district"]) == ("", "area", "Lahore")

    def test_gps_and_text_agree(self, data):
        o, t = self.one(data, "a.jpg,P1,31.5,74.5,gps,Lahore,ok")
        assert o["decision"] == "imported" and t["precision"] == "gps"

    def test_gps_and_text_disagree_is_listed_not_picked(self, data):
        o, t = self.one(data, "a.jpg,P1,31.5,74.5,gps,Karachi,ok")
        assert o["decision"] == "you decide" and "Lahore" in o["reason"] and "Karachi" in o["reason"] and t is None

    def test_photo_and_csv_coordinates_disagree_is_listed(self, data):
        o, t = self.one(data, "a.jpg,P1,24.5,67.5,gps,,ok", gps=(31.6, 74.6))
        assert o["decision"] == "you decide" and t is None

    @pytest.mark.parametrize("place", ["Model Town", '"Gulberg, Karachi"', "Sindh"])
    def test_text_that_cannot_be_the_gps_district_is_listed(self, data, place):
        # Kasur has no Model Town (Lahore and Karachi do), and is not in Sindh
        o, t = self.one(data, f"a.jpg,P1,30.5,74.5,gps,{place},ok")
        assert o["decision"] == "you decide" and "Kasur" in o["reason"] and t is None

    @pytest.mark.parametrize("place", ["Model Town", "Punjab"])
    def test_loose_text_that_fits_the_gps_is_fine(self, data, place):
        o, t = self.one(data, f"a.jpg,P1,31.5,74.5,gps,{place},ok")
        assert o["decision"] == "imported" and t["district"] == "Lahore"

    def test_unknown_text_beside_gps_uses_the_gps_and_is_reported(self, data):
        o, t = self.one(data, "a.jpg,P1,31.5,74.5,gps,Atlantis,ok")
        assert o["decision"] == "imported" and o["unmatched"] == "Atlantis" and t["district"] == "Lahore"


class TestStatus:
    def test_only_ok_rows_are_imported(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok", "b.jpg,P1,,,,Lahore,ok (a note)",
                              "c.jpg,P1,,,,Lahore,leave out: unknown", "d.jpg,P1,,,,Lahore,check: sure?",
                              "e.jpg,P1,,,,Lahore,"])
        report = run(data, "dev1")
        assert [r["decision"] for r in report.rows] == ["imported", "imported", "left out", "not ok yet", "not ok yet"]

    def test_labels_read_from_the_sign_go_on_their_own_list(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok: label read from the photo's own sign", "b.jpg,P1,,,,Lahore,ok"])
        run(data, "dev1")
        photos, truth = read(data, "photos.csv"), read(data, "ground-truth.csv")
        assert sorted(p["split"] for p in photos) == ["sign-label", "train"]
        assert len(ps.folds(photos, truth)) == 1          # never in the main numbers
        assert ps.problems(photos, truth) == []           # one person may be on both lists

    @pytest.mark.parametrize("start", ["ok: ", ""])
    def test_in_a_test_folder_such_a_label_is_rejected(self, data, start):
        folder(data, "k7m2", [f"a.jpg,P1,,,,Lahore,{start}label read from the photo's own sign"])
        assert outcome(run(data, "k7m2"), "a.jpg")["decision"] == "rejected"

    def test_the_sign_mark_counts_without_ok_in_front(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,label read from the photo's own sign: report it separately"])
        assert outcome(run(data, "dev1"), "a.jpg")["decision"] == "imported"
        assert [p["split"] for p in read(data, "photos.csv")] == ["sign-label"]

    @pytest.mark.parametrize("start", ["leave out: ", "check: "])
    def test_the_sign_mark_does_not_override_leave_out_or_check(self, data, start):
        folder(data, "dev1", [f"a.jpg,P1,,,,Lahore,{start}label read from the photo's own sign"])
        run(data, "dev1")
        assert read(data, "photos.csv") == []

    def test_no_status_column_means_every_row(self, data):
        folder(data, "k7m2", ["a.jpg,Lahore"], columns="file,place")
        assert outcome(run(data, "k7m2"), "a.jpg")["decision"] == "imported"


class TestFolder:
    def test_development_is_train_and_anything_else_is_test(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok"])
        folder(data, "k7m2", ["b.jpg,,,,,Kasur,ok", "c.jpg,,,,,Kasur,ok"])
        image(data / "incoming" / "k7m2" / "photos" / "b.jpg", colour=(200, 0, 0))
        run(data, "dev1")
        run(data, "k7m2")
        assert {p["author"]: p["split"] for p in read(data, "photos.csv")} == {"dev1-P1": "train", "k7m2": "test"}

    @pytest.mark.parametrize("code, why", [("dev2", "development.txt"), ("ahmed", "random ID"), ("Ali 7", "random ID")])
    def test_refused_codes(self, data, code, why):
        folder(data, code, ["a.jpg,P1,,,,Lahore,ok"])
        with pytest.raises(ip.ImportProblem, match=why):
            run(data, code)
        assert read(data, "photos.csv") == []

    def test_a_folder_cannot_change_from_test_to_development(self, data):
        folder(data, "k7m2", ["a.jpg,,,,,Kasur,ok"])
        run(data, "k7m2")
        (data / "incoming" / "development.txt").write_text("dev1\nk7m2\n", encoding="utf-8")
        with pytest.raises(ip.ImportProblem, match="already"):
            run(data, "k7m2")

    def test_needs_exactly_one_csv(self, data):
        d = folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok"])
        (d / "second.csv").write_text("file\n", encoding="utf-8")
        with pytest.raises(ip.ImportProblem, match="one CSV"):
            run(data, "dev1")

    def test_missing_unlisted_and_broken_photos_are_listed(self, data):
        d = folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok", "b.jpg,P1,,,,Lahore,ok"], photos={"b.jpg"})
        (d / "photos" / "b.jpg").write_bytes(b"not an image")
        image(d / "photos" / "extra.jpg")
        report = run(data, "dev1")
        assert "no such photo" in outcome(report, "a.jpg")["reason"]
        assert "cannot be read" in outcome(report, "b.jpg")["reason"]
        assert "not in the CSV" in outcome(report, "extra.jpg")["reason"]


class TestChecks:
    def test_rejected_by_the_ground_check_or_the_privacy_gate(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok"])
        assert outcome(run(data, "dev1", ground=lambda p: "indoors"), "a.jpg")["reason"] == "ground-level check: indoors"
        o = outcome(run(data, "dev1", private=lambda p: ip.PRIVATE_AT), "a.jpg")
        assert o["decision"] == "rejected" and "private" in o["reason"]
        assert outcome(run(data, "dev1", private=lambda p: ip.PRIVATE_AT - 0.01), "a.jpg")["decision"] == "imported"

    def test_nothing_is_imported_when_a_check_cannot_be_done(self, data):
        folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok"])

        def down(path):
            raise OSError("server down")
        with pytest.raises(ip.ImportProblem, match="server down"):
            run(data, "dev1", private=down)
        assert read(data, "photos.csv") == [] and list((data / "photos").rglob("*.jpg")) == []

    def test_a_reviewed_photo_passes_the_ground_check_only(self, data):
        d = folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok", "b.jpg,P1,,,,Lahore,ok"])
        sha = hashlib.sha256((d / "photos" / "a.jpg").read_bytes()).hexdigest()
        allowed = {f"incoming-dev1-{sha[:12]}": "a river bank"}
        o = run(data, "dev1", ground=lambda p: "person", private=lambda p: ip.PRIVATE_AT, allowed=allowed)
        assert "privacy gate" in outcome(o, "a.jpg")["reason"] and read(data, "photos.csv") == []
        o = run(data, "dev1", ground=lambda p: "person", allowed=allowed)
        assert outcome(o, "a.jpg")["decision"] == "imported"
        assert outcome(o, "a.jpg")["reason"] == "reviewed by hand (ground-level check said person): a river bank"
        assert outcome(o, "b.jpg")["reason"] == "ground-level check: person"

    def test_a_reviewed_photo_the_check_accepts_has_no_note(self, data):
        d = folder(data, "dev1", ["a.jpg,P1,,,,Lahore,ok"])
        sha = hashlib.sha256((d / "photos" / "a.jpg").read_bytes()).hexdigest()
        assert outcome(run(data, "dev1", allowed={f"incoming-dev1-{sha[:12]}": "x"}), "a.jpg")["reason"] == ""


class TestStoredCopy:
    def test_no_metadata_upright_and_the_original_untouched(self, data):
        folder(data, "dev1", ["College_Road_Lahore.jpg,P1,,,,Lahore,ok"])
        original = data / "incoming" / "dev1" / "photos" / "College_Road_Lahore.jpg"
        image(original, gps=(31.6, 74.6), size=(40, 20), orientation=6, extra=True)
        before = original.read_bytes()
        assert ip.metadata_left(original) != []
        run(data, "dev1")
        row = read(data, "photos.csv")[0]
        stored = data / "photos" / row["file"]
        assert ip.metadata_left(stored) == []
        with Image.open(stored) as img:
            assert img.size == (20, 40) and not img.getexif()
        assert original.read_bytes() == before
        assert "College" not in ",".join(row.values()) and "Lahore" not in ",".join(row.values())


class TestCap:
    def test_ten_a_person_counting_earlier_imports_and_stable(self, data):
        rows = [f"p{i:02}.jpg,P1,,,,Lahore,ok" for i in range(13)] + ["q.jpg,P2,,,,Lahore,ok"]
        folder(data, "dev1", rows)
        report = run(data, "dev1")
        photos = read(data, "photos.csv")
        assert sorted(p["author"] for p in photos) == ["dev1-P1"] * 10 + ["dev1-P2"]
        assert sum(r["decision"] == "over the cap" for r in report.rows) == 3
        again = run(data, "dev1")
        assert read(data, "photos.csv") == photos
        assert sum(r["decision"] == "already imported" for r in again.rows) == 11

    def test_sign_label_photos_are_not_counted(self, data):
        sign = "label read from the photo's own sign"
        folder(data, "dev1", [f"p{i:02}.jpg,P1,,,,Lahore,ok" for i in range(10)]
               + [f"s{i}.jpg,P1,,,,Lahore,{sign}" for i in range(2)])
        for _ in range(2):   # the second run counts what the first one imported
            run(data, "dev1")
            assert sorted(p["split"] for p in read(data, "photos.csv")) == ["sign-label"] * 2 + ["train"] * 10


class TestSamePlaceSameFold:
    def test_two_people_at_one_place_share_a_fold(self, data):
        folder(data, "dev1", ['a.jpg,P1,,,,"Some Bridge, Lahore",ok', 'b.jpg,P2,,,,"some bridge,  lahore",ok',
                              "c.jpg,P3,31.501,74.501,gps,,ok", "d.jpg,P4,31.502,74.502,gps,,ok", "e.jpg,P5,,,,Kasur,ok"])
        run(data, "dev1")
        photos, truth = read(data, "photos.csv"), read(data, "ground-truth.csv")
        fold = {p["author"]: ps.folds(photos, truth, k=3)[p["id"]] for p in photos}
        assert fold["dev1-P1"] == fold["dev1-P2"] and fold["dev1-P3"] == fold["dev1-P4"]
        assert len(set(fold.values())) == 3


class TestRemove:
    def setup_two(self, data):
        folder(data, "k7m2", ["a.jpg,,,,,Lahore,ok", "b.jpg,,,,,Kasur,ok"])
        report = run(data, "k7m2")
        cached = []
        for p in read(data, "photos.csv"):
            sha = hashlib.sha256((data / "photos" / p["file"]).read_bytes()).hexdigest()
            f = data / "cache" / "signs" / f"{sha}.json"
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text("{}", encoding="utf-8")
            cached.append(f)
        return report, cached

    def test_a_whole_folder(self, data):
        _, cached = self.setup_two(data)
        assert ip.remove("k7m2", [], data, data / "photos") == 2
        assert read(data, "photos.csv") == [] and read(data, "ground-truth.csv") == []
        assert list((data / "photos").rglob("*.jpg")) == [] and not any(f.exists() for f in cached)

    def test_one_photo_by_the_name_the_volunteer_gave_it(self, data):
        self.setup_two(data)
        assert ip.remove("k7m2", ["a.jpg"], data, data / "photos") == 1
        assert [t["district"] for t in read(data, "ground-truth.csv")] == ["Kasur"]

    def test_unknown_code_or_file_is_an_error(self, data):
        self.setup_two(data)
        with pytest.raises(ip.ImportProblem):
            ip.remove("zz99", [], data, data / "photos")
        with pytest.raises(ip.ImportProblem):
            ip.remove("k7m2", ["nope.jpg"], data, data / "photos")
        assert len(read(data, "photos.csv")) == 2


def test_fetched_photos_say_their_location_is_gps():
    assert "precision" in fp.TRUTH_COLUMNS
