"""Replay phone/tablet source, matching, provider and layout offline, optionally on a Git snapshot."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie"


def replay(build: Path, jar: Path, ref: str | None) -> None:
    with tempfile.TemporaryDirectory(dir=build, prefix="ct46-") as tmp:
        out = Path(tmp)
        # Only replace the Android JS VM deadline helper. The source parser uses the real JVM JSON.
        runtime = out / "MobileDanmuRuntime.java"
        runtime.write_text("""
package com.cloud.movie;
final class MobileDanmuRuntime {
    static long remaining(long deadline, DanmuProvider.CancellationToken token) throws java.io.IOException {
        token.throwIfCancelled();
        long ms = (deadline - System.nanoTime()) / 1000000;
        if (ms <= 0) throw new java.io.IOException("Fixture deadline expired");
        return ms;
    }
}
""", encoding="utf-8")
        files = [runtime, TESTS / "MobileDanmuCt46Checks.java"]
        for name in ("DanmuProvider", "DanmuSegmentCache", "MobileDanmuTencent", "MobileDanmuMatch",
                     "MobileDanmuProvider"):
            source = SRC / (name + ".java")
            if ref:
                relative = source.relative_to(ROOT).as_posix()
                source = out / source.name
                source.write_bytes(subprocess.check_output(["git", "show", f"{ref}:{relative}"], cwd=ROOT))
            files.append(source)
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", str(jar),
                        "-d", out, *files], check=True, timeout=45)
        print("CT46 MOBILE", ref or "working tree", flush=True)
        subprocess.run([tool("java"), "-Dfile.encoding=UTF-8", "-Dct46.baseline=" + str(bool(ref)).lower(),
                        "-cp", str(out) + os.pathsep + str(jar), "com.cloud.movie.MobileDanmuCt46Checks"],
                       check=True, timeout=60)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    args = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    jar = ensure_json_jar()
    replay(build, jar, None)
    if args.compare_ref:
        ref = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                       args.compare_ref + "^{commit}"], text=True, cwd=ROOT).strip()
        replay(build, jar, ref)
