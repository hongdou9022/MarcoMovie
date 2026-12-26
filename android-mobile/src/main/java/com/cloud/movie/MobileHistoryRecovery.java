package com.cloud.movie;

import java.util.LinkedHashSet;
import java.util.Set;

/** One history-start attempt. Decoder failures never replace the original checkpoint. */
final class MobileHistoryRecovery {
    static final long TOTAL_MS = 30000L;
    static final long DETAIL_MS = 4000L;
    static final int MAX_DETAILS = 12;
    final WatchHistory.Entry bookmark;
    private final Set<String> checked = new LinkedHashSet<>();
    private int starts;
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

    MobileHistoryRecovery(WatchHistory.Entry entry, Object config, boolean privateMode,
            long engineEpoch, long account, int page, long now) {
        bookmark = WatchHistory.cloneEntry(entry);
        this.config = config;
        this.privateMode = privateMode;
        this.engineEpoch = engineEpoch;
        this.account = account;
        this.page = page;
        started = now;
    }

    long remaining(long now) { return Math.max(0L, TOTAL_MS - Math.max(0L, now - started)); }

    boolean takeDetail(long now) {
        if (remaining(now) == 0 || remoteDetails >= MAX_DETAILS) return false;
        remoteDetails++;
        return true;
    }

    boolean current(Object config, boolean privateMode, long engineEpoch, long account, int page) {
        return this.config == config && this.privateMode == privateMode
                && this.engineEpoch == engineEpoch && this.account == account && this.page == page;
    }

    static boolean sameWork(WatchHistory.Entry old, Cms.Video candidate) {
        if (candidate == null || old == null) return false;
        if (old.mediaYear != null && old.mediaYear.matches("(19|20)[0-9]{2}") && candidate.year != null
                && candidate.year.matches("(19|20)[0-9]{2}") && !old.mediaYear.equals(candidate.year)) return false;
        if (old.doubanId != null && !old.doubanId.isEmpty() && candidate.doubanId != null
                && !candidate.doubanId.isEmpty() && !old.doubanId.equals(candidate.doubanId)) return false;
        String typed = old.tmdbKey == null ? "" : old.tmdbKey;
        String series = candidate.tmdbSeriesId == null ? "" : candidate.tmdbSeriesId;
        String movie = candidate.tmdbMovieId == null ? "" : candidate.tmdbMovieId;
        if (typed.startsWith("tv:") && (!movie.isEmpty() || !series.isEmpty() && !typed.equals("tv:" + series))) return false;
        if (typed.startsWith("movie:") && (!series.isEmpty() || !movie.isEmpty() && !typed.equals("movie:" + movie))) return false;
        String title = HistoryResumeMatcher.normalizeTitle(HistoryResumeMatcher.cleanSearchTitle(old.title));
        return !title.isEmpty() && title.equals(HistoryResumeMatcher.normalizeTitle(
                HistoryResumeMatcher.cleanSearchTitle(candidate.title)));
    }

    boolean visit(String site, String id) {
        return checked.add(site + "\n" + id);
    }

    boolean arm(String site, Cms.Video video, Cms.Line line, Cms.Episode episode, int page,
            int resume, long now) {
        if (remaining(now) == 0 || starts >= 12) return false;
        starts++;
        targetVideo = video;
        position = resume;
        targetSite = site;
        targetLine = line;
        targetEpisode = episode;
        this.page = page;
        return true;
    }

    void enterPage(int page) { this.page = page; }

    boolean owns(String site, Cms.Video video) {
        return targetSite != null && targetSite.equals(site) && targetVideo == video;
    }

    MobileDetailScreen.PrimaryPlayAction action(String site, Cms.Video video) {
        if (!owns(site, video) || !video.lines.contains(targetLine)) return null;
        int index = targetLine.episodes.indexOf(targetEpisode);
        if (index < 0) return null;
        return new MobileDetailScreen.PrimaryPlayAction(false, targetEpisode.name, targetLine,
                targetEpisode, index, position);
    }

    // A decoder retry may replace the line object within the current video.
    boolean followLine(String site, Cms.Video video, Cms.Line line, Cms.Episode episode) {
        if (!owns(site, video)) return false;
        if (pending(site, line, episode)) return true;
        if (line == null || line == targetLine || !video.lines.contains(line)
                || PlaybackLineSelection.sibling(line, targetLine, targetEpisode) != episode) return false;
        HistoryResumeMatcher.EpisodeMatch match = HistoryResumeMatcher.matchEpisodeOnSpecificLine(
                video, line, bookmark, true);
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
        } catch (org.json.JSONException ignored) {}
    }

    boolean pending(String site, Cms.Line line, Cms.Episode episode) {
        return targetSite != null && targetSite.equals(site)
                && targetLine == line && targetEpisode == episode;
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
