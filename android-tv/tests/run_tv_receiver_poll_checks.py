"""Verify push triggers, lease monitoring, revocation order, and page validation."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
src = root / "android-tv/src/main/java/com/cloud/movie/tv"
receiver = (src / "CloudTvTvReceiver.java").read_text("utf-8")
bridge = (src / "CloudTvLanBridge.java").read_text("utf-8")
activity = (src / "MainActivity.java").read_text("utf-8")
home = (src / "HomeDock.java").read_text("utf-8")
request = receiver[receiver.index("private static void request("):receiver.index("private static void scheduleMonitor(")]
monitor = receiver[receiver.index("private static void monitor("):receiver.index("private static void offer(")]
assert request.count('"pushes/claim"') == 1
assert request.index("CloudTvLanBridge.flush") < request.index('"pushes/claim"')
assert request.index("CloudTvLanBridge.hasPending") > request.index('"pushes/claim"')
assert "startupFetched.contains(scope)" in request and "startupFetched.add(scope)" in request
assert '"pushes/claim"' not in monitor and '"/renew"' in monitor
assert "scheduleMonitor(a,p)" in monitor
assert "CloudTvTvReceiver.resume(this)" in activity and "CloudTvTvReceiver.pause(this)" in activity
assert 'case "nav-push"' in home and "CloudTvTvReceiver.getPushes(a)" in home
assert "cancelForPairRevocation" in bridge and '"lan-pairs/"+client' in bridge

def java_tool(name):
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    result = shutil.which(name)
    if not result:
        raise RuntimeError("Missing " + name)
    return result

with tempfile.TemporaryDirectory(prefix="tv-push-check-") as tmp:
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "TvPushPage.java"), str(root / "android-tv/tests/TvPushPageChecks.java")], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.tv.TvPushPageChecks"], check=True)
print("PASS TV push trigger and revocation checks")
