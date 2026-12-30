package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.cloud.movie.DanmuProvider.Candidate;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuProvider.EpisodeSession;
import com.cloud.movie.DanmuSegmentCache.WindowSample;
import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The UI thread owns the active request. Video resolution never waits for its result. */
final class MobileDanmuPlayback {
    interface Ready {
        void complete(MobileDanmuProvider provider, Candidate candidate, boolean sourceFailed);
    }

    // A 30s segment with less than one comment per second is worth comparing.
    // Do not swap sources for a marginal gain or for the length of an entire XML file.
    static final int DENSE_WINDOW = 30;

    static boolean visible(DanmuSettingsPanel.DanmuConfig cfg) {
        return cfg != null && cfg.enabled && (cfg.showScroll || cfg.showTop || cfg.showBottom);
    }

    static boolean shouldReplace(int current, int alternative) {
        if (current == 0) return alternative > 0;
        return current > 0
                && current < DENSE_WINDOW
                && alternative >= DENSE_WINDOW
                && alternative >= 2 * current;
    }

    private static final class Directory {
        final DanmuProvider.MatchQuery query;
        volatile List<Candidate> primary;
        volatile List<Candidate> extra;
        final Map<String, Long> retryAfter = new HashMap<>();

        Directory(DanmuProvider.MatchQuery query, List<Candidate> primary) {
            this.query = query;
            this.primary = primary;
        }

        List<Candidate> known(MobileDanmuProvider p, int year, CancellationToken token)
                throws IOException {
            // If hiding interrupted a preview's directory, rebuild it at most
            // once, and only on demand in a later visible sparse window.
            synchronized (this) {
                if (primary != null) return primary;
                token.throwIfCancelled();
                primary = Collections.emptyList();
            }
            return primary = p.match(query, year, false, token);
        }

        synchronized boolean delayed(Candidate item) {
            Long until = retryAfter.get(item.boundEpisodeId);
            return until != null && System.nanoTime() - until < 0;
        }

        synchronized void delay(Candidate item, IOException error) {
            long ms =
                    error instanceof DanmuProvider.HttpStatusException
                            ? ((DanmuProvider.HttpStatusException) error).retryAfterMs
                            : 0;
            retryAfter.put(
                    item.boundEpisodeId,
                    System.nanoTime()
                            + TimeUnit.MILLISECONDS.toNanos(
                                    Math.max(3000L, Math.min(86400000L, ms))));
        }

        // Only one expansion per episode, including an empty or failed response.
        List<Candidate> more(MobileDanmuProvider p, int year, CancellationToken token)
                throws IOException {
            synchronized (this) {
                if (extra != null) return extra;
                token.throwIfCancelled();
                extra = Collections.emptyList();
            }
            return extra = p.more(query, year, false, token, primary);
        }
    }

    private static final class Checked {
        final int types;
        final BlockFilter filter;
        final BitSet windows = new BitSet();

        Checked(int types, BlockFilter filter) {
            this.types = types;
            this.filter = filter;
        }
    }

    private static final class Job {
        final String key;
        final long epoch;
        final int year;
        final List<String> hints;
        final List<String> blockRules;
        final boolean scroll, top, bottom;
        final CancellationToken token = new CancellationToken();
        final CancellationToken catalogToken = new CancellationToken();
        Ready ready;
        Candidate result;
        int window, count;
        Candidate sparsePreview;
        volatile boolean finished;
        // Worker-only handoff between the first exact group and the full catalog.
        boolean triedPreview, settled;
        String failedPreview;
        boolean sourceFailed;
        volatile Directory directory;
        volatile boolean catalogComplete;
        volatile Runnable waiting;
        final List<Checked> history = new ArrayList<>();

        synchronized boolean firstCheck(int index, int types, BlockFilter filter) {
            if (index < 0 || index >= 86400000 / DanmuSegmentCache.WINDOW_DURATION_MS) return false;
            for (Checked checked : history) {
                if (checked.types != types || !checked.filter.sameRules(filter)) continue;
                if (checked.windows.get(index)) return false;
                checked.windows.set(index);
                return true;
            }
            if (history.size() >= 8) history.remove(0);
            Checked next = new Checked(types, filter);
            next.windows.set(index);
            history.add(next);
            return true;
        }

        void failure(IOException error) {
            sourceFailed = true;
            if (!token.isCancelled())
                trace(
                        error instanceof MobileDanmuHttp.Unavailable
                                ? "phase=source-paused"
                                : "phase=source-failed");
        }

        Job(
                String key,
                long epoch,
                int year,
                List<String> hints,
                DanmuSettingsPanel.DanmuConfig settings) {
            token.onCancel(catalogToken::cancel);
            this.key = key;
            this.epoch = epoch;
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

        void confirm(WindowSample sample) {
            window = sample.index;
            count = sample.count;
        }

        boolean identifies(Cms.Site site, Cms.Video video, Cms.Episode ep) {
            return key.equals(key(site, video, ep))
                    && year == MobileDanmuMatch.releaseYear(video.title, video.year);
        }
    }

    private final MainActivity a;
    private long generation = -1;
    private MobileDanmuProvider catalog;
    private Job current;

    MobileDanmuPlayback(MainActivity a) {
        this.a = a;
    }

    static void trace(String message) {
        if (Log.isLoggable("CloudDanmu", Log.DEBUG)) Log.d("CloudDanmu", message);
    }

    void reset() {
        stop();
        catalog = null;
        generation = -1;
    }

    private void stop() {
        if (current != null) {
            current.ready = null;
            current.token.cancel();
            current = null;
        }
    }

    boolean available(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        return !a.privateMode
                && !a.switchingPrivacy
                && !a.isFinishing()
                && !a.isDestroyed()
                && video != null
                && ep != null
                && !a.isTvDevice()
                && !a.isLive()
                && !a.isCast()
                && CloudTvManagedSites.managed(a, site);
    }

    MobileDanmuProvider provider() {
        long epoch = CloudTvSession.get(a).generation();
        if (catalog != null && generation == epoch) return catalog;
        reset();
        generation = epoch;
        Context app = a.getApplicationContext();
        catalog =
                new MobileDanmuProvider(
                        new MobileDanmuProvider.Engine() {
                            @Override
                            public void trace(String message) {
                                MobileDanmuPlayback.trace(message);
                            }

                            @Override
                            public JSONObject call(
                                    String method,
                                    JSONObject args,
                                    long timeout,
                                    CancellationToken token)
                                    throws IOException {
                                trace("phase=engine-call method=" + method);
                                return MobileDanmuRuntime.call(app, method, args, timeout, token);
                            }

                            @Override
                            public JSONObject search(
                                    JSONObject args,
                                    long timeout,
                                    CancellationToken token,
                                    MobileDanmuProvider.Progress progress)
                                    throws IOException {
                                trace("phase=engine-call method=search");
                                return MobileDanmuRuntime.call(
                                        app,
                                        "search",
                                        args,
                                        timeout,
                                        token,
                                        progress == null ? null : progress::group);
                            }

                            @Override
                            public boolean supportsWindow(String url) {
                                return MobileDanmuRuntime.supportsWindow(url);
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
                    identity +=
                            "\n" + line.lineId() + "\n" + LibraryWire.label(String.valueOf(ep.url));
                    break;
                }
            }
            break;
        }
        return LibraryWire.label(identity);
    }

    private SharedPreferences bindings() {
        return a.getSharedPreferences("mobile_builtin_danmu", Context.MODE_PRIVATE);
    }

    boolean bound(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        return available(site, video, ep) && bindings().contains(key(site, video, ep));
    }

    void bind(Cms.Site site, Cms.Video video, Cms.Episode ep, String keyword, Candidate item) {
        if (!available(site, video, ep)) return;
        stop();
        String key = key(site, video, ep);
        if (item == null) bindings().edit().remove(key).apply();
        else if (item.boundEpisodeId.startsWith("builtin:")
                && MobileDanmuProvider.searchable(keyword))
            bindings().edit().putString(key, item.boundEpisodeId + "\n" + keyword).apply();
    }

    void cancel(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        if (current != null
                && site != null
                && video != null
                && ep != null
                && current.key.equals(key(site, video, ep))) stop();
    }

    void hide(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        if (current != null
                && current.finished
                && !current.catalogComplete
                && current.identifies(site, video, ep)) current.catalogToken.cancel();
    }

    boolean keepAutomatic(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        return current != null
                && current.finished
                && current.result != null
                && !current.token.isCancelled()
                && current.count >= DENSE_WINDOW
                && available(site, video, ep)
                && current.identifies(site, video, ep)
                && current.epoch == CloudTvSession.get(a).generation();
    }

    static int windowAt(int position, long offset) {
        return DanmuSegmentCache.computeFetchWindowIndex(
                DanmuSegmentCache.computeEffectiveMs(Math.max(0, position), offset));
    }

    boolean richerThanDirect(int position, long offset, int directCount) {
        return current != null
                && current.window == windowAt(position, offset)
                && current.result != null
                && current.count >= Math.max(4, directCount * 2);
    }

    void warm(Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep, int position) {
        stop();
        if (!available(site, video, ep)) return;
        DanmuSettingsPanel.DanmuConfig cfg =
                PlaybackControls.withSubscriptionDanmuServers(
                        a, site, DanmuSettingsPanel.loadConfig(a, false));
        if (!visible(cfg)) return;
        if (!bound(site, video, ep)
                && (!cfg.serverUrls.isEmpty()
                        || !PlaybackControls.collectResolvedDanmakuUrls(a, site, video, ep, ep)
                                .isEmpty())) return;
        attach(site, video, line, ep, position, cfg, null);
    }

    // Snapshot labels on the owner thread. Match them off-thread, and skip oversized
    // details entirely rather than trusting a prefix that might omit a contradiction.
    private static List<String> issueHints(Cms.Video video, Cms.Line current, Cms.Episode ep) {
        if (current == null
                || video.lines.size() < 2
                || !MobileDanmuMatch.needsIssue(ep.name)
                || !video.lines.contains(current)
                || !current.episodes.contains(ep)) return Collections.emptyList();
        List<String> labels = new ArrayList<>();
        for (Cms.Line line : video.lines) {
            if (line == current) continue;
            if (line.episodes.size() > 1500 - labels.size()) return Collections.emptyList();
            for (Cms.Episode row : line.episodes) labels.add(row.name);
        }
        return labels;
    }

    // Worker only. A verified local binding can rescue a translated title after an
    // automatic miss. Never send its ID, scrape details or media URL to the engine.
    private DanmuProvider.MatchQuery alternate(
            Job job, Cms.Site site, Cms.Video video, DanmuProvider.MatchQuery query, boolean movie)
            throws IOException {
        if (job.year <= 0
                || !query.title.equals(video.title)
                || (video.genre != null
                        && (video.genre.contains("综艺") || video.genre.contains("真人秀"))))
            return null;
        String label =
                MobileDanmuMatch.regularLabel(query.title, query.episodeTitle, job.year, movie);
        if (label == null) return null;
        job.token.throwIfCancelled();
        JSONObject binding = MobileSeriesScrape.load(a, site, video);
        job.token.throwIfCancelled();
        if (binding == null
                || job.epoch != CloudTvSession.get(a).generation()
                || !"tmdb".equalsIgnoreCase(binding.optString("provider"))
                || !binding.optString("id").matches("[1-9][0-9]{0,9}")
                || !(movie ? "movie" : "tv").equals(binding.optString("kind"))) return null;
        String sourceId = movie ? video.tmdbMovieId : video.tmdbSeriesId;
        if (sourceId != null && !sourceId.isEmpty() && !sourceId.equals(binding.optString("id")))
            return null;
        String name = binding.optString("title").trim();
        if (!MobileDanmuProvider.searchable(name)
                || MobileDanmuMatch.query(name).isEmpty()
                || MobileDanmuMatch.query(query.title)
                        .equalsIgnoreCase(MobileDanmuMatch.query(name))
                || MobileDanmuMatch.releaseYear(name, binding.optString("year")) != job.year)
            return null;
        int season = MobileDanmuMatch.season(query.title, query.episodeTitle);
        if (season < 0 || season != MobileDanmuMatch.season(name, label)) return null;
        return new DanmuProvider.MatchQuery(name, label, season, 0, 0L);
    }

    CancellationToken attach(
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            int position,
            DanmuSettingsPanel.DanmuConfig settings,
            Ready callback) {
        if (!available(site, video, ep)) return null;
        if (!visible(settings)) {
            cancel(site, video, ep);
            return null;
        }
        MobileDanmuProvider p = provider();
        String key = key(site, video, ep);
        int window = windowAt(position, settings.timeOffsetMs);
        int year = MobileDanmuMatch.releaseYear(video.title, video.year);
        String saved = bindings().getString(key, "");
        List<String> hints =
                saved.isEmpty() ? issueHints(video, line, ep) : Collections.emptyList();
        if (current != null
                && current.key.equals(key)
                && !current.token.isCancelled()
                && current.year == year
                && current.hints.equals(hints)
                && current.sameFilters(settings)
                && current.window == window
                && (!current.finished
                        || (current.result != null
                                && p.canReopen(current.result.boundEpisodeId)))) {
            current.ready = callback;
            if (current.finished) deliver(current, site, video, ep);
            return current == null ? null : current.token;
        }
        stop();
        if (saved.isEmpty() && !MobileDanmuProvider.searchable(video.title)) return null;
        Job job = new Job(key, generation, year, hints, settings);
        job.ready = callback;
        current = job;
        String title = video.title, label = ep.name;
        boolean movie =
                (video.tmdbMovieId != null && !video.tmdbMovieId.isEmpty())
                        || (line != null
                                && line.episodes.size() == 1
                                && video.genre != null
                                && video.genre.contains("电影"));
        job.window = window;
        trace("phase=start");
        a.worker.execute(
                () -> {
                    Candidate chosen = null;
                    try {
                        job.token.throwIfCancelled();
                        DanmuProvider.BlockFilter filter =
                                DanmuProvider.BlockFilter.compile(job.blockRules);
                        job.firstCheck(
                                window,
                                (job.scroll ? 1 : 0) | (job.top ? 2 : 0) | (job.bottom ? 4 : 0),
                                filter);
                        String wanted = MobileDanmuMatch.withIssue(title, label, year, hints);
                        if (wanted == null && !hints.isEmpty()) {
                            finish(job, site, video, ep, null);
                            return;
                        }
                        DanmuProvider.MatchQuery query =
                                new DanmuProvider.MatchQuery(title, wanted, 0, 0, 0L);
                        int split = saved.indexOf('\n');
                        List<Candidate> candidates =
                                split > 0
                                        ? Collections.singletonList(
                                                p.saved(
                                                        saved.substring(split + 1),
                                                        saved.substring(0, split),
                                                        job.token))
                                        : p.match(
                                                query,
                                                year,
                                                movie,
                                                job.catalogToken,
                                                snapshot -> {
                                                    if (job.token.isCancelled() || job.finished)
                                                        return;
                                                    trace("phase=group");
                                                    a.worker.execute(
                                                            () -> {
                                                                if (job.token.isCancelled()
                                                                        || job.finished) return;
                                                                try {
                                                                    Candidate fast =
                                                                            p.early(
                                                                                    query, year,
                                                                                    movie,
                                                                                    job.token,
                                                                                    snapshot);
                                                                    if (fast == null) return;
                                                                    synchronized (job) {
                                                                        if (job.triedPreview
                                                                                || job.settled
                                                                                || job.token
                                                                                        .isCancelled())
                                                                            return;
                                                                        job.triedPreview = true;
                                                                        int size;
                                                                        try {
                                                                            DanmuProvider
                                                                                            .EpisodeSession
                                                                                    session =
                                                                                            p
                                                                                                    .openSession(
                                                                                                            fast.boundEpisodeId,
                                                                                                            job.token);
                                                                            size =
                                                                                    job.count(
                                                                                            p
                                                                                                    .fetchWindow(
                                                                                                            session,
                                                                                                            window,
                                                                                                            job.token),
                                                                                            filter);
                                                                        } catch (
                                                                                IOException
                                                                                        failed) {
                                                                            job.failedPreview =
                                                                                    fast.boundEpisodeId;
                                                                            job.failure(failed);
                                                                            return;
                                                                        }
                                                                        job.count = size;
                                                                        if (size < DENSE_WINDOW) {
                                                                            if (size > 0)
                                                                                job.sparsePreview =
                                                                                        fast;
                                                                            return;
                                                                        }
                                                                        trace(
                                                                                "phase=fast-ready count="
                                                                                        + size);
                                                                        finish(
                                                                                job, site, video,
                                                                                ep, fast);
                                                                    }
                                                                } catch (IOException
                                                                        | RuntimeException
                                                                                ignored) {
                                                                    // Slow, failed and empty
                                                                    // windows keep the full-source
                                                                    // fallback.
                                                                }
                                                            });
                                                });
                        DanmuProvider.MatchQuery matched = query;
                        if (split <= 0 && candidates.isEmpty() && !job.finished) {
                            DanmuProvider.MatchQuery fallback =
                                    alternate(job, site, video, query, movie);
                            if (fallback != null) {
                                matched = fallback;
                                candidates = p.match(fallback, year, movie, job.catalogToken);
                            }
                        }
                        trace("phase=matched count=" + candidates.size());
                        if (split <= 0 && !movie)
                            job.directory = new Directory(matched, candidates);
                        synchronized (job) {
                            if (job.settled || job.token.isCancelled()) return;
                            job.triedPreview = true;
                        }
                        chosen = job.sparsePreview;
                        int bestCount = chosen == null ? -1 : job.count;
                        int extraAttempts = 0;
                        for (int pass = 0; pass < 2; pass++) {
                            List<Candidate> batch = candidates;
                            if (pass == 1) {
                                if (split > 0 || candidates.isEmpty() || bestCount >= DENSE_WINDOW)
                                    break;
                                batch =
                                        job.directory == null
                                                ? p.more(
                                                        matched, year, movie, job.token, candidates)
                                                : job.directory.more(p, year, job.token);
                                trace("phase=supplement count=" + batch.size());
                            }
                            for (Candidate candidate : p.cachedFirst(batch, window, DENSE_WINDOW)) {
                                if (candidate == null || extraAttempts >= 3) break;
                                job.token.throwIfCancelled();
                                if (candidate.boundEpisodeId.equals(job.failedPreview)
                                        || (job.sparsePreview != null
                                                && candidate.boundEpisodeId.equals(
                                                        job.sparsePreview.boundEpisodeId)))
                                    continue;
                                if (pass == 1) extraAttempts++;
                                try {
                                    DanmuProvider.EpisodeSession session =
                                            p.openSession(candidate.boundEpisodeId, job.token);
                                    int count =
                                            job.count(
                                                    p.fetchWindow(session, window, job.token),
                                                    filter);
                                    if (count > bestCount) {
                                        bestCount = count;
                                        job.count = count;
                                        chosen = candidate;
                                    }
                                    if (count >= DENSE_WINDOW) break;
                                } catch (IOException unavailable) {
                                    job.token.throwIfCancelled();
                                    job.failure(unavailable);
                                }
                            }
                        }
                        if (chosen != null) trace("phase=ready count=" + job.count);
                    } catch (IOException | RuntimeException ignored) {
                        if (!movie
                                && job.catalogToken.isCancelled()
                                && !job.token.isCancelled()
                                && job.finished) {
                            String wanted = MobileDanmuMatch.withIssue(title, label, year, hints);
                            job.directory =
                                    new Directory(
                                            new DanmuProvider.MatchQuery(title, wanted, 0, 0, 0L),
                                            null);
                        }
                        job.sourceFailed = true;
                        if (!job.token.isCancelled()) trace("phase=match-failed");
                    } finally {
                        job.catalogComplete = true;
                        if (job.waiting != null)
                            a.ui.post(
                                    () -> {
                                        Runnable pending = job.waiting;
                                        job.waiting = null;
                                        if (pending != null) pending.run();
                                    });
                    }
                    finish(job, site, video, ep, chosen);
                });
        return job.token;
    }

    interface Playing {
        boolean current(int window);
    }

    interface Switched {
        void accept(Candidate candidate);
    }

    // Install only from a successful automatic bind. A saved correction, direct
    // comment file and custom provider never own a verified automatic match.
    void watch(
            DanmuSegmentCache cache,
            Candidate selected,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            Playing playing,
            Switched switched) {
        Job job = current;
        MobileDanmuProvider p = catalog;
        if (job == null
                || p == null
                || selected == null
                || job.result != selected
                || bound(site, video, ep)) return;
        cache.watchCurrentWindow(
                window -> {
                    if (window.count >= DENSE_WINDOW) {
                        cache.finishComparison(window, null, null, null);
                        a.ui.post(
                                () -> {
                                    if (active(job, site, video, ep, playing, window))
                                        job.confirm(window);
                                });
                        return;
                    }
                    a.ui.post(
                            () -> {
                                if (window.token.isCancelled()) return;
                                Runnable check =
                                        () ->
                                                reconsider(
                                                        job,
                                                        p,
                                                        cache,
                                                        window,
                                                        () ->
                                                                active(
                                                                        job, site, video, ep,
                                                                        playing, window),
                                                        switched);
                                // A dense preview can already be displaying the next window
                                // while the first search is still collecting other platforms.
                                job.waiting = check;
                                if (job.catalogComplete) {
                                    job.waiting = null;
                                    check.run();
                                }
                            });
                });
    }

    private interface Active {
        boolean check();
    }

    private void reconsider(
            Job job,
            MobileDanmuProvider p,
            DanmuSegmentCache cache,
            WindowSample window,
            Active active,
            Switched switched) {
        if (window.token.isCancelled()) return;
        if (!active.check()) {
            cache.finishComparison(window, null, null, null);
            return;
        }
        // Even when the catalogue failed or the match lacks a verified year,
        // the mounted track's own window can establish priority against late URLs.
        if (job.directory == null || !p.verified(job.result)) {
            cache.finishComparison(window, null, null, null);
            job.confirm(window);
            return;
        }
        Candidate original = job.result;
        EpisodeSession currentSession = cache.getCurrentSession();
        Runnable cancel = window.token::cancel;
        job.token.onCancel(cancel);
        a.worker.execute(
                () -> {
                    Replacement next = compare(p, job, original, currentSession, window);
                    job.token.removeCancelHook(cancel);
                    a.ui.post(
                            () -> {
                                if (original != job.result || !active.check()) {
                                    cache.finishComparison(window, null, null, null);
                                    return;
                                }
                                // Until comparison finishes, keep the last confirmed priority. A
                                // prefetched, cancelled or failed current slice cannot demote it.
                                if (next == null
                                        || !p.aligned(
                                                original,
                                                cache.getCurrentSession(),
                                                next.session)) {
                                    cache.finishComparison(window, null, null, null);
                                    job.confirm(window);
                                    return;
                                }
                                if (cache.finishComparison(
                                        window, next.session, next.rows, next.filtered)) {
                                    job.result = next.item;
                                    job.window = window.index;
                                    job.count = next.count;
                                    switched.accept(next.item);
                                }
                            });
                });
    }

    private boolean active(
            Job job,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            Playing playing,
            WindowSample window) {
        if (current != job
                || job.token.isCancelled()
                || window.token.isCancelled()
                || job.epoch != CloudTvSession.get(a).generation()
                || !playing.current(window.index)
                || !available(site, video, ep)
                || !job.identifies(site, video, ep)
                || bound(site, video, ep)) return false;
        DanmuSettingsPanel.DanmuConfig cfg =
                PlaybackControls.withSubscriptionDanmuServers(
                        a, site, DanmuSettingsPanel.loadConfig(a, false));
        return visible(cfg) && cfg.serverUrls.isEmpty();
    }

    private static final class Replacement {
        final Candidate item;
        final EpisodeSession session;
        final List<DanmuItem> rows, filtered;
        final int count;

        Replacement(
                Candidate item,
                EpisodeSession session,
                List<DanmuItem> rows,
                List<DanmuItem> filtered,
                int count) {
            this.item = item;
            this.session = session;
            this.rows = rows;
            this.filtered = filtered;
            this.count = count;
        }
    }

    private static Replacement compare(
            MobileDanmuProvider p,
            Job job,
            Candidate original,
            EpisodeSession currentSession,
            WindowSample w) {
        Directory directory = job.directory;
        int attempts = 0;
        try {
            if (w.token.isCancelled() || !job.firstCheck(w.index, w.types, w.filter)) return null;
            List<Candidate> known = directory.known(p, job.year, w.token);
            if (!p.confirmed(original, known) && !p.confirmed(original, directory.extra))
                return null;
            for (int pass = 0; pass < 2; pass++) {
                w.token.throwIfCancelled();
                List<Candidate> batch = pass == 0 ? known : directory.more(p, job.year, w.token);
                for (Candidate item : p.cachedFirst(batch, w.index, DENSE_WINDOW)) {
                    if (!p.comparable(original, item) || directory.delayed(item)) continue;
                    w.token.throwIfCancelled();
                    try {
                        EpisodeSession session = p.openVerified(item, w.token);
                        List<DanmuItem> rows = p.fetchWindow(session, w.index, w.token);
                        List<DanmuItem> filtered = DanmuSegmentCache.filterItems(rows, w.filter);
                        int count = w.count(filtered);
                        if (shouldReplace(w.count, count)
                                && p.aligned(original, currentSession, session))
                            return new Replacement(item, session, rows, filtered, count);
                    } catch (IOException unavailable) {
                        w.token.throwIfCancelled();
                        directory.delay(item, unavailable);
                    }
                    if (++attempts >= 3) return null;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // A failed comparison leaves the original source and its retry policy intact.
        }
        return null;
    }

    private void finish(Job job, Cms.Site site, Cms.Video video, Cms.Episode ep, Candidate result) {
        synchronized (job) {
            if (job.token.isCancelled() || job.settled) return;
            job.settled = true;
        }
        a.ui.post(
                () -> {
                    if (current != job || job.finished || job.token.isCancelled()) return;
                    // A catalog timeout must not discard an exact preview already loaded.
                    job.result = result != null ? result : job.sparsePreview;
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
                || CloudTvSession.get(a).generation() != job.epoch
                || !available(site, video, ep)
                || !job.identifies(site, video, ep)) return;
        DanmuSettingsPanel.DanmuConfig cfg =
                PlaybackControls.withSubscriptionDanmuServers(
                        a, site, DanmuSettingsPanel.loadConfig(a, false));
        if (visible(cfg) && (cfg.serverUrls.isEmpty() || bound(site, video, ep)))
            callback.complete(catalog, job.result, job.result == null && job.sourceFailed);
    }
}
