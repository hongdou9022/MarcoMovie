"""Drive the production transfer methods and callbacks with an in-memory UI and decoder."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TESTS = Path(__file__).resolve().parent
SRC = TESTS.parent / "src/main/java/com/cloud/movie"


def between(source, start, stop):
    pos = source.index(start)
    return source[pos:source.index(stop, pos)]


def methods(source, *signatures):
    return "\n".join(between(source, "    " + signature, "\n    }") + "\n    }"
                     for signature in signatures)


def main():
    inline = (SRC / "MobileInlinePlayer.java").read_text("utf8")
    full = (SRC / "PlaybackController.java").read_text("utf8")
    body = (TESTS / "MobilePlayerHandoffChecks.java.in").read_text("utf8")
    for marker, code in {
        "INLINE": methods(inline, "static final class ProgressCheckpointPolicy", "void flushHistoryProgress(",
                          "void onActivityStop(", "void onActivityStart(", "boolean isActiveForPip(",
                          "private boolean ownsInlinePlayer(",
                          "static boolean shouldContinuePlaybackInBackground(",
                          "private PlaybackController.LivePlayerHandoff detachForFullscreenHandoff(",
                          "private void releaseInternalPlayer(boolean", "void detach()",
                          "private void detach(boolean preserveLeasesForHandoff)",
                          "private void detach(boolean preserveLeasesForHandoff,", "private void detachLayer("),
        "SWITCH": between(inline, "final int page = a.generation, serial = a.playbackResolveSerial;",
                          "\n        }\n    }"),
        "INLINE_END": between(inline, "mp.setOnCompletionListener(", "final boolean[] renewing"),
        "FULL": methods(full, "static final class InlineReturn", "static final class LivePlayerHandoff",
                        "static boolean canHandoffLivePlayer(", "static void detachAllPlayerListeners(",
                        "static void setPendingLiveHandoff(", "static String extractEpisodeCloudLeaseId(",
                        "static String extractEpisodeBlurayLeaseId(", "static void cleanupOrphanedLiveHandoff(",
                        "private static LivePlayerHandoff consumeMatchingLiveHandoff(",
                        "static boolean returnToPortraitInline(", "static int resolveFallbackResumePosition(",
                        "static boolean isFullscreenSessionActive(", "private static boolean currentFullscreenGeneration(",
                        "static boolean isFullscreenRetrySessionActive(", "private static boolean ownsFullscreenPlayer("),
        "RETRY": between(full, "private interface FullscreenRetry", "private static void bindFullscreenRuntimeListeners("),
        "FULL_END": between(full, "ready.setOnCompletionListener(", "final boolean[] renewing"),
        "FULL_PLAY": between(full, "boolean shouldPlay = a.foreground && handoff.playing;",
                             'if ("live".equals(s.key) && shouldPlay)'),
        "INLINE_PLAY": between(inline, "boolean shouldPlay = !paused && allowBackgroundAudio();",
                               "boolean offlineOrLive"),
    }.items():
        body = body.replace("/* " + marker + " */", code)

    jar = str(ensure_json_jar())
    with TemporaryDirectory(prefix="mobile-handoff-") as folder:
        path = Path(folder) / "MobilePlayerHandoffChecks.java"
        path.write_text(body, "utf8")
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", jar, "-d",
                        folder, str(path), str(SRC / "PlaybackEngineCleanup.java")], check=True, timeout=30)
        subprocess.run([tool("java"), "-cp", folder + os.pathsep + jar,
                        "com.cloud.movie.MobilePlayerHandoffChecks"], check=True, timeout=30)


if __name__ == "__main__":
    main()
