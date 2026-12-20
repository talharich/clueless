# Model server

A small Python server that runs the vision models. The Java system calls it over HTTP. All decisions stay in Java; this server only answers "what is in this image?".

## Endpoints

All requests and replies are JSON. Images are sent base64-encoded in the `image` field, at most 10 MB after decoding (bigger gives `413`, invalid base64 or a file that isn't an image gives `400`). Images are decoded in memory only: they are never written to disk, and neither the image bytes nor full sign text are logged at info level.

| Endpoint | Request | Reply | Used by |
| --- | --- | --- | --- |
| `GET /health` | none | `{"status": "ok", "models": {"clip": true, "gemini": true}}` | startup check |
| `POST /private-house` | `{"image"}` | `{"private_house_score": 0.12}` | `ModelPrivacyGate` |
| `POST /read-signs` | `{"image"}` | `{"signs": [{"text_original", "text_latin", "script"}], "phone_codes": [], "landmarks": [], "plate_cities": []}` | `TextAgent` |
| `POST /looks-like` | `{"image", "labels": [...]}` | `[{"label", "score"}]`, softmax over the labels sent | `LooksLikeAgent` |

- `/private-house` is zero-shot CLIP with a fixed set of prompts (private home inside or outside, against public street, shop, market, road, monument). The score is the total share of the private-home prompts.
- `/looks-like` is zero-shot CLIP: no training, it just scores each label against the image.
- `/read-signs` asks Gemini for strict JSON. On a bad reply it retries once, then answers `502`. If Google refuses the call (for example `403` because the project needs billing, or `429` for quota), it answers `502` straight away with Google's reason in `detail`. Without a `GEMINI_API_KEY` it answers `503`.

### Privacy rules for `/read-signs`

These are asked for in the prompt and enforced again in code on every reply:

- Nothing about people. The reply has no field for people or faces, and any extra field the model adds is dropped.
- Number plates: only the city or region is kept. Plate numbers are stripped from `plate_cities`, and a sign that is only a plate number is dropped.
- Phone numbers: runs of 7 or more digits are cut out of sign text, and `phone_codes` keeps only area codes like `042`.
- Names of private people can't be spotted reliably in code, so that rule is in the prompt only.

## Setup (Windows, Python 3.11 or newer)

From the `model-server` folder, in PowerShell. In Git Bash, write the paths with forward slashes (`.venv/Scripts/python`) and use `cp` instead of `copy`.

```
py -3 -m venv .venv
.venv\Scripts\python -m pip install -r requirements.txt -r requirements-dev.txt
```

Then make your settings file and add your Gemini key:

```
copy .env.example .env
```

Open `.env` and set `GEMINI_API_KEY=...`. Leave the other values empty to use the defaults:

| Setting | Default |
| --- | --- |
| `GEMINI_MODEL` | `gemini-3.8-flash` |
| `CLIP_MODEL` | `openai/clip-vit-base-patch32` |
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

The tests replace CLIP and Gemini with fakes, so they need no key, no download and no photos.
