"""Tests for build_reference.py, on tiny hand-written HTML tables and place files.

Partitions:
  matching     override | district name | district alias | district word inside a longer name |
               town | area | ambiguous town | nothing
  phone names  one district | two districts split by "/" | qualifiers (including/excluding/brackets)
  post codes   delivery office | non-delivery office | attached branch codes | unmatched account office
  rules        phone rule per district | post rule per district | unmatched rows give no rule |
               output parses as rule text (quoted, no backslashes)
"""

import json

import pytest

import build_reference as br

PLACES = [
    {"name": "Pakistan", "level": "COUNTRY", "parent": None, "lat": 30, "lon": 70, "aliases": []},
    {"name": "Punjab", "level": "PROVINCE", "parent": "Pakistan", "lat": 31, "lon": 72, "aliases": []},
    {"name": "Lahore", "level": "CITY", "parent": "Punjab", "lat": 31.5, "lon": 74.3, "aliases": ["لاہور"]},
    {"name": "Rawalpindi", "level": "CITY", "parent": "Punjab", "lat": 33.6, "lon": 73.0, "aliases": []},
    {"name": "Islamabad", "level": "CITY", "parent": "Punjab", "lat": 33.7, "lon": 73.1,
     "aliases": ["Islamabad Capital Territory"]},
    {"name": "Karachi", "level": "CITY", "parent": "Punjab", "lat": 24.9, "lon": 67.0, "aliases": []},
    {"name": "Lower Dir", "level": "CITY", "parent": "Punjab", "lat": 34.8, "lon": 71.8, "aliases": []},
    {"name": "Korangi", "level": "AREA", "parent": "Karachi", "lat": 24.8, "lon": 67.1, "aliases": []},
    {"name": "Saddar, Karachi", "level": "AREA", "parent": "Karachi", "lat": 24.85, "lon": 67.0,
     "aliases": ["Saddar"]},
    {"name": "Saddar, Rawalpindi", "level": "AREA", "parent": "Rawalpindi", "lat": 33.6, "lon": 73.05,
     "aliases": ["Saddar"]},
]
TOWNS = [
    {"name": "Gujar Khan", "place": "town", "district": "Rawalpindi", "lat": 33.25, "lon": 73.3, "aliases": []},
    {"name": "Muridke", "place": "town", "district": "Lahore", "lat": 31.8, "lon": 74.25, "aliases": []},
    {"name": "Twin Town", "place": "town", "district": "Lahore", "lat": 31.6, "lon": 74.2, "aliases": []},
    {"name": "Twin Town", "place": "town", "district": "Karachi", "lat": 24.9, "lon": 67.2, "aliases": []},
]


@pytest.fixture
def matcher():
    return br.Matcher(PLACES, TOWNS, {"LAHROE": (["Lahore"], "typo")})


class TestMatcher:
    def test_override_comes_first(self, matcher):
        assert matcher.match("LAHROE") == (["Lahore"], "reviewed: typo")

    def test_district_name_and_alias(self, matcher):
        assert matcher.match("lahore") == (["Lahore"], "district")
        assert matcher.match("Islamabad Capital Territory") == (["Islamabad"], "district")

    def test_district_word_inside_a_longer_name(self, matcher):
        assert matcher.match("KARACHI SADDAR") == (["Karachi"], "district in name")

    def test_town(self, matcher):
        assert matcher.match("Gujar Khan") == (["Rawalpindi"], "town")

    def test_area_with_one_district(self, matcher):
        assert matcher.match("Korangi") == (["Karachi"], "area")

    def test_area_or_town_in_two_districts_is_not_guessed(self, matcher):
        assert matcher.match("Saddar") == ([], "no match")
        assert matcher.match("Twin Town") == ([], "no match")

    def test_nothing(self, matcher):
        assert matcher.match("Atlantis") == ([], "no match")


class TestPhoneNames:
    def test_parts_and_qualifiers(self):
        assert br.phone_name_parts("Islamabad/Rawalpindi") == ["Islamabad", "Rawalpindi"]
        assert br.phone_name_parts("Lahore, including Muridke") == ["Lahore"]
        assert br.phone_name_parts("Sheikhupura, excluding Muridke") == ["Sheikhupura"]
        assert br.phone_name_parts("Hyderabad incl. Kotri MC") == ["Hyderabad"]
        assert br.phone_name_parts("Karachi (Central, East, West, South, Malir)") == ["Karachi"]
        assert br.phone_name_parts("Mohmand Agy. / Khyber Agency (excluding Jamrud, Bara)") == ["Mohmand", "Khyber"]
        assert br.phone_name_parts("Tank including F.R. Tank") == ["Tank"]

    def test_whole_name_override_is_tried_before_splitting(self, matcher):
        m = br.Matcher(PLACES, TOWNS, {"Dir, Lower": (["Lower Dir"], "word order")})
        assert br.match_phone_area("Dir, Lower", m) == (["Lower Dir"], "reviewed: word order")

    def test_two_districts(self, matcher):
        assert br.match_phone_area("Islamabad/Rawalpindi", matcher) == (["Islamabad", "Rawalpindi"], "district")

    def test_one_part_unmatched_leaves_the_whole_area_unmatched(self, matcher):
        assert br.match_phone_area("Lahore/Atlantis", matcher) == ([], "no match: Atlantis")


PTCL_HTML = """<html><body><table>
<tr><th>Number Plan Area (Districts)</th><th>Area Codes</th></tr>
<tr><td>Lahore, including Muridke</td><td>42</td></tr>
<tr><td>Islamabad/Rawalpindi</td><td> 51 </td></tr>
<tr><td>Atlantis</td><td>999</td></tr>
</table></body></html>"""

PAKPOST_HTML = """<html><body>
<table><tr><td></td><td>news</td><td>not a code table</td></tr></table>
<table>
<tr><td>DELIVERY POST OFFICES</td><td>POST CODE</td><td>ACCOUNT OFFICE</td><td>PROVINCE</td>
<td>POST CODE OF ATTACHED BRANCH OFFICES</td></tr>
<tr><td>LAHORE GPO</td><td>54000</td><td>LAHROE GPO</td><td>Punjab</td><td>54001</td></tr>
<tr><td>GUJAR KHAN</td><td>47850</td><td>Gujar Khan GPO</td><td>Punjab</td><td>47851</td></tr>
<tr><td>NOWHERE</td><td>11111</td><td>Atlantis GPO</td><td>Punjab</td><td>11112</td></tr>
</table>
<table>
<tr><td>NON DELIVERY POST OFFICES</td><td>POST CODE</td><td>ACCOUNT OFFICE</td><td>PROVINCE</td></tr>
<tr><td>LAHORE CANTT NPO</td><td>54810</td><td>Lahore Cantt GPO</td><td>PUNJAB</td></tr>
<tr><td>NON DELIVERY POST OFFICES</td><td>POST CODE</td><td>ACCOUNT OFFICE</td><td>PROVINCE</td></tr>
</table></body></html>"""


class TestTables:
    def test_ptcl_rows(self):
        assert br.read_ptcl(PTCL_HTML) == [("Lahore, including Muridke", "42"), ("Islamabad/Rawalpindi", "51"),
                                           ("Atlantis", "999")]

    def test_pakpost_rows_skip_headers_and_other_tables(self):
        rows = br.read_pakpost(PAKPOST_HTML)
        assert [(r.office, r.code, r.kind) for r in rows] == [
            ("LAHORE GPO", "54000", "delivery"), ("LAHORE GPO", "54001", "branch"),
            ("GUJAR KHAN", "47850", "delivery"), ("GUJAR KHAN", "47851", "branch"),
            ("NOWHERE", "11111", "delivery"), ("NOWHERE", "11112", "branch"),
            ("LAHORE CANTT NPO", "54810", "non-delivery")]
        assert rows[0].account_office == "LAHROE GPO"

    def test_account_office_drops_gpo(self, matcher):
        assert br.match_account_office("Lahore Cantt. GPO", matcher) == (["Lahore"], "district in name")
        assert br.match_account_office("LAHROE GPO", matcher) == (["Lahore"], "reviewed: typo")


class TestBuild:
    @pytest.fixture
    def built(self, tmp_path):
        (tmp_path / "ptcl.html").write_text(PTCL_HTML, encoding="utf-8")
        (tmp_path / "pakpost.html").write_text(PAKPOST_HTML, encoding="utf-8")
        data = tmp_path / "data"
        data.mkdir()
        (data / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
        (data / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
        (tmp_path / "overrides.csv").write_text("published_name,districts,why\nLAHROE,Lahore,typo in the table\n",
                                                encoding="utf-8")
        out = tmp_path / "out"
        summary = br.build(tmp_path / "ptcl.html", tmp_path / "pakpost.html", data, tmp_path / "overrides.csv",
                           out, fetched="2026-12-21")
        return summary, out

    def test_phone_rules(self, built):
        _, out = built
        rules = (out / "rules" / "reference.rules").read_text(encoding="utf-8")
        assert 'when sign has code "042" then boost city Lahore by 0.8' in rules
        assert 'when sign has code "051" then boost city Islamabad by 0.8' in rules
        assert 'when sign has code "051" then boost city Rawalpindi by 0.8' in rules
        assert '"0999"' not in rules

    def test_post_rules(self, built):
        _, out = built
        rules = (out / "rules" / "reference.rules").read_text(encoding="utf-8")
        # non-delivery office codes (54810 here) are kept in the table but make no rule
        assert ('when sign matches pattern "(?<![0-9])(54000|54001)(?![0-9])" then boost city Lahore by 0.6'
                in rules)
        assert "54810" not in rules
        assert 'pattern "(?<![0-9])(47850|47851)(?![0-9])" then boost city Rawalpindi by 0.6' in rules
        assert "11111" not in rules
        assert "\\" not in rules

    def test_tables_record_sources_and_unmatched_rows(self, built):
        summary, out = built
        phone = (out / "reference" / "phone-codes.csv").read_text(encoding="utf-8")
        assert phone.startswith("# Source: PTCL")
        assert "2026-12-21" in phone
        assert "999,Atlantis,,no match: Atlantis" in phone
        post = (out / "reference" / "post-codes.csv").read_text(encoding="utf-8")
        assert "54000,LAHORE GPO,delivery,LAHROE GPO,Punjab,Lahore,reviewed: typo" in post
        assert summary.phone_unmatched == ["Atlantis"]
        assert summary.post_unmatched == ["Atlantis GPO"]
        assert (summary.phone_rules, summary.post_rules) == (3, 2)


ELECTRICITY_CSV = """# transcribed by hand
company,sign_text,territory,source,page
LESCO,LESCO,Lahore Northern;Lahore Southern;Muridke,https://example.org/lesco.pdf,Schedule-I page 4
IESCO,IESCO,Islamabad;Rawalpindi,https://example.org/iesco.pdf,Schedule-I page 4
QESCO,QESCO,Punjab,https://example.org/index,Area Served
NOWHERE,NESCO,Lahore;Atlantis,https://example.org/n.pdf,Schedule-I page 4
"""


class TestElectricity:
    def test_read_and_match(self, tmp_path, matcher):
        path = tmp_path / "electricity-companies.csv"
        path.write_text(ELECTRICITY_CSV, encoding="utf-8")
        rows = br.read_electricity(path)
        assert [r.company for r in rows] == ["LESCO", "IESCO", "QESCO", "NOWHERE"]
        assert rows[0].territory == ["Lahore Northern", "Lahore Southern", "Muridke"]
        assert br.match_territory(rows[0], matcher) == ([("city", "Lahore")], "")
        assert br.match_territory(rows[1], matcher) == ([("city", "Islamabad"), ("city", "Rawalpindi")], "")
        assert br.match_territory(rows[3], matcher) == ([], "Atlantis")

    def test_a_whole_province_is_one_province_place(self, matcher):
        whole = br.Company("QESCO", "QESCO", ["Punjab"], "https://example.org", "Area Served")
        assert br.match_territory(whole, matcher) == ([("province", "Punjab")], "")

    def test_missing_column_is_an_error(self, tmp_path):
        path = tmp_path / "electricity-companies.csv"
        path.write_text("company,sign_text,territory,source,page\nLESCO,LESCO,,x,y\n", encoding="utf-8")
        with pytest.raises(SystemExit, match="line 2"):
            br.read_electricity(path)

    def test_rules(self, tmp_path):
        (tmp_path / "ptcl.html").write_text(PTCL_HTML, encoding="utf-8")
        (tmp_path / "pakpost.html").write_text(PAKPOST_HTML, encoding="utf-8")
        data = tmp_path / "data"
        data.mkdir()
        (data / "places.json").write_text(json.dumps(PLACES), encoding="utf-8")
        (data / "towns.json").write_text(json.dumps(TOWNS), encoding="utf-8")
        (tmp_path / "electricity.csv").write_text(ELECTRICITY_CSV, encoding="utf-8")
        out = tmp_path / "out"
        summary = br.build(tmp_path / "ptcl.html", tmp_path / "pakpost.html", data, tmp_path / "none.csv", out,
                           fetched="2026-12-21", electricity_path=tmp_path / "electricity.csv")
        rules = (out / "rules" / "reference.rules").read_text(encoding="utf-8")
        assert 'when sign shows "LESCO" then boost city Lahore by 0.6' in rules
        assert rules.count('when sign shows "LESCO"') == 1
        assert 'when sign shows "IESCO" then boost city Rawalpindi by 0.6' in rules
        assert 'when sign shows "QESCO" then boost province Punjab by 0.6' in rules
        assert "NESCO" not in rules
        assert summary.electricity_unmatched == ["NOWHERE: Atlantis"]
        assert "https://example.org/lesco.pdf" in rules
