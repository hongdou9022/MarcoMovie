"""CT-40: execute this platform's real journal and default selector with deterministic telemetry."""
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from test_playback_route_stats import run

if __name__ == "__main__":
    run(False)
