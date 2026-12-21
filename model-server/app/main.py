"""The HTTP API. Images arrive as base64 JSON, are decoded in memory, and are never written to disk or logged."""

import logging
import math
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException, Response
from pydantic import BaseModel, Field

from .config import load_settings
from .images import decode_image
from .province_probe import ProvinceProbe
from .rate_limiter import RateLimiter
from .reader_factory import build_sign_reader
from .sign_cache import SignCache
from .sign_reader import BadModelReply, FreeLimitReached, SignReader, clean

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


def create_app(clip=None, sign_reader: SignReader | None = None, load_models: bool = True,
               limiter: RateLimiter | None = None, cache: SignCache | None = None,
               province_probe: ProvinceProbe | None = None) -> FastAPI:
    """Builds the app. Tests pass fakes (and, if they want them, a limiter and a cache); the real
    server reads its settings and loads everything at startup. With no cache, nothing is cached."""
    state = {"clip": clip, "reader": sign_reader, "limiter": limiter, "cache": cache, "probe": province_probe,
             "reader_name": sign_reader.name if sign_reader else None, "reader_problem": None}

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        if load_models and state["clip"] is None and state["reader"] is None:
            settings = load_settings()
            state["limiter"] = RateLimiter(min_interval_s=settings.sign_min_interval_s)
            state["cache"] = SignCache(settings.sign_cache_dir)
            reader, description = build_sign_reader(settings, state["limiter"])
            state["reader"], state["reader_name"] = reader, settings.sign_reader
            if reader is None:
                state["reader_problem"] = description
                log.warning("%s: /read-signs will answer 503 except for photos already cached", description)
            else:
                log.info("sign reader: %s", description)
            log.info("sign reading cache: %s", settings.sign_cache_dir)
            from .clip_scorer import ClipScorer
            state["clip"] = ClipScorer(settings.clip_model)  # loaded once, at startup
            probe = ProvinceProbe.load_if_present(settings.province_probe_file)
            if probe is None:
                log.info("no province classifier at %s: /province-scores answers 503", settings.province_probe_file)
            elif probe.clip_model != settings.clip_model:
                log.warning("province classifier was trained on %s, not %s: not used", probe.clip_model,
                            settings.clip_model)
            else:
                state["probe"] = probe
                log.info("province classifier loaded: %s", probe.info)
        yield

    app = FastAPI(title="Clueless model server", lifespan=lifespan)

    def need_clip():
        if state["clip"] is None:
            raise HTTPException(status_code=503, detail="CLIP model is not loaded")
        return state["clip"]

    @app.get("/health")
    def health():
        limiter = state["limiter"]
        return {"status": "ok",
                "models": {"clip": state["clip"] is not None, "sign_reader": state["reader"] is not None,
                           "province_probe": state["probe"] is not None},
                "sign_reader": {"name": state["reader_name"],
                                "requests_today": limiter.requests_today() if limiter else 0}}

    @app.post("/private-house")
    def private_house(req: ImageRequest):
        img, _, _ = decode_image(req.image)
        scores = softmax(need_clip().logits_for(img, PRIVATE_PROMPTS + PUBLIC_PROMPTS))
        return {"private_house_score": sum(scores[: len(PRIVATE_PROMPTS)])}

    @app.post("/province-scores")
    def province_scores(req: ImageRequest):
        if state["probe"] is None:
            raise HTTPException(status_code=503, detail="no province classifier: train one with "
                                "tools/train_province_probe.py (see README)")
        img, _, _ = decode_image(req.image)
        scores = state["probe"].scores(need_clip().image_features(img))
        return [{"label": label, "score": score} for label, score in scores]

    @app.post("/looks-like")
    def looks_like(req: LooksLikeRequest):
        img, _, _ = decode_image(req.image)
        scores = softmax(need_clip().logits_for(img, req.labels))
        return [{"label": label, "score": score} for label, score in zip(req.labels, scores)]

    @app.post("/read-signs")
    def read_signs(req: ImageRequest, response: Response):
        _, raw, mime = decode_image(req.image)
        cache = state["cache"]
        if cache is not None:
            cached = cache.get(raw)
            if cached is not None:
                log.info("read-signs served from cache, no request made")
                response.headers["X-Sign-Cache"] = "hit"
                return cached
        if state["reader"] is None:
            raise HTTPException(status_code=503, detail=state["reader_problem"] or "no sign reader is configured")
        try:
            parsed = state["reader"].read(raw, mime)
        except FreeLimitReached as e:
            raise HTTPException(status_code=503, detail=str(e)) from None
        except BadModelReply as e:
            raise HTTPException(status_code=502, detail=str(e)) from None
        cleaned = clean(parsed)  # the privacy rules, whichever reader ran
        log.info("read %d signs, %d phone codes, %d landmarks, %d plate cities",
                 len(cleaned["signs"]), len(cleaned["phone_codes"]), len(cleaned["landmarks"]),
                 len(cleaned["plate_cities"]))
        if cache is not None:
            cache.put(raw, cleaned)
            response.headers["X-Sign-Cache"] = "miss"
        return cleaned

    return app


app = create_app()
