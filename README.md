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

The full design is in [`docs/architecture.md`](docs/architecture.md). How well it works so far, including what failed, is in [`docs/results.md`](docs/results.md).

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
| `tools/` | Scripts that build the map data and the photo set, and score the system |
| `scripts/` | Starts the demo |

## Build

Requires Java 21 and Maven.

```
mvn test
```

## Demo

On Windows, with the model server set up ([`model-server/README.md`](model-server/README.md)) and the `data/demo` folder copied in (it is not in git):

```
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1
```

It starts the model server and the demo page with six example photos, and works without the internet. What to show is in [`docs/demo-script.md`](docs/demo-script.md).

StreetCLIP, the model behind the province guess, is licensed for non-commercial use only (CC BY-NC 4.0).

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
