"""Run with:  python -m app"""

import logging

import uvicorn

from .config import load_settings

if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    uvicorn.run("app.main:app", host="127.0.0.1", port=load_settings().port)
