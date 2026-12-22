"""Skyline spike: does the horizon computed from elevation data at the true spot match the photo's
skyline better than at other places in the same district?

For each chosen photo:
1. Elevation: the SRTM tiles around the district's bounding box (plus MARGIN_DEG), checked for
   gaps (no-data cells) and for signs of filled-in data (see dem_quality).
2. Skyline: from skyline.py; columns marked unusable are dropped.
3. Horizon at a point: camera CAMERA_M above the ground; for each of 360 directions (1 degree
   apart), the highest elevation angle over distances from MIN_DIST_M to MAX_DIST_M, each height
   lowered by the Earth's curvature less refraction, d^2 / (2R) * (1 - K).
4. Match: the photo's skyline as elevation angles against azimuth offsets (from the field of
   view), compared with the horizon at every heading (1 degree apart) and, where the field of view
   is unknown, every trial field of view. Score = the standard deviation of the difference, so an
   unknown camera tilt (a constant offset) does not count. Lower is better.
5. Candidates: every node of a fixed 0.01-degree lattice inside the district's bounding box, plus
   the exact true spot scored on its own. Reported: the rank of the lattice node nearest the true
   spot, out of how many; the rank the exact spot would have; the distance from the best match
   to the true spot.

Usage: python match.py   (from the repository root; reads data/, writes data/skyline/)"""
from __future__ import annotations

import csv
import gzip
import json
import math
import sys
from pathlib import Path

import numpy as np
from tqdm import tqdm

sys.path.insert(0, str(Path(__file__).resolve().parent))
import skyline  # noqa: E402

GRID_DEG = 0.01
MARGIN_DEG = 0.4
CAMERA_M = 2.0
MIN_DIST_M, MAX_DIST_M, N_DIST = 60.0, 40_000.0, 300
EARTH_R = 6_371_000.0
K = 0.13                      # standard refraction coefficient
N_AZ = 360
TILE = 3600                   # 1 arc-second: 3601 samples per degree, edges shared
UNKNOWN_FOV = [45.0, 55.0, 65.0, 75.0]
PANORAMA_FOV = [100.0, 140.0, 180.0]
COLUMN_STEP = 4               # use every 4th column of the scaled skyline
BATCH = 48

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data"
OUT = DATA / "skyline"


# ---------- elevation ----------

def tile_path(lat: int, lon: int) -> Path:
    return OUT / "dem" / f"{'N' if lat >= 0 else 'S'}{abs(lat):02d}{'E' if lon >= 0 else 'W'}{abs(lon):03d}.hgt.gz"


class Mosaic:
    """The SRTM tiles covering a lat/lon box, as one int16 array; row 0 is the north edge."""

    def __init__(self, lat0: float, lon0: float, lat1: float, lon1: float):
        self.la0, self.la1 = math.floor(lat0), math.floor(lat1)
        self.lo0, self.lo1 = math.floor(lon0), math.floor(lon1)
        n_la, n_lo = self.la1 - self.la0 + 1, self.lo1 - self.lo0 + 1
        self.z = np.full((n_la * TILE + 1, n_lo * TILE + 1), -32768, np.int16)
        for la in range(self.la0, self.la1 + 1):
            for lo in range(self.lo0, self.lo1 + 1):
                raw = gzip.decompress(tile_path(la, lo).read_bytes())
                t = np.frombuffer(raw, dtype=">i2")
                side = int(round(math.sqrt(t.size)))
                if side != TILE + 1:
                    raise ValueError(f"{tile_path(la, lo).name}: {side} samples a side, expected {TILE + 1}")
                r0 = (self.la1 - la) * TILE
                c0 = (lo - self.lo0) * TILE
                self.z[r0:r0 + TILE + 1, c0:c0 + TILE + 1] = t.reshape(side, side)
        self.north = self.la1 + 1
        self.west = self.lo0

    def rowcol(self, lat, lon):
        return np.rint((self.north - lat) * TILE).astype(np.int64), np.rint((lon - self.west) * TILE).astype(np.int64)

    def height(self, lat: float, lon: float) -> float:
        r, c = self.rowcol(np.array(lat), np.array(lon))
        return float(self.z[r, c])


def dem_quality(m: Mosaic, box) -> dict:
    """Gaps and signs of filled-in data inside box (lat0, lon0, lat1, lon1):
    - gaps: share of cells with no data (-32768);
    - blocky: in steep ground (over 30 m relief within a 9-cell block), share of 3 x 3 blocks whose
      9 values are all equal, which 1 arc-second data almost never has, but 3 arc-second data
      enlarged to 1 arc-second does;
    - smooth: in steep ground, share of cells where the surface is exactly flat-planar (Laplacian
      0), typical of interpolated fill."""
    (r0, c0), (r1, c1) = m.rowcol(np.array(box[2]), np.array(box[1])), m.rowcol(np.array(box[0]), np.array(box[3]))
    z = m.z[int(r0):int(r1) + 1, int(c0):int(c1) + 1]
    gaps = float((z == -32768).mean())
    h, w = (z.shape[0] // 3) * 3, (z.shape[1] // 3) * 3
    zf = z[:h, :w].astype(np.int32)
    blocks = zf.reshape(h // 3, 3, w // 3, 3)
    brange = blocks.max(axis=(1, 3)) - blocks.min(axis=(1, 3))
    # relief of each 3x3 block's 3x3 neighbourhood of blocks (a 9-cell window)
    bmax, bmin = blocks.max(axis=(1, 3)), blocks.min(axis=(1, 3))
    pmax = np.pad(bmax, 1, mode="edge")
    pmin = np.pad(bmin, 1, mode="edge")
    nmax = np.max([pmax[i:i + bmax.shape[0], j:j + bmax.shape[1]] for i in range(3) for j in range(3)], axis=0)
    nmin = np.min([pmin[i:i + bmin.shape[0], j:j + bmin.shape[1]] for i in range(3) for j in range(3)], axis=0)
    steep = (nmax - nmin) > 30
    blocky = float((brange[steep] == 0).mean()) if steep.any() else 0.0
    zs = zf[::2, ::2]
    lap = zs[:-2, 1:-1] + zs[2:, 1:-1] + zs[1:-1, :-2] + zs[1:-1, 2:] - 4 * zs[1:-1, 1:-1]
    grad = np.abs(zs[2:, 1:-1] - zs[:-2, 1:-1]) + np.abs(zs[1:-1, 2:] - zs[1:-1, :-2])
    steep_c = grad > 20
    smooth = float((lap[steep_c] == 0).mean()) if steep_c.any() else 0.0
    return {"gaps": gaps, "blocky": blocky, "smooth": smooth}


# ---------- horizons ----------

DIST = np.geomspace(MIN_DIST_M, MAX_DIST_M, N_DIST)
AZ = np.radians(np.arange(N_AZ))
DROP = DIST ** 2 / (2 * EARTH_R) * (1 - K)


def horizons(m: Mosaic, lats: np.ndarray, lons: np.ndarray) -> np.ndarray:
    """Horizon elevation angles in degrees, shape (points, 360), for points at (lats, lons)."""
    out = np.empty((len(lats), N_AZ), np.float32)
    cos_lat = math.cos(math.radians(float(np.mean(lats))))
    dlat = np.outer(np.cos(AZ), DIST) / 111_320.0           # (az, d)
    dlon = np.outer(np.sin(AZ), DIST) / (111_320.0 * cos_lat)
    drow = np.rint(-dlat * TILE).astype(np.int64)
    dcol = np.rint(dlon * TILE).astype(np.int64)
    r0, c0 = m.rowcol(lats, lons)
    for s in range(0, len(lats), BATCH):
        rr = np.clip(r0[s:s + BATCH, None, None] + drow[None], 0, m.z.shape[0] - 1)
        cc = np.clip(c0[s:s + BATCH, None, None] + dcol[None], 0, m.z.shape[1] - 1)
        z = m.z[rr, cc].astype(np.float32)
        z[z == -32768] = np.nan
        z0 = m.z[r0[s:s + BATCH], c0[s:s + BATCH]].astype(np.float32) + CAMERA_M
        tan = (z - z0[:, None, None] - DROP[None, None]) / DIST[None, None]
        out[s:s + BATCH] = np.degrees(np.arctan(np.nanmax(tan, axis=2)))
    return out


# ---------- the photo's skyline as angles ----------

def skyline_angles(rows, usable, size, hfov_long: float) -> tuple[np.ndarray, np.ndarray]:
    """(azimuth offsets, elevation angles) in degrees for the usable sampled columns."""
    W, H = size
    xs = np.linspace(0, W - 1, len(rows))[::COLUMN_STEP]
    ys = np.asarray(rows)[::COLUMN_STEP]
    ok = np.asarray(usable)[::COLUMN_STEP]
    cx, cy = (W - 1) / 2, (H - 1) / 2
    long_side, short_side = max(W, H), min(W, H)
    if hfov_long >= 100:      # a stitched panorama: columns are even steps of azimuth
        f = W / math.radians(hfov_long)
        az = np.degrees((xs - cx) / f)
        el = np.degrees(np.arctan((cy - ys) / f))
    else:
        half = math.radians(hfov_long) / 2
        f = (long_side / 2) / math.tan(half)
        az = np.degrees(np.arctan2(xs - cx, f))
        el = np.degrees(np.arctan2(cy - ys, np.hypot(xs - cx, f)))
    return az[ok], el[ok]


def scores(h: np.ndarray, az: np.ndarray, el: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """For horizons h (points, 360): the best score over all headings (std of elevation minus
    horizon) and the heading it came from."""
    best = np.full(len(h), np.inf, np.float32)
    head = np.zeros(len(h), np.int32)
    for psi in range(N_AZ):
        a = (psi + az) % N_AZ
        i0 = np.floor(a).astype(int)
        t = (a - i0).astype(np.float32)
        pred = h[:, i0] * (1 - t) + h[:, (i0 + 1) % N_AZ] * t
        s = np.nanstd(el[None, :] - pred, axis=1)
        better = s < best
        best[better] = s[better]
        head[better] = psi
    return best, head


def haversine_km(lat1, lon1, lat2, lon2):
    p1, p2 = np.radians(lat1), np.radians(lat2)
    a = np.sin((p2 - p1) / 2) ** 2 + np.cos(p1) * np.cos(p2) * np.sin(np.radians(lon2 - lon1) / 2) ** 2
    return 2 * 6371.0088 * np.arcsin(np.sqrt(a))


# ---------- run ----------

def draw_true(img, rows, usable, size, h, fov, head, out_path) -> None:
    """Overlay: the photo's skyline (red, grey where unusable) and the horizon computed at the true
    spot (green), at its best heading, shifted by the mean offset over the usable columns."""
    az_all, el_all = skyline_angles(rows, np.ones_like(usable), size, fov)
    az_ok, el_ok = skyline_angles(rows, usable, size, fov)
    ring = np.append(h, h[0])
    pred_ok = np.interp((head + az_ok) % N_AZ, np.arange(N_AZ + 1), ring)
    offset = float(np.nanmean(el_ok - pred_ok)) if len(el_ok) else 0.0
    pred = np.interp((head + az_all) % N_AZ, np.arange(N_AZ + 1), ring) + offset
    W, H = size
    xs = np.linspace(0, W - 1, len(rows))[::COLUMN_STEP]
    if fov < 100:
        f = (max(W, H) / 2) / math.tan(math.radians(fov) / 2)
        prow = (H - 1) / 2 - np.tan(np.radians(pred)) * np.hypot(xs - (W - 1) / 2, f)
    else:
        prow = (H - 1) / 2 - np.tan(np.radians(pred)) * (W / math.radians(fov))
    full = np.full(len(rows), np.nan)
    full[::COLUMN_STEP] = prow
    skyline.overlay(img, rows, usable, out_path, extra=(full, (0, 200, 0)))


def district_box(name: str, aliases: list[str]) -> tuple[float, float, float, float]:
    adm2 = json.load(open(next(DATA.glob("*ADM2*.geojson")), encoding="utf-8"))
    for f in adm2["features"]:
        if f["properties"]["shapeName"] in [name] + aliases:
            g = f["geometry"]
            pts = [p for ring in g["coordinates"] for p in ring] if g["type"] == "Polygon" else \
                [p for poly in g["coordinates"] for ring in poly for p in ring]
            xs, ys = zip(*pts)
            return min(ys), min(xs), max(ys), max(xs)
    raise KeyError(name)


def main() -> int:
    overlays_only = "--overlays-only" in sys.argv[1:]
    chosen = list(csv.DictReader(open(Path(__file__).parent / "chosen.csv", encoding="utf-8")))
    photos = {r["id"]: r for r in csv.DictReader(open(OUT / "photos" / "photos.csv", encoding="utf-8"))}
    truth = {r["id"]: r for r in csv.DictReader(open(OUT / "photos" / "ground-truth.csv", encoding="utf-8"))}
    places = {p["name"]: p for p in json.load(open(DATA / "places.json", encoding="utf-8")) if p["level"] == "CITY"}
    (OUT / "overlays").mkdir(parents=True, exist_ok=True)
    results = []
    for c in chosen:
        pid = c["id"]
        t = truth[pid]
        tlat, tlon = float(t["lat"]), float(t["lon"])
        lat0, lon0, lat1, lon1 = district_box(t["district"], places.get(t["district"], {}).get("aliases", []))
        if overlays_only:  # the true spot's horizon only, enough to redraw the overlay
            box = (tlat - MARGIN_DEG, tlon - MARGIN_DEG, tlat + MARGIN_DEG, tlon + MARGIN_DEG)
            m = Mosaic(*box)
            img = OUT / "photos" / photos[pid]["file"]
            rows, usable, size = skyline.extract(img)
            fovs = [float(c["hfov_long_side_deg"])] if c["hfov_long_side_deg"] else \
                (PANORAMA_FOV if size[0] / size[1] > 3 else UNKNOWN_FOV)
            h_true = horizons(m, np.array([tlat]), np.array([tlon]))
            true_score, true_fov, true_head = np.inf, None, 0
            for fov in fovs:
                az, el = skyline_angles(rows, usable, size, fov)
                ts, th = scores(h_true, az, el)
                if ts[0] < true_score:
                    true_score, true_fov, true_head = float(ts[0]), fov, int(th[0])
            draw_true(img, rows, usable, size, h_true[0], true_fov, true_head, OUT / "overlays" / f"{pid}-match.jpg")
            print(pid, "overlay redrawn", flush=True)
            continue
        m = Mosaic(lat0 - MARGIN_DEG, lon0 - MARGIN_DEG, lat1 + MARGIN_DEG, lon1 + MARGIN_DEG)
        q = dem_quality(m, (lat0, lon0, lat1, lon1))
        # the lattice: every multiple of GRID_DEG inside the box (fixed, independent of the truth)
        glat = np.arange(math.ceil(lat0 / GRID_DEG), math.floor(lat1 / GRID_DEG) + 1) * GRID_DEG
        glon = np.arange(math.ceil(lon0 / GRID_DEG), math.floor(lon1 / GRID_DEG) + 1) * GRID_DEG
        LA, LO = np.meshgrid(glat, glon, indexing="ij")
        LA, LO = LA.ravel(), LO.ravel()
        img = OUT / "photos" / photos[pid]["file"]
        rows, usable, size = skyline.extract(img)
        fovs = [float(c["hfov_long_side_deg"])] if c["hfov_long_side_deg"] else \
            (PANORAMA_FOV if size[0] / size[1] > 3 else UNKNOWN_FOV)
        h_true = horizons(m, np.array([tlat]), np.array([tlon]))
        best = np.full(len(LA), np.inf, np.float32)
        best_fov = np.zeros(len(LA), np.float32)
        true_score, true_fov, true_head = np.inf, None, 0
        hs = np.empty((len(LA), N_AZ), np.float32)
        for s in tqdm(range(0, len(LA), 2048), desc=f"{pid[:26]} horizons", unit="x2048 points"):
            hs[s:s + 2048] = horizons(m, LA[s:s + 2048], LO[s:s + 2048])
        for fov in fovs:
            az, el = skyline_angles(rows, usable, size, fov)
            sc, _ = scores(hs, az, el)
            better = sc < best
            best[better], best_fov[better] = sc[better], fov
            ts, th = scores(h_true, az, el)
            if ts[0] < true_score:
                true_score, true_fov, true_head = float(ts[0]), fov, int(th[0])
        n = len(LA)
        dist = haversine_km(tlat, tlon, LA, LO)
        near = int(np.argmin(dist))
        rank_near = 1 + int((best < best[near]).sum())
        rank_true = 1 + int((best < true_score).sum())
        top = int(np.argmin(best))
        cutoff = math.ceil(0.01 * n)
        r = {"id": pid, "district": t["district"], "fov": "/".join(f"{f:g}" for f in fovs), "grid_points": n,
             "rank_nearest": rank_near, "top_1pct_cutoff": cutoff, "in_top_1pct": rank_near <= cutoff,
             "rank_exact_true_spot": rank_true, "nearest_node_km": round(float(dist[near]), 2),
             "best_match_km_from_truth": round(float(dist[top]), 1), "score_nearest": round(float(best[near]), 3),
             "score_exact": round(true_score, 3), "score_best": round(float(best[top]), 3),
             "usable_columns": round(float(np.mean(usable)), 2), "dem_gaps": round(q["gaps"], 4),
             "dem_blocky": round(q["blocky"], 4), "dem_smooth": round(q["smooth"], 4)}
        results.append(r)
        print(json.dumps(r), flush=True)
        draw_true(img, rows, usable, size, h_true[0], true_fov, true_head, OUT / "overlays" / f"{pid}-match.jpg")
    if overlays_only:
        return 0
    with open(OUT / "results.csv", "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(results[0]), lineterminator="\n")
        w.writeheader()
        w.writerows(results)
    print(f"photos in the top 1%: {sum(r['in_top_1pct'] for r in results)} of {len(results)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
