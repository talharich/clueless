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

## Result (23 December 2026)

**GeoCLIP did not pass. StreetCLIP passed its mark, on provinces only.** 356 photos by 88 uploaders; the
95% ranges come from resampling uploaders.

| | Right | 95% range | Average over provinces | 95% range | Baseline right | Baseline average |
| --- | --- | --- | --- | --- | --- | --- |
| GeoCLIP province | 167 of 356 (47%) | 41 to 53% | **49%** (needs 40%) | 40 to 58% | 174 (49%), always Punjab | 14% |
| GeoCLIP district top-1 | 21 of 356 (6%) | 2 to 10% | 16% | 5 to 21% | 61 (17%), always Lahore | 5% |
| GeoCLIP district top-5 | **91 of 356 (26%)** (needs 192) | 18 to 33% | 41% | 31 to 50% | 156 (44%), five most common | 34% |
| StreetCLIP province | 196 of 356 (55%) | 48 to 62% | **67%** (needs 40%) | 60 to 72% | 174 (49%), always Punjab | 14% |

GeoCLIP's median distance error was 214 km over the 344 gps photos; always answering the centre of Lahore gives 313 km.

- **GeoCLIP** met the province half and missed the district half by a long way: 18 points below the
  baseline instead of 10 above. That baseline is strong because our photos sit in few districts.
- **StreetCLIP** is right on 28 of 30 Islamabad, 20 of 22 Gilgit-Baltistan and 9 of 10 Azad Kashmir photos,
  but only 82 of 174 in Punjab, 25 of 54 in Sindh, 24 of 50 in Khyber Pakhtunkhwa and 8 of 16 in
  Balochistan. It also says Islamabad for 43 photos from elsewhere, 28 of them from Punjab.

### By group

| Group | GeoCLIP province | StreetCLIP province | Always the most common | GeoCLIP district top-1 | Baseline | GeoCLIP district top-5 | Baseline | GeoCLIP median km | Baseline km |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Mapillary | 123 of 277 (44%) | 144 of 277 (52%) | 163 (59%) | 11 (4%) | 61 (22%) | 60 (22%) | 138 (50%) | 258 | 273 |
| Wikimedia | 31 of 51 (61%) | 29 of 51 (57%) | 14 (27%) | 3 (6%) | 6 (12%) | 15 (29%) | 23 (45%) | 149 | 856 |
| `dev1` | 13 of 28 (46%) | 23 of 28 (82%) | 12 (43%) | 7 (25%) | 12 (43%) | 16 (57%) | 26 (93%) | 69 (16 gps photos) | 79 |

The `dev1` photos come from only 5 people, so their ranges are wide (StreetCLIP 69 to 94%, GeoCLIP 0 to 67%).
On Mapillary photos neither model gets more right than always saying Punjab; their gain is in the smaller provinces.

### Does the confidence mean anything?

Yes for both, more so for StreetCLIP.

| Province answers | All photos | Surest quarter | 95% range |
| --- | --- | --- | --- |
| GeoCLIP | 167 of 356 (47%) | 56 of 89 (63%) | 50 to 75% |
| StreetCLIP | 196 of 356 (55%) | 71 of 89 (80%) | 68 to 88% |

Always saying Punjab gets 28 and 16 of those 89. StreetCLIP's surest quarter starts at 83% sure.

### Before relying on this

- The province classifier in the app, cross-validated on the same 356 photos, gets 167 right (47%) and 20%
  averaged over provinces. StreetCLIP gets 196 and 67% with no training on our photos.
- StreetCLIP's licence is non-commercial (CC BY-NC 4.0).
- Neither model's training photos are listed, so either may have seen some of ours. The `dev1` photos
  are the safest check, and there are only 28.
- The scores were checked on three photos against each model's own output: the same to within 0.00002.

### Setting it up

Downloads: CLIP ViT-L/14 1.71 GB, StreetCLIP 1.71 GB, `geoclip` 1.3.0 40 MB. It runs in its own
environment (`data/models/geoclip-env`), which borrows the model server's torch and transformers and
adds `geoclip`, pandas, geopy, geographiclib, python-dateutil, six and tzdata. Each model needs about
6 minutes for 356 photos without a graphics card.
