# tools: building the place and map data

`build_data.py` turns the raw downloads in `data/` into the three files the Java code reads:

| File | What it holds |
|---|---|
| `data/places.json` | The place tree: Pakistan, provinces (geoBoundaries ADM1), districts as CITY (ADM2), and areas (OSM `place=suburb/quarter/neighbourhood`) |
| `data/features.jsonl` | One named shop, amenity, tourist spot, historic site, office, brand or named building per line, with its district and nearest area |
| `data/places-report.txt` | Stale data check: district names found in geoBoundaries ADM2 but not in OSM, or the other way round. Nothing is fixed automatically |

## Data, licences and privacy

- Everything stays on your machine. The script downloads nothing and sends nothing anywhere.
- `data/` is gitignored. Never commit the downloads or the files the script writes.
- OpenStreetMap data is © OpenStreetMap contributors, available under the
  [Open Database Licence (ODbL)](https://opendatacommons.org/licenses/odbl/). `places.json` and
  `features.jsonl` are derived from it, so they fall under the ODbL too: if you share them, credit
  OpenStreetMap and share them under the same licence.
- geoBoundaries data is CC BY 4.0: credit geoBoundaries if you share anything built from it.

## Downloads needed

Put these in `data/` (file names may differ, the script finds them by pattern):

- `*ADM1*.geojson`: geoBoundaries Pakistan ADM1 (provinces and territories)
- `*ADM2*.geojson`: geoBoundaries Pakistan ADM2 (districts)
- `*.osm.pbf`: the Geofabrik extract of Pakistan (`pakistan-latest.osm.pbf`)

## Setup (Windows, once)

From the project root, in PowerShell or Git Bash:

```
cd tools
py -3.11 -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt
```

(In Git Bash use `.venv/Scripts/python` with forward slashes.)

## Run

```
cd tools
.venv\Scripts\python build_data.py
```

Options: `--data-dir DIR` (where the downloads are, default `../data`), `--out-dir DIR` (where to
write, default the data folder), `--aliases CSV` (the reviewed district aliases, default
`district_aliases.csv` here), `--renames CSV` (reviewed new names for districts, default
`district_renames.csv` here), `--no-progress` (hide the progress bars).

The OSM file is read once (areas, district boundaries and features together), then areas and
features are placed in districts; every long step shows a progress bar. On the full Pakistan
extract this takes under a minute. Counts are printed at the end.

## Reviewing the stale data report

`places-report.txt` lists the districts found in only one source. Each one has a hint naming the
districts of the other source at the same place, worked out from location, not spelling. That tells
apart a spelling difference (Vihari / Vehari), a rename (Nawabshah / Shaheed Benazirabad) and a
new district carved out of an old one (Murree inside Rawalpindi).

When a pair is the same district under another name, add it to [district_aliases.csv](district_aliases.csv)
(the rules are at the top of the file) and run the builder again. The district keeps its ADM2 name
and gains the other as an alias. Nothing in the report is ever applied automatically.

[district_renames.csv](district_renames.csv) is for the rare district whose ADM2 name can't be used as
a city name. Today that is only Islamabad Capital Territory, which ADM2 names the same as its
province; the district is called Islamabad and keeps the ADM2 name as an alias.

## Reference tables (phone codes, post codes, electricity companies)

`build_reference.py` turns official tables into `reference/*.csv` and the rules in
`rules/reference.rules`. Unlike `data/`, these small tables are committed: the rules are built from
them, and each one records where it came from.

1. Run `build_data.py` first: names are placed in districts with `data/places.json` and `data/towns.json`.
2. Save the two official pages (Windows' own `curl.exe` works where some tools reject the sites' certificates):

   ```
   curl.exe -L -o ptcl.html https://ptcl.com.pk/Info/National-Dialing-Codes
   curl.exe -L -o pakpost.html https://www.pakpost.gov.pk/postcodes.php
   ```

3. Build:

   ```
   .venv\Scripts\python build_reference.py --ptcl ptcl.html --pakpost pakpost.html --fetched YYYY-MM-DD
   ```

It prints every name it could not put in exactly one district. Those get no rule until a reviewed
row is added to [reference_overrides.csv](reference_overrides.csv), with the reason.

`reference/electricity-companies.csv` is typed by hand from NEPRA: the "Area Served" text on its
distribution licensing page for GEPCO, FESCO, PESCO, HESCO, SEPCO, QESCO and TESCO, and the
territory maps in the licences (Schedule-I) for LESCO, IESCO, HAZECO, K-Electric and MEPCO. Every
row has its source and page; the notes at the top of the file say how each list was read.

## Election constituency codes on posters

Election posters and banners show a constituency code, such as `NA-125` (National Assembly) or
`PP-160`, `PS-12`, `PK-30`, `PB-5` (the Punjab, Sindh, Khyber Pakhtunkhwa and Balochistan
assemblies), and each code belongs to a district. `build_constituencies.py` turns them into
`reference/constituencies.csv` and `rules/constituencies.rules` (one rule per code and district, at
0.6, like a district name on a sign).

The source is the Election Commission of Pakistan's final delimitation of 30 November 2023. Its own
Form-7 lists are scanned images that a script cannot read, so the script reads Wikipedia's
"List of constituencies of Pakistan", which follows them. Save the page with its revision number:

```
curl -o constituencies.json "https://en.wikipedia.org/w/api.php?action=parse&page=List_of_constituencies_of_Pakistan&prop=wikitext|revid&format=json&formatversion=2"
.venv\Scripts\python build_constituencies.py --wikipedia constituencies.json
```

The district comes from the constituency's name ("Lahore-IX"; "-cum-" joins several districts) and
is placed like the phone code areas. [constituency_overrides.csv](constituency_overrides.csv) holds
reviewed spellings and districts newer than the place tree, each given the tree district its main
town lies in. Names that still cannot be placed get no rule and are printed, and so does a code the
page lists under two names. In the 22 December 2026 build, 846 of 852 constituencies were placed (863
rules); Kolai Palas, Sherani and Washuk have no town in the OpenStreetMap list to place them by, and
PS-45 appears under two names. The page has no PS-40 and no PK-21, 94 to 96, 103 or 104.

Codes changed with the 2023 delimitation, so a poster left over from 2018 can point to the wrong
district; that is one reason the strength is moderate. The sign reader is asked for posters and keeps
a bare code like `NA-125` (it would otherwise be dropped as a number plate). Readings cached before
that change were made without asking for posters: delete them from `data/cache/signs/` to read again.

## Photos for training and testing

`fetch_photos.py` downloads openly licensed, geotagged photos from all over Pakistan into
`data/photos/` (never committed):

- **Mapillary:** street-level photos, CC BY-SA 4.0, with faces and number plates already blurred by
  Mapillary. It needs `MAPILLARY_ACCESS_TOKEN`, taken from the environment or `model-server/.env`.
  Without it, only Wikimedia is used.
- **Wikimedia Commons:** only CC BY, CC BY-SA, CC0 and public-domain JPEGs, at least 1000 px wide.

It samples a few towns in every district (`data/towns.json`), or the district centre when there are
none, and takes at most one Mapillary photo per capture sequence. Wikimedia's search is slow
(about 10 s), so it is searched once per district, at the district's first point. It writes two files:

- `photos.csv` holds what may be shown: id, file, source, licence, author, page, date and split. It
  has **no location**.
- `ground-truth.csv` holds where each photo was taken. Only the evaluator reads it.

About one sample point in five is the test set, and all photos from one point share its split. That
way two photos of the same street can't end up on both sides. Tune thresholds on `train` only; never
look at `test` until the final run.

```
.venv\Scripts\python fetch_photos.py --points-per-district 3 --mapillary 2 --wikimedia 2
```

Run it again to add more: files already downloaded are kept. When sharing results, credit each
photo's author and licence (both are in `photos.csv`).

### Only ground-level photos of places

A geotagged photo near a sample point is not always a view of that place. NASA astronaut photos
carry the point on the ground below the space station, and selfies, portraits, paintings, close-ups
and rooms carry wherever the camera was. None of them can be located from what they show, and
photos of people are not ours to process. `photo_check.py` keeps only ground-level views of streets,
roads, buildings and landscapes:

1. NASA astronaut photos (files named `ISSnnn-E-...`, credited to the Earth Science and Remote
   Sensing Unit) are rejected from their metadata alone.
2. For the rest, CLIP (the model server's `/looks-like`) scores the photo against ground-level
   labels and reject labels (space, person, indoors, object or art, blank, sky only). The photo is
   kept when the ground-level labels get at least half the score.

`fetch_photos.py` checks every new photo this way, so start the model server first (or pass
`--model-server URL`). To check a set fetched before the check existed, every split at once so
nobody has to look at the test photos:

```
.venv\Scripts\python photo_check.py --dry-run --report check.csv   # report only
.venv\Scripts\python photo_check.py                                # remove the rejected photos
```

Rejected photos leave `photos.csv` and `ground-truth.csv`, their files are deleted, and they are
listed in `rejected.csv` (id, split, source, reason), so the fetcher never takes them again.
Retrain the province classifier afterwards (see `model-server/README.md`).

On the 278 training photos of December 2026, checked by eye, it caught 39 of the 42 that show no
place (missed: a shrine interior, a man seen from behind in a field, a blurred wall) and wrongly
rejected 3 of the 231 good ones (a harbour, a covered bazaar, a blossoming tree).

### Splitting by uploader

The first photo set was split by sample point only, and one uploader's camera and routes ended up on
both sides: 57 of the 77 validation photos and 41 of the 45 test photos shared an uploader with the
classifier's training photos, and the classifier's score mostly measured recognising that uploader.
The set is now split by uploader (`photo_split.py`):

- No uploader, capture sequence or sample point is in two splits. `tests/test_photo_split.py`
  checks the real set in `data/photos/` and fails if anything is.
- At most 10 photos per uploader across the whole set.
- Uploaders who were in the set before the rebuild are train-only (`data/photos/train-only-uploaders.txt`).
  About 20% of new uploaders go to test, by a stable hash of their name; the rest go to train.
- `train` means every photo that is not test. There is no fixed validation split: with every old
  uploader in train it had 6 photos left. Scores come from cross-validation instead: `folds()` cuts
  the train photos into 5 folds, keeping everything linked by an uploader, a sequence or a sample
  point in one fold.
- A sample point keeps the split of its first photo; a photo there from an uploader of another split
  is skipped.
- Photos with no uploader name are not used: they cannot be kept apart.

To rebuild (the model server must be running, for the photo check):

```
.venv\Scripts\python rebuild_photos.py --points-per-district 8 --mapillary 3 --wikimedia 6
```

The first run retires the old test set, puts the rest in train, applies the cap (dropped photos are
listed in `rejected.csv` with the reason, and their files deleted), then fetches. Later runs only
fetch. A photo set from before the validation split was dropped is converted by any run, or by
`rebuild_photos.py --no-fetch`, which does nothing else. It prints photos and uploaders per province and split, and exits with an error if anything is
in two splits. Never open the test photos; the photo check looks at them automatically.

### Photos people send us

`docs/collecting-photos.md` is the page to send to volunteers. Put what they send in
`data/incoming/<code>/`: the photos in `photos/`, and one CSV with a `file` column and any of `person`,
`lat`, `lon`, `precision` (`gps`, `area`, `district`), `place` and `status`. `<code>` is a random ID with at
least one digit, never a name. Give each person their own code, and the same code every time.

```
.venv\Scripts\python import_photos.py k7m2              # needs the model server
.venv\Scripts\python import_photos.py --remove k7m2     # take them out again (or list single files)
```

- Folders listed in `data/incoming/development.txt` go to train, **all others to test**.
- The place comes from the photo's GPS, else `lat`/`lon`, else the place text matched against the place
  tree. Unknown or ambiguous places and bare provinces are rejected, never guessed. If the sources
  name different districts, the photo is listed as "you decide".
- Photos known only by area or district are stored without coordinates: they count for province and
  district, never for distances.
- With a `status` column, only rows starting with "ok" or "label read from the photo's own sign" are
  imported. In development folders, rows whose status has that second text get the split `sign-label`,
  scored alone with `clueless evaluate --split sign-label`. They do not count towards the cap.
- Each photo is copied without metadata, then goes through the ground-level check and the privacy gate.
  At most 10 per person are kept. A real outdoor view the ground-level check wrongly refuses can be
  listed in `reviewed_photos.csv` with its id and the reason; it still has to pass the privacy gate.
  HEIC files are not read: convert them to JPEG first.
- `data/photos/import-reports/<code>.csv` says what happened to every row.

### Reporting a result

`scoring.py` (and `pk.clueless.eval.Score` in the Java evaluator) always reports four things
together: right / total, the average over provinces (every province counted once), the baseline of
always guessing the most common province, and a 95% range. The range comes from resampling whole
uploaders, because photos by one uploader are not independent. A resample can miss a province that
has only one or two uploaders; the average is then over the provinces drawn.

### Scoring the whole system

`evaluate_folds.py` runs `clueless evaluate` on every non-test photo in five folds that share no
uploader, each with the looks-like cut-off chosen on the other four. Take the five cut-offs from
`model-server/tools/choose_province_cutoff.py`; the model server must be running.

```
.venv\Scripts\python evaluate_folds.py 0.83,0.84,0.82,0.78,0.86
```

Every photo's result goes to `data/eval/folds-results.csv`. Photos with no sign reading in the cache are
sent to the sign reader if one is set up, which uses up its free quota.

## Tests

```
cd tools
.venv\Scripts\python -m pytest
```

The tests build tiny GeoJSON and OSM files by hand inside a temporary folder; they never read
`data/`.
