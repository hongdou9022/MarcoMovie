package com.cloud.movie;

import android.os.SystemClock;
import java.util.Collections;

public final class PlaybackRecoveryChecks {
    static int checks;
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    static class Fixture {
        MainActivity a = new MainActivity();
        MoviePlayer p = new MoviePlayer();
        Cms.Site site = new Cms.Site();
        boolean valid = true;
        int hops;
        void buffering(boolean state) {
            p.buffering = state;
            MobileVodRecovery.event(a, p, site, state, () -> valid, () -> hops++);
        }
        void advance(long ms) { a.ui.advance(ms); }
    }
    public static void main(String[] args) {
        Fixture f = new Fixture();
        f.buffering(true);
        f.valid = false;
        f.advance(5100);
        check(f.hops == 0 && !f.p.vodRecoveryWindow.active, "invalid expiry clears window");
        f.valid = true;
        MobileVodRecovery.resume(f.p);
        f.advance(5100);
        check(f.hops == 1, "valid playback can arm again");
        f.buffering(false);
        check(f.p.vodRecoveryWindow.host == null && f.p.vodRecoveryWindow.valid == null
                && f.p.vodRecoveryWindow.hop == null, "completed window releases UI references");
        f = new Fixture();
        f.buffering(true);
        Runnable completed = f.a.ui.pending.get(0).action;
        f.buffering(false);
        completed.run();
        check(f.hops == 0, "late callback after buffering ends is harmless");
        f.buffering(true);
        completed.run();
        f.advance(5100);
        check(f.hops == 1, "old callback cannot cancel the next window");

        f = new Fixture();
        f.buffering(true);
        f.a.network.info.connected = false;
        f.advance(9000);
        check(f.hops == 0 && !f.p.vodRecoveryWindow.active, "offline expiry does not hop");
        f.a.network.info.connected = true;
        f.advance(9000);
        check(f.hops == 1, "network return starts a fresh window");

        f = new Fixture();
        f.p.position = 20000;
        f.buffering(true);
        f.p.position = 1000;
        f.advance(5100);
        check(f.hops == 0, "backward seek resets stall baseline");
        f.p.position = 9000;
        f.advance(5100);
        check(f.hops == 0, "forward seek resets stall baseline");
        f.advance(5100);
        check(f.hops == 1, "stationary position eventually hops");

        f = new Fixture();
        f.buffering(true);
        f.advance(4000);
        MobileVodRecovery.suspend(f.p);
        f.advance(20000);
        check(f.hops == 0, "paused window cannot hop");
        MobileVodRecovery.resume(f.p);
        f.advance(4000);
        check(f.hops == 0, "resume does not reuse old time");
        MobileVodRecovery.userSeek(f.a, f.p);
        f.advance(300);
        MobileVodRecovery.userSeek(f.a, f.p);
        f.advance(4500);
        check(f.hops == 0, "repeated seek restarts after final seek");
        f.advance(1500);
        check(f.hops == 1, "still buffering after seek can recover");

        f = new Fixture();
        f.buffering(true);
        Runnable stale = f.a.ui.pending.get(0).action;
        MobileVodRecovery.dispose(f.p);
        check(f.p.vodRecoveryWindow == null && f.a.ui.pending.isEmpty(), "dispose cancels callbacks");
        stale.run();
        check(f.hops == 0, "late disposed callback is harmless");
        MoviePlayer fresh = new MoviePlayer();
        check(fresh.vodRecoveryWindow == null, "new player has no old window");

        f = new Fixture();
        f.buffering(true);
        f.p.failSetter = true;
        PlaybackEngineCleanup.release(f.p);
        check(f.p.vodRecoveryWindow == null && f.a.ui.pending.isEmpty(), "release disposes monitor");
        check(f.p.surfaceDetached && f.p.released && f.p.calls.get(f.p.calls.size()-1).equals("release"),
                "release follows surface detach");
        check(f.p.calls.contains("seek") && f.p.calls.contains("subtitle"),
                "one failed setter does not skip remaining listeners");
        MoviePlayer brokenSurface = new MoviePlayer();
        brokenSurface.failSurface = true;
        PlaybackEngineCleanup.release(brokenSurface);
        check(brokenSurface.released, "surface failure cannot skip engine release");
        MoviePlayer handoff = new MoviePlayer();
        PlaybackEngineCleanup.detachListeners(handoff);
        check(!handoff.surfaceDetached && !handoff.released, "handoff keeps live engine and surface");
        check(MobileVodRecovery.eligible(1000, 6000, 0, 1, 1), "fast mode threshold");
        check(!MobileVodRecovery.eligible(1000, 9000, 0, 1, 3), "disabled mode");
        check(MobileVodRecovery.retrySeconds(Collections.emptyMap(), SystemClock.now) == 60, "retry default");
        System.out.println("PASS mobile playback recovery and cleanup (" + checks + " checks)");
    }
}
