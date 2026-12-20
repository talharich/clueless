"""Zero-shot CLIP: how well each text label matches an image. No training."""

import logging

log = logging.getLogger(__name__)


class ClipScorer:
    """Wraps a Hugging Face CLIP model. Load once; safe to call from several requests."""

    def __init__(self, model_name: str):
        # imported here so the tests (which use a fake) don't need torch
        import torch
        from huggingface_hub.utils import enable_progress_bars
        from transformers import CLIPModel, CLIPProcessor

        enable_progress_bars()  # the first run downloads ~600 MB; show it so it doesn't look stuck
        log.info("loading CLIP model %s (downloads on first run, with a progress bar)", model_name)
        self._torch = torch
        self._model = CLIPModel.from_pretrained(model_name)
        self._processor = CLIPProcessor.from_pretrained(model_name)
        self._model.eval()
        log.info("CLIP model ready")

    def logits_for(self, image, labels: list[str]) -> list[float]:
        """Raw image-text similarity for each label (higher means a better match)."""
        inputs = self._processor(text=labels, images=image, return_tensors="pt", padding=True)
        with self._torch.no_grad():
            out = self._model(**inputs)
        return out.logits_per_image[0].tolist()
