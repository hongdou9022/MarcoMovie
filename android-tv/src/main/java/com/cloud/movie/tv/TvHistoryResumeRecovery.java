package com.cloud.movie.tv;

import java.util.HashSet;
import java.util.Set;

/** One bounded startup recovery. The original bookmark is never a failed candidate's progress. */
final class TvHistoryResumeRecovery {
    final WatchHistory.Entry original;
    final TvSearchContext context;
    static final long TOTAL_MS = 30_000L, DETAIL_MS = 4_000L;
    static final int MAX_DETAILS = 12, MAX_STARTS = 12;
    private final Set<String> attempted = new HashSet<>();
    private final long deadline;
    private final Set<String> checked = new HashSet<>();
    // Search results survive failed decoder starts only within this account/catalog round.
    final Set<String> searched = new HashSet<>();
    final java.util.List<CatalogScreen.AltHistoryHit> pending = new java.util.ArrayList<>();
    CatalogScreen.AltHistoryHit review;
    boolean observing;
    private int details;

    boolean alreadyStarted(String source, String id) {
        return attempted.contains(source + "\n" + id);
    }

    boolean atStartLimit() {
        return attempted.size() >= MAX_STARTS;
    }

    boolean acceptsDuration(long duration) {
        return (duration <= 0 || original.resume() < duration)
                && TvHandoffClock.comparable(original.duration, duration, !observing);
    }

    void disarm() {
        line = null;
        episode = null;
        timeout = null;
    }

    String outcome(long now, boolean limited) {
        if (remaining(now) == 0) return "已达到 30 秒查找时限";
        if (limited && atStartLimit()) return "已达到 " + MAX_STARTS + " 次起播上限";
        if (limited) return "已达到 " + MAX_DETAILS + " 次详情请求上限";
        return "未找到可直接续播的备用源";
    }

    private Cms.Line line;
    private Cms.Episode episode;
    final long account;
    Runnable timeout;
    private String site = "", video = "";

    TvHistoryResumeRecovery(
            WatchHistory.Entry bookmark, TvSearchContext context, long account, long now) {
        this.account = account;
        original = WatchHistory.cloneEntry(bookmark);
        this.context = context;
        deadline = now + TOTAL_MS;
    }

    static Cms.Video workFor(WatchHistory.Entry bookmark) {
        Cms.Video work = new Cms.Video();
        work.title = TvTitleNormalizer.normalizeTitleForBackdrop(bookmark.title);
        if (work.title.isEmpty()) work.title = bookmark.title;
        work.year = bookmark.mediaYear;
        work.doubanId = bookmark.doubanId;
        String key = bookmark.tmdbKey == null ? "" : bookmark.tmdbKey;
        if (key.startsWith("tv:")) work.tmdbSeriesId = key.substring(3);
        if (key.startsWith("movie:")) work.tmdbMovieId = key.substring(6);
        return work;
    }

    static boolean sameWork(Cms.Video work, Cms.Video candidate) {
        if (work == null || candidate == null) return false;
        // The general TV search filter compares series IDs. History also carries typed movie IDs.
        if (work.tmdbMovieId != null && !work.tmdbMovieId.isEmpty()) {
            if (candidate.tmdbSeriesId != null && !candidate.tmdbSeriesId.isEmpty()) return false;
            if (candidate.tmdbMovieId != null
                    && !candidate.tmdbMovieId.isEmpty()
                    && !work.tmdbMovieId.equals(candidate.tmdbMovieId)) return false;
        }
        if (work.tmdbSeriesId != null
                && !work.tmdbSeriesId.isEmpty()
                && candidate.tmdbMovieId != null
                && !candidate.tmdbMovieId.isEmpty()) return false;
        return TvDetailHost.sameEdition(work, candidate);
    }

    long remaining(long now) {
        return Math.max(0, deadline - now);
    }

    boolean takeDetail(long now) {
        if (remaining(now) == 0 || details >= MAX_DETAILS) return false;
        details++;
        return true;
    }

    boolean visit(String source, String id) {
        return checked.add(source + "\n" + id);
    }

    boolean arm(String source, String id, Cms.Line line, Cms.Episode episode, long now) {
        if (remaining(now) == 0 || atStartLimit() || !attempted.add(source + "\n" + id))
            return false;
        site = source;
        video = id;
        this.line = line;
        this.episode = episode;
        return true;
    }

    boolean matches(String source, String id, Cms.Line activeLine, Cms.Episode activeEpisode) {
        return line != null
                && line == activeLine
                && episode == activeEpisode
                && site.equals(source)
                && video.equals(id);
    }

    boolean follow(Cms.Site source, Cms.Video work, Cms.Line nextLine, Cms.Episode next) {
        if (source == null
                || work == null
                || line == null
                || !site.equals(source.key)
                || !video.equals(work.id)) return false;
        if (!matches(source.key, work.id, nextLine, next)) {
            if (nextLine == null
                    || nextLine == line
                    || !work.lines.contains(nextLine)
                    || PlaybackLineSelection.matchBackup(work, line, episode, nextLine) != next)
                return false;
            Cms.Video scoped = new Cms.Video();
            scoped.title = work.title;
            scoped.id = work.id;
            scoped.lines.add(nextLine);
            HistoryResumeMatcher.EpisodeMatch same =
                    HistoryResumeMatcher.matchAlternativeEpisode(scoped, original);
            if (same == null || same.episode != next) return false;
            line = nextLine;
            episode = next;
        }
        tag(episode, original);
        return true;
    }

    private static void tag(Cms.Episode episode, WatchHistory.Entry bookmark) {
        try {
            if (episode.media == null) episode.media = new org.json.JSONObject();
            episode.media.put("_al14TransferAnchorMs", bookmark.resume());
            episode.media.put("_al14OriginDurationMs", bookmark.duration);
        } catch (org.json.JSONException ignored) {
        }
    }

    static int position(
            Cms.Episode episode, WatchHistory.Entry bookmark, boolean observing, boolean modern) {
        tag(episode, bookmark);
        int position = bookmark.resume();
        return modern ? TvHandoffClock.start(position, -1, true, observing, -1) : position;
    }

    boolean current(MainActivity a) {
        return a.historyResumeRecovery == this
                && !a.isFinishing()
                && !a.isDestroyed()
                && account == CloudTvTvStation.of(a).generation()
                && context.matches(a.config, a.privateMode, a.engineEpoch);
    }
}
