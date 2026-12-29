"""Exercise RequestScope with the phone/tablet player's own resolve pool, offline."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie"
jdk = resolve_jdk_bin()
player = (src / "PlaybackController.java").read_text("utf-8")
field = player.index("static final ExecutorService PLAYER_RESOLVE")
factory = player.index("private static ExecutorService createPlayerPool(")
end = player.index("static final ExecutorService STORAGE_EXECUTOR", factory)
pool = (player[field:player.index(";", field) + 1] + "\n"
        + player[factory:end])
fixture = (tests / "MobileRequestScopeChecks.java.in").read_text("utf-8")

with tempfile.TemporaryDirectory(prefix="mobile-request-") as work:
    case = Path(work) / "MobileRequestScopeChecks.java"
    case.write_text(fixture.replace("/* PLAYER_POOL */", pool), "utf-8")
    subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                    "-d", work, src / "RequestScope.java", case], check=True, timeout=45)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", work, "com.cloud.movie.MobileRequestScopeChecks"],
                   check=True, timeout=30)
