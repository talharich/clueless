"""Downloads the SRTM 1 arc-second elevation tiles the skyline spike needs (AWS Terrain Tiles,
"skadi" format: one gzipped .hgt file per 1-degree tile, 3601 x 3601 big-endian 16-bit heights in
metres, -32768 where there is no data). Tiles already downloaded are kept.

Usage: python get_dem.py TILES_JSON OUT_DIR
TILES_JSON is a list of [lat, lon] tile corners (south-west)."""
import json
import sys
import urllib.request
from pathlib import Path

from tqdm import tqdm

URL = "https://elevation-tiles-prod.s3.amazonaws.com/skadi/{ns}/{ns}{ew}.hgt.gz"


def tile_name(lat: int, lon: int) -> tuple[str, str]:
    return f"{'N' if lat >= 0 else 'S'}{abs(lat):02d}", f"{'E' if lon >= 0 else 'W'}{abs(lon):03d}"


def main() -> int:
    tiles = json.load(open(sys.argv[1]))
    out = Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    todo = []
    for lat, lon in tiles:
        ns, ew = tile_name(lat, lon)
        path = out / f"{ns}{ew}.hgt.gz"
        if not path.exists():
            todo.append((URL.format(ns=ns, ew=ew), path))
    total = 0
    for url, _ in todo:
        with urllib.request.urlopen(urllib.request.Request(url, method="HEAD"), timeout=60) as r:
            total += int(r.headers["Content-Length"])
    print(f"{len(tiles)} tiles, {len(todo)} to download, {total / 1e6:.0f} MB", flush=True)
    with tqdm(total=total, unit="B", unit_scale=True, desc="SRTM tiles") as bar:
        for url, path in todo:
            tmp = path.with_suffix(".part")
            with urllib.request.urlopen(url, timeout=120) as r, open(tmp, "wb") as f:
                while chunk := r.read(1 << 20):
                    f.write(chunk)
                    bar.update(len(chunk))
            tmp.replace(path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
