package com.cloud.movie;

import android.os.SystemClock;
import java.net.URI;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/** One network detail read for a rejected direct stream. The selected episode stays the owner. */
final class MobileCmsRenewal {
    interface Owner {
        boolean current();
    }

    private static boolean direct(String url) {
        return Cms.isHttp(url) && Cms.isDirectStreamUrl(url);
    }

    private static Cms.Line uniqueLine(Cms.Video video, String rawName) {
        Cms.Line found = null;
        for (Cms.Line line : video.lines) {
            if (line == null || !rawName.equals(line.rawName())) continue;
            if (found != null) return null;
            found = line;
        }
        return found;
    }

    private static boolean uniqueSelection(Cms.Video video, Cms.Line line, Cms.Episode episode) {
        return uniqueLine(video, line.rawName()) == line
                && HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(video, line, episode, line)
                        == episode;
    }

    // An unchanged episode ID can point at another file after the catalog rotates.
    private static boolean compatibleIds(Cms.Episode original, Cms.Episode replacement) {
        String[] keys = {"episode_id", "episodeId", "file_id", "fileId", "fid", "share_file_id"};
        java.util.Map<String, String> ids = new java.util.HashMap<>();
        String primary = null;
        for (Cms.Episode episode : new Cms.Episode[] {original, replacement}) {
            if (episode.media == null) continue;
            String first = null;
            for (String key : keys) {
                String value = episode.media.optString(key, "").trim();
                if (value.isEmpty()) continue;
                String kind = key.replace("_", "").toLowerCase(java.util.Locale.ROOT);
                if (first == null) first = kind;
                String known = ids.put(kind, value);
                if (known != null && !known.equals(value)) return false;
            }
            if (primary != null && first != null && !primary.equals(first)) return false;
            primary = first;
        }
        return true;
    }

    static Cms.Episode renewed(
            Cms.Video original,
            Cms.Line line,
            Cms.Episode failed,
            Cms.Video detail,
            WatchHistory.Entry bookmark) {
        if (detail == null
                || !original.id.equals(detail.id)
                || !uniqueSelection(original, line, failed)) return null;
        WatchHistory.Entry work = new WatchHistory.Entry();
        work.title = original.title;
        work.mediaYear = original.year;
        work.doubanId = original.doubanId;
        if (original.tmdbSeriesId != null && !original.tmdbSeriesId.isEmpty())
            work.tmdbKey = "tv:" + original.tmdbSeriesId;
        else if (original.tmdbMovieId != null && !original.tmdbMovieId.isEmpty())
            work.tmdbKey = "movie:" + original.tmdbMovieId;
        if (!MobileHistoryRecovery.sameWork(work, detail)
                || bookmark != null && !MobileHistoryRecovery.sameWork(bookmark, detail))
            return null;
        Cms.Line target = uniqueLine(detail, line.rawName());
        Cms.Episode next =
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(
                        original, line, failed, target);
        if (next == null || next.url == null) return null;
        if (!compatibleIds(failed, next)) return null;
        next.url = MediaOptions.stripInlineHeaders(next.url, next.headers);
        if (!direct(next.url)) return null;
        try {
            URI previous = URI.create(failed.url.trim().split("#", 2)[0]).normalize();
            URI replacement = URI.create(next.url.split("#", 2)[0]).normalize();
            if (replacement.getHost() == null || previous.equals(replacement)) return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return next;
    }

    static boolean start(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode failed,
            int code,
            int status,
            boolean prepared,
            Owner owner,
            Runnable fallback) {
        Cms.Line line = a.activeLine;
        WatchHistory.Entry bookmark = a.historyFallbackBookmark;
        // Only the raw direct episode can start renewal. A renewed stream is a distinct
        // resolved object, so a second rejection resumes the ordinary failure path.
        if (status != 403
                || !PlaybackFailure.rejectedAtStart(code, status, prepared)
                || site == null
                || site.key == null
                || !site.key.startsWith("ct@")
                || !site.supported()
                || site.isNetdiskSite()
                || video == null
                || video.id == null
                || Cms.Site.isGenericPlaceholderVodId(video.id)
                || a.historyRecovery != null
                || a.historyFallbackInFlight
                || failed == null
                || failed != a.activeEpisode
                || !direct(failed.url)
                || line == null
                || line.rawName().trim().isEmpty()
                || !line.episodes.contains(failed)
                || !owner.current()
                || !uniqueSelection(video, line, failed)) return false;
        if (bookmark != null
                && (!CloudTvManagedSites.matchesStored(site, bookmark.site)
                        || !video.id.equals(bookmark.id)
                        || !HistoryResumeMatcher.matchesBookmarkSelection(
                                line, failed, line.episodes.indexOf(failed), bookmark)))
            return false;

        int page = a.generation, serial = a.playbackResolveSerial;
        long account = CloudTvSession.get(a).generation();
        TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        long deadline = SystemClock.elapsedRealtime() + MobileHistoryRecovery.DETAIL_MS;
        class Refresh implements Runnable {
            Future<?> request;
            boolean finished;

            @Override
            public void run() {
                if (finished) return;
                if (request != null) request.cancel(true);
                finish(null, null);
            }

            void read() {
                try {
                    // Bypass disk, prefetch and in-flight reads which may all hold the rejected
                    // URL.
                    String raw = SourceController.engine(a, site, context).detail(video.id);
                    Cms.Listing listing = Cms.listing(raw);
                    Cms.Video detail = listing.videos.size() == 1 ? listing.videos.get(0) : null;
                    a.ui.post(() -> finish(detail, raw));
                } catch (Exception unavailable) {
                    a.ui.post(() -> finish(null, null));
                }
            }

            void finish(Cms.Video detail, String raw) {
                if (finished) return;
                finished = true;
                a.ui.removeCallbacks(this);
                if (request != null) {
                    if (a.playbackResolveRequest != request) return;
                    a.playbackResolveRequest = null;
                }
                if (a.isFinishing()
                        || a.isDestroyed()
                        || a.generation != page
                        || a.playbackResolveSerial != serial
                        || !owner.current()
                        || a.activeLine != line
                        || a.activeEpisode != failed
                        || a.historyFallbackBookmark != bookmark
                        || a.historyFallbackInFlight
                        || a.historyRecovery != null
                        || account != CloudTvSession.get(a).generation()
                        || !context.matches(a.config, a.privateMode, a.engineEpoch)) return;
                Cms.Episode next =
                        SystemClock.elapsedRealtime() < deadline
                                ? renewed(video, line, failed, detail, bookmark)
                                : null;
                if (next == null) {
                    fallback.run();
                    return;
                }
                String key = a.engineEpoch + ":" + site.key.length() + ":" + site.key + video.id;
                a.detailCache.put(key, raw);
                MediaOptions.carryLineState(failed, next);
                PlaybackController.openPlayer(a, site, video, next);
            }
        }
        Refresh refresh = new Refresh();
        a.ui.postDelayed(refresh, MobileHistoryRecovery.DETAIL_MS);
        try {
            a.playbackResolveRequest =
                    refresh.request = RequestScope.submit(a.details, refresh::read);
        } catch (RejectedExecutionException unavailable) {
            refresh.finish(null, null);
        }
        return true;
    }
}
