package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.cloud.movie.tv.DanmuProvider.Candidate;
import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The UI thread owns the active request. Video resolution never waits for its result. */
final class TvDanmuPlayback {
    // Compare one effective 30 s window, never the size of the whole XML.
    static final int DENSE_WINDOW = 30;

    interface Ready {
        void complete(TvDanmuProvider provider, Candidate candidate, boolean sourceFailed);
    }

    private static final class Job {
        final String key;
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

        void failure(IOException error) {
            sourceFailed = true;
            if (!token.isCancelled())
                trace(
                        error instanceof TvDanmuHttp.Unavailable
                                ? "phase=source-paused"
                                : "phase=source-failed");
        }

        Job(String key, long epoch, DanmuOwnership.RequestContext owner) {
            this.owner = owner;
            this.key = key;
            this.epoch = epoch;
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

    boolean dense(DanmuOwnership.RequestContext owner, int window) {
        Job job = current;
        return job != null
                && job.finished
                && job.result != null
                && job.window == window
                && job.count >= DENSE_WINDOW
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
        if (!cfg.enabled) return;
        if (!bound(site, video, ep)
                && (!cfg.serverUrls.isEmpty()
                        || (site.danmakuUrl != null && !site.danmakuUrl.trim().isEmpty())
                        || (a.config.danmakuUrls != null && !a.config.danmakuUrls.isEmpty())
                        || (ep.media != null
                                && (!ep.media.optString("danmaku").isEmpty()
                                        || ep.media.optJSONArray("danmakuList") != null)))) return;
        attach(owner, site, video, line, ep, position, cfg.timeOffsetMs, null);
    }

    CancellationToken attach(
            DanmuOwnership.RequestContext owner,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            long position,
            long offset,
            Ready callback) {
        if (!DanmuOwnership.GLOBAL.isCurrentOwner(owner) || !available(site, video, ep))
            return null;
        TvDanmuProvider p = provider();
        String key = key(site, video, ep);
        int window =
                DanmuSegmentCache.computeFetchWindowIndex(
                        DanmuSegmentCache.computeEffectiveMs(position, offset));
        if (current != null
                && current.owner.matches(owner)
                && current.key.equals(key)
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
        String saved = bindings().getString(key, "");
        String raw = video.title == null ? "" : video.title.trim();
        SeriesScrapeStore.OverrideRecord edit = SeriesScrapeStore.load(a, site.key, video.id, raw);
        String title =
                edit != null && !edit.danmuTitleOverride.isEmpty() ? edit.danmuTitleOverride : raw;
        if (saved.isEmpty() && !TvDanmuProvider.searchable(title)) return null;
        String label = ep.name == null ? "" : ep.name;
        int idx = line == null ? -1 : line.episodes.indexOf(ep);
        if (edit != null
                && idx >= 0
                && (edit.episodeNumberOverrides.containsKey(idx) || edit.episodeOffset != 0)) {
            int corrected =
                    TvSeriesScraper.resolveDanmuEpisodeNumber(title, line.episodes, idx, edit);
            if (corrected > 0) label = "第" + corrected + "集";
        }
        Job job = new Job(key, generation, owner);
        job.ready = callback;
        current = job;
        int year =
                video.year != null && video.year.matches("[12][0-9]{3}")
                        ? Integer.parseInt(video.year)
                        : 0;
        boolean movie =
                (video.tmdbMovieId != null && !video.tmdbMovieId.isEmpty())
                        || (idx >= 0
                                && line.episodes.size() == 1
                                && ((video.genre != null && video.genre.contains("电影"))
                                        || TvSeriesScraper.isSingleMovieLine(
                                                title, line.episodes, idx)));
        DanmuProvider.MatchQuery query =
                new DanmuProvider.MatchQuery(title, label, 0, 0L, 0, movie, "", "");
        job.window = window;
        trace("phase=start");
        workers.execute(
                () -> {
                    Candidate chosen = null;
                    try {
                        int split = saved.indexOf('\n');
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
                                                                    p.fetchWindow(
                                                                                    session, window,
                                                                                    job.token)
                                                                            .size();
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
                        trace("phase=matched count=" + candidates.size());
                        synchronized (job) {
                            if (job.settled || job.token.isCancelled()) return;
                            job.triedPreview = true;
                        }
                        // At most three exact platform matches including the preview, as on
                        // low-memory TVs the search and window scripts may share one VM.
                        chosen = job.preview;
                        int bestCount = chosen == null ? -1 : job.count;
                        int attempts = chosen == null ? 0 : 1;
                        for (Candidate candidate :
                                p.cachedFirst(candidates, window, DENSE_WINDOW)) {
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
                                int count = p.fetchWindow(session, window, job.token).size();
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
                        if (chosen != null) trace("phase=ready count=" + job.count);
                    } catch (IOException | RuntimeException ignored) {
                        job.sourceFailed = true;
                        if (!job.token.isCancelled()) trace("phase=match-failed");
                    }
                    finish(job, site, video, ep, chosen);
                });
        return job.token;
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
                || !available(site, video, ep)) return;
        if (DanmuOwnership.GLOBAL.isCurrentOwner(job.owner))
            callback.complete(catalog, job.result, job.result == null && job.sourceFailed);
    }
}
