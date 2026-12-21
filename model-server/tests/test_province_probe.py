"""The trained province classifier: scoring, saving and loading, the endpoint, and the training
helpers. Tiny hand-written weights; no CLIP, no photos."""

import json

import numpy as np
import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.province_probe import ProvinceProbe
from tests.fakes import FakeClip, tiny_png
from tools.train_province_probe import fit, is_validation_point

CLASSES = ["Punjab", "Sindh"]
# feature [1, 0, 0] points to Sindh, [0, 1, 0] to Punjab
W = [[0.0, 4.0], [4.0, 0.0], [0.0, 0.0]]
B = [0.0, 0.0]


def probe():
    return ProvinceProbe(CLASSES, W, B, clip_model="openai/clip-vit-base-patch32", info={"photos": 2})


class TestScores:
    def test_probabilities_add_up_to_one_and_follow_the_weights(self):
        scores = probe().scores([1.0, 0.0, 0.0])
        assert [label for label, _ in scores] == CLASSES
        assert sum(p for _, p in scores) == pytest.approx(1.0)
        assert dict(scores)["Sindh"] > 0.95

    def test_a_feature_of_the_wrong_length_is_refused(self):
        with pytest.raises(ValueError, match="3"):
            probe().scores([1.0, 0.0])

    def test_bad_shapes_are_refused(self):
        with pytest.raises(ValueError):
            ProvinceProbe(CLASSES, [[1.0]], B, clip_model="m", info={})
        with pytest.raises(ValueError):
            ProvinceProbe([], [], [], clip_model="m", info={})


class TestFile:
    def test_save_and_load_give_the_same_scores(self, tmp_path):
        path = tmp_path / "probe.json"
        probe().save(path)
        loaded = ProvinceProbe.load(path)
        assert loaded.classes == CLASSES and loaded.clip_model == "openai/clip-vit-base-patch32"
        assert loaded.scores([0.0, 1.0, 0.0]) == probe().scores([0.0, 1.0, 0.0])
        assert json.loads(path.read_text(encoding="utf-8"))["info"] == {"photos": 2}

    def test_a_missing_file_is_none(self, tmp_path):
        assert ProvinceProbe.load_if_present(tmp_path / "none.json") is None


class TestEndpoint:
    def test_scores_for_each_province(self):
        client = TestClient(create_app(clip=FakeClip(), province_probe=probe()))
        r = client.post("/province-scores", json={"image": tiny_png()})
        assert r.status_code == 200
        body = r.json()
        assert [x["label"] for x in body] == CLASSES
        assert body[1]["score"] > 0.95

    def test_without_a_trained_classifier_it_is_503_and_says_how_to_train_one(self):
        client = TestClient(create_app(clip=FakeClip()))
        r = client.post("/province-scores", json={"image": tiny_png()})
        assert r.status_code == 503
        assert "train_province_probe" in r.json()["detail"]

    def test_health_says_whether_there_is_one(self):
        assert TestClient(create_app(clip=FakeClip(), province_probe=probe())).get("/health").json()[
            "models"]["province_probe"] is True
        assert TestClient(create_app(clip=FakeClip())).get("/health").json()["models"]["province_probe"] is False


class TestTraining:
    def test_validation_points_are_a_stable_third(self):
        points = [f"District {i}|Town {i}" for i in range(600)]
        chosen = [p for p in points if is_validation_point(p)]
        assert chosen == [p for p in points if is_validation_point(p)]
        assert 150 < len(chosen) < 250

    def test_fit_learns_separable_classes(self):
        X = np.array([[1, 0, 0], [0.9, 0.1, 0], [0, 1, 0], [0.1, 0.9, 0]], dtype=float)
        y = np.array([1, 1, 0, 0])
        W_, b_ = fit(X, y, n_classes=2, lam=1e-3)
        assert ((X @ W_ + b_).argmax(1) == y).all()
