"""Regression checks for Android Mobile detail streaming route picker, borderless custom rating icons, complete metadata, Ceramic top bar, and smooth inline mini-player transition."""

from pathlib import Path
import os
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
MOBILE_SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie"
JDK = resolve_jdk_bin()

with tempfile.TemporaryDirectory(prefix="mobile-detail-overhaul-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-mobile/tests/MobileDetailOverhaulChecks.java"],
    )
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(str(p) for p in runtime_cp),
            "com.cloud.movie.MobileDetailOverhaulChecks",
            str(MOBILE_SRC),
        ],
        cwd=ROOT,
        check=True,
    )
