"""Extracts a photo's skyline: for each column, the row where the sky ends.

One method for every photo, no per-photo tuning:
1. Sky score per pixel: bright, bluish or grey-white, and smooth (low local texture).
2. Edge strength for each row of each column: mean sky score in the WINDOW rows above minus the
   WINDOW rows below, so the boundary from sky (above) to land (below) scores high.
3. A smooth path across the columns by dynamic programming: the sum of edge strengths minus
   JUMP_COST per row of change between neighbouring columns, at most MAX_STEP rows per column.
4. Columns whose edge strength on the path is below MIN_EDGE are marked unusable (no clear
   boundary there), not guessed.

Works on a copy scaled to WIDTH pixels; rows are returned in the original image's pixels.
"""
from __future__ import annotations

import numpy as np
from PIL import Image, ImageDraw

WIDTH = 480
WINDOW = 10
JUMP_COST = 0.02
MAX_STEP = 8
MIN_EDGE = 0.08


def sky_score(rgb: np.ndarray) -> np.ndarray:
    """Per-pixel sky likelihood in roughly [0, 1]: bright, bluish or grey-white, smooth."""
    r, g, b = (rgb[..., i].astype(np.float32) / 255 for i in range(3))
    bright = np.maximum(np.maximum(r, g), b)
    blue = np.clip(b - r, -0.2, 0.4)
    gray = 0.299 * r + 0.587 * g + 0.114 * b
    # local texture: mean absolute difference to the 4 neighbours
    pad = np.pad(gray, 1, mode="edge")
    tex = (np.abs(pad[1:-1, 1:-1] - pad[:-2, 1:-1]) + np.abs(pad[1:-1, 1:-1] - pad[2:, 1:-1])
           + np.abs(pad[1:-1, 1:-1] - pad[1:-1, :-2]) + np.abs(pad[1:-1, 1:-1] - pad[1:-1, 2:])) / 4
    return 0.6 * bright + 1.0 * blue - 4.0 * tex


def edge_strength(s: np.ndarray) -> np.ndarray:
    """For each row r and column c: mean of s over the WINDOW rows above r minus the WINDOW below."""
    h, w = s.shape
    c = np.vstack([np.zeros((1, w), np.float32), np.cumsum(s, axis=0)])
    e = np.full((h, w), -1.0, np.float32)
    for r in range(WINDOW, h - WINDOW):
        above = (c[r] - c[r - WINDOW]) / WINDOW
        below = (c[r + WINDOW] - c[r]) / WINDOW
        e[r] = above - below
    return e


def best_path(e: np.ndarray) -> np.ndarray:
    """The row per column maximising the edge strengths minus JUMP_COST per row of change."""
    h, w = e.shape
    score = e[:, 0].copy()
    back = np.zeros((h, w), np.int32)
    rows = np.arange(h)
    for col in range(1, w):
        best = np.full(h, -np.inf, np.float32)
        arg = np.zeros(h, np.int32)
        for step in range(-MAX_STEP, MAX_STEP + 1):
            src = rows - step
            ok = (src >= 0) & (src < h)
            cand = np.full(h, -np.inf, np.float32)
            cand[ok] = score[src[ok]] - JUMP_COST * abs(step)
            better = cand > best
            best[better] = cand[better]
            arg[better] = src[better]
        score = best + e[:, col]
        back[:, col] = arg
    path = np.zeros(w, np.int32)
    path[-1] = int(np.argmax(score))
    for col in range(w - 1, 0, -1):
        path[col - 1] = back[path[col], col]
    return path


def extract(image_path) -> tuple[np.ndarray, np.ndarray, tuple[int, int]]:
    """Returns (rows, usable, (width, height)) in the original image's pixels: rows[x] is the
    skyline row at column x of the scaled copy mapped back, usable[x] whether its edge is clear."""
    with Image.open(image_path) as im:
        im = im.convert("RGB")
        W, H = im.size
        scale = WIDTH / W
        small = im.resize((WIDTH, max(2 * WINDOW + 2, round(H * scale))), Image.BILINEAR)
    s = sky_score(np.asarray(small))
    e = edge_strength(s)
    path = best_path(e)
    strength = e[path, np.arange(len(path))]
    usable = strength >= MIN_EDGE
    return path / scale, usable, (W, H)


def overlay(image_path, rows: np.ndarray, usable: np.ndarray, out_path, extra=None) -> None:
    """Saves the photo with the skyline drawn: red where usable, grey where not. extra, if given,
    is (rows, colour) drawn too (for example the horizon computed at the true spot)."""
    with Image.open(image_path) as im:
        im = im.convert("RGB")
        W, H = im.size
        d = ImageDraw.Draw(im)
        xs = np.linspace(0, W - 1, len(rows))
        for i in range(1, len(rows)):
            colour = (255, 0, 0) if usable[i] and usable[i - 1] else (160, 160, 160)
            d.line([(xs[i - 1], rows[i - 1]), (xs[i], rows[i])], fill=colour, width=max(2, W // 300))
        if extra is not None:
            erows, ecolour = extra
            pts = [(xs[i], erows[i]) for i in range(len(erows)) if np.isfinite(erows[i])]
            if len(pts) > 1:  # join the columns that have a value (the horizon is sampled, not every column)
                d.line(pts, fill=ecolour, width=max(2, W // 400))
        im.save(out_path, quality=85)
