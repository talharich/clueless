"""Tests for scoring.py, on small hand-written answers.

Partitions:
  counts     right of total | the average over provinces counts each province once | no photos
  baseline   given per photo | missing means the most common province of the photos scored
  range      one uploader: no spread | all right or all wrong: no spread | whole uploaders are drawn,
             so many photos from one uploader do not narrow it | contains the measured value | stable
  lines      right / total, average, range and baseline are always all there
"""

import pytest

import scoring as sc


def item(province, right, uploader="u", baseline=None):
    return sc.Item(province, uploader, right, baseline)


class TestCounts:
    def test_right_total_and_average_over_provinces(self):
        s = sc.score([item("Punjab", True)] * 3 + [item("Punjab", False)] + [item("Sindh", False)] * 2)
        assert (s.right, s.total) == (3, 6)
        assert s.province_average == pytest.approx((3 / 4 + 0) / 2)

    def test_no_photos(self):
        s = sc.score([])
        assert (s.right, s.total, s.province_average) == (0, 0, 0.0)
        assert s.range == (0.0, 0.0)


class TestBaseline:
    def test_the_most_common_province_when_none_is_given(self):
        s = sc.score([item("Punjab", False)] * 3 + [item("Sindh", True)])
        assert s.baseline_right == 3
        assert s.baseline_province_average == pytest.approx(0.5)

    def test_a_baseline_given_per_photo(self):
        s = sc.score([item("Punjab", False, baseline=False), item("Sindh", True, baseline=True)])
        assert s.baseline_right == 1


class TestRange:
    def test_one_uploader_has_no_spread(self):
        s = sc.score([item("Punjab", i < 3) for i in range(10)])
        assert s.range == (pytest.approx(0.3), pytest.approx(0.3))

    def test_all_right_has_no_spread(self):
        s = sc.score([item("Punjab", True, f"u{i}") for i in range(10)])
        assert s.range == (1.0, 1.0)

    def test_whole_uploaders_are_drawn(self):
        # 50 photos each from 2 uploaders, one always right and one always wrong: a draw of the two
        # gives 0%, 50% or 100%, so the range is everything, not the narrow one 100 photos suggest
        s = sc.score([item("Punjab", True, "a")] * 50 + [item("Punjab", False, "b")] * 50)
        assert s.range == (0.0, 1.0)

    def test_contains_the_value_and_is_stable(self):
        items = [item("Punjab" if i % 3 else "Sindh", i % 4 == 0, f"u{i // 3}") for i in range(60)]
        s = sc.score(items)
        assert s.range[0] < s.right / s.total < s.range[1]
        assert s.province_range[0] < s.province_average < s.province_range[1]
        assert sc.score(items) == s


def test_lines_always_give_all_four():
    text = "\n".join(sc.lines("province", sc.score([item("Punjab", True, "a"), item("Sindh", False, "b")])))
    assert "1 of 2 (50%)" in text
    assert "average over provinces 50%" in text
    assert "95% range" in text and "2 uploaders" in text
    assert "most common province" in text
