package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.cloud.movie.tv.DanmuProvider.Candidate;
import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import com.cloud.movie.tv.DanmuProvider.DanmuItem;
import com.cloud.movie.tv.DanmuProvider.EpisodeSession;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The UI thread owns the active request. Video resolution never waits for its result. */
final class TvDanmuPlayback {
    // Compare one effective 30 s window, never the size of the whole XML.
    static final int DENSE_WINDOW = 30;

    static boolean hasVisibleType(DanmuSettingsPanel.DanmuConfig cfg) {
        return cfg.showScroll || cfg.showTop || cfg.showBottom;
    }

    interface Ready {
        void complete(TvDanmuProvider provider, Candidate candidate, boolean sourceFailed);
    }

    interface Playback {
        // Null when the player, episode, selected source or settings have changed.
        DanmuSettingsPanel.DanmuConfig settings();

        void changed(Candidate candidate);
    }

    static boolean shouldReplace(int current, int alternative) {
        return current == 0
                ? alternative > 0
                : current > 0
                        && current < DENSE_WINDOW
                        && alternative >= DENSE_WINDOW
                        && alternative >= 2 * current;
    }

    private static final class Job {
        final String key;
        final String title, label;
        final int year;
        final List<String> hints;
        final List<String> blockRules;
        final boolean scroll, top, bottom;
        final long epoch;
        final DanmuOwnership.RequestContext owner;
        final CancellationToken token = new CancellationToken();
        Ready ready;
        Candidate result;
        int window, count;
        Candidate preview;
        volatile boolean finished;
        // Worker-only handoff between the first exact group and the full catalog.
        boolean triedPreview, settled;
        String failedPreview;
        boolean sourceFailed;
        // A fast first result can be delivered before matching finishes. Publish the
        // final list separately, without making playback or a second worker wait.
        volatile boolean directoryReady;
        volatile Runnable pending;
        // Null means interrupted before the full catalogue. An empty catalogue
        // explicitly denied the preview and cannot be refreshed into a match.
        volatile List<Candidate> matches;
        DanmuProvider.MatchQuery query;
        boolean supplemented;
        long nextRefresh;
        CancellationToken comparing;
        final Map<List<String>, BitSet> checked = new LinkedHashMap<>();

        // A cancelled worker may be winding down while a seek starts another.
        synchronized boolean claimSupplement(CancellationToken token) {
            if (token.isCancelled() || supplemented) return false;
            supplemented = true;
            return true;
        }

        synchronized boolean claimRefresh(CancellationToken token) {
            long now = System.nanoTime();
            if (token.isCancelled() || (nextRefresh != 0 && now - nextRefresh < 0)) return false;
            nextRefresh = now + TimeUnit.MINUTES.toNanos(5);
            return true;
        }

        boolean firstCheck(int window, DanmuSettingsPanel.DanmuConfig cfg) {
            if (window < 0 || window >= 86400000 / DanmuSegmentCache.WINDOW_DURATION_MS)
                return false;
            BitSet windows = checked.get(cfg.blockRules);
            if (windows == null) {
                // At most eight sets of rules, each with eight type masks per window.
                if (checked.size() >= 8) checked.remove(checked.keySet().iterator().next());
                checked.put(cfg.blockRules, windows = new BitSet());
            }
            int bit =
                    8 * window
                            + (cfg.showScroll ? 1 : 0)
                            + (cfg.showTop ? 2 : 0)
                            + (cfg.showBottom ? 4 : 0);
            if (windows.get(bit)) return false;
            windows.set(bit);
            return true;
        }

        void failure(IOException error) {
            sourceFailed = true;
            if (!token.isCancelled())
                trace(
                        error instanceof TvDanmuHttp.Unavailable
                                ? "phase=source-paused"
                                : "phase=source-failed");
        }

        Job(
                String key,
                long epoch,
                DanmuOwnership.RequestContext owner,
                String title,
                String label,
                int year,
                List<String> hints,
                DanmuSettingsPanel.DanmuConfig settings) {
            this.owner = owner;
            this.key = key;
            this.epoch = epoch;
            this.title = title;
            this.label = label;
            this.year = year;
            this.hints = hints;
            blockRules = settings.blockRules;
            scroll = settings.showScroll;
            top = settings.showTop;
            bottom = settings.showBottom;
        }

        boolean sameFilters(DanmuSettingsPanel.DanmuConfig settings) {
            return scroll == settings.showScroll
                    && top == settings.showTop
                    && bottom == settings.showBottom
                    && blockRules.equals(settings.blockRules);
        }

        int count(List<DanmuProvider.DanmuItem> items, DanmuProvider.BlockFilter filter) {
            return DanmuSegmentCache.enabledCount(
                    items, 0, items.size(), filter, scroll, top, bottom);
        }
    }

    private final MainActivity a;
    private long generation = -1;
    private TvDanmuProvider catalog;
    private Job current;
    // The script can take seconds. Reserve both video resolution and UI workers for playback.
    private final ThreadPoolExecutor workers =
            new ThreadPoolExecutor(
                    2,
                    2,
                    25,
                    TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(),
                    task -> {
                        Thread thread = new Thread(task, "tv-danmu");
                        thread.setDaemon(true);
                        thread.setPriority(Thread.NORM_PRIORITY - 1);
                        return thread;
                    });

    TvDanmuPlayback(MainActivity a) {
        this.a = a;
        workers.allowCoreThreadTimeOut(true);
    }

    void close() {
        reset();
        workers.shutdownNow();
    }

    static void trace(String message) {
        if (Log.isLoggable("CloudTvDanmu", Log.DEBUG)) Log.d("CloudTvDanmu", message);
    }

    void reset() {
        stop();
        catalog = null;
        generation = -1;
    }

    void stop() {
        if (current != null) {
            current.ready = null;
            current.pending = null;
            if (current.comparing != null) current.comparing.cancel();
            current.token.cancel();
            current = null;
            workers.getQueue().clear();
        }
    }

    boolean available(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        return !workers.isShutdown()
                && !a.privateMode
                && !a.switchingPrivacy
                && !a.isFinishing()
                && !a.isDestroyed()
                && video != null
                && ep != null
                && !a.isLive()
                && !a.isCast()
                && CloudTvManagedSites.managed(a, site);
    }

    TvDanmuProvider provider() {
        long epoch = CloudTvTvStation.of(a).generation();
        if (catalog != null && generation == epoch) return catalog;
        reset();
        generation = epoch;
        Context app = a.getApplicationContext();
        catalog =
                new TvDanmuProvider(
                        new TvDanmuProvider.Engine() {
                            @Override
                            public void trace(String message) {
                                TvDanmuPlayback.trace(message);
                            }

                            @Override
                            public JSONObject call(
                                    String method,
                                    JSONObject args,
                                    long timeout,
                                    CancellationToken token)
                                    throws IOException {
                                trace("phase=engine-call method=" + method);
                                return TvDanmuRuntime.call(app, method, args, timeout, token);
                            }

                            @Override
                            public JSONObject search(
                                    JSONObject args,
                                    long timeout,
                                    CancellationToken token,
                                    TvDanmuProvider.Progress progress)
                                    throws IOException {
                                trace("phase=engine-call method=search");
                                return TvDanmuRuntime.call(
                                        app,
                                        "search",
                                        args,
                                        timeout,
                                        token,
                                        progress == null ? null : progress::group);
                            }

                            @Override
                            public boolean supportsWindow(String url) {
                                return TvDanmuRuntime.supportsWindow(url);
                            }
                        });
        return catalog;
    }

    // site.key already contains the account scope. No URL, credential or comment goes on disk.
    private static String key(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        String identity = site.key + "\n" + video.id + "\n" + video.title + "\n" + ep.name;
        // Some playlists give multiple different episodes the same label. Only in that case
        // use a local fingerprint to avoid sharing a correction with a different entry.
        for (Cms.Line line : video.lines) {
            if (!line.episodes.contains(ep)) continue;
            for (Cms.Episode other : line.episodes) {
                if (other != ep && java.util.Objects.equals(other.name, ep.name)) {
                    identity += "\n" + line.name + "\n" + LibraryWire.label(String.valueOf(ep.url));
                    break;
                }
            }
            break;
        }
        return LibraryWire.label(identity);
    }

    private SharedPreferences bindings() {
        return a.getSharedPreferences("tv_builtin_danmu", Context.MODE_PRIVATE);
    }

    boolean bound(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        return available(site, video, ep) && bindings().contains(key(site, video, ep));
    }

    void bind(Cms.Site site, Cms.Video video, Cms.Episode ep, String keyword, Candidate item) {
        if (!available(site, video, ep)) return;
        stop();
        String key = key(site, video, ep);
        if (item == null) bindings().edit().remove(key).apply();
        else if (item.boundEpisodeId.startsWith("builtin:") && TvDanmuProvider.searchable(keyword))
            bindings().edit().putString(key, item.boundEpisodeId + "\n" + keyword).apply();
    }

    void cancel(DanmuOwnership.RequestContext owner) {
        if (current != null && current.owner.matches(owner)) stop();
    }

    void suspend(DanmuOwnership.RequestContext owner) {
        // A preview may already be mounted while the full directory is still loading.
        if (current != null && current.owner.matches(owner)) {
            current.pending = null;
            if (current.comparing != null) current.comparing.cancel();
            current.token.cancel();
        }
    }

    boolean dense(
            DanmuOwnership.RequestContext owner,
            int window,
            DanmuSegmentCache cache,
            DanmuSettingsPanel.DanmuConfig settings) {
        // The ready slice reflects the latest display types and block rules, even
        // if the selection was made earlier in this same 30-second window.
        if (cache != null && cache.isCurrentWindow(window)) {
            int visible = cache.currentWindowCount();
            if (visible >= 0) return visible >= DENSE_WINDOW;
        }
        Job job = current;
        return job != null
                && job.finished
                && job.result != null
                && job.window == window
                && job.count >= DENSE_WINDOW
                && job.sameFilters(settings)
                && job.owner.matches(owner)
                && !job.token.isCancelled()
                && job.epoch == CloudTvTvStation.of(a).generation();
    }

    boolean richerThanDirect(int window, int directCount) {
        return current != null
                && current.window == window
                && current.result != null
                && directCount < DENSE_WINDOW
                && current.count >= Math.max(4, directCount * 2);
    }

    void warm(
            DanmuOwnership.RequestContext owner,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            int position) {
        if (!DanmuOwnership.GLOBAL.isCurrentOwner(owner)) return;
        if (current != null && !current.owner.matches(owner)) stop();
        if (!available(site, video, ep)) return;
        String series =
                VideoSkipStore.recordKey(site.key, VideoSkipStore.videoKeyFrom(video, null));
        DanmuSettingsPanel.DanmuConfig cfg = DanmuSettingsPanel.loadConfig(a, true, series);
        if (!cfg.enabled || !hasVisibleType(cfg)) return;
        if (!bound(site, video, ep)
                && (!cfg.serverUrls.isEmpty()
                        || (site.danmakuUrl != null && !site.danmakuUrl.trim().isEmpty())
                        || (a.config.danmakuUrls != null && !a.config.danmakuUrls.isEmpty())
                        || (ep.media != null
                                && (!ep.media.optString("danmaku").isEmpty()
                                        || ep.media.optJSONArray("danmakuList") != null)))) return;
        attach(owner, site, video, line, ep, position, cfg, null);
    }

    // Copy text only, on the owner thread. Never infer a period from a truncated
    // catalogue. Keep the TV's existing 1000-row limit and parse on its worker.
    private static List<String> issueHints(Cms.Video video, Cms.Line selected) {
        if (video.lines.size() < 2 || !video.lines.contains(selected))
            return Collections.emptyList();
        List<String> rows = new ArrayList<>();
        for (Cms.Line line : video.lines) {
            if (line == selected) continue;
            if (line.episodes.size() > 1000 - rows.size()) return Collections.emptyList();
            for (Cms.Episode item : line.episodes) rows.add(item.name);
        }
        return rows;
    }

    CancellationToken attach(
            DanmuOwnership.RequestContext owner,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            long position,
            DanmuSettingsPanel.DanmuConfig settings,
            Ready callback) {
        if (!settings.enabled
                || !hasVisibleType(settings)
                || !DanmuOwnership.GLOBAL.isCurrentOwner(owner)
                || !available(site, video, ep)) return null;
        TvDanmuProvider p = provider();
        String key = key(site, video, ep);
        int window =
                DanmuSegmentCache.computeFetchWindowIndex(
                        DanmuSegmentCache.computeEffectiveMs(position, settings.timeOffsetMs));
        String saved = bindings().getString(key, "");
        String raw = video.title == null ? "" : video.title.trim();
        SeriesScrapeStore.OverrideRecord edit = SeriesScrapeStore.load(a, site.key, video.id, raw);
        String title =
                edit != null && !edit.danmuTitleOverride.isEmpty() ? edit.danmuTitleOverride : raw;
        String label = ep.name == null ? "" : ep.name;
        int idx = line == null ? -1 : line.episodes.indexOf(ep);
        if (edit != null
                && idx >= 0
                && (edit.episodeNumberOverrides.containsKey(idx) || edit.episodeOffset != 0)) {
            int corrected =
                    TvSeriesScraper.resolveDanmuEpisodeNumber(title, line.episodes, idx, edit);
            if (corrected > 0) label = "第" + corrected + "集";
        }
        int year = TvDanmuMatch.releaseYear(title, video.year);
        List<String> hints =
                saved.isEmpty() && idx >= 0 && TvDanmuMatch.dated(label)
                        ? issueHints(video, line)
                        : Collections.emptyList();
        if (current != null
                && current.owner.matches(owner)
                && current.key.equals(key)
                && current.year == year
                && current.title.equals(title)
                && current.label.equals(label)
                && current.hints.equals(hints)
                && current.sameFilters(settings)
                && !current.token.isCancelled()
                && current.window == window
                && (!current.finished
                        || (current.result != null
                                && p.canReopen(current.result.boundEpisodeId)))) {
            Job job = current;
            if (callback != null) {
                job.ready = callback;
                if (job.finished) a.ui.post(() -> deliver(job, site, video, ep));
            }
            return job.token;
        }
        stop();
        if (saved.isEmpty() && !TvDanmuProvider.searchable(title)) return null;
        Job job = new Job(key, generation, owner, title, label, year, hints, settings);
        job.ready = callback;
        current = job;
        boolean movie =
                (video.tmdbMovieId != null && !video.tmdbMovieId.isEmpty())
                        || (idx >= 0
                                && line.episodes.size() == 1
                                && ((video.genre != null && video.genre.contains("电影"))
                                        || TvSeriesScraper.isSingleMovieLine(
                                                title, line.episodes, idx)));
        job.window = window;
        job.firstCheck(window, settings);
        trace("phase=start");
        workers.execute(
                () -> {
                    Candidate chosen = null;
                    try {
                        job.token.throwIfCancelled();
                        DanmuProvider.BlockFilter filter =
                                DanmuProvider.BlockFilter.compile(job.blockRules);
                        String target = TvDanmuMatch.withIssue(title, job.label, year, hints);
                        if (target == null) {
                            finish(job, site, video, ep, null);
                            return;
                        }
                        DanmuProvider.MatchQuery query =
                                new DanmuProvider.MatchQuery(
                                        title, target, 0, 0L, 0, movie, "", "");
                        int split = saved.indexOf('\n');
                        if (saved.isEmpty() && settings.serverUrls.isEmpty()) job.query = query;
                        TvDanmuProvider.Progress progress =
                                snapshot -> {
                                    if (job.token.isCancelled()
                                            || job.finished
                                            || workers.isShutdown()) return;
                                    trace("phase=group");
                                    workers.execute(
                                            () -> {
                                                if (job.token.isCancelled() || job.finished) return;
                                                try {
                                                    Candidate fast =
                                                            split > 0
                                                                    ? p.earlySaved(
                                                                            saved.substring(
                                                                                    0, split),
                                                                            job.token,
                                                                            snapshot)
                                                                    : p.early(
                                                                            query, year, movie,
                                                                            job.token, snapshot);
                                                    if (fast == null) return;
                                                    synchronized (job) {
                                                        if (job.triedPreview
                                                                || job.settled
                                                                || job.token.isCancelled()) return;
                                                        job.triedPreview = true;
                                                        int size;
                                                        try {
                                                            DanmuProvider.EpisodeSession session =
                                                                    p.openSession(
                                                                            fast.boundEpisodeId,
                                                                            job.token);
                                                            size =
                                                                    job.count(
                                                                            p.fetchWindow(
                                                                                    session, window,
                                                                                    job.token),
                                                                            filter);
                                                        } catch (IOException failed) {
                                                            job.failedPreview = fast.boundEpisodeId;
                                                            job.failure(failed);
                                                            return;
                                                        }
                                                        job.count = size;
                                                        if (split <= 0 && size < DENSE_WINDOW) {
                                                            job.preview = fast;
                                                            return;
                                                        }
                                                        trace("phase=fast-ready count=" + size);
                                                        finish(job, site, video, ep, fast);
                                                    }
                                                } catch (IOException | RuntimeException ignored) {
                                                    // Slow, failed and empty windows keep the
                                                    // full-source fallback.
                                                }
                                            });
                                };
                        List<Candidate> candidates =
                                split > 0
                                        ? Collections.singletonList(
                                                p.saved(
                                                        saved.substring(split + 1),
                                                        saved.substring(0, split),
                                                        job.token,
                                                        progress))
                                        : p.match(query, year, movie, job.token, progress);
                        if (job.query != null) job.matches = candidates;
                        trace("phase=matched count=" + candidates.size());
                        synchronized (job) {
                            if (job.settled || job.token.isCancelled()) return;
                            job.triedPreview = true;
                        }
                        // At most three exact platform matches including the preview, as on
                        // low-memory TVs the search and window scripts may share one VM.
                        chosen = job.preview;
                        int bestCount = chosen == null ? -1 : job.count;
                        int attempts = chosen == null && job.failedPreview == null ? 0 : 1;
                        for (int pass = 0; pass < 2; pass++) {
                            List<Candidate> batch = candidates;
                            if (pass == 1) {
                                if (split > 0
                                        || candidates.isEmpty()
                                        || bestCount >= DENSE_WINDOW
                                        || attempts >= 3) break;
                                job.supplemented = true;
                                batch = p.more(query, year, movie, job.token, candidates);
                                job.matches = combined(candidates, batch);
                                trace("phase=supplement count=" + batch.size());
                            }
                            for (Candidate candidate : p.cachedFirst(batch, window, DENSE_WINDOW)) {
                                if (candidate == null || attempts >= 3) break;
                                job.token.throwIfCancelled();
                                if (candidate.boundEpisodeId.equals(job.failedPreview)
                                        || (job.preview != null
                                                && candidate.boundEpisodeId.equals(
                                                        job.preview.boundEpisodeId))) continue;
                                attempts++;
                                try {
                                    DanmuProvider.EpisodeSession session =
                                            p.openSession(candidate.boundEpisodeId, job.token);
                                    int count =
                                            job.count(
                                                    p.fetchWindow(session, window, job.token),
                                                    filter);
                                    if (count > bestCount) {
                                        bestCount = job.count = count;
                                        chosen = candidate;
                                    }
                                    if (split > 0 || count >= DENSE_WINDOW) break;
                                } catch (IOException unavailable) {
                                    job.token.throwIfCancelled();
                                    job.failure(unavailable);
                                }
                            }
                        }
                        if (chosen != null) trace("phase=ready count=" + job.count);
                    } catch (IOException | RuntimeException ignored) {
                        job.sourceFailed = true;
                        if (!job.token.isCancelled()) trace("phase=match-failed");
                    } finally {
                        job.directoryReady = true;
                        if (job.pending != null) a.ui.post(() -> resumeComparison(job));
                    }
                    finish(job, site, video, ep, chosen);
                });
        return job.token;
    }

    private static List<Candidate> combined(List<Candidate> first, List<Candidate> extra) {
        if (extra.isEmpty()) return first;
        List<Candidate> result = new ArrayList<>(first);
        result.addAll(extra);
        return result;
    }

    void follow(DanmuOwnership.RequestContext owner, DanmuSegmentCache cache, Playback playback) {
        Job job = current;
        if (job == null || job.query == null || !job.owner.matches(owner)) return;
        cache.setPlayingWindowListener(
                (window, token) -> {
                    if (!active(job, token)) return;
                    job.pending = null;
                    int count = cache.currentWindowCount();
                    if (count < 0 || count >= DENSE_WINDOW) return;
                    job.comparing = token;
                    cache.setComparisonPending(token, true);
                    job.pending =
                            () -> {
                                DanmuSettingsPanel.DanmuConfig cfg =
                                        active(job, token) ? playback.settings() : null;
                                EpisodeSession session = cache.getCurrentSession();
                                if (cfg == null
                                        || !cfg.enabled
                                        || !hasVisibleType(cfg)
                                        || !cfg.serverUrls.isEmpty()
                                        || session == null
                                        || !session.boundEpisodeId.equals(job.result.boundEpisodeId)
                                        || !job.firstCheck(window, cfg)) {
                                    cache.setComparisonPending(token, false);
                                    return;
                                }
                                Candidate selected = job.result;
                                TvDanmuProvider p = catalog;
                                workers.execute(
                                        () ->
                                                compare(
                                                        job, p, selected, window, count, token, cfg,
                                                        cache, playback));
                            };
                    if (job.directoryReady) resumeComparison(job);
                });
    }

    private boolean active(Job job, CancellationToken token) {
        return current == job
                && !token.isCancelled()
                && job.finished
                && job.result != null
                && !a.privateMode
                && !a.switchingPrivacy
                && !a.isLive()
                && !a.isCast()
                && !a.isFinishing()
                && !a.isDestroyed()
                && job.epoch == CloudTvTvStation.of(a).generation()
                && DanmuOwnership.GLOBAL.isCurrentOwner(job.owner);
    }

    private void resumeComparison(Job job) {
        Runnable pending = job.pending;
        job.pending = null;
        if (pending != null) pending.run();
    }

    private void compare(
            Job job,
            TvDanmuProvider p,
            Candidate selected,
            int window,
            int count,
            CancellationToken token,
            DanmuSettingsPanel.DanmuConfig cfg,
            DanmuSegmentCache cache,
            Playback playback) {
        boolean awaitingUi = false;
        try {
            token.throwIfCancelled();
            DanmuProvider.BlockFilter filter = DanmuProvider.BlockFilter.compile(cfg.blockRules);
            List<Candidate> batch = job.matches;
            // A suspended early search or an expired directory can be refreshed at most
            // once per provider cache lifetime. Never restart attach for a sparse window.
            if (batch != null && !TvDanmuProvider.confirms(selected, batch)) return;
            if (batch == null || !p.canReopen(selected.boundEpisodeId)) {
                if (!job.claimRefresh(token)) return;
                batch = p.match(job.query, job.year, job.query.isMovie, token);
                token.throwIfCancelled();
                job.matches = batch;
                if (!TvDanmuProvider.confirms(selected, batch)) return;
            }
            int attempts = 0;
            for (int pass = 0; pass < 2; pass++) {
                if (pass == 1) {
                    if (attempts >= 2 || !job.claimSupplement(token)) break;
                    batch = p.more(job.query, job.year, job.query.isMovie, token, job.matches);
                    token.throwIfCancelled();
                    job.matches = combined(job.matches, batch);
                }
                for (Candidate candidate : p.cachedFirst(batch, window, DENSE_WINDOW)) {
                    token.throwIfCancelled();
                    if (attempts >= 2) break;
                    if (!p.sameTimeline(selected, candidate)) continue;
                    attempts++;
                    try {
                        EpisodeSession session = p.openSession(candidate.boundEpisodeId, token);
                        List<DanmuItem> rows = p.fetchWindow(session, window, token);
                        List<DanmuItem> filtered = DanmuSegmentCache.filterItems(rows, filter);
                        int size =
                                DanmuSegmentCache.enabledCount(
                                        filtered,
                                        0,
                                        filtered.size(),
                                        DanmuProvider.BlockFilter.EMPTY,
                                        cfg.showScroll,
                                        cfg.showTop,
                                        cfg.showBottom);
                        if (!shouldReplace(count, size)
                                || !p.aligned(cache.getCurrentSession(), session, selected))
                            continue;
                        a.ui.post(
                                () -> {
                                    cache.setComparisonPending(token, false);
                                    if (!active(job, token)
                                            || job.result != selected
                                            || !p.aligned(
                                                    cache.getCurrentSession(), session, selected))
                                        return;
                                    DanmuSettingsPanel.DanmuConfig latest = playback.settings();
                                    if (latest == null
                                            || !latest.enabled
                                            || !latest.serverUrls.isEmpty()
                                            || latest.showScroll != cfg.showScroll
                                            || latest.showTop != cfg.showTop
                                            || latest.showBottom != cfg.showBottom
                                            || !latest.blockRules.equals(cfg.blockRules)
                                            || !cache.replacePlayingWindow(
                                                    token, window, session, rows, filtered)) return;
                                    job.result = candidate;
                                    job.window = window;
                                    job.count = size;
                                    playback.changed(candidate);
                                });
                        awaitingUi = true;
                        return;
                    } catch (IOException unavailable) {
                        token.throwIfCancelled();
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // An optional comparison never clears a working source or its retry state.
        } finally {
            if (!awaitingUi) cache.setComparisonPending(token, false);
        }
    }

    private void finish(Job job, Cms.Site site, Cms.Video video, Cms.Episode ep, Candidate result) {
        synchronized (job) {
            if (job.token.isCancelled() || job.settled) return;
            job.settled = true;
        }
        a.ui.post(
                () -> {
                    if (current != job || job.finished || job.token.isCancelled()) return;
                    // The final catalogue can time out after a valid preview arrived.
                    job.result = result != null ? result : job.preview;
                    job.finished = true;
                    deliver(job, site, video, ep);
                });
    }

    private void deliver(Job job, Cms.Site site, Cms.Video video, Cms.Episode ep) {
        Ready callback = job.ready;
        job.ready = null;
        if (callback == null
                || current != job
                || job.token.isCancelled()
                || CloudTvTvStation.of(a).generation() != job.epoch
                || !available(site, video, ep)
                || !job.key.equals(key(site, video, ep))
                || job.year != TvDanmuMatch.releaseYear(job.title, video.year)) return;
        if (DanmuOwnership.GLOBAL.isCurrentOwner(job.owner))
            callback.complete(catalog, job.result, job.result == null && job.sourceFailed);
    }
}
