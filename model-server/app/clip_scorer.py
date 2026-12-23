"""Zero-shot CLIP: how well each text label matches an image. No training."""

import logging
from pathlib import Path

log = logging.getLogger(__name__)


class ClipScorer:
    """Wraps a Hugging Face CLIP model. Load once; safe to call from several requests."""

    def __init__(self, model_name: str):
        """model_name is a Hugging Face model id, or a folder that already holds the model."""
        # imported here so the tests (which use a fake) don't need torch
        import torch
        from huggingface_hub import snapshot_download
        from huggingface_hub.utils import enable_progress_bars
        from transformers import CLIPModel, CLIPProcessor

        if Path(model_name).is_dir():
            log.info("loading CLIP model from %s", model_name)
            local = model_name
        else:
            enable_progress_bars()
            log.info("loading CLIP model %s; the first run downloads about 600 MB, progress bars follow", model_name)
            # Download explicitly so there is an overall "Fetching N files" bar as well as one per
            # file (tqdm shows them when the server runs in a terminal). Only the PyTorch weights and
            # config files are fetched, not the TensorFlow or Flax copies.
            local = snapshot_download(model_name,
                                      allow_patterns=["*.json", "*.txt", "*.safetensors", "pytorch_model.bin"])
        self._torch = torch
        self._model = CLIPModel.from_pretrained(local)
        self._processor = CLIPProcessor.from_pretrained(local)
        self._model.eval()
        log.info("CLIP model ready")

    def logits_for(self, image, labels: list[str]) -> list[float]:
        """Raw image-text similarity for each label (higher means a better match)."""
        inputs = self._processor(text=labels, images=image, return_tensors="pt", padding=True)
        with self._torch.no_grad():
            out = self._model(**inputs)
        return out.logits_per_image[0].tolist()

    def image_features(self, image) -> list[float]:
        """The image's CLIP feature vector, scaled to length 1 (what the province classifier uses)."""
        inputs = self._processor(images=image, return_tensors="pt")
        with self._torch.no_grad():
            pooled = self._model.vision_model(pixel_values=inputs["pixel_values"]).pooler_output
            f = self._model.visual_projection(pooled)
            f = self._torch.nn.functional.normalize(f, dim=-1)
        return f[0].tolist()
