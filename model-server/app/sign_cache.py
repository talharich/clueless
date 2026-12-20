"""A local cache of /read-signs replies, so a photo read once costs no further requests.

Each entry is one file, <sha256 of the image bytes>.json, holding only the cleaned JSON reply
(after the privacy rules have run). The image itself is never written. Entries are kept until
someone deletes them by hand; nothing clears the cache on startup.
"""

import hashlib
import json
import logging
import os
import threading
from pathlib import Path

log = logging.getLogger(__name__)


class SignCache:
    """Cleaned sign readings on disk, keyed by the SHA-256 of the image bytes.

    Abstraction function: a map from image digest to reading, where the reading for digest d
    is the JSON in <directory>/<d>.json, if that file exists and parses.
    Rep invariant: _directory is a fixed path (the folder itself may not exist yet).

    Thread safety: request threads share one cache. Reads and writes of the files are done
    while holding _lock, and a write goes to a temporary file that is then moved into place,
    so no thread ever sees a half-written entry.
    """

    def __init__(self, directory: Path):
        """Needs the folder to keep entries in; it is created on the first write if missing."""
        self._directory = Path(directory)
        self._lock = threading.Lock()
        self._check_rep()

    @staticmethod
    def key(image_bytes: bytes) -> str:
        """The cache key for an image: the hex SHA-256 of its bytes."""
        return hashlib.sha256(image_bytes).hexdigest()

    def get(self, image_bytes: bytes) -> dict | None:
        """The cached reading for these image bytes, or None if there is none or the file is
        damaged. Returns a new dict each time, so changing it does not change the cache."""
        self._check_rep()
        path = self._path(image_bytes)
        with self._lock:
            try:
                text = path.read_text(encoding="utf-8")
            except FileNotFoundError:
                return None
            except OSError as e:
                log.warning("could not read cache entry %s: %s", path.name, e)
                return None
        try:
            data = json.loads(text)
        except json.JSONDecodeError:
            log.warning("cache entry %s is damaged; reading the photo again", path.name)
            return None
        return data if isinstance(data, dict) else None

    def put(self, image_bytes: bytes, reading: dict) -> None:
        """Stores a cleaned reading for these image bytes, replacing any older entry. Only the
        reading is written, never the image. A disk error is logged and otherwise ignored: the
        caller still has its answer, it just won't be cached."""
        self._check_rep()
        path = self._path(image_bytes)
        text = json.dumps(reading, ensure_ascii=False, indent=2)
        with self._lock:
            try:
                self._directory.mkdir(parents=True, exist_ok=True)
                tmp = path.with_suffix(".tmp")
                tmp.write_text(text, encoding="utf-8")
                os.replace(tmp, path)
            except OSError as e:
                log.warning("could not write cache entry %s: %s", path.name, e)
        self._check_rep()

    def _check_rep(self) -> None:
        assert isinstance(self._directory, Path)

    def _path(self, image_bytes: bytes) -> Path:
        return self._directory / f"{self.key(image_bytes)}.json"
