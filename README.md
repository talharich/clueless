# Clueless

Clueless looks at a photo taken somewhere in Pakistan and works out where it was taken.

It works the way a strong GeoGuessr player does. Several small agents each read one kind of clue, such as the text on signs, landline codes, electricity company names, plants, buildings and terrain. Their guesses are combined and the system zooms in step by step, from Pakistan to a province, then a city, then an area. A final answer is only given when at least two of three independent kinds of evidence agree.

Big general models are much weaker on Pakistan than on the US or Europe, largely because Pakistan has almost no Street View coverage. Clueless is built around clues that are specific to Pakistan.

This is a Software Construction semester project at NUST SEECS.

## How it works

1. A photo arrives on the input stream.
2. A privacy gate refuses photos of private homes or private people.
3. Three clue agents run in parallel (text, looks-like, map).
4. A rule engine applies rules written in our own rule language and updates a shared guess map.
5. A recursive search zooms in from province to city to area.
6. The top candidate places are checked against real map data.
7. The verdict locks only when two of the three evidence types agree.
8. The output is a place plus an evidence report listing the clues behind it.

The full design is in [`docs/architecture.md`](docs/architecture.md).

## Rule language

Rules are written in a small language parsed with ANTLR. Every rule has the same shape.

```
when <condition> then <action>
```

Example rules are in [`rules/core.rules`](rules/core.rules).

## Repository layout

| Path | Contents |
| --- | --- |
| `src/main/java/pk/clueless/dto` | Immutable data objects (Photo, Clue, Evidence, Hypothesis, Verdict) |
| `src/main/java/pk/clueless/geo` | Place hierarchy and guess map ADTs |
| `src/main/java/pk/clueless/dsl` | Rule language: AST, visitor, interpreter |
| `src/main/antlr4/pk/clueless/dsl` | ANTLR grammar |
| `src/main/java/pk/clueless/agents` | Clue agents |
| `src/main/java/pk/clueless/engine` | Rule engine and zoom search |
| `src/main/java/pk/clueless/verdict` | Verdict lock and evidence report |
| `src/main/java/pk/clueless/stream` | Photo input stream |
| `src/main/java/pk/clueless/ml` | Client for the Python model server |
| `src/main/java/pk/clueless/safety` | Privacy gate |
| `src/main/java/pk/clueless/app` | Entry point and demo screen |
| `model-server/` | Python server for the vision models |
| `rules/` | Rule files |

## Build

Requires Java 21 and Maven.

```
mvn test
```

## Demo page

The demo server (`DemoServer`) serves one page, `src/main/resources/demo/index.html`, at http://127.0.0.1 on the chosen port. It is a single file with no build step: HTML, CSS and script together, with Leaflet and the fonts loaded from a CDN.

- Drop, choose or paste (Ctrl+V) a JPEG or PNG up to 15 MB, then press the button or Ctrl+Enter. Esc stops waiting.
- Hover over the photo for a loupe that magnifies small sign text.
- The findings show the verdict, the zoom from province to area, and a row for each reader: its stages while the photo is read, then its vote, its clue count and whether it agrees. Consensus rings press a wax seal when two readers agree. An engraved survey map of Pakistan traces each reader's vote in its ink (click a reader's name to lift its tracing), and a detail map shows the answer with its coordinates. Then come the clues, the rules that fired and any warnings.
- The full evidence report can be copied or saved as a text file, and the page prints as one sheet.
- The survey map's province outlines are geoBoundaries gbOpen PAK ADM1 (public domain), simplified and embedded in the page.
- Hooks in the page script, each explained in a comment there:
  - `HEALTH_URL`: the footer's model server status. `DemoServer` has no health route yet, so it stays "not checked". Add a route that calls `ModelServerClient.health()` and set `HEALTH_URL` to it.
  - `SPECIMENS`: example photos under the button, hidden while empty. `DemoServer` serves only the page and `/api/locate`, so an image needs a source the browser can fetch: a `data:` URI, an openly licensed image on a host that allows cross-origin requests, or a static route added for it.
- The page is styled as an old sea chart: parchment with rhumb lines, a compass rose, the answer marked with an X at the end of a dotted trail, and the verdict sealed in wax. The three kinds of evidence keep the same ink everywhere: blue for TEXT, green for LOOK, ochre for MAP. Red is kept for what the system concludes.

## Working on the repo

- Never commit straight to `main`. Branch off `develop`.
- New work goes on `feature/<name>`, fixes on `bugfix/<name>`.
- Keep commits small, with clear messages.
- Every pull request is reviewed by the other team member before it is merged, and the review is written in the pull request.
- Every public method has a Javadoc contract (what it needs, what it promises, what it throws).
- Photos, datasets and API keys are never committed.

## Ethics

Clueless only works on public places and newsworthy media. It refuses photos of private homes and never identifies or tracks people. Test photos come only from openly licensed sources with known locations.

## Team

Talha Ameer Malik and Rafay
