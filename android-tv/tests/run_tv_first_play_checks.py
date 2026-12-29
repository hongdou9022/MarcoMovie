"""CT-135 real Media3 + TV proxy checks against a synthetic loopback origin."""
import os
from pathlib import Path
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources
from run_tv_playback_diagnostics_checks import BUILD, JDK, STUBS, compile_java, mp4, run


def simulate(work, deps):
    stubs = dict(STUBS)
    stubs["android/net/TrafficStats"] = """package android.net;
public final class TrafficStats {
    public static void setThreadStatsTag(int tag) {}
    public static void clearThreadStatsTag() {}
}"""
    files = []
    for name, content in stubs.items():
        file = work / (name + ".java")
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(content, encoding="utf-8")
        files.append(file)
    host = work / "host"
    compile_java(host, deps, [*files, Path(__file__).with_name("TvFirstPlayChecks.java")])
    sample = work / "test.mp4"
    sample.write_bytes(mp4())
    # Each process opens the same sample twice before injecting any faults.
    for trial in range(1, 4):
        run(JDK / ("java" + SUFFIX), "-cp", os.pathsep.join(map(str, [host, *deps])),
            "com.cloud.movie.tv.TvFirstPlayChecks", sample, work / f"cold-{trial}")


if __name__ == "__main__":
    BUILD.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="ct135-") as tmp:
        work = Path(tmp)
        simulate(work, compile_real_android_sources(work / "product", work, []))
