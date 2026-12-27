"""Exercise TV startup against the production Java classes and a synthetic 23-site catalog."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin


if __name__ == "__main__":
    tests = Path(__file__).resolve().parent
    out = tests.parent / "build"
    out.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=out) as folder:
        work = Path(folder)
        cp = compile_real_android_sources(work / "classes", work, [tests / "TvHistoryStartupChecks.java"])
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, cp)), "com.cloud.movie.tv.TvHistoryStartupChecks"], check=True)

        # Link actual catalog callbacks and terminal failure UI to a deterministic event loop.
        src = tests.parent / "src/main/java/com/cloud/movie/tv"
        catalog = (src / "CatalogScreen.java").read_text("utf8")
        controller = (src / "PlaybackController.java").read_text("utf8")
        history = catalog[catalog.index("    private interface HistoryDetailResult"):
                          catalog.index("    static void playBookmark(")]
        failure = controller[controller.index("    static void failInPlaceSwitch("):
                             controller.index("    static void clearPendingHistoryMigration(")]
        # Exercise the same CMS renewal, matchers and timeout callback with a controllable source.
        renewal = "".join(controller[controller.index(start):controller.index(end)] for start, end in [
            ("    static boolean matchesHistoryFallbackBookmark(", "    private static boolean tryHistoryCrossSourceFailover("),
            ("    static boolean isQrOrAuthPromptLine(", "    static boolean isGoProxyLineName("),
            ("    private static boolean directCmsStream(", "    private static void triggerFreshOriginalLineReResolve("),
            ("    static final class FreshOriginalTarget {", "    private static Cms.Episode findMatchingEpisode("),
        ])
        fixture = (tests / "TvHistoryFlow.java.in").read_text("utf8").replace("/* RENEWAL */", renewal)
        switcher = (src / "TvInPlayerSourceSwitcher.java").read_text("utf8")
        manual = switcher[switcher.index("    private static int currentResumePos("):
                          switcher.index("    private static void warmSourcesInBackground(")]
        resolution = (switcher[switcher.index("    static final class TargetResolution"):
                               switcher.index("    private static final AtomicInteger DIALOG_GENERATION")]
                      + switcher[switcher.index("    static TargetResolution resolveInPlaceSourceTarget("):
                                 switcher.index("    static Button buildMiniSwitchButton(")])
        fixture = fixture.replace("/* MANUAL */", resolution + manual)
        library = (src / "ViewingLibrary.java").read_text("utf8")
        guard = library[library.index("    static boolean compatibleCloudMetadata("):
                        library.index("    static void bindConfirmed(")]
        fixture = fixture.replace("class ViewingLibrary {", "class ViewingLibrary {\n" + guard)
        flow = work / "TvHistoryFlow.java"
        flow.write_text(fixture.replace("/* HISTORY */", history).replace("/* FAILURE */", failure), "utf8")
        clock = work / "SystemClock.java"
        clock.write_text("package android.os; public class SystemClock { "
                         "public static long elapsedRealtime(){return 0L;} }", "utf8")
        javac = str(resolve_jdk_bin() / ("javac" + SUFFIX))
        subprocess.run([javac, "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, cp)),
                        "-d", str(work), str(flow), str(clock), str(src / "TvHistoryResumeRecovery.java")],
                       check=True)
        subprocess.run([str(resolve_jdk_bin() / ("java" + SUFFIX)), "-cp",
                        os.pathsep.join(map(str, [work, *cp])), "com.cloud.movie.tv.TvHistoryFlow"], check=True)
