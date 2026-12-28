#!/usr/bin/env python3
"""Compile and run MobilePinyinSuggestChecks against real android-mobile sources and assets."""
from pathlib import Path
import subprocess
import tempfile
from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
TEST = ROOT / "android-mobile" / "tests" / "MobilePinyinSuggestChecks.java"


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="mobile-pinyin-suggest-") as tmp:
        work = Path(tmp)
        source = ROOT / "android-mobile/src/main/java/com/cloud/movie/PhoneticSearchIndex.java"
        subprocess.run([
            str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8",
            "-d", str(work), str(source), str(TEST),
        ], check=True)
        cmd = [
            str(resolve_jdk_bin() / ("java" + SUFFIX)),
            "-Dfile.encoding=UTF-8",
            "-cp",
            str(work),
            "com.cloud.movie.MobilePinyinSuggestChecks",
            str(ROOT),
        ]
        res = subprocess.run(cmd, cwd=str(ROOT))
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
