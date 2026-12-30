"""CT-138. Run the mobile history queue and scoped preferences against a deferred disk."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, ensure_android_jar, resolve_jdk_bin
from java_dependencies import ensure_json_jar

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
SRC = TESTS.parent / "src/main/java/com/cloud/movie"
BASE = "98f57b6824a75e298d15dbb3a0f23b247cd76641"


def run(base):
    def source(name):
        path = SRC / (name + ".java")
        if base:
            return subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                           cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    activity = source("MainActivity")
    start = activity.index("    WatchHistory.Persistence historyPersistence()")
    end = activity.index("    private static final class CachedWatchHistory", start)
    host = (TESTS / "MobileHistoryPersistence.java.in").read_text("utf8")
    build = TESTS.parent / "build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="history-persistence-") as temp:
        out = Path(temp)
        (out / "Host.java").write_text(host.replace("// PERSISTENCE", activity[start:end]), "utf8")
        (out / "Build.java").write_text("""package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }""", "utf8")
        (out / "Looper.java").write_text("""package android.os;
public class Looper {
    static final Looper MAIN = new Looper();
    final Thread thread = Thread.currentThread();
    public static Looper getMainLooper() { return MAIN; }
    public Thread getThread() { return thread; }
}""", "utf8")
        for name in ("WatchHistory", "MobileScopedLibrary", "WorkerPreferences", "Prefs",
                     "TvLayoutPolicy", "LibraryWire", "MobileEpisodeScope"):
            (out / (name + ".java")).write_text(source(name), "utf8")
        cp = os.pathsep.join(map(str, (out, ensure_json_jar(), ensure_android_jar())))
        jdk = resolve_jdk_bin()
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-cp", cp, "-d", out, *out.glob("*.java")], check=True, timeout=45)
        command = [jdk / ("java" + SUFFIX), "-cp", cp, "com.cloud.movie.HistoryPersistenceChecks"]
        if base:
            result = subprocess.run(command, capture_output=True, encoding="utf8", timeout=30)
            failure = "AssertionError: memory=61500 restart=60000"
            if result.returncode == 0 or failure not in result.stderr:
                raise RuntimeError("Unexpected baseline result\n" + result.stdout + result.stderr)
            print("Reproduced", BASE[:8], failure, flush=True)
        else:
            subprocess.run(command, check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true", help="also require the original 1.5s rollback")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
