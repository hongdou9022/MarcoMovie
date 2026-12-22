"""Regression checks for Android Mobile 4 feedback features (editable subtitle search, deduplicated settings, fixed multi-select search sources, and cross-source watch history merging)."""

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

with tempfile.TemporaryDirectory(prefix="mobile-feedback-4features-") as tmp:
    work_dir = Path(tmp)
    classes_dir = work_dir / "classes"
    runtime_cp = compile_real_android_sources(
        classes_dir=classes_dir,
        work_dir=work_dir,
        test_sources=[ROOT / "android-mobile/tests/MobileFeedback4FeaturesChecks.java"],
    )
    subprocess.run(
        [
            str(JDK / ("java" + SUFFIX)),
            "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(str(p) for p in runtime_cp),
            "com.cloud.movie.MobileFeedback4FeaturesChecks",
            str(MOBILE_SRC),
        ],
        cwd=ROOT,
        check=True,
    )
