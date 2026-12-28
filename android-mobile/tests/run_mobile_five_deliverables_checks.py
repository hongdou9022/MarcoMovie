#!/usr/bin/env python3
"""Compile and run MobileFiveDeliverablesChecks against real compiled Android Mobile classes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
MOBILE_SRC = ROOT / "android-mobile/src/main/java/com/pilipala/marcomovie"


def main() -> int:
    jdk_bin = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="mobile-five-deliverables-") as tmp:
        work = Path(tmp)
        classes = work / "classes"
        cp = compile_real_android_sources(
            classes_dir=classes,
            work_dir=work,
            test_sources=[ROOT / "android-mobile/tests/MobileFiveDeliverablesChecks.java"],
        )
        run_cp = os.pathsep.join(str(p) for p in cp)
        subprocess.run(
            [
                str(jdk_bin / ("java" + SUFFIX)),
                "-Djava.awt.headless=true",
                "-Dfile.encoding=UTF-8",
                "-cp",
                run_cp,
                "com.pilipala.marcomovie.MobileFiveDeliverablesChecks",
                str(MOBILE_SRC),
            ],
            cwd=str(ROOT),
            check=True,
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
