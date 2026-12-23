"""Scores GeoCLIP and StreetCLIP on the non-test photos, by the method and pass mark fixed in README.md
before any photo was scored. Two steps, so the slow one runs once:

    data/models/geoclip-env/Scripts/python spikes/geoclip/evaluate.py features geoclip      (minutes)
    data/models/geoclip-env/Scripts/python spikes/geoclip/evaluate.py features streetclip   (minutes)
    data/models/geoclip-env/Scripts/python spikes/geoclip/evaluate.py score

The models are read from data/models/hf/, the features are kept in data/geoclip/, and score also writes
its answers to data/geoclip/answers.csv. Only photos whose split is "train" are ever opened."""

import csv
import math
import sys
from collections import Counter
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
sys.path.append(str(ROOT / "tools"))
import photo_split  # noqa: E402
import scoring  # noqa: E402

DATA = ROOT / "data" / "geoclip"
MODELS = ROOT / "data" / "models" / "hf"
CLIP, STREETCLIP = MODELS / "clip-vit-large-patch14", MODELS / "StreetCLIP"
# StreetCLIP's place names and the provinces they stand for
PLACES = {"Azad Kashmir": "Azad Kashmir", "Balochistan": "Balochistan", "Gilgit-Baltistan": "Gilgit-Baltistan",
          "Islamabad": "Islamabad Capital Territory", "Khyber Pakhtunkhwa": "Khyber Pakhtunkhwa", "Punjab": "Punjab",
          "Sindh": "Sindh"}
PROMPT = "A street view photo in {place}, Pakistan."
PROVINCE_MARK, TOP5_MARK = 0.40, 0.10
GROUPS = {"all": None, "Mapillary": "mapillary", "Wikimedia": "wikimedia", "dev1": "incoming"}


def top_districts(probs, district_names, k):
    """The first k different districts when the candidates are ranked by probs, highest first."""
    out = []
    for i in np.argsort(-np.asarray(probs), kind="stable"):
        if district_names[i] not in out:
            out.append(district_names[i])
            if len(out) == k:
                break
    return out


def most_common(names, k):
    """The k most frequent names, ties by name."""
    return [n for n, _ in sorted(Counter(names).items(), key=lambda kv: (-kv[1], kv[0]))[:k]]


def surest_quarter(confidences):
    """The positions of the 25% highest confidences (rounded down), in order."""
    c = np.asarray(confidences)
    return sorted(int(i) for i in np.argsort(-c, kind="stable")[:len(c) // 4])


def km(lat1, lon1, lat2, lon2):
    """Great-circle distance."""
    a, b = math.radians(lat1), math.radians(lat2)
    h = math.sin((b - a) / 2) ** 2 + math.cos(a) * math.cos(b) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    return 12742 * math.asin(math.sqrt(h))


def passes(province_average, top5_right, baseline_right, total):
    """GeoCLIP's pass mark: both halves, each inclusive. Counts are compared, so 10 points is exact."""
    return province_average >= PROVINCE_MARK and top5_right - baseline_right >= TOP5_MARK * total - 1e-9


def rows(path):
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def photos():
    """The non-test photos with their true place, in photos.csv order."""
    truth = {t["id"]: t for t in rows(ROOT / "data" / "photos" / "ground-truth.csv")}
    return [{**truth[p["id"]], **p} for p in rows(ROOT / "data" / "photos" / "photos.csv") if p["split"] == "train"]


def features(which):
    """Writes data/geoclip/<which>.npz: one feature vector per photo, and the model's side to compare with."""
    import torch
    from PIL import Image
    from transformers import CLIPModel, CLIPProcessor

    torch.set_grad_enabled(False)
    todo = photos()
    if which == "geoclip":
        # GeoCLIP loads the CLIP it was trained on by name; give it our copy of the same files
        load = CLIPModel.from_pretrained
        CLIPModel.from_pretrained = lambda name, *a, **k: load(CLIP)
        import geoclip.model.image_encoder as ie
        ie.AutoProcessor = type("Local", (), {"from_pretrained": staticmethod(lambda name: CLIPProcessor.from_pretrained(CLIP))})
        from geoclip import GeoCLIP

        model = GeoCLIP().eval()

        def encode(image):
            return model.image_encoder(model.image_encoder.preprocess_image(image))
        points = torch.tensor([[float(c["lat"]), float(c["lon"])] for c in rows(DATA / "candidates.csv")])
        other = torch.cat([model.location_encoder(b) for b in points.split(4096)])
        scale = model.logit_scale.exp().item()
    else:
        model, processor = CLIPModel.from_pretrained(STREETCLIP).eval(), CLIPProcessor.from_pretrained(STREETCLIP)

        def encode(image):
            pixels = processor(images=image, return_tensors="pt")["pixel_values"]
            return model.visual_projection(model.vision_model(pixel_values=pixels).pooler_output)
        text = processor(text=[PROMPT.format(place=p) for p in PLACES], return_tensors="pt", padding=True)
        other = model.text_projection(model.text_model(**text).pooler_output)
        scale = model.logit_scale.exp().item()
    out = []
    for i, p in enumerate(todo):
        with Image.open(ROOT / "data" / "photos" / p["file"]) as image:
            out.append(encode(image.convert("RGB"))[0])
        if i % 50 == 49:
            print(f"{i + 1} of {len(todo)}", flush=True)
    unit = torch.nn.functional.normalize
    np.savez(DATA / f"{which}.npz", ids=[p["id"] for p in todo], images=unit(torch.stack(out), dim=-1).numpy(),
             others=unit(other, dim=-1).numpy(), scale=scale)


def probabilities(which, todo):
    """One row per photo, one column per candidate or place: the softmax of the model's scaled similarity."""
    f = np.load(DATA / f"{which}.npz")
    if list(f["ids"]) != [p["id"] for p in todo]:
        raise SystemExit(f"{which}.npz is for other photos: run 'features {which}' again")
    z = float(f["scale"]) * f["images"].astype(np.float64) @ f["others"].astype(np.float64).T
    p = np.exp(z - z.max(1, keepdims=True))
    return p / p.sum(1, keepdims=True)


def tell(name, todo, right, baseline, what):
    """Prints one accuracy next to its baseline and returns its Score."""
    s = scoring.score([scoring.Item(p["province"], photo_split.uploader_key(p["author"]) or p["id"], bool(r), bool(b))
                       for p, r, b in zip(todo, right, baseline)])
    print("\n".join(scoring.lines(name, s)).replace("always guessing the most common province", what))
    return s


def score():
    todo, places = photos(), rows(DATA / "candidates.csv")
    names = [c["district"] for c in places]
    geo, street = probabilities("geoclip", todo), probabilities("streetclip", todo)
    for p, g, s in zip(todo, geo, street):
        best = places[int(g.argmax())]
        p["geo_province"], p["geo_sure"] = best["province"], float(g.max())
        p["geo_districts"] = top_districts(g, names, 5)
        p["exact"] = p["precision"] in ("", "gps")
        p["geo_km"] = km(float(p["lat"]), float(p["lon"]), float(best["lat"]), float(best["lon"])) if p["exact"] else None
        p["street_province"], p["street_sure"] = list(PLACES.values())[int(s.argmax())], float(s.max())
    for group, source in GROUPS.items():
        mine = [p for p in todo if source in (None, p["source"])]
        common = most_common([p["province"] for p in mine], 1)[0]
        five = most_common([p["district"] for p in mine], 5)
        in_common = [p["province"] == common for p in mine]
        print(f"\n== {group}: {len(mine)} photos ==")
        a = tell("GeoCLIP province", mine, [p["geo_province"] == p["province"] for p in mine], in_common, f"always {common}")
        tell("GeoCLIP district top-1", mine, [p["geo_districts"][0] == p["district"] for p in mine],
             [p["district"] == five[0] for p in mine], f"always {five[0]}")
        b = tell("GeoCLIP district top-5", mine, [p["district"] in p["geo_districts"] for p in mine],
                 [p["district"] in five for p in mine], "always " + ", ".join(five))
        exact = [p for p in mine if p["exact"]]
        centre = [np.mean([float(c[k]) for c in places if c["district"] == five[0]]) for k in ("lat", "lon")]
        base = [km(float(p["lat"]), float(p["lon"]), *centre) for p in exact]
        print(f"GeoCLIP median distance: {np.median([p['geo_km'] for p in exact]):.0f} km over {len(exact)} gps photos; "
              f"always the centre of {five[0]}: {np.median(base):.0f} km")
        c = tell("StreetCLIP province", mine, [p["street_province"] == p["province"] for p in mine], in_common, f"always {common}")
        for model in ("geo", "street"):
            top = [mine[i] for i in surest_quarter([p[f"{model}_sure"] for p in mine])]
            if top:
                tell(f"{'GeoCLIP' if model == 'geo' else 'StreetCLIP'} province, surest quarter "
                     f"(at least {min(p[f'{model}_sure'] for p in top):.3f} sure)", top,
                     [p[f"{model}_province"] == p["province"] for p in top], [p["province"] == common for p in top], f"always {common}")
        if source is None:
            print(f"\nPASS MARK GeoCLIP: {'PASSED' if passes(a.province_average, b.right, b.baseline_right, b.total) else 'NOT PASSED'}"
                  f" (province average {a.province_average:.1%}, needs 40%; district top-5 {b.right} against {b.baseline_right} "
                  f"of {b.total}, {(b.right - b.baseline_right) / b.total:+.1%}, needs +10 points)")
            print(f"PASS MARK StreetCLIP: {'PASSED' if c.province_average >= PROVINCE_MARK else 'NOT PASSED'}"
                  f" (province average {c.province_average:.1%}, needs 40%)")
            for model in ("geo", "street"):
                print(f"{model} province, right / total: " + ", ".join(
                    f"{q} {sum(p[f'{model}_province'] == q for p in mine if p['province'] == q)}/{sum(p['province'] == q for p in mine)}"
                    for q in sorted(PLACES.values())))
    with open(DATA / "answers.csv", "w", encoding="utf-8", newline="") as f:
        keys = ["id", "source", "province", "district", "geo_province", "geo_sure", "geo_districts", "geo_km", "street_province", "street_sure"]
        w = csv.DictWriter(f, keys, extrasaction="ignore")
        w.writeheader()
        w.writerows({**p, "geo_districts": "|".join(p["geo_districts"])} for p in todo)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    if sys.argv[1:2] == ["features"] and sys.argv[2:] in (["geoclip"], ["streetclip"]):
        features(sys.argv[2])
    elif sys.argv[1:] == ["score"]:
        score()
    else:
        raise SystemExit(__doc__)
