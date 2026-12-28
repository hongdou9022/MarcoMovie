package com.cloud.movie;

import java.util.LinkedHashSet;
import java.util.Set;

/** One history-start attempt. Decoder failures never replace the original checkpoint. */
final class MobileHistoryRecovery {
    static final long TOTAL_MS = 30000L;
    static final long DETAIL_MS = 4000L;
    static final int MAX_DETAILS = 12, MAX_STARTS = 12;
    final WatchHistory.Entry bookmark;
    private final Set<String> checked = new LinkedHashSet<>();
    final Set<String> completedSites = new LinkedHashSet<>();
    final java.util.List<CatalogScreen.AltHistoryHit> pendingHits = new java.util.ArrayList<>();
    CatalogScreen.AltHistoryHit review;
    boolean observing;
    private final Set<String> attempted = new LinkedHashSet<>();
    private int position;
    private Cms.Video targetVideo;
    private final Object config;
    private final boolean privateMode;
    private final long engineEpoch, account;
    private int page;
    private final long started;
    private int remoteDetails;
    private String targetSite;
    private Cms.Line targetLine;
    private Cms.Episode targetEpisode;
    Runnable startupDeadline;

    MobileHistoryRecovery(
            WatchHistory.Entry entry,
            Object config,
            boolean privateMode,
            long engineEpoch,
            long account,
            int page,
            long now) {
        bookmark = WatchHistory.cloneEntry(entry);
        this.config = config;
        this.privateMode = privateMode;
        this.engineEpoch = engineEpoch;
        this.account = account;
        this.page = page;
        started = now;
    }

    long remaining(long now) {
        return Math.max(0L, TOTAL_MS - Math.max(0L, now - started));
    }

    boolean takeDetail(long now) {
        if (remaining(now) == 0 || remoteDetails >= MAX_DETAILS) return false;
        remoteDetails++;
        return true;
    }

    boolean current(Object config, boolean privateMode, long engineEpoch, long account, int page) {
        return this.config == config
                && this.privateMode == privateMode
                && this.engineEpoch == engineEpoch
                && this.account == account
                && this.page == page;
    }

    static boolean sameWork(WatchHistory.Entry old, Cms.Video candidate) {
        return matchesWork(old, candidate, false);
    }

    static boolean canFetchDetail(WatchHistory.Entry old, Cms.Video candidate) {
        return matchesWork(old, candidate, true);
    }

    private static boolean matchesWork(
            WatchHistory.Entry old, Cms.Video candidate, boolean listing) {
        if (candidate == null || old == null) return false;
        String year = WatchHistory.sanitizeMediaYear(old.mediaYear);
        String candidateYear = WatchHistory.sanitizeMediaYear(candidate.year);
        if (!year.isEmpty() && !candidateYear.isEmpty() && !year.equals(candidateYear))
            return false;
        if (old.doubanId != null
                && !old.doubanId.isEmpty()
                && candidate.doubanId != null
                && !candidate.doubanId.isEmpty()
                && !old.doubanId.equals(candidate.doubanId)) return false;
        String typed = old.tmdbKey == null ? "" : old.tmdbKey;
        String series = candidate.tmdbSeriesId == null ? "" : candidate.tmdbSeriesId;
        String movie = candidate.tmdbMovieId == null ? "" : candidate.tmdbMovieId;
        if (typed.startsWith("tv:")
                && (!movie.isEmpty() || !series.isEmpty() && !typed.equals("tv:" + series)))
            return false;
        if (typed.startsWith("movie:")
                && (!series.isEmpty() || !movie.isEmpty() && !typed.equals("movie:" + movie)))
            return false;
        String title =
                HistoryResumeMatcher.normalizeTitle(
                        HistoryResumeMatcher.cleanSearchTitle(old.title));
        String name = HistoryResumeMatcher.cleanSearchTitle(candidate.title);
        if (title.isEmpty()) return false;
        if (title.equals(HistoryResumeMatcher.normalizeTitle(name))) return true;
        // Only a listing may present the known release year as a parenthesized suffix.
        if (!listing || year.isEmpty()) return false;
        if (!name.endsWith("（" + year + "）") && !name.endsWith("(" + year + ")")) return false;
        return title.equals(
                HistoryResumeMatcher.normalizeTitle(
                        name.substring(0, name.length() - year.length() - 2)));
    }

    boolean visit(String site, String id) {
        return checked.add(site + "\n" + id);
    }

    boolean arm(
            String site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int page,
            int resume,
            long now) {
        if (remaining(now) == 0 || atStartLimit() || !attempted.add(site + "\n" + video.id))
            return false;
        targetVideo = video;
        position = resume;
        targetSite = site;
        targetLine = line;
        targetEpisode = episode;
        this.page = page;
        return true;
    }

    boolean alreadyStarted(String site, String id) {
        return attempted.contains(site + "\n" + id);
    }

    boolean atStartLimit() {
        return attempted.size() >= MAX_STARTS;
    }

    boolean acceptsDuration(long duration) {
        return (duration <= 0 || bookmark.resume() < duration)
                && MobileTransferClock.comparable(bookmark.duration, duration, !observing);
    }

    String outcome(long now, boolean limited) {
        if (remaining(now) == 0) return "自动查找已满 30 秒";
        if (limited)
            return atStartLimit()
                    ? "已尝试启动 " + MAX_STARTS + " 个候选"
                    : "已达到 " + MAX_DETAILS + " 次详情请求上限";
        return "未找到可直接续播的备用源";
    }

    void enterPage(int page) {
        this.page = page;
    }

    boolean owns(String site, Cms.Video video) {
        return targetSite != null && targetSite.equals(site) && targetVideo == video;
    }

    MobileDetailScreen.PrimaryPlayAction action(String site, Cms.Video video) {
        if (!owns(site, video) || !video.lines.contains(targetLine)) return null;
        int index = targetLine.episodes.indexOf(targetEpisode);
        if (index < 0) return null;
        return new MobileDetailScreen.PrimaryPlayAction(
                false, targetEpisode.name, targetLine, targetEpisode, index, position);
    }

    // A decoder retry may replace the line object within the current video.
    boolean followLine(String site, Cms.Video video, Cms.Line line, Cms.Episode episode) {
        if (!owns(site, video)) return false;
        if (pending(site, line, episode)) return true;
        if (line == null
                || line == targetLine
                || !video.lines.contains(line)
                || PlaybackLineSelection.sibling(line, targetLine, targetEpisode) != episode)
            return false;
        HistoryResumeMatcher.EpisodeMatch match =
                HistoryResumeMatcher.matchEpisodeOnSpecificLine(video, line, bookmark, true);
        if (match == null || match.episode != episode) return false;
        targetLine = line;
        targetEpisode = episode;
        return true;
    }

    void tag(Cms.Episode episode) {
        if (episode == null || episode != targetEpisode) return;
        try {
            if (episode.media == null) episode.media = new org.json.JSONObject();
            episode.media.put("_al14TransferAnchorMs", bookmark.resume());
            episode.media.put("_al14OriginDurationMs", bookmark.duration);
        } catch (org.json.JSONException ignored) {
        }
    }

    boolean pending(String site, Cms.Line line, Cms.Episode episode) {
        return targetSite != null
                && targetSite.equals(site)
                && targetLine == line
                && targetEpisode == episode;
    }

    boolean reject(String site, Cms.Line line, Cms.Episode episode) {
        if (!pending(site, line, episode)) return false;
        targetVideo = null;
        targetSite = null;
        targetLine = null;
        targetEpisode = null;
        return true;
    }
}
