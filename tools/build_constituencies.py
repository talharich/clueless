"""Builds rules that read election constituency codes on posters: "NA-125" is in Lahore.

Reads:
  the Wikipedia page "List of constituencies of Pakistan", saved as JSON from its API (see
  tools/README.md). It lists every National Assembly (NA) and provincial assembly (PP Punjab,
  PS Sindh, PK Khyber Pakhtunkhwa, PB Balochistan) constituency of the Election Commission of
  Pakistan's final delimitation of 30 November 2023 by code and name, such as "NA-125 Lahore-IX".
  The Commission's own Form-7 lists are scanned images, so they cannot be read by a script.
  data/places.json and data/towns.json   from build_data.py, to put each name in a district
  tools/constituency_overrides.csv       reviewed districts for names that cannot be matched

The district comes from the name: the numbering ("-IX") is dropped, and "-cum-" joins several
districts ("Upper Chitral-cum-Lower Chitral"). Names are placed with build_reference.Matcher. Nothing
is guessed: a name that matches no district gets no rule and is listed for review, and so does a
code the page lists under two different names.

Writes, under the output folder (the project root unless told otherwise):
  reference/constituencies.csv   code, name, districts, how each was matched
  rules/constituencies.rules     one rule per (code, district): the code on a sign boosts the
                                 district by STRENGTH

Constituency numbers changed with the 2023 delimitation, so a poster left from the 2018 election
can point to the wrong district. That is one reason the strength is moderate.

Run:  python build_constituencies.py --wikipedia PAGE.json [--fetched YYYY-MM-DD]
"""

from __future__ import annotations

import argparse
import datetime
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

from build_reference import Matcher, _csv_text, _place, load_overrides

ROOT = Path(__file__).resolve().parent.parent
STRENGTH = 0.6   # as a district's own name on a sign: a poster is usually up in its own constituency
SOURCE = ("Wikipedia, \"List of constituencies of Pakistan\", revision {revid}, downloaded {fetched}; "
          "it follows the Election Commission of Pakistan's final delimitation of 30 November 2023 (Form-7)")
PREFIXES = ("NA", "PP", "PS", "PK", "PB")

_LINK = re.compile(r"\[\[\s*((?:NA|PP|PS|PK|PB)-(\d+))\s+([^\]|]+?)\s*(?:\|[^\]]*)?\]\]")
_NUMBERING = re.compile(r"[-\s]+[IVXL]+$")


def read_wikitext(wikitext: str) -> tuple[list[tuple[str, str]], list[tuple[str, str, str]]]:
    """The (code, name) of every constituency link, in order, once each; and (code, first name,
    other name) for a code that appears again under another name (the first one is kept)."""
    seats: dict[str, str] = {}
    conflicts = []
    for m in _LINK.finditer(wikitext):
        code, name = m.group(1), m.group(3).strip()
        if code not in seats:
            seats[code] = name
        elif seats[code] != name:
            conflicts.append((code, seats[code], name))
    return list(seats.items()), conflicts


def name_parts(name: str) -> list[str]:
    """The district names in a constituency name: "Lahore-IX" -> ["Lahore"],
    "Upper Chitral-cum-Lower Chitral" -> ["Upper Chitral", "Lower Chitral"]."""
    return [_NUMBERING.sub("", part).strip() for part in re.split(r"-cum-", name) if part.strip()]


def pattern(code: str) -> str:
    """A case-ignoring regex for the code on a sign, with or without the dash or space: "NA-125",
    "NA 125", "NA125", but not "NA-1250", "NA-12" or "DNA-125". No backslashes, since the rule
    language drops them."""
    prefix, number = code.split("-")
    return f"(?<![a-z]){prefix.lower()}[ -]*{number}(?![0-9])"


@dataclass
class Summary:
    seats: int = 0
    rules: int = 0
    unplaced: list = field(default_factory=list)
    conflicts: list = field(default_factory=list)
    missing: dict = field(default_factory=dict)


def build(wikipedia_path: Path, data_dir: Path, overrides_path: Path, out_dir: Path, fetched: str) -> Summary:
    page = json.loads(Path(wikipedia_path).read_text(encoding="utf-8"))["parse"]
    places = json.loads((Path(data_dir) / "places.json").read_text(encoding="utf-8"))
    towns = json.loads((Path(data_dir) / "towns.json").read_text(encoding="utf-8"))
    matcher = Matcher(places, towns, load_overrides(overrides_path))
    source = SOURCE.format(revid=page["revid"], fetched=fetched)

    seats, conflicts = read_wikitext(page["wikitext"])
    s = Summary(seats=len(seats), conflicts=conflicts)
    rows, rules = [], []
    clashing = {code for code, _, _ in conflicts}
    for code, name in seats:
        if code in clashing:  # the page lists it under two names: no way to tell which is right
            rows.append([code, name, "", "listed under two names"])
            continue
        districts, hows = [], []
        for part in name_parts(name):
            found, how = matcher.match(part)
            if not found:
                districts = []
                break
            districts += [d for d in found if d not in districts]
            hows.append(how)
        if not districts:
            s.unplaced.append((code, name))
            rows.append([code, name, "", "no match"])
            continue
        rows.append([code, name, ";".join(districts), "; ".join(dict.fromkeys(hows))])
        for d in districts:
            rules.append(f'when sign matches pattern "{pattern(code)}" then boost city {_place(d)} by {STRENGTH}')

    numbers: dict[str, set[int]] = {p: set() for p in PREFIXES}
    for code, _ in seats:
        prefix, n = code.split("-")
        numbers[prefix].add(int(n))
    s.missing = {p: [n for n in range(1, max(ns) + 1) if n not in ns] if ns else [] for p, ns in numbers.items()}

    out_dir = Path(out_dir)
    (out_dir / "reference").mkdir(parents=True, exist_ok=True)
    (out_dir / "rules").mkdir(parents=True, exist_ok=True)
    (out_dir / "reference" / "constituencies.csv").write_text(_csv_text(
        [f"Election constituencies and their districts. Source: {source}.",
         "Generated by tools/build_constituencies.py; districts are place tree names, separated by ';'."],
        ["code", "name", "districts", "how"], rows), encoding="utf-8")
    header = [
        "# Generated by tools/build_constituencies.py from reference/constituencies.csv.",
        "# Do not edit by hand: change tools/constituency_overrides.csv and run it again.",
        f"# Source: {source}.",
        f"# An election constituency code on a poster (NA, PP, PS, PK, PB) boosts its district by {STRENGTH}.",
        "",
    ]
    (out_dir / "rules" / "constituencies.rules").write_text("\n".join(header + rules) + "\n", encoding="utf-8")
    s.rules = len(rules)
    return s


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Build rules for election constituency codes on posters.")
    parser.add_argument("--wikipedia", type=Path, required=True, help="the saved API JSON of the page")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--overrides", type=Path, default=Path(__file__).resolve().parent / "constituency_overrides.csv")
    parser.add_argument("--out-dir", type=Path, default=ROOT)
    parser.add_argument("--fetched", default=datetime.date.today().isoformat(), help="when the page was saved")
    args = parser.parse_args(argv)
    s = build(args.wikipedia, args.data_dir, args.overrides, args.out_dir, args.fetched)
    print(f"constituencies: {s.seats}; rules written: {s.rules}")
    for p, ns in s.missing.items():
        if ns:
            print(f"  {p}: numbers missing from the page: {', '.join(map(str, ns))}")
    for code, first, other in s.conflicts:
        print(f"  {code} appears as both {first!r} and {other!r}: no rule written")
    if s.unplaced:
        print("no district found (no rule written; add a reviewed row to the overrides file):")
        for code, name in s.unplaced:
            print(f"  {code} {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
