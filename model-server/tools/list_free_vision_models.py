"""Lists OpenRouter's free models that accept images, to choose OPENROUTER_MODELS from.

Run from model-server/:  .venv/Scripts/python tools/list_free_vision_models.py

Calls GET https://openrouter.ai/api/v1/models (public, needs no key) and prints every model whose
id ends in ":free" and whose input modalities include "image". Only the standard library is used,
so it also runs without the virtual environment.
"""

import json
import sys
import urllib.request

MODELS_URL = "https://openrouter.ai/api/v1/models"


def free_vision_models(catalogue: dict) -> list[dict]:
    """Picks the free, image-reading models out of the /models reply, sorted by id.

    Needs the parsed JSON of GET /models (a dict with a "data" list). Returns a new list of the
    matching model entries; entries without an architecture block are skipped, never raised on.
    """
    found = []
    for m in catalogue.get("data", []):
        modalities = (m.get("architecture") or {}).get("input_modalities") or []
        if m.get("id", "").endswith(":free") and "image" in modalities:
            found.append(m)
    return sorted(found, key=lambda m: m["id"])


def main() -> int:
    with urllib.request.urlopen(MODELS_URL, timeout=30) as resp:
        catalogue = json.load(resp)
    models = free_vision_models(catalogue)
    print(f"{len(models)} free models that take images:\n")
    for m in models:
        context = m.get("context_length") or "?"
        print(f"{m['id']}\n    {m.get('name', '')}  (context {context} tokens)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
