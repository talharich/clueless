"""Tests for build_constituencies.py, on small hand-written inputs.

Partitions:
  wikitext   link with and without a label | same code twice with the same name | with another name
             | other links ignored
  names      numbered (-IX, -I) | not numbered | two or three districts joined by -cum-
  pattern    NA-125, NA 125, NA125, inside a longer text, any case | NA-12, NA-1250, DNA-125 do not match
  build      one rule per (code, district) | unplaced name gets no rule and is listed | reviewed override
             | a code listed under two names gets no rule
             | csv and rules name the source and revision | missing numbers in a run are listed
"""

import json
import re

import pytest

import build_constituencies as bc

PLACES = [
    {"name": "Pakistan", "level": "COUNTRY", "parent": None, "aliases": []},
    {"name": "Punjab", "level": "PROVINCE", "parent": "Pakistan", "aliases": []},
    {"name": "Khyber Pakhtunkhwa", "level": "PROVINCE", "parent": "Pakistan", "aliases": []},
    {"name": "Lahore", "level": "CITY", "parent": "Punjab", "aliases": []},
    {"name": "Upper Chitral", "level": "CITY", "parent": "Khyber Pakhtunkhwa", "aliases": []},
    {"name": "Lower Chitral", "level": "CITY", "parent": "Khyber Pakhtunkhwa", "aliases": []},
    {"name": "Dera Ghazi Khan", "level": "CITY", "parent": "Punjab", "aliases": []},
]

WIKITEXT = """
{| class="wikitable"
| rowspan="2" |[[NA-1 Upper Chitral-cum-Lower Chitral]]
|-
|[[PK-1 Upper Chitral]]
|[[PK-2 Lower Chitral|PK-2 Lower Chitral]]
|[[NA-125 Lahore-IX]]
|[[PP-160 Lahore-XVI]]
|[[PP-160 Lahore-XVI]]
|[[PP-288 Dera Ghazi Khan-IV]]
|[[PP-290 Atlantis-I]]
|[[Lahore District]]
|}
"""


class TestReadWikitext:
    def test_codes_and_names_in_order_once_each(self):
        seats, conflicts = bc.read_wikitext(WIKITEXT)
        assert seats == [("NA-1", "Upper Chitral-cum-Lower Chitral"), ("PK-1", "Upper Chitral"),
                         ("PK-2", "Lower Chitral"), ("NA-125", "Lahore-IX"), ("PP-160", "Lahore-XVI"),
                         ("PP-288", "Dera Ghazi Khan-IV"), ("PP-290", "Atlantis-I")]
        assert conflicts == []

    def test_same_code_with_another_name_is_a_conflict(self):
        seats, conflicts = bc.read_wikitext("[[NA-5 Swat-I]] [[NA-5 Dir-I]]")
        assert seats == [("NA-5", "Swat-I")]
        assert conflicts == [("NA-5", "Swat-I", "Dir-I")]


class TestNameParts:
    @pytest.mark.parametrize("name, parts", [
        ("Lahore-IX", ["Lahore"]),
        ("Islamabad-I", ["Islamabad"]),
        ("Dera Ghazi Khan-IV", ["Dera Ghazi Khan"]),
        ("Kohlu", ["Kohlu"]),
        ("Upper Chitral-cum-Lower Chitral", ["Upper Chitral", "Lower Chitral"]),
        ("Ziarat-cum-Harnai-cum-Sibi", ["Ziarat", "Harnai", "Sibi"]),
        ("Karachi South-III", ["Karachi South"]),
    ])
    def test_parts(self, name, parts):
        assert bc.name_parts(name) == parts


class TestPattern:
    @pytest.mark.parametrize("text", ["NA-125", "NA 125", "NA125", "na-125", "Vote for NA-125 Lahore",
                                      "این اے NA-125"])
    def test_matches(self, text):
        assert re.search(bc.pattern("NA-125"), text, re.IGNORECASE)

    @pytest.mark.parametrize("text", ["NA-12", "NA-1250", "DNA-125", "NA-1 25", "PP-125"])
    def test_does_not_match(self, text):
        assert not re.search(bc.pattern("NA-125"), text, re.IGNORECASE)

    def test_no_backslashes_since_the_rule_language_drops_them(self):
        assert "\\" not in bc.pattern("PB-5")


def write_inputs(tmp_path, wikitext=WIKITEXT, overrides=""):
    data = tmp_path / "data"
    data.mkdir()
    (data / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
    (data / "towns.json").write_text("[]", encoding="utf-8")
    wiki = tmp_path / "wiki.json"
    wiki.write_text(json.dumps({"parse": {"title": "List of constituencies of Pakistan", "revid": 123,
                                          "wikitext": wikitext}}), encoding="utf-8")
    ov = tmp_path / "overrides.csv"
    ov.write_text("published_name,districts,why\n" + overrides, encoding="utf-8")
    return data, wiki, ov


class TestBuild:
    def test_rules_one_per_code_and_district(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path)
        s = bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        rules = (tmp_path / "rules" / "constituencies.rules").read_text(encoding="utf-8")
        lines = [l for l in rules.splitlines() if l.startswith("when ")]
        assert f'when sign matches pattern "{bc.pattern("NA-125")}" then boost city Lahore by {bc.STRENGTH}' in lines
        assert sum("na[ -]*1(?!" in l for l in lines) == 2   # NA-1 is in two districts
        assert any('then boost city "Dera Ghazi Khan" by' in l for l in lines)
        assert len(lines) == 7   # NA-1 x2, PK-1, PK-2, NA-125, PP-160, PP-288
        assert s.rules == 7

    def test_unplaced_name_gets_no_rule_and_is_listed(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path)
        s = bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        assert s.unplaced == [("PP-290", "Atlantis-I")]
        rules = (tmp_path / "rules" / "constituencies.rules").read_text(encoding="utf-8")
        assert "pp[ -]*290" not in rules

    def test_code_listed_under_two_names_gets_no_rule(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path, wikitext=WIKITEXT + "[[NA-125 Upper Chitral-I]]")
        s = bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        assert s.conflicts == [("NA-125", "Lahore-IX", "Upper Chitral-I")]
        rules = (tmp_path / "rules" / "constituencies.rules").read_text(encoding="utf-8")
        assert "na[ -]*125" not in rules
        table = (tmp_path / "reference" / "constituencies.csv").read_text(encoding="utf-8")
        assert "NA-125,Lahore-IX,,listed under two names" in table

    def test_reviewed_override_places_a_name(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path, overrides="Atlantis,Lahore,test override\n")
        s = bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        assert s.unplaced == []
        table = (tmp_path / "reference" / "constituencies.csv").read_text(encoding="utf-8")
        assert "PP-290,Atlantis-I,Lahore,reviewed: test override" in table

    def test_outputs_name_the_source_and_revision(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path)
        bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        for f in (tmp_path / "reference" / "constituencies.csv", tmp_path / "rules" / "constituencies.rules"):
            text = f.read_text(encoding="utf-8")
            assert "revision 123" in text and "2026-12-22" in text and "Election Commission" in text

    def test_missing_numbers_are_listed(self, tmp_path):
        data, wiki, ov = write_inputs(tmp_path)
        s = bc.build(wiki, data, ov, tmp_path, fetched="2026-12-22")
        assert s.missing["PP"] == list(range(1, 160)) + list(range(161, 288)) + [289]
        assert s.missing["NA"] == list(range(2, 125))
        assert s.missing["PK"] == []
