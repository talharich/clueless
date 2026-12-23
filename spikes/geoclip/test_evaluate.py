"""Tests for the ranking and scoring in evaluate.py, on small hand-written numbers."""

import numpy as np
import pytest

import evaluate as ev

DISTRICTS = ["Lahore", "Lahore", "Kasur", "Karachi", "Multan"]


def test_districts_in_rank_order_each_once():
    assert ev.top_districts(np.array([0.1, 0.5, 0.2, 0.05, 0.15]), DISTRICTS, 3) == ["Lahore", "Kasur", "Multan"]
    assert ev.top_districts(np.array([0.1, 0.5, 0.2, 0.05, 0.15]), DISTRICTS, 9) == ["Lahore", "Kasur", "Multan", "Karachi"]


def test_top_districts_looks_past_many_points_of_one_district():
    names = ["Lahore"] * 5000 + ["Kasur"]
    p = np.append(np.linspace(1, 0.5, 5000), 0.1)
    assert ev.top_districts(p, names, 2) == ["Lahore", "Kasur"]


def test_most_common_breaks_ties_by_name():
    assert ev.most_common(["b", "a", "b", "a", "c"], 2) == ["a", "b"]
    assert ev.most_common(["c", "b", "b"], 5) == ["b", "c"]


def test_surest_quarter_is_the_highest_confidences_rounded_down():
    assert ev.surest_quarter([0.1, 0.9, 0.5, 0.2, 0.8, 0.3, 0.4, 0.6, 0.7]) == [1, 4]
    assert ev.surest_quarter([0.1, 0.2, 0.3]) == []


def test_distance():
    assert ev.km(31.52, 74.36, 24.86, 67.01) == pytest.approx(1030, abs=30)
    assert ev.km(31.5, 74.3, 31.5, 74.3) == 0


def test_pass_mark_needs_both():
    assert ev.passes(0.40, 60, 50, 100)
    assert not ev.passes(0.399, 90, 50, 100)
    assert not ev.passes(0.9, 59, 50, 100)
