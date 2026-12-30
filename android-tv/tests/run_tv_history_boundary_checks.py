"""CT-135. Run the TV playback history queue against controlled preferences writes."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import ensure_android_jar
from java_dependencies import ensure_json_jar
from run_tv_playback_ui_checks import ROOT, SRC, between, method


def run(ref=None):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    activity, controller, history = map(read, ("MainActivity", "PlaybackController", "WatchHistory"))
    exit_path = method(controller, "static void releasePlayer(MainActivity a, boolean preserveDanmuScope)")
    assert exit_path.index("savePlaybackHistory(a, true);") < exit_path.index("detachPlayer(a);")
    assert "WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot, force, seek);" in controller
    # Keep the real executor, entry reader/writer and upsert transaction. Omit unrelated
    # migration and display matching, which depend on the full catalog.
    queue = (history[:history.index("    interface RestoreCallback")]
             + between(history, "    static boolean isValidEntry(", "    static Future<String> enqueueUpsertAndMigrate(")
             + between(history, "    static boolean isMalformed(", "    static String upsertAndMigrate(")
             + "}\n")
    cases = Path(__file__).with_name("TvHistoryBoundaryChecks.java.in").read_text("utf8")
    cases = (cases.replace("// ACCESSOR", method(activity, "public SharedPreferences getSharedPreferences("))
             .replace("// HISTORY", method(activity, "WatchHistory.Persistence historyPersistence(")))
    files = {name: read(name) for name in ("WorkerPreferences", "TvScopedLibrary",
                                          "TvLibraryPreferences", "LibraryWire", "TvSourceEdition")}
    files.update(WatchHistory=queue, TvHistoryBoundaryChecks=cases, Looper="""
package android.os;
public final class Looper {
    private static final Looper MAIN=new Looper();
    private final Thread main=Thread.currentThread();
    public static Looper getMainLooper(){return MAIN;}
    public Thread getThread(){return main;}
}
""")
    print(ref or "working tree", flush=True)
    with tempfile.TemporaryDirectory(prefix="tv-history-boundary-") as temp:
        out = Path(temp)
        cp = os.pathsep.join(map(str, (out, ensure_json_jar(), ensure_android_jar())))
        for name, body in files.items():
            (out / (name + ".java")).write_text(body, "utf8")
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8",
                        "-cp", cp, "-d", out, *out.glob("*.java")], check=True)
        subprocess.run(["java", "-cp", cp, "com.cloud.movie.tv.TvHistoryBoundaryChecks",
                        str(bool(ref))], check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also reproduce the unflushed exit at 91ec78c1")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref)
    run()
