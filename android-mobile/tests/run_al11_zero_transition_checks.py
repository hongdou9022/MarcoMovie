"""AL11 zero-to-first-frame regression now runs with AL13's production event branch."""
from pathlib import Path
import runpy
runpy.run_path(str(Path(__file__).with_name("run_event_only_progress_checks.py")),run_name="__main__")
