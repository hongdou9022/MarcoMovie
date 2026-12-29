"""CT-133. Replay the TV home input, frame, request and layout callbacks on one JVM thread."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX
from java_dependencies import ensure_json_jar
from run_tv_home_remote_checks import between
from run_tv_legacy_preferences_checks import ROOT, SRC, method

BASE = "f6635013845097929be28fc9e944f85493c6cdd8"


def run(before):
    def source(name):
        path = SRC / (name + ".java")
        if not before:
            return path.read_text("utf8")
        return subprocess.check_output(
            ["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
            cwd=ROOT, encoding="utf8")

    home, main, dock, cms = map(source, ("HomeScreen", "MainActivity", "HomeDock", "Cms"))
    methods = (
        "static final class State", "static final class Snapshot", "List<VideoFilters.Definition> filterDefinitions()",
        "void appendCards(", "void cancelGrid()", "int windowEnd()", "int windowSize()",
        "void horizontal(", "void wireNavigation()", "void wireNavigation(int firstRow)",
        "void wireGridRowsFrom(", "View selectedTab()", "View topTarget()", "static boolean navigationKey(",
        "boolean hasPendingVideoFocus(", "void resolvePendingFocus(", "void updateEarlier()",
        "void updateMore()", "void updateFilterContinueButton()", "private int focusedLibraryRowIndex()",
        "private void resumePausedGridIfNeeded()", "private boolean flushNextGridRowForFocus()",
        "static boolean shouldPauseIncrementalGridAppend(", "boolean renderedWindowComplete()",
        "private boolean isShelfVerticallyVisible(", "private int[] computeStripVisibleRange(",
        "private void collectVisibleRegisteredShelfPosters()", "private void resumeVisibleMissingPosters(",
        "private static final class RegisteredShelf", "static final class PosterBackfillState",
        "boolean isNavigating()", "static boolean isHomeNavigating(",
        "void enqueuePostNavigationUi(" if before else "boolean enqueuePostNavigationUi(",
        "private void flushPostNavigationUiTasks()", "private boolean acceptsLibraryResult(",
    )
    # Keep both scheduling hops, including the handler work after postOnAnimation.
    # A synthetic clock cuts the card batch at a reproducible item boundary.
    landing = source("TvV17WelcomeHomeScreen")
    welcome = method(landing, "void show()")
    category = method(home, "void loadCategory(boolean first)")
    snippets = {
        "HOME": "\n".join(method(home, sig) for sig in methods).replace("System.nanoTime()", "clock"),
        "ACTIVITY": "".join(method(main, sig) for sig in (
            "void restore(", "boolean hasUsableHomeFocus()", "private void openStartupHomeIfResumed()",
            "static boolean shouldDeferColdStartupTaskWithActivity(", "boolean tryClaimColdStartupTaskSlot(",
            "long nextColdStartupRetryDelayMs(", "void markUserInteraction()")),
        "RESUME_WARMUP": "" if before else between(
            main, "private boolean holdTvPhoneticWarmup()", "void ensurePhoneticInitialized()"),
        "PHONETIC": between(main, "final Runnable deferredPhonetic =", "\n        } else {"),
        "DELAYS": between(main, "static final long TV_PHONETIC_INITIAL_DELAY_MS", "volatile long lastCold"),
        "WELCOME": between(welcome, "if (a.current != null)", "int leftPad")
                   + welcome.split("a.body.addView(footer, new LinearLayout.LayoutParams(-1, -2));")[1][:-1],
        "WELCOME_KEY": between(landing, "pill.setOnKeyListener(", "return pill;"),
        "KEY": between(method(main, "public boolean dispatchKeyEvent(").split(
            "if (current != null && current.home) {")[-1], "\n", "int key = event.getKeyCode();"),
        "DOCK": "".join(method(dock, sig) for sig in ("boolean key(", "boolean contains(", "void revealTopBarFromUp()",
            "static int wrapHorizontalIndex(", "static final class HorizontalPress", "void returnToContent()"))
            .replace("android.os.SystemClock.uptimeMillis()", "now"),
        "NAV": "static " + source("TvV17Navigation").split("import android.view.View;")[1],
        "CMS": "".join(method(cms, "public static final class " + name)
                        for name in ("Category", "Video", "Listing")),
        "RECOMMENDATIONS": between(method(home, "void choose(String category, boolean user)"),
                                  "} else if (category.isEmpty()) {", "drawGrid(false);").split("{", 1)[1],
        "PAGE_BEGIN": between(category, "final Runnable applyLoadedPage =", "int previous ="),
        "PAGE": between(category, "if (!first\n", "\n                                        });"),
    }
    if not before:
        for trigger in ("void presentRoot(", "protected void onResume()"):
            assert "resumeTvPhoneticWarmup();" in method(main, trigger)
        assert "ensurePhoneticInitialized();" in method(main, "void openSearch(String initial)")
    code = Path(__file__).with_name("HomeInputProbe.java.in").read_text("utf8")
    if before:
        # The previous release has no parked warmup. Only exercise this additional lifecycle
        # on the current production implementation; the startup/navigation replay is shared.
        code = (code[:code.index("    static void parkedWarmup()")]
                + code[code.index("    static void posters()"):])
        code = code.replace("        if (!before) parkedWarmup();", "")
    for key, snippet in snippets.items():
        assert code.count("// " + key + "\n") == 1, key
        code = code.replace("// " + key + "\n", snippet + "\n")
    code = code.replace("android.view.", "").replace("android.graphics.", "").replace("android.util.Log.d", "log")
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    jar = ensure_json_jar()
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(dir=build, prefix="ct133-") as folder:
        path = Path(folder) / "HomeInputProbe.java"
        path.write_text(code, encoding="utf8")
        filters = Path(folder) / "VideoFilters.java"
        filters.write_text(source("VideoFilters"), encoding="utf8")
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-cp", jar, "-d", folder, path, filters], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", folder + os.pathsep + str(jar),
                        "com.cloud.movie.tv.HomeScreen", "base" if before else "current"],
                       check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
