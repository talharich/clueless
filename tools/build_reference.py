"""Builds the reference tables and the rules made from them, from official pages saved locally.

Reads:
  PTCL's "National Dialing Codes" page   https://ptcl.com.pk/Info/National-Dialing-Codes
  Pakistan Post's post code page         https://www.pakpost.gov.pk/postcodes.php
  data/places.json and data/towns.json   from build_data.py, to put each name in a district
  tools/reference_overrides.csv          reviewed districts for names that cannot be matched

Writes, under the output folder (the project root unless told otherwise):
  reference/phone-codes.csv   every PTCL number plan area, its code and the districts it was matched to
  reference/post-codes.csv    every Pakistan Post office code and the district of its account office
  rules/reference.rules       one rule per (phone code, district) and one per district for post codes

Nothing is guessed: a name that matches no district, or more than one, gets no rule and is listed
at the end for review. Download the two pages yourself (see tools/README.md); this script never
goes online.

Run:  python build_reference.py --ptcl PTCL.html --pakpost PAKPOST.html [--fetched YYYY-MM-DD]
"""

from __future__ import annotations

import argparse
import csv
import datetime
import html
import io
import json
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path

PHONE_STRENGTH = 0.8   # same as the hand-written "042" rule it replaces
POST_STRENGTH = 0.6    # a post code is usually the shop's own, but sometimes a head office's
ELECTRICITY_STRENGTH = 0.6  # per district: a company's name on a pole, bill or office says "one of these"
PTCL_URL = "https://ptcl.com.pk/Info/National-Dialing-Codes"
PAKPOST_URL = "https://www.pakpost.gov.pk/postcodes.php"

ROOT = Path(__file__).resolve().parent.parent


def key(name: str) -> str:
    """Name used for comparing: no case, spaces or punctuation."""
    return re.sub(r"[\W_]+", "", name.casefold())


def words(name: str) -> list[str]:
    return [w for w in re.split(r"[\W_]+", name.casefold()) if w]


# ---------- matching names to districts ----------

class Matcher:
    """Puts a place name in a district, using reviewed overrides, districts, towns and areas, in that order."""

    def __init__(self, places: list[dict], towns: list[dict], overrides: dict[str, tuple[list[str], str]]):
        self.overrides = {key(k): v for k, v in overrides.items()}
        self.districts: dict[str, str] = {}
        for p in places:
            if p["level"] == "CITY":
                for n in [p["name"]] + p["aliases"]:
                    self.districts.setdefault(key(n), p["name"])
        self.district_words = sorted(
            {tuple(words(p["name"])): p["name"] for p in places if p["level"] == "CITY"}.items(),
            key=lambda kv: -len(kv[0]))
        self.towns = defaultdict(set)
        for t in towns:
            for n in [t["name"]] + t["aliases"]:
                self.towns[key(n)].add(t["district"])
        self.provinces = {key(n): p["name"] for p in places if p["level"] == "PROVINCE"
                          for n in [p["name"]] + p["aliases"]}
        self.areas = defaultdict(set)
        for p in places:
            if p["level"] == "AREA":
                for n in [p["name"]] + p["aliases"]:
                    self.areas[key(n)].add(p["parent"])

    def match(self, name: str) -> tuple[list[str], str]:
        """Returns ([districts], how). An empty list means no single district could be found."""
        k = key(name)
        if k in self.overrides:
            districts, why = self.overrides[k]
            return list(districts), f"reviewed: {why}"
        if k in self.districts:
            return [self.districts[k]], "district"
        ws = words(name)
        for dw, district in self.district_words:
            if any(ws[i:i + len(dw)] == list(dw) for i in range(len(ws) - len(dw) + 1)):
                return [district], "district in name"
        for table, how in ((self.towns, "town"), (self.areas, "area")):
            found = table.get(k, set())
            if len(found) == 1:
                return [next(iter(found))], how
            if len(found) > 1:
                return [], "no match"
        return [], "no match"


_QUALIFIER = re.compile(r"\s*(\(.*?\)|,?\s*\b(including|excluding|incl\.)(?!\w).*$)", re.I)
_AGENCY = re.compile(r"\s*\b(agy\.?|agency)\s*$", re.I)


def phone_name_parts(area: str) -> list[str]:
    """The district names inside a PTCL number plan area, e.g. "Islamabad/Rawalpindi" -> both."""
    parts = []
    for part in area.split("/"):
        part = _QUALIFIER.sub("", part).strip(" ,")
        part = _AGENCY.sub("", part).strip(" ,.")
        if part:
            parts.append(part)
    return parts


def match_phone_area(area: str, matcher: Matcher) -> tuple[list[str], str]:
    whole = matcher.match(area)
    if whole[1].startswith("reviewed"):
        return whole
    districts, hows = [], []
    for part in phone_name_parts(area):
        found, how = matcher.match(part)
        if not found:
            return [], f"no match: {part}"
        districts += [d for d in found if d not in districts]
        hows.append(how)
    if not districts:
        return [], "no match"
    return districts, "; ".join(dict.fromkeys(hows))


def match_account_office(office: str, matcher: Matcher) -> tuple[list[str], str]:
    whole = matcher.match(office)
    if whole[1].startswith("reviewed"):
        return whole
    return matcher.match(re.sub(r"(?i)\s*\bg\.?p\.?o\b\.?", "", office).strip(" ."))


# ---------- reading the official tables ----------

def _rows(table_html: str) -> list[list[str]]:
    return [[re.sub(r"\s+", " ", html.unescape(re.sub(r"<.*?>", "", c))).strip()
             for c in re.findall(r"<t[dh][^>]*>.*?</t[dh]>", r, re.S)]
            for r in re.findall(r"<tr[^>]*>.*?</tr>", table_html, re.S)]


def _tables(page: str) -> list[str]:
    page = re.sub(r"<script.*?</script>|<style.*?</style>", " ", page, flags=re.S | re.I)
    return re.findall(r"<table.*?</table>", page, re.S | re.I)


def read_ptcl(page: str) -> list[tuple[str, str]]:
    """(number plan area, code) for every row of PTCL's national dialing codes table."""
    out = []
    for t in _tables(page):
        for row in _rows(t):
            if len(row) >= 2 and re.fullmatch(r"\d{2,5}", row[1]):
                out.append((row[0], row[1]))
    return out


@dataclass
class PostRow:
    office: str
    code: str
    kind: str          # delivery, branch (attached branch offices of a delivery office) or non-delivery
    account_office: str
    province: str


def read_pakpost(page: str) -> list[PostRow]:
    """Every office code on Pakistan Post's page, with the account office it reports to."""
    out = []
    for t in _tables(page):
        kind = None
        for row in _rows(t):
            head = row[0].upper() if row else ""
            if head == "DELIVERY POST OFFICES":
                kind = "delivery"
                continue
            if head == "NON DELIVERY POST OFFICES":
                kind = "non-delivery"
                continue
            if kind is None or len(row) < 4 or not re.fullmatch(r"\d{5}", row[1]):
                continue
            out.append(PostRow(row[0], row[1], kind, row[2], row[3]))
            if kind == "delivery" and len(row) >= 5:
                for code in re.findall(r"\d{5}", row[4]):
                    out.append(PostRow(row[0], code, "branch", row[2], row[3]))
    return out


@dataclass
class Company:
    company: str
    sign_text: str
    territory: list
    source: str
    page: str


def read_electricity(path: Path) -> list[Company]:
    """The hand-transcribed electricity company territories: CSV company,sign_text,territory (; separated),source,page."""
    out = []
    with open(path, encoding="utf-8", newline="") as f:
        for n, row in enumerate(csv.reader(f), start=1):
            if not row or row[0].lstrip().startswith("#") or row[0] == "company":
                continue
            cells = [c.strip() for c in row] + [""] * (5 - len(row))
            if not all(cells[:5]):
                raise SystemExit(f"{Path(path).name} line {n}: needs company, sign_text, territory, source and page")
            out.append(Company(cells[0], cells[1], [t.strip() for t in cells[2].split(";") if t.strip()],
                               cells[3], cells[4]))
    return out


def match_territory(c: Company, matcher: Matcher) -> tuple[list[tuple[str, str]], str]:
    """([(level, place)], the first name that matched nothing). A name that is a whole province gives
    ("province", name); every other name gives ("city", district). Any unmatched name leaves the
    company with no places."""
    places: list[tuple[str, str]] = []
    for name in c.territory:
        cleaned = re.sub(r"(?i)\s*\bcircle\b", "", name).strip()
        if key(cleaned) in matcher.provinces:
            found = [("province", matcher.provinces[key(cleaned)])]
        else:
            found = [("city", d) for d in matcher.match(cleaned)[0]]
        if not found:
            return [], name
        places += [p for p in found if p not in places]
    return places, ""


# ---------- overrides ----------

def load_overrides(path: Path) -> dict[str, tuple[list[str], str]]:
    """Reviewed districts for published names: CSV published_name,districts (; separated),why."""
    path = Path(path)
    if not path.exists():
        return {}
    out = {}
    with open(path, encoding="utf-8", newline="") as f:
        for n, row in enumerate(csv.reader(f), start=1):
            if not row or row[0].lstrip().startswith("#") or row[:2] == ["published_name", "districts"]:
                continue
            if len(row) < 3 or not row[0].strip() or not row[1].strip():
                raise SystemExit(f"{path.name} line {n}: needs published_name, districts and why")
            out[row[0].strip()] = ([d.strip() for d in row[1].split(";") if d.strip()], row[2].strip())
    return out


# ---------- build ----------

@dataclass
class Summary:
    phone_rows: int
    post_rows: int
    phone_rules: int
    post_rules: int
    phone_unmatched: list = field(default_factory=list)
    post_unmatched: list = field(default_factory=list)
    electricity_rules: int = 0
    electricity_unmatched: list = field(default_factory=list)


def _csv_text(header_lines: list[str], columns: list[str], rows: list[list]) -> str:
    buf = io.StringIO()
    for line in header_lines:
        buf.write(f"# {line}\n")
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(columns)
    w.writerows(rows)
    return buf.getvalue()


def _place(name: str) -> str:
    """A place as the rule language writes it: bare if it is a plain word, else quoted."""
    return name if re.fullmatch(r"[A-Za-z_][A-Za-z0-9_-]*", name) else '"' + name + '"'


def build(ptcl_path: Path, pakpost_path: Path, data_dir: Path, overrides_path: Path, out_dir: Path,
          fetched: str, electricity_path: Path | None = None) -> Summary:
    places = json.loads((Path(data_dir) / "places.json").read_text(encoding="utf-8"))
    towns = json.loads((Path(data_dir) / "towns.json").read_text(encoding="utf-8"))
    overrides = load_overrides(overrides_path)
    known = {p["name"] for p in places if p["level"] == "CITY"}
    bad = sorted({d for ds, _ in overrides.values() for d in ds} - known)
    if bad:
        raise SystemExit(f"overrides name districts that are not in places.json: {', '.join(bad)}")
    matcher = Matcher(places, towns, overrides)

    phone = read_ptcl(Path(ptcl_path).read_text(encoding="utf-8", errors="replace"))
    post = read_pakpost(Path(pakpost_path).read_text(encoding="utf-8", errors="replace"))
    if not phone or not post:
        raise SystemExit("no table rows found: is the saved page the right one?")

    summary = Summary(len(phone), len(post), 0, 0)
    phone_rows, phone_rules = [], []
    for area, code in phone:
        districts, how = match_phone_area(area, matcher)
        phone_rows.append([code, area, ";".join(districts), how])
        if not districts:
            summary.phone_unmatched.append(area)
        for d in districts:
            phone_rules.append(f'when sign has code "0{code}" then boost city {_place(d)} by {PHONE_STRENGTH}')

    post_rows, codes_by_district = [], defaultdict(list)
    account_cache: dict[str, tuple[list[str], str]] = {}
    for r in post:
        if r.account_office not in account_cache:
            account_cache[r.account_office] = match_account_office(r.account_office, matcher)
        districts, how = account_cache[r.account_office]
        district = districts[0] if len(districts) == 1 else ""
        post_rows.append([r.code, r.office, r.kind, r.account_office, r.province, district, how])
        if district and r.kind != "non-delivery":  # non-delivery codes start with 0 and are not addresses
            if r.code not in codes_by_district[district]:
                codes_by_district[district].append(r.code)
        elif not district and r.account_office not in summary.post_unmatched:
            summary.post_unmatched.append(r.account_office)
    post_rules = [f'when sign matches pattern "(?<![0-9])({"|".join(sorted(codes))})(?![0-9])" '
                  f'then boost city {_place(d)} by {POST_STRENGTH}'
                  for d, codes in sorted(codes_by_district.items())]
    summary.phone_rules, summary.post_rules = len(phone_rules), len(post_rules)

    electricity_lines = []
    for c in read_electricity(electricity_path) if electricity_path is not None else []:
        places, missing = match_territory(c, matcher)
        if not places:
            summary.electricity_unmatched.append(f"{c.company}: {missing}")
            continue
        electricity_lines.append(f"# {c.company}: {c.source}, {c.page}")
        for level, place in places:
            electricity_lines.append(
                f'when sign shows "{c.sign_text}" then boost {level} {_place(place)} by {ELECTRICITY_STRENGTH}')
            summary.electricity_rules += 1

    ref = Path(out_dir) / "reference"
    ref.mkdir(parents=True, exist_ok=True)
    (ref / "phone-codes.csv").write_text(_csv_text(
        [f"Source: PTCL, National Dialing Codes, {PTCL_URL} (downloaded {fetched})",
         "Columns: code and area as PTCL publishes them; districts and how they were matched by build_reference.py.",
         "Empty districts: no single district matched, so no rule was made. See tools/reference_overrides.csv."],
        ["code", "ptcl_area", "districts", "how"], phone_rows), encoding="utf-8")
    (ref / "post-codes.csv").write_text(_csv_text(
        [f"Source: Pakistan Post, post code directory, {PAKPOST_URL} (downloaded {fetched})",
         "Columns: code, office, kind, account office and province as Pakistan Post publishes them",
         "(kind: delivery, branch = attached branch office codes, non-delivery); district of the account",
         "office and how it was matched by build_reference.py. Empty district: no rule was made.",
         "Non-delivery office codes are listed but make no rule: they start with 0 and are not postal addresses."],
        ["code", "office", "kind", "account_office", "province", "district", "how"], post_rows), encoding="utf-8")

    rules_dir = Path(out_dir) / "rules"
    rules_dir.mkdir(parents=True, exist_ok=True)
    (rules_dir / "reference.rules").write_text("\n".join([
        "# Generated by tools/build_reference.py from reference/phone-codes.csv and reference/post-codes.csv.",
        "# Do not edit by hand: change the tables or tools/reference_overrides.csv and run it again.",
        f"# Sources: PTCL {PTCL_URL} and Pakistan Post {PAKPOST_URL}, downloaded {fetched}.",
        "",
        f"# Landline area codes (PTCL): one rule per district a code serves, strength {PHONE_STRENGTH}.",
        *phone_rules,
        "",
        f"# Post codes (Pakistan Post): any code of an office whose account office is in the district,",
        f"# strength {POST_STRENGTH}. Digits on either side mean it is part of a longer number, not a post code.",
        *post_rules,
        "",
        *([f"# Electricity companies (NEPRA): one rule per district of the company's territory, or one for",
           f"# the province when it serves all of it; strength {ELECTRICITY_STRENGTH}. Transcribed in",
           "# reference/electricity-companies.csv."]
          + electricity_lines + [""] if electricity_lines else [])]), encoding="utf-8")
    return summary


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Build the reference tables and rules from saved official pages.")
    parser.add_argument("--ptcl", type=Path, required=True, help="saved PTCL National Dialing Codes page")
    parser.add_argument("--pakpost", type=Path, required=True, help="saved Pakistan Post postcodes page")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data", help="folder with places.json, towns.json")
    parser.add_argument("--overrides", type=Path, default=Path(__file__).resolve().parent / "reference_overrides.csv")
    parser.add_argument("--out-dir", type=Path, default=ROOT, help="where reference/ and rules/ are written")
    parser.add_argument("--electricity", type=Path, default=ROOT / "reference" / "electricity-companies.csv",
                        help="hand-transcribed electricity company territories")
    parser.add_argument("--fetched", default=datetime.date.today().isoformat(), help="the date the pages were saved")
    args = parser.parse_args(argv)
    s = build(args.ptcl, args.pakpost, args.data_dir, args.overrides, args.out_dir, args.fetched,
              args.electricity if args.electricity.exists() else None)
    print(f"phone codes: {s.phone_rows} areas, {s.phone_rules} rules, unmatched {len(s.phone_unmatched)}")
    for a in s.phone_unmatched:
        print(f"  no district for PTCL area: {a}")
    print(f"post codes:  {s.post_rows} codes, {s.post_rules} rules, unmatched account offices "
          f"{len(s.post_unmatched)}")
    for a in s.post_unmatched:
        print(f"  no district for account office: {a}")
    print(f"electricity: {s.electricity_rules} rules, companies left out {len(s.electricity_unmatched)}")
    for a in s.electricity_unmatched:
        print(f"  no district for territory of {a}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
