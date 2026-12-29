"""CT-132. Run READY, first-frame delivery, the page clock and surface recovery without a device."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, between, method, page_owner


def nested(source, signature):
    start = source.index(signature)
    indent = source[source.rindex("\n", 0, start):start]
    return between(source, signature, indent + "}") + "}\n"


def run(ref):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    pc, movie = read("PlaybackController"), read("MoviePlayer")
    host = Path(__file__).with_name("TvOutputWatchdogProbe.java.in").read_text("utf8")
    callbacks = (nested(pc, "public void onFirstFrameRendered(MoviePlayer mp,")
                 + between(pc, "private void onPrepared(MoviePlayer mp)", "private void warnAboutDolbyVision("))
    controller = (page_owner(pc)[0] + method(pc, "static void clock(")
                  + method(pc, "static void requestPlayback(") + method(pc, "private static boolean isMedia3Vod("))
    if "private static boolean canContinueRebind(" in pc:
        controller += method(pc, "private static boolean canContinueRebind(")
    player = (nested(movie, "public void onRenderedFirstFrame(")
              + nested(movie, "public void onPlaybackStateChanged(int state)")
              + between(movie, "public boolean hasRenderedFirstFrameOnCurrentSurface()", "public String videoOutputStateName()")
              + "".join(method(movie, signature) for signature in (
                  "static boolean matchesRenderedOutput(", "protected final void notifyFirstFrameRendered(",
                  "public void setSurface(", "public void setSurfaceSize(", "private void releaseDv5GlBridge(",
                  "boolean isStandardMedia3()", "private void check()")))
    host = (host.replace("// CALLBACKS", callbacks).replace("// CONTROLLER", controller)
            .replace("// PLAYER", player).replace("android.os.SystemClock", "SystemClock")
            .replace("android.widget.Toast", "Toast").replace("com.pilipala.emby.EmbyLibrary.PREFIX", '"emby:"'))
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct132-output-") as tmp:
        files = []
        for name, source in (("TvOutputWatchdogProbe", host), ("PlaybackOutputState", read("PlaybackOutputState"))):
            path = Path(tmp) / (name + ".java")
            path.write_text(source, encoding="utf8")
            files.append(path)
        print(ref or "working tree", flush=True)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp, *files],
                       cwd=ROOT, check=True)
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.TvOutputWatchdogProbe",
                        "baseline" if ref else "current"], cwd=ROOT, check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--compare-ref", help="check the old failure modes too (423a1cd1)")
    baseline = parser.parse_args().compare_ref
    if baseline:
        run(baseline)
    run(None)
