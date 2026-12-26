"""Compile the mobile application and exercise real history selection with offline listings."""
from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin


if __name__ == "__main__":
    tests = Path(__file__).resolve().parent
    out = tests.parent / "build"
    out.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        folder = Path(tmp)
        runtime = compile_real_android_sources(folder / "classes", folder, [tests / "MobileHistoryStartupChecks.java"])
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, runtime)), "com.cloud.movie.MobileHistoryStartupChecks"], check=True)

        src = tests.parent / "src/main/java/com/cloud/movie"
        catalog = (src / "CatalogScreen.java").read_text("utf8")
        playback = (src / "PlaybackController.java").read_text("utf8")
        retry = catalog[catalog.index("    private static boolean recoveryCurrent("):
                        catalog.index("    static List<Cms.Video> historyCandidates(")]
        finish = catalog[catalog.index("    private static void finishHistoryLoading("):
                         catalog.index("    static void resumeHistoryFromAlternativeSources(")]
        failover = playback[playback.index("    static boolean tryHistoryCrossSourceFailover("):
                            playback.index("    static CrossSourceHistoryMerger.EpisodeResumeMatch lookupSavedBookmarkResult(")]
        fixture = (tests / "MobileHistoryFlow.java.in").read_text("utf8")
        flow = folder / "MobileHistoryFlow.java"
        flow.write_text(fixture.replace("/* RETRY */", retry).replace("/* FINISH */", finish)
                        .replace("/* FAILOVER */", failover).replace("MainActivity", "HistoryHost"), "utf8")
        subprocess.run([str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-cp",
                        os.pathsep.join(map(str, runtime)), "-d", str(folder), str(flow)], check=True)
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, [folder, *runtime])), "com.cloud.movie.MobileHistoryFlow"], check=True)

        # Run the full alternative lookup in a separate classpath with a controllable UI queue.
        lookup = folder / "lookup"
        lookup.mkdir()
        callbacks = catalog[catalog.index("    static final class AltHistoryHit"):
                            catalog.index("    static void playBookmark(")]
        fixture = (tests / "MobileHistoryLookup.java.in").read_text("utf8")
        test_file = lookup / "MobileHistoryLookup.java"
        test_file.write_text(fixture.replace("/* LOOKUP */", callbacks), "utf8")
        clock = lookup / "SystemClock.java"
        clock.write_text("package android.os; public class SystemClock { "
                         "public static long elapsedRealtime(){return 0L;} }", "utf8")
        subprocess.run([str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-cp",
                        os.pathsep.join(map(str, runtime)), "-d", str(lookup), str(test_file), str(clock)], check=True)
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, [lookup, *runtime])), "com.cloud.movie.MobileHistoryLookup"], check=True)
