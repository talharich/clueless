"""Tests for build_place_rules.py, on a tiny hand-written place tree and town list.

Partitions:
  districts  one word | several words | alias | Urdu name | too short | stoplist | punctuation in name
  towns      unique | same name in two districts | same as a district | too short | Urdu name
  provinces  name boosts the province
  output     rule text parses as the rule language expects (quotes, no backslashes) | sorted, no repeats
"""

import pytest

import build_place_rules as bp

PLACES = [
    {"name": "Pakistan", "level": "COUNTRY", "parent": None, "lat": 30, "lon": 70, "aliases": []},
    {"name": "Punjab", "level": "PROVINCE", "parent": "Pakistan", "lat": 31, "lon": 72, "aliases": ["پنجاب"]},
    {"name": "Sindh", "level": "PROVINCE", "parent": "Pakistan", "lat": 26, "lon": 68, "aliases": []},
    {"name": "Lahore", "level": "CITY", "parent": "Punjab", "lat": 31.5, "lon": 74.3, "aliases": ["لاہور", "Lahore District"]},
    {"name": "Toba Tek Singh", "level": "CITY", "parent": "Punjab", "lat": 31, "lon": 72.5, "aliases": []},
    {"name": "Vihari", "level": "CITY", "parent": "Punjab", "lat": 30, "lon": 72.3, "aliases": ["Vehari"]},
    {"name": "Kashmore", "level": "CITY", "parent": "Sindh", "lat": 28.4, "lon": 69.6, "aliases": ["کشمور"]},
    {"name": "Tank", "level": "CITY", "parent": "Sindh", "lat": 32.2, "lon": 70.4, "aliases": []},
    {"name": "Kech", "level": "CITY", "parent": "Sindh", "lat": 26, "lon": 63, "aliases": []},
    {"name": "Hub", "level": "CITY", "parent": "Sindh", "lat": 25, "lon": 66.9, "aliases": []},
    {"name": "D.I. Khan", "level": "CITY", "parent": "Sindh", "lat": 31.8, "lon": 70.9, "aliases": []},
]
TOWNS = [
    {"name": "Muridke", "place": "town", "district": "Lahore", "lat": 31.8, "lon": 74.25, "aliases": ["مریدکے"]},
    {"name": "Kandhkot", "place": "town", "district": "Kashmore", "lat": 28.2, "lon": 69.2, "aliases": []},
    {"name": "Mirpur", "place": "town", "district": "Lahore", "lat": 31, "lon": 74, "aliases": []},
    {"name": "Mirpur", "place": "town", "district": "Kashmore", "lat": 28, "lon": 69, "aliases": []},
    {"name": "Lahore", "place": "city", "district": "Lahore", "lat": 31.55, "lon": 74.34, "aliases": []},
    {"name": "Kot", "place": "town", "district": "Lahore", "lat": 31.2, "lon": 74.1, "aliases": []},
]
STOP = {"tank"}


@pytest.fixture
def rules():
    return bp.place_rules(PLACES, TOWNS, STOP)


def pattern(words):
    return bp.word_pattern(words)


class TestDistricts:
    def test_one_word_name(self, rules):
        assert f'when sign matches pattern "{pattern("Kashmore")}" then boost city Kashmore by 0.6' in rules

    def test_several_words_allow_space_or_dash(self, rules):
        assert pattern("Toba Tek Singh") == "(?<![a-z])toba[ -]*tek[ -]*singh(?![a-z])"
        assert any('"(?<![a-z])toba[ -]*tek[ -]*singh(?![a-z])" then boost city "Toba Tek Singh"' in r for r in rules)

    def test_alias_points_to_the_district(self, rules):
        assert f'when sign matches pattern "{pattern("Vehari")}" then boost city Vihari by 0.6' in rules

    def test_urdu_name_is_a_plain_match(self, rules):
        assert 'when sign shows "لاہور" then boost city Lahore by 0.6' in rules
        assert 'when sign shows "کشمور" then boost city Kashmore by 0.6' in rules

    def test_short_names_stoplist_and_punctuation_are_left_out(self, rules):
        text = "\n".join(rules)
        assert "kech" in text            # four letters is enough
        assert "hub" not in text         # three is not
        assert "tank" not in text        # on the stoplist: "water tank"
        assert "khan" not in text        # "D.I. Khan" has punctuation, so no safe pattern

    def test_district_suffix_alias_is_left_out(self, rules):
        assert not any("lahore[ -]*district" in r for r in rules)


class TestTowns:
    def test_unique_town_points_to_its_district(self, rules):
        assert f'when sign matches pattern "{pattern("Kandhkot")}" then boost city Kashmore by 0.5' in rules
        assert 'when sign shows "مریدکے" then boost city Lahore by 0.5' in rules

    def test_town_in_two_districts_is_left_out(self, rules):
        assert not any("mirpur" in r for r in rules)

    def test_town_named_like_its_district_adds_nothing(self, rules):
        assert sum("(?<![a-z])lahore(?![a-z])" in r for r in rules) == 1

    def test_short_town_is_left_out(self, rules):
        assert not any("(?<![a-z])kot(?![a-z])" in r for r in rules)


class TestProvinces:
    def test_province_name_boosts_the_province(self, rules):
        assert f'when sign matches pattern "{pattern("Sindh")}" then boost province Sindh by 0.5' in rules
        assert 'when sign shows "پنجاب" then boost province Punjab by 0.5' in rules


class TestOutput:
    def test_no_backslashes_and_no_repeats(self, rules):
        assert all("\\" not in r for r in rules)
        assert len(rules) == len(set(rules))

    def test_stoplist_file(self, tmp_path):
        p = tmp_path / "stop.csv"
        p.write_text("# reviewed\nname,why\nTank,water tank\nKhyber,brands everywhere\n", encoding="utf-8")
        assert bp.load_stoplist(p) == {"tank", "khyber"}
