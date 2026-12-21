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

## Tests

```
cd tools
.venv\Scripts\python -m pytest
```

The tests build tiny GeoJSON and OSM files by hand inside a temporary folder; they never read
`data/`.
