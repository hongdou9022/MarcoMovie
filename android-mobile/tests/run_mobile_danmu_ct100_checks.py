"""Replay mobile full-lane collisions on the JVM, without media or external dependencies."""
from pathlib import Path
import argparse
import subprocess
import tempfile

from run_danmu_checks import ROOT, tool

TESTS = Path(__file__).resolve().parent
SOURCE = TESTS.parent / "src/main/java/com/cloud/movie"


def replay(ref=None):
    build = TESTS.parent / "build/ct100"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build) as tmp:
        sources = []
        for name in ("DanmuProvider.java", "DanmuSegmentCache.java"):
            source = SOURCE / name
            if ref:
                data = subprocess.check_output(
                    ["git", "show", f"{ref}:{source.relative_to(ROOT).as_posix()}"], cwd=ROOT)
                source = Path(tmp) / name
                source.write_bytes(data)
            sources.append(source)
        subprocess.run([tool("javac"), "-proc:none", "-encoding", "UTF-8", "--release", "8",
                        "-d", tmp, *sources, TESTS / "MobileDanmuCt100Checks.java"], check=True)
        print("CT100", ref or "current", flush=True)
        subprocess.run([tool("java"), "-Xmx64m", "-cp", tmp, "com.cloud.movie.MobileDanmuCt100Checks",
                        *(["--baseline"] if ref else [])], check=True, timeout=60)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="Also verify the pre-CT100 counterexamples at this Git ref")
    args = parser.parse_args()
    if args.compare_ref:
        replay(subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                        args.compare_ref + "^{commit}"], cwd=ROOT, text=True).strip())
    replay()
