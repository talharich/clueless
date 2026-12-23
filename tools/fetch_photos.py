"""Fetches openly licensed, geotagged photos from all over Pakistan, for training and testing.

Sources:
  Mapillary          street-level photos, CC BY-SA 4.0, faces and number plates blurred by Mapillary.
                     Needs MAPILLARY_ACCESS_TOKEN (read from the environment or model-server/.env).
  Wikimedia Commons  only CC BY, CC BY-SA, CC0 and public domain JPEGs at least 1000 px wide.

Where: sample points spread over every district in data/places.json, using data/towns.json (a few
towns per district, chosen by a stable hash) or the district's centre when it has no towns. Around
each point it takes up to N Mapillary photos (at most one per capture sequence, no panoramas).
Wikimedia is slower (about 10 s a search), so it is searched only at each district's first point,
for up to M photos within 5 km.

Writes, into data/photos/ (never committed):
  <source>/<id>.jpg   the photo (Mapillary 1024 px thumbnail, Wikimedia 1024 px wide)
  photos.csv          id, file, source, licence, author, page_url, captured, split. No location at all,
                      so the system and its agents can be given this file and nothing more.
  ground-truth.csv    id, lat, lon, province, district, point, sequence, precision: for the evaluator
                      only. precision is gps here (empty in older files means gps); photos from
                      import_photos.py can be area or district, with no lat and lon.
  rejected.csv        photos that are not ground-level views of a place (see photo_check.py), never
                      fetched again.

Every new photo goes through photo_check.py, so the model server must be running (--model-server).

The split is by sample point (about one in five points is "test"), so nearby photos of the same
street never end up on both sides. Run it again to add more; files already there are kept.

Run:  python fetch_photos.py [--points-per-district 3] [--mapillary 2] [--wikimedia 2]
"""

from __future__ import annotations

import argparse
import csv
import datetime
import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path

import shapely
from shapely.geometry import shape
from tqdm import tqdm

import photo_check
import photo_split

ROOT = Path(__file__).resolve().parent.parent
MAPILLARY_URL = "https://graph.mapillary.com/images"
WIKIMEDIA_URL = "https://commons.wikimedia.org/w/api.php"
USER_AGENT = "clueless-photo-fetch/0.1 (university geolocation project; python urllib)"
MAPILLARY_BOX_DEG = 0.02
# images asked for per sample point; Mapillary allows up to 2000 in a box this small. With 50, most
# points showed a single uploader (Lahore: 1); with 2000, more (Lahore: 14, Islamabad: 7).
MAPILLARY_LIMIT = 2000
WIKIMEDIA_RADIUS_M = 5000
MIN_WIKIMEDIA_WIDTH = 1000
MANIFEST_COLUMNS = ["id", "file", "source", "licence", "author", "page_url", "captured", "split"]
TRUTH_COLUMNS = ["id", "lat", "lon", "province", "district", "point", "sequence", "precision"]


def _stable(text: str) -> int:
    return int(hashlib.sha1(text.encode("utf-8")).hexdigest(), 16)


# ---------- where to look ----------

@dataclass(frozen=True)
class SamplePoint:
    district: str
    kind: str      # "town" or "centroid"
    name: str
    lat: float
    lon: float

    @property
    def key(self) -> str:
        return f"{self.district}|{self.name}"


def sample_points(places: list[dict], towns: list[dict], per_district: int) -> list[SamplePoint]:
    """Up to per_district towns in every district (stable choice), or the district centre if it has none."""
    by_district: dict[str, list[dict]] = {}
    for t in towns:
        by_district.setdefault(t["district"], []).append(t)
    points = []
    for p in places:
        if p["level"] != "CITY":
            continue
        mine = sorted(by_district.get(p["name"], []), key=lambda t: _stable(p["name"] + "|" + t["name"]))
        if mine:
            points += [SamplePoint(p["name"], "town", t["name"], t["lat"], t["lon"]) for t in mine[:per_district]]
        else:
            points.append(SamplePoint(p["name"], "centroid", p["name"], p["lat"], p["lon"]))
    return points


def split_for(point_key: str) -> str:
    """About one sample point in five is "test"; all photos from one point share its split."""
    return "test" if _stable(point_key) % 5 == 0 else "train"


# ---------- photos from each source ----------

@dataclass
class Record:
    source: str
    source_id: str
    image_url: str
    page_url: str
    licence: str
    author: str
    captured: str
    lat: float
    lon: float
    sequence: str = ""

    @property
    def id(self) -> str:
        return f"{self.source}-{self.source_id}"


def pick_mapillary(images: list[dict], used_sequences: set, n: int) -> list[dict]:
    """At most n images, no panoramas, none without a thumbnail or a location, one per sequence never
    used before."""
    out = []
    for img in images:
        seq = img.get("sequence") or img["id"]
        if len(out) >= n:
            break
        if (img.get("is_pano") or not img.get("thumb_1024_url") or seq in used_sequences
                or not (img.get("computed_geometry") or {}).get("coordinates")):
            continue
        used_sequences.add(seq)
        out.append(img)
    return out


def mapillary_record(img: dict) -> Record:
    lon, lat = img["computed_geometry"]["coordinates"][:2]
    captured = ""
    if img.get("captured_at"):
        captured = datetime.datetime.fromtimestamp(img["captured_at"] / 1000, datetime.timezone.utc).date().isoformat()
    return Record("mapillary", str(img["id"]), img["thumb_1024_url"], f"https://www.mapillary.com/app/?pKey={img['id']}",
                  "CC BY-SA 4.0", (img.get("creator") or {}).get("username", ""), captured, lat, lon,
                  img.get("sequence", ""))


def _open_licence(name: str) -> bool:
    n = name.strip().upper()
    if n.startswith("CC0") or n in ("PUBLIC DOMAIN", "PD"):
        return True
    return n.startswith("CC BY") and not re.search(r"\bN[CD]\b", n)


def wikimedia_record(page: dict, page_id: str = "") -> Record | None:
    """A record for an openly licensed JPEG at least MIN_WIKIMEDIA_WIDTH wide, else None."""
    info = (page.get("imageinfo") or [{}])[0]
    meta = info.get("extmetadata", {})
    licence = meta.get("LicenseShortName", {}).get("value", "")
    coords = (page.get("coordinates") or [{}])[0]
    if (info.get("mime") != "image/jpeg" or info.get("width", 0) < MIN_WIKIMEDIA_WIDTH
            or not _open_licence(licence) or "lat" not in coords or not info.get("thumburl")):
        return None
    author = re.sub(r"\s+", " ", re.sub(r"<.*?>", "", meta.get("Artist", {}).get("value", ""))).strip()
    date = meta.get("DateTimeOriginal", {}).get("value", "")
    captured = date[:10] if re.match(r"\d{4}-\d{2}-\d{2}", date) else ""
    return Record("wikimedia", page_id or page["title"], info["thumburl"], info.get("descriptionurl", ""), licence,
                  author, captured, coords["lat"], coords["lon"])


# ---------- ground truth ----------

class Locator:
    """Gives the (province, district) of a point, using the ADM2 polygons and the place tree's names."""

    def __init__(self, data_dir: Path, places: list[dict]):
        adm2 = sorted(Path(data_dir).glob("*ADM2*.geojson"))
        if len(adm2) != 1:
            raise SystemExit(f"need exactly one *ADM2*.geojson in {data_dir}")
        features = json.loads(adm2[0].read_text(encoding="utf-8"))["features"]
        geoms = []
        for f in features:
            g = shape(f["geometry"])
            geoms.append(g if g.is_valid else g.buffer(0))
        self.names = [f["properties"]["shapeName"].strip() for f in features]
        self.tree = shapely.STRtree(geoms)
        self.geoms = geoms
        tree_name, parent = {}, {}
        for p in places:
            if p["level"] == "CITY":
                parent[p["name"]] = p["parent"]
                for n in [p["name"]] + p["aliases"]:
                    tree_name.setdefault(n, p["name"])
        self.tree_name, self.parent = tree_name, parent

    def __call__(self, lat: float, lon: float):
        pt = shapely.Point(lon, lat)
        for i in self.tree.query(pt):
            if self.geoms[i].contains(pt):
                district = self.tree_name.get(self.names[i])
                return (self.parent[district], district) if district else None
        return None


# ---------- the web ----------

class Web:
    """Plain urllib with a timeout, a few retries and a short pause between calls."""

    def __init__(self, pause: float = 0.2):
        self.pause = pause

    def _open(self, req):
        for attempt in range(4):
            try:
                time.sleep(self.pause)
                return urllib.request.urlopen(req, timeout=60)
            except urllib.error.HTTPError as e:
                if e.code not in (429, 500, 502, 503, 504) or attempt == 3:
                    raise
            except urllib.error.URLError:
                if attempt == 3:
                    raise
            time.sleep(2 ** attempt * 2)

    def json(self, url: str, params: dict, headers: dict | None = None):
        req = urllib.request.Request(url + "?" + urllib.parse.urlencode(params),
                                     headers={"User-Agent": USER_AGENT, **(headers or {})})
        with self._open(req) as r:
            return json.load(r)

    def download(self, url: str, path: Path):
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with self._open(req) as r:
            data = r.read()
        tmp = path.with_suffix(".part")
        tmp.write_bytes(data)
        tmp.replace(path)


# ---------- run ----------

@dataclass
class Summary:
    points: int
    kept: int
    by_source: dict
    test: int
    failed: int


def _read_csv(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


REPLACE_TRIES = 10


def _write_csv(path: Path, columns: list[str], rows: list[dict]):
    """Writes the rows to a .part file, then puts it in place. On Windows another program (a virus
    scanner, the search indexer) can hold a file that was just written, so a refused replace is
    tried again, up to REPLACE_TRIES times, a moment apart; then the error is raised."""
    tmp = path.with_suffix(".part")
    with open(tmp, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=columns, lineterminator="\n")
        w.writeheader()
        w.writerows(rows)
    for attempt in range(REPLACE_TRIES):
        try:
            os.replace(tmp, path)
            return
        except PermissionError:
            if attempt == REPLACE_TRIES - 1:
                raise
            time.sleep(0.2 * (attempt + 1))


def run(data_dir: Path, out_dir: Path, web, per_district_points: int, mapillary_per_point: int,
        wikimedia_per_district: int, sources=("mapillary", "wikimedia"), token: str = "", progress: bool = True,
        log=print, check=None, uploader_split=None, max_per_uploader=None,
        wikimedia_points_per_district: int = 1) -> Summary:
    """Fetches photos around every sample point into out_dir. check(row, image_path) gives the reason a
    downloaded photo is rejected, or None to keep it (see photo_check.check); None means keep every
    photo. A rejected photo's file is deleted and it is listed in rejected.csv, so it is never
    fetched again.

    uploader_split(key) gives the split of an uploader (see photo_split); None keeps the old split
    by sample point. With it, a photo with no uploader name is skipped, a sample point keeps the
    split of its first photo (a photo from an uploader of another split is skipped there), and
    max_per_uploader, if given, caps the photos per uploader across the whole set, counting those
    already in it.

    Wikimedia is searched at the first wikimedia_points_per_district sample points of each district
    (1: only the first, as its search is slow), keeping up to wikimedia_per_district photos a search."""
    data_dir, out_dir = Path(data_dir), Path(out_dir)
    places = json.loads((data_dir / "places.json").read_text(encoding="utf-8"))
    towns = json.loads((data_dir / "towns.json").read_text(encoding="utf-8"))
    locate = Locator(data_dir, places)
    points = sample_points(places, towns, per_district_points)
    out_dir.mkdir(parents=True, exist_ok=True)

    manifest = _read_csv(out_dir / "photos.csv")
    truth = {r["id"]: r for r in _read_csv(out_dir / "ground-truth.csv")}
    have = {r["id"] for r in manifest} | photo_check.rejected_ids(out_dir)
    per_uploader: dict[str, int] = {}
    for r in manifest:
        k = photo_split.uploader_key(r["author"])
        if k:
            per_uploader[k] = per_uploader.get(k, 0) + 1
    point_split = {truth[r["id"]]["point"]: r["split"] for r in manifest if r["id"] in truth}
    used_sequences = {r["sequence"] for r in truth.values() if r.get("sequence")}
    failed = 0
    wikimedia_searches: dict[str, int] = {}

    def keep(rec: Record, point: SamplePoint) -> bool:
        """Downloads, checks and adds one photo; True if it was added."""
        nonlocal failed
        if rec.id in have:
            return False
        key = photo_split.uploader_key(rec.author)
        if uploader_split is not None:
            if key is None:
                return False
            if max_per_uploader is not None and per_uploader.get(key, 0) >= max_per_uploader:
                return False
            split = uploader_split(key)
            if point_split.get(point.key, split) != split:
                return False
        else:
            split = split_for(point.key)
        where = locate(rec.lat, rec.lon)
        if where is None:
            return False
        rel = f"{rec.source}/{rec.id}.jpg"
        path = out_dir / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        if not path.exists():
            try:
                web.download(rec.image_url, path)
            except Exception as e:  # one bad photo must not stop the run
                failed += 1
                log(f"  download failed for {rec.id}: {e}")
                return False
        row = {"id": rec.id, "file": rel, "source": rec.source, "licence": rec.licence,
               "author": rec.author, "page_url": rec.page_url, "captured": rec.captured, "split": split}
        reason = check(row, path) if check is not None else None
        if reason is not None:
            path.unlink(missing_ok=True)
            photo_check.add_rejected(out_dir, [{"id": rec.id, "split": split, "source": rec.source,
                                                "reason": reason, "ground_share": ""}])
            have.add(rec.id)
            log(f"  {rec.id} rejected: {reason}")
            return False
        manifest.append(row)
        truth[rec.id] = {"id": rec.id, "lat": round(rec.lat, 6), "lon": round(rec.lon, 6), "province": where[0],
                         "district": where[1], "point": point.key, "sequence": rec.sequence, "precision": "gps"}
        have.add(rec.id)
        if key:
            per_uploader[key] = per_uploader.get(key, 0) + 1
        point_split.setdefault(point.key, split)
        return True

    for point in tqdm(points, desc="sample points", unit=" points", disable=not progress):
        if "mapillary" in sources and mapillary_per_point > 0:
            d = MAPILLARY_BOX_DEG
            try:
                reply = web.json(MAPILLARY_URL, {
                    "bbox": f"{point.lon - d},{point.lat - d},{point.lon + d},{point.lat + d}", "limit": MAPILLARY_LIMIT,
                    "fields": "id,captured_at,computed_geometry,sequence,creator,thumb_1024_url,is_pano"},
                    {"Authorization": f"OAuth {token}"} if token else None)
                kept_here = 0
                candidates = pick_mapillary(reply.get("data", []), used_sequences, len(reply.get("data", [])))
                # uploaders with the fewest photos in the set first, so a few heavy uploaders don't crowd out new ones
                candidates.sort(key=lambda img: per_uploader.get(
                    photo_split.uploader_key((img.get("creator") or {}).get("username", "")) or "", 0))
                for img in candidates:
                    if kept_here >= mapillary_per_point:
                        break
                    kept_here += keep(mapillary_record(img), point)
            except Exception as e:
                failed += 1
                log(f"  Mapillary failed near {point.key}: {e}")
        if ("wikimedia" in sources and wikimedia_per_district > 0
                and wikimedia_searches.get(point.district, 0) < wikimedia_points_per_district):
            wikimedia_searches[point.district] = wikimedia_searches.get(point.district, 0) + 1
            try:
                reply = web.json(WIKIMEDIA_URL, {
                    "action": "query", "format": "json", "generator": "geosearch",
                    "ggscoord": f"{point.lat}|{point.lon}", "ggsradius": WIKIMEDIA_RADIUS_M, "ggslimit": 20,
                    "ggsnamespace": 6, "prop": "imageinfo|coordinates", "iiprop": "url|mime|size|extmetadata",
                    "iiurlwidth": 1024})
                pages = (reply.get("query") or {}).get("pages") or {}
                taken = 0
                for page_id in sorted(pages, key=lambda k: int(k) if str(k).lstrip("-").isdigit() else 0):
                    if taken >= wikimedia_per_district:
                        break
                    rec = wikimedia_record(pages[page_id], str(page_id))
                    if rec is not None and rec.id not in have:
                        taken += keep(rec, point)
            except Exception as e:
                failed += 1
                log(f"  Wikimedia failed near {point.key}: {e}")
        # save as we go, so a stopped run keeps what it has
        _write_csv(out_dir / "photos.csv", MANIFEST_COLUMNS, manifest)
        _write_csv(out_dir / "ground-truth.csv", TRUTH_COLUMNS, [truth[r["id"]] for r in manifest])

    _write_csv(out_dir / "photos.csv", MANIFEST_COLUMNS, manifest)
    _write_csv(out_dir / "ground-truth.csv", TRUTH_COLUMNS, [truth[r["id"]] for r in manifest])
    by_source: dict[str, int] = {}
    for r in manifest:
        by_source[r["source"]] = by_source.get(r["source"], 0) + 1
    return Summary(len(points), len(manifest), by_source, sum(r["split"] == "test" for r in manifest), failed)


def mapillary_token() -> str:
    if os.environ.get("MAPILLARY_ACCESS_TOKEN"):
        return os.environ["MAPILLARY_ACCESS_TOKEN"].strip()
    env = ROOT / "model-server" / ".env"
    if env.exists():
        for line in env.read_text(encoding="utf-8").splitlines():
            if line.startswith("MAPILLARY_ACCESS_TOKEN="):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Fetch openly licensed geotagged photos of Pakistan.")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--out-dir", type=Path, default=ROOT / "data" / "photos")
    parser.add_argument("--points-per-district", type=int, default=3)
    parser.add_argument("--mapillary", type=int, default=2, help="photos per sample point")
    parser.add_argument("--wikimedia", type=int, default=2, help="photos per district")
    parser.add_argument("--no-progress", action="store_true")
    parser.add_argument("--model-server", default=photo_check.DEFAULT_SERVER,
                        help="the model server, for checking that each photo shows a place from the ground")
    args = parser.parse_args(argv)
    scorer = photo_check.ModelServerScorer(args.model_server)
    token = mapillary_token()
    sources = ("mapillary", "wikimedia") if token else ("wikimedia",)
    if not token:
        print("no MAPILLARY_ACCESS_TOKEN found: fetching from Wikimedia Commons only")
    s = run(args.data_dir, args.out_dir, Web(), args.points_per_district, args.mapillary, args.wikimedia,
            sources, token, progress=not args.no_progress,
            check=lambda row, path: photo_check.check(row, path, scorer))
    print(f"sample points: {s.points}")
    print(f"photos: {s.kept} ({', '.join(f'{k} {v}' for k, v in sorted(s.by_source.items()))}); "
          f"test: {s.test}, train: {s.kept - s.test}; failed calls: {s.failed}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
