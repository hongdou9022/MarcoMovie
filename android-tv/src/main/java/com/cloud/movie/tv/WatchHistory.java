package com.cloud.movie.tv;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.*;

/** Device-local bookmarks. Resolve fresh media URLs; never persist signed playback URLs. */
final class WatchHistory {
    static final int LIMIT = 200;
    static final String CORRUPTED_PREF = "watch_history_corrupted";
    static volatile boolean historyCorrupted = false;
    static final Object PERSISTENCE_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicLong RESTORE_EPOCH =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile Thread storageThread;

    static long restoreEpoch() {
        return RESTORE_EPOCH.get();
    }

    static long bumpRestoreEpoch() {
        return RESTORE_EPOCH.incrementAndGet();
    }

    static final ExecutorService STORAGE_EXECUTOR =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "playback-storage");
                        t.setDaemon(true);
                        storageThread = t;
                        return t;
                    });

    interface CorruptionRecorder {
        void recordCorruption(String key, String rawCorrupted);
    }

    interface Store {
        void writeHistoryState(String historyJson, boolean corrupted);
    }

    interface Persistence {
        String readRaw();

        boolean readCorruptedPref();

        void writeState(String historyJson, boolean corrupted);

        // Synchronous stores have already finished. Async stores must drain their pending
        // writes on playback-storage, with no history or preferences transaction lock held.
        default boolean flushPlaybackBoundary() {
            return true;
        }
    }

    interface RestoreCallback {
        void onResult(boolean restored);
    }

    /**
     * Scoped cross-source history migration ticket: binds an old bookmark key strictly to the
     * target {@code (siteKey, videoId)} so old history can ONLY be removed after that exact target
     * starts playing and persists its new progress.
     */
    static final class PendingMigration {
        static final int MIN_PROGRESS_ADVANCE_MS = 250;
        static final int SEEK_LANDING_TOLERANCE_MS = 2000;
        static final int POST_SEEK_CONSECUTIVE_ADVANCES_REQUIRED = 2;
        static final int CLOCK_JITTER_ALLOWANCE_MS = 250;
        static final int STALE_PRE_SEEK_WINDOW_MS = 400;
        final String oldKey;
        final String targetSiteKey;
        final String targetVideoId;
        private boolean playbackObserved;
        private int initialObservedPosMs = -1;
        private long initialObservedAtMs = -1L;
        private int lastValidPosMs = -1;
        private long lastValidAtMs = -1L;
        private int lastObservedPosMs = -1;
        private int pendingSeekTargetMs = -1;
        private int preSeekPosMs = -1;
        private int settledSeekTargetMs = -1;
        private int settledPreSeekPosMs = -1;
        private long observedPlayerSeekGen;
        private boolean seekSettled;
        private boolean baselineCameFromSeek;
        private boolean pausedSinceLastSample;
        private int consecutiveValidAdvances;
        private boolean progressConfirmed;

        PendingMigration(String oldKey, String targetSiteKey, String targetVideoId) {
            this.oldKey = oldKey == null ? "" : oldKey;
            this.targetSiteKey = targetSiteKey == null ? "" : targetSiteKey;
            this.targetVideoId = targetVideoId == null ? "" : targetVideoId;
        }

        boolean valid() {
            return !oldKey.isEmpty()
                    && !targetSiteKey.isEmpty()
                    && !targetVideoId.isEmpty()
                    && !crossesManagedSite(oldKey, targetSiteKey);
        }

        String targetKey() {
            return targetSiteKey + "\n" + targetVideoId;
        }

        boolean matchesTarget(String siteKey, String videoId) {
            return valid()
                    && targetSiteKey.equals(siteKey)
                    && targetVideoId.equals(videoId)
                    && !oldKey.equals(targetKey());
        }

        boolean matchesSavedBookmark(Entry savedBookmark) {
            return savedBookmark != null && matchesTarget(savedBookmark.site, savedBookmark.id);
        }

        boolean isProgressConfirmed() {
            return progressConfirmed;
        }

        void resetProgressBaselineForSeek(int targetPosMs) {
            resetProgressBaselineForSeek(targetPosMs, -1);
        }

        void resetProgressBaselineForSeek(int targetPosMs, int currentPosMs) {
            if (progressConfirmed) return;
            int effectivePreSeek = currentPosMs >= 0 ? currentPosMs : lastObservedPosMs;
            playbackObserved = false;
            initialObservedPosMs = -1;
            initialObservedAtMs = -1L;
            lastValidPosMs = -1;
            lastValidAtMs = -1L;
            pendingSeekTargetMs = Math.max(0, targetPosMs);
            preSeekPosMs = effectivePreSeek;
            settledSeekTargetMs = -1;
            settledPreSeekPosMs = -1;
            seekSettled = false;
            baselineCameFromSeek = false;
            pausedSinceLastSample = false;
            consecutiveValidAdvances = 0;
        }

        void syncPlayerSeekGeneration(long playerSeekGen, int targetPosMs, int prePosMs) {
            if (progressConfirmed || playerSeekGen <= observedPlayerSeekGen) return;
            observedPlayerSeekGen = playerSeekGen;
            int clampedTarget = Math.max(0, targetPosMs);
            if (playbackObserved
                    || pendingSeekTargetMs < 0
                    || pendingSeekTargetMs != clampedTarget) {
                resetProgressBaselineForSeek(clampedTarget, prePosMs);
            }
        }

        boolean observePlaybackProgress(
                boolean foreground,
                boolean playIntended,
                boolean playerIsPlaying,
                int rawPosMs,
                int seekTargetMs) {
            return observePlaybackProgress(
                    foreground,
                    playIntended,
                    playerIsPlaying,
                    rawPosMs,
                    seekTargetMs,
                    false,
                    false,
                    1.0f,
                    -1L);
        }

        boolean observePlaybackProgress(
                boolean foreground,
                boolean playIntended,
                boolean playerIsPlaying,
                int rawPosMs,
                int seekTargetMs,
                boolean seekConfirmationAvailable,
                boolean seekInFlight,
                long nowMs) {
            return observePlaybackProgress(
                    foreground,
                    playIntended,
                    playerIsPlaying,
                    rawPosMs,
                    seekTargetMs,
                    seekConfirmationAvailable,
                    seekInFlight,
                    1.0f,
                    nowMs);
        }

        boolean observePlaybackProgress(
                boolean foreground,
                boolean playIntended,
                boolean playerIsPlaying,
                int rawPosMs,
                int seekTargetMs,
                boolean seekConfirmationAvailable,
                boolean seekInFlight,
                float playbackRate,
                long nowMs) {
            if (progressConfirmed) return true;
            if (!foreground || !playIntended || !playerIsPlaying || rawPosMs < 0) {
                consecutiveValidAdvances = 0;
                pausedSinceLastSample = true;
                return false;
            }
            float effectiveRate =
                    (Float.isNaN(playbackRate) || Float.isInfinite(playbackRate))
                            ? 1.0f
                            : Math.max(0.25f, Math.min(4.0f, playbackRate));

            // Prefer confirmable kernel seek-completion signals: while a seek is still in flight,
            // never accept optimistic target writes or delayed pre-seek positions as landed.
            if (seekConfirmationAvailable && seekInFlight) {
                return false;
            }

            int activeSeekTarget =
                    pendingSeekTargetMs >= 0
                            ? pendingSeekTargetMs
                            : (!seekSettled && !playbackObserved && seekTargetMs > 0
                                    ? seekTargetMs
                                    : -1);
            if (activeSeekTarget >= 0) {
                if (preSeekPosMs >= 0 && activeSeekTarget > preSeekPosMs) {
                    int jump = activeSeekTarget - preSeekPosMs;
                    int tol = Math.min(SEEK_LANDING_TOLERANCE_MS, jump / 3);
                    int landingFloor = Math.max(preSeekPosMs + 1, activeSeekTarget - tol);
                    if (rawPosMs < landingFloor) {
                        return false;
                    }
                } else if (preSeekPosMs >= 0 && activeSeekTarget < preSeekPosMs) {
                    int jump = preSeekPosMs - activeSeekTarget;
                    int tol = Math.min(SEEK_LANDING_TOLERANCE_MS, jump / 3);
                    int landingCeiling = Math.min(preSeekPosMs - 1, activeSeekTarget + tol);
                    if (rawPosMs > landingCeiling) {
                        return false;
                    }
                } else if (activeSeekTarget > 0) {
                    int landingFloor = Math.max(1, activeSeekTarget - SEEK_LANDING_TOLERANCE_MS);
                    if (rawPosMs < landingFloor) {
                        return false;
                    }
                }
                settledSeekTargetMs = activeSeekTarget;
                settledPreSeekPosMs = preSeekPosMs;
                pendingSeekTargetMs = -1;
                preSeekPosMs = -1;
                seekSettled = true;
                baselineCameFromSeek = true;
                playbackObserved = true;
                pausedSinceLastSample = false;
                initialObservedPosMs = rawPosMs;
                initialObservedAtMs = nowMs;
                lastValidPosMs = rawPosMs;
                lastValidAtMs = nowMs;
                lastObservedPosMs = rawPosMs;
                consecutiveValidAdvances = 0;
                return false;
            }

            if (!playbackObserved) {
                playbackObserved = true;
                baselineCameFromSeek = false;
                pausedSinceLastSample = false;
                initialObservedPosMs = rawPosMs;
                initialObservedAtMs = nowMs;
                lastValidPosMs = rawPosMs;
                lastValidAtMs = nowMs;
                lastObservedPosMs = rawPosMs;
                consecutiveValidAdvances = 0;
                return false;
            }

            // Late / regressive readings MUST NOT pull the sampling baseline back to an older
            // pre-seek position (blocks 12s -> 13.5s receiving 13.5s, late 12s, then 13.5s).
            if (rawPosMs < lastValidPosMs) {
                consecutiveValidAdvances = 0;
                return false;
            }

            if (rawPosMs == lastValidPosMs) {
                if (nowMs >= 0L && lastValidAtMs >= 0L) {
                    if (pausedSinceLastSample || nowMs - lastValidAtMs >= 500L) {
                        lastValidAtMs = nowMs;
                        if (lastValidPosMs == initialObservedPosMs) {
                            initialObservedAtMs = nowMs;
                        }
                    }
                }
                pausedSinceLastSample = false;
                return false;
            }

            // Separate seek completion from first credible playback advance: after ANY backward
            // seek (even with kernel seek confirmation), a single reading jumping back into the
            // pre-seek zone before any credible post-landing advance MUST NOT confirm migration.
            if (baselineCameFromSeek
                    && settledPreSeekPosMs >= 0
                    && settledSeekTargetMs >= 0
                    && settledPreSeekPosMs > settledSeekTargetMs
                    && consecutiveValidAdvances == 0) {
                int jump = settledPreSeekPosMs - settledSeekTargetMs;
                int staleMargin = Math.min(STALE_PRE_SEEK_WINDOW_MS, Math.max(150, jump / 3));
                if (rawPosMs >= settledPreSeekPosMs - staleMargin
                        && rawPosMs <= settledPreSeekPosMs + staleMargin) {
                    return false;
                }
            }

            int stepDeltaMs = rawPosMs - lastValidPosMs;
            int totalDeltaMs = rawPosMs - initialObservedPosMs;
            boolean wallClockAllowsConfirm = true;
            if (nowMs >= 0L && lastValidAtMs >= 0L && initialObservedAtMs >= 0L) {
                long stepWallMs = Math.max(0L, nowMs - lastValidAtMs);
                long totalWallMs = Math.max(0L, nowMs - initialObservedAtMs);
                long maxStepMediaMs =
                        Math.round(stepWallMs * (double) effectiveRate * 1.2)
                                + CLOCK_JITTER_ALLOWANCE_MS;
                long maxTotalMediaMs =
                        Math.round(totalWallMs * (double) effectiveRate * 1.2)
                                + CLOCK_JITTER_ALLOWANCE_MS;
                if (stepDeltaMs > maxStepMediaMs || totalDeltaMs > maxTotalMediaMs) {
                    consecutiveValidAdvances = 0;
                    return false;
                }
                long minWallForProgressMs =
                        Math.max(
                                100L,
                                Math.round(
                                        (MIN_PROGRESS_ADVANCE_MS / (double) effectiveRate) * 0.6));
                if (totalWallMs < minWallForProgressMs) {
                    wallClockAllowsConfirm = false;
                }
            }

            pausedSinceLastSample = false;
            lastValidPosMs = rawPosMs;
            lastValidAtMs = nowMs;
            lastObservedPosMs = rawPosMs;
            consecutiveValidAdvances++;

            // Any seek separates landing from credible continuous playback: require consecutive
            // valid forward-advancing samples matching elapsed wall-clock time before confirming.
            int requiredAdvances =
                    baselineCameFromSeek ? POST_SEEK_CONSECUTIVE_ADVANCES_REQUIRED : 1;
            if (rawPosMs > 0
                    && totalDeltaMs >= MIN_PROGRESS_ADVANCE_MS
                    && consecutiveValidAdvances >= requiredAdvances
                    && wallClockAllowsConfirm) {
                progressConfirmed = true;
            }
            return progressConfirmed;
        }

        void markCompletedInForeground(boolean foreground, boolean playIntended) {
            if (foreground && playIntended) {
                progressConfirmed = true;
            }
        }
    }

    // A promoted duplicate can serve the same video, but does not own the previous
    // site's local row or cloud mapping. Never turn a read fallback into a move.
    private static boolean crossesManagedSite(String oldKey, String targetSite) {
        int split = oldKey.indexOf('\n');
        String site = split < 0 ? oldKey : oldKey.substring(0, split);
        return PlaybackLineSelection.managedCrossSource(site, targetSite);
    }

    /** Only use an alternate's freshly returned detail. No title or positional fallback. */
    static HistoryResumeMatcher.EpisodeMatch alternateResumeMatch(Entry old, Cms.Video detail) {
        if (!isValidEntry(old)
                || detail == null
                || !old.id.equals(detail.id)
                || isGenericVodId(old.id)) return null;
        String title =
                HistoryResumeMatcher.normalizeTitle(
                        HistoryResumeMatcher.cleanSearchTitle(old.title));
        if (title.isEmpty()
                || !title.equals(
                        HistoryResumeMatcher.normalizeTitle(
                                HistoryResumeMatcher.cleanSearchTitle(detail.title)))) return null;

        String year = sanitizeMediaYear(old.mediaYear), detailYear = sanitizeMediaYear(detail.year);
        if (!year.isEmpty() && !detailYear.isEmpty() && !year.equals(detailYear)) return null;
        String douban = sanitizeDoubanId(old.doubanId),
                otherDouban = sanitizeDoubanId(detail.doubanId);
        if (!douban.isEmpty() && !otherDouban.isEmpty() && !douban.equals(otherDouban)) return null;
        String tmdb = sanitizeTmdbKey(old.tmdbKey);
        if (!tmdb.isEmpty()) {
            String movie = sanitizeTmdbKey("movie:" + detail.tmdbMovieId);
            String series = sanitizeTmdbKey("tv:" + detail.tmdbSeriesId);
            if ((!movie.isEmpty() && !movie.equals(tmdb))
                    || (!series.isEmpty() && !series.equals(tmdb))) return null;
        }

        HistoryResumeMatcher.EpisodeMatch match =
                old.cloudEpisode.isEmpty()
                        ? HistoryResumeMatcher.matchAlternativeEpisode(detail, old)
                        : HistoryResumeMatcher.matchEpisode(detail, old);
        if (match == null || !Cms.hasEpisodeTarget(match.episode.url)) return null;
        String name = match.episode.name;
        if (HistoryResumeMatcher.isTrailerOrExtraName(name)) return null;
        int ep = HistoryResumeMatcher.extractEpisodeNumber(old.episode);
        int next = HistoryResumeMatcher.extractEpisodeNumber(name);
        if ((ep > 0 || next > 0) && ep != next) return null;
        if (HistoryResumeMatcher.extractPartMarker(old.episode)
                != HistoryResumeMatcher.extractPartMarker(name)) return null;
        int season = seasonOf(old.title, old.line, old.episode);
        int target = seasonOf(detail.title, match.line.name, name);
        if (season < 0 || target < 0 || Math.max(1, season) != Math.max(1, target)) return null;
        return match;
    }

    private static int seasonOf(String title, String line, String episode) {
        int season = 0;
        for (int candidate :
                new int[] {
                    HistoryResumeMatcher.extractSeasonNumber(title),
                    HistoryResumeMatcher.extractExplicitLineSeasonNumber(line),
                    HistoryResumeMatcher.extractSeasonNumber(episode)
                }) {
            if (candidate <= 0) continue;
            if (season != 0 && season != candidate) return -1;
            season = candidate;
        }
        return season;
    }

    static boolean isValidEntry(Entry entry) {
        return entry != null
                && entry.site != null
                && !entry.site.trim().isEmpty()
                && entry.id != null
                && !entry.id.trim().isEmpty();
    }

    static String formatTmdbKey(int tmdbId, boolean isTv) {
        if (tmdbId <= 0) return "";
        return (isTv ? "tv:" : "movie:") + tmdbId;
    }

    /** Validates a canonical TMDB media key ({@code movie:<id>} or {@code tv:<id>}). */
    static String sanitizeTmdbKey(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.startsWith("tmdb:")) t = t.substring(5).trim();
        if (t.matches("^(?:movie|tv):[1-9][0-9]{0,9}$")) {
            return t;
        }
        return "";
    }

    /** Validates a canonical Douban subject ID (5..13 digits). */
    static String sanitizeDoubanId(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.startsWith("douban:")) t = t.substring(7).trim();
        if (t.matches("^[1-9][0-9]{4,12}$")) {
            return t;
        }
        return "";
    }

    /** Validates a 4-digit release year ({@code 1900..2099}). */
    static String sanitizeMediaYear(String raw) {
        if (raw == null) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(?:^|\\D)((?:19|20)[0-9]{2})(?:\\D|$)")
                        .matcher(raw.trim());
        return m.find() ? m.group(1) : "";
    }

    static Entry cloneEntry(Entry src) {
        if (src == null) return null;
        Entry e = new Entry();
        e.tvCheckpoint = src.tvCheckpoint;
        e.site = src.site;
        e.id = src.id;
        e.title = src.title;
        e.poster = src.poster;
        e.line = src.line;
        e.cloudMedia = src.cloudMedia;
        e.cloudEpisode = src.cloudEpisode;
        e.cloudEdition = src.cloudEdition;
        e.cloudMapping = src.cloudMapping;
        e.episode = src.episode;
        e.shareUrl = src.shareUrl;
        e.tmdbKey = sanitizeTmdbKey(src.tmdbKey);
        e.doubanId = sanitizeDoubanId(src.doubanId);
        e.mediaYear = sanitizeMediaYear(src.mediaYear);
        e.index = src.index;
        e.position = src.position;
        e.duration = src.duration;
        e.updated = src.updated;
        return e;
    }

    static <T> T callOnStorageExecutor(final Callable<T> task) throws Exception {
        if (Thread.currentThread() == storageThread) {
            return task.call();
        }
        try {
            return STORAGE_EXECUTOR.submit(task).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RuntimeException(cause);
        }
    }

    static Future<String> enqueueUpsert(final Persistence persistence, final Entry entry) {
        return enqueueUpsert(persistence, entry, false);
    }

    // The event travels with the exact snapshot on STORAGE_EXECUTOR, not a delayed time window.
    private static final ThreadLocal<Boolean> playbackBoundary = new ThreadLocal<>();

    // Keep the seek intent attached to its queued snapshot. A previously enqueued
    // position sample must never consume a later gesture on the same episode.
    enum Seek {
        NONE,
        SINGLE,
        REMOTE
    }

    private static final ThreadLocal<Seek> activeSeek = new ThreadLocal<>();

    static boolean atUserSeek() {
        return activeSeek.get() != null;
    }

    static boolean atRemoteSeek() {
        return activeSeek.get() == Seek.REMOTE;
    }

    private static final ThreadLocal<String> activeCheckpoint = new ThreadLocal<>();

    static String currentCheckpoint() {
        return activeCheckpoint.get();
    }

    static boolean atPlaybackBoundary() {
        return Boolean.TRUE.equals(playbackBoundary.get());
    }

    static Future<String> enqueueUpsert(
            final Persistence persistence, final Entry entry, final boolean boundary) {
        return enqueueUpsert(persistence, entry, boundary, Seek.NONE);
    }

    static Future<String> enqueueUpsert(
            final Persistence persistence,
            final Entry entry,
            final boolean boundary,
            final Seek seek) {
        final Entry snapshot = cloneEntry(entry);
        final long submittedEpoch = RESTORE_EPOCH.get();
        return STORAGE_EXECUTOR.submit(
                new Callable<String>() {
                    @Override
                    public String call() {
                        if (persistence == null || snapshot == null) return null;
                        if (submittedEpoch != RESTORE_EPOCH.get()) {
                            return null;
                        }
                        boolean corruptedPref = persistence.readCorruptedPref();
                        String current = persistence.readRaw();
                        if (submittedEpoch != RESTORE_EPOCH.get()) {
                            return null;
                        }
                        if (corruptedPref || historyCorrupted || isMalformed(current)) {
                            synchronized (PERSISTENCE_LOCK) {
                                if (submittedEpoch != RESTORE_EPOCH.get()) {
                                    return null;
                                }
                                historyCorrupted = true;
                            }
                            return current;
                        }
                        String updated = upsert(current, snapshot);
                        synchronized (PERSISTENCE_LOCK) {
                            if (submittedEpoch != RESTORE_EPOCH.get()) {
                                return null;
                            }
                            if (updated != null && !updated.equals(current)) {
                                if (boundary) playbackBoundary.set(Boolean.TRUE);
                                if (seek != Seek.NONE) activeSeek.set(seek);
                                activeCheckpoint.set(snapshot.tvCheckpoint);
                                try {
                                    persistence.writeState(updated, historyCorrupted);
                                } finally {
                                    activeSeek.remove();
                                    activeCheckpoint.remove();
                                    playbackBoundary.remove();
                                }
                            }
                        }
                        // An identical last sample can still be pending on the preferences queue.
                        // Never reapply this snapshot outside the epoch and account checks.
                        if (boundary && updated != null && isValidEntry(snapshot)) {
                            if (submittedEpoch != RESTORE_EPOCH.get()) return null;
                            try {
                                if (!persistence.flushPlaybackBoundary()) {
                                    AppLog.w(
                                            "WatchHistory",
                                            "Playback history disk write failed",
                                            null);
                                    return null;
                                }
                            } catch (RuntimeException failure) {
                                AppLog.w(
                                        "WatchHistory",
                                        "Playback history disk write failed: "
                                                + failure.getClass().getSimpleName(),
                                        null);
                                return null;
                            }
                            if (submittedEpoch != RESTORE_EPOCH.get()) return null;
                        }
                        return updated;
                    }
                });
    }

    /**
     * Atomically upserts {@code entry} and removes {@code oldKey} on the single storage executor
     * ONLY IF the new entry was saved cleanly and is distinct from {@code oldKey}.
     */
    static Future<String> enqueueUpsertAndMigrate(
            final Persistence persistence, final Entry entry, final String oldKey) {
        final Entry snapshot = cloneEntry(entry);
        final long submittedEpoch = RESTORE_EPOCH.get();
        return STORAGE_EXECUTOR.submit(
                new Callable<String>() {
                    @Override
                    public String call() {
                        if (persistence == null || snapshot == null) return null;
                        if (submittedEpoch != RESTORE_EPOCH.get()) {
                            return null;
                        }
                        boolean corruptedPref = persistence.readCorruptedPref();
                        String current = persistence.readRaw();
                        if (submittedEpoch != RESTORE_EPOCH.get()) {
                            return null;
                        }
                        if (corruptedPref || historyCorrupted || isMalformed(current)) {
                            synchronized (PERSISTENCE_LOCK) {
                                if (submittedEpoch != RESTORE_EPOCH.get()) {
                                    return null;
                                }
                                historyCorrupted = true;
                            }
                            return current;
                        }
                        String updated = upsertAndMigrate(current, snapshot, oldKey);
                        synchronized (PERSISTENCE_LOCK) {
                            if (submittedEpoch != RESTORE_EPOCH.get()) {
                                return null;
                            }
                            if (updated != null && !updated.equals(current)) {
                                persistence.writeState(updated, historyCorrupted);
                            }
                            return updated;
                        }
                    }
                });
    }

    static Future<String> enqueueRemove(
            final Persistence persistence, final String key, final Runnable onComplete) {
        return enqueueRemoveAll(
                persistence,
                key == null || key.isEmpty()
                        ? Collections.<String>emptyList()
                        : Collections.singleton(key),
                onComplete);
    }

    static Future<String> enqueueRemoveAll(
            final Persistence persistence,
            final Collection<String> keys,
            final Runnable onComplete) {
        final long submittedEpoch = RESTORE_EPOCH.get();
        final List<String> snapshotKeys =
                keys == null ? Collections.<String>emptyList() : new ArrayList<>(keys);
        return STORAGE_EXECUTOR.submit(
                new Callable<String>() {
                    @Override
                    public String call() {
                        try {
                            if (persistence == null || snapshotKeys.isEmpty()) return null;
                            if (submittedEpoch != RESTORE_EPOCH.get()) {
                                return null;
                            }
                            boolean corruptedPref = persistence.readCorruptedPref();
                            String current = persistence.readRaw();
                            if (submittedEpoch != RESTORE_EPOCH.get()) {
                                return null;
                            }
                            if (corruptedPref || historyCorrupted || isMalformed(current)) {
                                synchronized (PERSISTENCE_LOCK) {
                                    if (submittedEpoch != RESTORE_EPOCH.get()) {
                                        return null;
                                    }
                                    historyCorrupted = true;
                                }
                                return current;
                            }
                            String updated = removeAll(current, snapshotKeys);
                            synchronized (PERSISTENCE_LOCK) {
                                if (submittedEpoch != RESTORE_EPOCH.get()) {
                                    return null;
                                }
                                if (updated != null && !updated.equals(current)) {
                                    persistence.writeState(updated, historyCorrupted);
                                }
                                return updated;
                            }
                        } finally {
                            if (onComplete != null) onComplete.run();
                        }
                    }
                });
    }

    static Future<String> enqueueClear(final Persistence persistence, final Runnable onComplete) {
        final long submittedEpoch = RESTORE_EPOCH.get();
        return STORAGE_EXECUTOR.submit(
                new Callable<String>() {
                    @Override
                    public String call() {
                        try {
                            if (persistence == null) return clear(null);
                            synchronized (PERSISTENCE_LOCK) {
                                if (submittedEpoch != RESTORE_EPOCH.get()) {
                                    return null;
                                }
                                return clear(
                                        new Store() {
                                            @Override
                                            public void writeHistoryState(
                                                    String historyJson, boolean corrupted) {
                                                persistence.writeState(historyJson, corrupted);
                                            }
                                        });
                            }
                        } finally {
                            if (onComplete != null) onComplete.run();
                        }
                    }
                });
    }

    static String validateBackupJson(Object rawCandidate) {
        if (rawCandidate == null) return null;
        String text =
                rawCandidate instanceof String
                        ? ((String) rawCandidate).trim()
                        : String.valueOf(rawCandidate).trim();
        if ("null".equals(text)) return null;
        if (text.isEmpty()) return "[]";
        if (!text.startsWith("[") || !text.endsWith("]")) return null;
        return isMalformed(text) ? null : text;
    }

    static Future<Boolean> enqueueBackupRestore(
            final Persistence persistence,
            final Object rawCandidate,
            final RestoreCallback callback) {
        return STORAGE_EXECUTOR.submit(
                new Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        String validated = validateBackupJson(rawCandidate);
                        boolean ok = false;
                        if (validated != null) {
                            synchronized (PERSISTENCE_LOCK) {
                                bumpRestoreEpoch();
                                String written =
                                        overwrite(
                                                validated,
                                                persistence == null
                                                        ? null
                                                        : new Store() {
                                                            @Override
                                                            public void writeHistoryState(
                                                                    String historyJson,
                                                                    boolean corrupted) {
                                                                persistence.writeState(
                                                                        historyJson, corrupted);
                                                            }
                                                        });
                                ok = written != null;
                            }
                        } else {
                            AppLog.w(
                                    "WatchHistory",
                                    "Rejected malformed watch_history during backup restore",
                                    null);
                        }
                        if (callback != null) {
                            callback.onResult(ok);
                        }
                        return ok;
                    }
                });
    }

    static boolean isCorrupted() {
        return historyCorrupted;
    }

    static void setCorrupted(boolean corrupted) {
        historyCorrupted = corrupted;
    }

    static String clear() {
        return clear(null);
    }

    static String clear(Store store) {
        historyCorrupted = false;
        if (store != null) {
            store.writeHistoryState("[]", false);
        }
        return "[]";
    }

    static String overwrite(String validJson, Store store) {
        String normalized =
                validJson == null || validJson.trim().isEmpty() ? "[]" : validJson.trim();
        if (isMalformed(normalized)) {
            AppLog.w("WatchHistory", "Rejected malformed full history overwrite", null);
            return null;
        }
        historyCorrupted = false;
        if (store != null) {
            store.writeHistoryState(normalized, false);
        }
        return normalized;
    }

    static boolean isMalformed(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (t.isEmpty() || "[]".equals(t)) return false;
        try {
            JSONArray arr = new JSONArray(t);
            for (int i = 0; i < arr.length(); i++) {
                if (!(arr.get(i) instanceof JSONObject)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    static final class Entry {
        String tvCheckpoint; // Only on snapshots originating from the running player.
        int prerollEnd; // Only read by the active player, cleared on seek or normal advancement.
        String cloudMedia = "";
        String cloudEpisode = "";
        String cloudEdition = "main", cloudMapping = ""; // Account-private, bounded origin scope.
        String site, id, title, poster, line, episode;
        String shareUrl = "";
        String tmdbKey = "";
        String doubanId = "";
        String mediaYear = "";
        int index, position, duration;
        long updated;

        String key() {
            if (hasMappedOwner()) return site + "\n" + id + "\n" + cloudMedia;
            return site + "\n" + id;
        }

        boolean hasMappedOwner() {
            return !cloudMedia.isEmpty() && !cloudMapping.isEmpty();
        }

        boolean complete() {
            return duration > 0 && position >= duration - Math.min(5000, duration / 20);
        }

        int resume() {
            return complete() ? 0 : Math.max(0, position);
        }

        JSONObject json() throws JSONException {
            JSONObject obj =
                    new JSONObject()
                            .put("site", site)
                            .put("id", id)
                            .put("title", title)
                            .put("poster", poster)
                            .put("line", line)
                            .put("cloudMedia", cloudMedia.isEmpty() ? null : cloudMedia)
                            .put("cloudEpisode", cloudEpisode.isEmpty() ? null : cloudEpisode)
                            .put("cloudEdition", cloudEdition)
                            .put("cloudMapping", cloudMapping.isEmpty() ? null : cloudMapping)
                            .put("episode", episode)
                            .put("index", index)
                            .put("position", position)
                            .put("duration", duration)
                            .put("updated", updated);
            if (shareUrl != null && !shareUrl.isEmpty()) {
                obj.put("shareUrl", shareUrl);
            }
            String cleanTmdb = sanitizeTmdbKey(tmdbKey);
            if (!cleanTmdb.isEmpty()) {
                obj.put("tmdbKey", cleanTmdb);
            }
            String cleanDouban = sanitizeDoubanId(doubanId);
            if (!cleanDouban.isEmpty()) {
                obj.put("doubanId", cleanDouban);
            }
            String cleanYear = sanitizeMediaYear(mediaYear);
            if (!cleanYear.isEmpty()) {
                obj.put("mediaYear", cleanYear);
            }
            return obj;
        }
    }

    static List<Entry> read(String text) {
        return read(text, null);
    }

    static List<Entry> read(String text, CorruptionRecorder recorder) {
        List<Entry> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        if (text == null) return out;
        String trimmed = text.trim();
        if (trimmed.isEmpty() || "[]".equals(trimmed)) return out;
        try {
            JSONArray a = new JSONArray(trimmed);
            for (int i = 0; i < a.length() && out.size() < LIMIT; i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.site = Cms.optSafeString(o, "site");
                e.id = Cms.optSafeString(o, "id");
                e.title = Cms.optSafeString(o, "title");
                e.poster = Cms.optSafeString(o, "poster");
                e.line = Cms.optSafeString(o, "line");
                e.cloudEpisode = o.optString("cloudEpisode", "");
                e.cloudMedia = o.optString("cloudMedia");
                e.cloudEdition = o.optString("cloudEdition", "main");
                e.cloudMapping = o.optString("cloudMapping", "");
                e.episode = Cms.optSafeString(o, "episode");
                e.shareUrl = Cms.optSafeString(o, "shareUrl");
                e.tmdbKey = sanitizeTmdbKey(Cms.optSafeString(o, "tmdbKey"));
                e.doubanId = sanitizeDoubanId(Cms.optSafeString(o, "doubanId"));
                e.mediaYear = sanitizeMediaYear(Cms.optSafeString(o, "mediaYear"));
                e.index = Math.max(0, o.optInt("index", o.optInt("episodeIndex", 0)));
                e.position =
                        Math.max(
                                0,
                                o.optInt(
                                        "position",
                                        o.optInt("positionMs", o.optInt("position_ms", 0))));
                e.duration =
                        Math.max(
                                0,
                                o.optInt(
                                        "duration",
                                        o.optInt("durationMs", o.optInt("duration_ms", 0))));
                long ts = o.optLong("updated", 0L);
                if (ts <= 0L) ts = o.optLong("updatedAt", o.optLong("updated_at", 0L));
                if (ts <= 0L) ts = o.optLong("timestamp", o.optLong("time", 0L));
                e.updated = ts;
                if (!e.site.isEmpty() && !e.id.isEmpty() && keys.add(e.key())) out.add(e);
            }
        } catch (Exception e) {
            boolean wasCorrupted = historyCorrupted;
            historyCorrupted = true;
            if (!wasCorrupted && recorder != null) {
                long ts = System.currentTimeMillis();
                recorder.recordCorruption("watch_history_corrupt_" + ts, text);
            }
            AppLog.w("WatchHistory", "History JSON corrupted, parse failed", e);
        }
        return out;
    }

    /** Keep remote-control episode switches on their exact projected card. No title matching. */
    private static Entry resolveCard(Entry input, List<Entry> current) {
        if (input == null
                || !input.cloudMedia.isEmpty()
                || input.site == null
                || !input.site.startsWith("ct@")) return input;
        Entry selected = null;
        String canonical = "";
        try {
            for (Entry e : current) {
                if (!e.hasMappedOwner()
                        || !e.site.equals(input.site)
                        || !e.id.equals(input.id)
                        || !e.cloudEdition.equals(input.cloudEdition)) continue;
                JSONObject source = new JSONObject(e.cloudMapping);
                if (!input.id.equals(source.optString("vodId"))
                        || !input.cloudEdition.equals(source.optString("editionId", "main")))
                    continue;
                JSONObject row =
                        new JSONObject()
                                .put("episode", input.episode)
                                .put("index", input.index)
                                .put("id", input.id);
                String old = LibraryWire.episode(row);
                String target =
                        TvSourceEdition.resolve(
                                source,
                                TvSourceEdition.sourceKey(row),
                                TvSourceEdition.canonical(input.episode, old));
                if (target.isEmpty()) continue;
                if (selected != null) return input;
                selected = e;
                canonical =
                        old.equals(e.cloudEpisode)
                                        && TvSourceEdition.allowLegacy(source, input.episode)
                                ? old
                                : target;
            }
        } catch (JSONException malformed) {
            return input;
        }
        if (selected == null) return input;
        Entry resolved = cloneEntry(input);
        resolved.cloudMedia = selected.cloudMedia;
        resolved.cloudMapping = selected.cloudMapping;
        resolved.cloudEpisode = canonical;
        return resolved;
    }

    static String upsert(String text, Entry entry) {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true;
            AppLog.w("WatchHistory", "Skipping upsert because watch history is corrupted", null);
            return text;
        }
        if (!isValidEntry(entry)) {
            return text;
        }
        List<Entry> entries = read(text);
        entry = resolveCard(entry, entries);
        Entry prev = null;
        for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
            Entry existing = it.next();
            if (existing.key().equals(entry.key())) {
                prev = existing;
                it.remove();
            }
        }
        Entry toStore = cloneEntry(entry);
        if (toStore != null) {
            if (toStore.tmdbKey.isEmpty() && prev != null) {
                toStore.tmdbKey = sanitizeTmdbKey(prev.tmdbKey);
            }
            if (toStore.doubanId.isEmpty() && prev != null) {
                toStore.doubanId = sanitizeDoubanId(prev.doubanId);
            }
            if (toStore.mediaYear.isEmpty() && prev != null) {
                toStore.mediaYear = sanitizeMediaYear(prev.mediaYear);
            }
            entries.add(0, toStore);
        }
        JSONArray a = new JSONArray();
        for (int i = 0; i < Math.min(LIMIT, entries.size()); i++)
            try {
                a.put(entries.get(i).json());
            } catch (Exception ignored) {
            }
        return a.toString();
    }

    static String upsertAndMigrate(String text, Entry newEntry, String oldKey) {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true;
            AppLog.w(
                    "WatchHistory",
                    "Skipping upsertAndMigrate because watch history is corrupted",
                    null);
            return text;
        }
        if (!isValidEntry(newEntry)) {
            return text;
        }
        List<Entry> entries = read(text);
        newEntry = resolveCard(cloneEntry(newEntry), entries);
        String newKey = newEntry.key();
        String removeKey =
                oldKey == null || crossesManagedSite(oldKey, newEntry.site) ? "" : oldKey;
        Entry prev = null;
        for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
            Entry existing = it.next();
            String existingKey = existing.key();
            if (newKey.equals(existingKey)
                    || (!removeKey.isEmpty()
                            && removeKey.equals(existingKey)
                            && (!existing.hasMappedOwner()
                                    || existing.cloudMedia.equals(newEntry.cloudMedia)))) {
                if (prev == null) prev = existing;
                else {
                    if (sanitizeTmdbKey(prev.tmdbKey).isEmpty()) prev.tmdbKey = existing.tmdbKey;
                    if (sanitizeDoubanId(prev.doubanId).isEmpty())
                        prev.doubanId = existing.doubanId;
                    if (sanitizeMediaYear(prev.mediaYear).isEmpty()) {
                        prev.mediaYear = existing.mediaYear;
                    }
                }
                it.remove();
            }
        }
        if (newEntry.tmdbKey.isEmpty() && prev != null) {
            newEntry.tmdbKey = sanitizeTmdbKey(prev.tmdbKey);
        }
        if (newEntry.doubanId.isEmpty() && prev != null) {
            newEntry.doubanId = sanitizeDoubanId(prev.doubanId);
        }
        if (newEntry.mediaYear.isEmpty() && prev != null) {
            newEntry.mediaYear = sanitizeMediaYear(prev.mediaYear);
        }
        JSONObject newJson;
        try {
            newJson = newEntry.json();
        } catch (Exception e) {
            return text;
        }
        entries.add(0, newEntry);
        JSONArray a = new JSONArray();
        a.put(newJson);
        for (int i = 1; i < Math.min(LIMIT, entries.size()); i++) {
            try {
                a.put(entries.get(i).json());
            } catch (Exception ignored) {
            }
        }
        return a.toString();
    }

    static String remove(String text, String key) {
        if (key == null || key.isEmpty()) return text;
        return removeAll(text, Collections.singleton(key));
    }

    static String removeAll(String text, Collection<String> keys) {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true;
            return text;
        }
        if (keys == null || keys.isEmpty()) return text;
        Set<String> drop = new HashSet<>();
        for (String k : keys) {
            if (k != null && !k.isEmpty()) drop.add(k);
        }
        if (drop.isEmpty()) return text;
        JSONArray a = new JSONArray();
        for (Entry e : read(text))
            if (!drop.contains(e.key()))
                try {
                    a.put(e.json());
                } catch (Exception ignored) {
                }
        return a.toString();
    }

    private static boolean isHexChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isHexRange(String s, int start, int endExclusive) {
        if (s == null || start < 0 || endExclusive > s.length() || start >= endExclusive) {
            return false;
        }
        for (int i = start; i < endExclusive; i++) {
            if (!isHexChar(s.charAt(i))) return false;
        }
        return true;
    }

    static String normalizeBaseSiteKey(String storedKey) {
        if (storedKey == null) return "";
        String k = storedKey.trim();
        if (k.isEmpty()) return "";
        if (k.length() > 8 && k.regionMatches(true, 0, "depot", 0, 5)) {
            int pos = 5;
            while (pos < k.length() && k.charAt(pos) >= '0' && k.charAt(pos) <= '9') {
                pos++;
            }
            if (pos > 5
                    && pos + 2 < k.length()
                    && k.charAt(pos) == ':'
                    && k.charAt(pos + 1) == ':') {
                k = k.substring(pos + 2);
            }
        }
        int sep = k.lastIndexOf("::");
        if (sep > 0 && sep + 10 == k.length() && isHexRange(k, sep + 2, k.length())) {
            k = k.substring(0, sep);
        }
        int legacySep = k.lastIndexOf("__");
        if (legacySep > 0) {
            int tailLen = k.length() - (legacySep + 2);
            if (tailLen >= 6 && tailLen <= 16 && isHexRange(k, legacySep + 2, k.length())) {
                k = k.substring(0, legacySep);
            }
        }
        int first = k.indexOf('_');
        if ((first == 3
                        && (k.regionMatches(true, 0, "src", 0, 3)
                                || k.regionMatches(true, 0, "sub", 0, 3)))
                || (first == 2 && k.regionMatches(true, 0, "ms", 0, 2))) {
            int second = k.indexOf('_', first + 1);
            int idLen = second - (first + 1);
            if (idLen >= 6
                    && idLen <= 16
                    && second + 1 < k.length()
                    && isHexRange(k, first + 1, second)) {
                k = k.substring(second + 1);
            }
        }
        return k.trim();
    }

    private static final class SiteDisplayIndex {
        private static final Cms.Site AMBIGUOUS = new Cms.Site();
        private final Map<String, Cms.Site> byExactKey;
        private final Map<String, Cms.Site> byNormalizedKey;

        SiteDisplayIndex(List<Cms.Site> availableSites) {
            int size = availableSites == null ? 0 : availableSites.size();
            byExactKey = new HashMap<>(Math.max(4, size * 2));
            byNormalizedKey = new HashMap<>(Math.max(4, size * 2));
            if (availableSites == null) return;
            for (Cms.Site s : availableSites) {
                if (s == null || s.key == null) continue;
                if (!byExactKey.containsKey(s.key)) {
                    byExactKey.put(s.key, s);
                }
                if (s.alternateKeys.length > 0 && s.key.startsWith("ct@")) {
                    int boundary = s.key.indexOf('@', 3);
                    if (boundary > 3) {
                        String prefix = s.key.substring(0, boundary + 1);
                        for (String alt : s.alternateKeys) {
                            String scoped = prefix + alt;
                            if (CloudTvManagedSites.matchesStored(s, scoped))
                                indexNormalized(scoped, s);
                        }
                    }
                }
                indexNormalized(normalizeBaseSiteKey(s.key), s);
                if (s.originalKey != null) {
                    indexNormalized(normalizeBaseSiteKey(s.originalKey), s);
                }
            }
        }

        private void indexNormalized(String norm, Cms.Site s) {
            if (norm == null || norm.isEmpty()) return;
            Cms.Site existing = byNormalizedKey.get(norm);
            if (existing == null) {
                byNormalizedKey.put(norm, s);
            } else if (existing != s) {
                byNormalizedKey.put(norm, AMBIGUOUS);
            }
        }

        Cms.Site resolve(String storedSiteKey) {
            if (storedSiteKey == null || byExactKey.isEmpty()) return null;
            String key = storedSiteKey.trim();
            if (key.isEmpty()) return null;
            Cms.Site exact = byExactKey.get(key);
            if (exact != null) return exact;
            String norm = key.startsWith("ct@") ? key : normalizeBaseSiteKey(key);
            if (norm.isEmpty()) return null;
            Cms.Site candidate = byNormalizedKey.get(norm);
            return candidate == AMBIGUOUS ? null : candidate;
        }
    }

    private static boolean isGenericVodId(String id) {
        if (id == null) return true;
        String trimmed = id.trim();
        return trimmed.isEmpty()
                || "0".equals(trimmed)
                || "1".equals(trimmed)
                || "null".equalsIgnoreCase(trimmed);
    }

    private static String normalizeCrossDeviceTitle(String title) {
        if (title == null) return "";
        String t = title.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c) || c >= 0x4E00) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Cms.Site resolveCanonicalSiteForDisplay(
            List<Cms.Site> availableSites, String storedSiteKey) {
        if (availableSites == null || availableSites.isEmpty() || storedSiteKey == null) {
            return null;
        }
        String key = storedSiteKey.trim();
        if (key.isEmpty()) return null;
        for (Cms.Site s : availableSites) {
            if (s != null && key.equals(s.key)) return s;
        }
        if (key.startsWith("ct@")) {
            Cms.Site resolved = null;
            for (Cms.Site site : availableSites) {
                if (!CloudTvManagedSites.matchesStored(site, key)) continue;
                if (resolved != null && resolved != site) return null;
                resolved = site;
            }
            return resolved;
        }
        String norm = normalizeBaseSiteKey(key);
        if (norm.isEmpty()) return null;
        Cms.Site unique = null;
        for (Cms.Site s : availableSites) {
            if (s == null || s.key == null) continue;
            if (norm.equals(normalizeBaseSiteKey(s.key))
                    || (s.originalKey != null
                            && norm.equals(normalizeBaseSiteKey(s.originalKey)))) {
                if (unique != null) return null;
                unique = s;
            }
        }
        return unique;
    }

    /**
     * Computes a canonical cross-device display group key so TV-scoped ({@code site::8hex}) and
     * mobile/iOS/Desktop ({@code site}) WebDAV-synced entries for the same program collapse into
     * one unified history row without mutating underlying storage keys or breaking tombstones
     * (#266, #274, #296).
     */
    static String crossDeviceDisplayGroupKey(Entry entry, List<Cms.Site> availableSites) {
        return crossDeviceDisplayGroupKey(
                entry,
                resolveCanonicalSiteForDisplay(availableSites, entry == null ? null : entry.site));
    }

    private static String crossDeviceDisplayGroupKey(Entry entry, SiteDisplayIndex siteIndex) {
        Cms.Site matched =
                siteIndex == null || entry == null ? null : siteIndex.resolve(entry.site);
        return crossDeviceDisplayGroupKey(entry, matched);
    }

    private static String crossDeviceDisplayGroupKey(Entry entry, Cms.Site matched) {
        if (entry == null) return "";
        if (entry.hasMappedOwner()) return "mapped:" + entry.key();
        String rawSite = entry.site == null ? "" : entry.site.trim();
        String rawId = entry.id == null ? "" : entry.id.trim();
        String canonicalSite = "";
        if (matched != null && matched.key != null && !matched.key.trim().isEmpty()) {
            canonicalSite = "resolved:" + matched.key.trim().toLowerCase(Locale.ROOT);
        }
        if (canonicalSite.isEmpty()) {
            String baseSite = normalizeBaseSiteKey(rawSite);
            canonicalSite =
                    "base:" + (baseSite.isEmpty() ? rawSite : baseSite).toLowerCase(Locale.ROOT);
        }
        if (!isGenericVodId(rawId)) {
            return canonicalSite + "\u0000id:" + rawId;
        }
        String normTitle = normalizeCrossDeviceTitle(entry.title);
        if (!normTitle.isEmpty()) {
            return canonicalSite + "\u0000title:" + normTitle;
        }
        return "exact:" + entry.key();
    }

    private static boolean isEntryNewer(Entry candidate, Entry incumbent) {
        if (incumbent == null) return true;
        if (candidate == null) return false;
        if (candidate.updated != incumbent.updated) {
            return candidate.updated > incumbent.updated;
        }
        return candidate.position > incumbent.position;
    }

    /**
     * Collapses duplicate cross-device history rows (e.g. TV {@code site::8hex} + Mobile {@code
     * site} for the same show after WebDAV sync) into a single newest-first display list, backfilling
     * missing poster/title metadata from older siblings while preserving storage & tombstone
     * compatibility (#266, #274, #296).
     */
    static List<Entry> collapseCrossDeviceDuplicates(
            List<Entry> entries, List<Cms.Site> availableSites) {
        if (entries == null || entries.size() <= 1) {
            return entries == null ? Collections.<Entry>emptyList() : new ArrayList<>(entries);
        }
        SiteDisplayIndex siteIndex = new SiteDisplayIndex(availableSites);
        Map<String, Entry> grouped = new LinkedHashMap<>();
        for (Entry raw : entries) {
            if (raw == null) continue;
            String groupKey = crossDeviceDisplayGroupKey(raw, siteIndex);
            Entry cur = grouped.get(groupKey);
            if (cur == null) {
                grouped.put(groupKey, cloneEntry(raw));
            } else if (isEntryNewer(raw, cur)) {
                Entry winner = cloneEntry(raw);
                if ((winner.poster == null || winner.poster.trim().isEmpty())
                        && cur.poster != null
                        && !cur.poster.trim().isEmpty()) {
                    winner.poster = cur.poster;
                }
                if ((winner.title == null || winner.title.trim().isEmpty())
                        && cur.title != null
                        && !cur.title.trim().isEmpty()) {
                    winner.title = cur.title;
                }
                if (sanitizeTmdbKey(winner.tmdbKey).isEmpty()) {
                    winner.tmdbKey = sanitizeTmdbKey(cur.tmdbKey);
                }
                if (sanitizeDoubanId(winner.doubanId).isEmpty()) {
                    winner.doubanId = sanitizeDoubanId(cur.doubanId);
                }
                if (sanitizeMediaYear(winner.mediaYear).isEmpty()) {
                    winner.mediaYear = sanitizeMediaYear(cur.mediaYear);
                }
                grouped.put(groupKey, winner);
            } else {
                if ((cur.poster == null || cur.poster.trim().isEmpty())
                        && raw.poster != null
                        && !raw.poster.trim().isEmpty()) {
                    cur.poster = raw.poster;
                }
                if ((cur.title == null || cur.title.trim().isEmpty())
                        && raw.title != null
                        && !raw.title.trim().isEmpty()) {
                    cur.title = raw.title;
                }
                if (sanitizeTmdbKey(cur.tmdbKey).isEmpty()) {
                    cur.tmdbKey = sanitizeTmdbKey(raw.tmdbKey);
                }
                if (sanitizeDoubanId(cur.doubanId).isEmpty()) {
                    cur.doubanId = sanitizeDoubanId(raw.doubanId);
                }
                if (sanitizeMediaYear(cur.mediaYear).isEmpty()) {
                    cur.mediaYear = sanitizeMediaYear(raw.mediaYear);
                }
            }
        }
        List<Entry> result = new ArrayList<>(grouped.values());
        Collections.sort(result, (a, b) -> Long.compare(b.updated, a.updated));
        return result;
    }

    /** Returns every storage key belonging to the same cross-device display group as {@code target}. */
    static List<String> matchingDuplicateKeys(
            List<Entry> allEntries, Entry target, List<Cms.Site> availableSites) {
        if (target == null) return Collections.emptyList();
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        String targetKey = target.key();
        if (targetKey != null && !targetKey.isEmpty()) keys.add(targetKey);
        if (allEntries == null || allEntries.isEmpty()) return new ArrayList<>(keys);
        SiteDisplayIndex siteIndex = new SiteDisplayIndex(availableSites);
        String group = crossDeviceDisplayGroupKey(target, siteIndex);
        for (Entry e : allEntries) {
            if (e == null) continue;
            if (group.equals(crossDeviceDisplayGroupKey(e, siteIndex))) {
                String k = e.key();
                if (k != null && !k.isEmpty()) keys.add(k);
            }
        }
        return new ArrayList<>(keys);
    }
}
