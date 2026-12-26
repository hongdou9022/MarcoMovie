"""CT46 TV bounded native-window sampling; memory fixtures only, no sockets or Android devices.

--compare-ref runs the same harness against a Git snapshot. Baseline output reports coverage;
new assertions remain enabled only for current production code. All timing is JVM runtime,
including JSON parsing of the in-memory loader response, and is not network or draw latency.
"""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie/tv"

RUNTIME_STUB = """
package com.cloud.movie.tv;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
final class TvDanmuRuntime {
    static long remaining(long deadline, DanmuProvider.CancellationToken token) throws IOException {
        token.throwIfCancelled();
        long ms = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (ms <= 0) throw new IOException("Fixture deadline expired");
        return ms;
    }
}
"""


def run(output: Path, json_jar: Path, ref: str | None) -> None:
    output.mkdir()
    sources = []
    for name in ("DanmuProvider", "DanmuSegmentCache", "TvDanmuTencent", "TvDanmuMatch", "TvDanmuProvider"):
        source = SRC / (name + ".java")
        if ref:
            relative = source.relative_to(ROOT).as_posix()
            source = output / source.name
            source.write_bytes(subprocess.check_output(["git", "show", f"{ref}:{relative}"], cwd=ROOT))
        sources.append(source)
    runtime = output / "TvDanmuRuntime.java"
    runtime.write_text(RUNTIME_STUB, encoding="utf-8")
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", str(json_jar),
                    "-d", str(output), str(runtime), *sources,
                    str(TESTS / "TvDanmuCt46Checks.java")], check=True)
    subprocess.run([tool("java"), "-Dfile.encoding=UTF-8", "-Dct46.baseline=" + str(bool(ref)).lower(),
                    "-cp", str(output) + os.pathsep + str(json_jar),
                    "com.cloud.movie.tv.TvDanmuCt46Checks"], check=True, timeout=45)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    args = parser.parse_args()
    json_jar = ensure_json_jar()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct46-native-", dir=build) as temporary:
        output = Path(temporary)
        run(output / "current", json_jar, None)
        if args.compare_ref:
            ref = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                           args.compare_ref + "^{commit}"], text=True, cwd=ROOT).strip()
            run(output / "baseline", json_jar, ref)


if __name__ == "__main__":
    main()
