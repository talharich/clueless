# Contributing to Clueless

You can help by adding a rule, adding photos through Mapillary, fixing code, or [reporting a wrong answer](https://github.com/talharich/clueless/issues/new/choose). Please read [Responsible use](README.md#responsible-use) first: Clueless is not for finding people or homes.

**Never put a private photo in an issue, a pull request or a commit.** This repository is public.

## Setup

The commands are for Windows PowerShell, run from the project folder unless a step says otherwise. You can stop after step 1 if you only want to add a rule.

You need:

- [Git](https://git-scm.com/downloads)
- [JDK 21 or newer](https://adoptium.net/)
- [Maven](https://maven.apache.org/download.cgi), with `mvn` on your PATH
- for steps 2 to 4, [Python 3.12 or newer](https://www.python.org/downloads/) (tested with 3.14) and about 5 GB of free disk space

### 1. Get the code and run the tests

```
git clone -b develop https://github.com/talharich/clueless.git
cd clueless
mvn test
```

This needs no data, no Python and no key.

### 2. Build the map data

```
mkdir data
curl.exe -L -o data/pakistan-latest.osm.pbf https://download.geofabrik.de/asia/pakistan-latest.osm.pbf
foreach ($level in 'ADM1', 'ADM2') {
    $info = Invoke-RestMethod "https://www.geoboundaries.org/api/current/gbOpen/PAK/$level/"
    curl.exe -L -o "data/geoBoundaries-PAK-$level.geojson" $info.gjDownloadURL
}
cd tools
py -3 -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt
.venv\Scripts\python build_data.py
cd ..
```

The map download is about 160 MB. Afterwards `data/` holds `places.json` and `features.jsonl`. More in [`tools/README.md`](tools/README.md).

### 3. Set up the model server

```
cd model-server
py -3 -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt -r requirements-dev.txt
copy .env.example .env
cd ..
model-server\.venv\Scripts\hf download geolocal/StreetCLIP --local-dir data/models/hf/StreetCLIP
```

StreetCLIP is about 1.7 GB and is for **non-commercial use only**. Without it there are no province guesses from the look of a photo.

To read signs, get a [Gemini API key](https://aistudio.google.com/apikey) and set `GEMINI_API_KEY` in `model-server/.env`. Photos are then sent to Google, so use only photos you may share. Without a key no signs are read, so an answer is unlikely. Never commit `.env`.

Start the server and leave it running. The first start downloads CLIP, about 600 MB:

```
cd model-server
.venv\Scripts\python -m app
```

### 4. Try it

In a second window, from the project folder:

```
mvn -q compile exec:java "-Dexec.args=serve"
```

Open http://127.0.0.1:8080/ and drop in a photo of a public place. You don't need the `data/demo` folder for this. Only `scripts\demo.ps1` needs it, and its photos are not published.

## Add a rule

A rule turns one clue into a place. Every new rule needs **a source and a test**. If you don't write code, use the [New rule form](https://github.com/talharich/clueless/issues/new/choose) instead.

1. **Find a source.** It must be a public page that shows the clue belongs to that place, official if possible. "Everyone knows" is not a source.
2. **Check it isn't there already.** Search `rules/`. Phone codes, post codes, electricity companies, constituency codes and place names have their own files, made by scripts. Don't edit those by hand: the top of each file says what to change instead.
3. **Write the test first**, in the `CoreRulesFile` class of [`RuleEngineTest.java`](src/test/java/pk/clueless/engine/RuleEngineTest.java). Test a sign that must match and one that only looks close. For example, for the Sindh Police rule:

   ```java
   @Test
   void sindhPolicePointsToSindh() throws IOException {
       List<Rule> core = RuleFileParser.parse(Path.of("rules", "core.rules")).rules();
       EngineOutcome match = engine.apply(core, List.of(sign("Sindh Police")), new FakeGuessMap(places), places);
       assertTrue(match.fired().stream().anyMatch(f -> f.explanation().contains("boost province Sindh")));

       EngineOutcome close = engine.apply(core, List.of(sign("Punjab Police")), new FakeGuessMap(places), places);
       assertFalse(close.fired().stream().anyMatch(f -> f.explanation().contains("boost province Sindh")));
   }
   ```

   These tests use the few places in `FakePlaceTree`. If your place is not there, add it.
4. **Run `mvn test` and see your test fail.**
5. **Add the rule** to [`rules/core.rules`](rules/core.rules), with the reason and the source above it:

   ```
   # Sindh Police operates only in Sindh.
   # Source: <link>, checked <date>
   when sign shows "Sindh Police" then boost province Sindh by 0.7
   ```

   The number is how strongly the clue points to the place, from 0 to 1. Use about 0.9 for something found nowhere else, and 0.5 to 0.7 when there are exceptions. Use `boost`, not `restrict`, unless the clue really can't appear anywhere else.
6. **Run `mvn test` again.** It also checks that every rule file can be read.

A rule must never point to a person, a home or a private address.

## Add photos through Mapillary

We don't take photos in pull requests or issues. Upload them to [Mapillary](https://www.mapillary.com/) and our scripts can find them there.

**Uploading is public.** Mapillary shows your photo, its exact location and your username to everyone, and others may reuse it under CC BY-SA 4.0. If you don't want that, don't upload it.

### What to photograph

Public places only: streets, markets, shops, stations, bridges, public buildings and landscapes. Signs are very useful. We are shortest of photos from Balochistan, Azad Kashmir and Gilgit-Baltistan.

### What not to photograph

- **Homes**, yours or anyone else's, or anything taken from your home or your own street.
- **Close-ups of people.** Wait until people have passed, or stand further back. Mapillary blurs faces and number plates, but it can miss some.
- **Anything while driving.** Take photos on foot, somewhere safe.
- Military places, checkpoints, or anywhere photos are not allowed.

### How to do it

1. Make a Mapillary account and install its app. Pick a username that isn't your real name if you want to stay private.
2. Switch on location for the app, walk, and take ordinary photos, not 360° ones. Different places help more than many photos of one place.
3. Look through the photos before you upload, and delete any that break the list above.
4. Upload them, and wait until Mapillary shows them on its map.

### Fetching them into your own copy

You need steps 2 and 3 of the setup, with the model server running.

1. Get a free access token from the [Mapillary developer page](https://www.mapillary.com/dashboard/developers) and add this line to `model-server/.env`:

   ```
   MAPILLARY_ACCESS_TOKEN=<your token>
   ```

2. Run:

   ```
   cd tools
   .venv\Scripts\python fetch_photos.py --points-per-district 3 --mapillary 2 --wikimedia 0
   ```

The script looks near a few towns in each district and takes a few photos from each, so it may not pick yours. It can't fetch one chosen photo. The photos stay in `data/photos/`, which git ignores. Never commit them, and never look at the photos marked `test`.

## Send a pull request

- Branch off `develop`, as `feature/<name>` or `bugfix/<name>`, and open the pull request into `develop`.
- Write the tests before the code, and run `mvn test` after every change. If you changed Python, also run `.venv\Scripts\python -m pytest` in `tools` or `model-server`.
- Every public method needs a Javadoc contract: what it needs, what it promises and what it throws.
- Fill in the checklist in the pull request template.
- Don't commit photos, datasets, API keys or personal details.
- List any new data source or model in [`NOTICE`](NOTICE) with its licence. If you can't find the licence, say so there.

Unless you say otherwise, what you contribute is under the [Apache License 2.0](LICENSE), like the rest of our code.
