"""CT-82. Exercise the mobile viewing writer, scoped edits and both login reads on a JVM."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, ensure_android_jar, resolve_jdk_bin
from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
MOBILE = ROOT / "android-mobile"
SRC = MOBILE / "src/main/java/com/cloud/movie"
BASE = "60587fa9fad05352db1307a186cf1fc9cf3661af"


def run(before):
    def source(name):
        path = SRC / (name + ".java")
        if before:
            return subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                           cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    lib = source("ViewingLibrary")
    activity = source("MainActivity")

    def section(start, end="\n    }"):
        i = lib.index("    " + start)
        j = lib.index(end, i)
        return lib[i:j] + (end if end == "\n    }" else "")

    # Include the actual constructor and generation checks, not just the projection body.
    writer = "\n".join([
        section("private final MainActivity a;", "    static boolean identityReady("),
        section("private String key(", "    private static Map<"),
        section("private static String cardKey("),
        section("private static boolean plainActive("),
        section("private void consume("),
        section("private static void sortProjectedCards(", "    private void notifyLibraryPage("),
    ])
    probe = (MOBILE / "tests/MobileLegacyPreferences.java.in").read_text("utf8")
    probe = probe.replace("// WRITER", writer)
    flag = next(line for line in source("WatchHistory").splitlines() if "static final String CORRUPTED_PREF" in line)
    probe = probe.replace("// CORRUPTION_FLAG", flag.strip())

    def lines(start, end):
        i = activity.index(start)
        return activity[i:activity.index(end, i)]

    assert "ViewingLibrary.foreground(this);" in activity and "getSharedPreferences(String" not in activity
    probe = probe.replace("// INSTALL", lines("prefs = MobileScopedLibrary.wrap(", "\n"))
    probe = probe.replace("// SCALE", lines("void showOnboarding(", "final OnboardingFinishCoordinator")
                          .split("cancelActiveTransition();", 1)[1].strip())
    probe = probe.replace("// HISTORY", lines("java.util.List<WatchHistory.Entry> watchHistory()",
                                             "if (prefCorrupted)").split("emptyList();")[-1].strip())
    with tempfile.TemporaryDirectory(dir=ROOT, prefix="mobile-legacy-") as temp:
        out = Path(temp)
        (out / "Probe.java").write_text(probe, "utf8")
        (out / "Build.java").write_text("""
package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }
""", "utf8")
        (out / "Looper.java").write_text("""
package android.os;
public class Looper {
    private static final Looper MAIN = new Looper();
    private final Thread thread = Thread.currentThread();
    public static Looper getMainLooper(){return MAIN;}
    public Thread getThread(){return thread;}
}
""", "utf8")
        for name in ("WorkerPreferences", "LibraryWire", "MobileEpisodeScope", "ManagedResumeBindings",
                     "MobileScopedLibrary", "Prefs", "TvLayoutPolicy"):
            (out / (name + ".java")).write_text(source(name), "utf8")
        if not before:
            (out / "MobileHistoryProjection.java").write_text(source("MobileHistoryProjection"), "utf8")
        jdk = resolve_jdk_bin()
        cp = os.pathsep.join(map(str, (out, ensure_json_jar(), ensure_android_jar())))
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-cp", cp, "-d", out, *out.glob("*.java")], check=True, timeout=45)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", cp, "com.cloud.movie.ViewingLibrary",
                        "base" if before else "current"], check=True, timeout=45)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also exercise the original CT-82 revision")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
