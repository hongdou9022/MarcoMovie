"""Replay synthetic mobile comments on loopback. Use --compare-ref for the same inputs on Git."""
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

# Only Android geometry is simulated. The insets, decoder, HTTP client and layout are real.
VIEW = """
package android.view;
public class View {
    public int y, h, pad;
    public boolean shown = true;
    public float translation;
    public View(int top, int height) { y = top; h = height; }
    public int getHeight() { return h; }
    public void getLocationInWindow(int[] xy) { xy[1] = y + Math.round(translation); }
    public float getTranslationY() { return translation; }
    public int getPaddingTop() { return 0; }
    public int getPaddingBottom() { return pad; }
    public boolean isShown() { return shown; }
}
"""


def run() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    opt = parser.parse_args()
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    jar = ensure_json_jar()
    with tempfile.TemporaryDirectory(dir=build, prefix="ct56-") as tmp:
        out = Path(tmp)
        view = out / "View.java"
        view.write_text(VIEW, encoding="utf-8")
        core = [SRC / (name + ".java") for name in (
            "DanmakuData", "DandanplayProvider", "DanmuProvider", "DanmuSegmentCache")]
        compile_java = [tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", str(jar)]
        subprocess.run([*compile_java, "-d", out, *core, view, SRC / "DanmuColors.java",
                        SRC / "DanmuViewport.java", TESTS / "MobileDanmuCt56Checks.java"],
                       check=True, timeout=60)
        cp = os.pathsep.join(map(str, [out, jar]))
        command = [tool("java"), "-Dfile.encoding=UTF-8", "-Djava.net.useSystemProxies=false"]
        suite = "com.cloud.movie.MobileDanmuCt56Checks"
        subprocess.run([*command, "-cp", cp, suite], check=True, timeout=60)
        if opt.compare_ref:
            ref = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                           opt.compare_ref + "^{commit}"], cwd=ROOT, text=True).strip()
            base = out / "baseline"
            base.mkdir()
            for src in core:
                path = src.relative_to(ROOT).as_posix()
                (base / src.name).write_bytes(subprocess.check_output(["git", "show", f"{ref}:{path}"], cwd=ROOT))
            subprocess.run([*compile_java, "-d", base, *base.glob("*.java")], check=True, timeout=60)
            subprocess.run([*command, "-cp", str(base) + os.pathsep + cp, suite, ref],
                           check=True, timeout=60)


if __name__ == "__main__":
    run()
