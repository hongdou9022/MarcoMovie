"""Exercise the production VOD monitor and cleanup with a controllable JVM clock."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-mobile/src/main/java/com/cloud/movie"
STUBS = ROOT / "android-mobile/tests/playback-recovery-stubs"


def java_tool(name):
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    result = shutil.which(name)
    if not result:
        raise RuntimeError("Missing " + name)
    return result


with tempfile.TemporaryDirectory(prefix="mobile-vod-recovery-") as tmp:
    subprocess.run(
        [java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
         str(SRC / "MobileVodRecovery.java"), str(SRC / "PlaybackEngineCleanup.java"),
         *map(str, STUBS.rglob("*.java"))],
        check=True,
    )
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.PlaybackRecoveryChecks"], check=True)

controller = (SRC / "PlaybackController.java").read_text("utf-8")
inline = (SRC / "MobileInlinePlayer.java").read_text("utf-8")
switch = controller.split("static void prepareInPlaceSwitch(", 1)[1].split("private static final java.util.WeakHashMap", 1)[0]
assert switch.index("cancelPlaybackResolution(a)") < switch.index("PlaybackEngineCleanup.release(outgoing)")
assert switch.index("savePlaybackHistory(a, true)") < switch.index("a.player = null") < switch.index("PlaybackEngineCleanup.release(outgoing)")
cancel = controller.split("static void cancelPlaybackResolution(", 1)[1].split("\n    }", 1)[0]
assert cancel.index("clearPlaybackLoading(a)") < cancel.index("request.cancel(true)")
start = inline.split("void startEpisode(", 2)[2].split("void adoptLivePlayer(", 1)[0]
assert start.index("cancelPlaybackResolution(a)") < start.index("releaseInternalPlayer()")
assert start.index("syncActiveEpisodeHighlight") < start.index("postDelayed(pendingSwitch")
assert "else if (!burst)" in start and "now - lastManualSwitchMs < 1000L" in start
delayed = " ".join(start.split()).split("pendingSwitch = () -> {", 1)[1].split("PlaybackController.resolveWithinRequest", 1)[0]
for guard in ("episodeToken != epTok", "a.inlinePlayer != this", "a.generation != page",
              "a.playbackResolveSerial != serial", "a.activeEpisode != ep", "a.activeLine != line",
              "account != CloudTvSession.get(a).generation()"):
    assert guard in delayed, guard
release = inline.split("void releaseInternalPlayer(boolean", 1)[1].split("loadSerial++", 1)[0]
assert "removeCallbacks(pendingSwitch)" in release
print("PASS inline burst keeps selection immediate and invalidates a delayed resolution")
print("PASS mobile switch invalidation and ownership ordering")
