"""The trained province classifier: scoring, saving and loading, the endpoint, and the training
helpers. Tiny hand-written weights; no CLIP, no photos."""

import json

import numpy as np
import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.province_probe import ProvinceProbe
from tests.fakes import FakeClip, tiny_png
from tools.train_province_probe import cached_features, cross_validate, fit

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
    def test_every_photo_is_scored_by_a_classifier_that_never_saw_its_fold(self):
        # feature i is hot only for photo i, so a classifier that saw photo i could tell its province;
        # with every photo in its own fold it can only fall back to the others' most common one
        X = np.eye(5)
        provinces = ["Punjab", "Punjab", "Punjab", "Punjab", "Sindh"]
        guesses = cross_validate(X, provinces, [0, 1, 2, 3, 4])
        assert [g[0] for g in guesses] == ["Punjab"] * 5
        assert all(0 < g[1] <= 1 for g in guesses)

    def test_the_baseline_is_the_most_common_province_of_the_other_folds(self):
        guesses = cross_validate(np.eye(5), ["Punjab", "Punjab", "Sindh", "Sindh", "Sindh"], [0, 0, 1, 1, 1])
        assert [g[2] for g in guesses] == ["Sindh", "Sindh", "Punjab", "Punjab", "Punjab"]

    def test_features_are_computed_once_per_image_and_model(self, tmp_path):
        (tmp_path / "a.jpg").write_bytes(b"one")
        (tmp_path / "copy.jpg").write_bytes(b"one")
        (tmp_path / "b.jpg").write_bytes(b"two")
        asked = []

        def compute(path):
            asked.append(path.name)
            return [0.25, float(len(asked))]

        first = cached_features(tmp_path / "a.jpg", tmp_path / "cache", "model/x", compute)
        assert cached_features(tmp_path / "copy.jpg", tmp_path / "cache", "model/x", compute) == first == [0.25, 1.0]
        cached_features(tmp_path / "b.jpg", tmp_path / "cache", "model/x", compute)
        cached_features(tmp_path / "a.jpg", tmp_path / "cache", "model/y", compute)
        assert asked == ["a.jpg", "b.jpg", "a.jpg"]

    def test_one_fold_is_an_error(self):
        with pytest.raises(ValueError):
            cross_validate(np.eye(2), ["Punjab", "Sindh"], [0, 0])

    def test_fit_learns_separable_classes(self):
        X = np.array([[1, 0, 0], [0.9, 0.1, 0], [0, 1, 0], [0.1, 0.9, 0]], dtype=float)
        y = np.array([1, 1, 0, 0])
        W_, b_ = fit(X, y, n_classes=2, lam=1e-3)
        assert ((X @ W_ + b_).argmax(1) == y).all()
