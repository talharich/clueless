# Spike: does GeoCLIP place our photos?

Feasibility test only, not part of the app. GeoCLIP is a pretrained model that compares a photo with
points on the map. It has seen none of our labels, so all our non-test photos can score it. Models,
candidates and results live in `data/` and are never committed; only these notes and the scripts are.

Everything down to "Result" was written and committed before any photo was scored.

## Photos

Every photo with split `train` in `data/photos/` (all non-test photos): 356, of which 28 are the
collected `dev1` photos. Test photos are never read. Photos known only by area or district count for
province and district, not for distance.

GeoCLIP was trained on Flickr photos. Some of our Wikimedia Commons photos may also be on Flickr, so it
may have seen them. That is why results are also given per source. The `dev1` photos came straight from
the people who took them.

## Candidate points

`candidates.py`, from the OSM extract only, without reading our photos' locations: every named city,
town, village and suburb, plus one road node for every 0.02-degree cell (about 2 km) that a road
passes through, inside Pakistan's districts.

## Method

- **GeoCLIP:** the probability of each candidate is the softmax over all candidates of the model's own
  scaled similarity. The candidates are ranked by it.
  - Province: the province of the best candidate.
  - District top-1: its district. District top-5: the first five different districts down the ranking.
  - Distance: from the best candidate to the true spot, gps photos only.
  - Confidence: the probability of the best candidate.
- **StreetCLIP:** zero-shot over the provinces, with the prompt `A street view photo in {place},
  Pakistan.` and the places Azad Kashmir, Balochistan, Gilgit-Baltistan, Islamabad, Khyber
  Pakhtunkhwa, Punjab and Sindh. Confidence: the softmax share of the best province. No other prompt is
  tried.
- **Baselines**, taken from the scored photos themselves, which makes them as strong as they can be: the
  most common province; the most common district; the five most common districts; for distance,
  always answering the centre of the most common district.
- **Surest quarter:** the 25% of photos with the highest confidence (rounded down), against all.
- Every accuracy comes with right / total, the average over provinces, and a 95% range from resampling
  whole uploaders (`tools/scoring.py`).
- Groups: all non-test photos, then Mapillary, Wikimedia and `dev1` on their own.

## Pass mark

GeoCLIP passes if **both** hold on all non-test photos:

1. province accuracy averaged over provinces is at least **40%**;
2. district top-5 accuracy is at least **10 points** above always answering the five most common
   districts.

StreetCLIP is held to the first one only, as it is scored on provinces.
