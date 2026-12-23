"""Builds rules that read place names on signs: a shop board that says "KASHMORE" or "Gharo
Properties" says where it is. Writes rules/place-names.rules from data/places.json and
data/towns.json (both from build_data.py).

- District names, in English (the name and its Latin aliases) and in Urdu (aliases in Arabic
  script), boost that district (CITY) by DISTRICT_STRENGTH.
- Town names (OSM place=city/town) of at least MIN_TOWN_LETTERS letters boost the town's district by
  TOWN_STRENGTH, but only when the name belongs to one district: "Mirpur" is a town in several.
- Province names boost the province by PROVINCE_STRENGTH.

English names are matched as whole words, case ignored, with a space or dash allowed between
words: "(?<![a-z])toba[ -]*tek[ -]*singh(?![a-z])". The rule language drops backslashes, so the
patterns are written without any. Names with other punctuation ("D.I. Khan") or shorter than
MIN_DISTRICT_LETTERS letters are left out, and so is every name on the reviewed stoplist
(tools/place_name_stoplist.csv): names that are also everyday words ("Tank") or are used by
businesses all over the country ("Khyber"). Urdu names are matched as written, also as whole words.

Run:  python build_place_rules.py [--data-dir DIR] [--out FILE] [--stoplist CSV]
"""

from __future__ import annotations

import argparse
import csv
import json
import re
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DISTRICT_STRENGTH = 0.6
TOWN_STRENGTH = 0.5
PROVINCE_STRENGTH = 0.5
MIN_DISTRICT_LETTERS = 4
MIN_TOWN_LETTERS = 5

_LATIN = re.compile(r"^[A-Za-z][A-Za-z '-]*[A-Za-z]$")
_ARABIC = re.compile(r"[\u0600-\u06FF]")
_SUFFIX = re.compile(r"(?i)\b(district|tehsil|division|agency|city)\b")


def key(name: str) -> str:
    return re.sub(r"[\W_]+", " ", name.casefold()).strip()


def word_pattern(name: str) -> str:
    """A whole-word pattern for an English name, with no backslashes."""
    words = [w for w in re.split(r"[ '-]+", name.lower()) if w]
    return "(?<![a-z])" + "[ -]*".join(words) + "(?![a-z])"


def _quote(place: str) -> str:
    return place if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_-]*", place) else '"' + place + '"'


def _latin_ok(name: str, min_letters: int, stop: set[str]) -> bool:
    return (bool(_LATIN.match(name)) and not _SUFFIX.search(name)
            and sum(c.isalpha() for c in name) >= min_letters and key(name) not in stop)


def _urdu_ok(name: str) -> bool:
    letters = [c for c in name if not c.isspace()]
    return bool(_ARABIC.search(name)) and len(letters) >= 3 and '"' not in name


def load_stoplist(path: Path) -> set[str]:
    """The reviewed stoplist: CSV name,why (# lines are comments). Returns the names, compared lower case."""
    path = Path(path)
    if not path.exists():
        return set()
    out = set()
    with open(path, encoding="utf-8", newline="") as f:
        for row in csv.reader(f):
            if row and not row[0].lstrip().startswith("#") and row[0].strip() and row[0] != "name":
                out.add(key(row[0]))
    return out


def place_rules(places: list[dict], towns: list[dict], stop: set[str]) -> list[str]:
    """Every place-name rule, as rule text lines (sorted, no repeats)."""
    rules: set[str] = set()
    district_keys = set()

    def add(name: str, level: str, place: str, strength: float, min_letters: int):
        if _urdu_ok(name):
            rules.add(f'when sign shows "{name.strip()}" then boost {level} {_quote(place)} by {strength}')
        elif _latin_ok(name, min_letters, stop):
            rules.add(f'when sign matches pattern "{word_pattern(name)}" then boost {level} {_quote(place)} '
                      f'by {strength}')

    for p in places:
        if p["level"] == "PROVINCE":
            for n in [p["name"]] + p["aliases"]:
                add(n, "province", p["name"], PROVINCE_STRENGTH, MIN_DISTRICT_LETTERS)
        elif p["level"] == "CITY":
            for n in [p["name"]] + p["aliases"]:
                district_keys.add(key(n))
                add(n, "city", p["name"], DISTRICT_STRENGTH, MIN_DISTRICT_LETTERS)

    districts_of = defaultdict(set)
    for t in towns:
        for n in [t["name"]] + t["aliases"]:
            districts_of[key(n)].add(t["district"])
    for t in towns:
        for n in [t["name"]] + t["aliases"]:
            k = key(n)
            if k in district_keys or len(districts_of[k]) != 1:
                continue  # already a district name, or a name several districts share
            add(n, "city", t["district"], TOWN_STRENGTH, MIN_TOWN_LETTERS)
    return sorted(rules)


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Build rules that read place names on signs.")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--out", type=Path, default=ROOT / "rules" / "place-names.rules")
    parser.add_argument("--stoplist", type=Path, default=Path(__file__).resolve().parent / "place_name_stoplist.csv")
    args = parser.parse_args(argv)
    places = json.loads((args.data_dir / "places.json").read_text(encoding="utf-8"))
    towns = json.loads((args.data_dir / "towns.json").read_text(encoding="utf-8"))
    rules = place_rules(places, towns, load_stoplist(args.stoplist))
    args.out.write_text("\n".join([
        "# Generated by tools/build_place_rules.py from data/places.json and data/towns.json.",
        "# Do not edit by hand: change tools/place_name_stoplist.csv and run it again.",
        f"# A district's name on a sign boosts it by {DISTRICT_STRENGTH}, a town's name boosts the town's",
        f"# district by {TOWN_STRENGTH}, a province's name boosts the province by {PROVINCE_STRENGTH}.",
        "# Place names (c) OpenStreetMap contributors, ODbL; district names from geoBoundaries.",
        "",
        *rules,
        ""]), encoding="utf-8")
    print(f"{len(rules)} rules written to {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
