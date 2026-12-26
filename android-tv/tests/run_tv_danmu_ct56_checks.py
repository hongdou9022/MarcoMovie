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


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    ref = parser.parse_args().compare_ref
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


if __name__ == "__main__":
    main()
