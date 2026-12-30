"""CT-103. Exercise real TV favorite taps against a stalled library writer, without a device."""
import argparse
import os
import re
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, ensure_android_jar, resolve_jdk_bin
from java_dependencies import ensure_json_jar

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie/tv"
BASE = "1348bd7f71736291e949172a86cc325a27c763b3"


def section(code, start, stop):
    pos = code.index(start)
    return code[pos:code.index(stop, pos)]


def run(before, extend=None):
    def read(name):
        path = SRC / (name + ".java")
        if before:
            return subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                           cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    detail, lib, sites = map(read, ("DetailScreen", "ViewingLibrary", "CloudTvManagedSites"))
    # Keep the actual click listener, account guard, scoped edit and outbox. Only model the
    # Android boundary, unrelated history inputs and the network scheduler.
    request = re.search(r"JSONObject info\s*=\s*request\([^;]+;\s*(?=negotiate\()", lib)
    assert request
    catch = list(re.finditer(r"\}\s*catch\s*\(Exception err\)\s*\{", lib))[-1]
    methods = [
        section(lib, "    private String sampleKey(", "    static void userSeek("),
        section(lib, "    private final MainActivity a;", "    private void stampSource("),
        section(lib, "    private String editionOption(", "    private String playbackEdition("),
        section(lib, "    private static JSONObject sampleRow(", "    private long remoteSeekDelay("),
        section(lib, "    static void afterHistory(", "    // UI confirmations"),
        section(lib, "    static TvScopedFavorite favoriteScope(", "    static boolean recoverFavorite("),
        section(lib, "    static void readFavorite(", "    // Local SQLite reads"),
        section(lib, "    private static final class Rejected ", "    private void open()"),
        # The first capability check always returns a synthetic 503. Exercise the original
        # dispatch guard, request, failure, and retry code without a SQLite file or network.
        section(lib, "    private void run(boolean needRead)", "            retireLegacyTicks();"),
        request.group(),
        lib[catch.start():lib.rindex("\n}")],
    ]
    adapters = (TESTS / "TvScopedFavoriteChecks.java").read_text("utf8")
    source = ((TESTS / "TvFavoriteLockProbe.java.in").read_text("utf8")
              .replace("// BIND", section(detail, "    static void toggleFavorite(", "    static Button glassNavButton("))
              .replace("// BUTTON_PRESS", "" if before else
                       "DetailScreen.toggleFavorite(a, a.site, a.video, button, v -> {throw new AssertionError();});")
              .replace("// LIBRARY", "\n".join(methods))
              .replace("// MANAGED", section(sites, "final class CloudTvManagedSites", "    // Only a website") + "}")
              .replace("// CURSORS", section(adapters, "class Cursor ", "class SharedPreferences "))
              .replace("// DIALOG", adapters[adapters.index("class TvSourceEditor "):]
                       .replace("void show() {}", "static int shows; void show() {shows++;}")))
    files = ["Favorites", "TvScopedFavorite", "TvScopedLibrary", "WorkerPreferences",
             "TvLibraryPreferences", "TvSearchContext", "LibraryWire"]
    main = "TvFavoriteLockProbe"
    if extend:
        source, main = extend(source)
    with tempfile.TemporaryDirectory(prefix="tv-favorite-") as folder:
        out = Path(folder)
        for name in files:
            (out / (name + ".java")).write_text(read(name).replace("import android.database.Cursor;", "")
                                                .replace("import android.database.sqlite.SQLiteDatabase;", ""), "utf8")
        (out / "TvFavoriteLockProbe.java").write_text(source, "utf8")
        (out / "Looper.java").write_text("""package android.os;
public class Looper {
    static final Looper MAIN = new Looper();
    final Thread thread = Thread.currentThread();
    public static Looper getMainLooper() { return MAIN; }
    public Thread getThread() { return thread; }
}""", "utf8")
        cp = os.pathsep.join(map(str, (out, ensure_json_jar(), ensure_android_jar())))
        bin_dir = resolve_jdk_bin()
        subprocess.run([bin_dir / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-cp", cp, "-d", out, *out.glob("*.java")], check=True)
        subprocess.run([bin_dir / ("java" + SUFFIX), "-cp", cp, "com.cloud.movie.tv." + main,
                        "base" if before else "current"], check=True, cwd=out, timeout=45)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
