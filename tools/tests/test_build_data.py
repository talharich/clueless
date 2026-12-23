"""Tests for build_data.py, on tiny hand-written GeoJSON and OSM files.

Partitions:
  names        unique | repeated at one level | repeated across levels | same name twice in one district
  districts    centroid inside one province | district straddling two provinces
  areas        inside a district | outside every district
  features     node | way | unnamed | named but no feature tag | named building | name:en preferred
  feature area nearest area within 2 km | only area is further than 2 km | nearest area is in another district
  timestamps   present | missing
  alias tags   name:ur | name when name:en is shown | other languages (name:de) | alt/old/official names
               | value equal to the shown name | ;-separated values
  report       names in both sources | in one only | neighbouring country's boundary ignored
"""

import datetime
import json
from pathlib import Path

import osmium
import pytest
from shapely.geometry import shape

import build_data as bd

UTC = datetime.timezone.utc


# ---------- tiny inputs ----------

def square(lon0, lat0, lon1, lat1):
    return {"type": "Polygon",
            "coordinates": [[[lon0, lat0], [lon1, lat0], [lon1, lat1], [lon0, lat1], [lon0, lat0]]]}


def write_geojson(path, regions):
    features = [{"type": "Feature", "properties": {"shapeName": name}, "geometry": geom}
                for name, geom in regions]
    path.write_text(json.dumps({"type": "FeatureCollection", "features": features}), encoding="utf-8")


PROVINCES = [
    ("Punjab", square(70, 28, 76, 34)),
    ("Sindh", square(66, 23, 70, 28)),
    ("Islamabad Capital Territory", square(76, 33, 77, 34)),
]
DISTRICTS = [
    ("Lahore", square(74, 31, 75, 32)),
    ("Karachi", square(66.5, 24.5, 67.5, 25.5)),
    # straddles Punjab and Sindh; its centroid (70.5, 28.5) is in Punjab
    ("Rahim Yar Khan", square(69, 27, 72, 30)),
    ("Islamabad Capital Territory", square(76, 33, 77, 34)),
]


def node(id_, lon, lat, tags, ts=None):
    kw = {"timestamp": ts} if ts else {}
    return osmium.osm.mutable.Node(id=id_, version=1, location=(lon, lat), tags=tags, **kw)


def write_osm(path, nodes=(), ways=(), relations=()):
    with osmium.SimpleWriter(str(path)) as w:
        for n in nodes:
            w.add_node(n)
        for x in ways:
            w.add_way(x)
        for r in relations:
            w.add_relation(r)


def boundary(rel_id, way_id, first_node_id, lon0, lat0, lon1, lat1, tags):
    """A closed square way plus an admin boundary relation around it."""
    corners = [(lon0, lat0), (lon1, lat0), (lon1, lat1), (lon0, lat1)]
    nodes = [node(first_node_id + i, lon, lat, {}) for i, (lon, lat) in enumerate(corners)]
    ids = [first_node_id + i for i in range(4)] + [first_node_id]
    way = osmium.osm.mutable.Way(id=way_id, version=1, nodes=ids, tags={})
    rel = osmium.osm.mutable.Relation(id=rel_id, version=1, members=[("w", way_id, "outer")],
                                      tags={"type": "boundary", "boundary": "administrative", **tags})
    return nodes, way, rel


@pytest.fixture
def regions(tmp_path):
    write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
    write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", DISTRICTS)
    return bd.load_regions(tmp_path / "geoBoundaries-PAK-ADM1.geojson"), \
        bd.load_regions(tmp_path / "geoBoundaries-PAK-ADM2.geojson")


# ---------- unique names ----------

def place(key, name, level, parent_key, aliases=()):
    return bd.Place(key=key, name=name, level=level, parent_key=parent_key, lat=0.0, lon=0.0,
                    aliases=list(aliases))


class TestUniqueNames:
    def test_unique_name_is_kept(self):
        out = bd.unique_names([place("root", "Pakistan", "COUNTRY", None),
                               place("p1", "Punjab", "PROVINCE", "root")])
        assert [p.name for p in out] == ["Pakistan", "Punjab"]
        assert out[1].aliases == []

    def test_repeats_at_one_level_all_get_parent_suffix_and_keep_plain_alias(self):
        out = bd.unique_names([
            place("root", "Pakistan", "COUNTRY", None),
            place("p1", "Sindh", "PROVINCE", "root"),
            place("p2", "Punjab", "PROVINCE", "root"),
            place("c1", "Karachi", "CITY", "p1"),
            place("c2", "Rawalpindi", "CITY", "p2"),
            place("a1", "Saddar", "AREA", "c1", aliases=["صدر"]),
            place("a2", "Saddar", "AREA", "c2"),
        ])
        by_key = {p.key: p for p in out}
        assert by_key["a1"].name == "Saddar, Karachi"
        assert by_key["a2"].name == "Saddar, Rawalpindi"
        assert "Saddar" in by_key["a1"].aliases and "صدر" in by_key["a1"].aliases
        assert "Saddar" in by_key["a2"].aliases

    def test_deeper_place_with_a_shallower_name_is_renamed_and_shallower_kept(self):
        out = bd.unique_names([
            place("root", "Pakistan", "COUNTRY", None),
            place("p1", "Islamabad Capital Territory", "PROVINCE", "root"),
            place("c1", "Islamabad Capital Territory", "CITY", "p1"),
        ])
        names = [p.name for p in out]
        assert names == ["Pakistan", "Islamabad Capital Territory",
                         "Islamabad Capital Territory, Islamabad Capital Territory"]

    def test_suffix_uses_the_parents_final_name(self):
        out = bd.unique_names([
            place("root", "Pakistan", "COUNTRY", None),
            place("p1", "Punjab", "PROVINCE", "root"),
            place("p2", "Sindh", "PROVINCE", "root"),
            place("c1", "Hyderabad", "CITY", "p1"),
            place("c2", "Hyderabad", "CITY", "p2"),
            place("a1", "Latifabad", "AREA", "c2"),
        ])
        by_key = {p.key: p for p in out}
        assert by_key["c2"].name == "Hyderabad, Sindh"
        assert bd.final_parent_names(out)["a1"] == "Hyderabad, Sindh"

    def test_names_differing_only_in_case_count_as_repeats(self):
        out = bd.unique_names([
            place("root", "Pakistan", "COUNTRY", None),
            place("p1", "Punjab", "PROVINCE", "root"),
            place("c1", "Lahore", "CITY", "p1"),
            place("c2", "Kasur", "CITY", "p1"),
            place("a1", "Model Town", "AREA", "c1"),
            place("a2", "Model town", "AREA", "c2"),
        ])
        assert {p.name for p in out if p.level == "AREA"} == {"Model Town, Lahore", "Model town, Kasur"}


# ---------- districts to provinces ----------

class TestDistrictsToProvinces:
    def test_each_district_goes_to_the_province_holding_its_centroid(self, regions):
        provinces, districts = regions
        parents = bd.assign_to_regions([d.geom.centroid for d in districts], provinces)
        got = {districts[i].name: provinces[j].name for i, j in enumerate(parents)}
        assert got == {"Lahore": "Punjab", "Karachi": "Sindh", "Rahim Yar Khan": "Punjab",
                       "Islamabad Capital Territory": "Islamabad Capital Territory"}

    def test_point_outside_every_region_gets_none(self, regions):
        provinces, _ = regions
        assert bd.assign_to_regions([shape({"type": "Point", "coordinates": [10, 10]})], provinces) == [None]


# ---------- OSM scan, areas and features ----------

LAHORE_TS = datetime.datetime(2021, 6, 1, 12, 0, tzinfo=UTC)


@pytest.fixture
def osm_file(tmp_path):
    nodes = [
        # areas
        node(1, 74.30, 31.50, {"place": "suburb", "name": "Gulberg", "name:ur": "گلبرگ"}),
        node(2, 74.60, 31.80, {"place": "neighbourhood", "name": "Saddar"}),
        node(3, 67.00, 25.00, {"place": "quarter", "name": "Saddar"}),
        node(4, 74.31, 31.51, {"place": "suburb", "name": "Gulberg"}),          # same name, same district
        node(5, 10.00, 10.00, {"place": "suburb", "name": "Nowhere"}),          # outside every district
        node(6, 74.40, 31.40, {"place": "suburb"}),                             # no name
        # towns
        node(7, 74.25, 31.82, {"place": "town", "name": "Muridke", "name:ur": "مریدکے"}),
        node(8, 67.10, 24.90, {"place": "city", "name": "Karachi"}),
        node(9, 10.00, 10.00, {"place": "town", "name": "Faraway"}),            # outside every district
        node(15, 74.70, 31.70, {"place": "village", "name": "Small Pind"}),     # villages are not towns
        # features
        node(10, 74.301, 31.501, {"shop": "bakery", "name": "Gourmet Bakers", "name:ur": "گورمے",
                                  "brand": "Gourmet"}, ts=LAHORE_TS),
        node(11, 74.90, 31.10, {"amenity": "bank", "name": "HBL"}),             # no area within 2 km
        node(12, 74.50, 31.50, {"shop": "yes"}),                                # unnamed
        node(13, 74.50, 31.55, {"name": "Just A Name"}),                        # no feature tag
        node(14, 74.60, 31.81, {"amenity": "cafe", "name": "Chai Khana", "name:en": "Tea House"}),
        # corners of a building way
        node(20, 74.300, 31.500, {}), node(21, 74.302, 31.500, {}),
        node(22, 74.302, 31.502, {}), node(23, 74.300, 31.502, {}),
    ]
    ways = [osmium.osm.mutable.Way(id=100, version=1, nodes=[20, 21, 22, 23, 20],
                                   tags={"building": "yes", "name": "Liberty Plaza"}, timestamp=LAHORE_TS)]
    path = tmp_path / "tiny.osm"
    write_osm(path, nodes, ways)
    return path


class TestAliasTags:
    """Only name, name:en and name:ur become aliases: the signs are in English or Urdu, and
    other languages' names ("Altstadt von Lahore") only made rules that no sign will ever fire."""

    def town(self, tmp_path, tags):
        path = tmp_path / "names.osm"
        write_osm(path, [node(1, 74.25, 31.82, {"place": "town", **tags})])
        return bd.scan_osm(path, progress=False).towns[0]

    def test_urdu_name_is_an_alias(self, tmp_path):
        t = self.town(tmp_path, {"name": "Lahore", "name:ur": "لاہور"})
        assert (t.name, t.aliases) == ("Lahore", ["لاہور"])

    def test_local_name_is_an_alias_when_the_english_name_is_shown(self, tmp_path):
        t = self.town(tmp_path, {"name": "لاہور", "name:en": "Lahore"})
        assert (t.name, t.aliases) == ("Lahore", ["لاہور"])

    def test_other_languages_are_dropped(self, tmp_path):
        t = self.town(tmp_path, {"name": "Lahore", "name:de": "Altstadt von Lahore", "name:fr": "Lahor",
                                 "name:zh": "拉合尔", "name:pnb": "لہور", "name:ur": "لاہور"})
        assert t.aliases == ["لاہور"]

    def test_alternative_old_and_official_names_are_dropped(self, tmp_path):
        t = self.town(tmp_path, {"name": "Faisalabad", "alt_name": "Lyallpur", "old_name": "Lyallpur",
                                 "official_name": "Faisalabad City", "old_name:en": "Lyallpur"})
        assert t.aliases == []

    def test_value_equal_to_the_shown_name_is_not_repeated(self, tmp_path):
        t = self.town(tmp_path, {"name": "Lahore", "name:en": "Lahore"})
        assert t.aliases == []

    def test_semicolon_separated_values_are_split(self, tmp_path):
        t = self.town(tmp_path, {"name": "Lahore", "name:ur": "لاہور;لہور"})
        assert t.aliases == ["لاہور", "لہور"]


class TestScan:
    def test_towns_are_named_city_and_town_nodes(self, osm_file):
        scan = bd.scan_osm(osm_file, progress=False)
        assert sorted(t.name for t in scan.towns) == ["Faraway", "Karachi", "Muridke"]
        muridke = next(t for t in scan.towns if t.name == "Muridke")
        assert "مریدکے" in muridke.aliases and muridke.place == "town"

    def test_area_nodes_need_a_place_tag_and_a_name(self, osm_file):
        scan = bd.scan_osm(osm_file, progress=False)
        assert sorted(a.name for a in scan.areas) == ["Gulberg", "Gulberg", "Nowhere", "Saddar", "Saddar"]
        gulberg = next(a for a in scan.areas if a.osm_id == 1)
        assert "گلبرگ" in gulberg.aliases

    def test_feature_extraction(self, osm_file):
        scan = bd.scan_osm(osm_file, progress=False)
        by_name = {f.name: f for f in scan.features}
        assert set(by_name) == {"Gourmet Bakers", "HBL", "Tea House", "Liberty Plaza"}
        bakery = by_name["Gourmet Bakers"]
        assert (bakery.name_ur, bakery.brand, bakery.category) == ("گورمے", "Gourmet", "shop=bakery")
        assert by_name["Liberty Plaza"].category == "building=yes"
        assert by_name["Liberty Plaza"].lon == pytest.approx(74.301)
        assert by_name["Liberty Plaza"].lat == pytest.approx(31.501)
        assert by_name["HBL"].name_ur is None and by_name["HBL"].brand is None

    def test_timestamp_present_and_missing(self, osm_file):
        scan = bd.scan_osm(osm_file, progress=False)
        by_name = {f.name: f for f in scan.features}
        assert by_name["Gourmet Bakers"].timestamp == "2021-06-01T12:00:00Z"
        assert by_name["Liberty Plaza"].timestamp == "2021-06-01T12:00:00Z"
        assert by_name["HBL"].timestamp is None


class TestBuild:
    @pytest.fixture
    def built(self, tmp_path, osm_file):
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", DISTRICTS)
        osm_file.rename(tmp_path / "pakistan-latest.osm")
        out = tmp_path / "out"
        summary = bd.build(tmp_path, out, progress=False, osm_pattern="*.osm")
        places = json.loads((out / "places.json").read_text(encoding="utf-8"))
        features = [json.loads(line) for line in
                    (out / "features.jsonl").read_text(encoding="utf-8").splitlines()]
        return summary, {p["name"]: p for p in places}, {f["name"]: f for f in features}

    def test_tree_shape(self, built):
        summary, places, _ = built
        assert places["Pakistan"]["parent"] is None and places["Pakistan"]["level"] == "COUNTRY"
        assert places["Punjab"]["parent"] == "Pakistan"
        assert places["Rahim Yar Khan"]["parent"] == "Punjab"
        assert places["Lahore"]["level"] == "CITY"
        assert summary.provinces == 3 and summary.districts == 4

    def test_areas_go_to_their_district_and_repeats_are_renamed(self, built):
        summary, places, _ = built
        assert places["Saddar, Lahore"]["parent"] == "Lahore"
        assert places["Saddar, Karachi"]["parent"] == "Karachi"
        assert "Saddar" in places["Saddar, Karachi"]["aliases"]

    def test_same_name_twice_in_one_district_is_one_area(self, built):
        summary, places, _ = built
        assert places["Gulberg"]["parent"] == "Lahore"
        assert places["Gulberg"]["lon"] == pytest.approx(74.305)
        assert "گلبرگ" in places["Gulberg"]["aliases"]
        assert summary.areas == 3

    def test_area_outside_every_district_is_dropped(self, built):
        _, places, _ = built
        assert "Nowhere" not in places

    def test_feature_city_and_nearest_area(self, built):
        _, _, features = built
        assert features["Gourmet Bakers"]["city"] == "Lahore"
        assert features["Gourmet Bakers"]["area"] == "Gulberg"
        assert features["Tea House"]["area"] == "Saddar, Lahore"
        assert features["HBL"]["city"] == "Lahore"
        assert features["HBL"]["area"] is None  # nearest area is far more than 2 km away

    def test_towns_file_gives_each_town_its_district(self, tmp_path, built):
        towns = json.loads((tmp_path / "out" / "towns.json").read_text(encoding="utf-8"))
        by_name = {t["name"]: t for t in towns}
        assert set(by_name) == {"Muridke", "Karachi"}  # Faraway is outside every district
        assert by_name["Muridke"]["district"] == "Lahore"
        assert by_name["Muridke"]["place"] == "town"
        assert "مریدکے" in by_name["Muridke"]["aliases"]
        assert built[0].towns == 2

    def test_feature_lines_have_every_field(self, built):
        _, _, features = built
        assert set(features["HBL"]) == {"name", "name_ur", "brand", "category", "lat", "lon",
                                        "timestamp", "city", "area"}
        assert features["HBL"]["timestamp"] is None


class TestNearestArea:
    def test_area_in_another_district_is_not_used(self):
        areas = [bd.Point2(lon=74.0, lat=31.0, district=0)]
        feats = [bd.Point2(lon=74.001, lat=31.0, district=1)]
        assert bd.nearest_areas(feats, areas, max_km=2.0) == [None]

    def test_within_and_beyond_2km(self):
        areas = [bd.Point2(lon=74.0, lat=31.0, district=0), bd.Point2(lon=74.05, lat=31.0, district=0)]
        near = bd.Point2(lon=74.015, lat=31.0, district=0)   # about 1.4 km from the first
        far = bd.Point2(lon=74.025, lat=31.1, district=0)    # about 11 km from both
        assert bd.nearest_areas([near, far], areas, max_km=2.0) == [0, None]


# ---------- stale data report ----------

class TestReport:
    def test_report_lists_names_in_one_source_only_and_ignores_neighbours(self, tmp_path, regions):
        provinces, districts = regions
        n1, w1, r1 = boundary(1, 1, 1000, 74, 31, 75, 32, {"admin_level": "6", "name": "Lahore District"})
        n2, w2, r2 = boundary(2, 2, 1010, 70, 29, 71, 30, {"admin_level": "6", "name": "Bahawalpur District"})
        n3, w3, r3 = boundary(3, 3, 1020, 80, 20, 81, 21, {"admin_level": "6", "name": "Jaisalmer"})
        n4, w4, r4 = boundary(4, 4, 1030, 70, 28, 76, 34, {"admin_level": "4", "name": "Punjab"})
        path = tmp_path / "admin.osm"
        write_osm(path, n1 + n2 + n3 + n4, [w1, w2, w3, w4], [r1, r2, r3, r4])
        scan = bd.scan_osm(path, progress=False)
        text, level = bd.stale_report(districts, provinces, scan.admin_areas, "adm2.geojson", "admin.osm")
        assert level == "6"
        assert "admin_level=6" in text
        only_adm2 = text.split("Only in geoBoundaries ADM2")[1].split("Only in OpenStreetMap")[0]
        only_osm = text.split("Only in OpenStreetMap")[1]
        assert "Karachi" in only_adm2 and "Lahore" not in only_adm2
        assert "Bahawalpur" in only_osm and "Jaisalmer" not in only_osm

    @pytest.fixture
    def located(self, tmp_path):
        """ADM2 has Kalat and South Waziristan; OSM has Qalat (inside Kalat) and North Waziristan (elsewhere)."""
        adm2 = [("Kalat", square(70, 28, 71, 29)), ("South Waziristan", square(72, 30, 73, 31)),
                ("Rawalpindi", square(73, 33, 74, 34))]
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", adm2)
        provinces = bd.load_regions(tmp_path / "geoBoundaries-PAK-ADM1.geojson")
        districts = bd.load_regions(tmp_path / "geoBoundaries-PAK-ADM2.geojson")
        parts = [boundary(1, 1, 1000, 70.2, 28.2, 70.8, 28.8, {"admin_level": "6", "name": "Qalat District"}),
                 boundary(2, 2, 1010, 74.2, 32.2, 74.8, 32.8, {"admin_level": "6", "name": "North Waziristan District"}),
                 boundary(3, 3, 1020, 73.0, 33.0, 74.0, 34.0, {"admin_level": "6", "name": "Rawalpindi District"}),
                 boundary(4, 4, 1030, 73.1, 33.6, 73.5, 34.0, {"admin_level": "6", "name": "Murree District"})]
        path = tmp_path / "admin.osm"
        write_osm(path, sum((p[0] for p in parts), []), [p[1] for p in parts], [p[2] for p in parts])
        scan = bd.scan_osm(path, progress=False)
        text, _ = bd.stale_report(districts, provinces, scan.admin_areas, "adm2.geojson", "admin.osm")
        lines = {line.strip().split("   ")[0]: line for line in text.splitlines() if line.startswith("  ")}
        return lines

    def test_hint_names_the_district_at_the_same_place(self, located):
        assert "Qalat District" in located["Kalat"]
        assert "Kalat" in located["Qalat District"]

    def test_similar_name_somewhere_else_gives_no_hint(self, located):
        assert "North Waziristan" not in located["South Waziristan"]
        assert "Waziristan" not in located["North Waziristan District"].split("North Waziristan District")[1]

    def test_new_district_inside_an_old_one_names_the_old_one(self, located):
        assert "Rawalpindi" in located["Murree District"]


# ---------- reviewed district aliases ----------

class TestDistrictAliases:
    def write(self, tmp_path, text):
        path = tmp_path / "district_aliases.csv"
        path.write_text(text, encoding="utf-8")
        return path

    def test_file_is_read_with_comments_and_blank_lines_skipped(self, tmp_path):
        path = self.write(tmp_path, "# checked by hand\nadm2_name,alias,why\nKalat,Qalat,OSM spelling\n\n"
                                    "Lahore, Lahore City ,common name\n")
        assert bd.load_district_aliases(path) == {"Kalat": ["Qalat"], "Lahore": ["Lahore City"]}

    def test_missing_file_means_no_aliases(self, tmp_path):
        assert bd.load_district_aliases(tmp_path / "nope.csv") == {}

    def test_row_without_an_alias_is_an_error(self, tmp_path):
        with pytest.raises(SystemExit, match="line 2"):
            bd.load_district_aliases(self.write(tmp_path, "adm2_name,alias,why\nKalat,,\n"))

    def test_build_adds_the_aliases(self, tmp_path, osm_file):
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", DISTRICTS)
        osm_file.rename(tmp_path / "pakistan-latest.osm")
        aliases = self.write(tmp_path, "adm2_name,alias,why\nRahim Yar Khan,RYK,short form\n")
        bd.build(tmp_path, tmp_path / "out", progress=False, osm_pattern="*.osm", aliases_path=aliases)
        places = {p["name"]: p for p in json.loads((tmp_path / "out" / "places.json").read_text(encoding="utf-8"))}
        assert "RYK" in places["Rahim Yar Khan"]["aliases"]

    def test_alias_for_an_unknown_district_stops_the_build(self, tmp_path, osm_file):
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", DISTRICTS)
        osm_file.rename(tmp_path / "pakistan-latest.osm")
        aliases = self.write(tmp_path, "adm2_name,alias,why\nAtlantis,Lost City,typo\n")
        with pytest.raises(SystemExit, match="Atlantis"):
            bd.build(tmp_path, tmp_path / "out", progress=False, osm_pattern="*.osm", aliases_path=aliases)


# ---------- finding inputs ----------

class TestFindInput:
    def test_exactly_one_match_is_needed(self, tmp_path):
        (tmp_path / "a-ADM1.geojson").write_text("{}")
        assert bd.find_input(tmp_path, "*ADM1*.geojson").name == "a-ADM1.geojson"
        with pytest.raises(SystemExit):
            bd.find_input(tmp_path, "*ADM2*.geojson")
        (tmp_path / "b-ADM1.geojson").write_text("{}")
        with pytest.raises(SystemExit):
            bd.find_input(tmp_path, "*ADM1*.geojson")


# ---------- reviewed district renames ----------

class TestDistrictRenames:
    def write(self, tmp_path, text):
        path = tmp_path / "district_renames.csv"
        path.write_text(text, encoding="utf-8")
        return path

    def build(self, tmp_path, osm_file, renames):
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM1.geojson", PROVINCES)
        write_geojson(tmp_path / "geoBoundaries-PAK-ADM2.geojson", DISTRICTS)
        osm_file.rename(tmp_path / "pakistan-latest.osm")
        bd.build(tmp_path, tmp_path / "out", progress=False, osm_pattern="*.osm", renames_path=renames)
        places = json.loads((tmp_path / "out" / "places.json").read_text(encoding="utf-8"))
        features = [json.loads(line) for line in
                    (tmp_path / "out" / "features.jsonl").read_text(encoding="utf-8").splitlines()]
        return {p["name"]: p for p in places}, features

    def test_file_is_read(self, tmp_path):
        path = self.write(tmp_path, "# reviewed\nadm2_name,name,why\nIslamabad Capital Territory,Islamabad,city\n")
        assert bd.load_district_renames(path) == {"Islamabad Capital Territory": "Islamabad"}

    def test_missing_file_means_no_renames(self, tmp_path):
        assert bd.load_district_renames(tmp_path / "nope.csv") == {}

    def test_same_district_twice_is_an_error(self, tmp_path):
        with pytest.raises(SystemExit, match="line 3"):
            bd.load_district_renames(self.write(tmp_path, "adm2_name,name,why\nA,B,x\nA,C,y\n"))

    def test_district_named_like_its_province_gets_its_own_name(self, tmp_path, osm_file):
        path = self.write(tmp_path, "adm2_name,name,why\nIslamabad Capital Territory,Islamabad,city\n")
        places, _ = self.build(tmp_path, osm_file, path)
        assert places["Islamabad"]["level"] == "CITY"
        assert places["Islamabad"]["parent"] == "Islamabad Capital Territory"
        assert "Islamabad Capital Territory" in places["Islamabad"]["aliases"]
        assert places["Islamabad Capital Territory"]["level"] == "PROVINCE"
        assert "Islamabad Capital Territory, Islamabad Capital Territory" not in places

    def test_without_renames_the_repeat_gets_the_parent_suffix(self, tmp_path, osm_file):
        places, _ = self.build(tmp_path, osm_file, None)
        assert places["Islamabad Capital Territory, Islamabad Capital Territory"]["level"] == "CITY"

    def test_rename_of_an_unknown_district_stops_the_build(self, tmp_path, osm_file):
        path = self.write(tmp_path, "adm2_name,name,why\nAtlantis,Lost City,typo\n")
        with pytest.raises(SystemExit, match="Atlantis"):
            self.build(tmp_path, osm_file, path)
