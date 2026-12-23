"""StreetCLIP as the province model: which province a photo looks like, zero-shot.

StreetCLIP (geolocal/StreetCLIP on Hugging Face) is a CLIP model trained to place street-level
photos. It is asked how well one sentence per province fits the photo; nothing is trained on our
photos. The sentences are the ones the GeoCLIP spike fixed before scoring any photo, so its figures
carry over. Whether an answer is sure enough to use is decided in Java (LooksLikeAgent).

Licence: CC BY-NC 4.0, non-commercial use only. Fine for this university project; it must be
replaced if Clueless is ever used commercially.
"""

PROMPT = "A street view photo in {place}, Pakistan."
# the place named in the sentence -> the province it stands for in the place tree
PLACES = {"Azad Kashmir": "Azad Kashmir", "Balochistan": "Balochistan", "Gilgit-Baltistan": "Gilgit-Baltistan",
          "Islamabad": "Islamabad Capital Territory", "Khyber Pakhtunkhwa": "Khyber Pakhtunkhwa",
          "Punjab": "Punjab", "Sindh": "Sindh"}
LABELS = [PROMPT.format(place=p) for p in PLACES]
PROVINCES = list(PLACES.values())   # PROVINCES[i] is what LABELS[i] stands for

HOW_TO_GET = "hf download geolocal/StreetCLIP --local-dir data/models/hf/StreetCLIP (about 1.7 GB, see README)"
