"""Compile real mobile sources and check metadata language with synthetic profiles only."""
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
TESTS = Path(__file__).resolve().parent


def main():
    with tempfile.TemporaryDirectory(prefix="mobile-library-metadata-", dir=TESTS.parent / "build") as temp:
        work = Path(temp)
        cp = compile_real_android_sources(
            classes_dir=work / "classes", work_dir=work,
            test_sources=[TESTS / "MobileLibraryMetadataChecks.java",
                          TESTS / "MobileStrictTmdbChecks.java",
                          TESTS / "MobileScopedFavoriteChecks.java"])
        for check in ("MobileLibraryMetadataChecks", "MobileStrictTmdbChecks", "MobileScopedFavoriteChecks"):
            subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)),
                            "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, cp)),
                            "com.cloud.movie." + check], cwd=ROOT, check=True, timeout=45)


if __name__ == "__main__":
    (TESTS.parent / "build").mkdir(exist_ok=True)
    main()
