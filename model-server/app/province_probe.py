"""A province classifier trained on CLIP image features of the training photos (a "linear probe").

Asking zero-shot CLIP how well "a street in Punjab, Pakistan" fits a photo turned out to be no
better than guessing (29% right on the training photos, when always answering the most common
province gets 47%). A softmax classifier on the same CLIP image features, trained on the training
photos with their true provinces, gets 62% when whole sample points are held out, and 87% when it
is at least 70% sure. tools/train_province_probe.py trains it; this module only scores.
"""

import json
import math
from pathlib import Path


class ProvinceProbe:
    """scores(features) = softmax(features @ W + b) over the provinces in classes.

    Abstraction function: a linear classifier from a CLIP image feature vector of length
    len(W) to one probability per name in classes.
    Rep invariant: classes is a non-empty list of names; W has one row per feature, each with one
    weight per class; b has one bias per class.
    Immutable after construction, so safe to share between requests.
    """

    def __init__(self, classes, W, b, clip_model: str, info: dict):
        """Needs classes, W (features x classes) and b (classes) of matching sizes, and the CLIP model
        the features come from. Copies everything. Raises ValueError on mismatched or empty shapes."""
        self.classes = [str(c) for c in classes]
        self._W = [[float(x) for x in row] for row in W]
        self._b = [float(x) for x in b]
        self.clip_model = str(clip_model)
        self.info = dict(info)
        self._check_rep()

    def _check_rep(self):
        k = len(self.classes)
        if k == 0 or not self._W or len(self._b) != k or any(len(row) != k for row in self._W):
            raise ValueError(f"a province classifier needs matching shapes: {k} classes, "
                             f"{len(self._W)} weight rows, {len(self._b)} biases")

    @property
    def feature_length(self) -> int:
        return len(self._W)

    def scores(self, features) -> list[tuple[str, float]]:
        """One (province, probability) per class, in class order; the probabilities add up to 1.
        Raises ValueError if features does not have feature_length numbers."""
        if len(features) != self.feature_length:
            raise ValueError(f"expected {self.feature_length} features, got {len(features)}")
        k = len(self.classes)
        z = [self._b[j] + sum(features[i] * self._W[i][j] for i in range(len(features))) for j in range(k)]
        top = max(z)
        e = [math.exp(v - top) for v in z]
        total = sum(e)
        return [(self.classes[j], e[j] / total) for j in range(k)]

    def save(self, path: Path) -> None:
        """Writes the classifier as JSON (creating the folder if needed)."""
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"classes": self.classes, "W": self._W, "b": self._b,
                                    "clip_model": self.clip_model, "info": self.info}), encoding="utf-8")

    @classmethod
    def load(cls, path: Path) -> "ProvinceProbe":
        """Reads a classifier written by save. Raises ValueError if the file is not one."""
        try:
            d = json.loads(Path(path).read_text(encoding="utf-8"))
            return cls(d["classes"], d["W"], d["b"], d["clip_model"], d.get("info", {}))
        except (KeyError, TypeError, json.JSONDecodeError) as e:
            raise ValueError(f"{path} is not a province classifier: {e}") from e

    @classmethod
    def load_if_present(cls, path: Path) -> "ProvinceProbe | None":
        """load(path), or None if there is no such file."""
        return cls.load(path) if Path(path).is_file() else None
