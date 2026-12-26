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
assert switch.index("a.player = null") < switch.index("PlaybackEngineCleanup.release(outgoing)")
cancel = controller.split("static void cancelPlaybackResolution(", 1)[1].split("\n    }", 1)[0]
assert cancel.index("clearPlaybackLoading(a)") < cancel.index("request.cancel(true)")
start = inline.split("void startEpisode(", 2)[2].split("void adoptLivePlayer(", 1)[0]
assert start.index("cancelPlaybackResolution(a)") < start.index("releaseInternalPlayer()")
print("PASS mobile switch invalidation and ownership ordering")
