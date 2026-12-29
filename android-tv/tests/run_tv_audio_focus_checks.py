"""CT-134. Run real TV callbacks with independent UI, audio-service and dismiss queues."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from run_tv_playback_ui_checks import ROOT, SRC, between, method


def run(ref=None):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    controls, sheet, player = map(read, ("PlaybackControls", "TvPlayerMoreSheet", "MoviePlayer"))
    # Keep the real sheet callbacks, replacing only Android layout construction.
    dialog = (between(sheet, "final TvRemoteDialog dialog =", "if (a.playbackObserver")
              + between(sheet, "dialog.setOnDismissListener(", "Window win ="))
    methods = (between(controls, "private void showAppleTvMoreSheet(", "void showPlaybackDetails(")
               + method(controls, "void refreshPlayPauseGlyph(")
               + method(controls, "private void warnIfTvSystemAudioMuted(")
               + method(controls, "void restoreToolbarFocusAfterSubmenu("))
    bind = between(controls, "initButtonTooltip();", "\n    }").split("updateLabels();", 1)[1]
    action = between(sheet, "dismissingForAction[0] = true;", "if (item.onClick != null)").split("}")[0]
    close = between(controls, "void close() {", "cancelSourceWarmup();") + "}\n"
    if "private void onPlaybackWindowFocus(" in controls:
        methods += between(controls, "private void onPlaybackWindowFocus(", "void restoreToolbarFocusAfterSubmenu(")
        methods += between(controls, "private int moreSheetSerial;", "private TvMarkerHost markerState;")
    audio = (between(player, "private volatile androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig",
                     "private final VideoDecoderInitFailure")
             + between(player, "public void onAudioTrackInitialized(", "@Override")
             + between(player, "public void onAudioTrackReleased(", "@Override")
             + method(player, "public void release()")
             + between(player, "private <T> T onMain(", "static final class LoadControlProfile"))
    # Replace the builder body only, preserving the constructor's dispatch method.
    dispatch = between(player, "if (!initializeExo) return;", "() -> {").split(";", 1)[1].strip()
    audio += "void construct(Callable<Void> build){" + dispatch + "build);}"
    if "private void initializeOnMain(" in player:
        audio += method(player, "private void initializeOnMain(")
    host = Path(__file__).with_name("TvAudioFocusProbe.java.in").read_text("utf8")
    host = (host.replace("// METHODS", methods + close).replace("// BIND", bind).replace("// LEAF", action)
            .replace("// SHEET", dialog).replace("// AUDIO", audio)
            .replace("androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig", "TrackConfig")
            .replace("android.media.AudioManager", "AudioManager")
            .replace("android.content.Context.AUDIO_SERVICE", '"audio"')
            .replace("android.os.Build.VERSION.SDK_INT", "sdk"))
    build = ROOT / "android-tv/build"
    build.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=build, prefix="ct134-focus-") as tmp:
        source = Path(tmp) / "TvAudioFocusProbe.java"
        source.write_text(host, encoding="utf8")
        print(ref or "working tree", flush=True)
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp, source],
                       cwd=ROOT, check=True)
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.TvAudioFocusProbe", str(bool(ref))],
                       cwd=ROOT, check=True, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="reproduce pre-CT134 behavior (f6635013)")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref)
    run()
