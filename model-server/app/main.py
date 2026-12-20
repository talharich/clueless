"""The HTTP API. Images arrive as base64 JSON, are decoded in memory, and are never written to disk or logged."""

import logging
import math
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

from .config import load_settings
from .images import decode_image
from .sign_reader import BadModelReply, SignReader

log = logging.getLogger(__name__)

# Fixed prompts for the private-house check. The score is the softmax share of the private prompts.
PRIVATE_PROMPTS = [
    "a photo of the inside of a private home",
    "a photo of a living room or bedroom in a house",
    "a photo of the outside of a private house",
    "a photo of a house gate and front yard",
]
PUBLIC_PROMPTS = [
    "a photo of a public street",
    "a photo of a shop front",
    "a photo of a busy market",
    "a photo of a road or highway",
    "a photo of a famous monument",
]


class ImageRequest(BaseModel):
    image: str = Field(description="the image file, base64 encoded, at most 10 MB")


class LooksLikeRequest(ImageRequest):
    labels: list[str] = Field(min_length=1, max_length=64)


def softmax(xs: list[float]) -> list[float]:
    m = max(xs)
    exps = [math.exp(x - m) for x in xs]
    total = sum(exps)
    return [e / total for e in exps]


def create_app(clip=None, sign_reader=None, load_models: bool = True) -> FastAPI:
    """Builds the app. Tests pass fakes for clip and sign_reader; the real server loads them at startup."""
    state = {"clip": clip, "reader": sign_reader}

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        if load_models and state["clip"] is None and state["reader"] is None:
            settings = load_settings()
            from .clip_scorer import ClipScorer
            state["clip"] = ClipScorer(settings.clip_model)  # loaded once, at startup
            if settings.gemini_api_key:
                from google import genai
                state["reader"] = SignReader(genai.Client(api_key=settings.gemini_api_key), settings.gemini_model)
                log.info("Gemini model: %s", settings.gemini_model)
            else:
                log.warning("GEMINI_API_KEY is not set: /read-signs will answer 503")
        yield

    app = FastAPI(title="Clueless model server", lifespan=lifespan)

    def need_clip():
        if state["clip"] is None:
            raise HTTPException(status_code=503, detail="CLIP model is not loaded")
        return state["clip"]

    @app.get("/health")
    def health():
        return {"status": "ok", "models": {"clip": state["clip"] is not None, "gemini": state["reader"] is not None}}

    @app.post("/private-house")
    def private_house(req: ImageRequest):
        img, _, _ = decode_image(req.image)
        scores = softmax(need_clip().logits_for(img, PRIVATE_PROMPTS + PUBLIC_PROMPTS))
        return {"private_house_score": sum(scores[: len(PRIVATE_PROMPTS)])}

    @app.post("/looks-like")
    def looks_like(req: LooksLikeRequest):
        img, _, _ = decode_image(req.image)
        scores = softmax(need_clip().logits_for(img, req.labels))
        return [{"label": label, "score": score} for label, score in zip(req.labels, scores)]

    @app.post("/read-signs")
    def read_signs(req: ImageRequest):
        _, raw, mime = decode_image(req.image)
        if state["reader"] is None:
            raise HTTPException(status_code=503, detail="GEMINI_API_KEY is not set")
        try:
            return state["reader"].read(raw, mime)
        except BadModelReply as e:
            raise HTTPException(status_code=502, detail=str(e)) from None

    return app


app = create_app()
