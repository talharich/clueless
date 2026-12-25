# Clueless

Clueless looks at a photo taken somewhere in Pakistan and works out where it was taken.

It works the way a strong GeoGuessr player does: it collects clues, then narrows the place down. It uses three kinds of evidence:

- **TEXT:** what the sign reader finds: place names, landline codes, electricity company names, constituency codes on election posters, the script, and well-known landmarks.
- **LOOK:** which province the photo looks like, from an image model, and only when it is sure enough.
- **MAP:** shops, landmarks and other named places in OpenStreetMap that match the signs and landmarks.

The system zooms in step by step, from Pakistan to a province, then a city (in practice its district), then an area. It only gives an answer when at least two of the three kinds of evidence agree. Otherwise it says it can't tell, and may show an unconfirmed best guess.

Big general models are much weaker on Pakistan than on the US or Europe, largely because Pakistan has almost no Street View coverage. Clueless is built around clues that are specific to Pakistan.

This is a Software Construction semester project at NUST SEECS.

## How it works

1. Photos wait in a queue, and worker threads take them off one by one.
2. A privacy gate refuses photos that look like a private home. If the check can't be done, the photo is refused too.
3. Two agents run in parallel and return clues: the text agent reads the signs, and the looks-like agent guesses the province. The looks-like agent also checks for the few scenes our rules name: a private house and Lahore's Orange Line train.
4. The sign texts and landmark names are looked up in map data for the whole country. Matches become MAP clues.
5. A recursive search zooms in from province to city to area. Each search builds its own guess map: a rule engine applies rules written in our own rule language to all the clues so far. At each step the search checks its top candidates (at most two) against the map data, adds any new matches as clues, and rebuilds the guess map.
6. The three kinds of evidence vote, each on its own guess map. The answer goes only as deep as at least two of them agree. A single sign can't count as both TEXT and MAP.
7. The verdict is locked, so it can't change afterwards. It comes with an evidence report: the clues, the votes and the rules that fired.

The full design is in [`docs/architecture.md`](docs/architecture.md). How well it works so far, including what failed, is in [`docs/results.md`](docs/results.md).

## Rule language

Rules are written in a small language parsed with ANTLR. Every rule has the same shape, with one or more conditions.

```
when <condition> [and <condition>] then <action>
```

Example rules are in [`rules/core.rules`](rules/core.rules).

## Repository layout

| Path | Contents |
| --- | --- |
| `src/main/java/pk/clueless/dto` | Immutable data objects (photo, clue, kinds of clue and evidence) |
| `src/main/java/pk/clueless/geo` | Place tree and guess map ADTs |
| `src/main/java/pk/clueless/dsl` | Rule language: parser and syntax tree |
| `src/main/antlr4/pk/clueless/dsl` | ANTLR grammar |
| `src/main/java/pk/clueless/agents` | The text agent and the looks-like agent |
| `src/main/java/pk/clueless/engine` | Rule engine, zoom search and map matching |
| `src/main/java/pk/clueless/verdict` | The 2-of-3 vote, verdict lock, best guess and evidence report |
| `src/main/java/pk/clueless/stream` | Photo queue and the pipeline that runs every step |
| `src/main/java/pk/clueless/ml` | Client for the Python model server |
| `src/main/java/pk/clueless/safety` | Privacy gate |
| `src/main/java/pk/clueless/app` | Entry point, settings and demo page |
| `src/main/java/pk/clueless/eval` | Scoring against photos with known places |
| `model-server/` | Python server for the vision models |
| `rules/` | Rule files and the list of nationwide brands that map matching ignores |
| `tools/` | Scripts that build the map data and the photo set, and score the system |
| `scripts/` | Starts the demo |

## Build

Requires Java 21 or newer and Maven.

```
mvn test
```

## Demo

On Windows. These are not in git and must be in place first:

- the model server with its two image models, CLIP and StreetCLIP ([`model-server/README.md`](model-server/README.md));
- the map data, `data/places.json` and `data/features.jsonl` ([`tools/README.md`](tools/README.md));
- the `data/demo` folder, copied from a laptop that has it;
- Maven's downloads: run `mvn compile exec:java` once with the internet on. It only prints the help text.

Then:

```
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1
```

It starts the model server and the demo page with six example photos, and works without the internet, except for the map picture. Add `-Live` to also read the signs on photos you drop on the page: this uses the key in `model-server/.env`, needs the internet and sends those photos to the sign reader. What to show is in [`docs/demo-script.md`](docs/demo-script.md).

StreetCLIP, the model behind the province guess, is licensed for non-commercial use only (CC BY-NC 4.0).

## Demo page

The demo server (`DemoServer`) serves one page, `src/main/resources/demo/index.html`, at http://127.0.0.1 on the chosen port. It is a single file with no build step: HTML, CSS and script together. Leaflet and the fonts come from a CDN and load without holding up the page, so without the internet it falls back to system fonts and leaves out only the detail map.

- Drop, choose or paste (Ctrl+V) a JPEG or PNG up to 15 MB, then press the button or Ctrl+Enter. Esc stops waiting.
- Or click one of the example photos under the button (from `/api/examples`, the `data/demo` folder): it runs at once, and the answer shows where the photo was really taken.
- Hover over the photo for a loupe that magnifies small sign text.
- The findings show the verdict, the zoom from province to area, and a row for each reader: its stages while the photo is read, then its vote, its clue count and whether it agrees. Consensus rings press a wax seal when two readers agree. An engraved survey map of Pakistan traces each reader's vote in its ink (click a reader's name to lift its tracing), and a detail map shows the answer with its coordinates. When the vote does not lock, the most likely provinces and districts are shown as a best guess, labelled not confirmed, and if nothing agreed at all the headline says "Probably X, not confirmed". If a sign matched a named place on the map, an ochre pin shows where that is. Then come the clues, the rules that fired and any warnings.
- The full evidence report can be copied or saved as a text file, and the page prints as one sheet.
- The survey map's province outlines are geoBoundaries gbOpen PAK ADM1 (public domain), simplified and embedded in the page.
- Hooks in the page script, each explained in a comment there:
  - `HEALTH_URL`: the footer's model server status. `DemoServer` has no health route yet, so it stays "not checked". Add a route that calls `ModelServerClient.health()` and set `HEALTH_URL` to it.
- The page is styled as an old sea chart: parchment with rhumb lines, a compass rose, the answer marked with an X at the end of a dotted trail, and the verdict sealed in wax. The three kinds of evidence keep the same ink everywhere: blue for TEXT, green for LOOK, ochre for MAP. Red is kept for what the system concludes.

## Working on the repo

Full setup, how to add a rule and how to add photos are in [`CONTRIBUTING.md`](CONTRIBUTING.md).

- Never commit straight to `main`. Branch off `develop`.
- New work goes on `feature/<name>`, fixes on `bugfix/<name>`.
- Keep commits small, with clear messages.
- Every pull request should be reviewed by the other team member before it is merged, with the review written in the pull request.
- Every public method needs a Javadoc contract (what it needs, what it promises, what it throws).
- Never commit photos, datasets or API keys.

## Responsible use

**Clueless is not for finding people or homes.** Do not use it to:

- work out where a person is, lives, works or has been;
- find a home or any other private address;
- stalk, harass, threaten or expose anyone;
- locate someone else's photo when they would not want its location known.

Use it on photos of public places that you took or are allowed to use. The privacy gate is only a safeguard: it can miss a home, and passing it does not make a use acceptable. Answers can be wrong, so never use one as proof of where somebody was.

If Clueless locates a photo of a home, report it with the [Wrong answer form](https://github.com/talharich/clueless/issues/new/choose), without attaching the photo or saying where the home is.

## Ethics

- Clueless is meant for photos of public places. It refuses photos that look like a private home. The check is automatic and can be wrong either way.
- It has no feature for recognising or tracking people. The sign reader is told not to describe people or name private people, and to give only the city on a number plate, never the number.
- To read signs, the model server sends the photo to an online AI service, unless the reading is already stored. The demo uses stored readings only, unless it is started with `-Live`.
- Our photos come from Mapillary and Wikimedia Commons (openly licensed) and from people who took them and gave us permission.

## Licence

Our code is under the [Apache License 2.0](LICENSE). The data and models keep their own licences, listed in [`NOTICE`](NOTICE): OpenStreetMap data is under the ODbL, and StreetCLIP is for non-commercial use only.

## Team

Talha Ameer Malik and Rafay
