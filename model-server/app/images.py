"""Turning the base64 image in a request into a PIL image, in memory only. Nothing is written to disk."""

import base64
import binascii
import io

from fastapi import HTTPException
from PIL import Image, UnidentifiedImageError

MAX_IMAGE_BYTES = 10 * 1024 * 1024  # 10 MB, after decoding
# base64 makes data 4/3 larger; anything longer than this can't decode to 10 MB or less
_MAX_BASE64_CHARS = (MAX_IMAGE_BYTES + 2) // 3 * 4


def decode_image(image_b64: str) -> tuple[Image.Image, bytes, str]:
    """Returns (RGB image, raw bytes, MIME type).

    Raises HTTPException 413 if the image is over 10 MB and 400 if it is not valid base64 or not an image.
    """
    if len(image_b64) > _MAX_BASE64_CHARS + 4:
        raise HTTPException(status_code=413, detail="image is larger than 10 MB")
    try:
        raw = base64.b64decode(image_b64, validate=True)
    except (binascii.Error, ValueError):
        raise HTTPException(status_code=400, detail="image is not valid base64") from None
    if len(raw) > MAX_IMAGE_BYTES:
        raise HTTPException(status_code=413, detail="image is larger than 10 MB")
    try:
        img = Image.open(io.BytesIO(raw))
        img.load()
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError):
        raise HTTPException(status_code=400, detail="data is not a readable image") from None
    mime = Image.MIME.get(img.format or "", "image/jpeg")
    return img.convert("RGB"), raw, mime
