import sys
from pathlib import Path

# make "import app" work when pytest is run from model-server/
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
