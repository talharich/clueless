# Spike: can a photo's skyline find where it was taken?

Feasibility test only, not part of the app. Photos, overlays and elevation data live in
`data/skyline/` and are never committed; only these notes and the scripts are.

## Photos, chosen before any matching

From the train split only (never test), by eye from numbered contact sheets, with a rule fixed
before looking:

1. an outdoor, ground-level photo;
2. the line between sky and land is visible across at least about half the width;
3. that line is formed by hills or mountains, not mostly by buildings, trees, poles or vehicles.

14 of the 235 train photos qualify (`chosen.csv`). Left out, for example: a snowy valley whose
slope runs off the top of the frame, a single small hill on a flat horizon, and roads where trees
hide most of the skyline.

## Field of view

- Mapillary photos: from Mapillary's `camera_parameters` (focal length divided by the image's
  larger side): FOV = 2 atan(0.5 / focal).
- Wikimedia photos: from the original file's EXIF `FocalLengthIn35mmFilm`: FOV across the long
  side = 2 atan(36 mm / (2 f35)).
- Unknown for 5 photos (no 35 mm value; the sensor size is not guessed): the match tries 45, 55,
  65 and 75 degrees, and 100, 140 and 180 for the one panorama. Fixed before matching, the same
  for every such photo.

## Where to search

The region is the bounding box of the photo's district (geoBoundaries ADM2). Candidate points are
the nodes of a fixed 0.01-degree lattice (about 1 km) inside that box, so the true location is
never used to place the grid. The question answered is: given the district, can the skyline find
the spot? Horizons are computed out to 40 km, so elevation tiles cover each box plus 0.4 degrees.

## Pass mark, written down before any matching

For each photo, rank every grid point by how well its computed horizon matches the photo's
skyline, and find the rank of the grid point nearest the true spot. Count the photos where that
point is in the top 1% of its district's grid:

- 5 or more of the 14 photos: **worth building**
- 2 to 4: **unclear**
- 0 or 1: **no**

A photo whose skyline cannot be extracted, or whose elevation data has gaps, counts as a failure;
it is not dropped.

## Physical model

Camera 2 m above the ground at the candidate point. A point at distance d appears lower by the
Earth's curvature, less refraction: drop = d^2 / (2R) * (1 - k), with R = 6,371 km and the
standard refraction coefficient k = 0.13.

## Elevation data

SRTM 1 arc-second, 46 one-degree tiles from AWS Terrain Tiles ("skadi"), 660 MB, in
`data/skyline/dem/` (`get_dem.py`). Every tile is 3601 x 3601. Checked for each photo's district
(`match.py`, `dem_quality`):

- **Gaps:** none in any tile (0 cells without data). Raw SRTM has gaps in steep mountains such as
  the Karakoram, so this product has filled them from other data, which cannot be pointed to from
  the heights alone.
- **Signs of filling:** no 3 x 3 blocks of equal heights in steep ground in any area (the mark of 3
  arc-second data enlarged); 1.5 to 2.6% of steep cells are exactly planar, much the same in every
  area. So no photo's area stands out and none is flagged, but filled patches cannot be ruled out.

## Result (23 December 2026)

**1 of the 14 photos** has its nearest grid point in the top 1% (Diamer: rank 8 of 14,628). By the
pass mark written down beforehand that is **no: not worth building**.

| Photo | District | Field of view | Grid points | Rank of nearest point (top 1% cut-off) | In top 1%? | Rank of exact true spot | Best match from truth | Skyline extraction |
|---|---|---|---|---|---|---|---|---|
| wikimedia-53263423 | Mastung | 45/55/65/75 | 10,858 | 8,907 (109) | no | 188 | 20.3 km | right |
| wikimedia-48999131 | Azad Kashmir, Azad Kashmir | 45/55/65/75 | 48,090 | 25,763 (481) | no | 40,587 | 131.8 km | right |
| wikimedia-48754611 | Mansehra | 63.7 | 12,638 | 5,821 (127) | no | 1,654 | 37.4 km | right |
| mapillary-532325802756271 | Chakwal | 63.7 | 9,447 | 2,854 (95) | no | 3,088 | 82.3 km | wrong (follows buildings and a pylon; the hills are too hazy) |
| wikimedia-54728204 | Jhelum | 45/55/65/75 | 10,000 | 2,487 (100) | no | 1,354 | 1.2 km | right |
| mapillary-108292534669004 | Khyber | 62.6 | 6,832 | 1,928 (69) | no | 2,941 | 58.0 km | right |
| mapillary-134460538675768 | Khyber | 61 | 6,832 | 2,085 (69) | no | 1,743 | 16.5 km | partly (right half follows trees and buildings) |
| mapillary-4234985533233797 | Buner | 63.6 | 2,805 | 306 (29) | no | 618 | 20.7 km | wrong (follows trees and poles) |
| wikimedia-69102125 | Battagram | 67.4 | 2,368 | 1,144 (24) | no | 1,253 | 22.0 km | right |
| wikimedia-58681602 | Diamer | 54.4 | 14,628 | 8 (147) | yes | 322 | 15.2 km | right |
| mapillary-1707104746706394 | Ghizer | 65.2 | 19,250 | 6,935 (193) | no | 7,768 | 79.6 km | wrong (right half drops to the street) |
| wikimedia-40107060 | Hunza | 100/140/180 | 19,700 | 8,170 (197) | no | 8,334 | 117.7 km | right |
| wikimedia-40107066 | Hunza | 45/55/65/75 | 19,700 | 11,008 (197) | no | 17,311 | 59.2 km | partly (tower and cloud edges) |
| wikimedia-42228408 | Skardu | 65.5 | 15,104 | 13,322 (152) | no | 11,916 | 84.0 km | wrong (left half follows the river bank) |

Run with `python spikes/skyline/match.py` from the repository root (about 20 minutes on this
laptop); `--overlays-only` redraws the overlays in `data/skyline/overlays/`: red is the skyline
read from the photo (grey where too weak), green the horizon computed at the true spot at its best
heading.

### Why

- **Not just the grid:** the exact true spot is in the top 1% for **0 of 14** photos, although the
  nearest grid point is a median 0.4 km from it. Mastung shows the grid does matter too: the exact
  spot would rank 188 of 10,858, but the grid point 0.6 km away ranks 8,907, because near ridges
  change quickly as the camera moves.
- **The physics works where the skyline is read right:** in the overlays the horizon computed at
  the true spot follows the photo's skyline closely for Mastung, Jhelum, Diamer and the Hunza
  panorama. The elevation data and the curvature and refraction model are not the problem.
- **Too many places fit a short skyline:** a photo shows 55 to 67 degrees of the horizon, and the
  heading (360 options), the tilt and, for 5 photos, the field of view are unknown. With that much
  freedom a short ridge line fits many other places in the district about as well as the true one.
- **Reading the skyline:** wrong for 4 of the 14 photos and partly wrong for 2 (table above): haze,
  trees, poles and buildings in front of the hills.
- **Easier than real use:** only the true district was searched, so the system was told the answer
  to within one district. A real search, with only a province or nothing known, would be harder.

What could change this, untested: Mapillary gives a compass heading for its photos, which would
remove the 360 headings; a finer grid near the best matches; a better sky segmentation. None was
tried, as the method was fixed before matching.
