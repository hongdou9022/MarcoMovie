// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Adversarial red-team verification suite for Android TV:
 *
 * <ol>
 *   <li>{@link DandanplayProvider} filename cleaning &amp; Stage-3 {@code /search/anime ->
 *       /bangumi/{id}} fallback, season mismatch guards, and HTTP 404 propagation.
 *   <li>TMDB High-Res Textless ({@code 高清无字}) poster/backdrop ranking, malformed {@code file_path}
 *       guards, proxy base normalization, and v3/v4 credential sanitization.
 *   <li>Android TV GitHub Issues ({@code #378}, {@code #364}, {@code #323}, {@code #318}, {@code
 *       #315}) adversarial boundary and header-injection checks.
 * </ol>
 */
public final class TvAdversarialDanmuArtworkIssuesChecks {
    private static int passedCount = 0;
    private static final List<String> failures = new ArrayList<String>();

    private TvAdversarialDanmuArtworkIssuesChecks() {}

    private static void check(boolean ok, String label) {
        if (ok) {
            passedCount++;
            System.out.println("PASS: " + label);
        } else {
            failures.add(label);
            System.out.println("FAIL [BUG]: " + label);
        }
    }

    private static int invokeEffectiveRequestedEpisode(DanmuProvider.MatchQuery query)
            throws Exception {
        Method m =
                DandanplayProvider.class.getDeclaredMethod(
                        "effectiveRequestedEpisode", DanmuProvider.MatchQuery.class);
        m.setAccessible(true);
        return ((Integer) m.invoke(null, query)).intValue();
    }

    private static int invokeEffectiveRequestedSeason(DanmuProvider.MatchQuery query)
            throws Exception {
        Method m =
                DandanplayProvider.class.getDeclaredMethod(
                        "effectiveRequestedSeason", DanmuProvider.MatchQuery.class);
        m.setAccessible(true);
        return ((Integer) m.invoke(null, query)).intValue();
    }

    public static void main(String[] args) {
        try {
            testDanmuFilenameCleaningAndExtraction();
            testDanmuStage3SeasonGuardAndErrorPropagation();
            testTmdbTextlessPosterResolutionAndPathGuards();
            testTmdbProxyNormalizationAndApiKeySanitization();
            testIssue378And364VideoIdPlaceholderGuards();
            testIssue323LiveCustomUserAgentInjectionAndParsing();
            testIssue318EmbyCustomUserAgentAndAuthHeaderSafety();
            testIssue315PluginDialogStylerContrastAndBackgroundGuards();

            System.out.println("SUMMARY: passed=" + passedCount + ", failed=" + failures.size());
            if (!failures.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                sb.append("Adversarial red-team uncovered ")
                        .append(failures.size())
                        .append(" production bug(s):");
                for (int i = 0; i < failures.size(); i++) {
                    sb.append("\n  [").append(i + 1).append("] ").append(failures.get(i));
                }
                throw new AssertionError(sb.toString());
            }
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // 1. DandanplayProvider Filename Cleaning & Stage-3 Adversarial Scenarios
    // -------------------------------------------------------------------------

    private static void testDanmuFilenameCleaningAndExtraction() throws Exception {
        // 1a. Dotted acronym series S01E03
        String swatRaw = "[6.77GB]S.W.A.T.S01E03.1080p.WEB-DL.mkv";
        String swatCleaned = DandanplayProvider.cleanTitle(swatRaw);
        DanmuProvider.MatchQuery swatQuery = new DanmuProvider.MatchQuery(swatRaw, "", 0, 2580L);
        check(
                "S W A T".equals(swatCleaned),
                "Dandanplay cleanTitle preserves dotted acronym 'S W A T' (actual='"
                        + swatCleaned
                        + "')");
        check(
                invokeEffectiveRequestedEpisode(swatQuery) == 3,
                "Dandanplay effectiveRequestedEpisode extracts episode 3 from S.W.A.T.S01E03");
        check(
                invokeEffectiveRequestedSeason(swatQuery) == 1,
                "Dandanplay effectiveRequestedSeason extracts season 1 from S.W.A.T.S01E03");

        // Dotted acronym Season 2
        String swatS2Raw = "[6.77GB]S.W.A.T.S02E05.2160p.WEB-DL.mkv";
        String swatS2Clean = DandanplayProvider.cleanTitle(swatS2Raw);
        DanmuProvider.MatchQuery swatS2Query =
                new DanmuProvider.MatchQuery(swatS2Raw, "", 0, 2580L);
        check(
                "S W A T 第2季".equals(swatS2Clean),
                "Dandanplay cleanTitle preserves dotted acronym + 第2季 (actual='"
                        + swatS2Clean
                        + "')");
        check(
                invokeEffectiveRequestedSeason(swatS2Query) == 2
                        && invokeEffectiveRequestedEpisode(swatS2Query) == 5,
                "Dandanplay extracts S02 and E05 from S.W.A.T.S02E05");

        // 1b. Numeric movie title "1917"
        String movie1917Raw = "[12.4GB]1917.2019.2160p.BluRay.REMUX.HEVC.TrueHD.7.1.mkv";
        String movie1917Clean = DandanplayProvider.cleanTitle(movie1917Raw);
        check(
                !movie1917Clean.isEmpty() && movie1917Clean.startsWith("1917"),
                "Dandanplay cleanTitle does not strip numeric movie title '1917' to empty (actual='"
                        + movie1917Clean
                        + "')");

        // Adversarial: bare PT/Scene filename without [12.4GB] size bracket when isMovie is not set
        String bare1917Raw = "1917.2019.2160p.BluRay.REMUX.HEVC.TrueHD.7.1.mkv";
        DanmuProvider.MatchQuery bare1917Query =
                new DanmuProvider.MatchQuery(bare1917Raw, "", 0, 7140L);
        int bare1917Ep = invokeEffectiveRequestedEpisode(bare1917Query);
        check(
                bare1917Ep <= 0,
                "Dandanplay effectiveRequestedEpisode must NOT hallucinate episode 1917 from"
                        + " numeric movie title '"
                        + bare1917Raw
                        + "' (actual="
                        + bare1917Ep
                        + ")");

        // 1c. Chinese S02E10 with HDR/DV/DDP5.1/Atmos
        String cnS2Raw = "[4.2GB]测试剧场.S02E10.HDR.DV.DDP5.1.Atmos.mp4";
        String cnS2Clean = DandanplayProvider.cleanTitle(cnS2Raw);
        DanmuProvider.MatchQuery cnS2Query = new DanmuProvider.MatchQuery(cnS2Raw, "", 0, 2700L);
        check(
                "测试剧场 第2季".equals(cnS2Clean),
                "Dandanplay cleanTitle preserves '测试剧场 第2季' (actual='" + cnS2Clean + "')");
        check(
                invokeEffectiveRequestedSeason(cnS2Query) == 2
                        && invokeEffectiveRequestedEpisode(cnS2Query) == 10,
                "Dandanplay extracts season 2 and episode 10 from 测试剧场.S02E10");

        // 1d. Adversarial English series whose title words overlap SPECIAL_PAT ("Making", "Ed")
        // despite carrying explicit S01E02 / S01E04 tags
        DanmuProvider.MatchQuery makingQuery =
                new DanmuProvider.MatchQuery(
                        "[4.5GB]Making.History.S01E02.1080p.WEB-DL.mkv", "", 0, 1400L);
        int makingEp = invokeEffectiveRequestedEpisode(makingQuery);
        check(
                makingEp == 2,
                "Dandanplay extracts episode 2 from explicit S01E02 even when title starts with"
                        + " 'Making.' (actual="
                        + makingEp
                        + ")");

        DanmuProvider.MatchQuery mrEdQuery =
                new DanmuProvider.MatchQuery("[3.1GB]Mr.Ed.S01E04.1080p.WEB-DL.mkv", "", 0, 1500L);
        int mrEdEp = invokeEffectiveRequestedEpisode(mrEdQuery);
        check(
                mrEdEp == 4,
                "Dandanplay extracts episode 4 from explicit S01E04 even when title contains '.Ed.'"
                        + " (actual="
                        + mrEdEp
                        + ")");

        // 1e. Pure bracket/size, empty, whitespace, control-char, and null inputs do not crash
        boolean edgeSafe = true;
        try {
            String[] weirdInputs = new String[] {"[6.77GB].mkv", "", "   ", "\r\n\t", null};
            for (int i = 0; i < weirdInputs.length; i++) {
                String w = weirdInputs[i];
                String ct = DandanplayProvider.cleanTitle(w);
                if (ct == null) edgeSafe = false;
                DandanplayProvider.extractEpisodeNum(w);
                DandanplayProvider.extractSeasonNum(w);
                DanmuProvider.MatchQuery mq = new DanmuProvider.MatchQuery(w, w, 0, 0L);
                DandanplayProvider.buildCleanFileName(mq);
                invokeEffectiveRequestedEpisode(mq);
                invokeEffectiveRequestedSeason(mq);
            }
        } catch (Throwable unexpected) {
            edgeSafe = false;
        }
        check(
                edgeSafe,
                "Dandanplay pure bracket '[6.77GB].mkv', empty, control-char, and null inputs never"
                        + " crash");
    }

    private static void testDanmuStage3SeasonGuardAndErrorPropagation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            // Context 1: /valid_s1_only -> /match 404, /search/episodes 404, /search/anime returns
            // ONLY Season 1 (bare & S1)
            server.createContext(
                    "/valid_s1_only/api/v2/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            String path = ex.getRequestURI().getPath();
                            if (path.endsWith("/search/anime")) {
                                String json =
                                        "{\"animes\":["
                                                + "{\"animeId\":101,\"animeTitle\":\"测试番剧\"},"
                                                + "{\"animeId\":102,\"animeTitle\":\"测试番剧 第一季\"}"
                                                + "]}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            if (path.contains("/bangumi/101") || path.contains("/bangumi/102")) {
                                String json =
                                        "{\"bangumi\":{\"animeTitle\":\"测试番剧\",\"episodes\":["
                                                + "{\"episodeId\":10101,\"episodeNumber\":\"1\",\"episodeTitle\":\"第1集\"},"
                                                + "{\"episodeId\":10102,\"episodeNumber\":\"2\",\"episodeTitle\":\"第2集\"},"
                                                + "{\"episodeId\":10103,\"episodeNumber\":\"3\",\"episodeTitle\":\"第3集\"}"
                                                + "]}}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            sendJson(ex, 404, "{\"error\":\"not implemented\"}");
                        }
                    });

            // Context 2: /s1_with_year_tag -> custom danmu_api returns ONLY Season 1 with year /
            // bracketed platform suffix
            server.createContext(
                    "/s1_with_year_tag/api/v2/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            String path = ex.getRequestURI().getPath();
                            if (path.endsWith("/search/anime")) {
                                String json =
                                        "{\"animes\":[{\"animeId\":111,\"animeTitle\":\"测试番剧"
                                                + " (2021)\"},"
                                                + "{\"animeId\":112,\"animeTitle\":\"测试番剧【bilibili】\"}"
                                                + "]}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            if (path.contains("/bangumi/111") || path.contains("/bangumi/112")) {
                                String json =
                                        "{\"bangumi\":{\"animeTitle\":\"测试番剧"
                                                + " (2021)\",\"episodes\":["
                                                + "{\"episodeId\":11103,\"episodeNumber\":\"3\",\"episodeTitle\":\"第3集\"}"
                                                + "]}}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            sendJson(ex, 404, "{\"error\":\"not implemented\"}");
                        }
                    });

            // Context 3: /valid_s2_match -> Stage-3 finds Season 2 episode 10
            server.createContext(
                    "/valid_s2_match/api/v2/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            String path = ex.getRequestURI().getPath();
                            if (path.endsWith("/search/anime")) {
                                String json =
                                        "{\"animes\":["
                                                + "{\"animeId\":201,\"animeTitle\":\"测试剧场\"},"
                                                + "{\"animeId\":202,\"animeTitle\":\"测试剧场 第二季\"}"
                                                + "]}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            if (path.contains("/bangumi/202")) {
                                String json =
                                        "{\"bangumi\":{\"animeTitle\":\"测试剧场 第二季\",\"episodes\":["
                                                + "{\"episodeId\":20210,\"episodeNumber\":\"10\",\"episodeTitle\":\"第10集\"}"
                                                + "]}}";
                                sendJson(ex, 200, json);
                                return;
                            }
                            sendJson(ex, 404, "{\"error\":\"not implemented\"}");
                        }
                    });

            // Context 4: /wrong_token -> ALL 3 endpoints return HTTP 404
            server.createContext(
                    "/wrong_token/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            sendJson(ex, 404, "{\"error\":\"invalid token path\"}");
                        }
                    });

            // Context 5: /empty_server -> /match 404, /search/episodes 404, /search/anime 200
            // {"animes":[]}
            server.createContext(
                    "/empty_server/api/v2/",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            String path = ex.getRequestURI().getPath();
                            if (path.endsWith("/search/anime")) {
                                sendJson(ex, 200, "{\"animes\":[]}");
                                return;
                            }
                            sendJson(ex, 404, "{\"error\":\"not implemented\"}");
                        }
                    });

            server.start();
            int port = server.getAddress().getPort();
            String base = "http://127.0.0.1:" + port;

            // Check Stage-3 Season 1 vs Season 2 mismatch guard (bare S1 title)
            DandanplayProvider s1OnlyProvider =
                    new DandanplayProvider(base + "/valid_s1_only", "", "", 2, 0L);
            List<DanmuProvider.Candidate> s1MismatchHits =
                    s1OnlyProvider.matchOrSearch(
                            new DanmuProvider.MatchQuery("[8.1GB]测试番剧.S02E03.mkv", "", 0, 1440L),
                            new DanmuProvider.CancellationToken());
            check(
                    s1MismatchHits.isEmpty(),
                    "Dandanplay Stage-3 rejects bare Season 1 ('测试番剧' / '测试番剧 第一季') when query is"
                            + " S02E03");

            // Adversarial Check: Season 1 with year / platform bracket suffix ("测试番剧 (2021)" /
            // "测试番剧【bilibili】")
            DandanplayProvider s1TaggedProvider =
                    new DandanplayProvider(base + "/s1_with_year_tag", "", "", 2, 0L);
            List<DanmuProvider.Candidate> s1TaggedHits =
                    s1TaggedProvider.matchOrSearch(
                            new DanmuProvider.MatchQuery("[8.1GB]测试番剧.S02E03.mkv", "", 0, 1440L),
                            new DanmuProvider.CancellationToken());
            check(
                    s1TaggedHits.isEmpty(),
                    "Dandanplay Stage-3 must NOT bind Season 1 ('测试番剧 (2021)' / '测试番剧【bilibili】')"
                            + " Ep 3 onto S02E03 (actual hits="
                            + s1TaggedHits.size()
                            + ")");

            // Check Stage-3 positive Season 2 match
            DandanplayProvider s2Provider =
                    new DandanplayProvider(base + "/valid_s2_match", "", "", 2, 0L);
            List<DanmuProvider.Candidate> s2Hits =
                    s2Provider.matchOrSearch(
                            new DanmuProvider.MatchQuery(
                                    "[4.2GB]测试剧场.S02E10.HDR.DV.DDP5.1.Atmos.mp4", "", 0, 2700L),
                            new DanmuProvider.CancellationToken());
            check(
                    s2Hits.size() == 1 && "202".equals(s2Hits.get(0).animeId),
                    "Dandanplay Stage-3 matches exact Season 2 Episode 10 via /search/anime ->"
                            + " /bangumi/202");

            // Check ALL-404 broken reverse-proxy token propagates HttpStatusException(404)
            DandanplayProvider brokenProvider =
                    new DandanplayProvider(base + "/wrong_token", "", "", 2, 0L);
            int thrownStatus = 0;
            try {
                brokenProvider.matchOrSearch(
                        new DanmuProvider.MatchQuery("校园剧集", "第1集", 1, 2400L),
                        new DanmuProvider.CancellationToken());
            } catch (DanmuProvider.HttpStatusException hse) {
                thrownStatus = hse.statusCode;
            }
            check(
                    thrownStatus == 404,
                    "Dandanplay matchOrSearch propagates HttpStatusException(404) when all 3"
                            + " endpoints return 404 (actual="
                            + thrownStatus
                            + ")");

            // Check valid custom server returning 200 {"animes":[]} returns empty list cleanly
            // without 404
            DandanplayProvider emptyProvider =
                    new DandanplayProvider(base + "/empty_server", "", "", 2, 0L);
            boolean emptyClean = false;
            try {
                List<DanmuProvider.Candidate> zeroHits =
                        emptyProvider.matchOrSearch(
                                new DanmuProvider.MatchQuery("星际测试冷门剧", "第1集", 1, 2400L),
                                new DanmuProvider.CancellationToken());
                emptyClean = zeroHits != null && zeroHits.isEmpty();
            } catch (Throwable err) {
                emptyClean = false;
            }
            check(
                    emptyClean,
                    "Dandanplay matchOrSearch returns empty list without HTTP 404 when"
                            + " /search/anime returns 200 {\"animes\":[]}");
        } finally {
            server.stop(0);
        }
    }

    // -------------------------------------------------------------------------
    // 2. TMDB High-Res Textless Poster, Aspect Ratio, FilePath & Proxy/Key Checks
    // -------------------------------------------------------------------------

    private static void testTmdbTextlessPosterResolutionAndPathGuards() throws Exception {
        // 2a. Genuine High-Res Textless (2000x3000, iso_639_1: null) beats 2000x3000 zh poster
        JSONObject hdTextlessDetail =
                new JSONObject()
                        .put("id", 9001)
                        .put("name", "星际测试")
                        .put(
                                "images",
                                new JSONObject()
                                        .put(
                                                "posters",
                                                new JSONArray()
                                                        .put(
                                                                new JSONObject()
                                                                        .put(
                                                                                "file_path",
                                                                                "/zh_hd_poster.jpg")
                                                                        .put("width", 2000)
                                                                        .put("height", 3000)
                                                                        .put("iso_639_1", "zh")
                                                                        .put("vote_average", 8.5)
                                                                        .put("vote_count", 20))
                                                        .put(
                                                                new JSONObject()
                                                                        .put(
                                                                                "file_path",
                                                                                "/hd_textless_poster.jpg")
                                                                        .put("width", 2000)
                                                                        .put("height", 3000)
                                                                        .put(
                                                                                "iso_639_1",
                                                                                JSONObject.NULL)
                                                                        .put("vote_average", 7.0)
                                                                        .put("vote_count", 5))));
        TvTmdbArtworkClient.ArtworkResult hdRes =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9001", "tv", hdTextlessDetail.toString(), "https://image.tmdb.org");
        check(
                hdRes != null
                        && hdRes.textlessPoster
                        && hdRes.posterUrl.endsWith("/hd_textless_poster.jpg"),
                "TMDB 2000x3000 HD textless poster beats 2000x3000 localized poster");

        // 2b. Tiny 300x450 textless thumbnail vs 2000x3000 Chinese poster
        JSONArray posters300Vs2000 =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("file_path", "/tiny300_textless.jpg")
                                        .put("width", 300)
                                        .put("height", 450)
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", "/crisp2000_zh.jpg")
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", "zh")
                                        .put("vote_average", 8.0)
                                        .put("vote_count", 12));
        JSONObject detail300 =
                new JSONObject()
                        .put("id", 9002)
                        .put("images", new JSONObject().put("posters", posters300Vs2000));
        TvTmdbArtworkClient.ArtworkResult res300 =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9002", "tv", detail300.toString(), "https://image.tmdb.org");
        String sel300 =
                TmdbArtwork.selectBestTextlessOrLocalizedPoster(
                        posters300Vs2000, "", "https://image.tmdb.org");
        check(
                res300 != null && res300.posterUrl.endsWith("/crisp2000_zh.jpg"),
                "TvTmdbArtworkClient rejects 300x450 textless thumbnail in favor of 2000x3000 HD zh"
                        + " poster");
        check(
                sel300.endsWith("/crisp2000_zh.jpg"),
                "TmdbArtwork.selectBestTextlessOrLocalizedPoster rejects 300x450 textless"
                        + " thumbnail");

        // 2c. Adversarial <500px (450x675 blurry DVD thumbnail) textless vs 2000x3000 crisp HD zh
        // poster
        JSONArray posters450Vs2000 =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("file_path", "/blurry450_textless.jpg")
                                        .put("width", 450)
                                        .put("height", 675)
                                        .put("iso_639_1", JSONObject.NULL)
                                        .put("vote_average", 0.0)
                                        .put("vote_count", 0))
                        .put(
                                new JSONObject()
                                        .put("file_path", "/crisp2000_zh.jpg")
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", "zh")
                                        .put("vote_average", 9.0)
                                        .put("vote_count", 30));
        JSONObject detail450 =
                new JSONObject()
                        .put("id", 9003)
                        .put("images", new JSONObject().put("posters", posters450Vs2000));
        TvTmdbArtworkClient.ArtworkResult res450 =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9003", "tv", detail450.toString(), "https://image.tmdb.org");
        String sel450 =
                TmdbArtwork.selectBestTextlessOrLocalizedPoster(
                        posters450Vs2000, "", "https://image.tmdb.org");
        check(
                res450 != null && res450.posterUrl.endsWith("/crisp2000_zh.jpg"),
                "TvTmdbArtworkClient must NOT let <500px (450x675) blurry textless thumbnail beat"
                        + " 2000x3000 HD poster (actual='"
                        + (res450 == null ? "null" : res450.posterUrl)
                        + "')");
        check(
                sel450.endsWith("/crisp2000_zh.jpg"),
                "TmdbArtwork.selectBestTextlessOrLocalizedPoster must NOT let <500px (450x675)"
                        + " blurry textless thumbnail beat 2000x3000 HD poster (actual='"
                        + sel450
                        + "')");

        // 2d. Adversarial 0x0 (missing dimensions) textless entry vs 2000x3000 HD zh poster
        JSONArray posters0x0Vs2000 =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("file_path", "/unknown0x0_textless.jpg")
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", "/crisp2000_zh.jpg")
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", "zh"));
        TvTmdbArtworkClient.ArtworkResult res0x0 =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9004",
                        "tv",
                        new JSONObject()
                                .put("id", 9004)
                                .put("images", new JSONObject().put("posters", posters0x0Vs2000))
                                .toString(),
                        "https://image.tmdb.org");
        String sel0x0 =
                TmdbArtwork.selectBestTextlessOrLocalizedPoster(
                        posters0x0Vs2000, "", "https://image.tmdb.org");
        check(
                res0x0 != null && res0x0.posterUrl.endsWith("/crisp2000_zh.jpg"),
                "TvTmdbArtworkClient must NOT let 0x0 unknown-size textless entry beat 2000x3000 HD"
                        + " poster (actual='"
                        + (res0x0 == null ? "null" : res0x0.posterUrl)
                        + "')");
        check(
                sel0x0.endsWith("/crisp2000_zh.jpg"),
                "TmdbArtwork must NOT let 0x0 unknown-size textless entry beat 2000x3000 HD poster"
                        + " (actual='"
                        + sel0x0
                        + "')");

        // 2e. TvPublicLogoGallery HTML scraper <500px low-res thumbnail guard
        String lowResGalleryHtml =
                "<section class=\"user_images\"><div class=\"results\"><ul class=\"images"
                        + " posters\"><li><div class=\"image_content\"><a class=\"image\""
                        + " href=\"https://image.tmdb.org/t/p/original/tiny300_gallery.jpg\"></a></div><div"
                        + " class=\"info\">300x450</div></li></ul></div></section>";
        Document lowResDoc = Jsoup.parse(lowResGalleryHtml);
        String galleryPicked =
                TvPublicLogoGallery.selectBestGalleryRasterFile(lowResDoc, "posters", false);
        check(
                galleryPicked.isEmpty(),
                "TvPublicLogoGallery.selectBestGalleryRasterFile rejects <500px (300x450) low-res"
                        + " poster thumbnail (actual='"
                        + galleryPicked
                        + "')");

        // 2f. Wrong aspect ratio (1920x1080 landscape in posters), JSONObject.NULL, literal "null",
        // and "../" traversal
        JSONArray malformedPosters =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("file_path", "/landscape_in_posters.jpg")
                                        .put("width", 1920)
                                        .put("height", 1080)
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", JSONObject.NULL)
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", "null")
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", "/../../traversal.jpg")
                                        .put("width", 2000)
                                        .put("height", 3000)
                                        .put("iso_639_1", JSONObject.NULL))
                        .put(
                                new JSONObject()
                                        .put("file_path", "/valid_portrait.jpg")
                                        .put("width", 1400)
                                        .put("height", 2100)
                                        .put("iso_639_1", "zh"));
        TvTmdbArtworkClient.ArtworkResult malRes =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9005",
                        "movie",
                        new JSONObject()
                                .put("id", 9005)
                                .put("images", new JSONObject().put("posters", malformedPosters))
                                .toString(),
                        "https://image.tmdb.org");
        String malSel =
                TmdbArtwork.selectBestTextlessOrLocalizedPoster(
                        malformedPosters, "null", "https://image.tmdb.org");
        check(
                malSel.endsWith("/valid_portrait.jpg"),
                "TmdbArtwork skips 1920x1080 landscape, JSONObject.NULL, literal 'null', and"
                        + " traversal file_paths");
        check(
                malRes != null && malRes.posterUrl.endsWith("/valid_portrait.jpg"),
                "TvTmdbArtworkClient skips 1920x1080 landscape, JSONObject.NULL, literal 'null',"
                        + " and traversal file_paths (actual='"
                        + (malRes == null ? "null" : malRes.posterUrl)
                        + "')");

        // 2g. Missing leading '/' in file_path must never produce corrupted
        // ".../t/p/w780no_slash.jpg"
        JSONArray noSlashPosters =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("file_path", "no_slash_poster.jpg")
                                        .put("width", 1400)
                                        .put("height", 2100)
                                        .put("iso_639_1", JSONObject.NULL));
        TvTmdbArtworkClient.ArtworkResult noSlashRes =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9006",
                        "movie",
                        new JSONObject()
                                .put("id", 9006)
                                .put("images", new JSONObject().put("posters", noSlashPosters))
                                .toString(),
                        "https://image.tmdb.org");
        String noSlashUrl = noSlashRes == null ? "" : noSlashRes.posterUrl;
        check(
                noSlashUrl.isEmpty()
                        || "https://image.tmdb.org/t/p/w780/no_slash_poster.jpg".equals(noSlashUrl),
                "TvTmdbArtworkClient rejects or slash-normalizes file_path missing leading '/'"
                        + " without emitting '/t/p/w780no_slash_poster.jpg' (actual='"
                        + noSlashUrl
                        + "')");
    }

    private static void testTmdbProxyNormalizationAndApiKeySanitization() {
        check(
                "".equals(TvTmdbArtworkClient.normalizeProxyBase("javascript:alert(1)")),
                "TvTmdbArtworkClient.normalizeProxyBase rejects 'javascript:alert(1)'");
        check(
                "".equals(TvTmdbArtworkClient.normalizeProxyBase("javascript:8080"))
                        && ""
                                .equals(
                                        TvTmdbArtworkClient.normalizeProxyBase(
                                                "mailto:admin@proxy.example")),
                "TvTmdbArtworkClient.normalizeProxyBase rejects opaque non-HTTP schemes"
                        + " ('javascript:8080', 'mailto:...') (actual js='"
                        + TvTmdbArtworkClient.normalizeProxyBase("javascript:8080")
                        + "', mailto='"
                        + TvTmdbArtworkClient.normalizeProxyBase("mailto:admin@proxy.example")
                        + "')");

        String credProxyInput = "http://" + "user:pass@proxy.example/3";
        String credProxyNorm = TvTmdbArtworkClient.normalizeProxyBase(credProxyInput);
        check(
                (credProxyNorm.isEmpty() || "http://proxy.example".equals(credProxyNorm))
                        && !credProxyNorm.contains("user:pass")
                        && !credProxyNorm.endsWith("/3"),
                "TvTmdbArtworkClient.normalizeProxyBase strips/rejects embedded user:pass"
                        + " credentials and '/3' suffix (actual='"
                        + credProxyNorm
                        + "')");

        // Quoted v3 32-hex API key
        String v3Quoted = "\"0123456789abcdef0123456789abcdef\"";
        String v3Clean = TvTmdbArtworkClient.sanitizeApiKey(v3Quoted);
        check(
                "0123456789abcdef0123456789abcdef".equals(v3Clean)
                        && !TvTmdbArtworkClient.isBearerToken(v3Clean),
                "TvTmdbArtworkClient.sanitizeApiKey unquotes v3 32-hex key cleanly");

        // Unquoted v4 JWT Read Access Token
        String jwtToken =
                "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiJ0bWRiX3R2X3Rlc3QiLCJzdWIiOiIxIn0.sig_AbC-123_xyz";
        String v4Clean = TvTmdbArtworkClient.sanitizeApiKey("Bearer " + jwtToken);
        check(
                jwtToken.equals(v4Clean) && TvTmdbArtworkClient.isBearerToken(v4Clean),
                "TvTmdbArtworkClient.sanitizeApiKey preserves v4 JWT dots, underscores, and"
                        + " hyphens");

        // Adversarial: "Bearer \"eyJ...\"" (quoted token after Bearer / api_key= prefix)
        String bearerInnerQuoted = "Bearer \"" + jwtToken + "\"";
        String bearerInnerClean = TvTmdbArtworkClient.sanitizeApiKey(bearerInnerQuoted);
        check(
                jwtToken.equals(bearerInnerClean),
                "TvTmdbArtworkClient.sanitizeApiKey strips quotes around token after 'Bearer '"
                        + " prefix (actual='"
                        + bearerInnerClean
                        + "')");

        String apiKeyParamQuoted = "api_key=\"0123456789abcdef0123456789abcdef\"";
        String apiKeyParamClean = TvTmdbArtworkClient.sanitizeApiKey(apiKeyParamQuoted);
        check(
                "0123456789abcdef0123456789abcdef".equals(apiKeyParamClean),
                "TvTmdbArtworkClient.sanitizeApiKey strips quotes after 'api_key=' prefix (actual='"
                        + apiKeyParamClean
                        + "')");

        // Adversarial: CRLF injection in API key / token
        String crlfKey = TvTmdbArtworkClient.sanitizeApiKey(jwtToken + "\r\nX-Injected: evil");
        check(
                !crlfKey.contains("\r") && !crlfKey.contains("\n"),
                "TvTmdbArtworkClient.sanitizeApiKey strips or rejects CR/LF characters");
    }

    // -------------------------------------------------------------------------
    // 3. GitHub Issues Adversarial Checks (#378, #364, #323, #318, #315)
    // -------------------------------------------------------------------------

    private static void testIssue378And364VideoIdPlaceholderGuards() {
        String[] validIds = new String[] {"2", "15", "10086", "vod_9981"};
        for (int i = 0; i < validIds.length; i++) {
            String id = validIds[i];
            check(
                    !SeriesScrapeStore.isGenericPlaceholderVideoId(id)
                            && ("item:cms_site::" + id)
                                    .equals(SeriesScrapeStore.primaryKey("cms_site", id)),
                    "Issue #378 SeriesScrapeStore accepts legitimate CMS ID '" + id + "'");

            Cms.Video v = new Cms.Video();
            v.id = id;
            v.title = "校园剧集";
            Cms.Episode ep = new Cms.Episode();
            ep.name = "第01集";
            check(
                    !VideoSkipStore.isGenericPlaceholderVideoId(id)
                            && id.equals(VideoSkipStore.videoKeyFrom(v, ep)),
                    "Issue #364 VideoSkipStore preserves legitimate numeric CMS ID '" + id + "'");
        }

        String[] placeholders =
                new String[] {
                    "0",
                    "1",
                    "vod",
                    "detail",
                    "play",
                    "video",
                    "default",
                    "null",
                    "undefined",
                    " NULL ",
                    "Detail",
                    "",
                    null
                };
        for (int i = 0; i < placeholders.length; i++) {
            String bad = placeholders[i];
            check(
                    SeriesScrapeStore.isGenericPlaceholderVideoId(bad)
                            && "".equals(SeriesScrapeStore.primaryKey("cms_site", bad)),
                    "Issue #378 SeriesScrapeStore rejects placeholder videoId '" + bad + "'");

            Cms.Video v = new Cms.Video();
            v.id = bad;
            v.title = "星际测试";
            Cms.Episode ep = new Cms.Episode();
            ep.name = "第01集";
            check(
                    "星际测试".equals(VideoSkipStore.videoKeyFrom(v, ep)),
                    "Issue #364 VideoSkipStore falls back to series title for placeholder videoId '"
                            + bad
                            + "'");
        }
    }

    private static void testIssue323LiveCustomUserAgentInjectionAndParsing() throws Exception {
        // 323a. CRLF header injection stripped
        String crlfLive = "https://live.example/a.m3u|User-Agent=APTV/1.0\r\nX-Injected: evil";
        String[] splitCrlf = LiveQualityPolicy.splitLiveUrlAndInlineUa(crlfLive);
        check(
                "https://live.example/a.m3u".equals(splitCrlf[0])
                        && !splitCrlf[1].isEmpty()
                        && !splitCrlf[1].contains("\r")
                        && !splitCrlf[1].contains("\n"),
                "Issue #323 splitLiveUrlAndInlineUa strips CRLF from inline User-Agent");

        // 323b. Empty inline UA degrades cleanly to default Cms.USER_AGENT
        String[] splitEmptyUa =
                LiveQualityPolicy.splitLiveUrlAndInlineUa("https://live.example/a.m3u|User-Agent=");
        check(
                "https://live.example/a.m3u".equals(splitEmptyUa[0]) && "".equals(splitEmptyUa[1]),
                "Issue #323 empty '|User-Agent=' parses to empty custom UA");

        String encodedJson =
                LiveQualityPolicy.encodeCustomSources(
                        Arrays.asList(
                                new LiveQualityPolicy.CustomLiveSource(
                                        "测试源A", splitEmptyUa[0], splitEmptyUa[1]),
                                new LiveQualityPolicy.CustomLiveSource(
                                        "测试源B",
                                        "https://live.example/b.m3u",
                                        "APTV/1.4\r\nX-Evil: 1")));
        List<LiveQualityPolicy.CustomLiveSource> decoded =
                LiveQualityPolicy.parseCustomSources(encodedJson, "", "");
        List<LiveCatalog.Source> catalogSources =
                LiveCatalog.sourcesFor("", "", encodedJson, "", "");
        check(
                decoded.size() == 2
                        && Cms.USER_AGENT.equals(catalogSources.get(0).headers.get("User-Agent"))
                        && !catalogSources.get(1).headers.get("User-Agent").contains("\r")
                        && !catalogSources.get(1).headers.get("User-Agent").contains("\n"),
                "Issue #323 LiveCatalog falls back to default UA for empty custom UA and sanitizes"
                        + " persisted UA");

        // 323c. Adversarial: Standard browser / Android User-Agent containing semicolons ';'
        String mozillaUa = "Mozilla/5.0 (Linux; Android 12; TV) AppleWebKit/537.36";
        String[] splitSemi =
                LiveQualityPolicy.splitLiveUrlAndInlineUa(
                        "https://live.example/a.m3u|User-Agent=" + mozillaUa);
        check(
                "https://live.example/a.m3u".equals(splitSemi[0]) && mozillaUa.equals(splitSemi[1]),
                "Issue #323 splitLiveUrlAndInlineUa preserves semicolons inside standard User-Agent"
                        + " (actual='"
                        + splitSemi[1]
                        + "')");

        // 323d. Adversarial: Documented '#ua=TiviMate/4.7.0' inline syntax from
        // splitLiveUrlAndInlineUa Javadoc
        String[] splitHashUa =
                LiveQualityPolicy.splitLiveUrlAndInlineUa(
                        "https://live.example/tv.m3u#ua=TiviMate/4.7.0");
        check(
                "https://live.example/tv.m3u".equals(splitHashUa[0])
                        && "TiviMate/4.7.0".equals(splitHashUa[1]),
                "Issue #323 splitLiveUrlAndInlineUa supports documented '#ua=TiviMate/4.7.0' suffix"
                        + " (actual url='"
                        + splitHashUa[0]
                        + "', ua='"
                        + splitHashUa[1]
                        + "')");

        // 323e. Wire verification against loopback HTTP server
        final AtomicReference<String> wireUa = new AtomicReference<String>("");
        final AtomicBoolean sawInjectedHeader = new AtomicBoolean(false);
        HttpServer liveServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            liveServer.createContext(
                    "/playlist.m3u",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            String ua = ex.getRequestHeaders().getFirst("User-Agent");
                            wireUa.set(ua == null ? "" : ua);
                            if (ex.getRequestHeaders().containsKey("X-Injected")) {
                                sawInjectedHeader.set(true);
                            }
                            String m3u = "#EXTM3U\n#EXTINF:-1,测试频道1\nhttp://127.0.0.1/stream1.ts\n";
                            byte[] body = m3u.getBytes(StandardCharsets.UTF_8);
                            ex.getResponseHeaders()
                                    .set("Content-Type", "audio/x-mpegurl; charset=utf-8");
                            ex.sendResponseHeaders(200, body.length);
                            try (OutputStream os = ex.getResponseBody()) {
                                os.write(body);
                            }
                        }
                    });
            liveServer.start();
            String liveUrl =
                    "http://127.0.0.1:" + liveServer.getAddress().getPort() + "/playlist.m3u";
            String[] splitWire =
                    LiveQualityPolicy.splitLiveUrlAndInlineUa(
                            liveUrl + "|User-Agent=APTV/1.0\r\nX-Injected: evil");
            String wireJson =
                    LiveQualityPolicy.encodeCustomSources(
                            Collections.singletonList(
                                    new LiveQualityPolicy.CustomLiveSource(
                                            "本地测试", splitWire[0], splitWire[1])));
            LiveCatalog.Source src = LiveCatalog.sourcesFor("", "", wireJson, "", "").get(0);
            LiveCatalog.Catalog loaded = LiveCatalog.load(src);
            check(
                    loaded.channelCount() == 1
                            && !sawInjectedHeader.get()
                            && wireUa.get().startsWith("APTV/1.0"),
                    "Issue #323 LiveCatalog wire HTTP fetch sends custom UA and blocks CRLF header"
                            + " injection");
        } finally {
            liveServer.stop(0);
        }
    }

    private static void testIssue318EmbyCustomUserAgentAndAuthHeaderSafety() throws Exception {
        // 318a. CRLF injection in sanitizeEmbyUserAgent & deriveEmbyClientName
        String crlfEmbyUa = "SenPlayer/5.6\r\nAuthorization: evil";
        String cleanEmbyUa = EmbyEngine.sanitizeEmbyUserAgent(crlfEmbyUa);
        String clientName = EmbyEngine.deriveEmbyClientName(crlfEmbyUa);
        check(
                !cleanEmbyUa.contains("\r")
                        && !cleanEmbyUa.contains("\n")
                        && "SenPlayer".equals(clientName),
                "Issue #318 EmbyEngine strips CRLF from custom UA and derives 'SenPlayer'");

        // 318b. Embedded double quotes '"' in custom UA do not break X-Emby-Authorization quoted
        // pairs
        String quotedUa = "My\"Quoted\"Player/3.1";
        String quotedHeader = EmbyEngine.buildEmbyAuthHeader(quotedUa, "marco-tv", "tok_abc");
        check(
                hasValidMediaBrowserQuotedAttributes(quotedHeader),
                "Issue #318 EmbyEngine replaces double quotes in custom UA so X-Emby-Authorization"
                        + " stays well-formed");

        // 318c. Adversarial: Trailing backslash '\' in custom UA must not escape closing quote of
        // Client="..."
        String backslashUa = "CustomPlayer\\/1.0";
        String backslashHeader = EmbyEngine.buildEmbyAuthHeader(backslashUa, "marco-tv", "tok_abc");
        check(
                hasValidMediaBrowserQuotedAttributes(backslashHeader),
                "Issue #318 EmbyEngine must not allow trailing '\\' in UA to escape Client=\"...\""
                        + " closing quote (actual='"
                        + backslashHeader
                        + "')");

        // 318d. Adversarial: CRLF / double quotes in device or server-returned token must not break
        // or inject headers
        String injectedAuthHeader =
                EmbyEngine.buildEmbyAuthHeader(
                        "SenPlayer/5.6", "tv\"dev\r\nX-Injected: 1", "tok\"val\r\nX-Injected: 2");
        check(
                !injectedAuthHeader.contains("\r")
                        && !injectedAuthHeader.contains("\n")
                        && hasValidMediaBrowserQuotedAttributes(injectedAuthHeader),
                "Issue #318 EmbyEngine.buildEmbyAuthHeader sanitizes device and token against CRLF"
                        + " and quote breakout (actual='"
                        + injectedAuthHeader
                        + "')");

        // 318e. Wire verification of loginWithOptionalUserAgent over loopback HTTP server
        final AtomicReference<String> wireEmbyUa = new AtomicReference<String>("");
        final AtomicReference<String> wireEmbyAuth = new AtomicReference<String>("");
        final AtomicBoolean sawEmbyInjected = new AtomicBoolean(false);
        HttpServer embyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            embyServer.createContext(
                    "/emby/Users/AuthenticateByName",
                    new HttpHandler() {
                        @Override
                        public void handle(HttpExchange ex) throws IOException {
                            wireEmbyUa.set(ex.getRequestHeaders().getFirst("User-Agent"));
                            wireEmbyAuth.set(
                                    ex.getRequestHeaders().getFirst("X-Emby-Authorization"));
                            for (Map.Entry<String, List<String>> e :
                                    ex.getRequestHeaders().entrySet()) {
                                if ("X-Injected".equalsIgnoreCase(e.getKey())) {
                                    sawEmbyInjected.set(true);
                                }
                            }
                            sendJson(
                                    ex,
                                    200,
                                    "{\"AccessToken\":\"emby_tok_123\",\"User\":{\"Id\":\"user_01\"}}");
                        }
                    });
            embyServer.start();
            String embyAddr = "http://127.0.0.1:" + embyServer.getAddress().getPort() + "/emby";
            JSONObject sess =
                    EmbyEngine.loginWithOptionalUserAgent(
                            embyAddr,
                            "tester",
                            "pw",
                            "marco-tv",
                            "SenPlayer/5.6\r\nX-Injected: evil");
            check(
                    !sawEmbyInjected.get()
                            && wireEmbyUa.get() != null
                            && wireEmbyUa.get().startsWith("SenPlayer/5.6")
                            && wireEmbyAuth.get() != null
                            && wireEmbyAuth.get().contains("Client=\"SenPlayer\"")
                            && !sess.optString("userAgent", "").contains("\r")
                            && !sess.optString("userAgent", "").contains("\n"),
                    "Issue #318 EmbyEngine.loginWithOptionalUserAgent sends sanitized UA and"
                            + " Client=\"SenPlayer\" on wire");
        } finally {
            embyServer.stop(0);
        }
    }

    /**
     * Verifies RFC 7230 MediaBrowser attribute formatting: no CR/LF, even unescaped quote count (10
     * quotes with Token, 8 without), and no {@code \"} escaping an attribute closing delimiter.
     */
    private static boolean hasValidMediaBrowserQuotedAttributes(String header) {
        if (header == null
                || !header.startsWith("MediaBrowser ")
                || header.indexOf('\r') >= 0
                || header.indexOf('\n') >= 0) {
            return false;
        }
        int quotes = 0;
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (c == '"') {
                if (i > 0 && header.charAt(i - 1) == '\\') {
                    return false;
                }
                quotes++;
            }
        }
        boolean hasToken = header.contains("Token=\"");
        return quotes == (hasToken ? 10 : 8);
    }

    private static void testIssue315PluginDialogStylerContrastAndBackgroundGuards() {
        check(
                !PluginDialogStyler.isLightOpaqueBackground(null),
                "Issue #315 isLightOpaqueBackground(null) returns false safely");
        check(
                !PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0x00FFFFFF)),
                "Issue #315 transparent white 0x00FFFFFF is NOT treated as opaque light"
                        + " background");
        check(
                !PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0x33FFFFFF)),
                "Issue #315 dark-glass translucent pill 0x33FFFFFF (alpha 51 < 140) is preserved");
        check(
                !PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0x8BFFFFFF)),
                "Issue #315 boundary alpha 0x8BFFFFFF (alpha 139 < 140) is preserved");
        check(
                PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0xFFFFFFFF))
                        && PluginDialogStyler.isLightOpaqueBackground(
                                new ColorDrawable(0xFFF2F2F7)),
                "Issue #315 opaque white / light gray ColorDrawable is detected as light opaque"
                        + " background");
        check(
                !PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0xFF1C1C24)),
                "Issue #315 opaque dark surface 0xFF1C1C24 is NOT treated as light background");

        GradientDrawable uncoloredGd = new GradientDrawable();
        GradientDrawable glassPillGd = new GradientDrawable();
        glassPillGd.setColor(0x33FFFFFF);
        GradientDrawable opaqueWhiteGd = new GradientDrawable();
        opaqueWhiteGd.setColor(0xFFFFFFFF);
        check(
                !PluginDialogStyler.isLightOpaqueBackground(uncoloredGd)
                        && !PluginDialogStyler.isLightOpaqueBackground(glassPillGd)
                        && PluginDialogStyler.isLightOpaqueBackground(opaqueWhiteGd),
                "Issue #315 GradientDrawable preserves uncolored and 0x33FFFFFF glass pill while"
                        + " detecting 0xFFFFFFFF");

        // Adversarial: multi-stop highlight-to-transparent sheen gradient on dark glass
        GradientDrawable topSheenScrim =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0xCCFFFFFF, 0x00FFFFFF});
        check(
                !PluginDialogStyler.isLightOpaqueBackground(topSheenScrim),
                "Issue #315 multi-stop sheen gradient [0xCCFFFFFF -> 0x00FFFFFF] must NOT be"
                        + " stripped as solid light background");

        // Text contrast checks
        check(
                !PluginDialogStyler.isDarkOrLowContrastTextOnDarkGlass(0x00000000)
                        && !PluginDialogStyler.isDarkOrLowContrastTextOnDarkGlass(0x50000000)
                        && PluginDialogStyler.isDarkOrLowContrastTextOnDarkGlass(0xFF222222)
                        && !PluginDialogStyler.isDarkOrLowContrastTextOnDarkGlass(0xFFF5F5F7),
                "Issue #315 isDarkOrLowContrastTextOnDarkGlass upgrades dark text while preserving"
                        + " light and faint text");
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
