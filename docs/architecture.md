# Clueless Architecture Spec

This spec defines the parts of the system, the data that moves between them, and the rules they must follow. Rafay's UML, DTOs and ADTs are built from it, so anything here can still change until we both agree.

## The system at a glance

Clue agents work in parallel; only the verdict lock decides the answer.

```mermaid
flowchart TD
  S[Photo stream] -->|queue| G[Privacy gate]
  G -->|private| R[Refused]
  G -->|public| A
  subgraph A[Clue agents, one thread each]
    T[Text agent]
    L[Looks-like agent]
    M[Map agent]
  end
  T --> P[Python model server]
  L --> P
  M --> O[OpenStreetMap data]
  A -->|clues| E[Rule engine]
  F[Rule file: ANTLR grammar to AST] --> E
  E -->|boost / restrict / lower| GM[Guess maps]
  GM --> Z[Zoom search]
  Z --> V[Verdict lock]
  V --> OUT[Verdict + evidence report]
```

Photos flow top to bottom; the three agents run side by side and only call outside services through the Python server and the OpenStreetMap data.

## Life of one photo

1. **Arrive.** The photo stream puts a `Photo` on the input queue (a replay of the test set, or a watched folder).
2. **Safety check.** The private-house detector runs first. If it says "private home" or isn't sure, the photo is refused and nothing else runs.
3. **Read clues in parallel.** The three clue agents (text, looks-like, map) each run on their own thread and produce `Clue` objects with a place and a strength.
4. **Apply rules.** The rule engine runs every parsed DSL rule against the clues and updates the shared `GuessMap` (boost, restrict, lower).
5. **Zoom in.** The recursive search walks Pakistan → province → city → area, following the strongest candidates.
6. **Go fetch.** For the top few candidate places, the map agent checks real place names and photos and adds more clues.
7. **Vote.** The verdict lock checks, level by level, whether at least 2 of the 3 evidence types agree. It locks the deepest level where they do.
8. **Report.** The output is a `Verdict` plus an evidence report: the place, how sure, and which clues led there.

## Main parts

One Java package per part. Each owner writes the Javadoc contracts for their own public methods.

| Package | What it owns | Main classes | Owner |
| --- | --- | --- | --- |
| `dto` | Immutable data passed between parts | `Photo`, `Clue`, `Evidence`, `Hypothesis`, `Verdict` | Rafay |
| `geo` | The place hierarchy and the shared scores | `GeoCell`, `GuessMap` (ADTs with AF, RI, `checkRep()`) | Rafay |
| `dsl` | The rule language | ANTLR grammar `Rules.g4`, AST node classes, `AstBuilder` visitor, `RuleInterpreter` | Talha |
| `agents` | The clue readers | `ClueAgent` interface; `TextAgent` (Rafay), `LooksLikeAgent` and `MapAgent` (Talha) | Split |
| `engine` | Runs the rules and the search | `RuleEngine`, `ZoomSearch` | Talha |
| `verdict` | The final decision | `VerdictLock` (2-of-3), `EvidenceReport` | Rafay (lock), Both (report) |
| `stream` | Photos coming in | `PhotoFeeder`, the input queue | Talha |
| `ml` | Talking to the Python models | `ModelClient` (HTTP) | Talha |
| `safety` | Refusing private places | `PrivacyGate` (calls the private-house detector) | Rafay |
| `app` | Wiring it all together, the demo screen | `Main`, demo UI | Both |

**Rule of thumb:** parts talk to each other only through the `dto` objects and the `geo` ADTs. No part reaches into another part's internals.

## Core data objects

All of these are immutable: `final` class, `final` fields, no setters. Any list or set is copied when the object is made (`List.copyOf`), so nobody outside can change it later. Java records are fine, as long as the record's constructor copies its lists.

| Object | What it is | Fields |
| --- | --- | --- |
| `LatLon` | A point on the map | latitude, longitude |
| `Photo` | One incoming photo | id, image file path, file hash, source (Mapillary / Wikimedia / upload), licence, capture date (may be empty) |
| `Clue` | One thing an agent noticed | agent type (TEXT / LOOK / MAP), clue kind (phone code, utility, script, landmark, terrain…), what was seen (e.g. "LESCO"), place it points to, level (province / city / area / route), strength 0–1, age of the data it came from (may be empty) |
| `Evidence` | All clues of one evidence type for one photo | evidence type, list of clues |
| `Hypothesis` | One candidate place | place, level, score 0–1, the clues supporting it |
| `Verdict` | The final answer | photo id, status (LOCKED / PARTIAL / REFUSED / UNKNOWN), place, level reached, confidence, which evidence types agreed, evidence report lines |

**Important: the true location is never inside `Photo`.** For test photos, the real coordinates live in a separate `GroundTruth` object that only the evaluator can see. If agents could see it, the scores would be fake.

## Place hierarchy and scoring (proposal to agree)

**The hierarchy.** Places form a tree: Pakistan → 7 provinces and territories (Punjab, Sindh, KP, Balochistan, Islamabad, Gilgit-Baltistan, AJK) → cities and towns → areas. Each node is a `GeoCell`. Routes (like the M-2) are a separate list, used only to restrict.

**The scores.** Every cell has a score from 0 to 1, and the scores of brothers (cells with the same parent) always add up to 1. So "Punjab 0.6" means 60% sure it's Punjab, and "Lahore 0.7" means 70% sure it's Lahore *if* it's Punjab. The overall chance of Lahore is 0.6 × 0.7 = 0.42.

**What each action does:**

- **boost by w:** turn the strength into a multiplier, `factor = 1 / (1 − w)`, so 0.5 → ×2, 0.8 → ×5, 0.9 → ×10, 0.95 → ×20. Multiply that place's score (and its parents' scores) by the factor, then rescale the brothers so they add up to 1 again.
- **restrict to:** set every brother not on the list to 0, then rescale.
- **lower by x:** weakens a clue before it is used: new strength = strength × (1 − x).
- **stop at / refuse:** don't change scores; they limit how deep the answer may go, or end it.

**Order inside one photo:** first the rules that adjust clues (lower), then the rules that move scores (boost, restrict), then stop and refuse.

**Worked example.** All 7 provinces start at 1/7. A LESCO sign (0.9, ×10) makes Punjab 10 / (10 + 6) = 0.63. A 042 number (0.8, ×5) then makes it 50 / (50 + 6) = 0.89.

**Why this way:** scores stay between 0 and 1, so the `GuessMap` rep invariant is simple ("brothers add up to 1, every score is between 0 and 1"), and "a city can never be more likely than its province" is automatically true. Independent clues multiply, which matches intuition. It is also easy to explain in the evidence report.

**Known weakness:** it treats clues as independent. A LESCO meter and a 042 number on the same shop are partly the same evidence, so the system may become overconfident. Fine for the first version; we can cap the total boost per photo later.

## Concurrency

The course wants both models of concurrency, and we use both.

**Message passing: the photo stream.** `PhotoFeeder` runs on its own thread and puts photos on a bounded `BlockingQueue<Photo>` (capacity 16). Worker threads take photos off the queue. If the queue is full, the feeder waits, so memory never blows up.

**Shared memory: the guess map.** For each photo, the three clue agents run at the same time on an `ExecutorService`. As each agent finds clues, the rule engine applies them straight to that photo's `GuessMap`, so several threads update the same map at once. Each agent call has a timeout (the ML models can be slow); an agent that times out simply gives no vote.

**The race we must prevent.** A boost is read → multiply → rescale. If two threads boost at the same moment, both can read the old scores and one boost gets lost:

1. Thread A reads Punjab = 0.14.
2. Thread B reads Punjab = 0.14.
3. A writes the LESCO boost: Punjab = 0.63.
4. B writes the 042 boost from the old value: Punjab = 0.45. The LESCO boost is gone.

**The fix.** Every `GuessMap` change runs fully inside one write lock (`ReentrantReadWriteLock`), so read-multiply-rescale can't interleave. Reads (for the search and the report) take the read lock.

**Other shared state:**

- The verdict is set exactly once with `AtomicReference.compareAndSet`, so two threads can never both "lock" a different answer.
- Map lookups shared across photos are cached in a `ConcurrentHashMap` using `computeIfAbsent`.

**How we prove it.** A nice property of our maths: multiplying and rescaling give the same final scores in any order. So the stress test is simple: 8 threads apply 1,000 random boosts to one map, and the result must equal applying the same boosts one by one in a single thread, with `checkRep()` passing after every change. Without the lock this test fails; with it, it passes. This order-doesn't-matter property is also a great target for the Formal Methods project.

## Recursive zoom-in search

`ZoomSearch` starts at Pakistan and goes one level deeper each call, exploring the top 2 children at each step and keeping the best path.

```
search(cell, depth):
    if cell has no children            -> return path [cell]     # base case 1: reached an area
    if depth == MAX_DEPTH (3)          -> return path [cell]     # base case 2: depth limit
    if a stop rule applies at this level -> return path [cell]   # base case 3: rule says stop
    best = top 2 children with score >= 0.3
    if best is empty                   -> return path [cell]     # base case 4: nobody is sure enough
    for each child in best:
        candidate = [cell] + search(child, depth + 1)
    return the candidate with the highest overall score
```

**Why it always stops:**

1. Every recursive call is one level deeper (`depth + 1`), and depth can't go past 3.
2. The place hierarchy is a tree with no loops (part of `GeoCell`'s rep invariant), so no cell is visited twice on one path.
3. Each call makes at most 2 recursive calls, so the whole search is at most 1 + 2 + 4 + 8 = 15 calls.

Since depth grows by one every call and has a hard cap, the recursion must hit a base case.

## The 2-of-3 verdict lock

To know whether evidence types agree, each type needs its own opinion. So each photo keeps **four** guess maps: one per evidence type (text, look, map), each built only from that type's clues, plus one combined map that the search and the report use.

**How a vote works:**

- At each level, an evidence type **votes** for its own top place, but only if that place scores at least 0.5 in its own map.
- If a type has no clues at that level, it doesn't vote there.
- A level is **agreed** when at least 2 types vote for the same place.
- The answer locks at the **deepest agreed level**.

**Possible results:**

| Status | Meaning | Example |
| --- | --- | --- |
| LOCKED | Agreement at city level or deeper, or on a province with only one city | "Lahore" |
| PARTIAL | Agreement only at province level | "Punjab, not sure which city" |
| UNKNOWN | No two types agree anywhere | "Can't tell" |
| REFUSED | The safety check stopped it | Private home |

**Once set, never changed.** `VerdictLock` holds the result in an `AtomicReference` and sets it with `compareAndSet(null, verdict)`. Only the first write wins, so no late thread can overwrite a locked answer. This is a clean invariant for the Formal Methods project: "a verdict, once set, never changes" and "a LOCKED verdict always has at least 2 agreeing types".

## Talking to the ML models

The models (sign reading, the looks-like model, the private-house detector) run in a small Python server. The Java system calls it over HTTP. All decision logic stays in Java; Python only answers "what's in this image?".

| Endpoint | Input | Returns | Used by |
| --- | --- | --- | --- |
| `POST /read-signs` | image | list of text found: words, script (Urdu / Sindhi / Pashto / English), confidence | `TextAgent` |
| `POST /looks-like` | image, labels | how well each label fits: terrain, plants, buildings (CLIP) | `LooksLikeAgent` |
| `POST /province-scores` | image | a score per province, adding up to 1 (StreetCLIP) | `LooksLikeAgent` |
| `POST /private-house` | image | private home yes/no + confidence | `PrivacyGate` |
| `GET /health` | – | server is up | startup check |

**Rules for the bridge:**

- Java uses `java.net.http.HttpClient` with a timeout on every call.
- Answers are turned into immutable Java objects right away.
- If the server is down or slow, that agent gives no vote; the system never crashes or hangs.
- API keys for any outside AI service stay in the Python server's settings, never in the Java code or the repo.

## Real data the system needs

| Need | Source | Notes |
| --- | --- | --- |
| Province borders | geoBoundaries (open licence) or OpenStreetMap | Builds the top of the `GeoCell` tree |
| Cities, towns, areas | OpenStreetMap Pakistan extract (downloaded once, used offline) | Avoids hammering online map services |
| Shop, mosque, school, bank names | Same OpenStreetMap extract | Used by go-fetch. Check the extract keeps "last edited" dates for the freshness rule; if not, look up only the top few candidates online |
| Power lines, canals, rail crossings | Same OpenStreetMap extract | For the combo search and power-line clue |
| Reference tables (landline codes, electricity company areas, postal codes) | Small lookup files typed from official lists (PTCL, NEPRA, Pakistan Post) | Each file records where it came from |
| Test and training photos | Mapillary API, Wikimedia Commons | Openly licensed, with coordinates. Test photos kept fully separate |
| Global comparison | IM2GPS3k, OSV-5M subsets | Same scoring as published papers |
| Checking top candidates | Google Places API | A few lookups per photo, inside the agreed budget |

## Decisions made while building (December 2026)

- **Reference tables become rules.** Phone codes (PTCL), post codes (Pakistan Post) and electricity
  company territories (NEPRA licences) are kept as sourced tables in `reference/`.
  `tools/build_reference.py` turns them into `rules/reference.rules`, so they go through the same
  rule language, engine and vote as everything else. Startup checks that every place a rule names
  is in the tree (`RulePlaces`).
- **The map agent is a step, not an agent.** MAP evidence comes from the nationwide map lookup, which
  runs after the agents, and from go-fetch during the zoom. Both match the photo's sign texts against
  OpenStreetMap features. Agents run in parallel and can't see each other's clues, so a separate map
  agent would have nothing of the photo's to work with. A scene-to-map step (canals, power lines,
  railways) is left out for now: those features are spread over most of the country, so the
  evidence would be weak. Revisit it if evaluation shows MAP is the missing vote.
- **`Photo` stays id plus file.** Source, licence, author and capture date live in `photos.csv`, read
  only by the evaluator and for credits. A Wikimedia title or page URL often names the place, so
  agents must never see it. `GroundTruth` is in `pk.clueless.eval` and is read only by the evaluator.
- **Train and test are split by sample point,** never by photo, so photos of the same street can't
  be on both sides. Tune thresholds on `train` only.
- **The demo is a local web page** (`app.DemoServer`, the JDK HTTP server on 127.0.0.1) started with
  `clueless serve`. Answers are scored with `clueless evaluate` (see `Evaluation` for the measures).

### After the first evaluation (22 December 2026)

The first evaluation on 90 training photos answered none of them. Each fix below was measured
on training photos only; the test photos were not looked at.

- **A type also votes for a place that stands out** (`Voter.VOTE_LEAD` = 2): its share is at least
  twice its best sibling's. The 0.5 cut-off was set on a 3-province test tree. Among 7 provinces,
  one clue of strength 0.6 (×2.5) gives 29%, and among the 20-odd districts of a province 11%, so
  real photos could never vote.
- **Place names on signs are evidence.** `rules/place-names.rules` (from
  `tools/build_place_rules.py`) boosts a district when a sign names it or one of its towns. A
  reviewed stoplist leaves out names that mean something else ("Tank", "Khyber"). Only the OSM
  `name`, `name:en` and `name:ur` tags become aliases: names in other languages and alternative
  names made rules no sign will fire ("Altstadt von Lahore"). That took the file from 3,301 rules
  to 1,837 (1,470 gone, 1,236 of them in Arabic script and 234 in Latin; 6 new, for town names
  that were only ambiguous because of a dropped alias).
- **The looks-like agent's province guess came from a trained classifier** (since replaced, see
  "Province guess from StreetCLIP" below). Asking zero-shot
  CLIP "a street in Punjab, Pakistan" was right 29% of the time, below the 47% of always answering
  the most common province. A linear classifier on CLIP image features, trained on 158 cleaned
  training photos (see the next point), is right on 54 of the 77 validation photos (70%; always
  answering Sindh gets 42, 55%), and on 28 of the 30 where it is at least 70% sure (93%). Only those
  sure guesses become clues (`LooksLikeAgent.CLASSIFIER_MIN_SCORE`).
- **The trained classifier's guess was switched off by default** (the guess is on again since it comes
  from StreetCLIP, see below). The
  photo set's split kept sample points apart but not uploaders: 57 of the 77 validation photos
  share an uploader with the classifier's training photos, one uploader has 132 of the 235 train
  and validation photos, and with uploaders kept apart the classifier is right on 54 of 235, and on
  8 of 93 when at least 70% sure. Its 70% mostly came from recognising one uploader's photos. The
  zero-shot fallback was right 29% of the time. Both are behind the one setting; the scene clues
  (`scene shows`, `scene is`, including the private-house refusal) stay on.
- **Only ground-level photos of places** (`tools/photo_check.py`). The photo fetch took every
  geotagged photo near a sample point, and 53 of 333 showed no place: 29 NASA photos from space
  (tagged with the ground point below the station), 8 of people, 7 of objects or paintings, 5
  indoors, 3 of only sky, 1 blank. NASA photos are caught by file name and credit, the rest by CLIP
  against ground-level and reject labels; the fetcher now checks every new photo. Checked by eye on
  the 278 training photos, it caught 39 of the 42 bad ones and wrongly dropped 3 of 231 good ones.
  Applied to every split (43 train, 10 test removed) without anyone looking at the test photos,
  which leaves 235 train and 45 test. Before the clean-up the classifier's figures were 60 of 97
  (62%) and 27 of 29 (93%).
- **Map matching ignores nationwide brands** (`rules/national-brands.csv`, reviewed), number-only
  signs, and one-letter differences in words under six letters. "Jazz" appears in one city in
  OpenStreetMap but is on every second street, "232" matched a house number, and "Kiran Motors"
  matched "Miran Motors".
- **Posters are evidence too.** Election posters show a constituency code (`NA-125`, `PP-160`)
  that belongs to a district. The sign reader is asked for posters and banners, the plate filter no
  longer drops a bare code, and `rules/constituencies.rules` (863 rules for 846 of the 852
  constituencies of the 2023 delimitation, from `tools/build_constituencies.py`) boosts its district.
- **The photo set is split by uploader** (`tools/photo_split.py`, `tools/rebuild_photos.py`, 23
  December 2026). The first split kept sample points apart but not uploaders: one Mapillary
  uploader had 132 of the 235 train photos, 57 of the 77 validation photos and 41 of the 45 test
  photos shared an uploader with the classifier's training photos, and the classifier's score
  mostly measured recognising that uploader's photos. Now no uploader, capture sequence or sample
  point is in two splits (a test checks the real set), there are at most 10 photos per uploader,
  every uploader of the old set is train-only, and new uploaders go about 20% each to validation
  and test. **The old test set is retired** (its 45 photos are listed in `rejected.csv`, unopened):
  it shared uploaders with training, so it could not measure anything fairly.
- **The rebuilt set falls far short of the aim** of 60 photos per province from 15 uploaders.
  Photos and uploaders (photos / uploaders):

  | Province | Train | Validation | Test |
  |---|---|---|---|
  | Azad Kashmir | 2 / 1 | 0 | 0 |
  | Balochistan | 16 / 8 | 0 | 0 |
  | Gilgit-Baltistan | 20 / 8 | 0 | 0 |
  | Islamabad Capital Territory | 18 / 5 | 0 | 0 |
  | Khyber Pakhtunkhwa | 48 / 14 | 0 | 3 / 1 |
  | Punjab | 164 / 34 | 6 / 4 | 1 / 1 |
  | Sindh | 54 / 14 | 0 | 1 / 1 |

  Mapillary in Pakistan is mostly a few heavy uploaders (around most sample points the first 50
  images came from one). Wikimedia Commons refused connections from this network for most of 23
  December; once it answered, a run searching it at up to 8 points per district added 7 photos in
  2.5 hours before it was stopped at 65% of the points. 333 photos in all (282 Mapillary, 51
  Wikimedia). The ground-level photo check was not
  loosened. Validation and test (5 photos each) are too small to measure anything yet.
- **The province classifier on the new split** (report only; the looks-like province guess stays
  off, see above). Validation: right on 4 of the 5 photos, never at least 70% sure; always guessing
  Punjab gets 5 of 5 (all 5 are in Punjab). With so few validation photos, a cross-validation over
  the 316 train photos, grouped so no uploader is on both sides, says more: right on 172 of 316
  (54%), and on 60 of 75 (80%) when at least 70% sure; always guessing each fold's most common
  province gets 158 (50%). Averaged over provinces, 25% against 14%: it mostly answers Punjab
  (143 of 158 Punjab photos right, Sindh 7 of 54, Balochistan and Islamabad 0).
- **No fixed validation split** (23 December 2026). Keeping every old uploader in train left 6
  validation photos, too few to measure anything. Every photo that is not test is now `train`, and
  scores come from 5-fold cross-validation grouped by uploader: photos linked by an uploader, a
  capture sequence or a sample point, directly or through other photos, are always in one fold
  (`photo_split.folds`; the 328 photos form 48 such groups, the largest 72 photos). The test set is
  unchanged and `evaluate` has no option that mixes it with other photos.
- **Every result is reported with its context** (`tools/scoring.py`, `eval.Score`): right / total,
  the average over provinces, the most-common baseline, and a 95% range from resampling whole
  uploaders.
- **The province classifier, cross-validated over all 328 non-test photos** (83 uploaders), is no
  better than its baseline, so it stays off:

  | | Right | 95% range | Average over provinces (95% range) |
  |---|---|---|---|
  | All photos | 167 of 328 (51%) | 38% to 63% | 19% (15% to 30%) |
  | Always the most common province | 170 of 328 (52%) | | 14% |
  | When at least 70% sure | 50 of 92 (54%) | 35% to 75% | 20% (20% to 25%) |
  | Always the most common, same photos | 50 of 92 (54%) | | 20% |

  By province: Punjab 154 of 170, Khyber Pakhtunkhwa 8 of 48, Gilgit-Baltistan 5 of 20, Sindh 0 of
  54, Islamabad 0 of 18, Balochistan 0 of 16, Azad Kashmir 0 of 2. This replaces the
  cross-validation figures above (172 of 316), which used an earlier grouping.
- **Photos we collect ourselves** come in through `tools/import_photos.py` (volunteers get
  `docs/collecting-photos.md`). A photo's place is known to `gps`, `area` or `district` precision
  (`GroundTruth.Precision`); only gps photos have coordinates and count for distances. Collected
  photos go to test unless their folder is marked as development. The first folder, `dev1`, is
  development: of its 45 photos, 38 had a settled place; 7 of those were rejected (6 by the
  ground-level check, 1 by the privacy gate), 3 were over the cap of 10 per person, and 28 were
  imported (Islamabad 12, Azad Kashmir 8, Punjab 4, Khyber Pakhtunkhwa 2, Gilgit-Baltistan 2).
  With them in, the province classifier is right on 167 of 356 (47%, 95% range 35% to 59%, average
  over provinces 20%); the most common province gets 174 (49%, average 14%).
- **Photos reviewed by hand** (23 December 2026). The ground-level check had refused six `dev1` photos
  that are real outdoor views: a river bank called "person", a lake called "blank", three landscapes
  with a lot of sky, and a footbridge called "object or art". They are listed with a reason each in
  `tools/reviewed_photos.csv` and are let past that check. The check itself was not retuned: fitting
  it to photos we already know it gets wrong would only hide how often it is wrong. The privacy gate
  is separate and nobody can be listed past it.
- **`dev1` imported again** with the settled places. Of its 45 photos, 32 are in: 31 in the main set
  and 1 on the `sign-label` list, whose photos take nobody's place under the cap. 9 were over the cap
  of 10 per person (two of the reviewed photos among them), 2 are left out because the place is
  unknown, and the privacy gate refused 2 (scores 0.60 and 0.93). By province: Islamabad 14, Azad
  Kashmir 8, Punjab 4, Khyber Pakhtunkhwa 4 (one is the sign-label photo), Gilgit-Baltistan 2. By
  person: P1 11, P2 10, P3 5, PX 5, P4 1. The non-test set is now 359 photos.
- **One sign is one vote.** TEXT reads the signs and MAP looks the same signs up on the map, so a
  single "Multan Sweets" board could lock Multan on its own. Every clue now records the sign text
  it came from (`Clue.sourceText`, required for map matches; the Latin and original text of one
  sign share it), and the rule engine lists every boost with the signs behind it
  (`EngineOutcome.support`). TEXT and MAP count as two votes for a place only if at least two
  different signs are behind them; otherwise they are one. LOOK always counts on its own. The
  explanation says "agreeing because of different signs" or "only one sign behind this".
- **A vote needs a real clue behind it** (`Voter.VOTE_MIN_STRENGTH` = 0.5): a type votes for a
  place only if a boost of at least 0.5 backs that place or a place inside it. A single weak boost
  can win a flat level (two districts, one at x1.4) and used to vote.
- **Plate cities are not signs.** A number plate's city is a `PLATE_CITY` clue at 0.3
  (`TextAgent.PLATE_CITY_STRENGTH`), which no sign rule and no map match sees: cars travel, and a
  Lahore plate used to fire the Lahore place-name rule at 0.9.

### Measured on the validation photos (23 December 2026, older code)

**Measured on older code:** this branch's code before develop's later fixes were merged in (the
Islamabad sector pattern that fired on "UC-46", the constituency rules, the Gemini time limit). The
numbers are a record, not the current state; the next measurement replaces them.

- **The run:** the 77 cleaned validation photos, with signs read by Gemini `gemini-3.1-flash-lite`
  (with the poster prompt). The test photos were not opened or evaluated.
- **Result: 1 of 77 answered (1%).** LOCKED 0, PARTIAL 1, UNKNOWN 71, REFUSED 5. Province right on
  1 of 1 answer (Punjab, for a photo in Sargodha, agreed by TEXT, LOOK and MAP); city right on 0 of
  0 locked. Within 200 km: 1 of 77. The 5 refusals came from the privacy check, not the vote.
- **Groq was not measured to the end:** its daily token limit left 2 of the 77 photos unread, and
  the run was stopped.
- **Readers compared** on the 74 photos both read: Gemini found text on 35 (Groq 17) and read 74
  signs (Groq 49). Checked by eye, the extra text was real (a "Maryam Memorial Hospital" road sign,
  "Hamdard University" on a van). But only 1 photo for each reader had direct place evidence (its
  true district named, or that district's phone code). Most validation photos are dashcam views of
  roads with little readable text.

### Better answers (23 December 2026)

- **A type may support two tied places** (`Voter.MAX_PLACES_PER_LEVEL` = 2). At each level a type
  supports its top place, or the top two if they tie and together stand out (together at least
  half, or each at least twice the next place), each backed by a boost of at least 0.5. Code 051
  serves Rawalpindi and Islamabad alike, so TEXT supports both; with LOOK on Punjab the photo is now
  partial Punjab instead of unknown. A level locks only if exactly one place gets two votes, so the
  same tie in two types locks nothing, and one sign still never counts as both TEXT and MAP.
- **A best guess when the vote does not lock** (`BestGuess`): the top three provinces and districts
  of the combined map that have evidence behind them. Shown only for partial and unknown photos,
  labelled "best guess, not confirmed", never as the answer; none for refused photos or photos with
  no evidence. `clueless evaluate` scores it (top-1, top-3) over all photos.
- **Reports show only sign text that fired a rule or matched the map** (`EvidenceReport.shownClues`).
  Names read off election posters are no longer displayed; the report says how many texts it left
  out.

### Measured on the validation photos (23 December 2026, current code)

The code of `feature/better-answers` (all of the above). Validation photos only; the test photos
were not opened or evaluated.

- **Readings:** Gemini `gemini-3.1-flash-lite`, current prompt, fresh cache, each photo sent once,
  88 calls to Gemini in all. The key is on Google's **free tier** (its quota refusal names
  `GenerateRequestsPerMinutePerProjectPerModel-FreeTier`, 15 requests a minute): 72 of 77 photos
  were read, 5 were refused by that per-minute limit and left unread.
- **All 77 photos:** answered 1 (1%), province right on 1 of 1 answer. LOCKED 0, PARTIAL 1,
  UNKNOWN 71, REFUSED 5. Best guess: province top-1 31 of 77 (40%), top-3 33 of 77 (43%); district
  top-1 2 of 77 (3%), top-3 2 of 77 (3%). Always guessing Sindh: 42 of 77 (55%). The best guess is
  below that baseline: 33 photos have no evidence at all and count as misses; of the 44 with a best
  guess, 31 are right (70%).
- **The 33 photos where Gemini found any sign text** (chosen by that rule only): answered 1 (3%),
  LOCKED 0, PARTIAL 1, UNKNOWN 31, REFUSED 1. Best guess: province top-1 13 of 33 (39%), top-3 15 of
  33 (45%); district top-1 2 of 33 (6%), top-3 2 of 33 (6%). Always guessing Sindh: 15 of 33 (45%).
- **Refused photos, checked by eye:** 2 of the 5 were really homes (a walled courtyard, a mud house
  courtyard). The other 3 were an orchard photographed twice (privacy scores 0.52 and 0.63) and a
  shopfront (refused by the `scene is private_house` rule from the looks-like agent, not the privacy
  check).
- **Uploader leakage** (from the CSV files only). The split is by sample point, so one uploader can
  be on both sides. 57 of the 77 validation photos (74%) share an uploader with the classifier's
  training photos, 48 of them one Mapillary uploader; 41 of the 45 test photos (91%) do. No
  capture sequence is shared (the fetcher takes one photo per sequence).
- **The province classifier with no shared uploaders** (report only; the split and the live
  classifier are unchanged): 5-fold cross-validation over the 235 train and validation photos,
  grouped so no uploader or sequence is on both sides. Right on 54 of 235 (23%); when at least 70%
  sure, 8 of 93 (9%). Each fold guessing its training photos' most common province: 22 of 235 (9%).
  One uploader has 132 of the 235 photos (112 of them in Sindh): with that uploader held out the
  classifier is right on 11 of 132; on the other 103 photos, 43. Grouped by sample point only (as
  the live split), the same procedure gives 161 of 235 (69%). So the live classifier's 70% mostly
  reflects recognising one uploader's photos, and its sure guesses on a new uploader are mostly
  wrong. Uploaders per province (train and validation): Sindh 9 (124 photos), Punjab 23 (63),
  Gilgit-Baltistan 6 (15), Balochistan 8 (14), Khyber Pakhtunkhwa 8 (14), Islamabad Capital
  Territory 2 (3), Azad Kashmir 1 (2).

### Skyline spike (23 December 2026)

Can the line between sky and hills place a photo? Tried on the `spike/skyline` branch only (notes
in `spikes/skyline/README.md` there); nothing is wired into the app.

- **A simple version failed.** It compared each photo's skyline with the horizon computed from
  elevation data at about every kilometre of the photo's district. For 1 of 14 photos (7%) the
  grid point nearest the true spot was in the best 1% of its district; the pass mark, written down
  before matching, was 5 of 14.
- **This does not show that skylines can't work.** It shows that this version didn't, on 14
  photos. Its known limits:
  - **Camera pitch bends the skyline and isn't modelled.** Tilting the camera up or down curves
    the skyline towards the edges of the frame. The match only allowed for a constant shift.
  - **Camera roll isn't modelled.** A camera held slightly crooked slopes the whole skyline.
  - **Distance steps can skip far ridges.** Heights were sampled at steps of about 2% of the
    distance, which is almost 900 m at 40 km, so a narrow far ridge can fall between two samples.
  - **Only the true district was searched.** That made the test easier than real use, so the
    1 of 14 says nothing about finding a photo in a whole province.
- **No more skyline work is planned.**

### Province guess from StreetCLIP (23 December 2026)

StreetCLIP (`geolocal/StreetCLIP`, a CLIP ViT-L/14 trained on street photos by country and city) now
gives the looks-like agent its province guess. It is used as published, with no training of ours: it
compares the photo with one sentence per province or territory, the same seven as in the spike. The
guess is on by default (`--no-look-province` turns it off).

- **Licence: CC BY-NC 4.0, non-commercial use only.** Fine for this university project. **It must be
  replaced if Clueless is ever used commercially.**
- **Cut-off: 0.83** (`LooksLikeAgent.PROVINCE_MIN_SCORE`). A guess becomes a clue only at or above it;
  below it the agent says nothing about the province. The aim was that about 80% of the clues are right.
- **How it was chosen** (`model-server/tools/choose_province_cutoff.py`), on the 359 non-test photos by
  88 uploaders: the lowest cut-off, in steps of 0.01, from which at least 80% of the answers are right,
  there and at every higher cut-off that leaves at least 30 answers. The rule was run five times, each
  time without one fold of uploaders, and scored on that fold. The five cut-offs were 0.83, 0.84, 0.82,
  0.78 and 0.86. The app uses the one the rule gives on all 359 photos.
- **How often the clue is right, on uploaders the cut-off never saw:** 75 of 95 (79%), 95% range 68% to
  87%; average over provinces 76%, range 62% to 86%. Always saying the most common province of those 95
  photos: 24 of 95 (25%), average 14%. So one clue in five is wrong; it takes a second evidence type to
  give an answer.
- **By province named, right / times named:** Azad Kashmir 8 / 11, Balochistan 5 / 5, Gilgit-Baltistan
  18 / 19, Islamabad 24 / 29, Khyber Pakhtunkhwa 4 / 7, Punjab 11 / 15, Sindh 5 / 9.
- **If it always answered:** right on 200 of 359 (56%), range 48% to 63%; average over provinces 69%,
  range 61% to 74%. Always saying Punjab: 174 of 359 (48%), average 14%.
- **If the model is missing or down,** the agent still gives its scene clues, just no province.
- The trained classifier and its script stay in `model-server/tools/` as a record; the server no
  longer loads it.

### Measured by cross-validation (23 December 2026, with StreetCLIP)

The whole system on the 359 non-test photos by 88 uploaders (`tools/evaluate_folds.py`): five folds,
no uploader in two of them, each fold scored with the cut-off chosen on the other four. The test photos
were not opened or scored.

**Read this first: only 42 of the 359 photos have a sign reading** (32 by Gemini, 10 older). Reading the
rest needs more free calls than we had. The other 317 were scored without TEXT or MAP evidence, so LOOK
had nothing to agree with and they could not get an answer. The figures show what the system does with
that little, not what it does when every sign is read.

| | Right / total | 95% range | Average over provinces |
| --- | --- | --- | --- |
| Answered with the right province | 2 of 359 (1%) | 0% to 1% | 1% |
| Best guess, province top-1 | 78 of 359 (22%) | 16% to 28% | 39% (31% to 46%) |
| Best guess, province top-3 | 81 of 359 (23%) | 16% to 29% | 40% (32% to 47%) |
| Best guess, district top-1 and top-3 | 4 of 359 (1%) | 0% to 2% | 1% |
| Always saying Punjab | 174 of 359 (48%) | | 14% |

- **Got an answer: 2 of 359 (1%)**, both partial, both the right province: one in Islamabad by LOOK and
  MAP, one in Punjab by TEXT and MAP. LOCKED 0, PARTIAL 2, UNKNOWN 307, REFUSED 50. Both are among the 42
  photos with a reading (2 of 42, 5%).
- **The best guess is below the baseline over all photos**, because 249 photos have none (50 refused, 199
  without evidence) and count as misses. Of the 110 with a best guess, 78 are right (71%). Averaged over
  provinces it is above the baseline.
- **50 refusals (14%) is a lot for public photos:** 21 by the privacy check, 29 by the
  `scene is private_house` rule. They were not checked by eye.
- **Signs now match whole words only.** An Urdu place name also matched inside a longer word: the village
  کیل (Kel) inside the name شکیل, and للہ (Lilla) inside اللہ. English names already matched whole words
  only. One of the 42 read photos was affected; it was scored again and lost a wrong best guess.
- **Checking signs against the map was slow:** it asked the place tree for the district of every map
  feature. It now asks once per city, with the same results.

### Demo (23 December 2026)

`scripts/demo.ps1` starts the model server and the demo page with six non-test photos to click on
(`serve --examples DIR`). They were picked by hand to show different behaviours, so the page calls them
"examples, not results". Their signs were read beforehand with `gemini-3.1-flash-lite` into
`data/demo/signs`; the script gives the model server that cache and no API keys, so the demo sends
nothing out and works offline. Only the map picture needs the internet. `data/demo` is not in git. With
`-Live` (24 December 2026) the reader gets the key from `model-server/.env`, so the signs on dropped
photos are read too; those photos are sent to the reading service.

### City answers (24 December 2026)

- **The rule `when agreeing evidence < 2 at city then stop at province` is gone from `core.rules`.** It
  fired on every photo, so nothing could lock below the province. Its condition counts clues that name a
  place, but sign clues never do (rules give them places) and the looks-like agent only names provinces,
  so it never counted more than one type at city level. The rule wasn't needed: the vote already asks for
  two agreeing types at every level, and it counts the places that rules give to signs. Teaching the
  condition to count those too would have meant a second copy of the vote's own logic. The condition is
  still in the rule language.
- **One board is one sign, whatever its letter case.** The reader may list a board both as a sign
  ("FAISAL MOSQUE") and as a landmark ("Faisal Mosque"). That counted as two signs, so one board could
  give TEXT and MAP a vote each. Signs are now compared after normalising.
- **A province with one city.** When a province is agreed and has only one city in the place tree, the
  answer is that city. This applies to Islamabad. Azad Kashmir also has one entry at city level, but it is
  a placeholder named after the province (the district borders we use don't divide it), so it is not named.
- **The search now looks further.** With no stop rule it also checks cities and areas against the map for
  every photo with a likely enough place, so more map matches are found than before.
- **The page** says "Probably X, not confirmed" when nothing locks but there is a best guess; the status
  stays UNKNOWN. X is a district only if TEXT or MAP voted for it (two joined with "or" if they tie, as
  for code 051), and otherwise the first province of the best guess. On the 109
  non-test photos with a best guess and no answer, that names the right place 77 times; always naming the
  first district would, 64 times.
- **Known problem: the "Orange Line train" scene rule fires on photos from elsewhere.** On the 359
  non-test photos it made LOOK vote for Lahore 20 times, and 1 was in Lahore. No answer came from it, but
  one sign that names Lahore on such a photo would now lock Lahore. The rule needs a stricter check.
- **Second pin.** When a map match is strong enough to vote (0.5) and we know which map feature it is, a second
  pin shows where that is.

- **Measured again by cross-validation**, as on 23 December, on the same 359 non-test photos with the
  readings we have (47 now, 5 more than then). The old and the new code were run on the same readings: 2
  photos changed, both from the right province to the right city (Sargodha, by TEXT and MAP; Islamabad, by
  LOOK and MAP). LOCKED 2, PARTIAL 0, UNKNOWN 307, REFUSED 50. Best guess, province top-1: 79 of 359
  (22%), top-3: 82 of 359 (23%); district: 5 of 359 (1%). The extra right guess comes from a new reading
  (Layyah), not from the code.

## Still to decide

- [x] Agree the scoring maths above (Talha + Rafay)
- [x] Which sign reader to use: Gemini, `gemini-3.1-flash-lite` (the default). Groq (`qwen/qwen3.8-27b`) runs out of its daily token limit within one validation run. The Gemini key is on the free tier, 15 requests a minute for `gemini-3.1-flash-lite`, which found text on about twice as many photos as Groq; `gemini-3.8-flash` was busy; the free OpenRouter models were unavailable upstream
- [x] How to split and train so that no uploader is on both sides: the split is by uploader, and scores come from cross-validation grouped by uploader (see above). More uploaders per province are still needed
- [ ] The privacy threshold: 3 of the 5 validation refusals were not homes (an orchard at 0.52 and 0.63, a shopfront from the scene rule)
- [x] Which image model the looks-like agent uses: StreetCLIP, zero-shot, for the province; CLIP ViT-B/32 (`openai/clip-vit-base-patch32`) for the scene (see above)
- [ ] What replaces StreetCLIP if Clueless is ever used commercially: its licence (CC BY-NC 4.0) allows non-commercial use only
- [x] Vote thresholds: a type votes for a place with a share of at least 0.5, or at least twice its best sibling's (`VOTE_LEAD`), and only with a boost of at least 0.5 behind it (`VOTE_MIN_STRENGTH`); province guesses from the photo's looks count from 83% (`PROVINCE_MIN_SCORE`). Set on non-test photos only
- [ ] Search thresholds: the 0.3 search cut-off (`ZoomSearch.MIN_SHARE`) and the top-2 search width (`TOP_K`) are still the starting values and have not been tuned
- [ ] Whether to cap the total boost per photo, to stop overconfidence from clues that repeat each other. One case is handled: TEXT and MAP resting on the same sign now count as one vote. Clues repeating each other inside one type (a LESCO bill and a 042 number on one shop) still multiply
- [ ] Whether Sindhi and Pashto names (`name:sd`, `name:ps`) should come back as aliases: they were dropped with the other languages, but signs in Sindh and KP use those scripts
- [x] Java version and build tool (suggest Java 21 + Maven, since ANTLR has a ready Maven plugin)
