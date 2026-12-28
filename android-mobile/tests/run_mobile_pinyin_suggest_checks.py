#!/usr/bin/env python3
"""Compile and run MobilePinyinSuggestChecks against real android-mobile sources and assets."""
from pathlib import Path
import os
import subprocess
import tempfile
from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
TEST = ROOT / "android-mobile" / "tests" / "MobilePinyinSuggestChecks.java"


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="mobile-pinyin-suggest-") as tmp:
        work = Path(tmp)
        cp = compile_real_android_sources(work / "classes", work, [TEST])
        cmd = [
            str(resolve_jdk_bin() / ("java" + SUFFIX)),
            "-Dfile.encoding=UTF-8",
            "-cp",
            os.pathsep.join(map(str, cp)),
            "com.pilipala.marcomovie.MobilePinyinSuggestChecks",
            str(ROOT),
        ]
        res = subprocess.run(cmd, cwd=str(ROOT))
        return res.returncode


if __name__ == "__main__":
    raise SystemExit(main())
