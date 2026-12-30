"""Offline JVM tests of scoped SingleFlight and the inline player's real completion methods."""
from pathlib import Path
import re
import subprocess
import tempfile
from android_compile_support import SUFFIX, resolve_jdk_bin

tests = Path(__file__).resolve().parent
src = tests.parent / "src/main/java/com/cloud/movie"
jdk = resolve_jdk_bin()
inline = (src / "MobileInlinePlayer.java").read_text("utf8")
routes = (src / "MobileDetailScreen.java").read_text("utf8")
sources = (src / "SourceController.java").read_text("utf8")


def section(text, start, stop):
    first = text.index(start)
    return text[first:text.index(stop, first)]


# Use the production guards, not an independently reimplemented retry policy.
for body, guard in zip(sources.split("a.detailFlights.get(")[1:],
                       ("prefetchContext.matches(", "detailContext.matches("), strict=True):
    assert body.index(guard) < body.index("a.detailCache.networkDetail(")
assert "ticket != a.generation" in sources.rsplit("a.detailFlights.get(", 1)[1].split("String cached", 1)[0]
assert "epoch != a.engineEpoch || syncGen != a.cookieSyncGen" in sources.split(
    "a.engineInitializations.get(", 1)[1].split("SourceEngine existing", 1)[0]
assert "activeLine.episodes.indexOf(rawEpisode)" not in inline
assert "() -> stepNextEpisode(true)" in inline
assert "repeatMode != 1 && hasNextEpisode()" in inline and "autoNext || repeatMode == 2" in inline
assert "ViewingLibrary.resume(a, s.key, v.id, ep.name, episodeIndex)" in inline
assert "ep.name, episodeIndex, Math.max(a.resumeAt, resumeFloor)" in " ".join(inline.split())
fixture = (tests / "MobileFlightEpisodeChecks.java.in").read_text("utf8")
for token, code in {
    "DETAIL": section(re.split(r"raw\s*=\s*a\.detailFlights\.get\(\s*key,\s*\(\) -> \{", routes, maxsplit=1)[1],
                      "if (!context.matches(", "});"),
    "RESOLVE": section(inline, "static int resolveEpisodeIndex(", "void onActivityStop("),
    "COMPLETE": section(inline, "private void handleInlineCompletion(", "private void togglePlayPause("),
    "BIND": section(inline, "mp.setOnCompletionListener(", "final boolean[] renewing"),
    "OWNER": section(inline, "private boolean ownsInlinePlayer(", "private void handleInlineCompletion("),
    "OUTGOING": section(inline.split("MobileOriginCredits.remember(a, s, v);", 1)[1],
                        "flushHistoryProgress();", "PlaybackController.cancelPlaybackResolution("),
    "FLUSH": section(inline, "void flushHistoryProgress()", "private void expandToShortDramaMode("),
    "SAVE": section(inline, "private void saveHistoryProgress(", "static final int NETDISK_RECOVERY_FAIL"),
    "POLICY": section(inline, "static final class ProgressCheckpointPolicy", "private final MainActivity a;"),
}.items():
    marker = "/* " + token + " */"
    assert fixture.count(marker) == 1, marker
    fixture = fixture.replace(marker, code)

with tempfile.TemporaryDirectory(prefix="ct-mobile-flight-") as work:
    case = Path(work) / "MobileFlightEpisodeChecks.java"
    case.write_text(fixture, "utf8")
    subprocess.run([jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "--release", "8",
                    "-d", work, src / "SingleFlight.java", src / "RequestScope.java",
                    src / "TvSearchContext.java", case], check=True, timeout=45)
    subprocess.run([jdk / ("java" + SUFFIX), "-cp", work, "com.cloud.movie.MobileFlightEpisodeChecks"],
                   check=True, timeout=25)
