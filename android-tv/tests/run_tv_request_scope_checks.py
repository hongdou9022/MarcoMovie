"""Compile the TV player's resolve pool and RequestScope in an isolated host JVM."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie/tv"
jdk = resolve_jdk_bin()
player = (src / "PlaybackController.java").read_text("utf-8")
start = player.index("private static final ExecutorService PLAYER_RESOLVE")
init = player.index("private static final ThreadPoolExecutor PLAYER_INIT", start)
factory = player.index("private static ThreadPoolExecutor createBoundedDaemonPool(", init)
end = player.index("private static void cancelPlayerInit(", factory)
fixture = (tests / "TvRequestScopeChecks.java.in").read_text("utf-8")

with tempfile.TemporaryDirectory(prefix="tv-request-") as work:
    case = Path(work) / "TvRequestScopeChecks.java"
    case.write_text(fixture.replace("/* TV_POOL */", player[start:init] + player[factory:end]), "utf-8")
    subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                    "-d", work, src / "RequestScope.java", case], check=True, timeout=45)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", work, "com.cloud.movie.tv.TvRequestScopeChecks"],
                   check=True, timeout=30)
