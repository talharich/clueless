"""What every sign reader shares: the SignReader interface, the prompt, parsing a reply, and
the privacy clean-up applied to every reply whichever reader produced it.

The readers themselves are GeminiReader (gemini_reader.py) and OpenRouterReader
(openrouter_reader.py). A reader only turns an image into a parsed SignsReply; /read-signs then
runs clean() on it, so the same rules hold for both.

Ethics rules, asked for in the prompt and enforced again in code on the reply:
- nothing about people: the reply schema has no field for people or faces, and any extra
  field the model adds is dropped;
- number plates: only the city or region part is kept; plate numbers are stripped from
  plate_cities, and a sign whose whole text looks like a plate number is dropped;
- long digit runs (phone numbers and similar) are cut out of sign text; phone_codes keeps
  only area codes (0 and 2 to 4 digits) such as "042".
Code cannot reliably spot a private person's name in free text, so that rule is enforced
by the prompt only. Signs are expected to be public business and place names.
"""

import json
import re
from typing import Protocol

from pydantic import BaseModel, ConfigDict, ValidationError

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
_AREA_CODE = re.compile(r"^0\d{2,4}$")  # PTCL codes are 2 to 4 digits after the 0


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
    """The sign reader could not be used: the service refused the call (for example 401 or 403),
    or no usable JSON came back even after the allowed retry. /read-signs answers 502."""


class FreeLimitReached(Exception):
    """Every model is out for now: rate-limited (the daily free limit) or failing on the
    service's side. /read-signs answers 503 with the reason."""


class UnusableReply(Exception):
    """A reply that is not JSON in the expected shape. Readers decide whether to retry."""


class SignReader(Protocol):
    """The interface every sign reader implements."""

    name: str  # short name shown by /health, for example "openrouter"

    def read(self, image_bytes: bytes, mime_type: str) -> "SignsReply":
        """Reads the signs in one image (raw file bytes, with their MIME type).

        Returns the model's reply parsed but NOT cleaned; the caller runs clean() on it.
        Raises BadModelReply (answered as 502) or FreeLimitReached (answered as 503).
        """
        ...


_FENCE = re.compile(r"^```(?:json)?\s*(.*?)\s*```$", re.S)


def parse_reply(text: str | None) -> SignsReply:
    """Parses a model's reply text into a SignsReply.

    Accepts plain JSON, JSON inside a markdown code fence, or JSON with a little text around it
    (the first "{" to the last "}" is tried). Fields the schema doesn't know are dropped.
    Raises UnusableReply if no JSON object in the expected shape can be found.
    """
    if not text:
        raise UnusableReply("empty reply")
    body = text.strip()
    fenced = _FENCE.match(body)
    if fenced:
        body = fenced.group(1)
    candidates = [body]
    first, last = body.find("{"), body.rfind("}")
    if 0 <= first < last and (first, last) != (0, len(body) - 1):
        candidates.append(body[first:last + 1])
    for candidate in candidates:
        try:
            return SignsReply.model_validate(json.loads(candidate))
        except (json.JSONDecodeError, ValidationError, TypeError):
            continue
    raise UnusableReply("reply was not valid JSON in the expected shape")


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
