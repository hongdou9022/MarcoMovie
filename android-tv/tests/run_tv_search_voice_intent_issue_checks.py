#!/usr/bin/env python3
"""Compile and run TvSearchVoiceIntentAndIssueFixesChecks against real compiled Android TV classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-search-voice-issues-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[
                ROOT / "android-tv/tests/TvSearchVoiceIntentAndIssueFixesChecks.java"
            ],
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        res = subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.TvSearchVoiceIntentAndIssueFixesChecks",
                str(ROOT),
            ],
            cwd=str(ROOT),
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
