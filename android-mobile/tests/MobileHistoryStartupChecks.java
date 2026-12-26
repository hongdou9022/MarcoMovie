package com.cloud.movie;

import java.util.Arrays;
import java.util.List;

public final class MobileHistoryStartupChecks {
    private static int checks;
    private static void expect(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        checks++;
    }

    private static Cms.Video show(String id, String line, String... names) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = "嫁金钗";
        v.year = "2026";
        Cms.Line route = new Cms.Line();
        route.name = line;
        v.lines.add(route);
        for (String name : names) {
            Cms.Episode episode = new Cms.Episode();
            episode.name = name;
            episode.url = "media-" + name;
            route.episodes.add(episode);
        }
        return v;
    }

    public static void main(String[] args) {
        WatchHistory.Entry card = new WatchHistory.Entry();
        card.title = "嫁金钗";
        card.id = "show";
        card.mediaYear = "2026";
        card.site = "ct@sample@ct_original";
        card.episode = "第03集";
        card.line = "dyttm3u8";
        card.index = 2;
        card.position = 2733000;
        card.duration = 3255000;
        Cms.Video first = show("wrong", card.line, "第1集", "第2集", "第4集");
        Cms.Video next = show("ok", "other", "EP03", "EP04");
        List<Cms.Video> hits = CatalogScreen.historyCandidates(card, Arrays.asList(first, first, next));
        expect(hits.size() == 2 && hits.get(1) == next, "same title, second listing survives");
        expect(HistoryResumeMatcher.matchEpisode(first, card) == null, "no same-index E4");
        expect(HistoryResumeMatcher.matchEpisodeForFailover(first, card) == null, "no E4 failover");
        expect(MobileDetailScreen.resolveCrossSourcePlayAction(null, null, first, 0, card, false,
                null, -1, false, 0).requiresReselection, "no autoplay E1 when E3 is missing");
        Cms.Line route = next.lines.get(0);
        Cms.Episode third = route.episodes.get(0);
        Cms.Episode fourth = route.episodes.get(1);
        HistoryResumeMatcher.EpisodeMatch match = HistoryResumeMatcher.matchEpisodeForFailover(next, card);
        expect(match != null && match.episode == third, "EP03 is first on reordered line");
        expect(HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card) == 2733000, "45:33");
        expect(!HistoryResumeMatcher.matchesBookmarkSelection(route, fourth, 1, card), "manual E4");
        MobileDetailScreen.PrimaryPlayAction manual = MobileDetailScreen.resolveCrossSourcePlayAction(
                null, null, next, 0, card, true, route, 1, false, 0);
        expect(manual.episode == fourth && manual.resumePositionMs == 0, "explicit choice wins");
        for (String label : new String[]{"第03集 上", "预告第3集", "第3-4集", "第3.5集", "S02E03", "特别篇3"}) {
            expect(HistoryResumeMatcher.matchEpisodeForFailover(show("bad", "other", label), card) == null, label);
        }
        expect(HistoryResumeMatcher.matchEpisode(show("wrongSeason", card.line, "S02E03"), card) == null,
                "original line cannot invent season 2");
        expect(HistoryResumeMatcher.matchEpisodeForFailover(
                show("duplicate", "other", "第03集", "EP03"), card) == null, "duplicate exact + ordinal");
        Cms.Video repeated = show("duplicate", "other", "03", "EP03");
        expect(HistoryResumeMatcher.matchEpisodeForFailover(repeated, card) == null, "duplicate");
        repeated.lines.get(0).episodes.get(0).url = "待补链";
        expect(HistoryResumeMatcher.matchEpisodeForFailover(repeated, card) != null, "only one playable");
        expect(MobileHistoryRecovery.sameWork(card, next), "matching work");
        next.year = "2023";
        expect(!MobileHistoryRecovery.sameWork(card, next), "remake");
        next.year = card.mediaYear;
        next.title = "嫁金钗外传";
        expect(!MobileHistoryRecovery.sameWork(card, next), "related title");
        next.title = card.title;
        card.tmdbKey = "tv:123";
        next.tmdbSeriesId = "456";
        expect(!MobileHistoryRecovery.sameWork(card, next), "conflicting ID");
        next.tmdbSeriesId = "123";
        card.cloudEpisode = "ep-3";
        match = HistoryResumeMatcher.matchEpisodeForFailover(next, card);
        expect(HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card) == 2733000, "cloud E3");
        card.cloudEpisode = "local-opaque";
        expect(HistoryResumeMatcher.matchEpisodeForFailover(next, card) == null, "opaque original");
        card.episode = card.cloudEpisode = "s02-e003";
        Cms.Video twoSeasons = show("seasons", "路线", "S01E03", "S02E03");
        match = HistoryResumeMatcher.matchEpisodeForFailover(twoSeasons, card);
        expect(match != null && match.episode.name.equals("S02E03")
                && HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card) == 2733000, "season 2");
        card.title = "嫁金钗 第1季";
        expect(HistoryResumeMatcher.matchEpisodeForFailover(twoSeasons, card) == null, "season conflict");
        card.title = next.title;
        card.cloudEpisode = "";
        card.episode = "第03集";
        Cms.Line preferred = show("prior", card.line, "第1集", "第03集").lines.get(0);
        next.lines.add(preferred);
        expect(HistoryResumeMatcher.matchEpisode(next, card).line == preferred, "preferred original");
        Object cfg = new Object();
        MobileHistoryRecovery run = new MobileHistoryRecovery(card, cfg, false, 1, 8, 5, 0);
        for (int i = 1; i <= 23; i++) {
            expect(run.visit("src" + i, "id") && !run.visit("src" + i, "id"), "site " + i);
            if (i % 2 == 0) expect(run.takeDetail(i * 100), "detail " + i);
        }
        expect(run.takeDetail(2500) && !run.takeDetail(2501), "12 details total");
        expect(run.arm("spare", next, route, third, 5, 2730000, 2600), "arm");
        expect(run.action("spare", next).resumePositionMs == 2730000
                && run.action("spare", next).episode == third, "watch page selection");
        MediaOptions.carryLineState(null, third);
        run.tag(third);
        expect(MobileTransferClock.resumeFloor(2730000, third.media.optInt("_al14TransferAnchorMs")) == 2733000
                && third.media.optInt("_al14OriginDurationMs") == 3255000, "restore floor after metadata reset");
        run.enterPage(6);
        expect(!run.current(cfg, false, 1, 8, 5) && run.current(cfg, false, 1, 8, 6), "fullscreen generation");
        expect(!run.current(cfg, false, 1, 9, 6) && !run.current(cfg, false, 2, 8, 6)
                && !run.current(new Object(), false, 1, 8, 6), "account and source isolation");
        expect(!run.reject("spare", route, fourth), "manual E4 cannot reuse E3");
        expect(run.followLine("spare", next, preferred, preferred.episodes.get(1)), "automatic sibling E3");
        expect(run.reject("spare", preferred, preferred.episodes.get(1)), "failure");
        expect(!run.reject("spare", route, third), "late callback");
        card.position = 0;
        expect(run.bookmark.position == 2733000 && run.bookmark.duration == 3255000, "checkpoint");
        expect(run.remaining(29999) == 1 && !run.arm("later", next, route, third, 6, 0, 30000), "deadline");
        System.out.println("PASS mobile CT44 history startup (" + checks + " checks)");
    }
}
