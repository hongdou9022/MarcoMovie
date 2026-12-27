"""CT-106. Replay HomeScreen.resume and library work with a deterministic UI clock."""
import argparse
import subprocess
import tempfile
from pathlib import Path

from android_compile_support import SUFFIX, resolve_jdk_bin
from run_tv_legacy_preferences_checks import ROOT, SRC, method

BASE = "f584722cbd8c3c98b2517db572566e547a003956"


def run(before):
    path = SRC / "HomeScreen.java"
    home = (subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                    cwd=ROOT, encoding="utf8") if before else path.read_text("utf8"))
    harness = Path(__file__).with_name("HomeReturnProbe.java.in").read_text("utf8")
    # Keep resume (including history refresh and focus), deferred open, request dispatch,
    # watchdog, success and error callbacks intact. Views and the source run in memory.
    methods = [
        "void refreshHomeSilently()", "boolean active()", "boolean resume()", "void restoreFocus()", "void loadHome()",
        "private void replaceLoadWatchdog(", "private void showHomeFailure(",
        "private void scheduleAutoOpenSourceLibrary()", "private void triggerAutoOpenSourceLibraryNow()",
        "private void cancelPendingAutoOpenSourceLibrary()", "private void performOpenSourceLibrary()",
        "private void openSourceLibrary()", "private void offerSourceLibrary()",
        "private boolean isSourceLibrarySectionVisible()", "private static boolean isViewInside(",
        "private boolean shouldAutoExpandCurrentLibrary()", "static boolean shouldAutoExpandDeferredLibrary(",
        "static boolean canRenderCachedCategory(", "void updateMore()", "void updateEarlier()",
        "void updateFilterContinueButton()", "static final class Snapshot", "static final class State",
    ]
    if not before:
        methods.extend(["private boolean ensureCurrentLibrary()", "private boolean acceptsLibraryResult(", "private void releaseLoadingSite(",
                        "private boolean currentLibrary()", "private boolean retainedAction(",
                        "private boolean canResumeLibrary()", "private void showLibraryRetry("])
    start = home.index("if (snapshot == null" if before else "if (!active()) return;", home.index('"home-load-more",'))
    end = home.index("\n                        });", start)
    show = method(home, "void show()")
    bind = show.index("retainedAppearance = appearance();")
    code = harness.replace("// RETRY", home[start:end])
    code = code.replace("// RETAIN", show[bind:show.index("if (a.isTvDevice())", bind)])
    if not before:
        retry = "private static final long LIBRARY_RETURN_RETRY_MS"
        code = code.replace("// COOLDOWN", home[home.index(retry):home.index(";", home.index(retry)) + 1])
    code = code.replace("// METHODS", "\n".join(method(home, signature) for signature in methods))
    code = code.replace("android.os.SystemClock.", "Clock.").replace("android.view.ViewParent", "View")
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct106-") as folder:
        java = Path(folder) / "HomeReturnProbe.java"
        java.write_text(code, encoding="utf8")
        jdk = resolve_jdk_bin()
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-d", folder, java, SRC / "HomeSourceSwitchAnchor.java"], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", folder, "com.cloud.movie.tv.HomeReturnProbe",
                        "base" if before else "current"], check=True, timeout=15)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
