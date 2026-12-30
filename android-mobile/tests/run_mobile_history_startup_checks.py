"""Compile the mobile application and exercise real history selection with offline listings."""
from pathlib import Path
import os
import re
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin


def recovery_path(code, qualifier):
    start = re.search(r"if \(rejected\s+&& MobileCmsRenewal\.start\(", code).start()
    stop = re.search(r"if \(!unavailable\s+&& " + re.escape(qualifier) +
                     r"shouldProbeIsoOnPlaybackError\(", code[start:]).start()
    return code[start:start + stop]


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
        library = (src / "ViewingLibrary.java").read_text("utf8")
        guard = library[library.index("    static boolean compatibleCloudMetadata("):
                        library.index("    static void bindConfirmed(")]
        fixture = fixture.replace("class ViewingLibrary {", "class ViewingLibrary {\n" + guard)
        test_file = lookup / "MobileHistoryLookup.java"
        test_file.write_text(fixture.replace("/* LOOKUP */", callbacks), "utf8")
        # The real NetdiskStore has activity-to-Context calls even for an offline fixture.
        context = lookup / "Context.java"
        context.write_text("package android.content; public class Context {}", "utf8")
        clock = lookup / "SystemClock.java"
        clock.write_text("package android.os; public class SystemClock { "
                         "public static long elapsedRealtime(){return 0L;} }", "utf8")
        subprocess.run([str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-cp",
                        os.pathsep.join(map(str, runtime)), "-d", str(lookup), str(test_file), str(clock), str(context)], check=True)
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, [lookup, *runtime])), "com.cloud.movie.MobileHistoryLookup"], check=True)

        # Exercise the actual listener dispatch, network refresh and both manual line actions.
        cms = folder / "cms"
        cms.mkdir()
        watch = (src / "MobileWatchPage.java").read_text("utf8")
        controls = (src / "PlaybackControls.java").read_text("utf8")
        inline = (src / "MobileInlinePlayer.java").read_text("utf8")
        choice = controls.index("HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(")
        end = "a.changeEpisode(site, video, line, targetEp, resumePos);"
        fixture = (tests / "MobileCmsFlow.java.in").read_text("utf8")
        for marker, body in {
            "HANDOFF": playback[playback.index("    static void resolveWithinRequest("):
                                playback.index("        if (a.historyRecovery != null && !a.historyRecovery.followLine")],
            "WATCH": watch[watch.index("    private void switchLine("):watch.index("    private void redrawEpisodes(")],
            "CONTROLS": controls[controls.rindex("int resumePos = 0;", 0, choice):controls.index(end, choice) + len(end)],
            "SESSION": playback[playback.index("    static boolean isFullscreenSessionActive("):
                                playback.index("    /**", playback.index("    static boolean isFullscreenSessionActive("))],
            "INLINE": recovery_path(inline, "PlaybackController."),
            "FULL": recovery_path(playback, ""),
        }.items():
            fixture = fixture.replace("/* " + marker + " */", body)
        test_file = cms / "MobileCmsFlow.java"
        test_file.write_text(fixture, "utf8")
        clock = cms / "SystemClock.java"
        clock.write_text("package android.os; public class SystemClock { public static long now;"
                         "public static long elapsedRealtime(){return now;} }", "utf8")
        subprocess.run([str(resolve_jdk_bin() / ("javac" + SUFFIX)), "-encoding", "UTF-8", "-cp",
                        os.pathsep.join(map(str, runtime)), "-d", str(cms), str(test_file), str(clock),
                        str(src / "MobileCmsRenewal.java")], check=True)
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, [cms, *runtime])), "com.cloud.movie.MobileCmsFlow"], check=True)
