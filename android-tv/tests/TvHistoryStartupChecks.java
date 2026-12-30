package com.cloud.movie.tv;

import java.util.ArrayList;
import java.util.List;

public final class TvHistoryStartupChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static Cms.Line episodes(String line, String... labels) {
        Cms.Line route = new Cms.Line();
        route.name = line;
        for (String label : labels) {
            Cms.Episode item = new Cms.Episode();
            item.name = label;
            item.url = "test-" + label;
            route.episodes.add(item);
        }
        return route;
    }

    private static void verifyDetailIdentity(Cms.Site site) throws Exception {
        String row = "{\"vod_id\":\"show\",\"vod_name\":\"样本\"}";
        String noId = "{\"list\":[{\"vod_name\":\"样本\"}]}";
        String detail = "{\"list\":[" + row + "]}";
        check(
                "show".equals(SourceController.networkDetail(detail, site, "show", true).id),
                "CT68 forced refresh returned the requested ID");
        for (String raw :
                new String[] {
                    noId, detail.replace("show", "other"), "{\"list\":[" + row + "," + row + "]}"
                }) {
            try {
                SourceController.networkDetail(raw, site, "show", true);
                throw new AssertionError("unverified CMS detail accepted");
            } catch (java.io.IOException expected) {
                check(true, "CT68 reject missing, wrong or duplicate CMS identity");
            }
        }
        check(
                SourceController.networkDetail(noId, site, "show", false).id.isEmpty(),
                "CT68 normal browsing retains its missing-ID fallback");
    }

    public static void main(String[] args) throws Exception {
        Cms.Line chain = episodes("test", "A", "B", "C");
        int firstStart =
                TvHandoffClock.confirmed(
                        chain.episodes.get(0), chain.episodes.get(1), 76000, 3188000);
        int secondStart =
                TvHandoffClock.confirmed(
                        chain.episodes.get(1), chain.episodes.get(2), firstStart, 0);
        check(
                secondStart == 73000
                        && chain.episodes.get(2).media.optInt("_al14TransferAnchorMs") == 76000,
                "CT68 failed preparation must not add another preroll");
        check(
                chain.episodes.get(2).media.optInt("_al14OriginDurationMs") == 3188000,
                "CT68 failed decoder has no duration, preserve original cut evidence");
        check(
                TvHandoffClock.acceptsTransfer(chain.episodes.get(2), 3188000)
                        && !TvHandoffClock.acceptsTransfer(chain.episodes.get(2), 1500000),
                "CT68 chain cut length");
        TvHandoffClock.confirmed(null, chain.episodes.get(2), 3090000, 3188000);
        check(
                !TvHandoffClock.acceptsTransfer(chain.episodes.get(2), 3090000),
                "CT68 anchor beyond stream");
        Cms.Video seasons = new Cms.Video();
        Cms.Line first = episodes("第一季", "第04集");
        Cms.Line secondSeason = episodes("第二季", "EP04");
        seasons.lines.add(first);
        seasons.lines.add(secondSeason);
        check(
                PlaybackLineSelection.matchBackup(
                                seasons, first, first.episodes.get(0), secondSeason)
                        == null,
                "CT53 never hop from S1 to S2 with unqualified EP04");
        secondSeason.name = "第一季·高清";
        check(
                PlaybackLineSelection.matchBackup(
                                seasons, first, first.episodes.get(0), secondSeason)
                        != null,
                "same explicit season");
        secondSeason.name = "第一季 预告";
        check(
                PlaybackLineSelection.matchBackup(
                                seasons, first, first.episodes.get(0), secondSeason)
                        == null,
                "line is preview");
        for (Cms.Line candidate :
                new Cms.Line[] {
                    episodes("第二季", "EP04"), episodes("第一季", "第05集"),
                    episodes("第一季·备", "EP04", "第04集"), episodes("第一季·备", "第04集 上"),
                    episodes("第一季·预告", "EP04"), episodes("第一季·备", "第04集 预告")
                }) {
            Cms.Video other = new Cms.Video();
            other.lines.add(candidate);
            check(
                    TvInPlayerSourceSwitcher.resolveInPlaceSourceTarget(
                                    "样本",
                                    other,
                                    "",
                                    first,
                                    first.episodes.get(0),
                                    null,
                                    null,
                                    76000)
                            == null,
                    "ambiguous manual switch");
        }
        Cms.Video choices = new Cms.Video();
        choices.lines.add(episodes("第二季", "EP04"));
        Cms.Line ordered = episodes("第一季·备用", "第05集", "EP04");
        choices.lines.add(ordered);
        TvInPlayerSourceSwitcher.TargetResolution picked =
                TvInPlayerSourceSwitcher.resolveInPlaceSourceTarget(
                        "样本", choices, "第二季", first, first.episodes.get(0), null, null, 76000);
        check(
                picked != null
                        && picked.line == ordered
                        && picked.episode == ordered.episodes.get(1)
                        && picked.resumePosMs == 76000,
                "manual source finds reordered episode and keeps position");
        Cms.Line hiddenPreview = episodes("B【预告合集】", "第03集", "第04集");
        Cms.Line main = episodes("A", "第03集", "第04集");
        Cms.Video menu = new Cms.Video();
        menu.lines.add(main);
        menu.lines.add(hiddenPreview);
        check(
                "B".equals(TvSeriesScraper.cleanLineDisplayName(hiddenPreview.name))
                        && HistoryResumeMatcher.matchSelectedLine(
                                        "样本", main, main.episodes.get(1), hiddenPreview)
                                == null
                        && PlaybackLineSelection.matchBackup(
                                        menu, main, main.episodes.get(1), hiddenPreview)
                                == null,
                "cleaned display B cannot hide the raw trailer suffix");
        Cms.Line ambiguous = episodes("A", "第04集", "EP04");
        Cms.Line alternate = episodes("B", "第04集");
        Cms.Video switchMenu = new Cms.Video();
        switchMenu.lines.add(ambiguous);
        switchMenu.lines.add(alternate);
        Cms.Episode selectedFourth = ambiguous.episodes.get(0);
        check(
                PlaybackLineSelection.matchBackup(switchMenu, ambiguous, selectedFourth, alternate)
                        == null,
                "CT68 duplicate episode on the original route");
        check(
                HistoryResumeMatcher.matchSelectedLine("样本", ambiguous, selectedFourth, alternate)
                        == null,
                "CT68 manual switch from ambiguous original");
        Cms.Episode copy = episodes("resolved", "第04集").episodes.get(0);
        for (Cms.Episode original : ambiguous.episodes) original.url = "";
        check(
                HistoryResumeMatcher.matchSelectedLine("样本", ambiguous, copy, alternate) == null,
                "CT68 unresolved duplicate origin still ambiguous");
        ambiguous.episodes.remove(1);
        check(
                HistoryResumeMatcher.matchSelectedLine("样本", ambiguous, copy, alternate)
                        == alternate.episodes.get(0),
                "CT68 uniquely resolved copy backed by a catalog label");
        alternate.episodes.get(0).url = "";
        check(
                HistoryResumeMatcher.matchSelectedLine("样本", ambiguous, copy, alternate) == null,
                "CT68 target still requires a playable URL");
        for (String cut : new String[] {"B·精简版", "B【导演版】", "B 剪辑版", "B Extended Cut"}) {
            hiddenPreview.name = cut;
            check(
                    HistoryResumeMatcher.matchSelectedLine(
                                            "样本", main, main.episodes.get(1), hiddenPreview)
                                    == null
                            && PlaybackLineSelection.matchBackup(
                                            menu, main, main.episodes.get(1), hiddenPreview)
                                    == null,
                    "CT68 alternate cut: " + cut);
        }
        hiddenPreview.name = "B【预告合集】";
        WatchHistory.Entry manual = new WatchHistory.Entry();
        manual.title = "样本";
        manual.line = "A";
        manual.episode = "第04集";
        manual.position = 73000;
        Cms.Video previewOnly = new Cms.Video();
        previewOnly.title = manual.title;
        previewOnly.lines.add(hiddenPreview);
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(previewOnly, manual) == null,
                "automatic lookup rejects a raw trailer line");
        Cms.Line originalFourth = episodes("dyttm3u8", "第04集");
        Cms.Episode fourth = originalFourth.episodes.get(0);
        for (String label : new String[] {"第04集 上", "第4集 预告", "S02E04", "第05集"}) {
            Cms.Video rotated = new Cms.Video();
            Cms.Line newLine = episodes(originalFourth.name, label);
            rotated.lines.add(newLine);
            try {
                fourth.media.put("episodeId", "reused");
                newLine.episodes.get(0).media.put("episodeId", "reused");
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
            check(
                    PlaybackController.resolveFreshOriginalTarget(
                                            rotated,
                                            originalFourth,
                                            fourth,
                                            originalFourth.name,
                                            fourth.name,
                                            null)
                                    .episode
                            == null,
                    "rotated ID " + label);
        }
        Cms.Video originalWork = new Cms.Video(), freshWork = new Cms.Video();
        originalWork.title = freshWork.title = "某剧 第二季";
        originalWork.lines.add(originalFourth);
        Cms.Line relabeled = episodes(originalFourth.name, "S02E04");
        freshWork.lines.add(relabeled);
        Cms.Episode renamed = relabeled.episodes.get(0);
        try {
            renamed.media.put("episodeId", "reused");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        check(
                PlaybackController.resolveFreshOriginalTarget(
                                        freshWork,
                                        originalFourth,
                                        fourth,
                                        originalFourth.name,
                                        fourth.name,
                                        originalWork.title)
                                .episode
                        == renamed,
                "S2 title supplies season for E04 to S02E04");
        Cms.Site cms = new Cms.Site();
        cms.type = 1;
        cms.api = "https://fixture.test/catalog";
        cms.key = "ct@fixture@ct_origin";
        verifyDetailIdentity(cms);
        WatchHistory.Entry savedSeason = new WatchHistory.Entry();
        savedSeason.title = originalWork.title;
        savedSeason.id = originalWork.id = freshWork.id = "same-video";
        savedSeason.mediaYear = originalWork.year = freshWork.year = "2026";
        savedSeason.line = originalFourth.name;
        savedSeason.episode = fourth.name;
        savedSeason.tmdbKey = "tv:42";
        fourth.url = "https://fixture.test/media.m3u8?v=1";
        renamed.url = "https://fixture.test/media.m3u8?v=2";
        check(
                PlaybackController.refreshedCmsTarget(
                                cms, originalWork, freshWork, originalFourth, fourth, savedSeason)
                        != null,
                "production CMS renewal, same S2E04 with changed query");
        try {
            fourth.media.put("fileId", "original");
            renamed.media.put("file_id", "alternate");
            check(
                    PlaybackController.refreshedCmsTarget(
                                    cms,
                                    originalWork,
                                    freshWork,
                                    originalFourth,
                                    fourth,
                                    savedSeason)
                            == null,
                    "CT68 episode ID matches but file changed");
            renamed.media.put("file_id", "original");
            check(
                    PlaybackController.refreshedCmsTarget(
                                    cms,
                                    originalWork,
                                    freshWork,
                                    originalFourth,
                                    fourth,
                                    savedSeason)
                            != null,
                    "CT68 episode and file aliases match");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        freshWork.tmdbSeriesId = "23";
        check(
                PlaybackController.refreshedCmsTarget(
                                cms, originalWork, freshWork, originalFourth, fourth, savedSeason)
                        == null,
                "CMS conflict with saved TMDB ID");
        freshWork.tmdbSeriesId = "42";
        freshWork.year = "2021";
        check(
                PlaybackController.refreshedCmsTarget(
                                cms, originalWork, freshWork, originalFourth, fourth, savedSeason)
                        == null,
                "CMS conflicting year");
        freshWork.year = "2026";
        renamed.url = fourth.url + "#chapter";
        check(
                PlaybackController.refreshedCmsTarget(
                                cms, originalWork, freshWork, originalFourth, fourth, savedSeason)
                        == null,
                "CMS fragment alone never renews a request");
        renamed.url = "https://fixture.test/share/item.html";
        check(
                PlaybackController.refreshedCmsTarget(
                                cms, originalWork, freshWork, originalFourth, fourth, savedSeason)
                        == null,
                "CMS refresh cannot silently open a parser");
        renamed.url = "https://fixture.test/media.m3u8?v=2";
        renamed.name = "第04集";
        check(
                PlaybackController.resolveFreshOriginalTarget(
                                        freshWork,
                                        originalFourth,
                                        fourth,
                                        originalFourth.name,
                                        fourth.name,
                                        "某剧 第一季")
                                .episode
                        == null,
                "conflicting work seasons");
        renamed.name = "S01E04";
        check(
                PlaybackController.resolveFreshOriginalTarget(
                                        freshWork,
                                        originalFourth,
                                        fourth,
                                        originalFourth.name,
                                        fourth.name,
                                        originalWork.title)
                                .episode
                        == null,
                "title conflicts with new label");
        renamed.name = "S02E04";
        try {
            renamed.media.put("episodeId", "different");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        check(
                PlaybackController.resolveFreshOriginalTarget(
                                        freshWork,
                                        originalFourth,
                                        fourth,
                                        originalFourth.name,
                                        fourth.name,
                                        originalWork.title)
                                .episode
                        == null,
                "conflicting stable ID");
        try {
            renamed.media.put("episodeId", "reused");
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        relabeled.episodes.add(episodes(originalFourth.name, "EP04").episodes.get(0));
        check(
                PlaybackController.resolveFreshOriginalTarget(
                                        freshWork,
                                        originalFourth,
                                        fourth,
                                        originalFourth.name,
                                        fourth.name,
                                        originalWork.title)
                                .episode
                        == null,
                "ambiguous S2E4");
        WatchHistory.Entry checkpoint = new WatchHistory.Entry();
        checkpoint.episode = fourth.name;
        checkpoint.position = 76000;
        checkpoint.duration = 3188000;
        checkpoint.title = "嫁金钗";
        TvHistoryResumeRecovery round =
                new TvHistoryResumeRecovery(
                        checkpoint, new TvSearchContext(new Object(), false, 1), 1, 0);
        round.observing = true;
        check(
                !round.acceptsDuration(3151000) && !round.acceptsDuration(0),
                "trial 52:31 or unknown");
        check(
                round.acceptsDuration(3188000)
                        && !round.acceptsDuration(3187999)
                        && !round.acceptsDuration(3189000)
                        && !round.acceptsDuration(3181000),
                "unknown cuts cannot borrow a different timeline");
        round.observing = false;
        check(
                round.acceptsDuration(3151000) && !round.acceptsDuration(2800000),
                "known cut tolerance");
        check(
                TvHistoryResumeRecovery.position(fourth, checkpoint, true, true) == 71000
                        && TvHistoryResumeRecovery.position(fourth, checkpoint, false, true)
                                == 73000
                        && checkpoint.position == 76000,
                "trial and confirmed offsets are local");
        check(
                round.outcome(12000, true).contains("详情")
                        && round.outcome(30000, true).contains("时限"),
                "budget vs time");
        for (int i = 0; i < 12; i++) {
            check(
                    round.arm("source" + i, "show", originalFourth, fourth, 500)
                            && round.alreadyStarted("source" + i, "show"),
                    "track resolved ID " + i);
        }
        check(
                round.atStartLimit()
                        && !round.arm("next", "show", originalFourth, fourth, 600)
                        && round.outcome(600, true).contains("起播"),
                "bounded starts");
        check(
                !PlaybackFailure.rejectedAtStart(2004, 0, false)
                        && !PlaybackFailure.rejectedAtStart(2001, 403, false)
                        && !PlaybackFailure.rejectedAtStart(2004, 403, true),
                "unknown, other code and midstream");
        for (int status : new int[] {401, 403, 404, 410, 429, 503}) {
            check(
                    PlaybackFailure.startReason(2004, status).contains("HTTP " + status)
                            && PlaybackFailure.rejectedAtStart(2004, status, false)
                                    == (status < 429),
                    "status " + status);
        }
        check(!PlaybackFailure.startReason(2004, 0).contains("拒绝"), "no invented status");
        WatchHistory.Entry old = new WatchHistory.Entry();
        old.site = "ct@sample@ct_original";
        old.id = "original";
        old.title = "嫁金钗";
        old.episode = "第03集";
        old.line = "dyttm3u8";
        old.index = 2;
        old.position = 2733000;
        old.duration = 3255000;
        old.mediaYear = "2026";
        Cms.Video video = new Cms.Video();
        video.title = old.title;
        video.id = "alternate";
        video.year = old.mediaYear;
        Cms.Video work = TvHistoryResumeRecovery.workFor(old);
        check(TvHistoryResumeRecovery.sameWork(work, video), "same work");
        video.year = "2019";
        check(!TvHistoryResumeRecovery.sameWork(work, video), "different remake");
        video.year = old.mediaYear;
        old.tmdbKey = "movie:17";
        video.tmdbMovieId = "21";
        check(
                !TvHistoryResumeRecovery.sameWork(TvHistoryResumeRecovery.workFor(old), video),
                "different movie");
        old.tmdbKey = "tv:21";
        check(
                !TvHistoryResumeRecovery.sameWork(TvHistoryResumeRecovery.workFor(old), video),
                "typed ID");
        old.tmdbKey = video.tmdbMovieId = "";
        Cms.Line spare = episodes("other", "EP03", "EP04");
        Cms.Line original = episodes(old.line, "第01集", "第03集", "第04集");
        video.lines.add(spare);
        video.lines.add(original);
        HistoryResumeMatcher.EpisodeMatch saved =
                HistoryResumeMatcher.matchHistoryEpisode(video, old);
        check(
                saved.line == original && saved.episode == original.episodes.get(1),
                "preferred, reordered");
        original.episodes.remove(1);
        check(
                HistoryResumeMatcher.matchHistoryEpisode(video, old).line == spare,
                "other line has E3");
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, spare, spare.episodes.get(0), 0, old)
                        == 2733000,
                "same E3");
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, spare, spare.episodes.get(1), 1, old)
                        == 0,
                "manual E4");
        WatchHistory.Entry firstSeason = WatchHistory.cloneEntry(old);
        firstSeason.episode = "S01E05";
        firstSeason.position = 1_230_000;
        Cms.Line selected = episodes("云盘蓝光", "EP05", "EP06", "第05集 预告");
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, selected, selected.episodes.get(0), 0, firstSeason)
                        == 1_230_000,
                "selected S01E05 to EP05");
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, selected, selected.episodes.get(2), 2, firstSeason)
                        == 0,
                "not trailer");
        Cms.Video unlabeled = new Cms.Video();
        unlabeled.title = video.title;
        unlabeled.lines.add(selected);
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(unlabeled, firstSeason) == null,
                "automatic search may not assume a missing season");
        firstSeason.episode = "S02E05";
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, selected, selected.episodes.get(0), 0, firstSeason)
                        == 0,
                "no implicit second season");
        firstSeason.episode = "S01E05";
        selected.episodes.add(episodes("extra", "S02E05").episodes.get(0));
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                video, selected, selected.episodes.get(0), 0, firstSeason)
                        == 0,
                "no implicit season on mixed line");
        video.lines.clear();
        for (String bad :
                new String[] {"第04集", "第3集 上", "第3集预告", "S02E03", "第3-4集", "第3.5集", "特别篇3"}) {
            video.lines.clear();
            video.lines.add(episodes(old.line, "第01集", "第02集", bad));
            check(
                    HistoryResumeMatcher.matchHistoryEpisode(video, old) == null,
                    "wrong index " + bad);
        }
        video.lines.clear();
        video.lines.add(episodes("route", "03", "EP03"));
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(video, old) == null,
                "duplicate ordinal");
        video.lines.get(0).episodes.get(0).url = "待补链";
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(video, old)
                        .episode
                        .name
                        .equals("EP03"),
                "unique playable");
        old.cloudEpisode = "ep-3";
        check(HistoryResumeMatcher.matchAlternativeEpisode(video, old) != null, "canonical E3");
        old.cloudEpisode = "local-other";
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(video, old) == null,
                "no local cross-site");
        old.cloudEpisode = old.episode = "s02-e003";
        video.lines.clear();
        video.lines.add(episodes("route", "S01E03", "S02E03"));
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(video, old)
                        .episode
                        .name
                        .equals("S02E03"),
                "canonical season");
        video.title = "嫁金钗 第一季";
        check(
                HistoryResumeMatcher.matchAlternativeEpisode(video, old) == null,
                "conflicting title season");
        video.title = old.title;
        old.cloudEpisode = "";
        old.episode = "正片";
        old.index = 0;
        video.lines.clear();
        video.lines.add(episodes("other", "高清"));
        check(HistoryResumeMatcher.matchHistoryEpisode(video, old) != null, "renamed single movie");
        old.episode = "";
        check(
                HistoryResumeMatcher.matchHistoryEpisode(video, old) == null,
                "unknown is not a movie");
        old.episode = "正片";
        video.lines.get(0).episodes.add(episodes("unavailable", "备用").episodes.get(0));
        video.lines.get(0).episodes.get(1).url = "待补链";
        check(HistoryResumeMatcher.matchHistoryEpisode(video, old) != null, "only playable movie");
        video.lines.get(0).episodes.get(1).url = "valid";
        check(
                HistoryResumeMatcher.matchHistoryEpisode(video, old) == null,
                "multiple playable streams");
        video.lines.clear();
        video.lines.add(episodes("other", "第1集"));
        check(HistoryResumeMatcher.matchHistoryEpisode(video, old) == null, "movie to series");
        old.episode = "第03集";
        old.index = 2;
        List<Cms.Site> sites = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            Cms.Site site = new Cms.Site();
            site.key = "sample" + i;
            sites.add(site);
        }
        List<Cms.Site> pool =
                TvDetailHost.selectPreSearchSources(sites, "sample9", "sample0", sites.size());
        check(
                pool.size() == 22 && pool.get(0).key.equals("sample9"),
                "23 sites, preference and exclusion");
        Object cfg = new Object();
        TvHistoryResumeRecovery attempt =
                new TvHistoryResumeRecovery(old, new TvSearchContext(cfg, false, 1), 4, 100);
        check(
                !attempt.context.matches(new Object(), false, 1)
                        && !attempt.context.matches(cfg, false, 2),
                "catalog switch");
        for (int i = 0; i < 12; i++) {
            String site = pool.get(i).key;
            check(attempt.visit(site, "show") && !attempt.visit(site, "show"), "no duplicate " + i);
            check(attempt.takeDetail(101 + i), "reach later details " + i);
        }
        check(!attempt.takeDetail(200), "bounded remote details");
        check(attempt.arm("first", video.id, spare, spare.episodes.get(0), 200), "first launch");
        check(
                attempt.matches("first", video.id, spare, spare.episodes.get(0)),
                "pending first launch");
        check(
                !attempt.matches("first", video.id, spare, spare.episodes.get(1)),
                "manual E4 ignored");
        check(!attempt.arm("first", video.id, spare, spare.episodes.get(0), 202), "no A/B loop");
        check(attempt.arm("second", video.id, spare, spare.episodes.get(0), 203), "second launch");
        check(
                !attempt.matches("first", video.id, spare, spare.episodes.get(0)),
                "late callback ignored");
        old.position = 0;
        check(attempt.original.position == 2733000, "checkpoint clone");
        Cms.Site second = new Cms.Site();
        second.key = "second";
        video.lines.clear();
        video.lines.add(spare);
        Cms.Line sibling = episodes("route", "第3集", "第4集");
        video.lines.add(sibling);
        check(attempt.follow(second, video, sibling, sibling.episodes.get(0)), "follow same E3");
        check(!attempt.follow(second, video, spare, spare.episodes.get(1)), "no E4 inheritance");
        MediaOptions.copyRecoveryState(null, sibling.episodes.get(0));
        check(
                attempt.follow(second, video, sibling, sibling.episodes.get(0))
                        && sibling.episodes.get(0).media.optInt("_al14TransferAnchorMs") == 2733000,
                "restore anchor");
        int start =
                TvHistoryResumeRecovery.position(
                        spare.episodes.get(0), attempt.original, false, true);
        check(
                start == 2730000
                        && TvHandoffClock.prerollEnd(
                                        start,
                                        spare.episodes.get(0).media.optInt("_al14TransferAnchorMs"))
                                == 2733000,
                "3s floor");
        check(spare.episodes.get(0).media.optInt("_al14OriginDurationMs") == 3255000, "duration");
        check(
                attempt.remaining(30099) == 1
                        && attempt.remaining(30100) == 0
                        && !attempt.arm("third", video.id, spare, spare.episodes.get(0), 30100),
                "deadline");
        System.out.println("PASS TV CT44/53 history startup (" + checks + " checks)");
    }
}
