"""CT-116. Run the TV key and remote command branches against the same Media3 state sequence."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, between, method


def run(ref=None, focus_baseline=False):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    movie, pc, controls, remote = map(read, ("MoviePlayer", "PlaybackController", "PlaybackControls",
                                            "MarcoRemoteMovieAdapter"))
    activity, live = read("MainActivity"), read("LiveController")
    keys = method(pc, "static boolean dispatchPlaybackKey(")
    # Keep the key eligibility, repeat, retry and HUD paths. Omit unrelated navigation/seek keys.
    confirm = between(keys, "boolean confirm =", "if ((!a.controlsVisible")
    media = between(keys, "if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE", "if (a.controlsVisible && down)")
    pill = between(controls, "public void onTvMediaKey(", "@Override")
    command = between(remote, 'if ("media.command".equals(cmdType))', 'if ("media.selectEpisode".equals(cmdType))')
    host = Path(__file__).with_name("TvRebufferPauseProbe.java.in").read_text("utf8")
    host = (host.replace("// PLAYER", method(movie, "public void start()") + method(movie, "public void pause()")
                         + between(movie, "public boolean isPlaying()", "public int getCurrentPosition()")
                         + between(movie, "public void onPlaybackStateChanged(", "@Override")
                         + between(movie, "public void onPlayWhenReadyChanged(", "@Override"))
            .replace("// CONTROLLER", between(pc, "static void togglePlayback(", "    /**")
                     + method(pc, "static boolean shouldShowHudOnPauseToggle("))
            .replace("com.pilipala.emby.EmbyLibrary.PREFIX", '"emby://account/"')
            .replace("// KEYS", confirm + media)
            .replace("// IS_LIVE", method(live, "static boolean isLive(")
                     + method(live, "static boolean isTvLivePlayback("))
            .replace("// SITE", method(activity, "boolean isLive()") + method(activity, "boolean isCast()"))
            .replace("// PILL", pill)
            .replace("// MEDIA", command)
            .replace("// STATE", method(remote, "private Map<String, Object> buildMediaStateOnUi(")))
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct116-") as tmp:
        files = []
        for name, text in (("TvRebufferPauseProbe", host), ("PlaybackOutputState", read("PlaybackOutputState")),
                           ("MarcoRemoteCodec", read("MarcoRemoteCodec"))):
            path = Path(tmp) / (name + ".java")
            path.write_text(text, encoding="utf8")
            files.append(path)
        print(ref or "working tree", flush=True)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp, *files],
                       cwd=ROOT, check=True)
        mode = "focus-baseline" if focus_baseline else str(bool(ref))
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.TvRebufferPauseProbe", mode],
                       cwd=ROOT, check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also reproduce the bug on the pre-CT116 baseline (3f70c739)")
    parser.add_argument("--compare-focus-ref", help="replay transient focus loss before CT-134 (f6635013)")
    args = parser.parse_args()
    if args.compare_focus_ref:
        run(args.compare_focus_ref, focus_baseline=True)
    if args.compare_ref:
        run(args.compare_ref)
    run()
