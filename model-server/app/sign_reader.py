"""Reading signs with Gemini, plus the privacy clean-up applied to every reply.

Ethics rules, asked for in the prompt and enforced again in code on the reply:
- nothing about people: the reply schema has no field for people or faces, and any extra
  field the model adds is dropped;
- number plates: only the city or region part is kept; plate numbers are stripped from
  plate_cities, and a sign whose whole text looks like a plate number is dropped;
- long digit runs (phone numbers and similar) are cut out of sign text; phone_codes keeps
  only short area codes such as "042".
Code cannot reliably spot a private person's name in free text, so that rule is enforced
by the prompt only. Signs are expected to be public business and place names.
"""

import json
import logging
import re

from pydantic import BaseModel, ConfigDict, ValidationError

log = logging.getLogger(__name__)

PROMPT = """You read public signs in a photo taken somewhere in Pakistan, to help work out the place.
Return ONLY JSON matching the schema:
- signs: every readable sign, shop board, street name or notice. text_original is the text as written,
  text_latin is the same text in Latin letters (transliterate Urdu, Sindhi, Pashto etc.), script is the
  script it is written in (for example Urdu, Sindhi, Pashto, English).
- phone_codes: landline area codes visible on signs, for example "042". Codes only, never full numbers.
- landmarks: well-known public landmarks you can identify, for example "Faisal Mosque".
- plate_cities: for vehicle number plates, ONLY the city or region name (for example "Lahore", "Sindh").
  Never return the plate number or any letters or digits from it.
Rules: do not describe people. Do not mention faces, clothing or anyone's appearance. Do not return names
of private people. If you are unsure about something, leave it out. Use empty lists when nothing is found."""

RESPONSE_SCHEMA = {
    "type": "object",
    "properties": {
        "signs": {"type": "array", "items": {"type": "object", "properties": {
            "text_original": {"type": "string"}, "text_latin": {"type": "string"}, "script": {"type": "string"}},
            "required": ["text_original", "text_latin", "script"]}},
        "phone_codes": {"type": "array", "items": {"type": "string"}},
        "landmarks": {"type": "array", "items": {"type": "string"}},
        "plate_cities": {"type": "array", "items": {"type": "string"}},
    },
    "required": ["signs", "phone_codes", "landmarks", "plate_cities"],
}

# Pakistani plates look like "LEA-1234", "ICT 5678", "LHR 12": 1-4 letters, optional dash/space, 1-4 digits
_PLATE = re.compile(r"\b[A-Za-z]{1,4}\s?-?\s?\d{1,4}\b")
_ONLY_PLATE = re.compile(r"^\s*[A-Z]{2,4}\s?-?\s?\d{2,4}\s*$")
_LONG_DIGITS = re.compile(r"\+?\d[\d\s-]{5,}\d")  # 7 or more digits, maybe split by spaces or dashes
_AREA_CODE = re.compile(r"^0\d{2,3}$")


class Sign(BaseModel):
    model_config = ConfigDict(extra="ignore")
    text_original: str
    text_latin: str
    script: str


class SignsReply(BaseModel):
    model_config = ConfigDict(extra="ignore")  # drops any field about people the model adds anyway
    signs: list[Sign]
    phone_codes: list[str]
    landmarks: list[str]
    plate_cities: list[str]


class BadModelReply(Exception):
    """Gemini could not be used: the call itself failed (for example 403 billing or 429 quota),
    or the reply was not valid JSON in the expected shape even after one retry."""


class SignReader:
    """Calls Gemini through a google-genai client (or a fake with the same shape)."""

    def __init__(self, client, model: str):
        self._client = client
        self._model = model

    def read(self, image_bytes: bytes, mime_type: str) -> dict:
        """Reads the signs in one image. Raises BadModelReply after two unusable replies."""
        for attempt in (1, 2):
            text = self._ask(image_bytes, mime_type)
            try:
                parsed = SignsReply.model_validate(json.loads(text))
            except (json.JSONDecodeError, ValidationError, TypeError):
                log.warning("Gemini reply was not valid JSON in the expected shape (attempt %d of 2)", attempt)
                continue
            cleaned = clean(parsed)
            log.info("read %d signs, %d phone codes, %d landmarks, %d plate cities",
                     len(cleaned["signs"]), len(cleaned["phone_codes"]), len(cleaned["landmarks"]),
                     len(cleaned["plate_cities"]))
            return cleaned
        raise BadModelReply("Gemini did not return valid JSON after a retry")

    def _ask(self, image_bytes: bytes, mime_type: str) -> str:
        from google.genai import types  # imported here so tests with a fake client stay light

        try:
            response = self._client.models.generate_content(
                model=self._model,
                contents=[types.Part.from_bytes(data=image_bytes, mime_type=mime_type), PROMPT],
                config=types.GenerateContentConfig(response_mime_type="application/json",
                                                   response_json_schema=RESPONSE_SCHEMA, temperature=0.0),
            )
        except Exception as e:  # the SDK raises several types (API errors, network errors)
            # Not retried: a refusal such as 403 or 429 won't change a moment later. The message
            # comes from Google and holds no image data; it is cut short in case it is long.
            reason = str(e)[:300]
            log.warning("Gemini call failed: %s", reason)
            raise BadModelReply(f"Gemini call failed: {reason}") from None
        return response.text or ""


def clean(reply: SignsReply) -> dict:
    """Applies the privacy rules to a parsed reply and returns plain JSON-ready data."""
    signs = []
    for s in reply.signs:
        if _ONLY_PLATE.match(s.text_latin) or _ONLY_PLATE.match(s.text_original):
            continue  # a bare plate number is not a sign
        latin = _tidy(_LONG_DIGITS.sub("", s.text_latin))
        original = _tidy(_LONG_DIGITS.sub("", s.text_original))
        if latin or original:
            signs.append({"text_original": original, "text_latin": latin, "script": s.script.strip()})
    plate_cities = []
    for p in reply.plate_cities:
        city = _tidy(re.sub(r"\d", "", _PLATE.sub("", p)))
        if city:
            plate_cities.append(city)
    return {
        "signs": signs,
        "phone_codes": [c.strip() for c in reply.phone_codes if _AREA_CODE.match(c.strip())],
        "landmarks": [t for t in (_tidy(x) for x in reply.landmarks) if t],
        "plate_cities": plate_cities,
    }


def _tidy(s: str) -> str:
    return re.sub(r"\s+", " ", s).strip(" -,")
