"""CT-128. Execute TV page callbacks on a deterministic JVM queue, with no Android or network."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, between, method, page_owner


def run(ref):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    pc, movie = read("PlaybackController"), read("MoviePlayer")
    host = Path(__file__).with_name("TvPlayerPageProbe.java.in").read_text("utf8")
    helpers, capture = page_owner(pc)
    error = "private static final class PlayerErrorHandler"
    sources = {"PlaybackFailure": read("PlaybackFailure")}
    if error in pc:
        helpers += method(pc, error)
        sources["TvPlaybackErrorPolicy"] = read("TvPlaybackErrorPolicy")
        sources["TvPlaybackErrorPolicyChecks"] = Path(__file__).with_name(
            "TvPlaybackErrorPolicyChecks.java").read_text("utf8")
    helpers += method(pc, "private static void detachPlayer(") + method(pc, "private static void safeReleasePlayer(")
    handoff = between(pc.split("final boolean notifiedMpvFallback = mpvBusyFallback[0];")[1],
                      "postPlayerHandoff(", "final PlaybackOutputState outputState")
    binding = "private static final class PlayerListeners"
    if binding in pc:
        helpers += method(pc, binding)
        callbacks = (between(pc, "PlayerListeners listeners =", "a.playbackOutputState = outputState;") +
                     between(pc, "listeners.bindAfterSurface();", 'a.playStatus.setText("正在加载播放…")'))
    else:
        callbacks = (between(pc, "ready.setOnPlayIntentListener(", "a.playbackOutputState = outputState;")
                     .rsplit("}", 1)[0] +
                     between(pc, "ready.bindSubtitles(", 'a.playStatus.setText("正在加载播放…")'))
    host = (host.replace("// BIND", capture + callbacks)
            .replace("// HELPERS", helpers)
            .replace("// HANDOFF", capture + handoff)
            .replace("android.widget.Toast", "Toast")
            .replace("// RELEASE", method(movie, "protected final void markBaseReleased()"))
            .replace("// VIDEO", between(movie, "public interface OnVideoOutputListener",
                                         "public void setOnVideoOutputListener")))
    sources["TvPlayerPageProbe"] = host
    json_sources = sorted((Path(__file__).parent / "lib/aosp-json").rglob("*.java"))
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct128-") as tmp:
        files = []
        for name, source in sources.items():
            path = Path(tmp) / (name + ".java")
            path.write_text(source, encoding="utf8")
            files.append(path)
        print(ref or "working tree", flush=True)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp,
                        *files, *json_sources], cwd=ROOT, check=True)
        if error in pc:
            subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.TvPlaybackErrorPolicyChecks"],
                           cwd=ROOT, check=True, timeout=30)
        subprocess.run(["java", "-cp", tmp,
                        "com.cloud.movie.tv.TvPlayerPageProbe"], cwd=ROOT, check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--compare-ref", help="also exercise the pre-refactor controller")
    baseline = parser.parse_args().compare_ref
    if baseline:
        run(baseline)
    run(None)
