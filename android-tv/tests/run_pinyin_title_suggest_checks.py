#!/usr/bin/env python3
"""Compile and run PinyinTitleSuggestChecks on JVM against production TV assets."""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TV_SRC = ROOT / "android-tv" / "src" / "main" / "java" / "com" / "pilipala" / "marcomovie"
TESTS = ROOT / "android-tv" / "tests"


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="tv-pinyin-suggest-") as tmp:
        out_dir = Path(tmp) / "classes"
        out_dir.mkdir(parents=True, exist_ok=True)
        sources = [
            str(TV_SRC / "PhoneticSearchIndex.java"),
            str(TESTS / "PinyinTitleSuggestChecks.java"),
        ]
        javac = ["javac", "-encoding", "UTF-8", "-d", str(out_dir)] + sources
        res = subprocess.run(javac, cwd=str(ROOT), capture_output=True, text=True, encoding="utf-8", errors="replace")
        if res.returncode != 0:
            sys.stderr.write(res.stdout + res.stderr)
            return res.returncode
        java = ["java", "-Dfile.encoding=UTF-8", "-cp", str(out_dir), "com.cloud.movie.tv.PinyinTitleSuggestChecks", str(ROOT)]
        run = subprocess.run(java, cwd=str(ROOT), text=True, encoding="utf-8", errors="replace")
        return run.returncode


if __name__ == "__main__":
    raise SystemExit(main())
