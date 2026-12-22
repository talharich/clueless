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
