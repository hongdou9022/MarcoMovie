"""CT-81. Replay home callbacks and D-pad input with a small host-side View tree."""
from pathlib import Path
import argparse
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX
from run_tv_legacy_preferences_checks import BASE, ROOT, SRC, method


def between(text, start, end):
    pos = text.index(start)
    return text[pos:text.index(end, pos)]


def run(before):
    def source(name):
        path = SRC / (name + ".java")
        if before:
            return subprocess.check_output(["git", "show", BASE + ":" + path.relative_to(ROOT).as_posix()],
                                           cwd=ROOT, encoding="utf8")
        return path.read_text("utf8")

    home, activity, dock = source("HomeScreen"), source("MainActivity"), source("HomeDock")
    welcome = method(source("TvV17WelcomeHomeScreen"), "void show()")
    code = Path(__file__).with_name("HomeRemoteProbe.java.in").read_text("utf8")
    wire = method(home, "void wireNavigation(int firstRow)")
    load = method(home, "void loadHome()")
    timeout = load[load.index("loadHome watchdog timed out"):]
    guard = "if (!active() || token != request" if before else "if (!acceptsLibraryResult("
    timeout = between(timeout, guard, "\n                                    });")
    # Include the real guard, timeout body, retry action and UI part of loadHome;
    # stop before dispatching any work to an actual source.
    snippets = {
        "TIMEOUT": timeout,
        "LOAD": load[:load.index("final int reqGeneration")] + "}",
        "RETRY": between(home[home.index('"home-load-more",'):], "if (snapshot == null", "if (windowEnd()"),
        "WIRE": between(wire, "source.setNextFocusUpId", "for (int r = 0; r < filters.lines.size()")
                + between(wire, "int aboveGridId =", "if (personalHistory != null && personalFavorites != null)"),
        "HOME": "".join(method(home, name) for name in (
            "View selectedTab()", "View topTarget()", "void updateFilterToggle()", "static boolean navigationKey(")),
        "FAILURE": "" if before else (
            "long retryLibraryAtMs, LIBRARY_RETURN_RETRY_MS = 30000L;\n"
            + "boolean ensureCurrentLibrary(){return active();}\n"
            + method(home, "private boolean acceptsLibraryResult(")
            + method(home, "private void showLibraryRetry(").replace("android.os.SystemClock.elapsedRealtime()", "1L")
            + method(home, "private void showHomeFailure(")),
        "RESTORE": method(activity, "void restore(") + ("" if before else method(activity, "boolean hasUsableHomeFocus()")),
        "INPUT": between(method(activity, "public boolean dispatchKeyEvent(").split(
            "if (current != null && current.home) {")[-1], "\n", "int key = event.getKeyCode();"),
        "WELCOME": between(welcome, "if (a.current != null)", "int leftPad")
                   + welcome.split("a.body.addView(footer, new LinearLayout.LayoutParams(-1, -2));")[1][:-1],
        "DOCK": "".join(method(dock, sig) for sig in (
            "void returnToContent()", "boolean key(", "boolean contains(", "static int wrapHorizontalIndex(",
            "static final class HorizontalPress")).replace("android.os.SystemClock.uptimeMillis()", "1L"),
        "NAV": "static " + source("TvV17Navigation").split("import android.view.View;")[1],
    }
    for name, snippet in snippets.items():
        marker = "// " + name + "\n"
        assert code.count(marker) == 1, marker
        code = code.replace(marker, snippet + "\n")
    code = code.replace("android.view.", "")
    with tempfile.TemporaryDirectory(prefix="tv-remote-") as tmp:
        out = Path(tmp)
        java = out / "HomeRemoteProbe.java"
        java.write_text(code, encoding="utf8")
        jdk = resolve_jdk_bin()
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8", java], check=True)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", out, "HomeRemoteProbe",
                        "base" if before else "current"], check=True, timeout=15)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-base", action="store_true")
    if parser.parse_args().compare_base:
        run(True)
    run(False)
