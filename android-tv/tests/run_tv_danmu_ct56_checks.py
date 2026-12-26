"""TV offline window, readability and HUD regression. HTTP fixtures bind to loopback only."""
import argparse
from pathlib import Path
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie/tv"
CORE = ["DanmuProvider.java", "DanmuSegmentCache.java", "DanmakuData.java", "DandanplayProvider.java"]

VIEW = """
package android.view;
public class View {
    public int y, height, top, bottom;
    public boolean visible;
    public View(int y, int height) { this.y = y; this.height = height; }
    public void getLocationInWindow(int[] p) { p[1] = y; }
    public int getHeight() { return height; }
    public boolean isShown() { return visible; }
    public int getPaddingTop() { return top; }
    public int getPaddingBottom() { return bottom; }
}
"""


def frames(work: Path, ref: str | None) -> None:
    """Compile the real View against Android, then run it with a virtual message queue."""
    from android_compile_support import compile_real_android_sources
    from run_wave2_android_wire_checks import EXTRA_RUNTIME_STUBS

    classes = compile_real_android_sources(work / "real", work / "support", [])
    stubs = dict(EXTRA_RUNTIME_STUBS)
    stubs["android/util/Log.java"] = """package android.util;
public class Log {
    public static boolean isLoggable(String tag, int level) { return false; }
}
"""
    view = stubs["android/view/View.java"]
    view = view.replace("package android.view;", """package android.view;
import com.cloud.movie.tv.TvDanmuFrameChecks;""")
    view = view.replace("public void invalidate() {}", """
    public void invalidate() { TvDanmuFrameChecks.invalidate(); }
    public void postInvalidateDelayed(long delay) { postDelayed(this::invalidate, delay); }
    public boolean postDelayed(Runnable r, long delay) { return TvDanmuFrameChecks.post(r, delay); }
    public boolean removeCallbacks(Runnable r) { return TvDanmuFrameChecks.remove(r); }
""")
    stubs["android/view/View.java"] = view.replace("public void postInvalidateOnAnimation() {}",
            "public void postInvalidateOnAnimation() { TvDanmuFrameChecks.animation(); }")
    sources = [TESTS / "TvDanmuFrameChecks.java"]
    for name, code in stubs.items():
        path = work / "stubs" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(code, encoding="utf-8")
        sources.append(path)
    runtime = work / "runtime"
    runtime.mkdir()
    javac = [tool("javac"), "-encoding", "UTF-8", "--release", "8",
             "-cp", os.pathsep.join(map(str, classes))]
    subprocess.run([*javac, "-d", runtime, *sources], check=True, timeout=60)
    java = [tool("java"), "-Dfile.encoding=UTF-8", "-cp"]
    cp = os.pathsep.join(map(str, [runtime, *classes]))
    main = "com.cloud.movie.tv.TvDanmuFrameChecks"
    if ref:
        source = work / "DanmakuView.java"
        relative = (SRC / source.name).relative_to(ROOT).as_posix()
        source.write_bytes(subprocess.check_output(["git", "show", f"{ref}:{relative}"], cwd=ROOT))
        old = work / "prior-view"
        old.mkdir()
        subprocess.run([*javac, "-d", old, source], check=True, timeout=60)
        subprocess.run([*java, str(old) + os.pathsep + cp, main, ref], check=True, timeout=30)
    subprocess.run([*java, cp, main], check=True, timeout=30)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    parser.add_argument("--frames", action="store_true",
                        help="Compile the Android TV app and replay paused seeks on the actual overlay")
    args = parser.parse_args()
    ref = args.compare_ref
    commit = None
    jar = ensure_json_jar()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct56-tv-", dir=build) as tmp:
        current = Path(tmp)
        view = current / "View.java"
        view.write_text(VIEW, encoding="utf-8")
        javac = [tool("javac"), "--release", "8", "-encoding", "UTF-8", "-cp", str(jar)]
        subprocess.run([*javac, "-d", current, *(SRC / name for name in CORE), view,
                        SRC / "TvDanmuViewport.java", TESTS / "TvDanmuCt56Checks.java"],
                       check=True, timeout=60)
        java = [tool("java"), "-Dfile.encoding=UTF-8", "-Djava.net.useSystemProxies=false", "-cp"]
        cp = os.pathsep.join([str(current), str(jar)])
        main_class = "com.cloud.movie.tv.TvDanmuCt56Checks"
        subprocess.run([*java, cp, main_class], check=True, timeout=60)
        if ref:
            commit = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                              ref + "^{commit}"], text=True, cwd=ROOT).strip()
            previous = current / "previous"
            previous.mkdir()
            for name in CORE:
                relative = (SRC / name).relative_to(ROOT).as_posix()
                (previous / name).write_bytes(subprocess.check_output(
                    ["git", "show", f"{commit}:{relative}"], cwd=ROOT))
            subprocess.run([*javac, "-d", previous, *previous.glob("*.java")], check=True, timeout=60)
            subprocess.run([*java, str(previous) + os.pathsep + cp, main_class, commit],
                           check=True, timeout=60)
        if args.frames:
            frames(current / "frames", commit)


if __name__ == "__main__":
    main()
