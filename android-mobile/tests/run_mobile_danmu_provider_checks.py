"""Compile and run the mobile catalog adapter against an in-memory Engine on the JVM."""

from pathlib import Path
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
MOBILE = TESTS.parent
SRC = MOBILE / "src/main/java/com/pilipala/marcomovie"


def main() -> None:
    json_jar = ensure_json_jar()
    sources = [
        SRC / "DanmuProvider.java",
        SRC / "DanmuSegmentCache.java",
        SRC / "MobileDanmuMatch.java",
        SRC / "MobileDanmuProvider.java",
        TESTS / "MobileDanmuProviderChecks.java",
    ]
    build = MOBILE / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="mobile-danmu-provider-", dir=build) as output:
        subprocess.run(
            [
                tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-Xlint:-options", "-cp", str(json_jar), "-d", output, *map(str, sources),
            ],
            check=True,
        )
        subprocess.run(
            [
                tool("java"), "-Dfile.encoding=UTF-8", "-cp", output + os.pathsep + str(json_jar),
                "com.pilipala.marcomovie.MobileDanmuProviderChecks",
            ],
            check=True,
            timeout=60,
        )


if __name__ == "__main__":
    main()
