"""Candidate points for the GeoCLIP spike: roads and towns inside Pakistan, from the OSM extract only.
Our photos' locations are never read here.

  - every place=city, town, village, suburb node with a name;
  - for every 0.02-degree cell (about 2 km) that a motorway, trunk, primary, secondary, tertiary,
    unclassified, residential or living_street road passes through: the first road node in it.

Points outside every district polygon are dropped. Writes data/geoclip/candidates.csv
(lat, lon, province, district, kind), sorted, so the same extract always gives the same file.
Run from the repository root:  tools/.venv/Scripts/python spikes/geoclip/candidates.py   (minutes)"""

import csv
import json
import sys
from pathlib import Path

import osmium

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import fetch_photos as fp  # noqa: E402

CELL = 0.02
PLACES = {"city", "town", "village", "suburb"}
ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street"}


def main():
    data = ROOT / "data"
    pbf = next(data.glob("*.osm.pbf"))
    points, cells = [], {}
    fo = osmium.FileProcessor(str(pbf)).with_locations().with_filter(osmium.filter.KeyFilter("place", "highway"))
    for o in fo:
        if o.is_node():
            if o.tags.get("place") in PLACES and o.tags.get("name"):
                points.append((round(o.location.lat, 6), round(o.location.lon, 6), "town"))
        elif o.is_way() and o.tags.get("highway") in ROADS:
            for n in o.nodes:
                if n.location.valid():
                    cells.setdefault((int(n.lat // CELL), int(n.lon // CELL)), (round(n.lat, 6), round(n.lon, 6), "road"))
    locate = fp.Locator(data, json.loads((data / "places.json").read_text(encoding="utf-8")))
    rows = []
    for lat, lon, kind in sorted({*points, *cells.values()}):
        where = locate(lat, lon)
        if where:
            rows.append((lat, lon, *where, kind))
    out = data / "geoclip" / "candidates.csv"
    out.parent.mkdir(exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["lat", "lon", "province", "district", "kind"])
        w.writerows(rows)
    print(f"{len(rows)} candidates: {sum(r[4] == 'town' for r in rows)} towns, {sum(r[4] == 'road' for r in rows)} "
          f"road cells, in {len({r[3] for r in rows})} districts")


if __name__ == "__main__":
    main()
