"""StreetCLIP as the province model: the labels, the endpoint, and choosing the cut-off. Fake scores,
no model and no photos.

Partitions:
  labels     one per province, with the prompt the spike used | Islamabad stands for its territory
  endpoint   scores per province in label order, adding up to 1 | asks StreetCLIP, not the scene model
             | no StreetCLIP: 503 that says how to get it | health with and without
  setting    default folder | PROVINCE_MODEL
  pick       lowest cut-off that reaches the target | exactly the target | a dip higher up moves it up |
             too few answers above to judge | target never reached | no answers | equal confidences
  held out   each fold's cut-off comes from the other folds only | a fold with no cut-off answers nothing
"""

import pytest
from fastapi.testclient import TestClient

from app.config import DEFAULT_PROVINCE_MODEL, load_settings
from app.main import create_app
from app.streetclip import LABELS, PROVINCES
from tests.fakes import FakeClip, tiny_png
from tools.choose_province_cutoff import held_out, pick


class TestLabels:
    def test_one_per_province_with_the_spikes_prompt(self):
        assert LABELS == [f"A street view photo in {p}, Pakistan." for p in (
            "Azad Kashmir", "Balochistan", "Gilgit-Baltistan", "Islamabad", "Khyber Pakhtunkhwa", "Punjab", "Sindh")]
        assert PROVINCES == ["Azad Kashmir", "Balochistan", "Gilgit-Baltistan", "Islamabad Capital Territory",
                             "Khyber Pakhtunkhwa", "Punjab", "Sindh"]


class TestEndpoint:
    def test_scores_come_from_streetclip_under_the_provinces_names(self):
        scene, street = FakeClip(), FakeClip({LABELS[3]: 5.0})
        r = TestClient(create_app(clip=scene, streetclip=street)).post("/province-scores", json={"image": tiny_png()})
        assert r.status_code == 200
        body = r.json()
        assert [x["label"] for x in body] == PROVINCES
        assert sum(x["score"] for x in body) == pytest.approx(1.0)
        assert max(body, key=lambda x: x["score"])["label"] == "Islamabad Capital Territory"
        assert street.calls == [LABELS] and scene.calls == []

    def test_without_it_the_answer_is_503_and_says_how_to_get_it(self):
        r = TestClient(create_app(clip=FakeClip())).post("/province-scores", json={"image": tiny_png()})
        assert r.status_code == 503 and "geolocal/StreetCLIP" in r.json()["detail"]

    def test_health_says_whether_it_is_loaded(self):
        def models(**kw):
            return TestClient(create_app(clip=FakeClip(), **kw)).get("/health").json()["models"]
        assert models(streetclip=FakeClip())["province_model"] is True
        assert models()["province_model"] is False


class TestSetting:
    def test_default_and_override(self, monkeypatch):
        monkeypatch.delenv("PROVINCE_MODEL", raising=False)
        assert load_settings(None).province_model == DEFAULT_PROVINCE_MODEL
        assert DEFAULT_PROVINCE_MODEL.parts[-4:] == ("data", "models", "hf", "StreetCLIP")
        monkeypatch.setenv("PROVINCE_MODEL", "D:/elsewhere")
        assert load_settings(None).province_model.name == "elsewhere"


def answers(*groups):
    """(confidence, how many right, how many wrong) groups as (confidence, right) pairs."""
    return [(c, ok) for c, right, wrong in groups for ok in [True] * right + [False] * wrong]


class TestPick:
    def test_the_lowest_cut_off_that_reaches_the_target(self):
        a = answers((0.9, 9, 1), (0.6, 8, 2), (0.3, 1, 9))
        assert pick(a, target=0.8, at_least=5) == pytest.approx(0.31)   # from 0.31 to 0.6: 17 of 20

    def test_exactly_the_target_is_enough_and_a_photo_at_the_cut_off_counts(self):
        assert pick(answers((0.5, 8, 2)), target=0.8, at_least=10) == 0.0
        assert pick(answers((0.7, 8, 2), (0.5, 0, 1)), target=0.8, at_least=10) == pytest.approx(0.51)

    def test_a_dip_higher_up_moves_the_cut_off_above_it(self):
        # all together 30 of 37 (81%), but from 0.51 to 0.85 only 10 of 15
        a = answers((0.95, 10, 0), (0.85, 0, 5), (0.5, 20, 2))
        assert pick(a, target=0.8, at_least=5) == pytest.approx(0.86)

    def test_cut_offs_with_too_few_answers_are_not_judged(self):
        a = answers((0.95, 0, 4), (0.5, 40, 0))
        assert pick(a, target=0.8, at_least=5) == 0.0      # 4 answers from 0.51 on: too few to say anything
        assert pick(a, target=0.8, at_least=4) is None     # now they count, and none is right

    @pytest.mark.parametrize("a", [[], answers((0.9, 1, 9))])
    def test_none_when_nothing_reaches_the_target(self, a):
        assert pick(a, target=0.8, at_least=5) is None


class TestHeldOut:
    def test_each_folds_cut_off_comes_from_the_others(self):
        first, second = answers((0.9, 10, 0), (0.4, 0, 10)), answers((0.9, 10, 0), (0.6, 0, 10))
        cuts = held_out(first + second, [0] * 20 + [1] * 20, target=0.8, at_least=5)
        assert cuts == {0: pytest.approx(0.61), 1: pytest.approx(0.41)}

    def test_a_fold_whose_others_never_reach_the_target_has_none(self):
        cuts = held_out(answers((0.9, 10, 0), (0.9, 0, 10)), [0] * 10 + [1] * 10, target=0.8, at_least=5)
        assert cuts == {0: None, 1: 0.0}
