"""CT-41 pure-JVM renderer/cache replay. No sockets, device, credentials or APK build.

--baseline compiles the committed production classes with the same synthetic replay, for a
repeatable before/after comparison. Output is controlled data, never real Jia Jin Chai playback.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", action="store_true")
    parser.add_argument("--compile-android", action="store_true",
                        help="Also compile all actual TV Java sources; does not build an APK")
    args = parser.parse_args()
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct41-render-", dir=build) as output:
        output = Path(output)
        if args.compile_android:
            from android_compile_support import compile_real_android_sources
            compile_real_android_sources(output / "android-classes", output / "android", [])
            print("PASS CT-41 TV complete Android Java source compilation (no APK)", flush=True)
        sources = []
        for name in ("DanmuProvider.java", "DanmuSegmentCache.java"):
            source = SRC / name
            if args.baseline:
                source = output / name
                relative = (SRC / name).relative_to(ROOT).as_posix()
                source.write_bytes(subprocess.check_output(
                    ["git", "show", "384e2336:" + relative], cwd=ROOT))
            sources.append(source)
        subprocess.run([
            tool("javac"), "-encoding", "UTF-8", "--release", "8", "-d", str(output),
            *map(str, sources), str(TESTS / "TvDanmuRenderChecks.java"),
        ], check=True)
        subprocess.run([
            tool("java"), "-Dfile.encoding=UTF-8", "-Dct41.baseline=" + str(args.baseline).lower(),
            "-cp", str(output), "com.cloud.movie.tv.TvDanmuRenderChecks",
        ], check=True, timeout=45)


if __name__ == "__main__":
    main()
