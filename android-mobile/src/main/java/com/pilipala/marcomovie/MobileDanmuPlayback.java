package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import com.pilipala.marcomovie.DanmuProvider.Candidate;
import com.pilipala.marcomovie.DanmuProvider.CancellationToken;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** The UI thread owns the active request. Video resolution never waits for its result. */
final class MobileDanmuPlayback {
    interface Ready {
        void complete(MobileDanmuProvider provider, Candidate candidate, boolean sourceFailed);
    }

    private static final class Job {
        final String key;
        final long epoch;
        final CancellationToken token = new CancellationToken();
        Ready ready;
        Candidate result;
        volatile boolean finished;
        // Worker-only handoff between the first exact group and the full catalog.
        boolean triedPreview, settled;
        String failedPreview;
        boolean sourceFailed;

        void failure(IOException error) {
            sourceFailed = true;
            if (!token.isCancelled()) trace(error instanceof MobileDanmuHttp.Unavailable
                    ? "phase=source-paused" : "phase=source-failed");
        }

        Job(String key, long epoch) {
            this.key = key;
            this.epoch = epoch;
        }
    }

    private final MainActivity a;
    private long generation = -1;
    private MobileDanmuProvider catalog;
    private Job current;

    MobileDanmuPlayback(MainActivity a) { this.a = a; }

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
        return !a.privateMode && !a.switchingPrivacy && !a.isFinishing() && !a.isDestroyed()
                && video != null && ep != null && !a.isTvDevice() && !a.isLive() && !a.isCast()
                && CloudTvManagedSites.managed(a, site);
    }

    MobileDanmuProvider provider() {
        long epoch = CloudTvSession.get(a).generation();
        if (catalog != null && generation == epoch) return catalog;
        reset();
        generation = epoch;
        Context app = a.getApplicationContext();
        catalog = new MobileDanmuProvider(new MobileDanmuProvider.Engine() {
            @Override public JSONObject call(String method, JSONObject args, long timeout,
                    CancellationToken token) throws IOException {
                return MobileDanmuRuntime.call(app, method, args, timeout, token);
            }

            @Override public JSONObject search(JSONObject args, long timeout, CancellationToken token,
                    MobileDanmuProvider.Progress progress) throws IOException {
                return MobileDanmuRuntime.call(app, "search", args, timeout, token,
                        progress == null ? null : progress::group);
            }

            @Override public boolean supportsWindow(String url) {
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
                    identity += "\n" + line.lineId() + "\n" + LibraryWire.label(String.valueOf(ep.url));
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
        else if (item.boundEpisodeId.startsWith("builtin:") && MobileDanmuProvider.searchable(keyword))
            bindings().edit().putString(key, item.boundEpisodeId + "\n" + keyword).apply();
    }

    void cancel(Cms.Site site, Cms.Video video, Cms.Episode ep) {
        if (current != null && site != null && video != null && ep != null
                && current.key.equals(key(site, video, ep))) stop();
    }

    void warm(Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep, int position) {
        stop();
        if (!available(site, video, ep)) return;
        DanmuSettingsPanel.DanmuConfig cfg = PlaybackControls.withSubscriptionDanmuServers(
                a, site, DanmuSettingsPanel.loadConfig(a, false));
        if (!cfg.enabled) return;
        if (!bound(site, video, ep) && (!cfg.serverUrls.isEmpty()
                || !PlaybackControls.collectResolvedDanmakuUrls(a, site, video, ep, ep).isEmpty())) return;
        attach(site, video, line, ep, position, null);
    }

    CancellationToken attach(Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode ep,
            int position, Ready callback) {
        if (!available(site, video, ep)) return null;
        MobileDanmuProvider p = provider();
        String key = key(site, video, ep);
        if (current != null && current.key.equals(key) && !current.token.isCancelled()) {
            current.ready = callback;
            if (current.finished) deliver(current, site, video, ep);
            return current == null ? null : current.token;
        }
        stop();
        String saved = bindings().getString(key, "");
        if (saved.isEmpty() && !MobileDanmuProvider.searchable(video.title)) return null;
        Job job = new Job(key, generation);
        job.ready = callback;
        current = job;
        DanmuProvider.MatchQuery query = new DanmuProvider.MatchQuery(video.title, ep.name, 0, 0, 0L);
        int year = video.year != null && video.year.matches("[12][0-9]{3}") ? Integer.parseInt(video.year) : 0;
        boolean movie = (video.tmdbMovieId != null && !video.tmdbMovieId.isEmpty())
                || (line != null && line.episodes.size() == 1 && video.genre != null
                        && video.genre.contains("电影"));
        int window = Math.max(0, position) / 30000;
        trace("phase=start");
        a.worker.execute(() -> {
            Candidate chosen = null;
            try {
                int split = saved.indexOf('\n');
                List<Candidate> candidates = split > 0
                        ? Collections.singletonList(p.saved(saved.substring(split + 1),
                                saved.substring(0, split), job.token))
                        : p.match(query, year, movie, job.token, snapshot -> {
                            if (job.token.isCancelled() || job.finished) return;
                            trace("phase=group");
                            a.worker.execute(() -> {
                                if (job.token.isCancelled() || job.finished) return;
                                try {
                                    Candidate fast = p.early(query, year, movie, job.token, snapshot);
                                    if (fast == null) return;
                                    synchronized (job) {
                                        if (job.triedPreview || job.settled || job.token.isCancelled()) return;
                                        job.triedPreview = true;
                                        int size;
                                        try {
                                            DanmuProvider.EpisodeSession session =
                                                    p.openSession(fast.boundEpisodeId, job.token);
                                            size = p.fetchWindow(session, window, job.token).size();
                                        } catch (IOException failed) {
                                            job.failedPreview = fast.boundEpisodeId;
                                            job.failure(failed);
                                            return;
                                        }
                                        if (size == 0) return;
                                        trace("phase=fast-ready count=" + size);
                                        finish(job, site, video, ep, fast);
                                    }
                                } catch (IOException | RuntimeException ignored) {
                                    // Slow, failed and empty windows keep the full-source fallback.
                                }
                            });
                        });
                trace("phase=matched count=" + candidates.size());
                synchronized (job) {
                    if (job.settled || job.token.isCancelled()) return;
                    job.triedPreview = true;
                }
                Candidate sparse = null;
                for (Candidate candidate : candidates) {
                    if (candidate == null) break;
                    job.token.throwIfCancelled();
                    if (candidate.boundEpisodeId.equals(job.failedPreview)) continue;
                    try {
                        DanmuProvider.EpisodeSession session = p.openSession(candidate.boundEpisodeId, job.token);
                        int count = p.fetchWindow(session, window, job.token).size();
                        if (count == 0 && candidates.size() > 1) {
                            if (sparse == null) sparse = candidate;
                            continue;
                        }
                        trace("phase=ready segmented=" + session.segmented + " count=" + count);
                        chosen = candidate;
                        break;
                    } catch (IOException unavailable) {
                        job.token.throwIfCancelled();
                        job.failure(unavailable);
                    }
                }
                if (chosen == null) chosen = sparse;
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
        a.ui.post(() -> {
            if (current != job || job.finished || job.token.isCancelled()) return;
            job.result = result;
            job.finished = true;
            deliver(job, site, video, ep);
        });
    }

    private void deliver(Job job, Cms.Site site, Cms.Video video, Cms.Episode ep) {
        Ready callback = job.ready;
        job.ready = null;
        if (callback == null || current != job || job.token.isCancelled()
                || CloudTvSession.get(a).generation() != job.epoch || !available(site, video, ep)) return;
        DanmuSettingsPanel.DanmuConfig cfg = PlaybackControls.withSubscriptionDanmuServers(
                a, site, DanmuSettingsPanel.loadConfig(a, false));
        if (cfg.enabled && (cfg.serverUrls.isEmpty() || bound(site, video, ep)))
            callback.complete(catalog, job.result, job.result == null && job.sourceFailed);
    }
}
