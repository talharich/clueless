"""The filter in tools/list_free_vision_models.py, on a small hand-written catalogue. No network."""

import importlib.util
from pathlib import Path

_PATH = Path(__file__).resolve().parent.parent / "tools" / "list_free_vision_models.py"
_spec = importlib.util.spec_from_file_location("list_free_vision_models", _PATH)
tool = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tool)


def model(model_id, modalities):
    return {"id": model_id, "architecture": {"input_modalities": modalities}}


class TestFreeVisionFilter:
    def test_keeps_only_free_models_that_take_images_sorted_by_id(self):
        catalogue = {"data": [
            model("z/vision:free", ["text", "image"]),
            model("a/vision:free", ["image", "text"]),
            model("b/text-only:free", ["text"]),
            model("c/paid-vision", ["text", "image"]),
        ]}
        assert [m["id"] for m in tool.free_vision_models(catalogue)] == ["a/vision:free", "z/vision:free"]

    def test_entries_without_an_architecture_are_skipped(self):
        catalogue = {"data": [{"id": "x/odd:free"}, {"id": "y/odd:free", "architecture": None}]}
        assert tool.free_vision_models(catalogue) == []

    def test_an_empty_catalogue_gives_an_empty_list(self):
        assert tool.free_vision_models({}) == []
