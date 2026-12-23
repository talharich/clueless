# Model server

A small Python server that runs the vision models. The Java system calls it over HTTP. All decisions stay in Java; this server only answers "what is in this image?".

## Endpoints

All requests and replies are JSON. Images are sent base64-encoded in the `image` field, at most 10 MB after decoding (bigger gives `413`, invalid base64 or a file that isn't an image gives `400`). Images are decoded in memory only: they are never written to disk, and neither the image bytes nor full sign text are logged at info level.

| Endpoint | Request | Reply | Used by |
| --- | --- | --- | --- |
| `GET /health` | none | `{"status": "ok", "models": {"clip": true, "sign_reader": true}, "sign_reader": {"name": "openrouter", "requests_today": 3}}` | startup check |
| `POST /private-house` | `{"image"}` | `{"private_house_score": 0.12}` | `ModelPrivacyGate` |
| `POST /read-signs` | `{"image"}` | `{"signs": [{"text_original", "text_latin", "script"}], "phone_codes": [], "landmarks": [], "plate_cities": []}` | `TextAgent` |
| `POST /looks-like` | `{"image", "labels": [...]}` | `[{"label", "score"}]`, softmax over the labels sent | `LooksLikeAgent` |

- `/private-house` is zero-shot CLIP with a fixed set of prompts (private home inside or outside, against public street, shop, market, road, monument). The score is the total share of the private-home prompts.
- `/looks-like` is zero-shot CLIP: no training, it just scores each label against the image.
- `/read-signs` asks a vision model to read the signs and return strict JSON. Which service it uses is set by `SIGN_READER` (see [Sign readers](#sign-readers)). The reply, the prompt and the privacy rules below are the same whichever reader runs. Replies are cached per photo (see [Reading cache](#reading-cache)). It answers `502` when the service refuses the call or no valid JSON comes back after the retry, and `503` when every model is out (for example the daily free limit is reached) or the reader's key is not set. `detail` always says why.
- `/health` reports the active sign reader and how many requests this server process has sent it on the current UTC day. Failed attempts are counted. Cache hits are not.

## Sign readers

`SIGN_READER` in `.env` picks the service: `openrouter` (the default) or `gemini`.

### OpenRouter (default)

Uses OpenRouter's free vision models through its OpenAI-compatible chat completions API, with the image sent as a base64 data URL. Set `OPENROUTER_API_KEY`, and set `OPENROUTER_MODELS` to a comma-separated list of free (`:free`) vision models. They are tried in order. To see which free vision models are on offer today:

```
.venv\Scripts\python tools\list_free_vision_models.py
```

Free use allows 20 requests a minute and 50 a day, and failed attempts count. So the reader:

- starts requests at least 3 seconds apart, across all request threads;
- on `429`, `5xx`, a timeout or a model that no longer exists (`404`), moves on to the next model and never asks a model that answered `429` again for the same photo;
- on a reply that isn't valid JSON, retries once on the next model, never the same one, and answers `502` after a second bad reply;
- on OpenRouter's account-wide "free-models-per-day" limit, stops straight away, because every free model shares it, and answers `503` without sending any more requests until the next UTC day;
- answers `503` ("daily free limit reached ...") once every model in the list is out;
- answers `502` with OpenRouter's reason on any other error, for example `401` for a bad key.

### Groq

`SIGN_READER=groq` uses Groq's vision models through the same OpenAI-compatible API as OpenRouter. It uses the same order, fallbacks and single bad-JSON retry. Set `GROQ_API_KEY`. `GROQ_MODELS` lists the vision models to try, in order; the default is `qwen/qwen3.8-27b`.

On the free tier a vision model allows about 100 requests a day and 7,000 input tokens a minute, and one photo uses about 2,360 tokens. So:

- calls start 25 seconds apart (`SIGN_MIN_INTERVAL_S`), so the per-minute limit is rarely hit;
- a 429 for **requests per day** answers `503` and sends no more requests until the next UTC day;
- a 429 for tokens per minute is waited out once if Groq says it clears within 5 seconds, else answers `503` for that photo only;
- a photo over 2.8 MB is sent as a smaller JPEG, because Groq takes base64 images up to 4 MB.

With the reading cache, each photo costs one request once, so about 100 new photos can be read a day.

### Gemini

`SIGN_READER=gemini` uses Google Gemini with a JSON schema. Set `GEMINI_API_KEY`; its Google project needs Gemini API access. On a bad reply it retries once on the same model, then answers `502`. If Google refuses the call (for example `403` because the project needs billing, or `429` for quota), it answers `502` straight away with Google's reason in `detail`. A busy (`503` "high demand") or rate-limited (`429`) Gemini is answered `503`: try again later. Each call has a 60 s time limit and at most one retry, so a busy model can't hold a request for minutes. If the default model is busy, pick another with `GEMINI_MODEL` (on 23 December 2026 `gemini-3.1-flash-lite` answered while `gemini-3.8-flash` was busy).

## Province classifier

`POST /province-scores` (body `{"image": ...}`) answers one probability per province, adding up to 1. The scores come from a small classifier trained on CLIP image features of the **training photos** fetched by `tools/fetch_photos.py` at the repo root. If no classifier has been trained, it answers `503`, and the Java looks-like agent falls back to the old zero-shot labels.

Why: asking CLIP how well "a street in Punjab, Pakistan" fits a photo was right only 29% of the time on the training photos, while always answering the most common province gets 47%. The trained classifier gets 54 of 77 validation photos right (70%; always answering Sindh gets 55% there), and 28 of 30 (93%) when it is at least 70% sure. These are after `tools/photo_check.py` removed photos that show no place (see `tools/README.md`). The Java system does not use it unless started with `--look-province`: with uploaders kept apart (no uploader in both training and test) it was right on 54 of 235, and its sure guesses on 8 of 93, see `docs/architecture.md`.

Train it (about a minute) from this folder, after fetching photos:

```
.venv\Scripts\python -m tools.train_province_probe
```

It is fitted on the `train` photos and scored on the `validation` photos, which come from other uploaders (the set is split by uploader, see `tools/README.md`; the figures above were measured on the earlier split, which shared uploaders). It prints right out of total, the average over provinces, how often it is right when at least 70% sure, and the same for always guessing the most common train province. The test photos are never looked at. It writes the validation photos to `data/photos/validation/` for tuning the whole system (`clueless evaluate --photos data/photos/validation --split all`), and the classifier to `data/models/province-probe.json` (move it with `PROVINCE_PROBE_FILE`). The server loads it at startup. `/health` shows `"province_probe": true`. Retrain after fetching more photos or changing `CLIP_MODEL`; a classifier trained on another CLIP model is not used.

## Reading cache

Every successful `/read-signs` reply is saved in `data/cache/signs/` at the repo root (move it with `SIGN_CACHE_DIR`). Each file is named by the SHA-256 of the image bytes and holds only the final, cleaned JSON reply. The image itself is never stored. Reading the same photo again is answered from the cache and costs no request. The reply then carries the header `X-Sign-Cache: hit`, and `miss` when it was read fresh.

Nothing clears the cache, not even a restart. Entries stay until you delete them by hand: delete one file to re-read that photo, or the whole folder to start over. Failed reads are not cached. `data/` is in `.gitignore`, so the cache, like the photos, is never committed.

### Privacy rules for `/read-signs`

These are asked for in the prompt and enforced again in code on every reply:

- Nothing about people. The reply has no field for people or faces, and any extra field the model adds is dropped.
- Number plates: only the city or region is kept. Plate numbers are stripped from `plate_cities`, and a sign that is only a plate number is dropped, unless it is an election constituency code from a poster (`NA`, `PP`, `PS`, `PK` or `PB` and up to three digits, such as `NA-125`). The prompt asks for posters, banners, billboards and wall paintings as well as signs.
- Phone numbers: runs of 7 or more digits are cut out of sign text, and `phone_codes` keeps only area codes (0 and 2 to 4 digits) like `042` or `05828`.
- Names of private people can't be spotted reliably in code, so that rule is in the prompt only.

## Setup (Windows, Python 3.11 or newer)

From the `model-server` folder, in PowerShell. In Git Bash, write the paths with forward slashes (`.venv/Scripts/python`) and use `cp` instead of `copy`.

```
py -3 -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt -r requirements-dev.txt
```

Then make your settings file and add your OpenRouter key:

```
copy .env.example .env
```

Open `.env` and set `OPENROUTER_API_KEY=...`. `OPENROUTER_MODELS` comes filled in from `.env.example`. Leave the other values empty to use the defaults:

| Setting | Default |
| --- | --- |
| `SIGN_READER` | `openrouter` (or `gemini`, `groq`) |
| `OPENROUTER_MODELS` | none: required for OpenRouter, free (`:free`) models only |
| `GEMINI_API_KEY` | none: needed only with `SIGN_READER=gemini` |
| `GEMINI_MODEL` | `gemini-3.8-flash` |
| `GROQ_API_KEY` | none: required for Groq |
| `GROQ_MODELS` | `qwen/qwen3.8-27b` |
| `SIGN_MIN_INTERVAL_S` | `25` for Groq, `3` for the others: seconds between sign-reading calls |
| `SIGN_CACHE_DIR` | `data/cache/signs` at the repo root |
| `CLIP_MODEL` | `openai/clip-vit-base-patch32` |
| `PROVINCE_PROBE_FILE` | `data/models/province-probe.json` at the repo root |
| `PORT` | `8765` |

`.env` is ignored by git. Never commit it.

## Run

```
.venv\Scripts\python -m app
```

The first start downloads the CLIP weights (about 600 MB) and shows a progress bar; later starts use the cached copy. The server is ready when uvicorn prints `Application startup complete`. Check it with:

```
curl http://127.0.0.1:8765/health
```

## Test

```
.venv\Scripts\python -m pytest
```

The tests replace CLIP, Gemini and OpenRouter with fakes (OpenRouter through a mocked HTTP transport), so they need no key, no network, no download and no photos.
