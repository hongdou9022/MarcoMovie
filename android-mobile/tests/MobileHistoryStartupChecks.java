package com.cloud.movie;

import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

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

    private static void verifyMediaResults() throws Exception {
        Cms.Site site = new Cms.Site();
        site.name = "荐片┃P2P";
        site.api = "https://fixture.test/catalog";
        Cms.Episode original = show("show", "VIP", "第04集").lines.get(0).episodes.get(0);
        original.url = "https://fixture.test/entry";
        original.media.put("_al14TransferAnchorMs", 76000);
        String good = "https://fixture.test/watch?next=tvbox-xg:sample";
        for (String url :
                new String[] {
                    good,
                    "https://fixture.test/video.m3u8",
                    "rtsp://fixture.test/a",
                    "rtmp://fixture.test/a",
                    "file:///fixture.mp4",
                    "content://fixture/4",
                    "magnet:?xt=fixture"
                }) {
            JSONObject response =
                    new JSONObject(CspEngine.unstructuredPlayerResult(url, original.url, null));
            Cms.Episode resolved = MediaOptions.episode(site, original, response);
            expect(
                    url.equals(resolved.url)
                            && resolved.media.optInt("_al14TransferAnchorMs") == 76000,
                    "ordinary result and pending resume");
            expect(
                    url.equals(
                            new JSONObject(CspEngine.unstructuredPlayerResult("", url, null))
                                    .getString("url")),
                    "no-op direct fallback");
        }
        for (String[] sample :
                new String[][] {
                    {"TVBOX-XG:fixture", "协议"},
                    {" xgplay://fixture", "协议"},
                    {"ftp://fixture/a", "FTP"},
                    {"\ufeff <!DOCTYPE html><body>fixture", "网页"},
                    {"<hTmL lang='zh'>fixture", "网页"},
                    {"<header>fixture</header>", "数据"},
                    {"<error>fixture</error>", "数据"}
                }) {
            String bad = sample[0], kind = sample[1];
            JSONObject failed =
                    new JSONObject(CspEngine.unstructuredPlayerResult(bad, original.url, null));
            expect(
                    failed.getString("url").isEmpty()
                            && !MediaOptions.playerMessage(failed).isEmpty()
                            && failed.getString("msg").contains(kind)
                            && !failed.toString().contains("fixture"),
                    "explicit failure never plays its input or exposes the body");
            for (Object raw :
                    new Object[] {
                        bad,
                        new JSONArray().put(bad),
                        new JSONArray().put("高清").put(bad),
                        new JSONObject().put("url", bad)
                    }) {
                try {
                    MediaOptions.episode(
                            site, original, new JSONObject().put("url", raw).put("parse", 1));
                    throw new AssertionError("invalid value was routed to a parser");
                } catch (java.io.IOException rejected) {
                    String hint = SourceController.message(rejected);
                    expect(
                            hint.contains(kind) && hint.contains("切换") && !hint.contains("fixture"),
                            "safe terminal hint");
                }
            }
            for (JSONArray mixed :
                    new JSONArray[] {
                        new JSONArray()
                                .put(new JSONObject().put("url", bad))
                                .put(new JSONObject().put("url", good)),
                        new JSONArray().put("高清").put(bad).put("普通").put(good),
                        new JSONArray().put(bad).put(good)
                    }) {
                Cms.Episode resolved =
                        MediaOptions.episode(site, original, new JSONObject().put("url", mixed));
                expect(
                        good.equals(resolved.url)
                                && resolved.media.getJSONArray("qualities").length() == 1,
                        "unusable quality must not displace a working direct candidate");
            }
        }
        site.name = "奶酪┃秒播";
        String hls = "https://fixture.test/dyttm3u8/master.m3u8";
        expect(
                hls.equals(
                        MediaOptions.episode(site, original, new JSONObject().put("url", hls)).url),
                "regular playlist with a different site label");
        String catalog =
                com.pilipala.source.PluginResponse.formatFailure(
                        new org.json.JSONException("Value <!DOCTYPE html>fixture"));
        expect(
                catalog.contains("网页") && catalog.contains("切换") && !catalog.contains("fixture"),
                "catalog page before detail has no playback protocol");
        site.name = "文采┃秒播";
        String page = "https://fixture.test/player.html";
        expect(
                page.equals(
                        MediaOptions.episode(
                                        site,
                                        original,
                                        new JSONObject().put("url", page).put("parse", 1))
                                .url),
                "configured page resolver");
        expect(
                MediaOptions.playerMessage(new JSONObject().put("msg", "ok")).isEmpty()
                        && !MediaOptions.playerMessage(new JSONObject().put("message", "请先登录"))
                                .isEmpty(),
                "message gate");
        expect(
                !MediaOptions.playerMessage(new JSONObject().put("msg", "<html>fixture"))
                        .contains("fixture"),
                "structured message does not echo document");
        expect(
                MediaOptions.episode(
                                site,
                                original,
                                new JSONObject()
                                        .put("parse", 1)
                                        .put("playUrl", "https://fixture.test/parser?url="))
                        .url
                        .isEmpty(),
                "parser prefix is not media");
        expect(
                original.media.getInt("_al14TransferAnchorMs") == 76000
                        && original.url.endsWith("/entry"),
                "failed attempts leave original selection intact");
        expect(
                PlaybackController.recoveryPosition(false, 50, 73000) == 73000
                        && PlaybackController.recoveryPosition(false, 0, 73000) == 73000
                        && PlaybackController.recoveryPosition(true, 4000, 73000) == 4000,
                "unprepared decoder cannot replace the pending position, keep deliberate rewind");
        expect(
                PlaybackFailure.message(2003, 0).contains("内容类型")
                        && PlaybackFailure.startReason(3001, 0).contains("媒体")
                        && !PlaybackFailure.startReason(3001, 0).contains("网页")
                        && PlaybackFailure.message(2001, 0).contains("连接"),
                "content vs network errors");
    }

    public static void main(String[] args) throws Exception {
        verifyMediaResults();
        Cms.Line chain = show("show", "test", "A", "B", "C").lines.get(0);
        int hop =
                MobileTransferClock.confirmed(
                        chain.episodes.get(0), chain.episodes.get(1), 76000, 3188000);
        int nextHop =
                MobileTransferClock.confirmed(
                        chain.episodes.get(1), chain.episodes.get(2), hop, -1);
        expect(
                nextHop == 73000
                        && chain.episodes.get(2).media.optInt("_al14TransferAnchorMs") == 76000,
                "CT68 no cumulative rewind");
        expect(
                chain.episodes.get(2).media.optInt("_al14OriginDurationMs") == 3188000,
                "CT68 keep duration across failed preparation");
        expect(
                MobileTransferClock.acceptsTransfer(chain.episodes.get(2), 3188000)
                        && !MobileTransferClock.acceptsTransfer(chain.episodes.get(2), 2800000),
                "CT68 chain cut length");
        MobileTransferClock.confirmed(null, chain.episodes.get(2), 3150000, 3188000);
        expect(
                !MobileTransferClock.acceptsTransfer(chain.episodes.get(2), 3149000),
                "CT68 shorter than anchor");
        Cms.Line seasonOne = show("old", "第一季", "第04集").lines.get(0);
        Cms.Line seasonTwo = show("next", "第二季", "EP04").lines.get(0);
        expect(
                PlaybackLineSelection.sibling(seasonTwo, seasonOne, seasonOne.episodes.get(0))
                        == null,
                "CT53 never hop from S1 to S2 with unqualified EP04");
        seasonTwo.name = "第一季·备用";
        expect(
                PlaybackLineSelection.sibling(seasonTwo, seasonOne, seasonOne.episodes.get(0))
                        != null,
                "S1 to S1");
        seasonTwo.name = "第一季·花絮";
        expect(
                PlaybackLineSelection.sibling(seasonTwo, seasonOne, seasonOne.episodes.get(0))
                        == null,
                "extras");
        Cms.Video menu = show("show", "A", "第03集", "第04集");
        Cms.Line from = menu.lines.get(0);
        Cms.Line alias = show("show", "B", "第03集", "第04集").lines.get(0);
        alias.rawName = "预告";
        alias.episodes.get(0).url = "other-03";
        alias.episodes.get(1).url = "other-04";
        menu.lines.add(alias);
        Cms.Episode playing = from.episodes.get(1);
        expect(
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(menu, from, playing, alias)
                        == null,
                "manual: a harmless alias cannot hide a preview");
        expect(
                PlaybackLineSelection.sibling(alias, from, playing) == null,
                "automatic: a harmless alias cannot hide a preview");
        WatchHistory.Entry previewCheck = new WatchHistory.Entry();
        previewCheck.title = menu.title;
        previewCheck.line = "A";
        previewCheck.episode = "第04集";
        previewCheck.position = 73000;
        expect(
                HistoryResumeMatcher.matchEpisodeOnSpecificLine(menu, alias, previewCheck, true)
                        == null,
                "automatic lookup rejects an aliased trailer");
        alias.rawName = "第二季";
        expect(
                PlaybackLineSelection.sibling(alias, from, playing) == null,
                "automatic: a harmless alias cannot hide another season");
        alias.rawName = "原始线路";
        alias.name = "导演剪辑";
        expect(
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(menu, from, playing, alias)
                                == null
                        && PlaybackLineSelection.sibling(alias, from, playing) == null,
                "display label conflict");
        alias.name = "B";
        expect(
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(menu, from, playing, alias)
                                == alias.episodes.get(1)
                        && PlaybackLineSelection.sibling(alias, from, playing)
                                == alias.episodes.get(1),
                "ordinary aliases preserve the selected episode");
        Cms.Episode rebuilt = show("show", "A", "第04集").lines.get(0).episodes.get(0);
        expect(
                PlaybackLineSelection.sibling(alias, from, rebuilt) == alias.episodes.get(1),
                "CT68 a refreshed decoder selection can recover from a unique source");
        expect(
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(menu, from, rebuilt, alias)
                        == alias.episodes.get(1),
                "CT68 detached selection still matches the unique source");
        Cms.Video repeatedFrom = show("show", "A", "第04集", "EP04");
        Cms.Line ambiguous = repeatedFrom.lines.get(0);
        Cms.Episode repeatedFourth = ambiguous.episodes.get(1);
        expect(
                PlaybackLineSelection.sibling(alias, ambiguous, repeatedFourth) == null,
                "CT68 automatic hop from duplicate original episode");
        expect(
                HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(
                                repeatedFrom, ambiguous, repeatedFourth, alias)
                        == null,
                "CT68 manual switch from duplicate original episode");
        for (String special : new String[] {"B·精简版", "B【导演版】", "B 剪辑版", "B Extended Cut"}) {
            alias.rawName = special;
            expect(
                    PlaybackLineSelection.sibling(alias, from, playing) == null
                            && HistoryResumeMatcher.findMatchingEpisodeForLineSwitch(
                                            menu, from, playing, alias)
                                    == null,
                    "CT68 incompatible cut: " + special);
        }
        alias.rawName = "原始线路";
        long[] now = {0};
        DetailCache cache = new DetailCache(() -> now[0]);
        cache.restore("entry", "old", 840000);
        expect(cache.get("entry") == null, "no 14min disk promotion");
        cache.restore("entry", "disk", 120000);
        expect(
                "disk".equals(cache.get("entry")) && cache.networkDetail("entry") == null,
                "browse only");
        now[0] = 180000;
        expect(cache.get("entry") == null, "5min from original fetch");
        cache.put("entry", "live");
        cache.restore("entry", "late disk", 5);
        expect("live".equals(cache.networkDetail("entry")), "fresh prefetch stays authoritative");
        now[0] += DetailCache.TTL_MS;
        expect(cache.networkDetail("entry") == null, "network expired");
        WatchHistory.Entry fourthCheckpoint = new WatchHistory.Entry();
        fourthCheckpoint.title = "嫁金钗";
        fourthCheckpoint.position = 76000;
        fourthCheckpoint.duration = 3188000;
        fourthCheckpoint.episode = "第04集";
        Cms.Video incomplete = show("slow", "蓝光");
        Cms.Video inline = show("ready", "蓝光", "EP04");
        Cms.Site site = new Cms.Site();
        CatalogScreen.AltHistoryHit slow =
                new CatalogScreen.AltHistoryHit(site, incomplete, fourthCheckpoint, 0);
        CatalogScreen.AltHistoryHit fast =
                new CatalogScreen.AltHistoryHit(site, inline, fourthCheckpoint, 9);
        CatalogScreen.AltHistoryHit preferredHit =
                new CatalogScreen.AltHistoryHit(site, inline, fourthCheckpoint, 3);
        expect(
                CatalogScreen.AltHistoryHit.compare(fast, slow) < 0
                        && CatalogScreen.AltHistoryHit.compare(preferredHit, fast) < 0,
                "ready episode, then source rank");
        fourthCheckpoint.mediaYear = "2026";
        incomplete.year = "2021";
        expect(
                CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(incomplete, inline))
                                .size()
                        == 1,
                "remake does not spend a detail");
        Cms.Video dated = new Cms.Video();
        dated.id = inline.id;
        dated.title = "嫁金钗（2026）";
        expect(
                CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(dated)).size() == 1,
                "matching year in listing admits detail");
        expect(
                !MobileHistoryRecovery.sameWork(fourthCheckpoint, dated),
                "listing does not prove detail");
        dated.title = "嫁金钗 (2026)";
        expect(
                CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(dated)).size() == 1,
                "ASCII parentheses");
        for (String title : new String[] {"嫁金钗（2025）", "嫁金钗2（2026）", "嫁金钗 预告（2026）", "嫁金钗2026"}) {
            dated.title = title;
            expect(
                    CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(dated))
                            .isEmpty(),
                    "no detail for " + title);
        }
        dated.title = "嫁金钗（2026）";
        dated.year = "2025";
        expect(
                CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(dated)).isEmpty(),
                "year field conflict");
        dated.year = "2025-01-01";
        expect(
                CatalogScreen.historyCandidates(fourthCheckpoint, Arrays.asList(dated)).isEmpty(),
                "date field conflict");
        dated.year = "2026";
        expect(
                MobileDetailRoutePicker.isDetailConsistentWithTarget(
                                fourthCheckpoint.title, dated, inline, "备用")
                        && MobileHistoryRecovery.sameWork(fourthCheckpoint, inline)
                        && HistoryResumeMatcher.matchEpisodeForFailover(inline, fourthCheckpoint)
                                != null,
                "production detail and E04 check for year listing");
        WatchHistory.Entry typed = WatchHistory.cloneEntry(fourthCheckpoint);
        typed.doubanId = "99";
        typed.tmdbKey = "tv:55";
        dated.doubanId = "98";
        expect(
                CatalogScreen.historyCandidates(typed, Arrays.asList(dated)).isEmpty(),
                "Douban conflict");
        dated.doubanId = "99";
        dated.tmdbSeriesId = "54";
        expect(
                CatalogScreen.historyCandidates(typed, Arrays.asList(dated)).isEmpty(),
                "TMDB conflict");
        dated.tmdbSeriesId = "55";
        dated.lines.add(inline.lines.get(0));
        expect(
                !new CatalogScreen.AltHistoryHit(site, dated, typed, 0).inline,
                "decorated listing needs a detail");
        typed.mediaYear = "";
        expect(
                CatalogScreen.historyCandidates(typed, Arrays.asList(dated)).isEmpty(),
                "year must be known");
        MobileHistoryRecovery recovery =
                new MobileHistoryRecovery(fourthCheckpoint, new Object(), false, 2, 4, 6, 0);
        recovery.observing = true;
        expect(
                !recovery.acceptsDuration(3151000) && !recovery.acceptsDuration(-1),
                "trial 52:31 vs 53:08");
        expect(
                recovery.acceptsDuration(3188000)
                        && !recovery.acceptsDuration(3187000)
                        && !recovery.acceptsDuration(3188001)
                        && !recovery.acceptsDuration(3178000),
                "unconfirmed timeline requires an exact duration");
        recovery.observing = false;
        expect(
                recovery.acceptsDuration(3151000) && !recovery.acceptsDuration(2800000),
                "confirmed version");
        expect(
                recovery.outcome(12000, true).contains("详情")
                        && recovery.outcome(30000, true).contains("30"),
                "request and time limits");
        Cms.Line active = inline.lines.get(0);
        for (int i = 0; i < 12; i++) {
            String source = "site" + i;
            expect(
                    recovery.arm(source, inline, active, active.episodes.get(0), 6, 73000, 10 + i)
                            && recovery.alreadyStarted(source, inline.id)
                            && !recovery.arm(
                                    source, inline, active, active.episodes.get(0), 6, 73000, 99),
                    "once per resolved site and ID " + i);
        }
        expect(
                recovery.atStartLimit()
                        && !recovery.arm(
                                "site12", inline, active, active.episodes.get(0), 6, 73000, 101),
                "bounded starts");
        expect(
                !PlaybackFailure.startReason(2004, 0).contains("拒绝")
                        && !PlaybackFailure.rejectedAtStart(2004, 0, false)
                        && !PlaybackFailure.rejectedAtStart(2001, 403, false)
                        && !PlaybackFailure.rejectedAtStart(2004, 403, true),
                "2004 vs known status, startup only");
        for (int status : new int[] {401, 403, 404, 410, 429, 502}) {
            expect(
                    PlaybackFailure.startReason(2004, status).contains("HTTP " + status)
                            && PlaybackFailure.rejectedAtStart(2004, status, false)
                                    == (status < 429),
                    "HTTP " + status);
        }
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
        List<Cms.Video> hits =
                CatalogScreen.historyCandidates(card, Arrays.asList(first, first, next));
        expect(hits.size() == 2 && hits.get(1) == next, "same title, second listing survives");
        expect(HistoryResumeMatcher.matchEpisode(first, card) == null, "no same-index E4");
        expect(HistoryResumeMatcher.matchEpisodeForFailover(first, card) == null, "no E4 failover");
        expect(
                MobileDetailScreen.resolveCrossSourcePlayAction(
                                null, null, first, 0, card, false, null, -1, false, 0)
                        .requiresReselection,
                "no autoplay E1 when E3 is missing");
        Cms.Line route = next.lines.get(0);
        Cms.Episode third = route.episodes.get(0);
        Cms.Episode fourth = route.episodes.get(1);
        HistoryResumeMatcher.EpisodeMatch match =
                HistoryResumeMatcher.matchEpisodeForFailover(next, card);
        expect(match != null && match.episode == third, "EP03 is first on reordered line");
        expect(
                HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card) == 2733000,
                "45:33");
        expect(!HistoryResumeMatcher.matchesBookmarkSelection(route, fourth, 1, card), "manual E4");
        MobileDetailScreen.PrimaryPlayAction manual =
                MobileDetailScreen.resolveCrossSourcePlayAction(
                        null, null, next, 0, card, true, route, 1, false, 0);
        expect(manual.episode == fourth && manual.resumePositionMs == 0, "explicit choice wins");
        for (String label : new String[] {"第03集 上", "预告第3集", "第3-4集", "第3.5集", "S02E03", "特别篇3"}) {
            expect(
                    HistoryResumeMatcher.matchEpisodeForFailover(show("bad", "other", label), card)
                            == null,
                    label);
        }
        expect(
                HistoryResumeMatcher.matchEpisode(show("wrongSeason", card.line, "S02E03"), card)
                        == null,
                "original line cannot invent season 2");
        expect(
                HistoryResumeMatcher.matchEpisodeForFailover(
                                show("duplicate", "other", "第03集", "EP03"), card)
                        == null,
                "duplicate exact + ordinal");
        Cms.Video repeated = show("duplicate", "other", "03", "EP03");
        expect(HistoryResumeMatcher.matchEpisodeForFailover(repeated, card) == null, "duplicate");
        repeated.lines.get(0).episodes.get(0).url = "待补链";
        expect(
                HistoryResumeMatcher.matchEpisodeForFailover(repeated, card) != null,
                "only one playable");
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
        expect(
                HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card) == 2733000,
                "cloud E3");
        card.cloudEpisode = "local-opaque";
        expect(HistoryResumeMatcher.matchEpisodeForFailover(next, card) == null, "opaque original");
        card.episode = card.cloudEpisode = "s02-e003";
        Cms.Video twoSeasons = show("seasons", "路线", "S01E03", "S02E03");
        match = HistoryResumeMatcher.matchEpisodeForFailover(twoSeasons, card);
        expect(
                match != null
                        && match.episode.name.equals("S02E03")
                        && HistoryResumeMatcher.resolveFailoverResumePositionMs(match, card)
                                == 2733000,
                "season 2");
        card.title = "嫁金钗 第1季";
        expect(
                HistoryResumeMatcher.matchEpisodeForFailover(twoSeasons, card) == null,
                "season conflict");
        card.title = next.title;
        card.cloudEpisode = "";
        card.episode = "第03集";
        Cms.Line preferred = show("prior", card.line, "第1集", "第03集").lines.get(0);
        next.lines.add(preferred);
        expect(
                HistoryResumeMatcher.matchEpisode(next, card).line == preferred,
                "preferred original");
        Object cfg = new Object();
        MobileHistoryRecovery run = new MobileHistoryRecovery(card, cfg, false, 1, 8, 5, 0);
        for (int i = 1; i <= 23; i++) {
            expect(run.visit("src" + i, "id") && !run.visit("src" + i, "id"), "site " + i);
            if (i % 2 == 0) expect(run.takeDetail(i * 100), "detail " + i);
        }
        expect(run.takeDetail(2500) && !run.takeDetail(2501), "12 details total");
        expect(run.arm("spare", next, route, third, 5, 2730000, 2600), "arm");
        expect(
                run.action("spare", next).resumePositionMs == 2730000
                        && run.action("spare", next).episode == third,
                "watch page selection");
        MediaOptions.carryLineState(null, third);
        run.tag(third);
        expect(
                MobileTransferClock.resumeFloor(
                                        2730000, third.media.optInt("_al14TransferAnchorMs"))
                                == 2733000
                        && third.media.optInt("_al14OriginDurationMs") == 3255000,
                "restore floor after metadata reset");
        run.enterPage(6);
        expect(
                !run.current(cfg, false, 1, 8, 5) && run.current(cfg, false, 1, 8, 6),
                "fullscreen generation");
        expect(
                !run.current(cfg, false, 1, 9, 6)
                        && !run.current(cfg, false, 2, 8, 6)
                        && !run.current(new Object(), false, 1, 8, 6),
                "account and source isolation");
        expect(!run.reject("spare", route, fourth), "manual E4 cannot reuse E3");
        expect(
                run.followLine("spare", next, preferred, preferred.episodes.get(1)),
                "automatic sibling E3");
        expect(run.reject("spare", preferred, preferred.episodes.get(1)), "failure");
        expect(!run.reject("spare", route, third), "late callback");
        card.position = 0;
        expect(run.bookmark.position == 2733000 && run.bookmark.duration == 3255000, "checkpoint");
        expect(
                run.remaining(29999) == 1 && !run.arm("later", next, route, third, 6, 0, 30000),
                "deadline");
        System.out.println("PASS mobile CT44/53 history startup (" + checks + " checks)");
    }
}
