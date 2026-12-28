// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Smart next-episode preloader with strict main-player buffering yield.
 *
 * <p>After the active VOD episode plays steadily past {@link #STABLE_PLAYBACK_DELAY_MS}, resolves
 * the next episode's playback URL (for non-interactive VOD sources) and optionally warms its first
 * {@link #PREFETCH_HEAD_BYTES} into {@link MediaDiskCache}. Whenever the main player enters
 * buffering, any in-flight prefetch is aborted immediately and enters a {@link
 * #BUFFERING_COOLDOWN_MS} cooldown so main playback bandwidth is never starved.
 */
final class TvNextEpisodePreloader {
    static final long STABLE_PLAYBACK_DELAY_MS = 8_000L;
    static final long BUFFERING_COOLDOWN_MS = 15_000L;
    static final long CACHE_TTL_MS = 10L * 60L * 1000L;
    static final int PREFETCH_HEAD_BYTES = 1024 * 1024;
    private static final int MAX_CACHE_ENTRIES = 2;

    interface Clock {
        long nowMs();
    }

    interface Resolver {
        PrefetchedEpisode resolve(AtomicBoolean cancelled) throws Exception;
    }

    static final class PrefetchedEpisode {
        final String episodeKey;
        final String playUrl;
        final Map<String, String> headers;
        final String mediaJson;
        final long resolvedAtMs;

        PrefetchedEpisode(
                String episodeKey,
                String playUrl,
                Map<String, String> headers,
                String mediaJson,
                long resolvedAtMs) {
            this.episodeKey = episodeKey == null ? "" : episodeKey;
            this.playUrl = playUrl == null ? "" : playUrl;
            this.headers =
                    headers == null
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.mediaJson = mediaJson == null ? "{}" : mediaJson;
            this.resolvedAtMs = resolvedAtMs;
        }

        boolean isFresh(long nowMs, long ttlMs) {
            long age = nowMs - resolvedAtMs;
            return !playUrl.isEmpty() && age >= 0L && age <= ttlMs;
        }
    }

    private final Object lock = new Object();
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService worker;
    private final long stableDelayMs;
    private final long cooldownMs;
    private final long cacheTtlMs;

    private boolean mainBuffering;
    private long cooldownUntilMs;
    private volatile boolean shutdown;
    private String scheduledKey = "";
    private ScheduledFuture<?> delayedTask;
    private Future<?> activeFuture;
    private AtomicBoolean activeCancelFlag;
    private RequestScope activeRequestScope;
    private Thread activeWorkerThread;
    private AtomicBoolean activeWorkerRunToken;

    private final Map<String, PrefetchedEpisode> cache =
            new LinkedHashMap<String, PrefetchedEpisode>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, PrefetchedEpisode> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            };

    TvNextEpisodePreloader() {
        this(
                System::currentTimeMillis,
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "marco-tv-next-prefetch-timer");
                            t.setDaemon(true);
                            return t;
                        }),
                Executors.newSingleThreadExecutor(
                        r -> {
                            Thread t = new Thread(r, "marco-tv-next-prefetch");
                            t.setDaemon(true);
                            return t;
                        }),
                STABLE_PLAYBACK_DELAY_MS,
                BUFFERING_COOLDOWN_MS,
                CACHE_TTL_MS);
    }

    TvNextEpisodePreloader(
            Clock clock,
            ScheduledExecutorService scheduler,
            ExecutorService worker,
            long stableDelayMs,
            long cooldownMs,
            long cacheTtlMs) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.scheduler = scheduler;
        this.worker = worker;
        this.stableDelayMs = Math.max(0L, stableDelayMs);
        this.cooldownMs = Math.max(0L, cooldownMs);
        this.cacheTtlMs = Math.max(1000L, cacheTtlMs);
    }

    static boolean shouldPrefetch(
            boolean isLive,
            boolean privateMode,
            boolean lowRamDevice,
            boolean hasNextEpisode,
            boolean mainBuffering,
            long nowMs,
            long cooldownUntilMs) {
        if (isLive || privateMode || lowRamDevice || !hasNextEpisode) return false;
        if (mainBuffering) return false;
        return nowMs >= cooldownUntilMs;
    }

    /**
     * Excludes interactive/stateful sources (Live, Emby/Fnos play-session APIs, Magnet, Push/Share
     * pages, and stateful CSP/JS spider plugins whose {@code playerContent()} may mutate static
     * proxy slots, push Episode-2 danmaku/subtitles onto Episode 1, or pop QR dialogs) so
     * background prefetch is strictly side-effect free.
     */
    static boolean isEligibleSiteForBackgroundPrefetch(Cms.Site site, Cms.Episode nextEp) {
        if (site == null || nextEp == null) return false;
        if ("live".equals(site.key)) return false;
        String api = site.api == null ? "" : site.api;
        if (api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                || FnosAccounts.isFnosApi(api)
                || PanSearchHub.isManagedSite(site)) {
            return false;
        }
        String url = nextEp.url == null ? "" : nextEp.url.trim();
        if (url.isEmpty()) return false;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("magnet:?")
                || lower.startsWith("webview://")
                || PanSearchSupport.isShareOrPushTarget(url)
                || Cms.isNetdiskSharePage(url)) {
            return false;
        }
        // Direct stream URLs (e.g. .m3u8/.mp4/.mkv) or stateless CMS/HTTP-T4 sources are safe;
        // opaque stateful CSP/JS spider IDs are skipped to avoid clobbering active Episode 1 state.
        return Cms.isDirectStreamUrl(url) || site.supported() || HttpT4Engine.eligible(site);
    }

    /**
     * Recognizes independent external loopback streaming proxies (such as GoProxy serving netdisk
     * files on a dedicated port) while strictly excluding single-slot {@code /proxy?do=...}, our
     * own {@link ProxyAddress#port} listener endpoints, in-process {@code /kcache/} / {@code /hls}
     * endpoints, Blu-ray ISO mounts, non-HTTP schemes, and userinfo URLs.
     */
    static boolean isSafeExternalLoopbackProxyUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        if (ProxyAddress.isSourceProxy(url)
                || ProxyAddress.isInProcessMediaProxy(url)
                || BlurayIsoProxy.isBlurayProxyUrl(url)) {
            return false;
        }
        try {
            java.net.URI uri = new java.net.URI(url.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
            if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) return false;
            if (!ProxyAddress.isLoopbackHost(uri.getHost())) return false;
            int port = uri.getPort();
            return port > 0 && port != ProxyAddress.port;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Identifies netdisk / external GoProxy streams whose next-episode prefetch and warmup must
     * run strictly inside the tail window ({@code effectiveEnd - 75s}) so short-TTL cloud URLs
     * never expire early and GoProxy does not allocate extra worker memory mid-episode.
     */
    static boolean isTailOnlySeamlessTarget(Cms.Line line, String currentActivePlayUrl) {
        if (line != null
                && line.name != null
                && !TvCloudShareResolver.detectDriveFromLineName(line.name).isEmpty()) {
            return true;
        }
        return isSafeExternalLoopbackProxyUrl(currentActivePlayUrl);
    }

    /**
     * Extended eligibility gate used when the user explicitly enables TV Seamless Episode Switch:
     * allows already-initialized VOD CSP / CatPaw spiders (e.g. 玩偶/瓜子/独播/猫源) to pre-resolve
     * the next episode ONLY when the active episode is not reading through a stateful single-slot
     * {@code /proxy} endpoint, while still keeping Live, Emby, FnOS, PanSearchHub, config sites,
     * Magnet, WebView, netdisk share pages, and single-threaded JS/DRPY engines excluded.
     */
    static boolean isEligibleForSeamlessSpiderPrefetch(
            Cms.Site site,
            Cms.Episode nextEp,
            String currentActivePlayUrl,
            boolean seamlessEnabled) {
        return isEligibleForSeamlessSpiderPrefetch(
                site, nextEp, currentActivePlayUrl, seamlessEnabled, false);
    }

    static boolean isEligibleForSeamlessSpiderPrefetch(
            Cms.Site site,
            Cms.Episode nextEp,
            String currentActivePlayUrl,
            boolean seamlessEnabled,
            boolean inTailWindow) {
        if (isEligibleSiteForBackgroundPrefetch(site, nextEp)) return true;
        if (!seamlessEnabled || site == null || nextEp == null) return false;
        if ("live".equals(site.key)) return false;
        String api = site.api == null ? "" : site.api;
        if (api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                || FnosAccounts.isFnosApi(api)
                || PanSearchHub.isManagedSite(site)
                || SourceController.isConfigOrNetdiskSite(site)) {
            return false;
        }
        String url = nextEp.url == null ? "" : nextEp.url.trim();
        if (url.isEmpty()) return false;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("magnet:?")
                || lower.startsWith("webview://")
                || PanSearchSupport.isShareOrPushTarget(url)
                || Cms.isNetdiskSharePage(url)) {
            return false;
        }
        if (currentActivePlayUrl != null && !currentActivePlayUrl.isEmpty()) {
            if (ProxyAddress.isSourceProxy(currentActivePlayUrl)
                    || BlurayIsoProxy.isBlurayProxyUrl(currentActivePlayUrl)) {
                return false;
            }
            if (TvPlaybackRetryPolicy.isLocalProxyUrl(currentActivePlayUrl)) {
                if (!inTailWindow || !isSafeExternalLoopbackProxyUrl(currentActivePlayUrl)) {
                    return false;
                }
            }
        }
        return (CspEngine.eligible(site) && !JsEngine.eligible(site))
                || api.startsWith("catpaw://");
    }

    static Cms.Episode findNextEpisode(Cms.Line line, Cms.Episode current) {
        return findNextEpisode(line, current, false);
    }

    static Cms.Episode findNextEpisode(Cms.Line line, Cms.Episode current, boolean repeatPlaylist) {
        if (line == null || line.episodes == null || line.episodes.isEmpty() || current == null) {
            return null;
        }
        int idx = line.episodes.indexOf(current);
        if (idx < 0) {
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode e = line.episodes.get(i);
                if (e != null && safeEq(e.name, current.name) && safeEq(e.url, current.url)) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx < 0) return null;
        if (idx + 1 < line.episodes.size()) {
            return line.episodes.get(idx + 1);
        }
        if (repeatPlaylist && line.episodes.size() > 1) {
            return line.episodes.get(0);
        }
        return null;
    }

    private static boolean safeEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    static String episodeKey(Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep) {
        return TvPlayRequestSequencer.targetKeyFor(site, video, line, ep);
    }

    static String episodeKey(
            int engineEpoch, Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep) {
        return engineEpoch + "|" + TvPlayRequestSequencer.targetKeyFor(site, video, line, ep);
    }

    void onMainPlayerBuffering(boolean buffering) {
        long now = clock.nowMs();
        synchronized (lock) {
            mainBuffering = buffering;
            cooldownUntilMs = Math.max(cooldownUntilMs, now + cooldownMs);
            if (buffering) {
                cancelInFlightLocked();
            }
        }
    }

    boolean isMainBuffering() {
        synchronized (lock) {
            return mainBuffering;
        }
    }

    long cooldownUntilMs() {
        synchronized (lock) {
            return cooldownUntilMs;
        }
    }

    /**
     * Shortens remaining post-seek buffering cooldown when playback has already settled inside the
     * final tail window before Outro/EOF so seeking near the end of an episode still resolves and
     * arms the next episode in time.
     */
    void capCooldownForTailWindow(long maxRemainingMs) {
        if (maxRemainingMs < 0L) return;
        long now = clock.nowMs();
        synchronized (lock) {
            if (mainBuffering) return;
            long cap = now + maxRemainingMs;
            if (cooldownUntilMs > cap) {
                cooldownUntilMs = cap;
            }
        }
    }

    boolean schedule(
            final String nextKey,
            final boolean isLive,
            final boolean privateMode,
            final boolean lowRamDevice,
            final Resolver resolver) {
        return scheduleWithDelay(
                nextKey, isLive, privateMode, lowRamDevice, stableDelayMs, resolver);
    }

    boolean scheduleWithDelay(
            final String nextKey,
            final boolean isLive,
            final boolean privateMode,
            final boolean lowRamDevice,
            final long requestedDelayMs,
            final Resolver resolver) {
        if (shutdown || nextKey == null || nextKey.isEmpty() || resolver == null) return false;
        long now = clock.nowMs();
        synchronized (lock) {
            if (shutdown) return false;
            if (isLive || privateMode || lowRamDevice || mainBuffering) {
                return false;
            }
            long baseDelayMs = Math.max(0L, requestedDelayMs);
            long effectiveDelayMs = baseDelayMs;
            if (now < cooldownUntilMs) {
                // If no async scheduler is attached (synchronous unit-test mode), enforce
                // immediate cooldown rejection; with an active scheduler, defer cleanly past
                // cooldown instead of permanently disabling prefetch after one brief rebuffer.
                if (scheduler == null) return false;
                effectiveDelayMs = Math.max(baseDelayMs, cooldownUntilMs - now);
            }
            PrefetchedEpisode existing = cache.get(nextKey);
            if (existing != null && existing.isFresh(now, cacheTtlMs)) {
                return false;
            }
            if (nextKey.equals(scheduledKey) && (delayedTask != null || activeFuture != null)) {
                return false;
            }
            cancelInFlightLocked();
            scheduledKey = nextKey;
            final AtomicBoolean cancelFlag = new AtomicBoolean(false);
            final RequestScope reqScope = new RequestScope();
            activeCancelFlag = cancelFlag;
            activeRequestScope = reqScope;
            Runnable trigger =
                    () -> {
                        synchronized (lock) {
                            delayedTask = null;
                            if (shutdown || cancelFlag.get() || !nextKey.equals(scheduledKey)) {
                                return;
                            }
                            long fireNow = clock.nowMs();
                            if (!shouldPrefetch(
                                    isLive,
                                    privateMode,
                                    lowRamDevice,
                                    true,
                                    mainBuffering,
                                    fireNow,
                                    cooldownUntilMs)) {
                                scheduledKey = "";
                                return;
                            }
                            if (worker != null) {
                                try {
                                    activeFuture =
                                            worker.submit(
                                                    () ->
                                                            runPrefetch(
                                                                    nextKey,
                                                                    cancelFlag,
                                                                    reqScope,
                                                                    resolver));
                                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                                    scheduledKey = "";
                                }
                            } else {
                                runPrefetch(nextKey, cancelFlag, reqScope, resolver);
                            }
                        }
                    };
            if (scheduler != null && effectiveDelayMs > 0L) {
                try {
                    delayedTask =
                            scheduler.schedule(trigger, effectiveDelayMs, TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    scheduledKey = "";
                    return false;
                }
            } else {
                trigger.run();
            }
            return true;
        }
    }

    private void runPrefetch(
            String nextKey, AtomicBoolean cancelFlag, RequestScope reqScope, Resolver resolver) {
        final AtomicBoolean runToken = new AtomicBoolean(true);
        synchronized (lock) {
            if (activeCancelFlag == cancelFlag) {
                activeWorkerThread = Thread.currentThread();
                activeWorkerRunToken = runToken;
            }
        }
        try {
            if (cancelFlag.get() || Thread.currentThread().isInterrupted()) return;
            PrefetchedEpisode result = reqScope.call(() -> resolver.resolve(cancelFlag));
            if (result == null || cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                return;
            }
            synchronized (lock) {
                if (!shutdown && !cancelFlag.get() && !mainBuffering) {
                    cache.put(nextKey, result);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            runToken.set(false);
            synchronized (lock) {
                if (activeCancelFlag == cancelFlag) {
                    activeFuture = null;
                    activeCancelFlag = null;
                    activeRequestScope = null;
                    activeWorkerThread = null;
                    activeWorkerRunToken = null;
                    scheduledKey = "";
                } else if (activeWorkerRunToken == runToken) {
                    activeWorkerThread = null;
                    activeWorkerRunToken = null;
                }
            }
        }
    }

    PrefetchedEpisode consumeIfFresh(String nextKey) {
        if (nextKey == null || nextKey.isEmpty()) return null;
        long now = clock.nowMs();
        synchronized (lock) {
            PrefetchedEpisode hit = cache.remove(nextKey);
            if (hit != null && hit.isFresh(now, cacheTtlMs)) {
                return hit;
            }
            return null;
        }
    }

    PrefetchedEpisode peekIfFresh(String nextKey) {
        if (nextKey == null || nextKey.isEmpty()) return null;
        long now = clock.nowMs();
        synchronized (lock) {
            PrefetchedEpisode hit = cache.get(nextKey);
            return (hit != null && hit.isFresh(now, cacheTtlMs)) ? hit : null;
        }
    }

    void invalidateKey(String nextKey) {
        if (nextKey == null || nextKey.isEmpty()) return;
        synchronized (lock) {
            cache.remove(nextKey);
        }
    }

    void cancelPendingOnly() {
        synchronized (lock) {
            cancelInFlightLocked();
        }
    }

    void cancelAll() {
        synchronized (lock) {
            cancelInFlightLocked();
            cache.clear();
            mainBuffering = false;
            cooldownUntilMs = 0L;
        }
        HlsStreamProxy.clearPrefetchCache();
    }

    void shutdown() {
        shutdown = true;
        cancelAll();
        try {
            if (scheduler != null) scheduler.shutdownNow();
        } catch (Throwable ignored) {
        }
        try {
            if (worker != null) worker.shutdownNow();
        } catch (Throwable ignored) {
        }
    }

    private void cancelInFlightLocked() {
        scheduledKey = "";
        final Thread runningWorker = activeWorkerThread;
        final AtomicBoolean runningToken = activeWorkerRunToken;
        if (activeCancelFlag != null) {
            activeCancelFlag.set(true);
            activeCancelFlag = null;
        }
        if (activeRequestScope != null) {
            activeRequestScope.cancel();
            activeRequestScope = null;
        }
        if (delayedTask != null) {
            delayedTask.cancel(false);
            delayedTask = null;
        }
        if (activeFuture != null) {
            activeFuture.cancel(true);
            activeFuture = null;
        }
        activeWorkerThread = null;
        activeWorkerRunToken = null;
        if (runningWorker != null
                && runningToken != null
                && runningToken.get()
                && scheduler != null
                && !shutdown) {
            try {
                scheduler.schedule(
                        () -> {
                            if (runningToken.get()) {
                                SourceGate.markWedged(runningWorker);
                            }
                        },
                        1_000L,
                        TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
            }
        }
    }
}
