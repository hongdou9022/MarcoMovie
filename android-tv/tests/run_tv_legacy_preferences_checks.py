"""CT-81. Run the TV projection with the Android 6/7 and 8+ preference lock orders."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import ensure_android_jar, resolve_jdk_bin, SUFFIX
from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-tv/src/main/java/com/cloud/movie/tv"
BASE = "569e21be752ef074f39b4a09154e596fc59059f6"


def method(code, signature):
    start = code.index("    " + signature)
    return code[start:code.index("\n    }", start) + 6]


def run(before):
    def source(name):
        path = SRC / (name + ".java")
        if before:
            return subprocess.check_output(
                ["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    library = source("ViewingLibrary")
    # Real transaction, including its synchronized scope, sample cleanup and final persist.
    projection = library[library.index("    private void sortProjectedCards("):
                         library.index("    private void notifyLibraryPage(")]
    projection += library[library.index("    private String key("):
                          library.index("    private static Map<", library.index("    private String key("))]
    projection += method(library, "private static boolean plainActive(")
    projection += method(library, "private boolean projectHidden(")
    probe = (ROOT / "android-tv/tests/LegacyPreferencesProbe.java.in").read_text("utf8")
    probe = probe.replace("// PROJECT", projection).replace(
        "// ACCESSOR", method(source("MainActivity"), "public SharedPreferences getSharedPreferences("))
    assert "raw=a.getSharedPreferences(Prefs.FILE,0);" in "".join(library.split())
    assert "ViewingLibrary.foreground(this);" in source("MainActivity")
    probe = probe.replace("// FOCUS", method(source("FocusMotion"), "static boolean isReducedMotion("))
    files = ["WorkerPreferences", "LibraryWire", "TvSourceEdition", "TvManagedResumeBindings",
             "TvScopedLibrary"]
    if not before:
        files.extend(["TvLibraryPreferences", "TvHistoryProjection"])
    with tempfile.TemporaryDirectory(prefix="tv-legacy-") as temp:
        out = Path(temp)
        cp = os.pathsep.join(map(str, [out, ensure_json_jar(), ensure_android_jar()]))
        (out / "LegacyPreferencesProbe.java").write_text(probe, "utf8")
        (out / "Looper.java").write_text("""
package android.os;
public class Looper {
    static final Looper MAIN=new Looper();
    final Thread thread=Thread.currentThread();
    public static Looper getMainLooper(){return MAIN;}
    public Thread getThread(){return thread;}
}
""", "utf8")
        for name in files:
            (out / (name + ".java")).write_text(source(name), "utf8")
        jdk = resolve_jdk_bin()
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-cp", cp, "-d", out, *out.glob("*.java")], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", cp, "com.cloud.movie.tv.ViewingLibrary",
                        "base" if before else "current"], check=True, timeout=35)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also run the CT-81 starting commit")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
