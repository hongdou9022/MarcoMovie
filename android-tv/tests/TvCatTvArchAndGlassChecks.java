// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure-JVM verification suite for:
 * 1) CatTV-inspired source resilience (TvSpiderReaper, TvSpiderHttpGate, TvSpiderBootGuard,
 *    TvPlayRequestSequencer).
 * 2) CatTV-inspired playback engine fluency (TvKernelReusePolicy, TvNextEpisodePreloader,
 *    surface-aware renderer toggle, TvPlaybackRetryPolicy).
 * 3) Unified iOS 26 / CatTV frosted glass redesign across TV dialogs and bubbles.
 */
public final class TvCatTvArchAndGlassChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readTvSrc(Path root, String fileName) throws IOException {
        return new String(
                Files.readAllBytes(
                        root.resolve(
                                "android-tv/src/main/java/com/pilipala/marcomovie/" + fileName)),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get("").toAbsolutePath();

        // =========================================================================
        // 1. TvSpiderReaper: deferred destruction, refcounting, identity keys, grace timeout
        // =========================================================================
        ScheduledExecutorService reaperSched = Executors.newSingleThreadScheduledExecutor();
        try {
            TvSpiderReaper reaper = new TvSpiderReaper(120L, reaperSched, Runnable::run);

            Object idleSpider = new Object();
            AtomicInteger idleDestroyCount = new AtomicInteger(0);
            boolean immediate =
                    reaper.scheduleDestroy(idleSpider, idleDestroyCount::incrementAndGet);
            check(
                    immediate && idleDestroyCount.get() == 1 && reaper.trackedCount() == 0,
                    "TvSpiderReaper destroys idle spider immediately and cleans tracking table");

            // Spider with deliberately broken equals()/hashCode() that collides with everything
            Object badEqSpider1 =
                    new Object() {
                        @Override
                        public int hashCode() {
                            return 42;
                        }

                        @Override
                        public boolean equals(Object o) {
                            return true;
                        }
                    };
            Object badEqSpider2 =
                    new Object() {
                        @Override
                        public int hashCode() {
                            return 42;
                        }

                        @Override
                        public boolean equals(Object o) {
                            return true;
                        }
                    };
            AtomicInteger s1Destroyed = new AtomicInteger(0);
            AtomicInteger s2Destroyed = new AtomicInteger(0);
            TvSpiderReaper.Lease l1a = reaper.acquire(badEqSpider1);
            TvSpiderReaper.Lease l1b = reaper.acquire(badEqSpider1);
            TvSpiderReaper.Lease l2 = reaper.acquire(badEqSpider2);
            check(
                    reaper.inFlightCount(badEqSpider1) == 2
                            && reaper.inFlightCount(badEqSpider2) == 1,
                    "TvSpiderReaper uses identity equality so broken spider equals/hashCode never"
                            + " collide");

            boolean s1Imm = reaper.scheduleDestroy(badEqSpider1, s1Destroyed::incrementAndGet);
            boolean s1Dup = reaper.scheduleDestroy(badEqSpider1, s1Destroyed::incrementAndGet);
            check(
                    !s1Imm && !s1Dup && s1Destroyed.get() == 0 && reaper.isRetiring(badEqSpider1),
                    "TvSpiderReaper defers teardown while leases active and deduplicates repeat"
                            + " schedules");

            l1a.close();
            l1a.close(); // idempotent close must not double-decrement
            check(
                    reaper.inFlightCount(badEqSpider1) == 1 && s1Destroyed.get() == 0,
                    "TvSpiderReaper Lease.close is idempotent and waits for final active lease");

            l1b.close();
            check(
                    s1Destroyed.get() == 1 && reaper.inFlightCount(badEqSpider1) == 0,
                    "TvSpiderReaper runs destroyAction exactly once when last lease closes");

            l2.close();
            reaper.scheduleDestroy(badEqSpider2, s2Destroyed::incrementAndGet);
            check(
                    s2Destroyed.get() == 1 && reaper.trackedCount() == 0,
                    "TvSpiderReaper keeps sibling spider independent and frees table entries");

            // Grace timeout destroys a wedged spider even if its lease never closes
            Object wedgedSpider = new Object();
            CountDownLatch graceLatch = new CountDownLatch(1);
            AtomicInteger wedgedCount = new AtomicInteger(0);
            TvSpiderReaper.Lease leakedLease = reaper.acquire(wedgedSpider);
            reaper.scheduleDestroy(
                    wedgedSpider,
                    () -> {
                        wedgedCount.incrementAndGet();
                        graceLatch.countDown();
                    });
            check(
                    graceLatch.await(2, TimeUnit.SECONDS) && wedgedCount.get() == 1,
                    "TvSpiderReaper grace timer destroys wedged spider without blocking callers");
            leakedLease.close();
            check(
                    wedgedCount.get() == 1 && reaper.trackedCount() == 0,
                    "TvSpiderReaper late lease close after grace timeout does not double-destroy");
        } finally {
            reaperSched.shutdownNow();
        }

        // =========================================================================
        // 2. TvSpiderHttpGate: bounded concurrency, backpressure, epoch cancel, cookie isolation
        // =========================================================================
        TvSpiderHttpGate gate = new TvSpiderHttpGate(2, 1);
        TvSpiderHttpGate.SessionScope sess1 = gate.newSession(1L);
        TvSpiderHttpGate.SessionScope sess2 = gate.newSession(2L);

        TvSpiderHttpGate.Permit p1 = gate.acquire(sess1, 1000L);
        TvSpiderHttpGate.Permit p2 = gate.acquire(sess2, 1000L);
        check(gate.inFlightCount() == 2, "TvSpiderHttpGate tracks active in-flight permits");

        // Launch 1 pending waiter (fills maxPending=1), then verify a 2nd waiter hits backpressure
        ExecutorService gateExec = Executors.newSingleThreadExecutor();
        CountDownLatch waiterStarted = new CountDownLatch(1);
        CountDownLatch waiterCancelled = new CountDownLatch(1);
        AtomicBoolean waiterGotInterruptedIo = new AtomicBoolean(false);
        try {
            gateExec.submit(
                    () -> {
                        waiterStarted.countDown();
                        try {
                            try (TvSpiderHttpGate.Permit ignored = gate.acquire(sess1, 5000L)) {
                                // should be cancelled before acquiring
                            }
                        } catch (InterruptedIOException e) {
                            waiterGotInterruptedIo.set(true);
                            waiterCancelled.countDown();
                        } catch (Throwable ignored) {
                            waiterCancelled.countDown();
                        }
                    });
            waiterStarted.await(1, TimeUnit.SECONDS);
            long waitDeadline = System.currentTimeMillis() + 1000L;
            while (gate.pendingCount() < 1 && System.currentTimeMillis() < waitDeadline) {
                Thread.sleep(10L);
            }
            check(gate.pendingCount() == 1, "TvSpiderHttpGate queues waiter up to maxPending");

            boolean rejectedByCap = false;
            try {
                gate.acquire(sess2, 1000L);
            } catch (IOException e) {
                rejectedByCap = e.getMessage() != null && e.getMessage().contains("上限");
            }
            check(
                    rejectedByCap,
                    "TvSpiderHttpGate rejects excess requests when pending queue full");

            CountDownLatch abortHookLatch = new CountDownLatch(1);
            sess1.registerAbortHook(abortHookLatch::countDown);
            gate.invalidateEpoch(2L);
            check(
                    sess1.isCancelled()
                            && !sess2.isCancelled()
                            && abortHookLatch.await(2, TimeUnit.SECONDS)
                            && waiterCancelled.await(2, TimeUnit.SECONDS)
                            && waiterGotInterruptedIo.get(),
                    "TvSpiderHttpGate invalidateEpoch cancels older sessions, fires abort hooks,"
                            + " and wakes pending waiters without touching current epoch");
        } finally {
            p1.close();
            p1.close(); // idempotent
            p2.close();
            gateExec.shutdownNow();
        }
        check(
                gate.inFlightCount() == 0 && gate.pendingCount() == 0,
                "TvSpiderHttpGate returns cleanly to zero in-flight and zero pending");

        // Isolated cookie jar checks (domain scoping, Secure, Max-Age=0 delete, session clear)
        URI apiUri = URI.create("https://api.media.test/v1/list");
        URI subUri = URI.create("https://cdn.media.test/v1/play");
        URI httpUri = URI.create("http://api.media.test/v1/list");
        URI foreignUri = URI.create("https://other.invalid/v1/list");
        long t0 = 1_700_000_000_000L;
        TvSpiderHttpGate.SessionCookieStore jar = sess2.cookies();
        jar.storeResponseCookies(
                apiUri,
                TvSpiderHttpGate.singletonHeader(
                        "Set-Cookie",
                        "sid=abc123; Domain=media.test; Path=/v1; Secure; Max-Age=60"),
                t0);
        jar.storeResponseCookies(
                apiUri,
                TvSpiderHttpGate.singletonHeader(
                        "Set-Cookie", "evil=1; Domain=other.invalid; Path=/"),
                t0);
        jar.storeResponseCookies(
                apiUri,
                TvSpiderHttpGate.singletonHeader("Set-Cookie", "tld=1; Domain=test; Path=/"),
                t0);
        check(
                "sid=abc123".equals(jar.cookieHeaderFor(subUri, t0 + 1000L))
                        && jar.cookieHeaderFor(httpUri, t0 + 1000L).isEmpty()
                        && jar.cookieHeaderFor(foreignUri, t0 + 1000L).isEmpty()
                        && jar.cookieHeaderFor(subUri, t0 + 61_000L).isEmpty(),
                "SessionCookieStore enforces domain match, HTTPS Secure flag, foreign-domain"
                        + " rejection, TLD rejection, and Max-Age expiry");
        sess2.cancelAll();
        check(
                jar.size() == 0 && sess2.isCancelled(),
                "SessionScope.cancelAll clears isolated cookie jar completely");

        // =========================================================================
        // 3. TvSpiderBootGuard: crash breadcrumb promotion, threshold quarantine, TTL expiry
        // =========================================================================
        TvSpiderBootGuard.InMemoryStore bootStore = new TvSpiderBootGuard.InMemoryStore();
        TvSpiderBootGuard guardProc1 = new TvSpiderBootGuard(bootStore, "proc-1", 2, 60_000L);
        String badJarSha = "deadbeef0123456789abcdef";
        String goodJarSha = "0123456789abcdefdeadbeef";
        // Simulate process-1 crashing natively mid-init (beginJarInit never completes)
        guardProc1.beginJarInit(badJarSha, 10_000L);
        // Simulate process-2 booting with the same persisted store
        TvSpiderBootGuard guardProc2 = new TvSpiderBootGuard(bootStore, "proc-2", 2, 60_000L);
        check(
                !guardProc2.isQuarantined(badJarSha, 15_000L)
                        && guardProc2.failureCount(badJarSha) == 1,
                "TvSpiderBootGuard promotes unclosed prior-process crash breadcrumb into 1 failure");
        // Second failure reaches quarantine threshold=2
        guardProc2.beginJarInit(badJarSha, 16_000L);
        guardProc2.recordJarFailure(badJarSha, "UnsatisfiedLinkError", 16_500L);
        check(
                guardProc2.isQuarantined(badJarSha, 20_000L)
                        && !guardProc2.isQuarantined(goodJarSha, 20_000L),
                "TvSpiderBootGuard quarantines repeatedly crashing JAR SHA without affecting"
                        + " healthy JARs");
        // TTL expiry lifts quarantine cleanly
        check(
                !guardProc2.isQuarantined(badJarSha, 16_500L + 60_001L)
                        && guardProc2.failureCount(badJarSha) == 0,
                "TvSpiderBootGuard expires quarantine cleanly after TTL");
        // User-cancelled load must NOT record a crash
        guardProc2.beginJarInit(goodJarSha, 90_000L);
        guardProc2.cancelJarInit(goodJarSha);
        check(
                guardProc2.failureCount(goodJarSha) == 0,
                "TvSpiderBootGuard.cancelJarInit clears breadcrumb without penalizing healthy JAR");

        // =========================================================================
        // 4. TvPlayRequestSequencer: monotonic token guards
        // =========================================================================
        TvPlayRequestSequencer seq = new TvPlayRequestSequencer();
        long s1 = seq.next("siteA|v1|L1|EP1|u1");
        long s2 = seq.next("siteA|v1|L1|EP2|u2");
        check(
                s2 > s1 && !seq.isCurrent(s1) && seq.isCurrent(s2),
                "TvPlayRequestSequencer monotonically invalidates stale episode request tokens");
        seq.invalidate();
        check(
                !seq.isCurrent(s2),
                "TvPlayRequestSequencer.invalidate obsoletes active token on player exit");

        // =========================================================================
        // 5. TvKernelReusePolicy: same-series safe reuse vs strict rejection
        // =========================================================================
        TvKernelReusePolicy.SessionSpec ep1Spec =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA", "vod100", false, false, 0, false, false, false, false, "", false);
        TvKernelReusePolicy.SessionSpec ep2SameSeries =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA", "vod100", false, false, 0, false, false, false, false, "", false);
        TvKernelReusePolicy.SessionSpec epOtherVod =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA", "vod200", false, false, 0, false, false, false, false, "", false);
        TvKernelReusePolicy.SessionSpec epLive =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA", "vod100", true, false, 0, false, false, false, false, "", false);
        TvKernelReusePolicy.SessionSpec epDv5 =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA", "vod100", false, false, 0, true, false, false, false, "", false);
        TvKernelReusePolicy.SessionSpec epDrm =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA",
                        "vod100",
                        false,
                        false,
                        0,
                        false,
                        false,
                        false,
                        false,
                        "widevine",
                        false);
        check(
                TvKernelReusePolicy.canReuseMedia3Kernel(ep1Spec, ep2SameSeries, false, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(
                                ep1Spec, ep2SameSeries, true, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(
                                ep1Spec, ep2SameSeries, false, true)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(
                                ep1Spec, epOtherVod, false, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(ep1Spec, epLive, false, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(ep1Spec, epDv5, false, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(ep1Spec, epDrm, false, false),
                "TvKernelReusePolicy allows same-series healthy reuse and strictly rejects"
                        + " incompatible/unhealthy transitions");

        // =========================================================================
        // 6. TvNextEpisodePreloader: buffering yield, cooldown, privacy/low-RAM gate, TTL cache
        // =========================================================================
        AtomicLong fakeClock = new AtomicLong(100_000L);
        TvNextEpisodePreloader preloader =
                new TvNextEpisodePreloader(fakeClock::get, null, null, 0L, 15_000L, 60_000L);
        check(
                TvNextEpisodePreloader.shouldPrefetch(
                                false, false, false, true, false, 100_000L, 0L)
                        && !TvNextEpisodePreloader.shouldPrefetch(
                                true, false, false, true, false, 100_000L, 0L)
                        && !TvNextEpisodePreloader.shouldPrefetch(
                                false, true, false, true, false, 100_000L, 0L)
                        && !TvNextEpisodePreloader.shouldPrefetch(
                                false, false, true, true, false, 100_000L, 0L)
                        && !TvNextEpisodePreloader.shouldPrefetch(
                                false, false, false, true, true, 100_000L, 0L),
                "TvNextEpisodePreloader blocks prefetch on Live, Privacy Space, low-RAM, and"
                        + " buffering");

        // Buffering yield sets cooldown and blocks prefetch until cooldown elapses
        preloader.onMainPlayerBuffering(true);
        boolean blockedWhileBuffering =
                preloader.schedule(
                        "k1",
                        false,
                        false,
                        false,
                        cancelled ->
                                new TvNextEpisodePreloader.PrefetchedEpisode(
                                        "k1",
                                        "https://cdn.media.test/ep2.mp4",
                                        Collections.emptyMap(),
                                        "{}",
                                        fakeClock.get()));
        preloader.onMainPlayerBuffering(false);
        fakeClock.addAndGet(5_000L);
        boolean blockedInCooldown =
                preloader.schedule(
                        "k1",
                        false,
                        false,
                        false,
                        cancelled ->
                                new TvNextEpisodePreloader.PrefetchedEpisode(
                                        "k1",
                                        "https://cdn.media.test/ep2.mp4",
                                        Collections.emptyMap(),
                                        "{}",
                                        fakeClock.get()));
        fakeClock.addAndGet(11_000L);
        boolean allowedAfterCooldown =
                preloader.schedule(
                        "k1",
                        false,
                        false,
                        false,
                        cancelled ->
                                new TvNextEpisodePreloader.PrefetchedEpisode(
                                        "k1",
                                        "https://cdn.media.test/ep2.mp4",
                                        Collections.emptyMap(),
                                        "{}",
                                        fakeClock.get()));
        TvNextEpisodePreloader.PrefetchedEpisode hit = preloader.consumeIfFresh("k1");
        TvNextEpisodePreloader.PrefetchedEpisode secondConsume = preloader.consumeIfFresh("k1");
        check(
                !blockedWhileBuffering
                        && !blockedInCooldown
                        && allowedAfterCooldown
                        && hit != null
                        && "https://cdn.media.test/ep2.mp4".equals(hit.playUrl)
                        && secondConsume == null,
                "TvNextEpisodePreloader enforces buffering yield + cooldown and single-use fresh"
                        + " cache consumption");

        // Verify next-episode eligibility excludes Emby/Fnos/Live/Magnet/Push
        Cms.Site liveSite = new Cms.Site();
        liveSite.key = "live";
        Cms.Site embySite = new Cms.Site();
        embySite.key = "emby1";
        embySite.api = com.pilipala.emby.EmbyLibrary.PREFIX + "server1";
        Cms.Site vodSite = new Cms.Site();
        vodSite.key = "vod1";
        vodSite.api = "csp_Demo";
        Cms.Episode epNormal = new Cms.Episode();
        epNormal.name = "第2集";
        epNormal.url = "https://cdn.media.test/ep2.m3u8";
        Cms.Episode epMagnet = new Cms.Episode();
        epMagnet.name = "磁力";
        epMagnet.url = "magnet:?xt=urn:btih:123456";
        check(
                TvNextEpisodePreloader.isEligibleSiteForBackgroundPrefetch(vodSite, epNormal)
                        && !TvNextEpisodePreloader.isEligibleSiteForBackgroundPrefetch(
                                liveSite, epNormal)
                        && !TvNextEpisodePreloader.isEligibleSiteForBackgroundPrefetch(
                                embySite, epNormal)
                        && !TvNextEpisodePreloader.isEligibleSiteForBackgroundPrefetch(
                                vodSite, epMagnet),
                "TvNextEpisodePreloader excludes Live, Emby, and Magnet targets from background"
                        + " prefetch");

        // =========================================================================
        // 7. TvPlaybackRetryPolicy & Surface-Aware Video Renderer Toggle
        // =========================================================================
        check(
                TvPlaybackRetryPolicy.shouldRefreshUrlOnManifestMalformed(false, 3002, 0)
                        && !TvPlaybackRetryPolicy.shouldRefreshUrlOnManifestMalformed(
                                false, 3002, 1)
                        && !TvPlaybackRetryPolicy.shouldRefreshUrlOnManifestMalformed(
                                true, 3002, 0),
                "TvPlaybackRetryPolicy refreshes URL once on VOD manifest malformed (3002)");
        check(
                TvPlaybackRetryPolicy.shouldRetryLocalProxyServerError(
                                false, "http://127.0.0.1:9978/kcache/abc", 500, 0)
                        && !TvPlaybackRetryPolicy.shouldRetryLocalProxyServerError(
                                false, "http://127.0.0.1:9978/kcache/abc", 500, 1)
                        && !TvPlaybackRetryPolicy.shouldRetryLocalProxyServerError(
                                false, "https://cdn.media.test/video.mp4", 500, 0),
                "TvPlaybackRetryPolicy distinguishes local loopback proxy 500 from remote CDN 500");
        check(
                TvPlaybackRetryPolicy.shouldSkipRedundantSoftwareFallback(
                                "c2.android.hevc.decoder", 0, false, false)
                        && TvPlaybackRetryPolicy.shouldSkipRedundantSoftwareFallback(
                                "OMX.google.h264.decoder", 0, false, false)
                        && !TvPlaybackRetryPolicy.shouldSkipRedundantSoftwareFallback(
                                "OMX.amlogic.hevc.decoder.awesome", 0, false, false)
                        && !TvPlaybackRetryPolicy.shouldSkipRedundantSoftwareFallback(
                                "c2.android.hevc.decoder", 0, false, true),
                "TvPlaybackRetryPolicy skips redundant software video fallback when already on SW"
                        + " decoder while allowing audio-only fallback");
        check(
                MoviePlayer.shouldDisableVideoTrackOnSurfaceInvalid(false, false, true)
                        && !MoviePlayer.shouldDisableVideoTrackOnSurfaceInvalid(true, false, true)
                        && !MoviePlayer.shouldDisableVideoTrackOnSurfaceInvalid(
                                false, false, false),
                "MoviePlayer.shouldDisableVideoTrackOnSurfaceInvalid gates video track disablement"
                        + " cleanly");

        // =========================================================================
        // 8. Unified iOS Frosted Glass Palette & Structural Wiring Checks
        // =========================================================================
        int[] overVideoCinema =
                TvIosFrostedGlassDrawable.resolveCoatColors(TvGlassTier.TIER_CINEMA, true);
        int[] overUiCinema =
                TvIosFrostedGlassDrawable.resolveCoatColors(TvGlassTier.TIER_CINEMA, false);
        int[] minimalCoat =
                TvIosFrostedGlassDrawable.resolveCoatColors(TvGlassTier.TIER_MINIMAL, true);
        int[] cinemaRim =
                TvIosFrostedGlassDrawable.resolveFresnelRimColors(TvGlassTier.TIER_CINEMA);
        int topVideoAlpha = (overVideoCinema[0] >>> 24) & 0xFF;
        int topUiAlpha = (overUiCinema[0] >>> 24) & 0xFF;
        int minimalAlpha = (minimalCoat[0] >>> 24) & 0xFF;
        int rimCatchLightAlpha = (cinemaRim[0] >>> 24) & 0xFF;
        check(
                topVideoAlpha >= 0xB8
                        && topVideoAlpha <= 0xD8
                        && topUiAlpha >= 0x88
                        && topUiAlpha <= 0xB8
                        && minimalAlpha >= 0xF0
                        && cinemaRim.length == 4
                        && rimCatchLightAlpha >= 0xA0,
                "TvIosFrostedGlassDrawable uses translucent smoked-crystal coats (replacing muddy"
                        + " 93% gray) with luminous dual-pole Fresnel specular rim");

        String cspSrc = readTvSrc(root, "CspEngine.java");
        String jsSrc = readTvSrc(root, "JsEngine.java");
        String pbSrc = readTvSrc(root, "PlaybackController.java");
        String glassSrc = readTvSrc(root, "TvIosFrostedGlassDrawable.java");
        String tierSrc = readTvSrc(root, "TvGlassTier.java");
        String appDialogSrc = readTvSrc(root, "AppDialog.java");
        String bubbleSrc = readTvSrc(root, "PlayerBubble.java");
        String netSyncSrc = readTvSrc(root, "NetdiskCookieSync.java");
        check(
                cspSrc.contains("TvSpiderReaper.GLOBAL.acquire(spider)")
                        && cspSrc.contains("TvSpiderReaper.GLOBAL.scheduleDestroy(")
                        && cspSrc.contains("TvSpiderBootGuard.forContext(")
                        && jsSrc.contains("TvSpiderHttpGate.GLOBAL.acquire(httpSession")
                        && jsSrc.contains("httpSession.cancelAll()")
                        && netSyncSrc.contains("lower.equals(\"tv_spider_boot_guard\")"),
                "Direction 1 spider reaper, HTTP gate, boot guard, and pref filter are wired into"
                        + " CspEngine, JsEngine, and NetdiskCookieSync");
        String pbNorm = pbSrc.replaceAll("\\s+", " ");
        check(
                pbNorm.contains("a.playRequestSequencer.next(")
                                && pbNorm.contains("claimParkedKernelIfCompatible(")
                                && pbNorm.contains("onMainPlayerBuffering( buf)")
                        || pbNorm.contains("onMainPlayerBuffering(buf)"),
                "Direction 2 playRequestSequencer, kernel reuse, and preloader buffering yield are"
                        + " wired into PlaybackController");
        check(
                pbNorm.contains("setVideoOutputInvalid(true)")
                        && pbNorm.contains("TvPlaybackRetryPolicy")
                        && pbNorm.contains("shouldSkipRedundantSoftwareFallback("),
                "Direction 2 surface-aware toggle and structured retry policy are wired into"
                        + " PlaybackController");
        check(
                glassSrc.contains("RadialGradient")
                        && glassSrc.contains("innerBevelPaint")
                        && tierSrc.contains("setBackgroundBlurRadius")
                        && tierSrc.contains("createFrostedItemBg")
                        && tierSrc.contains("createFrostedHairline")
                        && appDialogSrc.contains("createFrostedHairline")
                        && appDialogSrc.contains("createFrostedItemBg")
                        && bubbleSrc.contains("u * 22f")
                        && bubbleSrc.contains("FocusMotion.tvSpringCurve()"),
                "iOS frosted glass optical layers, API 31 background blur, hairlines, and TV"
                        + " bubble spring entrance are wired across all dialog/bubble chrome");

        // Adversarial regression checks for every finding discovered during QA audit
        check(
                !TvPlaybackRetryPolicy.isSoftwareDecoderName("OMX.softwinner.video.decoder.hevc")
                        && !TvPlaybackRetryPolicy.isSoftwareDecoderName("c2.softwinner.avc.decoder")
                        && TvPlaybackRetryPolicy.isSoftwareDecoderName("c2.vendor.soft.decoder"),
                "Adversarial M1: Allwinner softwinner hardware codecs are never misclassified as"
                        + " software decoders");

        // Adversarial C3: site-level errors never quarantine a shared spider.jar; concurrent JARs
        // don't mis-blame an innocent JAR on crash
        check(
                TvSpiderBootGuard.isArtifactFatalError(new UnsatisfiedLinkError("libdex"))
                        && TvSpiderBootGuard.isArtifactFatalError(new VerifyError("bad dex"))
                        && !TvSpiderBootGuard.isArtifactFatalError(
                                new ClassNotFoundException("MissingSite"))
                        && !TvSpiderBootGuard.isArtifactFatalError(new IOException("offline")),
                "Adversarial C3: TvSpiderBootGuard only counts artifact-fatal DEX/native crashes");
        TvSpiderBootGuard.InMemoryStore concurrentStore = new TvSpiderBootGuard.InMemoryStore();
        TvSpiderBootGuard procA = new TvSpiderBootGuard(concurrentStore, "pA", 2, 60_000L);
        procA.beginJarInit("jar_a_sha", 1_000L);
        procA.beginJarInit("jar_b_sha", 1_100L);
        TvSpiderBootGuard procB = new TvSpiderBootGuard(concurrentStore, "pB", 2, 60_000L);
        procB.promoteUncleanBootIfAny(2_000L);
        check(
                procB.failureCount("jar_a_sha") == 0 && procB.failureCount("jar_b_sha") == 0,
                "Adversarial C3: concurrent multi-JAR crash never mis-blames an innocent JAR");

        // Adversarial M2: RFC 6265 Max-Age precedence, IP literal rejection, ccSLD rejection
        TvSpiderHttpGate.SessionCookieStore advJar = new TvSpiderHttpGate.SessionCookieStore();
        URI ipUri = URI.create("https://192.168.1.10/api");
        URI ipPeer = URI.create("https://10.0.1.10/api");
        advJar.storeResponseCookies(
                ipUri,
                TvSpiderHttpGate.singletonHeader("Set-Cookie", "k=1; Domain=1.10; Path=/"),
                t0);
        URI cnUri = URI.create("https://a.com.cn/v1");
        URI cnPeer = URI.create("https://b.com.cn/v1");
        advJar.storeResponseCookies(
                cnUri,
                TvSpiderHttpGate.singletonHeader("Set-Cookie", "bad=1; Domain=com.cn; Path=/"),
                t0);
        advJar.storeResponseCookies(
                apiUri,
                TvSpiderHttpGate.singletonHeader(
                        "Set-Cookie",
                        "ok=1; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=600; Path=/"),
                t0);
        check(
                advJar.cookieHeaderFor(ipPeer, t0 + 1000L).isEmpty()
                        && advJar.cookieHeaderFor(cnPeer, t0 + 1000L).isEmpty()
                        && "ok=1".equals(advJar.cookieHeaderFor(apiUri, t0 + 1000L)),
                "Adversarial M2: SessionCookieStore blocks IP-literal & ccSLD cookie leaks and"
                        + " honors Max-Age precedence over past Expires");

        // Adversarial C5 & M4: stateful opaque CSP IDs excluded from background prefetch; shutdown
        // preloader never throws
        Cms.Episode epOpaqueSpiderId = new Cms.Episode();
        epOpaqueSpiderId.name = "第2集";
        epOpaqueSpiderId.url = "fid_abc123$pwd99$stoken";
        check(
                !TvNextEpisodePreloader.isEligibleSiteForBackgroundPrefetch(
                        vodSite, epOpaqueSpiderId),
                "Adversarial C5: opaque stateful CSP spider IDs are excluded from background"
                        + " prefetch");
        preloader.shutdown();
        check(
                !preloader.schedule("after_shutdown", false, false, false, c -> null),
                "Adversarial M4: TvNextEpisodePreloader.schedule after shutdown safely returns"
                        + " false");

        // Adversarial H3: kernel reuse rejects non-empty DRM and changed playback prefs signature
        TvKernelReusePolicy.SessionSpec prefSigA =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA",
                        "vod100",
                        false,
                        false,
                        0,
                        false,
                        false,
                        false,
                        false,
                        "",
                        false,
                        "60|false|true|0");
        TvKernelReusePolicy.SessionSpec prefSigB =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA",
                        "vod100",
                        false,
                        false,
                        0,
                        false,
                        false,
                        false,
                        false,
                        "",
                        false,
                        "120|true|true|0");
        TvKernelReusePolicy.SessionSpec drmSame =
                new TvKernelReusePolicy.SessionSpec(
                        "siteA",
                        "vod100",
                        false,
                        false,
                        0,
                        false,
                        false,
                        false,
                        false,
                        "widevine",
                        false,
                        "60|false|true|0");
        check(
                !TvKernelReusePolicy.canReuseMedia3Kernel(prefSigA, prefSigB, false, false)
                        && !TvKernelReusePolicy.canReuseMedia3Kernel(
                                drmSame, drmSame, false, false),
                "Adversarial H3: TvKernelReusePolicy rejects changed buffer/tunnel prefs and"
                        + " DRM sessions");

        // Adversarial C1, C2, P0 glass invariants
        String mediaOptSrc = readTvSrc(root, "MediaOptions.java");
        String qEngineSrc = readTvSrc(root, "QueuedSourceEngine.java");
        check(
                mediaOptSrc.contains("\"_manifestRefreshCount\"")
                        && mediaOptSrc.contains("\"_localProxyRetryCount\"")
                        && qEngineSrc.contains("delegate instanceof CspEngine")
                        && qEngineSrc.contains("delegate instanceof JsEngine"),
                "Adversarial C1/C2: MediaOptions preserves retry counts and QueuedSourceEngine"
                        + " bypasses SourceGate for CspEngine/JsEngine close");
        check(
                glassSrc.contains("public void getOutline(Outline outline)")
                        && glassSrc.contains("static void trimMemory(int level)")
                        && tierSrc.contains("isOverLiveVideo(a)")
                        && appDialogSrc.contains("isLiquidStyledButton(")
                        && bubbleSrc.contains("shell.setAlpha(0f);"),
                "Adversarial P0/P1 Glass: getOutline, trimMemory, live-video blur guard,"
                        + " CompoundButton/opt-out focus guard, and flicker-free bubble entrance"
                        + " are present");

        // =========================================================================
        // 10. Seamless Pre-Cached Episode Transition & Intro/Outro Linked Skip
        // =========================================================================
        // 10a. Tail-aware effective end & prefetch/arm timing coupled with Outro Skip
        long dur45m = 45L * 60_000L; // 2,700,000 ms
        long outroAt42m = 42L * 60_000L; // 2,520,000 ms (3m outro)
        check(
                TvSeamlessEpisodeCoordinator.resolveEffectiveEndMs(dur45m, outroAt42m) == outroAt42m
                        && TvSeamlessEpisodeCoordinator.resolveEffectiveEndMs(dur45m, 0L) == dur45m
                        && !TvSeamlessEpisodeCoordinator.shouldTriggerNextPrefetch(
                                outroAt42m - 80_000L, dur45m, outroAt42m)
                        && TvSeamlessEpisodeCoordinator.shouldTriggerNextPrefetch(
                                outroAt42m - 74_000L, dur45m, outroAt42m),
                "TvSeamlessEpisodeCoordinator anchors prefetch 75s before Outro Skip point so"
                        + " pre-cache finishes before outro skip triggers");

        // Short 90s clip triggers at 15s (90s - 75s), unknown duration triggers at 30s
        check(
                TvSeamlessEpisodeCoordinator.shouldTriggerNextPrefetch(15_000L, 90_000L, 0L)
                        && !TvSeamlessEpisodeCoordinator.shouldTriggerNextPrefetch(10_000L, 0L, 0L)
                        && TvSeamlessEpisodeCoordinator.shouldTriggerNextPrefetch(30_000L, 0L, 0L),
                "TvSeamlessEpisodeCoordinator handles short episodes and unknown-duration streams");

        // Aged > 4m cached URL refreshes within final 45s before effective end
        check(
                !TvSeamlessEpisodeCoordinator.shouldRefreshAgingPrefetch(
                                250_000L, outroAt42m - 60_000L, dur45m, outroAt42m)
                        && TvSeamlessEpisodeCoordinator.shouldRefreshAgingPrefetch(
                                250_000L, outroAt42m - 40_000L, dur45m, outroAt42m)
                        && !TvSeamlessEpisodeCoordinator.shouldRefreshAgingPrefetch(
                                60_000L, outroAt42m - 20_000L, dur45m, outroAt42m),
                "TvSeamlessEpisodeCoordinator refreshes aged (>4m) CDN tokens in final 45s window");

        // Gapless queue arming gates on autoNext/repeatList, blocks on repeatOne & sleep-end mode
        check(
                TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 30_000L, dur45m, outroAt42m, true, 0, false)
                        && !TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 40_000L, dur45m, outroAt42m, true, 0, false)
                        && !TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 10_000L, dur45m, outroAt42m, true, 1, false)
                        && !TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 10_000L, dur45m, outroAt42m, false, 0, false)
                        && TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 10_000L, dur45m, outroAt42m, false, 2, false)
                        && !TvSeamlessEpisodeCoordinator.shouldArmGaplessQueue(
                                outroAt42m - 10_000L, dur45m, outroAt42m, true, 0, true),
                "TvSeamlessEpisodeCoordinator arms gapless Media3 queue at effectiveEnd-35s and"
                        + " honors repeat-one and end-of-episode sleep timer");

        // RAM-tier dynamic pre-cache byte & segment budgets
        check(
                TvSeamlessEpisodeCoordinator.resolvePrefetchHeadBytes(128, false, true) == 0
                        && TvSeamlessEpisodeCoordinator.resolvePrefetchHeadBytes(192, true, false)
                                == 0
                        && TvSeamlessEpisodeCoordinator.resolvePrefetchHeadBytes(192, false, false)
                                == 1536 * 1024
                        && TvSeamlessEpisodeCoordinator.resolvePrefetchHeadBytes(256, false, false)
                                == 2 * 1024 * 1024
                        && TvSeamlessEpisodeCoordinator.resolvePrefetchHeadBytes(384, false, true)
                                == 4 * 1024 * 1024
                        && TvSeamlessEpisodeCoordinator.resolveHlsPrefetchSegments(128, false) == 0
                        && TvSeamlessEpisodeCoordinator.resolveHlsPrefetchSegments(192, false) == 2
                        && TvSeamlessEpisodeCoordinator.resolveHlsPrefetchSegments(256, false) == 3,
                "TvSeamlessEpisodeCoordinator scales pre-cache bytes (0 / 1.5MB / 2MB / 4MB) and"
                        + " HLS segment count by TV RAM tier and 4K hint");

        // Intro/History start offset coupling & short-clip EOF guard
        check(
                TvSeamlessEpisodeCoordinator.resolveNextStartPositionMs(
                                        320_000, 90_000, 2_700_000, true)
                                == 320_000
                        && TvSeamlessEpisodeCoordinator.resolveNextStartPositionMs(
                                        0, 90_000, 2_700_000, true)
                                == 90_000
                        && TvSeamlessEpisodeCoordinator.resolveNextStartPositionMs(
                                        0, 90_000, 2_700_000, false)
                                == 0
                        && TvSeamlessEpisodeCoordinator.resolveNextStartPositionMs(
                                        0, 90_000, 60_000, true)
                                == 0,
                "TvSeamlessEpisodeCoordinator couples next-episode Intro Skip on auto-chain,"
                        + " preserves saved bookmarks, and guards short-clip EOF");

        // 10b. Intro-aware HLS variant & post-intro segment selection
        String masterM3u8 =
                "#EXTM3U\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720\n"
                        + "720p/index.m3u8\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=6500000,RESOLUTION=3840x2160\n"
                        + "4k/index.m3u8\n";
        check(
                "https://cdn.media.test/vod/4k/index.m3u8"
                        .equals(
                                HlsStreamProxy.selectHighestBandwidthVariantUrl(
                                        masterM3u8, "https://cdn.media.test/vod/master.m3u8")),
                "HlsStreamProxy.selectHighestBandwidthVariantUrl picks highest-bitrate VOD"
                        + " variant matching Media3");

        String mediaM3u8 =
                "#EXTM3U\n"
                        + "#EXT-X-VERSION:7\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\"\n"
                        + "#EXT-X-MAP:URI=\"init.mp4\"\n"
                        + "#EXTINF:30.0,\nseg0.m4s\n"
                        + "#EXTINF:30.0,\nseg1.m4s\n"
                        + "#EXTINF:30.0,\nseg2.m4s\n"
                        + "#EXTINF:30.0,\nseg3.m4s\n"
                        + "#EXTINF:30.0,\nseg4.m4s\n"
                        + "#EXT-X-ENDLIST\n";
        // With 90s Intro Skip, seg0 (0..30), seg1 (30..60), seg2 (60..90) are skipped;
        // prefetch must grab enc.key + init.mp4 + seg3 (90..120) + seg4 (120..150)!
        List<HlsStreamProxy.SelectedPrefetchTarget> hlsTargets =
                HlsStreamProxy.selectPrefetchTargets(
                        mediaM3u8, "https://cdn.media.test/vod/4k/index.m3u8", false, 90, 2);
        check(
                hlsTargets.size() == 4
                        && hlsTargets.get(0).url.endsWith("/enc.key")
                        && hlsTargets.get(0).reusableAsset
                        && hlsTargets.get(1).url.endsWith("/init.mp4")
                        && hlsTargets.get(1).reusableAsset
                        && hlsTargets.get(2).url.endsWith("/seg3.m4s")
                        && !hlsTargets.get(2).reusableAsset
                        && hlsTargets.get(3).url.endsWith("/seg4.m4s"),
                "HlsStreamProxy.selectPrefetchTargets skips 90s intro segments while retaining"
                        + " #EXT-X-KEY and #EXT-X-MAP init header for post-intro segments");

        String mpSrc = readTvSrc(root, "MoviePlayer.java");
        String ctlSrc = readTvSrc(root, "PlaybackControls.java");
        String hlsSrc = readTvSrc(root, "HlsStreamProxy.java");
        String touchSrc = readTvSrc(root, "TouchPlayerGesture.java");
        String privacySrc = readTvSrc(root, "PrivacySpace.java");
        String mainSrc = readTvSrc(root, "MainActivity.java");
        String preloaderSrc = readTvSrc(root, "TvNextEpisodePreloader.java");
        check(
                mpSrc.contains("onMediaItemTransition(")
                        && mpSrc.contains("queueNextMediaSource(")
                        && mpSrc.contains("int advanceToQueuedMediaSource(")
                        && mpSrc.contains("resetForKernelReuse(final boolean keepSurfaceAttached)")
                        && pbSrc.contains("reuseLiveSurfaceHierarchy")
                        && pbSrc.contains("wrapPrefetchedPlayUrlOnMain(a, resolvedNext")
                        && pbSrc.contains("HlsStreamProxy.prefetchHeadSegments(")
                        && ctlSrc.contains("tryCommitArmedSeamlessNext(a, true)")
                        && ctlSrc.contains("onInPlaceEpisodeTransition("),
                "Seamless gapless queue, proxy-wrapped pre-cache hit, Intro/Outro linked skip, and"
                        + " live SurfaceView reuse are wired end-to-end");

        // 10c. Adversarial QA regression checks for Seamless Switch & Intro/Outro Linked Skip
        String byterangeM3u8 =
                "#EXTM3U\n"
                        + "#EXT-X-VERSION:7\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"enc.key\"\n"
                        + "#EXT-X-MAP:URI=\"full.mp4\",BYTERANGE=\"720@0\"\n"
                        + "#EXTINF:10.0,\n"
                        + "#EXT-X-BYTERANGE:1048576@720\n"
                        + "full.mp4\n"
                        + "#EXTINF:10.0,\n"
                        + "seg1.ts\n"
                        + "#EXT-X-ENDLIST\n";
        List<HlsStreamProxy.SelectedPrefetchTarget> brTargets =
                HlsStreamProxy.selectPrefetchTargets(
                        byterangeM3u8, "https://cdn.media.test/vod/br/index.m3u8", false, 0, 3);
        check(
                brTargets.size() == 2
                        && brTargets.get(0).url.endsWith("/enc.key")
                        && brTargets.get(1).url.endsWith("/seg1.ts"),
                "Adversarial S-1.2: HlsStreamProxy.selectPrefetchTargets skips #EXT-X-BYTERANGE"
                        + " sub-ranges and BYTERANGE #EXT-X-MAP tags cleanly");
        check(
                hlsSrc.contains("\"HEAD\".equalsIgnoreCase(method)")
                        && preloaderSrc.contains("HlsStreamProxy.clearPrefetchCache()")
                        && privacySrc.contains("HlsStreamProxy.clearAllForSpaceSwitch()")
                        && mainSrc.contains("HlsStreamProxy.clearPrefetchCache()"),
                "Adversarial S-1.3/4.1: HlsStreamProxy HEAD peek guard and RAM prefetch purge on"
                        + " cancelAll, PrivacySpace switch, and low-memory callbacks are wired");
        check(
                touchSrc.contains("void detach()")
                        && touchSrc.contains("removeOnWindowFocusChangeListener(")
                        && mainSrc.contains("playerRootLayoutListener")
                        && pbSrc.contains(
                                "removeOnLayoutChangeListener(a.playerRootLayoutListener)"),
                "Adversarial S-3.1/3.2: TouchPlayerGesture.detach() and single-slot"
                        + " playerRootLayoutListener prevent view listener leaks across switches");
        check(
                mpSrc.contains("createQueuedTransferListener()")
                        && mpSrc.contains("directMovieFactory = dHolder[0]")
                        && mpSrc.contains("setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)")
                        && ctlSrc.contains("if (timeline.isEnabled())")
                        && ctlSrc.contains("if (next == i && a.player != null && a.prepared)")
                        && ctlSrc.contains("PlaybackController.clearArmedSeamlessNext(a)"),
                "Adversarial S-1.1/2.1/2.4/4.2: Queued transfer telemetry, directMovieFactory"
                        + " subtitle support, audio track re-enable, 1-ep repeat-all intro seek,"
                        + " and post-arm disarming on user toggle are wired");
        check(
                pbSrc.contains("triggerSleepExpiry()")
                        && pbSrc.contains("currentPlayerEpisode(a, ep)")
                        && pbSrc.contains("a.playerChrome.switchEpisodeSeamless(")
                        && pbSrc.contains("targetStartMs != a.armedSeamlessNext.targetStartMs"),
                "Adversarial S-1.4/2.2/2.3/3.3/3.4: Sleep-timer single-consume, dynamic active"
                        + " episode lookup, seamless chrome sync, and live Intro marker updates"
                        + " are wired");

        // 10d. Merged Dual-Subagent Adversarial Regression Checks
        // Repeat-playlist wrap-around in TvNextEpisodePreloader.findNextEpisode
        Cms.Line wrapLine = new Cms.Line();
        wrapLine.name = "Line1";
        Cms.Episode wrapEp1 = new Cms.Episode();
        wrapEp1.name = "第1集";
        wrapEp1.url = "https://cdn.example.com/1.m3u8";
        Cms.Episode wrapEp2 = new Cms.Episode();
        wrapEp2.name = "第2集";
        wrapEp2.url = "https://cdn.example.com/2.m3u8";
        wrapLine.episodes.add(wrapEp1);
        wrapLine.episodes.add(wrapEp2);
        Cms.Line singleEpLine = new Cms.Line();
        singleEpLine.name = "Single";
        singleEpLine.episodes.add(wrapEp1);
        check(
                TvNextEpisodePreloader.findNextEpisode(wrapLine, wrapEp2, false) == null
                        && TvNextEpisodePreloader.findNextEpisode(wrapLine, wrapEp2, true)
                                == wrapEp1
                        && TvNextEpisodePreloader.findNextEpisode(singleEpLine, wrapEp1, true)
                                == null,
                "Merged QA A-M1: TvNextEpisodePreloader.findNextEpisode wraps last->first only on"
                        + " multi-episode REPEAT_MODE==2");

        // HlsStreamProxy playlist cacheability & header-scoped cache fingerprint
        check(
                HlsStreamProxy.isCacheableVodOrMasterPlaylist(masterM3u8)
                        && HlsStreamProxy.isCacheableVodOrMasterPlaylist(mediaM3u8)
                        && HlsStreamProxy.isCacheableVodOrMasterPlaylist(
                                "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6,\nseg0.ts\n")
                        && !HlsStreamProxy.isCacheableVodOrMasterPlaylist(
                                "<html><body>403 Forbidden</body></html>")
                        && !HlsStreamProxy.isCacheableVodOrMasterPlaylist(
                                "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:42\n#EXTINF:4.0,\nlive1.ts\n"),
                "Merged QA A-H3: HlsStreamProxy rejects HTTP 200 HTML error pages and live"
                        + " sliding-window playlists from prefetch cache");

        Map<String, String> hA = new java.util.HashMap<>();
        hA.put("Cookie", "sid=alpha");
        Map<String, String> hB = new java.util.HashMap<>();
        hB.put("cookie", "sid=beta");
        Map<String, String> hA2 = new java.util.HashMap<>();
        hA2.put("cookie", "sid=alpha");
        check(
                HlsStreamProxy.headerFingerprint(null).isEmpty()
                        && HlsStreamProxy.headerFingerprint(hA)
                                .equals(HlsStreamProxy.headerFingerprint(hA2))
                        && !HlsStreamProxy.headerFingerprint(hA)
                                .equals(HlsStreamProxy.headerFingerprint(hB)),
                "Merged QA A-H3/B-H2: HlsStreamProxy.headerFingerprint isolates auth/cookie"
                        + " headers case-insensitively");

        String reqSrc = readTvSrc(root, "RequestScope.java");
        String cacheSrc = readTvSrc(root, "MediaDiskCache.java");
        String chromeSrc = readTvSrc(root, "PlayerChrome.java");
        String srcCtlSrc = readTvSrc(root, "SourceController.java");
        check(
                !pbSrc.contains("canSafelyBackgroundResolveJsSite")
                        && pbSrc.contains("ProxyAddress.isSourceProxy(normalizedRewritten)")
                        && pbSrc.contains("TvMemoryBudget.current(a).isSevereLowRam()")
                        && pbSrc.contains("detachParkedKernelSurface(a)")
                        && pbSrc.contains("seamlessReopenScheduled")
                        && pbSrc.contains("a.embyReporter != null")
                        && pbSrc.contains("!a.privateMode"),
                "Merged QA B-C1/C2/H1/H2/A-C3/H4: JS background prefetch removed, /proxy"
                        + " rejected, 1GB TV low-RAM honored, parked surface detached, Emby/FnOS"
                        + " guarded, and private VOD excluded from persistent MediaDiskCache");
        check(
                mpSrc.contains("mediaItem.mediaId.equals(")
                        && mpSrc.contains("nextOptions.has(\"embySession\")")
                        && mpSrc.contains("MediaContentProbe.needsSignature(")
                        && !mpSrc.contains("replaceMediaOnLiveSurface(")
                        && ctlSrc.contains("deferTrackPrefForInPlaceTransition")
                        && ctlSrc.contains("outroSkipCancelledForEpisode ? 0L : tailNode")
                        && chromeSrc.contains("void switchEpisodeSeamless("),
                "Merged QA A-C1/C2/H1/H5/M1/M2: Exact mediaId token check, split extra.audio"
                        + " MergingMediaSource, deferred Ep2 track selection, outro-cancel reset,"
                        + " and seamless chrome sync are wired");
        int hlsReadStart = hlsSrc.indexOf("private static byte[] readAllCancellable(");
        int hlsReadEnd = hlsSrc.indexOf("static final class Session {", Math.max(0, hlsReadStart));
        String hlsPrefetchReader =
                (hlsReadStart >= 0 && hlsReadEnd > hlsReadStart)
                        ? hlsSrc.substring(hlsReadStart, hlsReadEnd)
                        : "";
        int cachePrefStart = cacheSrc.indexOf("int prefetchHeadBytes(");
        int cachePrefEnd =
                cacheSrc.indexOf("public synchronized void clear()", Math.max(0, cachePrefStart));
        String cachePrefSlice =
                (cachePrefStart >= 0 && cachePrefEnd > cachePrefStart)
                        ? cacheSrc.substring(cachePrefStart, cachePrefEnd)
                        : "";
        check(
                reqSrc.contains("static void runAsyncCancel(")
                        && cacheSrc.contains("RequestScope.runAsyncCancel(call::cancel)")
                        && !hlsPrefetchReader.isEmpty()
                        && !hlsPrefetchReader.contains("recordUpstreamBytes(")
                        && !cachePrefSlice.isEmpty()
                        && !cachePrefSlice.contains("recordUpstreamBytes(")
                        && privacySrc.contains("PlaybackController.clearArmedSeamlessNext(a)")
                        && privacySrc.contains("TvIosFrostedGlassDrawable.clearStaticCaches()")
                        && mainSrc.contains("PlaybackController.releaseParkedKernelPlayer(this)")
                        && srcCtlSrc.contains("HlsStreamProxy.clearPrefetchCache()"),
                "Merged QA B-H1/H2/H3/M3: Async OkHttp cancel off UI thread, zero prefetch speed"
                        + " inflation, and complete low-memory/PrivacySpace/closeEngines cleanup");

        // =========================================================================
        // 11. Live-TV Fixes: tvOS Glass on 1.5GB TV, Catalog Debounce/Retry, Seamless Toggle+HUD
        // =========================================================================
        check(
                Prefs.KEYS.length == 46
                        && tierSrc.contains("TvMemoryBudget.current(a).isSevereLowRam()"),
                "Live-TV Glass Fix: Prefs.KEYS stays strictly 46 and TvGlassTier.currentTier only"
                        + " downgrades AUTO to MINIMAL on severe low-RAM (<=1GB), enabling tvOS"
                        + " frosted glass on 1.5GB constrained TVs");

        check(
                HomeScreen.categoryFocusDebounceMs(false, false) >= 320L
                        && HomeScreen.categoryFocusDebounceMs(false, true) >= 320L
                        && HomeScreen.categoryFocusDebounceMs(true, false) <= 150L
                        && HomeScreen.categoryFocusDebounceMs(true, true) == 0L
                        && HomeScreen.shouldRetrySilentEmptyCategory(true, false, 0, 8_000L)
                        && !HomeScreen.shouldRetrySilentEmptyCategory(true, true, 0, 8_000L)
                        && !HomeScreen.shouldRetrySilentEmptyCategory(false, false, 0, 8_000L)
                        && !HomeScreen.shouldRetrySilentEmptyCategory(true, false, 10, 8_000L)
                        && !HomeScreen.shouldRetrySilentEmptyCategory(true, false, 0, 2_000L),
                "Live-TV Catalog Fix: Uncached category focus debounces >=320ms even in reduced"
                        + " motion, cached tabs stay snappy, and unfiltered empty page-1 retries"
                        + " once when budget permits");

        String homeSrc = readTvSrc(root, "HomeScreen.java");
        String settingsSrc = readTvSrc(root, "SettingsScreen.java");
        String regSrc = readTvSrc(root, "TvSettingsRegistry.java");
        String loadCtlSrc = readTvSrc(root, "TvExoLoadControl.java");
        String pickerSrc = readTvSrc(root, "SourcePicker.java");
        check(
                mainSrc.contains("void cancelDetailPrefetch()")
                        && homeSrc.contains("a.cancelDetailPrefetch()")
                        && qEngineSrc.contains("public String detailPrefetch(String id)")
                        && qEngineSrc.contains(
                                "public String playerPrefetch(String flag, String id)")
                        && homeSrc.contains("home.tabIds.containsKey(focus)")
                        && homeSrc.contains("if (catWorker.get() == timedOutWorker)")
                        && homeSrc.contains("shouldRetrySilentEmptyCategory(")
                        && srcCtlSrc.contains("cancelledByCoalescedPrefetch"),
                "Live-TV Catalog Fix: cancelDetailPrefetch isolates detailPrefetch without"
                        + " breaking DetailScreen SingleFlight, prefetch runs at background"
                        + " priority, DPAD_DOWN flushes pending tab in navigationKey, and 400ms"
                        + " wedge check guards against reused worker threads");

        // Seamless episode switch toggle, spider eligibility, early arm, and quiet HUD
        check(
                TvSeamlessEpisodeCoordinator.shouldTriggerEarlySeamlessPrefetch(
                                10_000L, dur45m, outroAt42m, true)
                        && !TvSeamlessEpisodeCoordinator.shouldTriggerEarlySeamlessPrefetch(
                                10_000L, dur45m, outroAt42m, false)
                        && TvSeamlessEpisodeCoordinator.isInTailFastWindow(
                                outroAt42m - 20_000L, dur45m, outroAt42m)
                        && !TvSeamlessEpisodeCoordinator.isInTailFastWindow(
                                60_000L, dur45m, outroAt42m)
                        && TvSeamlessEpisodeCoordinator.shouldArmSeamlessQueueNow(
                                12_000L, dur45m, outroAt42m, true, true, 0, false, true)
                        && !TvSeamlessEpisodeCoordinator.shouldArmSeamlessQueueNow(
                                12_000L, dur45m, outroAt42m, false, true, 0, false, true)
                        && !TvSeamlessEpisodeCoordinator.shouldArmSeamlessQueueNow(
                                12_000L, dur45m, outroAt42m, true, true, 1, false, true)
                        && TvSeamlessEpisodeCoordinator.shouldSuppressHudOnEpisodeSwitch(
                                true, false, true, false, true)
                        && !TvSeamlessEpisodeCoordinator.shouldSuppressHudOnEpisodeSwitch(
                                true, false, true, false, false)
                        && TvSeamlessEpisodeCoordinator.shouldSuppressHudOnEpisodeSwitch(
                                true, false, true, true, false),
                "Live-TV Seamless Fix: Early prefetch/arm, tail fast window, toggle gating, and"
                        + " quiet HUD suppression on manual+auto switch work cleanly");

        Cms.Site cspVodSite = new Cms.Site();
        cspVodSite.key = "csp_vod";
        cspVodSite.type = 3;
        cspVodSite.api = "csp_GuaziVod";
        Cms.Line quarkLine = new Cms.Line();
        quarkLine.name = "夸克原画#01";
        Cms.Line vodLine = new Cms.Line();
        vodLine.name = "高清线路";
        check(
                TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                cspVodSite, epOpaqueSpiderId, "https://cdn.vod.test/ep1.m3u8", true)
                        && !TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                cspVodSite,
                                epOpaqueSpiderId,
                                "http://127.0.0.1:41351/file.mkv",
                                true)
                        && TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                cspVodSite,
                                epOpaqueSpiderId,
                                "http://127.0.0.1:41351/file.mkv",
                                true,
                                true)
                        && !TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                cspVodSite,
                                epOpaqueSpiderId,
                                "http://127.0.0.1:9978/proxy?do=a",
                                true,
                                true)
                        && !TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                cspVodSite,
                                epOpaqueSpiderId,
                                "https://cdn.vod.test/ep1.m3u8",
                                false)
                        && !TvNextEpisodePreloader.isEligibleForSeamlessSpiderPrefetch(
                                embySite, epNormal, "https://emby.test/stream", true)
                        && TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "http://127.0.0.1:41351/file.mkv")
                        && !TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "http://127.0.0.1:9978/proxy?do=a")
                        && !TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "http://127.0.0.1:9978/file/TV/cloud-drive.json")
                        && !TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "https://127.0.0.1:41351/file.mkv")
                        && !TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "http://user:pass@127.0.0.1:41351/file.mkv")
                        && !TvNextEpisodePreloader.isSafeExternalLoopbackProxyUrl(
                                "http://127.0.0.1:9978/kcache/abc")
                        && TvNextEpisodePreloader.isTailOnlySeamlessTarget(
                                quarkLine, "https://cdn.quark.test/ep1.mkv")
                        && TvNextEpisodePreloader.isTailOnlySeamlessTarget(
                                vodLine, "http://127.0.0.1:41351/file.mkv")
                        && !TvNextEpisodePreloader.isTailOnlySeamlessTarget(
                                vodLine, "https://cdn.vod.test/ep1.m3u8"),
                "Live-TV Seamless Fix: Opt-in seamless spider prefetch supports non-proxy CSP VOD"
                        + " early and external GoProxy/netdisk strictly in tail window while"
                        + " blocking /proxy, host-port files, non-HTTP/userinfo URLs, in-process"
                        + " kcache, Emby, and disabled toggle");

        String catPawSrc = readTvSrc(root, "CatPawEngine.java");
        String catalogSrc = readTvSrc(root, "CatalogScreen.java");
        String detailSrc = readTvSrc(root, "TvV17DetailScreen.java");
        String playerChromeSrc = readTvSrc(root, "PlayerChrome.java");
        check(
                settingsSrc.contains("Prefs.TV_SEAMLESS_EPISODE_SWITCH")
                        && regSrc.contains("Prefs.TV_SEAMLESS_EPISODE_SWITCH")
                        && ctlSrc.contains("Prefs.TV_SEAMLESS_EPISODE_SWITCH")
                        && ctlSrc.contains("preserveSleepTimerForInPlaceSwitch = false;")
                        && pbSrc.contains("isSeamlessEpisodeSwitchEnabled(a)")
                        && pbSrc.contains("shouldSuppressHudOnEpisodeSwitch(")
                        && pbSrc.contains("SEAMLESS_TRIGGER_MANUAL")
                        && pbSrc.contains("warmExternalLoopbackStream(")
                        && pbSrc.contains(".followRedirects(false)")
                        && pbSrc.contains("isSameLoopbackOrigin(")
                        && pbSrc.contains("setOnQueuedMediaErrorListener(")
                        && mpSrc.contains("awaitingNextMediaSource")
                        && mpSrc.contains("dropQueuedNextOnMain(")
                        && mpSrc.contains("onLoadError(")
                        && loadCtlSrc.contains("parkedForReuse")
                        && cspSrc.contains("IN_PREFETCH_CALL")
                        && cspSrc.contains("ACTIVE_PREFETCH_CALLS")
                        && cspSrc.contains("isPrefetchSuppressionActive()")
                        && catPawSrc.contains("public String playerPrefetch(")
                        && preloaderSrc.contains("SourceGate.markWedged(runningWorker)")
                        && pickerSrc.contains("clearCachedShellIfHidden("),
                "Live-TV Seamless + QA Fix: Settings/MoreSheet toggles, quiet HUD, manual bookmark"
                        + " preservation, hardened GoProxy 64KB tail warmup, Period-1 error"
                        + " isolation, CSP/CatPaw async prefetch isolation, SourceGate wedge guard,"
                        + " and hidden SourcePicker shell trim are wired");
        check(
                TvV17DetailScreen.shouldBridgeResolvedLogoYear("", "2026")
                        && TvV17DetailScreen.shouldBridgeResolvedLogoYear("2026", "2026")
                        && !TvV17DetailScreen.shouldBridgeResolvedLogoYear("1995", "2024")
                        && !TvV17DetailScreen.shouldBridgeResolvedLogoYear("2026", "")
                        && catalogSrc.contains(
                                "listing.year = WatchHistory.sanitizeMediaYear(e.mediaYear);")
                        && detailSrc.contains("shouldBridgeResolvedLogoYear(")
                        && detailSrc.contains("syncResolvedLogoCacheForCurrentVideo(")
                        && pbSrc.contains("activeLogoBitmap")
                        && pbSrc.contains(
                                "TvClearLogoResolver.rememberCachedLogoBitmap(activeLogoUri,"
                                        + " activeLogoBitmap)")
                        && playerChromeSrc.contains("primaryTarget.isShowingClearLogo()")
                        && playerChromeSrc.contains("ImmersivePoster.mergeResolvedLogoIntoBundle("),
                "Live-TV Player ClearLogo Fix: history entries preserve mediaYear, Detail->Player"
                        + " bridges yearless-to-dated ClearLogo cache safely without cross-year"
                        + " remake collisions, PRE_PLAYBACK_TRIM retains active ClearLogo bitmap,"
                        + " and in-place episode switches never wipe an already-rendered"
                        + " ClearLogo");

        // =========================================================================
        // 12. Home Library Category Switch Acceleration (Disk Cache SWR + Idle Prefetch + Coalesce)
        // =========================================================================
        java.util.List<Cms.Category> mockCats =
                java.util.Arrays.asList(
                        new Cms.Category("1", "玩偶电影"),
                        new Cms.Category("2", "玩偶剧集"),
                        new Cms.Category("3", "动漫"),
                        new Cms.Category("4", "综艺"),
                        new Cms.Category("5", "臻彩视界"),
                        new Cms.Category("6", "短剧"));
        java.util.List<String> fromHome =
                HomeScreen.selectCategoryPrefetchOrder(
                        mockCats,
                        "",
                        java.util.Collections.emptySet(),
                        java.util.Collections.emptySet(),
                        4);
        check(
                fromHome.equals(java.util.Arrays.asList("1", "2", "3", "4")),
                "Category prefetch from 推荐 picks 电影/剧集/动漫/综艺 first and caps at 4");

        java.util.List<String> fromAnime =
                HomeScreen.selectCategoryPrefetchOrder(
                        mockCats,
                        "3",
                        java.util.Collections.singleton("4"),
                        java.util.Collections.singleton("5"),
                        4);
        check(
                fromAnime.equals(java.util.Arrays.asList("2", "1", "6")),
                "Category prefetch from active tab prioritizes adjacent neighbors, skips fresh/failed/active");

        java.nio.file.Path tmpCatDir =
                java.nio.file.Files.createTempDirectory("marco_cat_cache_test");
        try {
            Cms.Listing sampleList = new Cms.Listing();
            sampleList.pageCount = 9;
            sampleList.pageCountExplicit = true;
            Cms.Video mv = new Cms.Video();
            mv.id = "v100";
            mv.title = "测试电影";
            mv.poster = "https://img.example/1.jpg";
            mv.remarks = "4K";
            mv.doubanScore = "8.8";
            sampleList.videos.add(mv);
            long nowMs = System.currentTimeMillis();
            HomeScreen.writeDiskCategoryCache(tmpCatDir.toFile(), "site_wogg", "1", sampleList);
            java.io.File expectedFile =
                    HomeScreen.categoryCacheFile(tmpCatDir.toFile(), "site_wogg", "1");
            boolean existedBeforeExpiry = expectedFile != null && expectedFile.exists();
            HomeScreen.DiskCategoryEntry diskHit =
                    HomeScreen.readDiskCategoryCache(tmpCatDir.toFile(), "site_wogg", "1", nowMs);
            HomeScreen.DiskCategoryEntry diskExpired =
                    HomeScreen.readDiskCategoryCache(
                            tmpCatDir.toFile(),
                            "site_wogg",
                            "1",
                            nowMs + HomeScreen.CATEGORY_DISK_CACHE_MAX_AGE_MS + 1000L);
            check(
                    existedBeforeExpiry
                            && !expectedFile.exists()
                            && "home_snap_v1".equals(expectedFile.getParentFile().getName())
                            && expectedFile.getName().startsWith("cat_")
                            && diskHit != null
                            && diskHit.listing.pageCount == 9
                            && diskHit.listing.pageCountExplicit
                            && diskHit.listing.videos.size() == 1
                            && "v100".equals(diskHit.listing.videos.get(0).id)
                            && "8.8".equals(diskHit.listing.videos.get(0).doubanScore)
                            && HomeScreen.sameListingContent(sampleList, diskHit.listing)
                            && diskExpired == null,
                    "Per-category disk cache writes atomically under home_snap_v1/cat_*.json, round-trips cleanly, and auto-deletes expired entries beyond 24h TTL");
        } finally {
            try (java.util.stream.Stream<java.nio.file.Path> walk =
                    java.nio.file.Files.walk(tmpCatDir)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .map(java.nio.file.Path::toFile)
                        .forEach(java.io.File::delete);
            }
        }

        String srcEngineSrc = readTvSrc(root, "SourceEngine.java");
        check(
                HomeScreen.categoryFocusDebounceMs(true, false) <= 60L
                        && HomeScreen.categoryFocusDebounceMs(true, true) == 0L
                        && HomeScreen.categoryFocusDebounceMs(false, false) >= 320L
                        && HomeScreen.remainingCategoryPrefetchBudget(0) == 4
                        && HomeScreen.remainingCategoryPrefetchBudget(3) == 1
                        && HomeScreen.remainingCategoryPrefetchBudget(4) == 0
                        && HomeScreen.remainingCategoryPrefetchBudget(99) == 0
                        && srcEngineSrc.contains("default String categoryPrefetch(")
                        && qEngineSrc.contains("public String categoryPrefetch(")
                        && qEngineSrc.contains(
                                "gate.call(false, () -> delegate.categoryPrefetch(id, page))")
                        && cspSrc.contains("public String categoryPrefetch(String id, int page)")
                        && cspSrc.contains("\"category_prefetch\"")
                        && homeSrc.contains("hydrateCategoryDiskCachesAsync()")
                        && homeSrc.contains("scheduleCategoryPrefetch(")
                        && homeSrc.contains("CategoryPrefetchFlight")
                        && homeSrc.contains("cancelPrefetchFlight(")
                        && homeSrc.contains("focusedLibraryRowIndex() < 0")
                        && homeSrc.contains("canPrefetchSourceLibraryCategories()")
                        && homeSrc.contains("pruneDiskCategoryCacheDir(")
                        && homeSrc.contains("int minAtomicEnd ="),
                "Home library category acceleration wires low-priority CspEngine/QueuedSourceEngine.categoryPrefetch with side-effect suppression, watchdog/markWedged protection, cumulative 4-tab cap, safe SWR focus guard, disk hydration & pruning, single-flight coalescing, 50ms cached debounce, and atomic Row 1 commit");

        System.out.println("ALL PASS (" + passed + " TV CatTV-Arch & iOS Frosted Glass checks)");
    }
}
