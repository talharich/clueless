"""Imports photos people collected themselves from data/incoming/<code>/ into the photo set.

<code> is a random ID, or a development code such as "dev1"; never a person's name. The folder has
photos/ and one CSV with a header line. Only the file column is needed; the rest may be left out:
  file       the photo's name in photos/
  person     an ID for who took it, when one folder holds several people's photos; the uploader is
             <code>-<person>, or <code> without this column
  lat, lon   where it was taken; precision says how exactly: gps (or empty), area (rounded), district
  place      where it was taken in words, such as "Gulberg, Lahore"
  status     when there is this column, only rows starting with "ok" or with the sign-label mark below
             are imported

Where a photo was taken: the GPS stored in the photo, else lat and lon, else the place text, matched
against data/places.json and data/towns.json (PlaceNames). Nothing is guessed: a location that is
unknown, ambiguous or only a province rejects the photo, and a photo whose sources name different
districts is listed as "you decide". Only exact GPS coordinates are stored. For the other photos
ground-truth.csv holds province, district and precision (area or district), so they can never count in a
distance.

Splits: folders listed in data/incoming/development.txt go to train, all others to test. Rows marked
"label read from the photo's own sign" (development folders only) get the split "sign-label": scored
on their own, never in the main numbers, never trained on.

Every photo is copied without any metadata, turned upright, and must pass the ground-level photo check
(photo_check.py) and the privacy gate (the same score and limit as the Java ModelPrivacyGate). A photo
listed in reviewed_photos.csv passes the ground-level check, but never the privacy gate, on a person's
word. If a check cannot be done, nothing is imported. At most photo_split.MAX_PER_UPLOADER photos per
person, not counting sign-label photos. The
photos are never shown, and the originals in data/incoming/ are never changed. Photo ids come from the
file's content, so a file name such as "College_Road.jpg" cannot reach the system.

Run (the model server must be running):
    python import_photos.py CODE
    python import_photos.py --remove CODE [FILE ...]   takes someone's photos out again
Every row's outcome is written to data/photos/import-reports/<code>.csv.
"""

from __future__ import annotations

import argparse
import base64
import csv
import hashlib
import json
import math
import re
import sys
import urllib.request
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from pathlib import Path

from PIL import Image, ImageOps

import fetch_photos as fp
import photo_check
import photo_split as ps

ROOT = Path(__file__).resolve().parent.parent
DEVELOPMENT_FILE = "development.txt"
SOURCE = "incoming"
LICENCE = "private: used with the photographer's permission, not for sharing"
SIGN_LABEL_MARK = "label read from the photo's own sign"
PRIVATE_AT = 0.5            # ModelPrivacyGate.BLOCK_AT
ROUNDED_KM = 4.0            # how far a rounded location can be off: half the diagonal of 0.05 degrees
MAX_SIDE = 4096
PRECISIONS = ("gps", "area", "district")
REPORT_COLUMNS = ["file", "person", "decision", "reason", "province", "district", "precision", "unmatched", "id"]


class ImportProblem(Exception):
    """The folder cannot be imported (or removed) at all; nothing was changed."""


# ---------- place text ----------

@dataclass
class Match:
    """What a place text names. district is None when there is a problem (then says why). possible holds
    every district the text could mean, to compare with GPS: None if it says nothing about that."""
    district: str | None = None
    precision: str = ""
    unmatched: list[str] = field(default_factory=list)
    problem: str | None = None
    possible: set[str] | None = None


def _key(name: str) -> str:
    return re.sub(r"\s+", " ", name.strip()).casefold()


class PlaceNames:
    """Finds the one district a text such as "Gulberg, Lahore" names. Names and aliases must match
    exactly, case and spacing ignored. Immutable after construction."""

    def __init__(self, places: list[dict], towns: list[dict]):
        self.province_of = {p["name"]: p["parent"] for p in places if p["level"] == "CITY"}
        self.countries, self.provinces = set(), {}
        self.districts, self.inside = defaultdict(set), defaultdict(set)
        for p in places:
            for n in [p["name"], *p["aliases"]]:
                if p["level"] == "COUNTRY":
                    self.countries.add(_key(n))
                elif p["level"] == "PROVINCE":
                    self.provinces[_key(n)] = p["name"]
                elif p["level"] == "CITY":
                    self.districts[_key(n)].add(p["name"])
                elif p["level"] == "AREA":
                    self.inside[_key(n)].add(p["parent"])
        for t in towns:
            for n in [t["name"], *t["aliases"]]:
                self.inside[_key(n)].add(t["district"])

    def __call__(self, text: str) -> Match:
        """The district the comma-separated parts name together. A province or "Pakistan" only narrows;
        a name that is a province is never taken as a district. A single name that is a district is that
        district, even if a smaller place elsewhere shares it. An unknown part is reported, and is only
        allowed beside a part that names a district."""
        parts = [p.strip() for p in (text or "").split(",") if p.strip()]
        if not parts:
            return Match(problem="no place given")
        provinces, options, named, unmatched, finer = set(), [], [], [], False
        for part in parts:
            k = _key(part)
            if k in self.countries:
                continue
            if k in self.provinces:
                provinces.add(self.provinces[k])
            elif k in self.districts or k in self.inside:
                options.append(self.districts.get(k, set()) | self.inside.get(k, set()))
                if k in self.districts:
                    named.append(self.districts[k])
                else:
                    finer = True
            else:
                unmatched.append(part)
        if not options:
            return Match(unmatched=unmatched, problem="unknown place" if unmatched else "only a province",
                         possible={d for d, p in self.province_of.items() if p in provinces} if provinces else None)
        found = set.intersection(*options)
        if provinces:
            found = {d for d in found if self.province_of[d] in provinces} if len(provinces) == 1 else set()
        if not found:
            return Match(unmatched=unmatched, problem="the parts contradict each other", possible=set())
        for districts in named:
            if len(found & districts) == 1:
                found &= districts
        if len(found) > 1:
            return Match(unmatched=unmatched, possible=found,
                         problem="ambiguous: could be in " + " or ".join(sorted(found)))
        if unmatched and not named:
            return Match(unmatched=unmatched, possible=found,
                         problem="part of the place is unknown and no district named")
        return Match(next(iter(found)), "area" if finer or unmatched or len(options) > 1 else "district", unmatched)


# ---------- where a photo was taken ----------

def photo_gps(image: Path) -> tuple[float, float] | None:
    """The (lat, lon) stored in the photo, or None if there is none or it is unusable."""
    with Image.open(image) as img:
        gps = img.getexif().get_ifd(0x8825)
    try:
        lat, lon = (sum(float(x) / 60 ** i for i, x in enumerate(gps[tag])) for tag in (2, 4))
        lat, lon = lat * (-1 if gps[1] == "S" else 1), lon * (-1 if gps[3] == "W" else 1)
    except (KeyError, TypeError, ValueError, ZeroDivisionError):
        return None
    if not (abs(lat) <= 90 and abs(lon) <= 180) or (lat, lon) == (0.0, 0.0):
        return None   # also catches NaN; 0, 0 is what some phones write for "no fix"
    return lat, lon


@dataclass
class Location:
    """decision is "" when the location is settled, else "rejected" or "you decide" with the reason."""
    decision: str = ""
    reason: str = ""
    district: str = ""
    province: str = ""
    precision: str = ""
    lat: float | None = None
    lon: float | None = None
    unmatched: list[str] = field(default_factory=list)
    spot: str = ""


def _around(lat: float, lon: float, km: float):
    for i in range(8):
        a = math.pi * i / 4
        yield lat + km / 111.2 * math.cos(a), lon + km / (111.2 * math.cos(math.radians(lat))) * math.sin(a)


def locate(row: dict, gps: tuple[float, float] | None, locator, names: PlaceNames) -> Location:
    """Settles one photo's location from its GPS, its CSV coordinates and its place text."""
    text = (row.get("place") or "").strip()
    match = names(text) if text else Match()
    lat_text, lon_text = (row.get("lat") or "").strip(), (row.get("lon") or "").strip()
    typed = None
    precision = (row.get("precision") or "").strip().lower() or "gps"
    if lat_text or lon_text:
        try:
            typed = float(lat_text), float(lon_text)
        except ValueError:
            return Location("rejected", f"bad lat/lon: {lat_text!r}, {lon_text!r}")
        if precision not in PRECISIONS:
            return Location("rejected", f"unknown precision {precision!r}")
    said = {}   # what each source says: name -> district
    for name, point in (("the photo's GPS", gps), ("the CSV's lat/lon", typed)):
        if point:
            where = locator(*point)
            if where is None:
                return Location("rejected", f"{name} is outside every district")
            said[name] = where[1]
    if typed and not gps and precision == "area":
        near = {w[1] for w in (locator(*p) for p in _around(*typed, ROUNDED_KM)) if w} | {locator(*typed)[1]}
        if len(near) > 1:
            return Location("rejected", "the rounded location is too close to a district border: "
                            + " or ".join(sorted(near)))
    if match.district:
        said["the place text"] = match.district
    elif match.possible is not None and not set(said.values()) <= match.possible:
        return Location("you decide", f"the coordinates are in {', '.join(sorted(set(said.values())))}, which does not "
                        f"fit the place text {text!r}", unmatched=match.unmatched)
    if len(set(said.values())) > 1:
        return Location("you decide", "; ".join(f"{k} says {v}" for k, v in said.items()), unmatched=match.unmatched)
    if not said:
        return Location("rejected", f"{match.problem}: {text!r}" if text else "no location", unmatched=match.unmatched)
    district = next(iter(said.values()))
    out = Location(district=district, province=names.province_of[district], unmatched=match.unmatched)
    point = gps or typed
    if point:
        out.precision = "gps" if gps else precision
        out.spot = f"{point[0]:.2f},{point[1]:.2f}"
        if out.precision == "gps":
            out.lat, out.lon = round(point[0], 6), round(point[1], 6)
    else:
        out.precision, out.spot = match.precision, ",".join(_key(p) for p in text.split(","))
    return out


# ---------- the stored copy ----------

def store_copy(source: Path, target: Path) -> None:
    """Writes source to target as an upright JPEG with nothing but its pixels."""
    with Image.open(source) as img:
        clean = ImageOps.exif_transpose(img).convert("RGB")
    clean.thumbnail((MAX_SIDE, MAX_SIDE))
    bare = Image.new("RGB", clean.size)
    bare.paste(clean)
    target.parent.mkdir(parents=True, exist_ok=True)
    bare.save(target, "JPEG", quality=92)
    left = metadata_left(target)
    if left:
        target.unlink()
        raise ImportProblem(f"metadata left in a stored copy: {', '.join(left)}")


def metadata_left(jpeg: Path) -> list[str]:
    """The names of a JPEG's metadata segments (EXIF, GPS, XMP, comments, colour profiles all live in
    these); empty when only the plain JFIF header and image data are there."""
    data, out, i = Path(jpeg).read_bytes(), [], 2
    while i + 4 <= len(data) and data[i] == 0xFF and data[i + 1] != 0xDA:
        marker, size = data[i + 1], int.from_bytes(data[i + 2:i + 4], "big")
        if marker == 0xFE:
            out.append("COM")
        elif 0xE1 <= marker <= 0xEF:
            out.append(f"APP{marker - 0xE0}")
        i += 2 + size
    return out


# ---------- import ----------

@dataclass
class Report:
    split: str
    rows: list[dict]


def _development(incoming: Path) -> set[str]:
    f = incoming / DEVELOPMENT_FILE
    return {line.strip() for line in f.read_text(encoding="utf-8").splitlines()} - {""} if f.exists() else set()


def _read_rows(folder: Path) -> list[dict]:
    found = sorted(folder.glob("*.csv"))
    if len(found) != 1:
        raise ImportProblem(f"{folder} needs exactly one CSV, found {len(found)}")
    with open(found[0], encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f))
    if rows and "file" not in rows[0]:
        raise ImportProblem(f"{found[0].name} has no file column")
    return rows


def _split_for(code: str, incoming: Path, manifest: list[dict]) -> str:
    if not re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", code) or not re.search(r"\d", code):
        raise ImportProblem(f"{code!r}: the folder must be named with a random ID (small letters and digits, "
                            "at least one digit), never a person's name")
    split = "train" if code in _development(incoming) else "test"
    if split == "test" and code.startswith("dev"):
        raise ImportProblem(f"{code} looks like a development folder but is not in {incoming / DEVELOPMENT_FILE}")
    before = {r["split"] for r in manifest if r["id"].startswith(f"{SOURCE}-{code}-")}
    if (split == "test") != ("test" in before) and before:
        raise ImportProblem(f"{code} was already imported as {', '.join(sorted(before))}; it cannot change sides")
    return split


def import_folder(folder: Path, data_dir: Path, photos_dir: Path, ground_check, private_score,
                  allowed: dict[str, str]) -> Report:
    """Imports one folder (see the module comment) and returns every row's outcome.

    ground_check(path) gives the reason a stored copy is not a ground-level view of a place, or None;
    private_score(path) gives its private-home score, 0 to 1. allowed (id -> reason, see
    photo_check.reviewed) lists photos ground_check cannot reject; private_score still can. Raises ImportProblem, with nothing
    imported, if the folder is not usable or a check cannot be done."""
    folder, data_dir, photos_dir = Path(folder), Path(data_dir), Path(photos_dir)
    code = folder.name
    manifest = fp._read_csv(photos_dir / "photos.csv")
    truth = fp._read_csv(photos_dir / "ground-truth.csv")
    split = _split_for(code, folder.parent, manifest)
    rows = _read_rows(folder)
    places = json.loads((data_dir / "places.json").read_text(encoding="utf-8"))
    names = PlaceNames(places, json.loads((data_dir / "towns.json").read_text(encoding="utf-8")))
    locator = fp.Locator(data_dir, places)
    have = {r["id"] for r in manifest}
    out, new, written = [], [], []

    try:
        for row in rows:
            name = (row["file"] or "").strip()
            person = (row.get("person") or "").strip()
            entry = dict.fromkeys(REPORT_COLUMNS, "") | {"file": name, "person": person}
            out.append(entry)

            def decide(decision, reason=""):
                entry.update(decision=decision, reason=reason)

            status = (row.get("status") or "").strip().lower()
            marked = SIGN_LABEL_MARK in status
            if "status" in row and status.startswith("leave out"):
                decide("left out", status)
                continue
            if "status" in row and not status.startswith(("ok", SIGN_LABEL_MARK)):
                decide("not ok yet", status or "no status")
                continue
            if marked and split == "test":
                decide("rejected", "a label read from the photo's own sign cannot be a test photo")
                continue
            source = folder / "photos" / name
            if not name or Path(name).name != name or not source.is_file():
                decide("rejected", "no such photo in photos/")
                continue
            entry["id"] = f"{SOURCE}-{code}-{hashlib.sha256(source.read_bytes()).hexdigest()[:12]}"
            if entry["id"] in have:
                decide("already imported")
                continue
            try:
                gps = photo_gps(source)
            except OSError:
                decide("rejected", "cannot be read as an image (HEIC photos must be converted to JPEG first)")
                continue
            where = locate(row, gps, locator, names)
            entry.update(province=where.province, district=where.district, precision=where.precision,
                         unmatched="; ".join(where.unmatched))
            if where.decision:
                decide(where.decision, where.reason)
                continue
            rel = f"{SOURCE}/{entry['id']}.jpg"
            path = photos_dir / rel
            written.append(path)
            try:
                store_copy(source, path)
            except OSError:
                decide("rejected", "cannot be read as an image")
                continue
            reason, private = ground_check(path), private_score(path)
            by_hand = allowed.get(entry["id"]) if reason else None
            if (reason and not by_hand) or not private < PRIVATE_AT:
                path.unlink()
                decide("rejected", f"ground-level check: {reason}" if reason and not by_hand
                       else f"privacy gate: looks like a private home ({private:.2f})")
                continue
            have.add(entry["id"])
            author = f"{code}-{person}" if person else code
            notes = ["on the separate sign-label list"] if marked else []
            if by_hand:
                notes.append(f"reviewed by hand (ground-level check said {reason}): {by_hand}")
            decide("imported", "; ".join(notes))
            new.append((entry, {
                "id": entry["id"], "file": rel, "source": SOURCE, "licence": LICENCE, "author": author, "page_url": "",
                "captured": "", "split": ps.SIGN_LABEL if marked else split}, {
                "id": entry["id"], "lat": "" if where.lat is None else where.lat,
                "lon": "" if where.lon is None else where.lon, "province": where.province, "district": where.district,
                "point": f"{SOURCE}|{code}|{where.spot}", "sequence": "", "precision": where.precision}))
    except Exception as e:
        for path in written:
            path.unlink(missing_ok=True)
        if isinstance(e, ImportProblem):
            raise
        raise ImportProblem(f"nothing imported, a check could not be done: {e}") from e

    # sign-label photos are scored apart from the rest, so they take nobody's place under the cap
    count = Counter(ps.uploader_key(r["author"]) for r in manifest if r["split"] != ps.SIGN_LABEL)
    for entry, photo, where in sorted(new, key=lambda n: ps._stable("cap|" + n[0]["id"])):
        who = ps.uploader_key(photo["author"])
        if photo["split"] != ps.SIGN_LABEL and count[who] >= ps.MAX_PER_UPLOADER:
            entry.update(decision="over the cap", reason=f"{ps.MAX_PER_UPLOADER} photos of this person are already in")
            (photos_dir / photo["file"]).unlink()
            continue
        count[who] += photo["split"] != ps.SIGN_LABEL
        manifest.append(photo)
        truth.append(where)
    listed = {(r["file"] or "").strip() for r in rows}
    for extra in sorted(p.name for p in (folder / "photos").glob("*") if p.is_file() and p.name not in listed):
        out.append(dict.fromkeys(REPORT_COLUMNS, "") | {"file": extra, "decision": "rejected",
                                                        "reason": "not in the CSV"})
    photos_dir.mkdir(parents=True, exist_ok=True)
    fp._write_csv(photos_dir / "photos.csv", fp.MANIFEST_COLUMNS, manifest)
    fp._write_csv(photos_dir / "ground-truth.csv", fp.TRUTH_COLUMNS, truth)
    reports = photos_dir / "import-reports"
    reports.mkdir(exist_ok=True)
    fp._write_csv(reports / f"{code}.csv", REPORT_COLUMNS, out)
    return Report(split, out)


def remove(code: str, files: list[str], data_dir: Path, photos_dir: Path) -> int:
    """Takes a folder's photos (or only the named files, as called in its CSV) out of the photo set:
    their rows, their stored copies, and everything cached from them. Returns how many. Raises
    ImportProblem, changing nothing, if the code or a file has no imported photo."""
    data_dir, photos_dir = Path(data_dir), Path(photos_dir)
    manifest = fp._read_csv(photos_dir / "photos.csv")
    gone = {r["id"]: r for r in manifest if r["id"].startswith(f"{SOURCE}-{code}-")}
    if files:
        ids = {r["file"]: r["id"] for r in fp._read_csv(photos_dir / "import-reports" / f"{code}.csv")}
        unknown = [f for f in files if ids.get(f) not in gone]
        if unknown:
            raise ImportProblem(f"no imported photo of {code} is called {', '.join(unknown)}")
        gone = {ids[f]: gone[ids[f]] for f in files}
    if not gone:
        raise ImportProblem(f"no imported photos of {code}")
    for r in gone.values():
        path = photos_dir / r["file"]
        if path.is_file():
            sha = hashlib.sha256(path.read_bytes()).hexdigest()
            for cached in (data_dir / "cache").rglob(f"{sha}.json"):
                cached.unlink()
            path.unlink()
    fp._write_csv(photos_dir / "photos.csv", fp.MANIFEST_COLUMNS, [r for r in manifest if r["id"] not in gone])
    fp._write_csv(photos_dir / "ground-truth.csv", fp.TRUTH_COLUMNS,
                  [t for t in fp._read_csv(photos_dir / "ground-truth.csv") if t["id"] not in gone])
    return len(gone)


# ---------- command line ----------

def model_server_private_score(url: str):
    """private_score for import_folder, from the model server's /private-house."""
    def score(image: Path) -> float:
        body = json.dumps({"image": base64.b64encode(Path(image).read_bytes()).decode("ascii")}).encode("utf-8")
        req = urllib.request.Request(url.rstrip("/") + "/private-house", data=body,
                                     headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=60) as resp:
            return float(json.load(resp)["private_house_score"])
    return score


def print_report(code: str, report: Report) -> None:
    rows = report.rows
    print(f"{code}: {len(rows)} rows, split {report.split}")
    for decision, n in Counter(r["decision"] for r in rows).most_common():
        print(f"  {decision}: {n}")
    inside = [r for r in rows if r["decision"] in ("imported", "already imported")]
    if inside and all(r["province"] for r in inside):
        for title, column in (("per province", "province"), ("per person", "person"), ("per precision", "precision")):
            print(f"{title}: " + ", ".join(f"{k or code} {n}" for k, n in sorted(Counter(r[column] for r in inside).items())))
    for title, wanted in (("not imported", lambda r: r not in inside),
                          ("place text not in the place tree", lambda r: r["unmatched"])):
        print(f"{title}:")
        for r in filter(wanted, rows):
            print(f"  {r['file']}: " + (f"{r['decision']}: {r['reason']}" if title == "not imported"
                                        else f"{r['unmatched']} ({r['decision']}, {r['district'] or 'no district'})"))


def main(argv=None) -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Import photos from data/incoming/<code>/, or remove them again.")
    parser.add_argument("code")
    parser.add_argument("files", nargs="*", help="with --remove: only these photos, as named in the folder's CSV")
    parser.add_argument("--remove", action="store_true")
    parser.add_argument("--data-dir", type=Path, default=ROOT / "data")
    parser.add_argument("--model-server", default=photo_check.DEFAULT_SERVER)
    args = parser.parse_args(argv)
    photos_dir = args.data_dir / "photos"
    folder = args.data_dir / "incoming" / args.code
    try:
        if args.remove:
            n = remove(args.code, args.files, args.data_dir, photos_dir)
            print(f"removed {n} photos of {args.code}. Still to do by hand: delete the originals in {folder}, and "
                  "retrain the province classifier if they were development photos")
            return 0
        if args.files:
            parser.error("file names are only for --remove")
        if not folder.is_dir():
            raise ImportProblem(f"{folder} not found")
        scorer = photo_check.ModelServerScorer(args.model_server)
        report = import_folder(folder, args.data_dir, photos_dir, lambda path: photo_check.check({}, path, scorer),
                               model_server_private_score(args.model_server), photo_check.reviewed())
    except ImportProblem as e:
        print(e, file=sys.stderr)
        return 1
    print_report(args.code, report)
    for p in ps.problems(fp._read_csv(photos_dir / "photos.csv"), fp._read_csv(photos_dir / "ground-truth.csv")):
        print("in two splits (this must be fixed): " + p)
    return 0


if __name__ == "__main__":
    sys.exit(main())
