"""Builds the place tree and the map features for Clueless from local downloads.

Reads, from the data folder (found by pattern, never by exact name):
  *ADM1*.geojson   geoBoundaries provinces and territories
  *ADM2*.geojson   geoBoundaries districts
  *.osm.pbf        a Geofabrik OpenStreetMap extract of Pakistan

Writes, into the output folder (the data folder unless told otherwise):
  places.json         [{name, level, parent, lat, lon, aliases}]  root, provinces, districts, areas
  features.jsonl      one named shop, amenity, landmark, office, brand or building per line
  towns.json          [{name, place, district, lat, lon, aliases}]  OSM cities and towns, by district
  places-report.txt   districts found in only one of geoBoundaries ADM2 and OpenStreetMap

Everything stays local: nothing is downloaded and nothing is sent anywhere.
OpenStreetMap data is (c) OpenStreetMap contributors, under the ODbL.

Run:  python build_data.py [--data-dir DIR] [--out-dir DIR] [--aliases CSV] [--renames CSV] [--no-progress]
"""

from __future__ import annotations

import argparse
import dataclasses
import datetime
import csv
import json
import math
import re
import sys
import time
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
import osmium
import shapely
from shapely.geometry import shape
from tqdm import tqdm

COUNTRY, PROVINCE, CITY, AREA = "COUNTRY", "PROVINCE", "CITY", "AREA"
LEVEL_ORDER = [COUNTRY, PROVINCE, CITY, AREA]
ROOT_NAME = "Pakistan"

AREA_PLACES = {"suburb", "quarter", "neighbourhood"}
TOWN_PLACES = {"city", "town"}
# the first of these an object has decides its category, e.g. "shop=bakery"
CATEGORY_KEYS = ("shop", "amenity", "tourism", "historic", "office", "building")
FEATURE_KEYS = ("shop", "amenity", "tourism", "historic", "office", "brand")
# the only tags whose values become aliases: signs are in English or Urdu, so names in other
# languages (name:de "Altstadt von Lahore") and alt/old/official names only make rules no sign fires
ALIAS_TAGS = ("name", "name:en", "name:ur")
AREA_MAX_KM = 2.0
PROGRESS_EVERY = 50_000


# ---------- data shapes ----------

@dataclass
class Region:
    name: str
    geom: object


@dataclass
class Place:
    key: str
    name: str
    level: str
    parent_key: str | None
    lat: float
    lon: float
    aliases: list = field(default_factory=list)


@dataclass
class AreaNode:
    osm_id: int
    name: str
    lat: float
    lon: float
    aliases: list


@dataclass
class RawFeature:
    name: str
    name_ur: str | None
    brand: str | None
    category: str
    lat: float
    lon: float
    timestamp: str | None


@dataclass
class AdminArea:
    osm_id: int
    name: str
    admin_level: str
    point: object
    aliases: list


@dataclass
class TownNode:
    osm_id: int
    name: str
    place: str
    lat: float
    lon: float
    aliases: list


@dataclass
class Scan:
    areas: list
    features: list
    admin_areas: list
    has_timestamps: bool
    towns: list = field(default_factory=list)


@dataclass(frozen=True)
class Point2:
    """A point with the index of the district it lies in."""
    lon: float
    lat: float
    district: int


@dataclass
class Summary:
    provinces: int
    districts: int
    areas: int
    features: int
    areas_outside: int
    features_outside: int
    features_with_area: int
    has_timestamps: bool
    towns: int
    district_level: str | None
    seconds: float


# ---------- inputs ----------

def find_input(data_dir: Path, pattern: str) -> Path:
    """The one file in data_dir matching pattern; exits with a message if there are none or several."""
    matches = sorted(Path(data_dir).glob(pattern))
    if len(matches) != 1:
        found = ", ".join(m.name for m in matches) or "none"
        raise SystemExit(f"need exactly one file matching {pattern} in {data_dir}, found: {found}")
    return matches[0]


def load_regions(path: Path) -> list[Region]:
    """Every feature of a geoBoundaries GeoJSON file, named by its shapeName."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    regions = []
    for f in data["features"]:
        geom = shape(f["geometry"])
        if not geom.is_valid:
            geom = geom.buffer(0)
        regions.append(Region(name=f["properties"]["shapeName"].strip(), geom=geom))
    return regions


# ---------- reviewed district aliases ----------

DEFAULT_ALIASES = Path(__file__).resolve().parent / "district_aliases.csv"


def load_district_aliases(path: Path) -> dict[str, list[str]]:
    """Reads the hand-reviewed district aliases: CSV with adm2_name,alias,why; # lines are comments.

    Returns {ADM2 district name: [aliases]}; an empty dict if the file does not exist.
    Exits with a message naming the line if a row has no district name or no alias.
    """
    path = Path(path)
    if not path.exists():
        return {}
    out: dict[str, list[str]] = {}
    with open(path, encoding="utf-8", newline="") as f:
        rows = [(n, row) for n, row in enumerate(csv.reader(f), start=1)
                if row and not row[0].lstrip().startswith("#") and any(c.strip() for c in row)]
    for n, row in rows:
        if [c.strip() for c in row[:2]] == ["adm2_name", "alias"]:
            continue  # header
        name = row[0].strip()
        alias = row[1].strip() if len(row) > 1 else ""
        if not name or not alias:
            raise SystemExit(f"{path.name} line {n}: needs an ADM2 district name and an alias")
        if alias not in out.setdefault(name, []):
            out[name].append(alias)
    return out


# ---------- reviewed district renames ----------

DEFAULT_RENAMES = Path(__file__).resolve().parent / "district_renames.csv"


def load_district_renames(path: Path) -> dict[str, str]:
    """Reads the hand-reviewed district renames: CSV with adm2_name,name,why; # lines are comments.

    Returns {ADM2 district name: name to use}; an empty dict if the file does not exist.
    Exits with a message naming the line if a row is incomplete or renames a district twice.
    """
    path = Path(path)
    if not path.exists():
        return {}
    out: dict[str, str] = {}
    with open(path, encoding="utf-8", newline="") as f:
        rows = [(n, row) for n, row in enumerate(csv.reader(f), start=1)
                if row and not row[0].lstrip().startswith("#") and any(c.strip() for c in row)]
    for n, row in rows:
        if [c.strip() for c in row[:2]] == ["adm2_name", "name"]:
            continue  # header
        old = row[0].strip()
        new = row[1].strip() if len(row) > 1 else ""
        if not old or not new:
            raise SystemExit(f"{path.name} line {n}: needs an ADM2 district name and the name to use")
        if old in out:
            raise SystemExit(f"{path.name} line {n}: {old} is renamed twice")
        out[old] = new
    return out


# ---------- names ----------

def pick_name(tags) -> tuple[str | None, list]:
    """The display name (name:en, else name) and the other names among name, name:en and name:ur
    (each split on ";"), in tag order, without repeats or the display name itself."""
    name = tags.get("name:en") or tags.get("name")
    if not name:
        return None, []
    name = name.strip()
    aliases = []
    for tag in tags:
        if tag.k in ALIAS_TAGS:
            for value in tag.v.split(";"):
                value = value.strip()
                if value and value != name and value not in aliases:
                    aliases.append(value)
    return name, aliases


def admin_key(name: str) -> str:
    """Name used to compare districts across sources: no case, punctuation, spaces or 'district'."""
    name = name.casefold()
    name = re.sub(r"\b(district|agency|tribal)\b", " ", name)
    return re.sub(r"[\W_]+", "", name)


def unique_names(places: list[Place]) -> list[Place]:
    """Renames repeated names to "<name>, <parent>", keeping the plain name as an alias.

    Levels are named from the root down, so a parent's final name is known before its children.
    A name taken at a shallower level stays there and the deeper place is renamed. A name used
    more than once at one level is renamed everywhere at that level. Names are compared without
    case. Returns new Place objects in the input order.
    """
    final: dict[str, Place] = {}
    taken: set[str] = set()
    for level in LEVEL_ORDER:
        at_level = [p for p in places if p.level == level]
        counts = Counter(p.name.casefold() for p in at_level)
        for p in at_level:
            name, aliases = p.name, list(p.aliases)
            if counts[name.casefold()] > 1 or name.casefold() in taken:
                parent_name = final[p.parent_key].name
                name = f"{p.name}, {parent_name}"
                aliases = [p.name] + [a for a in aliases if a != p.name]
                n = 2
                while name.casefold() in taken:  # last resort; only if a place is literally called "X, Y"
                    name = f"{p.name}, {parent_name} ({n})"
                    n += 1
            taken.add(name.casefold())
            final[p.key] = dataclasses.replace(p, name=name, aliases=aliases)
    return [final[p.key] for p in places]


def final_parent_names(places: list[Place]) -> dict:
    """Place key -> its parent's name (None for the root)."""
    by_key = {p.key: p for p in places}
    return {p.key: (by_key[p.parent_key].name if p.parent_key else None) for p in places}


# ---------- geometry ----------

def assign_to_regions(points, regions: list[Region]) -> list[int | None]:
    """For each point, the index of the first region containing it, or None."""
    if not len(points):
        return []
    tree = shapely.STRtree([r.geom for r in regions])
    pairs = tree.query(np.asarray(points, dtype=object), predicate="within")
    result: list[int | None] = [None] * len(points)
    for point_i, region_i in sorted(zip(pairs[0].tolist(), pairs[1].tolist())):
        if result[point_i] is None:
            result[point_i] = region_i
    return result


def _km_xy(lons, lats):
    """Lon/lat in degrees to rough km, accurate enough to compare distances of a few km."""
    lons, lats = np.asarray(lons, dtype=float), np.asarray(lats, dtype=float)
    return lons * 111.320 * np.cos(np.radians(lats)), lats * 110.574


def nearest_areas(points: list[Point2], areas: list[Point2], max_km: float = AREA_MAX_KM,
                  progress: bool = False) -> list[int | None]:
    """For each point, the index of the nearest area in the same district within max_km, or None."""
    result: list[int | None] = [None] * len(points)
    areas_by_district = defaultdict(list)
    for i, a in enumerate(areas):
        areas_by_district[a.district].append(i)
    points_by_district = defaultdict(list)
    for i, p in enumerate(points):
        if p.district in areas_by_district:
            points_by_district[p.district].append(i)
    for district, point_ids in tqdm(points_by_district.items(), desc="nearest areas", unit=" districts",
                                    disable=not progress):
        area_ids = areas_by_district[district]
        ax, ay = _km_xy([areas[i].lon for i in area_ids], [areas[i].lat for i in area_ids])
        px, py = _km_xy([points[i].lon for i in point_ids], [points[i].lat for i in point_ids])
        tree = shapely.STRtree(shapely.points(ax, ay))
        pairs = tree.query_nearest(shapely.points(px, py), max_distance=max_km, all_matches=False)
        for p_local, a_local in zip(pairs[0].tolist(), pairs[1].tolist()):
            result[point_ids[p_local]] = area_ids[a_local]
    return result


def _way_centre(nodes) -> tuple[float, float] | None:
    """Centroid of a closed way's polygon (shoelace), else the mean of its nodes; None if a node has no location."""
    coords = []
    for n in nodes:
        if not n.location.valid():
            return None
        coords.append((n.lon, n.lat))
    if not coords:
        return None
    if len(coords) >= 4 and coords[0] == coords[-1]:
        a = cx = cy = 0.0
        for (x0, y0), (x1, y1) in zip(coords, coords[1:]):
            cross = x0 * y1 - x1 * y0
            a += cross
            cx += (x0 + x1) * cross
            cy += (y0 + y1) * cross
        if abs(a) > 1e-15:
            return cx / (3 * a), cy / (3 * a)
        coords = coords[:-1]
    return sum(c[0] for c in coords) / len(coords), sum(c[1] for c in coords) / len(coords)


# ---------- OSM scan ----------

def _timestamp(obj) -> str | None:
    ts = obj.timestamp
    if ts is None or ts.timestamp() <= 0:  # osmium reports a missing timestamp as 1970-01-01
        return None
    return ts.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _category(tags) -> str:
    for key in CATEGORY_KEYS:
        if key in tags:
            return f"{key}={tags[key]}"
    return "brand"


def _is_feature(tags) -> bool:
    return any(k in tags for k in FEATURE_KEYS) or "building" in tags


def scan_osm(path: Path, progress: bool = True) -> Scan:
    """One pass over an OSM file: area nodes, town nodes, named features, and administrative boundary areas."""
    areas, features, admin, towns = [], [], [], []
    wkb = osmium.geom.WKBFactory()
    processor = (osmium.FileProcessor(str(path))
                 .with_locations()
                 .with_areas(osmium.filter.TagFilter(("boundary", "administrative")))
                 .with_filter(osmium.filter.KeyFilter("name", "name:en")))
    bar = tqdm(desc="scanning OSM", unit=" objects", unit_scale=True, disable=not progress, mininterval=0.5)
    seen = 0
    for obj in processor:
        seen += 1
        if seen % PROGRESS_EVERY == 0:
            bar.update(PROGRESS_EVERY)
        tags = obj.tags
        if obj.is_area():
            if tags.get("boundary") == "administrative" and "admin_level" in tags:
                name, aliases = pick_name(tags)
                try:
                    geom = shapely.from_wkb(bytes.fromhex(wkb.create_multipolygon(obj)))
                except RuntimeError:
                    continue  # broken boundary geometry; skipped
                admin.append(AdminArea(obj.orig_id(), name, tags["admin_level"],
                                       geom.representative_point(), aliases))
            continue
        if obj.is_node():
            name, aliases = pick_name(tags)
            if name is None:
                continue
            if tags.get("place") in AREA_PLACES:
                areas.append(AreaNode(obj.id, name, obj.location.lat, obj.location.lon, aliases))
            if tags.get("place") in TOWN_PLACES:
                towns.append(TownNode(obj.id, name, tags["place"], obj.location.lat, obj.location.lon, aliases))
            if _is_feature(tags):
                features.append(RawFeature(name, tags.get("name:ur"), tags.get("brand"), _category(tags),
                                           obj.location.lat, obj.location.lon, _timestamp(obj)))
        elif obj.is_way():
            if not _is_feature(tags):
                continue
            name, _ = pick_name(tags)
            centre = _way_centre(obj.nodes) if name else None
            if centre is None:
                continue
            features.append(RawFeature(name, tags.get("name:ur"), tags.get("brand"), _category(tags),
                                       centre[1], centre[0], _timestamp(obj)))
    bar.update(seen % PROGRESS_EVERY)
    bar.close()
    has_ts = any(f.timestamp for f in features)
    return Scan(areas, features, admin, has_ts, towns)


# ---------- stale data report ----------

def _inside(admin_areas, provinces):
    pakistan = shapely.union_all([p.geom for p in provinces])
    return [a for a in admin_areas if a.name and pakistan.contains(a.point)]


def stale_report(districts: list[Region], provinces: list[Region], admin_areas: list[AdminArea],
                 adm2_label: str, osm_label: str) -> tuple[str, str | None]:
    """Compares ADM2 district names with OSM's district boundaries. Returns (report text, OSM district level)."""
    inside = _inside(admin_areas, provinces)
    by_level = defaultdict(list)
    for a in inside:
        by_level[a.admin_level].append(a)
    adm2 = {admin_key(d.name): d.name for d in districts}

    overlap = {lv: len(adm2.keys() & {admin_key(a.name) for a in items}) for lv, items in by_level.items()}
    level = max(overlap, key=lambda lv: (overlap[lv], -int(lv) if lv.isdigit() else -99)) if overlap else None

    lines = ["Stale data check: geoBoundaries ADM2 districts vs OpenStreetMap district boundaries",
             f"ADM2 file: {adm2_label}", f"OSM file:  {osm_label}", "",
             "Administrative boundaries inside Pakistan in the OSM file, by admin_level:"]
    for lv in sorted(by_level, key=lambda x: int(x) if x.isdigit() else 99):
        sample = ", ".join(sorted(a.name for a in by_level[lv])[:4])
        lines.append(f"  admin_level={lv}: {len(by_level[lv])} (names in common with ADM2: {overlap[lv]}; e.g. {sample})")
    if level is None:
        lines.append("", )
        lines.append("No administrative boundaries inside Pakistan were found, so nothing was compared.")
        return "\n".join(lines) + "\n", None

    osm = {admin_key(a.name): a.name for a in by_level[level]}
    osm_point = {admin_key(a.name): a.point for a in by_level[level]}
    adm2_geom = {admin_key(d.name): d.geom for d in districts}

    def same_place(source: str, key: str) -> list[str]:
        """Districts of the other source at this place: OSM points inside an ADM2 polygon, or the reverse."""
        if source == "adm2":
            geom = adm2_geom[key]
            return sorted(osm[k] for k, pt in osm_point.items() if geom.contains(pt))
        pt = osm_point[key]
        return sorted(adm2[k] for k, g in adm2_geom.items() if g.contains(pt))
    lines += ["",
              f"Pakistan's districts are admin_level={level} in OSM: that level shares the most names with ADM2.",
              "Names are compared without case, spaces, punctuation and the words district/agency/tribal.",
              "A hint names the districts of the other source at the same place: for an ADM2 district, the OSM",
              "districts whose label point lies inside it; for an OSM district, the ADM2 district holding its point.",
              f"ADM2 districts: {len(adm2)}   OSM districts: {len(osm)}   in both: {len(adm2.keys() & osm.keys())}"]

    def section(title, source, mine, other):
        missing = sorted(mine.keys() - other.keys(), key=lambda k: mine[k])
        out = ["", f"{title} ({len(missing)}):"]
        for k in missing:
            there = same_place(source, k)
            hint = f"   (at the same place in the other source: {', '.join(there)})" if there else ""
            out.append(f"  {mine[k]}{hint}")
        return out

    lines += section("Only in geoBoundaries ADM2", "adm2", adm2, osm)
    lines += section("Only in OpenStreetMap", "osm", osm, adm2)
    lines += ["", "Nothing was changed automatically: the place tree uses the ADM2 districts as they are.",
              "Review these by hand; a name in one source only may be a spelling difference, a district",
              "split or merged since the ADM2 data was made, or a gap in OSM."]
    return "\n".join(lines) + "\n", level


# ---------- build ----------

def _merge_areas(areas: list[AreaNode], districts_of: list[int | None]):
    """Drops areas outside every district and merges areas with the same name (any case) in one district."""
    groups: dict[tuple[int, str], list[AreaNode]] = {}
    for a, d in zip(areas, districts_of):
        if d is not None:
            groups.setdefault((d, a.name.casefold()), []).append(a)
    merged = []
    for (d, _), group in groups.items():
        aliases = []
        for a in group:
            for alias in [a.name] + a.aliases:
                if alias != group[0].name and alias not in aliases:
                    aliases.append(alias)
        merged.append((d, AreaNode(group[0].osm_id, group[0].name,
                                   sum(a.lat for a in group) / len(group),
                                   sum(a.lon for a in group) / len(group), aliases)))
    return merged


def _osm_aliases(name: str, admin_areas: list[AdminArea], level: str | None) -> list:
    """Every name OSM gives the boundary at this level with the same compared name."""
    if level is None:
        return []
    out = []
    for a in admin_areas:
        if a.admin_level == level and admin_key(a.name) == admin_key(name):
            for alias in [a.name] + a.aliases:
                if alias != name and alias not in out:
                    out.append(alias)
    return out


def _province_parents(districts, provinces):
    parents = assign_to_regions([d.geom.centroid for d in districts], provinces)
    for i, p in enumerate(parents):
        if p is None:  # centroid outside every province (odd shapes): use the biggest overlap
            overlaps = [d.geom.intersection(pr.geom).area for d in [districts[i]] for pr in provinces]
            parents[i] = int(np.argmax(overlaps))
    return parents


def build(data_dir: Path, out_dir: Path, progress: bool = True, osm_pattern: str = "*.osm.pbf",
          aliases_path: Path | None = None, renames_path: Path | None = None) -> Summary:
    """Reads the downloads in data_dir and writes places.json, features.jsonl and places-report.txt to out_dir.

    aliases_path: the reviewed district aliases CSV; None or a missing file means none (the command
    line passes tools/district_aliases.csv). Exits with a message if it names a district that is not
    in the ADM2 file.
    renames_path: the reviewed district renames CSV, the same way. A renamed district keeps its ADM2
    name as an alias. Exits with a message if it names a district that is not in the ADM2 file.
    """
    started = time.perf_counter()
    data_dir, out_dir = Path(data_dir), Path(out_dir)
    adm1_path = find_input(data_dir, "*ADM1*.geojson")
    adm2_path = find_input(data_dir, "*ADM2*.geojson")
    osm_path = find_input(data_dir, osm_pattern)
    out_dir.mkdir(parents=True, exist_ok=True)

    provinces, districts = load_regions(adm1_path), load_regions(adm2_path)
    reviewed = load_district_aliases(aliases_path) if aliases_path is not None else {}
    renames = load_district_renames(renames_path) if renames_path is not None else {}
    unknown = sorted((set(reviewed) | set(renames)) - {d.name for d in districts})
    if unknown:
        raise SystemExit(f"district aliases or renames name districts not in {adm2_path.name}: {', '.join(unknown)}")
    district_province = _province_parents(districts, provinces)
    scan = scan_osm(osm_path, progress=progress)

    report, district_level = stale_report(districts, provinces, scan.admin_areas, adm2_path.name, osm_path.name)
    inside = _inside(scan.admin_areas, provinces)

    area_district = assign_to_regions(
        [shapely.Point(a.lon, a.lat) for a in tqdm(scan.areas, desc="areas to districts", unit=" areas",
                                                   disable=not progress)], districts)
    merged_areas = _merge_areas(scan.areas, area_district)

    country = shapely.union_all([p.geom for p in provinces]).centroid
    places = [Place("root", ROOT_NAME, COUNTRY, None, country.y, country.x, _osm_aliases(ROOT_NAME, inside, "2"))]
    for i, p in enumerate(provinces):
        c = p.geom.centroid
        places.append(Place(f"adm1:{i}", p.name, PROVINCE, "root", c.y, c.x, _osm_aliases(p.name, inside, "4")))
    for i, d in enumerate(districts):
        c = d.geom.centroid
        name = renames.get(d.name, d.name)
        aliases = [d.name] if name != d.name else []
        aliases += [a for a in _osm_aliases(d.name, inside, district_level) if a not in aliases]
        aliases += [a for a in reviewed.get(d.name, []) if a not in aliases]
        aliases = [a for a in aliases if a != name]
        places.append(Place(f"adm2:{i}", name, CITY, f"adm1:{district_province[i]}", c.y, c.x, aliases))
    for d, a in merged_areas:
        places.append(Place(f"osm:n{a.osm_id}", a.name, AREA, f"adm2:{d}", a.lat, a.lon, a.aliases))
    places = unique_names(places)
    parent_name = final_parent_names(places)
    name_of = {p.key: p.name for p in places}

    with open(out_dir / "places.json", "w", encoding="utf-8") as f:
        f.write("[\n")
        f.write(",\n".join(json.dumps({"name": p.name, "level": p.level, "parent": parent_name[p.key],
                                       "lat": round(p.lat, 6), "lon": round(p.lon, 6), "aliases": p.aliases},
                                      ensure_ascii=False) for p in places))
        f.write("\n]\n")

    feature_district = assign_to_regions(
        [shapely.Point(x.lon, x.lat) for x in tqdm(scan.features, desc="features to districts", unit=" features",
                                                   unit_scale=True, disable=not progress)], districts)
    kept = [(x, d) for x, d in zip(scan.features, feature_district) if d is not None]
    area_points = [Point2(a.lon, a.lat, d) for d, a in merged_areas]
    area_keys = [f"osm:n{a.osm_id}" for _, a in merged_areas]
    nearest = nearest_areas([Point2(x.lon, x.lat, d) for x, d in kept], area_points, AREA_MAX_KM, progress)

    with_area = 0
    with open(out_dir / "features.jsonl", "w", encoding="utf-8") as f:
        for (x, d), a in tqdm(list(zip(kept, nearest)), desc="writing features", unit=" features",
                              unit_scale=True, disable=not progress):
            area = name_of[area_keys[a]] if a is not None else None
            with_area += area is not None
            f.write(json.dumps({"name": x.name, "name_ur": x.name_ur, "brand": x.brand, "category": x.category,
                                "lat": round(x.lat, 6), "lon": round(x.lon, 6), "timestamp": x.timestamp,
                                "city": name_of[f"adm2:{d}"], "area": area}, ensure_ascii=False))
            f.write("\n")

    town_district = assign_to_regions([shapely.Point(t.lon, t.lat) for t in scan.towns], districts)
    towns = [{"name": t.name, "place": t.place, "district": name_of[f"adm2:{d}"], "lat": round(t.lat, 6),
              "lon": round(t.lon, 6), "aliases": t.aliases}
             for t, d in zip(scan.towns, town_district) if d is not None]
    with open(out_dir / "towns.json", "w", encoding="utf-8") as f:
        f.write("[\n")
        f.write(",\n".join(json.dumps(t, ensure_ascii=False) for t in towns))
        f.write("\n]\n")

    (out_dir / "places-report.txt").write_text(report, encoding="utf-8")
    return Summary(provinces=len(provinces), districts=len(districts), areas=len(merged_areas),
                   features=len(kept), areas_outside=sum(d is None for d in area_district),
                   features_outside=len(scan.features) - len(kept), features_with_area=with_area,
                   has_timestamps=scan.has_timestamps, towns=len(towns), district_level=district_level,
                   seconds=time.perf_counter() - started)


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    default_data = Path(__file__).resolve().parent.parent / "data"
    parser = argparse.ArgumentParser(description="Build places.json and features.jsonl from local downloads.")
    parser.add_argument("--data-dir", type=Path, default=default_data, help="folder with the downloads")
    parser.add_argument("--out-dir", type=Path, default=None, help="where to write (default: the data folder)")
    parser.add_argument("--no-progress", action="store_true", help="hide progress bars")
    parser.add_argument("--renames", type=Path, default=DEFAULT_RENAMES,
                        help="reviewed district renames CSV (default: district_renames.csv next to this script)")
    parser.add_argument("--aliases", type=Path, default=DEFAULT_ALIASES,
                        help="reviewed district aliases CSV (default: district_aliases.csv next to this script)")
    args = parser.parse_args(argv)
    out_dir = args.out_dir or args.data_dir
    s = build(args.data_dir, out_dir, progress=not args.no_progress, aliases_path=args.aliases,
              renames_path=args.renames)
    print()
    print(f"provinces:  {s.provinces}")
    print(f"districts:  {s.districts}")
    print(f"areas:      {s.areas}   (outside every district, dropped: {s.areas_outside})")
    print(f"features:   {s.features}   (with an area: {s.features_with_area}; "
          f"outside every district, dropped: {s.features_outside})")
    print(f"towns:      {s.towns}   (OSM place=city or town, with the district holding them)")
    print(f"OSM edit timestamps in the file: {'yes' if s.has_timestamps else 'no'}")
    print(f"OSM district admin_level: {s.district_level}")
    for name in ("places.json", "features.jsonl", "towns.json", "places-report.txt"):
        size = (out_dir / name).stat().st_size
        print(f"wrote {out_dir / name} ({size / 1_000_000:.1f} MB)")
    print(f"took {s.seconds:.0f} s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
