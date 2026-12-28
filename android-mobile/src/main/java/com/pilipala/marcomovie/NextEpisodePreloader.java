package com.pilipala.marcomovie;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Bandwidth-aware next-episode URL pre-resolver, TheIntroDB next-episode intro pre-fetcher, and
 * post-intro target-segment stream warmer for zero-black-screen continuous series playback.
 *
 * <p>Core policy predicates ({@link #shouldTriggerPreload}, {@link #resolveNextEpisodeIndex},
 * {@link #isSafeForSilentPreload}, {@link #buildCacheKey}, {@link #resolveHlsTargetSegmentUrl}) are
 * pure Java with zero Android runtime dependencies so unit and adversarial tests can verify
 * intro/outro linkage, buffering-yield cooldowns, HLS post-intro segment targeting, and TTL
 * expiration deterministically.
 */
final class NextEpisodePreloader {
    static final float PRELOAD_PROGRESS_THRESHOLD = 0.75f;
    static final int MAX_PRELOAD_LEAD_TIME_MS = 240_000;
    static final int OUTRO_PRELOAD_RUNWAY_MS = 45_000;
    static final int MIN_EPISODE_DURATION_FOR_PRELOAD_MS = 30_000;
    static final long BUFFERING_YIELD_COOLDOWN_MS = 5_000L;
    static final long PRELOAD_CACHE_TTL_MS = 8L * 60L * 1000L;

    private static final ExecutorService PRELOAD_EXECUTOR =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "next-episode-preload");
                        t.setDaemon(true);
                        t.setPriority(Thread.NORM_PRIORITY - 1);
                        return t;
                    });

    private static final Object LOCK = new Object();
    private static String inFlightKey = "";
    private static Future<?> inFlightFuture;
    private static PreloadedEntry cachedEntry;
    private static long lastBufferingActiveElapsedMs = 0L;

    static final class PreloadedEntry {
        final String key;
        final Cms.Episode resolvedEpisode;
        final long resolvedAtElapsedMs;
        final TmdbService.IntroTimestamps prefetchedIntroDb;
        final int plannedIntroSkipMs;
        boolean prewarmed;

        PreloadedEntry(String key, Cms.Episode resolvedEpisode, long resolvedAtElapsedMs) {
            this(key, resolvedEpisode, resolvedAtElapsedMs, null, 0);
        }

        PreloadedEntry(
                String key,
                Cms.Episode resolvedEpisode,
                long resolvedAtElapsedMs,
                TmdbService.IntroTimestamps prefetchedIntroDb,
                int plannedIntroSkipMs) {
            this.key = key;
            this.resolvedEpisode = cloneEpisode(resolvedEpisode);
            this.resolvedAtElapsedMs = resolvedAtElapsedMs;
            this.prefetchedIntroDb = prefetchedIntroDb;
            this.plannedIntroSkipMs = Math.max(0, plannedIntroSkipMs);
        }
    }

    private NextEpisodePreloader() {}

    static boolean shouldTriggerPreload(
            boolean isLive,
            boolean autoNextEnabled,
            boolean isPlaying,
            boolean isBuffering,
            int positionMs,
            int durationMs,
            long nowElapsedMs,
            long lastBufferingElapsedMs) {
        return shouldTriggerPreload(
                isLive,
                autoNextEnabled,
                isPlaying,
                isBuffering,
                positionMs,
                durationMs,
                durationMs,
                nowElapsedMs,
                lastBufferingElapsedMs);
    }

    /**
     * Outro-linked preload trigger predicate: evaluates progress against {@code effectiveEndMs}
     * (accounting for manual {@link Prefs#SKIP_OUTRO} or community credits start) and guarantees a
     * {@link #OUTRO_PRELOAD_RUNWAY_MS} ({@code 45s}) pre-outro runway even when an episode has an
     * early outro cut, while capping lead time to {@code 4 minutes} to protect CDN token TTL.
     */
    static boolean shouldTriggerPreload(
            boolean isLive,
            boolean autoNextEnabled,
            boolean isPlaying,
            boolean isBuffering,
            int positionMs,
            int durationMs,
            int effectiveEndMs,
            long nowElapsedMs,
            long lastBufferingElapsedMs) {
        if (isLive || !autoNextEnabled || !isPlaying || isBuffering) {
            return false;
        }
        if (durationMs < MIN_EPISODE_DURATION_FOR_PRELOAD_MS
                || positionMs <= 0
                || positionMs >= durationMs) {
            return false;
        }
        if (lastBufferingElapsedMs > 0L
                && nowElapsedMs >= lastBufferingElapsedMs
                && (nowElapsedMs - lastBufferingElapsedMs) < BUFFERING_YIELD_COOLDOWN_MS) {
            return false;
        }
        int targetEnd =
                (effectiveEndMs > 5_000 && effectiveEndMs < durationMs)
                        ? effectiveEndMs
                        : durationMs;
        if (positionMs >= targetEnd) {
            // Already at or past outro threshold (e.g. during 3s SkipCountdownPill) -> preload now!
            return true;
        }
        int remainingToTargetMs = targetEnd - positionMs;
        if (targetEnd < durationMs && remainingToTargetMs <= OUTRO_PRELOAD_RUNWAY_MS) {
            return true;
        }
        if (remainingToTargetMs > MAX_PRELOAD_LEAD_TIME_MS) {
            return false;
        }
        return positionMs >= Math.round(targetEnd * PRELOAD_PROGRESS_THRESHOLD);
    }

    /** Pure-JVM next-episode index resolver honoring {@link Prefs#REPEAT_MODE} (0=off, 1=one, 2=all). */
    static int resolveNextEpisodeIndex(
            int currentEpisodeIndex, int episodeCount, boolean autoNext, int repeatMode) {
        if (episodeCount <= 1 || currentEpisodeIndex < 0 || currentEpisodeIndex >= episodeCount) {
            return -1;
        }
        if (repeatMode == 1) {
            return -1;
        }
        int next = currentEpisodeIndex + 1;
        if (next < episodeCount) {
            return (autoNext || repeatMode == 2) ? next : -1;
        }
        if (repeatMode == 2) {
            return 0;
        }
        return -1;
    }

    /**
     * Pure-JVM guard ensuring background preload never invokes interactive WebView sniffers,
     * magnet torrents, Bilibili auth prompts, or cloud-drive transfer confirmations.
     */
    static boolean isSafeForSilentPreload(
            String siteKey, String siteApi, String lineRawName, String rawEpisodeUrl) {
        if (rawEpisodeUrl == null || rawEpisodeUrl.trim().isEmpty()) return false;
        if ("live".equals(siteKey) || MobileDownloads.DOWNLOAD_SITE_KEY.equals(siteKey)) {
            return false;
        }
        String url = rawEpisodeUrl.trim();
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("magnet:?")
                || lower.startsWith("webview://")
                || PanSearchSupport.isShareOrPushTarget(url)
                || Cms.isNetdiskSharePage(url)) {
            return false;
        }
        String cleanPath = lower.split("[?#]", 2)[0];
        if (cleanPath.endsWith(".html")
                || cleanPath.endsWith(".htm")
                || cleanPath.endsWith(".shtml")
                || ExternalParserResolver.isKnownVipPageUrl(url)) {
            return false;
        }
        String driveKey =
                lineRawName == null ? "" : NetdiskStore.detectDriveKeyFromLineName(lineRawName);
        if (!driveKey.isEmpty()) {
            return false;
        }
        String api = siteApi == null ? "" : siteApi.toLowerCase(Locale.ROOT);
        return !api.contains("bili");
    }

    static String buildCacheKey(String siteKey, String lineRawName, Cms.Episode episode) {
        if (episode == null) return "";
        String sk = siteKey == null ? "" : siteKey.trim();
        String ln = lineRawName == null ? "" : lineRawName.trim();
        String eu = episode.url == null ? "" : episode.url.trim();
        String en = episode.name == null ? "" : episode.name.trim();
        if (eu.isEmpty()) return "";
        return sk + "|" + ln + "|" + eu + "|" + en;
    }

    /**
     * Pure-JVM HLS media playlist parser locating the exact {@code .ts}/{@code .m4s} segment URL
     * covering {@code targetOffsetMs} (e.g. post-intro {@code 01:30}) so pre-warming warms the
     * actual post-intro segment rather than {@code 00:00}. Returns {@code null} for master
     * playlists or invalid inputs.
     */
    static String resolveHlsTargetSegmentUrl(
            String playlistText, String basePlaylistUrl, long targetOffsetMs) {
        if (playlistText == null || playlistText.isEmpty()) return null;
        String trimmedPlaylist = playlistText.trim();
        if (!trimmedPlaylist.isEmpty() && trimmedPlaylist.charAt(0) == '\uFEFF') {
            trimmedPlaylist = trimmedPlaylist.substring(1).trim();
        }
        if (!trimmedPlaylist.startsWith("#EXTM3U")
                || trimmedPlaylist.contains("#EXT-X-STREAM-INF")) {
            return null;
        }
        String[] lines = trimmedPlaylist.split("\\r?\\n");
        long targetMs = Math.max(0L, targetOffsetMs);
        double accumulatedMs = 0.0;
        double pendingExtInfMs = -1.0;
        String lastSegmentUri = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF:")) {
                String body = line.substring(8);
                int comma = body.indexOf(',');
                String durStr = (comma >= 0 ? body.substring(0, comma) : body).trim();
                try {
                    double sec = Double.parseDouble(durStr);
                    pendingExtInfMs = Double.isFinite(sec) && sec > 0.0 ? sec * 1000.0 : 0.0;
                } catch (NumberFormatException ignored) {
                    pendingExtInfMs = 0.0;
                }
                continue;
            }
            if (line.startsWith("#")) continue;
            if (pendingExtInfMs < 0.0) continue;
            String resolved = resolveRelativeUri(basePlaylistUrl, line);
            double segDurMs = pendingExtInfMs;
            pendingExtInfMs = -1.0;
            if (resolved.isEmpty()) continue;
            lastSegmentUri = resolved;
            if (targetMs <= 0L || accumulatedMs + segDurMs > targetMs) {
                return resolved;
            }
            accumulatedMs += segDurMs;
        }
        return lastSegmentUri;
    }

    /** Pure-JVM helper resolving the first variant playlist URL inside an HLS master playlist. */
    static String resolveHlsFirstVariantUrl(String playlistText, String basePlaylistUrl) {
        if (playlistText == null || !playlistText.contains("#EXT-X-STREAM-INF")) return null;
        String[] lines = playlistText.split("\\r?\\n");
        boolean expectUri = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                expectUri = true;
                continue;
            }
            if (line.startsWith("#")) continue;
            if (expectUri) {
                String resolved = resolveRelativeUri(basePlaylistUrl, line);
                return resolved.isEmpty() ? null : resolved;
            }
        }
        return null;
    }

    private static String resolveRelativeUri(String baseUrl, String ref) {
        if (ref == null) return "";
        String trimmed = ref.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed;
        if (baseUrl == null || baseUrl.trim().isEmpty()) return trimmed;
        try {
            return URI.create(baseUrl.trim()).resolve(trimmed).toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    static void noteBufferingState(boolean buffering, long nowElapsedMs, MoviePlayer activePlayer) {
        if (!buffering) return;
        synchronized (LOCK) {
            lastBufferingActiveElapsedMs = nowElapsedMs;
            if (inFlightFuture != null) {
                inFlightFuture.cancel(true);
                inFlightFuture = null;
                inFlightKey = "";
            }
            if (cachedEntry != null) {
                cachedEntry.prewarmed = false;
            }
        }
    }

    static void resetAll() {
        synchronized (LOCK) {
            if (inFlightFuture != null) {
                inFlightFuture.cancel(true);
                inFlightFuture = null;
            }
            inFlightKey = "";
            cachedEntry = null;
            lastBufferingActiveElapsedMs = 0L;
        }
    }

    static void putPreloadedForTest(String key, Cms.Episode resolved, long resolvedAtElapsedMs) {
        putPreloadedForTest(key, resolved, resolvedAtElapsedMs, null, 0);
    }

    static void putPreloadedForTest(
            String key,
            Cms.Episode resolved,
            long resolvedAtElapsedMs,
            TmdbService.IntroTimestamps introDb,
            int plannedIntroSkipMs) {
        synchronized (LOCK) {
            cachedEntry =
                    (key == null || key.isEmpty() || resolved == null)
                            ? null
                            : new PreloadedEntry(
                                    key,
                                    resolved,
                                    resolvedAtElapsedMs,
                                    introDb,
                                    plannedIntroSkipMs);
        }
    }

    static Cms.Episode consumeIfFresh(
            Cms.Site site, Cms.Line line, Cms.Episode targetEp, long nowElapsedMs) {
        PreloadedEntry entry = consumeEntryIfFresh(site, line, targetEp, nowElapsedMs);
        return entry != null ? entry.resolvedEpisode : null;
    }

    static PreloadedEntry consumeEntryIfFresh(
            Cms.Site site, Cms.Line line, Cms.Episode targetEp, long nowElapsedMs) {
        String key =
                buildCacheKey(
                        site != null ? site.key : "", line != null ? line.rawName() : "", targetEp);
        return consumeEntryIfFreshByKey(key, nowElapsedMs);
    }

    static Cms.Episode consumeIfFreshByKey(String key, long nowElapsedMs) {
        PreloadedEntry entry = consumeEntryIfFreshByKey(key, nowElapsedMs);
        return entry != null ? entry.resolvedEpisode : null;
    }

    static PreloadedEntry consumeEntryIfFreshByKey(String key, long nowElapsedMs) {
        if (key == null || key.isEmpty()) return null;
        synchronized (LOCK) {
            if (inFlightFuture != null && !key.equals(inFlightKey)) {
                inFlightFuture.cancel(true);
                inFlightFuture = null;
                inFlightKey = "";
            }
            if (cachedEntry == null || !key.equals(cachedEntry.key)) {
                return null;
            }
            long age = nowElapsedMs - cachedEntry.resolvedAtElapsedMs;
            PreloadedEntry hit = cachedEntry;
            cachedEntry = null;
            if (age < 0L || age > PRELOAD_CACHE_TTL_MS) {
                return null;
            }
            return new PreloadedEntry(
                    hit.key,
                    hit.resolvedEpisode,
                    hit.resolvedAtElapsedMs,
                    hit.prefetchedIntroDb,
                    hit.plannedIntroSkipMs);
        }
    }

    static void maybeScheduleOnTick(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Cms.Episode activeEpisode,
            final MoviePlayer activePlayer,
            int positionMs,
            int durationMs) {
        int effectiveEndMs = durationMs;
        if (a != null && a.playbackControls != null) {
            effectiveEndMs = a.playbackControls.effectiveEpisodeEndMs(durationMs);
        }
        maybeScheduleInternal(
                a,
                ticket,
                sessionId,
                false,
                0,
                true,
                0,
                site,
                video,
                activeLine,
                activeEpisode,
                activePlayer,
                positionMs,
                durationMs,
                effectiveEndMs);
    }

    static void maybeScheduleInlineOnTick(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Cms.Episode activeEpisode,
            final MoviePlayer activePlayer,
            int tmdbId,
            boolean isTv,
            int seasonNum,
            int positionMs,
            int durationMs,
            int effectiveEndMs) {
        if (a == null) return;
        maybeScheduleInternal(
                a,
                a.generation,
                0,
                true,
                tmdbId,
                isTv,
                seasonNum,
                site,
                video,
                activeLine,
                activeEpisode,
                activePlayer,
                positionMs,
                durationMs,
                effectiveEndMs);
    }

    private static void maybeScheduleInternal(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final boolean inlineMode,
            final int knownTmdbId,
            final boolean knownIsTv,
            final int knownSeasonNum,
            final Cms.Site site,
            final Cms.Video video,
            final Cms.Line activeLine,
            final Cms.Episode activeEpisode,
            final MoviePlayer activePlayer,
            int positionMs,
            int durationMs,
            int effectiveEndMs) {
        if (a == null
                || site == null
                || video == null
                || activeLine == null
                || activeLine.episodes == null
                || activePlayer == null
                || a.prefs == null) {
            return;
        }
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        boolean isLive = "live".equals(site.key);
        boolean autoNext = a.prefs.getBoolean(Prefs.AUTO_NEXT, true);
        int repeatMode = a.prefs.getInt(Prefs.REPEAT_MODE, 0);
        boolean playingNow = inlineMode ? activePlayer.isPlaying() : a.playing;
        boolean buffering = !inlineMode && SeekCommitGuard.forHost(a).buffering;
        long lastBuf;
        synchronized (LOCK) {
            lastBuf = lastBufferingActiveElapsedMs;
        }
        if (!shouldTriggerPreload(
                isLive,
                autoNext || repeatMode == 2,
                playingNow,
                buffering,
                positionMs,
                durationMs,
                effectiveEndMs,
                nowElapsed,
                lastBuf)) {
            return;
        }
        int curIdx =
                PlayerChrome.resolveEpisodeIndexInLine(
                        activeLine, video, activeEpisode, a.activeEpisode);
        if (curIdx < 0 && activeEpisode != null) {
            curIdx = activeLine.episodes.indexOf(activeEpisode);
        }
        int nextIdx =
                resolveNextEpisodeIndex(curIdx, activeLine.episodes.size(), autoNext, repeatMode);
        if (nextIdx < 0 || nextIdx >= activeLine.episodes.size()) return;
        final Cms.Episode nextEp = activeLine.episodes.get(nextIdx);
        if (nextEp == null) return;
        final Cms.Site effectiveSite =
                activeLine.playbackSite != null ? activeLine.playbackSite : site;
        if (!isSafeForSilentPreload(
                effectiveSite.key, effectiveSite.api, activeLine.rawName(), nextEp.url)) {
            return;
        }
        final String key = buildCacheKey(site.key, activeLine.rawName(), nextEp);
        if (key.isEmpty()) return;

        final int nextEpNumber = nextIdx + 1;
        synchronized (LOCK) {
            if (key.equals(inFlightKey) && inFlightFuture != null && !inFlightFuture.isDone()) {
                return;
            }
            if (cachedEntry != null
                    && key.equals(cachedEntry.key)
                    && (nowElapsed - cachedEntry.resolvedAtElapsedMs) <= PRELOAD_CACHE_TTL_MS) {
                return;
            }
            inFlightKey = key;
            inFlightFuture =
                    PRELOAD_EXECUTOR.submit(
                            () ->
                                    runBackgroundPreload(
                                            a,
                                            ticket,
                                            sessionId,
                                            inlineMode,
                                            knownTmdbId,
                                            knownIsTv,
                                            knownSeasonNum,
                                            nextEpNumber,
                                            site,
                                            video,
                                            effectiveSite,
                                            activeLine,
                                            nextEp,
                                            key));
        }
    }

    private static void runBackgroundPreload(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final boolean inlineMode,
            final int knownTmdbId,
            final boolean knownIsTv,
            final int knownSeasonNum,
            final int nextEpNumber,
            final Cms.Site ownerSite,
            final Cms.Video video,
            final Cms.Site targetSite,
            final Cms.Line line,
            final Cms.Episode nextEp,
            final String key) {
        try {
            if (Thread.currentThread().isInterrupted()
                    || a.isFinishing()
                    || ticket != a.generation
                    || (!inlineMode && sessionId != a.fullscreenPlaybackSession)) {
                return;
            }
            Cms.Episode resolved = null;
            if (targetSite.supported()) {
                String rewritten = LocalProxy.rewrite(nextEp.url);
                if (Cms.isDirectStreamUrl(rewritten)
                        || (!targetSite.requiresParser && Cms.isMedia(rewritten))) {
                    resolved = cloneEpisode(nextEp);
                    resolved.url = rewritten;
                }
            } else {
                String raw =
                        SourceController.engineForPlayback(a, targetSite)
                                .player(line.rawName(), nextEp.url);
                if (Thread.currentThread().isInterrupted()) return;
                JSONObject json = new JSONObject(raw);
                if (json.optInt("parse", 0) == 0 && json.optInt("jx", 0) == 0) {
                    Cms.Episode cand = MediaOptions.episode(targetSite, nextEp, json);
                    String url = cand.url == null ? "" : cand.url.trim();
                    if (url.startsWith("//")) url = "https:" + url;
                    url = MediaOptions.stripInlineHeaders(url, cand.headers);
                    url = LocalProxy.rewrite(url);
                    if (Cms.isMedia(url)
                            && !url.startsWith("magnet:?")
                            && !url.regionMatches(true, 0, "webview://", 0, 10)) {
                        cand.url = url;
                        resolved = cand;
                    }
                }
            }
            if (resolved == null || Thread.currentThread().isInterrupted()) return;

            int manualIntroSec = PlaybackControls.getVideoIntro(a, ownerSite, video);
            TmdbService.IntroTimestamps prefetchedIntroDb =
                    prefetchNextIntroDbIfNeeded(
                            a,
                            ownerSite,
                            video,
                            nextEp,
                            nextEpNumber,
                            manualIntroSec,
                            knownTmdbId,
                            knownIsTv,
                            knownSeasonNum);
            CrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                    PlaybackController.lookupSavedBookmarkResult(a, ownerSite, video, line, nextEp);
            int savedResumeMs = savedMatch != null ? Math.max(0, savedMatch.resumePositionMs) : 0;
            int plannedStartMs =
                    IntroSkipEvaluator.computeSeamlessNextStartMs(
                            savedResumeMs, manualIntroSec, prefetchedIntroDb);

            final long stamp = android.os.SystemClock.elapsedRealtime();
            PreloadedEntry freshEntry =
                    new PreloadedEntry(key, resolved, stamp, prefetchedIntroDb, plannedStartMs);
            synchronized (LOCK) {
                if (!key.equals(inFlightKey)) return;
                cachedEntry = freshEntry;
            }
            if (!Thread.currentThread().isInterrupted()
                    && !a.isFinishing()
                    && ticket == a.generation
                    && (inlineMode || sessionId == a.fullscreenPlaybackSession)
                    && !SeekCommitGuard.forHost(a).buffering) {
                boolean warmed = prewarmResolvedStream(a, ownerSite, resolved, plannedStartMs);
                synchronized (LOCK) {
                    if (cachedEntry == freshEntry) {
                        cachedEntry.prewarmed = warmed;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            synchronized (LOCK) {
                if (key.equals(inFlightKey)) {
                    inFlightKey = "";
                    inFlightFuture = null;
                }
            }
        }
    }

    private static TmdbService.IntroTimestamps prefetchNextIntroDbIfNeeded(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode nextEp,
            int fallbackEpNumber,
            int manualIntroSec,
            int knownTmdbId,
            boolean knownIsTv,
            int knownSeasonNum) {
        if (a == null
                || site == null
                || video == null
                || manualIntroSec > 0
                || "live".equals(site.key)
                || MobileDownloads.DOWNLOAD_SITE_KEY.equals(site.key)
                || !a.mobilePrefs().getBoolean(Prefs.THEINTRODB_AUTO_SKIP, true)) {
            return null;
        }
        try {
            int tmdbId = knownTmdbId;
            boolean isTv = knownIsTv;
            int seasonNum = knownSeasonNum > 0 ? knownSeasonNum : 1;
            if (tmdbId <= 0 && nextEp != null && nextEp.media != null) {
                tmdbId = nextEp.media.optInt("_tmdbId", 0);
                isTv = nextEp.media.optBoolean("_isTv", true);
                seasonNum = Math.max(1, nextEp.media.optInt("_seasonNum", 1));
            }
            if (tmdbId <= 0) {
                String tmdbKey = MobileDetailScreen.activeTmdbKeyForVideo(site, video);
                if (tmdbKey != null && tmdbKey.startsWith("tv:")) {
                    tmdbId = Integer.parseInt(tmdbKey.substring(3));
                    isTv = true;
                } else if (tmdbKey != null && tmdbKey.startsWith("movie:")) {
                    tmdbId = Integer.parseInt(tmdbKey.substring(6));
                    isTv = false;
                }
                SeasonParser.SeasonMeta sm = SeasonParser.parseSeasonMeta(video.title);
                if (sm != null && sm.seasonNumber > 0) {
                    seasonNum = sm.seasonNumber;
                }
            }
            if (tmdbId <= 0) return null;
            EpisodeNameCleaner.CleanedEpisode ce =
                    EpisodeNameCleaner.clean(
                            nextEp != null ? nextEp.name : "", video.title, fallbackEpNumber);
            int epNum = ce != null && ce.episodeNumber > 0 ? ce.episodeNumber : fallbackEpNumber;
            final TmdbService.IntroTimestamps[] box = new TmdbService.IntroTimestamps[1];
            final CountDownLatch latch = new CountDownLatch(1);
            TmdbService.lookupIntroDbAsync(
                    a,
                    tmdbId,
                    isTv,
                    seasonNum,
                    Math.max(1, epNum),
                    ts -> {
                        box[0] = ts;
                        latch.countDown();
                    });
            latch.await(1800L, TimeUnit.MILLISECONDS);
            return box[0];
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Warms DNS, TLS 1.3 session, HTTP/2 socket pool, and either the exact post-intro HLS media
     * segment (at {@code plannedStartMs}) or initial container header (64 KB) on {@link
     * MoviePlayer#mediaHttpClient()}.
     */
    private static boolean prewarmResolvedStream(
            MainActivity a, Cms.Site site, Cms.Episode resolvedNext, int plannedStartMs) {
        if (a == null || resolvedNext == null || resolvedNext.url == null) {
            return false;
        }
        String rawUrl = resolvedNext.url.trim();
        if (!Cms.isHttp(rawUrl)) return false;
        try {
            String targetUrl = ProxyAddress.normalizeMediaHttpUrl(Cms.normalizeHttp(rawUrl));
            Map<String, String> headers = new LinkedHashMap<>();
            if (site != null && site.headers != null) headers.putAll(site.headers);
            if (resolvedNext.headers != null) headers.putAll(resolvedNext.headers);
            headers =
                    ProxyAddress.sanitizeLoopbackHeaders(
                            android.net.Uri.parse(targetUrl).getHost(), headers);

            boolean isHls =
                    HlsStreamProxy.looksLikeHls(targetUrl, MediaOptions.mime(resolvedNext.media));
            if (isHls) {
                String manifest = fetchBoundedText(a, targetUrl, headers, 192 * 1024);
                if (manifest == null || manifest.isEmpty()) return false;
                String activePlaylistUrl = targetUrl;
                String variantUrl = resolveHlsFirstVariantUrl(manifest, targetUrl);
                if (variantUrl != null && Cms.isHttp(variantUrl)) {
                    activePlaylistUrl = variantUrl;
                    String mediaManifest = fetchBoundedText(a, variantUrl, headers, 256 * 1024);
                    if (mediaManifest != null && !mediaManifest.isEmpty()) {
                        manifest = mediaManifest;
                    }
                }
                String segUrl =
                        resolveHlsTargetSegmentUrl(manifest, activePlaylistUrl, plannedStartMs);
                if (segUrl != null
                        && Cms.isHttp(segUrl)
                        && !Thread.currentThread().isInterrupted()
                        && !SeekCommitGuard.forHost(a).buffering) {
                    warmBoundedBytes(a, segUrl, headers, 131072, false);
                }
                return true;
            }
            return warmBoundedBytes(a, targetUrl, headers, 65536, true);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String fetchBoundedText(
            MainActivity a, String url, Map<String, String> headers, int maxBytes)
            throws Exception {
        okhttp3.Request.Builder req = new okhttp3.Request.Builder().url(url);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                req.header(e.getKey(), e.getValue());
            }
        }
        try (okhttp3.Response resp = MoviePlayer.mediaHttpClient().newCall(req.build()).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return null;
            java.io.InputStream in = resp.body().byteStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int total = 0;
            while (total < maxBytes && !Thread.currentThread().isInterrupted()) {
                if (SeekCommitGuard.forHost(a).buffering) return null;
                int n = in.read(buf, 0, Math.min(buf.length, maxBytes - total));
                if (n < 0) break;
                bos.write(buf, 0, n);
                total += n;
            }
            return bos.toString("UTF-8");
        }
    }

    private static boolean warmBoundedBytes(
            MainActivity a,
            String url,
            Map<String, String> headers,
            int maxBytes,
            boolean addRangeHeader)
            throws Exception {
        okhttp3.Request.Builder req = new okhttp3.Request.Builder().url(url);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                req.header(e.getKey(), e.getValue());
            }
        }
        if (addRangeHeader && !headers.containsKey("Range") && !headers.containsKey("range")) {
            req.header("Range", "bytes=0-" + (maxBytes - 1));
        }
        try (okhttp3.Response resp = MoviePlayer.mediaHttpClient().newCall(req.build()).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return false;
            java.io.InputStream in = resp.body().byteStream();
            byte[] buf = new byte[8192];
            int total = 0;
            while (total < maxBytes && !Thread.currentThread().isInterrupted()) {
                if (SeekCommitGuard.forHost(a).buffering) break;
                int n = in.read(buf, 0, Math.min(buf.length, maxBytes - total));
                if (n < 0) break;
                total += n;
            }
            return total > 0;
        }
    }

    static Cms.Episode cloneEpisode(Cms.Episode src) {
        if (src == null) return null;
        Cms.Episode copy = new Cms.Episode();
        copy.name = src.name;
        copy.url = src.url;
        if (src.headers != null) {
            copy.headers.putAll(src.headers);
        }
        if (src.media != null) {
            try {
                copy.media = new JSONObject(src.media.toString());
            } catch (Exception ignored) {
                copy.media = new JSONObject();
            }
        }
        return copy;
    }
}
