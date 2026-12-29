#!/usr/bin/env python3
"""Exercise TV's real segment-renewal controller and its deferred work on a local JVM."""
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

TESTS = Path(__file__).resolve().parent
SRC = TESTS.parent / "src/main/java/com/cloud/movie/tv"


def methods(owner, *signatures):
    """Copy complete, top-level Java methods, including any nested UI callbacks."""
    source = (SRC / (owner + ".java")).read_text(encoding="utf-8")
    chunks = []
    for signature in signatures:
        start = source.index("    " + signature + "(")
        end = source.index("\n    }", start) + len("\n    }")
        chunks.append(source[start:end])
    return "\n".join(chunks)


def main():
    java = HARNESS.replace("// CONTROLLER", methods(
        "PlaybackController", "private static boolean renewSegment",
        "static boolean looksLikeNetdiskLine", "static void releaseFailedVod",
        "private static void detachPlayer", "private static void safeReleasePlayer",
    )).replace("// POLICY", methods(
        "TvPlaybackRecovery", "private static boolean managed", "static boolean allowBackup",
    )).replace("// PLAYER", methods("MoviePlayer", "boolean takeSegmentRenewal"))
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="tv-segment-renewal-") as tmp:
        probe = Path(tmp) / "TvSegmentRenewalChecks.java"
        probe.write_text(java, encoding="utf-8")
        clock = Path(tmp) / "SystemClock.java"
        clock.write_text("package android.os; public class SystemClock { "
                         "public static long elapsedRealtime() { return 60000L; } }", encoding="utf-8")
        subprocess.run([
            jdk / ("javac" + SUFFIX), "-encoding", "UTF-8", "-d", tmp, probe, clock,
            SRC / "TvSegmentRecovery.java", SRC / "TvSeekBatch.java", SRC / "SeekGesture.java",
            *sorted((TESTS / "lib/aosp-json").rglob("*.java")),
        ], check=True)
        subprocess.run([
            jdk / ("java" + SUFFIX), "-cp", tmp, "com.cloud.movie.tv.TvSegmentRenewalChecks",
        ], check=True)


HARNESS = r"""
package com.cloud.movie.tv;

import java.util.Locale;
import java.util.function.Consumer;
import org.json.JSONObject;

public class TvSegmentRenewalChecks {
    static final int POSITION = 483_219;
    static int passed;

    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        passed++;
    }

    static class Cms {
        static class Site {
            String key = "ct@alice@ct_line", name = "VOD", api = "csp_Movie";
            boolean supported;
            boolean supported() { return supported; }
        }
        static class Line { String name = "HD"; }
        static class Video {}
        static class Episode {
            String url = "episode-8";
            JSONObject media = new JSONObject();
        }
    }
    static class CloudTvTvStation {
        long epoch = 1;
        String scope = "alice";
        long generation() { return epoch; }
        String accountScope() { return scope; }
        static CloudTvTvStation of(MainActivity a) { return a.account; }
    }
    static class ViewingLibrary {
        static int recoveryMode(MainActivity a) { return a.mode; }
    }
    static class TvPlaybackRecovery {
        static void forget(MoviePlayer p) {}
        // POLICY
    }
    static class MoviePlayer {
        final TvSegmentRecovery segmentRecovery = new TvSegmentRecovery();
        int lastHttpStatus = 403, releases;
        boolean failedOwnedSegment = true, seeking;
        MoviePlayer() { segmentRecovery.playing(true, 0); }
        int libraryHttpStatus() { return lastHttpStatus; }
        boolean isSeekInFlight() { return seeking; }
        void release() { releases++; }
        // PLAYER
    }

    // The caller explicitly advances the UI queue, without a timer or a device.
    static class Ui {
        Runnable next;
        final java.util.Set<Runnable> removed = new java.util.HashSet<>();
        void removeCallbacks(Runnable task) { removed.add(task); }
        String text = "", terminal;
        boolean post(Runnable r) {
            if (next != null) throw new AssertionError("duplicate post");
            next = r;
            return true;
        }
        void drain() {
            Runnable work = next;
            next = null;
            work.run();
            check(next == null, "no retry loop");
        }
        void setText(String s) { text = s; }
        void setTerminalError(String s) { terminal = s; }
        void stop() {}
        void onSwitchingAway() {}
    }
    static class MainActivity {
        final CloudTvTvStation account = new CloudTvTvStation();
        final Cms.Site site = new Cms.Site();
        final Cms.Video video = new Cms.Video();
        final Cms.Line line = new Cms.Line();
        final Cms.Episode original = new Cms.Episode(), resolved = new Cms.Episode();
        final MoviePlayer failed = new MoviePlayer();
        final SeekGesture seekGesture = new SeekGesture();
        final TvSeekBatch seekBatch = new TvSeekBatch();
        final Ui ui = new Ui(), playStatus = ui, playerChrome = ui, playbackControls = ui, tvDanmu = ui;
        Runnable playbackClock = () -> {}, hideControls = () -> {};
        int cancelledInits;
        boolean privateMode, finishing, destroyed, live, cast;
        boolean prepared = true, playing = true, foreground = true;
        int generation = 3, playbackResolveSerial = 4, playbackSessionId = 5, mode;
        int resumeAt = 27, position = POSITION, resolutions, saved;
        Object playbackLoading, playbackOutputState, activeDanmuContext;
        MoviePlayer player = failed;
        Cms.Line activeLine = line;
        Cms.Episode activeEpisode = original;
        MainActivity() { resolved.url = "https://cdn.invalid/expired.m3u8"; }
        boolean isLive() { return live; }
        boolean isCast() { return cast; }
        boolean isFinishing() { return finishing; }
        boolean isDestroyed() { return destroyed; }
        boolean enqueue() { return renewSegment(this, site, video, resolved, failed, position); }
        boolean renewed() {
            return original.media.optBoolean("_segmentRenewed") && resolved.media.optBoolean("_segmentRenewed");
        }
    }

    static class AppLog { static void i(String tag, String message) {} }
    static class DanmuOwnership {
        static final DanmuOwnership GLOBAL = new DanmuOwnership();
        void clearActiveScope() {}
    }
    static void cancelPlayerInit(MainActivity a) { a.cancelledInits++; }
    static void finishAndFlushSeek(MainActivity a) {}
    static void finishSeek(MainActivity a, boolean commit) {}
    static void stopEmbySession(MainActivity a) {}
    static void updatePlaybackScreenOn(MainActivity a, boolean active) {}
    static void savePlaybackHistory(MainActivity a, boolean force) {
        check(force && a.player == a.failed && a.failed.releases == 0, "save before detaching");
        a.saved++;
    }
    // Observe the call boundary instead of opening a decoder or issuing a network request.
    static void resolveWithinPlayRequest(MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        check(a.saved == 1 && a.failed.releases == 1 && a.player == null && !a.prepared
                && !a.playing && a.playbackSessionId == 6, "release old session before parsing");
        check(a.cancelledInits == 1 && a.ui.removed.size() == 2 && a.playbackClock == null
                && a.hideControls == null, "cancel pending init, clock and controls before parsing");
        check(s == a.site && v == a.video && line == a.line && ep == a.original
                && ep != a.resolved && "episode-8".equals(ep.url), "resolve same original episode and line");
        check(a.resumeAt == POSITION && a.renewed(), "pass exact position and both renewal markers");
        a.resolutions++;
    }
    // CONTROLLER

    static void normal(int status) {
        MainActivity a = new MainActivity();
        a.failed.lastHttpStatus = status;
        a.seekBatch.offer(a.failed, a.playbackSessionId - 1, 8000, 9000);
        check(a.enqueue() && a.ui.next != null && a.resumeAt == POSITION && a.renewed(),
                "eligible HTTP " + status);
        check(!a.enqueue() && a.saved == 0 && a.failed.releases == 0 && a.resolutions == 0,
                "one asynchronous renewal per player");
        a.resumeAt = 0;  // A later UI update must not replace the captured failure position.
        a.ui.drain();
        check(a.resolutions == 1 && a.ui.terminal == null, "one successful renewal " + status);
    }

    static void reject(String name, Consumer<MainActivity> change) {
        MainActivity a = new MainActivity();
        change.accept(a);
        check(!a.enqueue() && a.ui.next == null && a.resolutions == 0 && a.failed.releases == 0
                && a.saved == 0 && a.resumeAt == 27 && a.ui.text.isEmpty()
                && !a.original.media.has("_segmentRenewed") && !a.resolved.media.has("_segmentRenewed"),
                "reject before scheduling: " + name);
    }

    static void stale(String name, Consumer<MainActivity> change) {
        MainActivity a = new MainActivity();
        check(a.enqueue(), "queue before " + name);
        change.accept(a);
        MoviePlayer current = a.player;
        a.resumeAt = 711;
        a.ui.text = "new screen";
        a.ui.drain();
        check(a.resolutions == 0 && a.saved == 0 && a.failed.releases == 0 && current.releases == 0
                && a.player == current && a.resumeAt == 711 && "new screen".equals(a.ui.text)
                && a.ui.terminal == null, "stale work leaves new state intact: " + name);
    }

    static void interrupt(String name, Consumer<MainActivity> change) {
        reject(name, change);
        MainActivity a = new MainActivity();
        check(a.enqueue(), "queue before " + name);
        change.accept(a);
        a.ui.drain();
        check(a.resolutions == 0 && a.failed.releases == 1 && a.player == null
                && a.ui.terminal != null && a.ui.terminal.equals(a.ui.text),
                "preserve manual retry without restarting: " + name);
    }

    public static void main(String[] args) {
        normal(403);
        normal(404);
        for (int status : new int[]{401, 429, 500}) reject("HTTP " + status, a -> a.failed.lastHttpStatus = status);
        reject("expired/foreign segment, key or playlist", a -> a.failed.failedOwnedSegment = false);
        reject("less than 60s active", a -> a.failed.segmentRecovery.playing(false, 59_999));
        reject("position unknown", a -> a.position = 0);
        reject("not prepared", a -> a.prepared = false);
        reject("unmanaged source", a -> a.site.key = "local");
        reject("other account", a -> a.account.scope = "bob");
        reject("cloud drive", a -> a.line.name = "夸克原画");
        reject("already resolving plugin", a -> a.playbackLoading = new Object());
        reject("live", a -> a.live = true);
        reject("cast", a -> a.cast = true);
        reject("auto recovery off", a -> a.mode = 3);
        reject("finishing", a -> a.finishing = true);
        reject("destroyed", a -> a.destroyed = true);

        stale("another episode", a -> a.activeEpisode = new Cms.Episode());
        stale("another line", a -> a.activeLine = new Cms.Line());
        stale("new player", a -> a.player = new MoviePlayer());
        stale("session changed", a -> a.playbackSessionId++);
        stale("new lookup", a -> a.playbackResolveSerial++);
        stale("new screen", a -> a.generation++);
        stale("account changed or signed out", a -> a.account.epoch++);
        stale("finishing", a -> a.finishing = true);
        stale("destroyed", a -> a.destroyed = true);
        interrupt("background", a -> a.foreground = false);
        interrupt("pause", a -> a.playing = false);
        interrupt("private mode", a -> a.privateMode = true);
        interrupt("drag", a -> a.seekGesture.active = true);
        interrupt("remote batch", a -> a.seekBatch.offer(a.failed, a.playbackSessionId, 50_000, 90_000));
        interrupt("seek in flight", a -> a.failed.seeking = true);

        // TV's stall mode is changed from history management, after navigating
        // away from playback. Returning to the same title cannot revive the task.
        stale("recovery disabled in history settings", a -> {
            a.generation++;
            a.mode = 3;
        });
        System.out.println("PASS TV segment renewal and deferred callback (" + passed + " assertions)");
    }
}
"""

if __name__ == "__main__":
    main()
