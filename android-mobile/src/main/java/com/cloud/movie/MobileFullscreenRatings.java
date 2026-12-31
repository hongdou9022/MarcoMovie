package com.cloud.movie;

import org.json.JSONObject;

/** One full-screen VOD session. The player owns its lifetime, independent of the detail page. */
final class MobileFullscreenRatings {
    interface Intro {
        void matched(int tmdbId, boolean tv);
    }

    private final MainActivity a;
    private final Cms.Site site;
    private final Cms.Video video;
    private final Cms.Episode episode;
    private final int page;
    private final long owner;
    private final MobileRatingBadges.State scores = new MobileRatingBadges.State();
    private final Runnable redraw;
    private Intro intro;
    private boolean closed, requestedList;
    private String label = "";

    MobileFullscreenRatings(MainActivity activity, Cms.Site site, Cms.Video video, Cms.Episode ep,
            Intro intro, Runnable redraw) {
        a = activity;
        this.site = site;
        this.video = video;
        episode = ep;
        this.intro = intro;
        this.redraw = redraw;
        page = a.generation;
        owner = CloudTvSession.get(a).generation();
    }

    boolean active() {
        return !closed && !a.privateMode && !a.isFinishing() && !a.isDestroyed()
                && page == a.generation
                && owner == CloudTvSession.get(a).generation();
    }

    void close() {
        closed = true;
        intro = null;
        label = "";
    }

    private boolean current(int request) {
        return active() && request == scores.request && scores.profile == TmdbService.website(a);
    }

    void refresh() {
        if (!active() || video == null || site == null || episode == null
                || "live".equals(site.key) || "download".equals(site.key)
                || "qa_fixture".equals(site.key)
                || (video.poster != null && video.poster.startsWith("fixture://"))) return;
        MobileWebsiteMetadata profile = TmdbService.website(a);
        if (profile == scores.profile) return;
        scores.begin(profile);
        requestedList = false;
        final int request = scores.request;
        render();
        boolean wantList = wantsList(profile);
        boolean wantVote = profile.tmdb && !profile.tmdbKey.isEmpty();
        if (!wantVote && !wantList && (intro == null || profile.tmdbKey.isEmpty())) return;

        JSONObject binding = TmdbService.ratingBinding(
                video, null, false, MobileSeriesScrape.load(a, site, video));
        // An inline handoff carries the explicitly typed ID of this episode.
        if (binding == null && episode.media != null && episode.media.has("_isTv")
                && episode.media.optInt("_tmdbId") > 0) {
            Cms.Video handoff = new Cms.Video();
            String id = Integer.toString(episode.media.optInt("_tmdbId"));
            if (episode.media.optBoolean("_isTv")) handoff.tmdbSeriesId = id;
            else handoff.tmdbMovieId = id;
            binding = TmdbService.ratingBinding(handoff, null, false, null);
        }
        final JSONObject selected = binding;
        int known = TmdbService.boundTmdbId(selected);
        if (known > 0) matched(request, selected, known, !"movie".equals(selected.optString("kind")), 0);
        if (profile.tmdbKey.isEmpty() || (known > 0 && !wantVote)) {
            lookupList(request, selected);
            return;
        }

        // Share the exact work match with community intro lookup. No translation,
        // credits processing or season artwork is required for the player header.
        TmdbService.DetailCallback callback = new TmdbService.DetailCallback(
                (id, tv, vote) -> matched(request, selected, id, tv, vote),
                () -> lookupList(request, selected));
        if (selected != null) TmdbService.enrichDetailByBindingAsync(a, selected, video, callback);
        else TmdbService.enrichDetailAsync(a, video, callback);
    }

    private void matched(int request, JSONObject binding, int id, boolean tv, double vote) {
        if (!current(request)) return;
        scores.matched(id, tv, vote);
        if (intro != null && !scores.profile.tmdbKey.isEmpty()) {
            intro.matched(id, tv);
            intro = null;
        }
        render();
        lookupList(request, binding);
    }

    private static boolean wantsList(MobileWebsiteMetadata p) {
        return !p.listKey.isEmpty() && (p.list || p.rotten || p.tmdb);
    }

    private void lookupList(int request, JSONObject binding) {
        if (!current(request) || requestedList || !wantsList(scores.profile)) return;
        requestedList = true;
        TmdbService.SmartDetailQuery q = TmdbService.buildSmartDetailQuery(video);
        String title = q == null ? "" : q.title;
        String year = q == null ? "" : q.year;
        String type = q == null ? "" : q.preferredType;
        if (binding != null) {
            title = binding.optString("title", title);
            year = binding.optString("year", year);
            type = binding.optString("kind", type);
        }
        String kind = scores.lookupId > 0 ? (scores.lookupTv ? "show" : "movie")
                : "movie".equals(type) ? "movie" : "tv".equals(type) ? "show" : "any";
        TrackingRatingService.lookupMdblistAsync(a, title, "", year, scores.lookupId, kind, false,
                result -> {
                    if (result == null || !current(request)) return;
                    scores.accept(result);
                    render();
                });
    }

    private void render() {
        MobileWebsiteMetadata p = scores.profile;
        StringBuilder line = new StringBuilder();
        if (p.tmdb) append(line, MobileRatingBadges.formatTmdbScore(scores.tmdbScore));
        if (p.list) append(line, MobileRatingBadges.formatMdblistScore(scores.mdblistScore));
        if (p.rotten) append(line, MobileRatingBadges.formatRtScore(scores.rtPercent));
        if (!label.contentEquals(line)) {
            label = line.toString();
            redraw.run();
        }
    }

    private static void append(StringBuilder line, String value) {
        if (value.isEmpty()) return;
        if (line.length() > 0) line.append("  ·  ");
        line.append(value);
    }

    String visibleText(boolean controls, boolean locked, boolean mini, boolean pip) {
        return controls && !locked && !mini && !pip && !label.isEmpty() && current(scores.request)
                ? label : "";
    }

    static boolean fits(int width, float title, float rating, int gap) {
        return rating > 0 && width >= Math.ceil(title) + Math.ceil(rating) + gap;
    }
}
