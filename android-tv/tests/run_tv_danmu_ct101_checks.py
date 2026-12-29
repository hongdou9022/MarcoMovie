"""Replay TV pin contention and CT-136 programme samples through the real overlay."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import compile_real_android_sources
from run_danmu_checks import tool
from run_wave2_android_wire_checks import EXTRA_RUNTIME_STUBS

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie/tv"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    baseline = parser.add_mutually_exclusive_group()
    baseline.add_argument("--compare-ref", help="Compare the layout engine against CT-101's starting commit")
    baseline.add_argument("--clock-ref", help="Report CT-136 timing against the pre-fix overlay and cache")
    args = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct101-") as temp:
        work = Path(temp)
        classes = compile_real_android_sources(work / "real", work / "support", [])
        javac = [tool("javac"), "--release", "8", "-encoding", "UTF-8",
                 "-cp", os.pathsep.join(map(str, classes))]
        stubs = dict(EXTRA_RUNTIME_STUBS)
        stubs["android/util/Log.java"] = """package android.util;
public class Log {
    public static boolean isLoggable(String tag, int level) { return false; }
}"""
        # Drive each paused frame manually. The CT-56 suite checks the message queue.
        view = "android/view/View.java"
        stubs[view] = stubs[view].replace("public void invalidate() {}", """
    public void invalidate() {}
    public android.view.Display getDisplay() { return null; }
    public void getLocationInWindow(int[] xy) { getLocationOnScreen(xy); }
    public boolean postDelayed(Runnable r, long ms) { return false; }
    public boolean removeCallbacks(Runnable r) { return false; }
""")
        # CT-136 keeps only widths and timestamps. All other checks use the original Paint stub.
        paint = "android/graphics/Paint.java"
        stubs[paint] = stubs[paint].replace("public float measureText(String text) {", """
    public java.util.Map<String, Float> widths;
    public float measureText(String text) {
        if (widths != null) return widths.get(text);
""")
        sources = [SRC / "TvDanmuViewport.java", TESTS / "TvDanmuCt101Checks.java",
                   TESTS / "TvDanmuCt136Checks.java"]
        for name, code in stubs.items():
            path = work / "stubs" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(code, encoding="utf-8")
            sources.append(path)
        runtime = work / "runtime"
        runtime.mkdir()
        subprocess.run([*javac, "-d", runtime, *sources], check=True)
        cp = os.pathsep.join(map(str, [runtime, *classes]))
        java = [tool("java"), "-Xmx64m", "-Dfile.encoding=UTF-8", "-cp"]
        main_class = "com.cloud.movie.tv.TvDanmuCt101Checks"
        capture = ["com.cloud.movie.tv.TvDanmuCt136Checks", TESTS / "fixtures/ct136-tv.json"]
        compare = args.compare_ref or args.clock_ref
        if compare:
            ref = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                           compare + "^{commit}"], text=True, cwd=ROOT).strip()
            original = work / "original"
            original.mkdir()
            # The overlay and cache share the display-type and playing-window APIs.
            for name in ("DanmuSegmentCache.java", "DanmakuView.java"):
                path = (SRC / name).relative_to(ROOT).as_posix()
                (original / name).write_bytes(subprocess.check_output(["git", "show", f"{ref}:{path}"], cwd=ROOT))
            subprocess.run([*javac, "-d", original, *original.glob("*.java")], check=True)
            prior = capture if args.clock_ref else [main_class]
            subprocess.run([*java, str(original) + os.pathsep + cp, *prior, ref],
                           check=True, timeout=60)
        subprocess.run([*java, cp, main_class], check=True, timeout=60)
        subprocess.run([*java, cp, *capture], check=True, timeout=60)


if __name__ == "__main__":
    main()
