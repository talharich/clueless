"""Tests for fetch_photos.py, with fake web answers (no network).

Partitions:
  sample points  towns spread over districts | district with no town uses its centroid | per-district cap
  mapillary      ordinary image | panorama skipped | sequence already used | no thumbnail | several sequences
  wikimedia      open licence | non-commercial / no-derivatives / unknown licence | not a JPEG | too small
  split          deterministic | about one in five is test | same point same split
  ground truth   inside a district | outside every district (dropped)
  files          manifest has no location columns | download skipped when the file exists
"""

import csv
import json

import pytest

import fetch_photos as fp

PLACES = [
    {"name": "Pakistan", "level": "COUNTRY", "parent": None, "lat": 30, "lon": 70, "aliases": []},
    {"name": "Punjab", "level": "PROVINCE", "parent": "Pakistan", "lat": 31, "lon": 72, "aliases": []},
    {"name": "Lahore", "level": "CITY", "parent": "Punjab", "lat": 31.5, "lon": 74.5, "aliases": []},
    {"name": "Kasur", "level": "CITY", "parent": "Punjab", "lat": 31.1, "lon": 74.4, "aliases": []},
    {"name": "Islamabad", "level": "CITY", "parent": "Punjab", "lat": 33.7, "lon": 73.1,
     "aliases": ["Islamabad Capital Territory"]},
]
TOWNS = [
    {"name": "Muridke", "place": "town", "district": "Lahore", "lat": 31.8, "lon": 74.25, "aliases": []},
    {"name": "Lahore", "place": "city", "district": "Lahore", "lat": 31.55, "lon": 74.34, "aliases": []},
    {"name": "Raiwind", "place": "town", "district": "Lahore", "lat": 31.25, "lon": 74.2, "aliases": []},
]


class TestSamplePoints:
    def test_towns_first_then_centroid_for_districts_without_towns(self):
        points = fp.sample_points(PLACES, TOWNS, per_district=2)
        by_district = {}
        for p in points:
            by_district.setdefault(p.district, []).append(p)
        assert len(by_district["Lahore"]) == 2 and all(p.kind == "town" for p in by_district["Lahore"])
        assert [p.kind for p in by_district["Kasur"]] == ["centroid"]
        assert (by_district["Kasur"][0].lat, by_district["Kasur"][0].lon) == (31.1, 74.4)

    def test_choice_is_stable(self):
        assert fp.sample_points(PLACES, TOWNS, 2) == fp.sample_points(PLACES, TOWNS, 2)


def mly(id_, seq, pano=False, url="https://img/x.jpg", lon=74.3, lat=31.5):
    return {"id": id_, "sequence": seq, "is_pano": pano, "thumb_1024_url": url, "captured_at": 1725017621232,
            "computed_geometry": {"type": "Point", "coordinates": [lon, lat]}, "creator": {"username": "someone"}}


class TestMapillary:
    def test_one_image_per_sequence_no_panoramas(self):
        used = {"S0"}
        images = [mly("1", "S0"), mly("2", "S1", pano=True), mly("3", "S1"), mly("4", "S1"), mly("5", "S2"),
                  mly("6", "S3", url=None)]
        picked = fp.pick_mapillary(images, used, 5)
        assert [p["id"] for p in picked] == ["3", "5"]
        assert used == {"S0", "S1", "S2"}

    def test_an_image_with_no_location_is_skipped(self):
        no_place = mly("7", "S7")
        del no_place["computed_geometry"]
        picked = fp.pick_mapillary([no_place, mly("8", "S8")], set(), 5)
        assert [p["id"] for p in picked] == ["8"]

    def test_cap(self):
        assert len(fp.pick_mapillary([mly(str(i), f"S{i}") for i in range(9)], set(), 2)) == 2

    def test_record(self):
        r = fp.mapillary_record(mly("42", "S1"))
        assert (r.source, r.source_id, r.licence, r.author) == ("mapillary", "42", "CC BY-SA 4.0", "someone")
        assert (r.lat, r.lon) == (31.5, 74.3)
        assert r.captured == "2024-08-30"
        assert r.page_url == "https://www.mapillary.com/app/?pKey=42"


def wiki(title, licence="CC BY-SA 4.0", mime="image/jpeg", width=2000, artist="<a href='x'>Some One</a>"):
    return {"title": title, "coordinates": [{"lat": 31.5, "lon": 74.3}],
            "imageinfo": [{"mime": mime, "width": width, "thumburl": "https://upload/thumb.jpg",
                           "descriptionurl": "https://commons/" + title,
                           "extmetadata": {"LicenseShortName": {"value": licence}, "Artist": {"value": artist},
                                           "DateTimeOriginal": {"value": "2019-05-01 10:00"}}}]}


class TestWikimedia:
    @pytest.mark.parametrize("licence", ["CC BY-SA 4.0", "CC BY 2.0", "CC0", "Public domain"])
    def test_open_licences_kept(self, licence):
        assert fp.wikimedia_record(wiki("File:A.jpg", licence)) is not None

    @pytest.mark.parametrize("licence", ["CC BY-NC-SA 2.0", "CC BY-ND 4.0", "", "All rights reserved"])
    def test_other_licences_dropped(self, licence):
        assert fp.wikimedia_record(wiki("File:A.jpg", licence)) is None

    def test_not_jpeg_or_too_small_dropped(self):
        assert fp.wikimedia_record(wiki("File:A.png", mime="image/png")) is None
        assert fp.wikimedia_record(wiki("File:A.jpg", width=640)) is None

    def test_record(self):
        r = fp.wikimedia_record(wiki("File:Badshahi Mosque.jpg"))
        assert (r.source, r.licence, r.author, r.captured) == ("wikimedia", "CC BY-SA 4.0", "Some One", "2019-05-01")
        assert r.page_url == "https://commons/File:Badshahi Mosque.jpg"


class TestSplit:
    def test_deterministic_and_about_a_fifth(self):
        splits = [fp.split_for(f"point-{i}") for i in range(1000)]
        assert splits == [fp.split_for(f"point-{i}") for i in range(1000)]
        assert 150 < splits.count("test") < 250
        assert set(splits) == {"train", "test"}


def square(lon0, lat0, lon1, lat1):
    return {"type": "Polygon",
            "coordinates": [[[lon0, lat0], [lon1, lat0], [lon1, lat1], [lon0, lat1], [lon0, lat0]]]}


class TestGroundTruth:
    def test_district_from_polygons_and_tree_names(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31.3, 75, 32)},
            {"type": "Feature", "properties": {"shapeName": "Islamabad Capital Territory"},
             "geometry": square(72.8, 33.5, 73.4, 34)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        locate = fp.Locator(tmp_path, PLACES)
        assert locate(31.5, 74.3) == ("Punjab", "Lahore")
        assert locate(33.7, 73.0) == ("Punjab", "Islamabad")   # renamed district, found by its alias
        assert locate(10.0, 10.0) is None


class FakeWeb:
    def __init__(self, mapillary, wikimedia):
        self.mapillary, self.wikimedia, self.downloads, self.calls = mapillary, wikimedia, [], []
        self.params = []

    def json(self, url, params, headers=None):
        self.calls.append(url)
        self.params.append(params)
        return {"data": self.mapillary} if "mapillary" in url else {"query": {"pages": self.wikimedia}}

    def download(self, url, path):
        self.downloads.append(url)
        path.write_bytes(b"\xff\xd8 fake jpeg")


class TestRun:
    def test_writes_manifest_without_location_and_ground_truth_separately(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)},
            {"type": "Feature", "properties": {"shapeName": "Kasur"}, "geometry": square(74, 30, 75, 31)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        (tmp_path / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
        (tmp_path / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
        web = FakeWeb([mly("1", "S1"), mly("2", "S2", lat=10, lon=10)], {"7": wiki("File:Mall Road.jpg")})
        out = tmp_path / "photos"

        summary = fp.run(tmp_path, out, web, per_district_points=1, mapillary_per_point=2, wikimedia_per_district=1,
                         sources=("mapillary", "wikimedia"), progress=False)

        manifest = list(csv.DictReader(open(out / "photos.csv", encoding="utf-8")))
        truth = list(csv.DictReader(open(out / "ground-truth.csv", encoding="utf-8")))
        assert {"lat", "lon", "district", "province"}.isdisjoint(manifest[0].keys())
        assert {r["id"] for r in manifest} == {r["id"] for r in truth}
        assert all((out / r["file"]).exists() for r in manifest)
        assert {r["source"] for r in manifest} == {"mapillary", "wikimedia"}
        assert not any(r["id"] == "mapillary-2" for r in manifest)   # outside every district
        assert summary.kept == len(manifest)

        before = len(web.downloads)
        fp.run(tmp_path, out, web, per_district_points=1, mapillary_per_point=2, wikimedia_per_district=1,
               sources=("mapillary", "wikimedia"), progress=False)
        assert len(web.downloads) == before   # files already there are not fetched again
        assert len(list(csv.DictReader(open(out / "photos.csv", encoding="utf-8")))) == len(manifest)


class TestUploaderSplit:
    """Split by uploader: the split comes from the uploader, at most a set number of photos per
    uploader (counting those already in the set), and a sample point keeps one split."""

    def setup(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        places = [p for p in PLACES if p["name"] in ("Pakistan", "Punjab", "Lahore")]
        (tmp_path / "places.json").write_text(json.dumps(places), encoding="utf-8")
        (tmp_path / "towns.json").write_text("[]", encoding="utf-8")

    @staticmethod
    def img(id_, seq, user):
        m = mly(id_, seq)
        m["creator"] = {"username": user} if user is not None else None
        return m

    def run(self, tmp_path, images, split_of, cap=10):
        out = tmp_path / "photos"
        fp.run(tmp_path, out, FakeWeb(images, {}), per_district_points=1, mapillary_per_point=10,
               wikimedia_per_district=0, sources=("mapillary",), progress=False,
               uploader_split=split_of, max_per_uploader=cap)
        return list(csv.DictReader(open(out / "photos.csv", encoding="utf-8")))

    def test_the_split_comes_from_the_uploader(self, tmp_path):
        self.setup(tmp_path)
        rows = self.run(tmp_path, [self.img("1", "S1", "ann"), self.img("2", "S2", "ann")],
                        lambda key: "validation")
        assert [r["split"] for r in rows] == ["validation", "validation"]

    def test_at_most_cap_photos_per_uploader(self, tmp_path):
        self.setup(tmp_path)
        rows = self.run(tmp_path, [self.img(str(i), f"S{i}", "ann") for i in range(5)], lambda key: "train", cap=3)
        assert len(rows) == 3

    def test_the_cap_counts_photos_already_in_the_set(self, tmp_path):
        self.setup(tmp_path)
        self.run(tmp_path, [self.img("1", "S1", "ann"), self.img("2", "S2", "ann")], lambda key: "train", cap=3)
        rows = self.run(tmp_path, [self.img(str(i), f"S{i}", "ann") for i in range(3, 8)], lambda key: "train", cap=3)
        assert len(rows) == 3

    def test_a_point_keeps_the_split_of_its_first_photo(self, tmp_path):
        self.setup(tmp_path)
        split = {"ann": "train", "bob": "test"}
        rows = self.run(tmp_path, [self.img("1", "S1", "ann"), self.img("2", "S2", "bob"),
                                   self.img("3", "S3", "ann")], lambda key: split[key])
        assert [r["id"] for r in rows] == ["mapillary-1", "mapillary-3"]

    def test_mapillary_is_asked_for_many_images_per_point(self, tmp_path):
        # with 50, most points showed one uploader; with 2000, Lahore showed 14
        self.setup(tmp_path)
        web = FakeWeb([], {})
        fp.run(tmp_path, tmp_path / "photos", web, per_district_points=1, mapillary_per_point=3,
               wikimedia_per_district=0, sources=("mapillary",), progress=False,
               uploader_split=lambda key: "train", max_per_uploader=10)
        assert web.params[0]["limit"] == fp.MAPILLARY_LIMIT == 2000

    def test_uploaders_with_fewer_photos_in_the_set_are_tried_first(self, tmp_path):
        self.setup(tmp_path)
        self.run(tmp_path, [self.img("1", "S1", "ann"), self.img("2", "S2", "ann")], lambda key: "train")
        rows = self.run(tmp_path, [self.img("3", "S3", "ann"), self.img("4", "S4", "bob")],
                        lambda key: "train", cap=10)
        # one more photo is wanted at the point (mapillary_per_point is 10, but only bob's is new to the set first)
        new = [r["id"] for r in rows][2:]
        assert new[0] == "mapillary-4"

    def test_a_photo_with_no_uploader_name_is_skipped(self, tmp_path):
        self.setup(tmp_path)
        rows = self.run(tmp_path, [self.img("1", "S1", None), self.img("2", "S2", "ann")], lambda key: "train")
        assert [r["id"] for r in rows] == ["mapillary-2"]


class TestWriteCsv:
    def test_a_replace_refused_for_a_moment_is_tried_again(self, tmp_path, monkeypatch):
        # on Windows another program (a virus scanner, the search indexer) can hold a file just written
        real, calls = fp.os.replace, []

        def flaky(src, dst):
            calls.append(dst)
            if len(calls) < 3:
                raise PermissionError(5, "Access is denied")
            real(src, dst)

        monkeypatch.setattr(fp.os, "replace", flaky)
        monkeypatch.setattr(fp.time, "sleep", lambda s: None)
        fp._write_csv(tmp_path / "x.csv", ["a"], [{"a": "1"}])
        assert (tmp_path / "x.csv").read_text(encoding="utf-8") == "a\n1\n"
        assert len(calls) == 3

    def test_a_replace_refused_for_long_is_an_error(self, tmp_path, monkeypatch):
        def refused(src, dst):
            raise PermissionError(5, "Access is denied")

        monkeypatch.setattr(fp.os, "replace", refused)
        monkeypatch.setattr(fp.time, "sleep", lambda s: None)
        with pytest.raises(PermissionError):
            fp._write_csv(tmp_path / "x.csv", ["a"], [{"a": "1"}])


class TestCallBudget:
    def test_wikimedia_is_asked_once_per_district_mapillary_once_per_point(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)},
            {"type": "Feature", "properties": {"shapeName": "Kasur"}, "geometry": square(74, 30, 75, 31)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        (tmp_path / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
        (tmp_path / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
        web = FakeWeb([], {})
        # Lahore has 2 points (towns), Kasur and Islamabad 1 each (centres)
        fp.run(tmp_path, tmp_path / "photos", web, per_district_points=2, mapillary_per_point=1,
               wikimedia_per_district=1, sources=("mapillary", "wikimedia"), progress=False)
        assert sum("mapillary" in u for u in web.calls) == 4
        assert sum("wikimedia" in u for u in web.calls) == 3

    def test_wikimedia_can_be_searched_at_more_points_per_district(self, tmp_path):
        adm2 = {"type": "FeatureCollection", "features": [
            {"type": "Feature", "properties": {"shapeName": "Lahore"}, "geometry": square(74, 31, 75, 32)},
            {"type": "Feature", "properties": {"shapeName": "Kasur"}, "geometry": square(74, 30, 75, 31)}]}
        (tmp_path / "geoBoundaries-PAK-ADM2.geojson").write_text(json.dumps(adm2), encoding="utf-8")
        (tmp_path / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
        (tmp_path / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
        web = FakeWeb([], {})
        # Lahore has 2 points, Kasur and Islamabad 1 each: searched at up to 2 points per district, 4 searches
        fp.run(tmp_path, tmp_path / "photos", web, per_district_points=2, mapillary_per_point=1,
               wikimedia_per_district=1, sources=("wikimedia",), progress=False, wikimedia_points_per_district=2)
        assert sum("wikimedia" in u for u in web.calls) == 4
