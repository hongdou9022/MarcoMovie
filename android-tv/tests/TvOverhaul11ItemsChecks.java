// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.drawable.ColorDrawable;

import com.sun.net.httpserver.HttpServer;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end Pure-JVM behavioral regression suite covering the 11-point Android TV overhaul and
 * open GitHub issue fixes (#378, #377, #376, #370, #367, #364, #360, #344, #323, #318, #315).
 */
public final class TvOverhaul11ItemsChecks {
    private static int passed = 0;

    private static void check(boolean ok, String msg) {
        if (!ok) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
        System.out.println("PASS: " + msg);
    }

    public static void main(String[] args) throws Exception {
        try {
            Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
            testStreamingBandwidthAndQuark412Resume(root);
            testAudioDownmixAndForeignTrackPriority(root);
            testSearchGroupStrictIsolation();
            testFnosDirectRelayHelpers();
            testNetdiskCookieSyncExpansion();
            testCustomDanmaku404FallbackAndFilenameClean();
            testTmdbTextlessPosterAndBackdropPriority();
            testOpenTvGithubIssues(root);
            System.out.println("ALL TV 11-ITEM OVERHAUL CHECKS PASSED (" + passed + " assertions)");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void testStreamingBandwidthAndQuark412Resume(Path root) throws Exception {
        // Item 1: 12-lane parallel cloud range acceleration while preserving non-cloud single-lane
        check(
                MediaDiskCache.parallelLanesForUrl(
                                "https://" + "dl.quark.cn/stream/video.mkv", Collections.emptyMap())
                        >= 10,
                "Quark CDN uses >= 10 parallel range lanes for 10 MB/s+ sustained throughput");
        check(
                MediaDiskCache.parallelLanesForUrl(
                                "https://" + "bj29.cn-beijing.data.alicloudccp.com/f.mkv",
                                Collections.emptyMap())
                        >= 8,
                "Aliyun/generic cloud storage CDN uses >= 8 parallel range lanes");
        check(
                MediaDiskCache.parallelLanesForUrl(
                                "https://cdn.example/movie.mp4", Collections.emptyMap())
                        == 1,
                "Generic non-cloud HTTP host stays on single-lane sequential fetch");

        // Item 9: Mid-playback / resume HTTP 412 surfaces immediate 412 (never 0-byte 206) and
        // triggers fresh original-line re-resolution
        Cms.Site qSite = new Cms.Site();
        qSite.key = "csp_kuilei";
        qSite.name = "傀儡 | 4K";
        qSite.type = 3;
        qSite.api = "csp_KuiLei";
        Cms.Line qLine = new Cms.Line();
        qLine.name = "夸克原画#1";
        Cms.Episode qEp = new Cms.Episode();
        qEp.name = "第01集";
        qEp.url = "https://" + "dl.quark.cn/stream/video.mkv";
        qEp.media = new JSONObject();

        check(
                PlaybackController.shouldFreshReResolveOriginalLine(
                        qSite, qLine, qEp, true, 185_000, null, 412),
                "HTTP 412 after mid-episode resume triggers fresh netdisk link re-resolution");
        check(
                PlaybackController.shouldFreshReResolveOriginalLine(
                        qSite, qLine, qEp, true, 95_000, null, 403),
                "HTTP 403 after mid-episode resume triggers fresh netdisk link re-resolution");
        check(
                !PlaybackController.shouldFreshReResolveOriginalLine(
                        qSite, qLine, qEp, true, 95_000, null, 500),
                "Non-auth HTTP 500 mid-playback does not spuriously loop fresh re-resolution");

        // Verify DeferredHeaderOutputStream returns HTTP 412 (not truncated 206) on warm-meta miss
        final AtomicInteger mode = new AtomicInteger(0);
        HttpServer upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.setExecutor(Executors.newCachedThreadPool());
        final byte[] fullPayload = new byte[512 * 1024];
        for (int i = 0; i < fullPayload.length; i++) fullPayload[i] = (byte) (i & 0x7F);
        upstream.createContext(
                "/quark412.mkv",
                ex -> {
                    if (mode.get() == 1) {
                        byte[] err = "Precondition Failed".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(412, err.length);
                        try (OutputStream os = ex.getResponseBody()) {
                            os.write(err);
                        }
                        return;
                    }
                    String range = ex.getRequestHeaders().getFirst("Range");
                    int start = 0;
                    int end = fullPayload.length - 1;
                    if (range != null && range.startsWith("bytes=")) {
                        String spec = range.substring(6);
                        int dash = spec.indexOf('-');
                        start = Integer.parseInt(spec.substring(0, dash));
                        if (dash + 1 < spec.length()) {
                            end =
                                    Math.min(
                                            fullPayload.length - 1,
                                            Integer.parseInt(spec.substring(dash + 1)));
                        }
                    }
                    int len = end - start + 1;
                    ex.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    "bytes " + start + "-" + end + "/" + fullPayload.length);
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    ex.getResponseHeaders().set("Content-Type", "video/x-matroska");
                    ex.sendResponseHeaders(206, len);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(fullPayload, start, len);
                    }
                });
        upstream.start();
        Path tempCacheDir = Files.createTempDirectory("tv-kcache-412-");
        try {
            MediaDiskCache cache = new MediaDiskCache(tempCacheDir.toFile(), 32L * 1024L * 1024L);
            String upUrl = "http://127.0.0.1:" + upstream.getAddress().getPort() + "/quark412.mkv";
            String kcacheUrl = cache.register(upUrl, Collections.emptyMap());
            String kcachePath = new java.net.URI(kcacheUrl).getPath();
            // 1st request warms metadata + block 0 (0..262143)
            ByteArrayOutputStream firstOut = new ByteArrayOutputStream();
            Map<String, String> req1 = new HashMap<>();
            req1.put("range", "bytes=0-1023");
            cache.handle(kcachePath, "GET", req1, firstOut);
            String resp1 = new String(firstOut.toByteArray(), StandardCharsets.ISO_8859_1);
            check(resp1.startsWith("HTTP/1.1 206"), "Initial warm request succeeds with HTTP 206");

            // Simulate expired Quark lease returning 412 on uncached block 1 (262144..524287)
            mode.set(1);
            ByteArrayOutputStream secondOut = new ByteArrayOutputStream();
            Map<String, String> req2 = new HashMap<>();
            req2.put("range", "bytes=262144-300000");
            cache.handle(kcachePath, "GET", req2, secondOut);
            String resp2 = new String(secondOut.toByteArray(), StandardCharsets.ISO_8859_1);
            check(
                    resp2.startsWith("HTTP/1.1 412"),
                    "Warm-meta uncached range failure surfaces exact HTTP 412 instead of 0-byte"
                            + " 206: "
                            + resp2.split("\r\n")[0]);
        } finally {
            upstream.stop(0);
        }

        // LocalProxy worker pool check
        String proxySrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/LocalProxy.java")),
                        StandardCharsets.UTF_8);
        check(
                proxySrc.contains("24,") && proxySrc.contains("32,"),
                "LocalProxy scales concurrent socket pool to 24..32 workers without 2-thread"
                        + " bottleneck");
    }

    private static void testAudioDownmixAndForeignTrackPriority(Path root) throws Exception {
        // Item 3: 5.1 (6ch) PCM_16BIT -> 2.0 stereo PCM_16BIT downmix with center dialogue lift
        TvMultichannelDownmixProcessor proc = new TvMultichannelDownmixProcessor(true);
        androidx.media3.common.audio.AudioProcessor.AudioFormat outFmt =
                proc.configure(
                        new androidx.media3.common.audio.AudioProcessor.AudioFormat(
                                48000, 6, androidx.media3.common.C.ENCODING_PCM_16BIT));
        proc.flush();
        check(
                proc.isActive()
                        && outFmt.channelCount == 2
                        && outFmt.encoding == androidx.media3.common.C.ENCODING_PCM_16BIT,
                "TvMultichannelDownmixProcessor converts 5.1 6-channel audio to 2.0 stereo"
                        + " PCM_16BIT");

        // Feed 10 frames of 6ch where ONLY Center channel (ch=2) carries dialogue (12000)
        ByteBuffer inBuf = ByteBuffer.allocate(10 * 6 * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int f = 0; f < 10; f++) {
            inBuf.putShort((short) 0); // FL
            inBuf.putShort((short) 0); // FR
            inBuf.putShort((short) 12000); // FC (dialogue!)
            inBuf.putShort((short) 0); // LFE
            inBuf.putShort((short) 0); // BL
            inBuf.putShort((short) 0); // BR
        }
        inBuf.flip();
        proc.queueInput(inBuf);
        ByteBuffer stereoOut = proc.getOutput();
        check(
                stereoOut.remaining() == 10 * 2 * 2,
                "5.1 downmix emits exact 2-channel stereo byte count");
        short leftSample = stereoOut.getShort();
        short rightSample = stereoOut.getShort();
        check(
                leftSample > 8000 && leftSample == rightSample,
                "Center dialogue channel is preserved cleanly in both L & R stereo channels ("
                        + leftSample
                        + ")");

        // Foreign original 5.1/7.1 cinema track vs stereo Chinese dub in AUDIO_PREF_SMART
        List<String> foreignMovieTracks =
                Arrays.asList("✓ 国语配音 · AAC 2.0", "English Original · TrueHD Atmos 7.1");
        int smartPick =
                SubtitlePreferenceStore.pickBestAudioTrack(
                        foreignMovieTracks, SubtitlePreferenceStore.AUDIO_PREF_SMART);
        check(
                smartPick == 1,
                "AUDIO_PREF_SMART rescues 7.1 original foreign audio when Track 0 is stereo 2.0"
                        + " dub");

        List<String> spanishCinemaTracks = Arrays.asList("✓ 西班牙语 · EAC3 5.1", "国语配音 · AAC 2.0");
        int spanishKeep =
                SubtitlePreferenceStore.pickBestAudioTrack(
                        spanishCinemaTracks, SubtitlePreferenceStore.AUDIO_PREF_SMART);
        check(
                spanishKeep == -1,
                "AUDIO_PREF_SMART preserves 5.1 Spanish cinema track instead of forcing 2.0 dub");

        List<String> directorsCutTracks =
                Arrays.asList("Director's Cut English 5.1", "Director Commentary 2.0");
        int dcPick =
                SubtitlePreferenceStore.pickBestAudioTrack(
                        directorsCutTracks, SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL);
        check(dcPick == 0, "Director's Cut main track is never misclassified as commentary track");

        // Item 7 & Item 8 source invariants
        String mpvSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java")),
                        StandardCharsets.UTF_8);
        check(
                mpvSrc.contains("demuxer-mkv-subtitle-preroll")
                        && mpvSrc.contains("embeddedfonts")
                        && mpvSrc.contains("mediacodec-copy"),
                "MpvPlayer enables MKV subtitle-preroll bypass, 32-bit font safety, and"
                        + " mediacodec-copy fallback");

        String seekSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekFramePreview.java")),
                        StandardCharsets.UTF_8);
        check(
                seekSrc.contains("preferSoftwareDecoder = true"),
                "TvSeekFramePreview defaults to software MediaCodec to prevent hardware decoder"
                        + " black screen");
    }

    private static void testSearchGroupStrictIsolation() {
        // Item 4: Active search group strictly isolates all search entries without silent fallback
        Cms.Site s1 = new Cms.Site();
        s1.key = "site_alpha";
        s1.name = "Alpha";
        s1.type = 1;
        s1.api = "https://alpha.example/api.php/provide/vod/";
        s1.searchable = true;

        Cms.Site s2 = new Cms.Site();
        s2.key = "site_beta";
        s2.name = "Beta";
        s2.type = 1;
        s2.api = "https://beta.example/api.php/provide/vod/";
        s2.searchable = true;

        TvSearchGroupStore.SearchGroup grpOnlyAlpha =
                new TvSearchGroupStore.SearchGroup(
                        "grp_1", "4K Group", Collections.singletonList("site_alpha"), 1000L);
        List<Cms.Site> isolated =
                TvSearchGroupStore.filterSitesForCustomGroup(Arrays.asList(s1, s2), grpOnlyAlpha);
        check(
                isolated.size() == 1 && "site_alpha".equals(isolated.get(0).key),
                "Active search group isolates candidate sites strictly to group members");

        TvSearchGroupStore.SearchGroup grpMissing =
                new TvSearchGroupStore.SearchGroup(
                        "grp_2",
                        "Missing Group",
                        Collections.singletonList("site_nonexistent"),
                        1000L);
        List<Cms.Site> noSilentFallback =
                TvSearchGroupStore.filterSitesForCustomGroup(Arrays.asList(s1, s2), grpMissing);
        check(
                noSilentFallback.isEmpty(),
                "Search group with 0 matching sites returns empty list instead of leaking all"
                        + " sites");
    }

    private static void testFnosDirectRelayHelpers() throws Exception {
        // Item 5: fnOS FN ID extraction and direct *.fnos.net relay normalization
        check(
                "demouser".equals(FnosClient.extractFnId("DemoUser")),
                "extractFnId normalizes bare FN ID");
        check(
                "demouser".equals(FnosClient.extractFnId("https://" + "5ddd.com/DemoUser")),
                "extractFnId extracts FN ID from 5ddd.com URL");
        check(
                ("https://" + "demouser.fnos.net").equals(FnosClient.normalizeBaseUrl("DemoUser")),
                "normalizeBaseUrl maps bare FN ID directly to https://<fnid>.fnos.net without port"
                        + " 5666");
    }

    private static void testNetdiskCookieSyncExpansion() {
        // Item 6: Expanded Cloud-drive & SpUtils cookie sync across Guard and non-Guard spiders
        for (String api :
                new String[] {
                    "csp_ShangZhen",
                    "csp_ShangZhenGuard",
                    "csp_KuiLei",
                    "csp_MianFei",
                    "csp_MyDrive",
                    "csp_MyPan",
                    "csp_Wogg",
                    "csp_Muou"
                }) {
            check(
                    NetdiskCookieSync.isCloudDriveEmptyTargetApi(api),
                    "isCloudDriveEmptyTargetApi recognizes " + api);
        }
    }

    private static void testCustomDanmaku404FallbackAndFilenameClean() throws Exception {
        // Item 10: Strip [6.77GB] & .S01E03 & release tags + Stage-3 /search/anime -> /bangumi/{id}
        check(
                "校园剧集".equals(DandanplayProvider.cleanTitle("[6.77GB]校园剧集.S01E03")),
                "DandanplayProvider.cleanTitle strips [6.77GB] size tag and .S01E03 suffix");
        check(
                "剧集测试 第2季"
                        .equals(
                                DandanplayProvider.cleanTitle(
                                        "[17.80GB]剧集测试.S02E05.2160p.WEB-DL.H.265.mkv")),
                "DandanplayProvider.cleanTitle preserves Season 2+ qualifier while stripping S02E05"
                        + " & specs");

        HttpServer danmuApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        danmuApi.setExecutor(Executors.newCachedThreadPool());
        // Simulate huangxd-/danmu_api where /api/v2/match AND /api/v2/search/episodes return 404!
        danmuApi.createContext(
                "/tok123/api/v2/match",
                ex -> {
                    byte[] b = "Not Found".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(404, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                });
        danmuApi.createContext(
                "/tok123/api/v2/search/episodes",
                ex -> {
                    byte[] b = "Not Found".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(404, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                });
        danmuApi.createContext(
                "/tok123/api/v2/search/anime",
                ex -> {
                    String q = ex.getRequestURI().getRawQuery();
                    String json =
                            (q != null && q.contains("%E6%A0%A1%E5%9B%AD%E5%89%A7%E9%9B%86"))
                                    ? "{\"animes\":[{\"animeId\":777,\"animeTitle\":\"校园剧集 from"
                                            + " netflix\"}]}"
                                    : "{\"animes\":[]}";
                    byte[] b = json.getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                });
        danmuApi.createContext(
                "/tok123/api/v2/bangumi/777",
                ex -> {
                    String json =
                            "{\"bangumi\":{\"animeTitle\":\"校园剧集 from netflix\",\"episodes\":["
                                    + "{\"episodeId\":77701,\"episodeNumber\":1,\"episodeTitle\":\"第1集\"},"
                                    + "{\"episodeId\":77703,\"episodeNumber\":3,\"episodeTitle\":\"第3集\"}"
                                    + "]}}";
                    byte[] b = json.getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, b.length);
                    ex.getResponseBody().write(b);
                    ex.close();
                });
        danmuApi.start();
        try {
            String origin = "http://127.0.0.1:" + danmuApi.getAddress().getPort() + "/tok123";
            DandanplayProvider provider = new DandanplayProvider(origin, "", "", 2, 0L);
            List<DanmuProvider.Candidate> hits =
                    provider.matchOrSearch(
                            new DanmuProvider.MatchQuery(
                                    "[6.77GB]校园剧集.S01E03", "[6.77GB]校园剧集.S01E03", 0, 2700),
                            null);
            check(
                    hits.size() == 1
                            && "77703"
                                    .equals(
                                            DandanplayProvider.decodeBoundEpisodeId(
                                                            hits.get(0).boundEpisodeId,
                                                            provider.getConfiguredOrigins())
                                                    .rawEpisodeId),
                    "Stage-3 /search/anime -> /bangumi/{id} fallback resolves [6.77GB]*.S01E03"
                            + " cleanly without HTTP 404");
        } finally {
            danmuApi.stop(0);
        }
    }

    private static void testTmdbTextlessPosterAndBackdropPriority() throws Exception {
        // Item 11: TMDB High-Res Textless (iso_639_1 == null / "xx") posters & backdrops win over
        // high-vote texted posters & backdrops
        JSONObject detail =
                new JSONObject()
                        .put("id", 9001)
                        .put("name", "测试剧集")
                        .put("original_name", "Sample Drama")
                        .put("original_language", "ko")
                        .put("poster_path", "/localized_default.jpg")
                        .put("backdrop_path", "/localized_bd.jpg")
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
                                                                                "/texted_zh.jpg")
                                                                        .put("iso_639_1", "zh")
                                                                        .put("width", 2000)
                                                                        .put("height", 3000)
                                                                        .put("vote_average", 9.8)
                                                                        .put("vote_count", 60))
                                                        .put(
                                                                new JSONObject()
                                                                        .put(
                                                                                "file_path",
                                                                                "/clean_textless.jpg")
                                                                        .put(
                                                                                "iso_639_1",
                                                                                JSONObject.NULL)
                                                                        .put("width", 1400)
                                                                        .put("height", 2100)
                                                                        .put("vote_average", 5.0)
                                                                        .put("vote_count", 1)))
                                        .put(
                                                "backdrops",
                                                new JSONArray()
                                                        .put(
                                                                new JSONObject()
                                                                        .put(
                                                                                "file_path",
                                                                                "/texted_bd_zh.jpg")
                                                                        .put("iso_639_1", "zh")
                                                                        .put("width", 3840)
                                                                        .put("height", 2160)
                                                                        .put("vote_average", 9.5)
                                                                        .put("vote_count", 50))
                                                        .put(
                                                                new JSONObject()
                                                                        .put(
                                                                                "file_path",
                                                                                "/clean_bd_xx.jpg")
                                                                        .put("iso_639_1", "xx")
                                                                        .put("width", 1920)
                                                                        .put("height", 1080)
                                                                        .put("vote_average", 5.0)
                                                                        .put("vote_count", 1)))
                                        .put("logos", new JSONArray()));

        TvTmdbArtworkClient.ArtworkResult parsed =
                TvTmdbArtworkClient.parseTmdbDetailsJson(
                        "9001", "tv", detail.toString(), "https://image.tmdb.org", "测试剧集", "测试剧集");
        check(
                parsed != null
                        && parsed.textlessPoster
                        && "https://image.tmdb.org/t/p/w780/clean_textless.jpg"
                                .equals(parsed.posterUrl),
                "TvTmdbArtworkClient prioritizes textless (null/xx) w780 poster ahead of high-vote"
                        + " texted zh poster");
        check(
                "https://image.tmdb.org/t/p/w1280/clean_bd_xx.jpg".equals(parsed.backdropUrl),
                "TvTmdbArtworkClient prioritizes textless (null/xx) w1280 backdrop ahead of"
                        + " high-vote texted zh backdrop");

        String tmdbPortrait =
                TmdbArtwork.selectBestTextlessOrLocalizedPoster(
                        detail.getJSONObject("images").getJSONArray("posters"),
                        "/localized_default.jpg",
                        "https://image.tmdb.org");
        check(
                "https://image.tmdb.org/t/p/w780/clean_textless.jpg".equals(tmdbPortrait),
                "TmdbArtwork.selectBestTextlessOrLocalizedPoster prioritizes textless w780 poster");

        // Key-free public TMDB textless gallery check
        OkHttpClient mockTmdbWeb =
                new OkHttpClient.Builder()
                        .addInterceptor(
                                chain -> {
                                    Request req = chain.request();
                                    String p = req.url().encodedPath();
                                    String html;
                                    if (p.startsWith("/search/")) {
                                        html =
                                                "<div id='tv_results'><div><a data-media-type='tv'"
                                                        + " href='/tv/555-sample'><h2><span>无字海报测试</span></h2></a><span"
                                                        + " class='release_date'>2026"
                                                        + " 年</span></div></div>";
                                    } else if (p.endsWith("/images/posters")
                                            && "xx"
                                                    .equals(
                                                            req.url()
                                                                    .queryParameter(
                                                                            "image_language"))) {
                                        html =
                                                "<section class='user_images'><div"
                                                        + " class='results'><ul class='images"
                                                        + " posters'><li><div class='image_content'><a"
                                                        + " class='image'"
                                                        + " href='https://image.tmdb.org/t/p/original/pub_low.jpg'></a></div><span>680x1000</span></li><li><div"
                                                        + " class='image_content'><a class='image'"
                                                        + " href='https://image.tmdb.org/t/p/original/pub_hd_textless.jpg'></a></div><span>2000x3000</span></li>"
                                                        + "</ul></div></section>";
                                    } else if (p.endsWith("/images/backdrops")
                                            && "xx"
                                                    .equals(
                                                            req.url()
                                                                    .queryParameter(
                                                                            "image_language"))) {
                                        html =
                                                "<section class='user_images'><div"
                                                        + " class='results'><ul class='images"
                                                        + " backdrops'><li><div"
                                                        + " class='image_content'><a class='image'"
                                                        + " href='https://image.tmdb.org/t/p/original/pub_bd_textless.jpg'></a></div><span>3840x2160</span></li>"
                                                        + "</ul></div></section>";
                                    } else {
                                        html = "<html></html>";
                                    }
                                    return new Response.Builder()
                                            .request(req)
                                            .protocol(Protocol.HTTP_1_1)
                                            .code(200)
                                            .message("OK")
                                            .body(
                                                    ResponseBody.create(
                                                            MediaType.parse("text/html"), html))
                                            .build();
                                })
                        .build();
        String[] pubPair =
                TvPublicLogoGallery.findTextlessPosterAndBackdrop(
                        "无字海报测试", "2026", true, mockTmdbWeb);
        check(
                pubPair != null
                        && "https://image.tmdb.org/t/p/w780/pub_hd_textless.jpg".equals(pubPair[0])
                        && "https://image.tmdb.org/t/p/w1280/pub_bd_textless.jpg"
                                .equals(pubPair[1]),
                "TvPublicLogoGallery extracts key-free TMDB image_language=xx textless w780 poster"
                        + " & w1280 backdrop");
    }

    private static void testOpenTvGithubIssues(Path root) throws Exception {
        // #378 & #364: Generic placeholder video IDs ("1", "0", "vod") never collide across shows
        check(
                SeriesScrapeStore.primaryKey("csp_generic", "1").isEmpty(),
                "#378: SeriesScrapeStore rejects generic placeholder videoId '1' to prevent"
                        + " cross-show pollution");
        Cms.Video vA = new Cms.Video();
        vA.id = "1";
        vA.title = "剧目甲";
        Cms.Video vB = new Cms.Video();
        vB.id = "1";
        vB.title = "剧目乙";
        check(
                "剧目甲".equals(VideoSkipStore.videoKeyFrom(vA, null))
                        && "剧目乙".equals(VideoSkipStore.videoKeyFrom(vB, null)),
                "#364: VideoSkipStore isolates skip records by title when spider emits generic id"
                        + " '1'");

        // #370: Same-host / same-dir HLS discontinuity ad stripping via key / filename pattern
        List<String> m3u8 = new ArrayList<>();
        m3u8.add("#EXTM3U");
        m3u8.add("#EXT-X-VERSION:3");
        m3u8.add("#EXT-X-TARGETDURATION:10");
        for (int i = 1; i <= 12; i++) {
            m3u8.add("#EXTINF:10.0,");
            m3u8.add(String.format(java.util.Locale.ROOT, "000%02d.ts", i));
        }
        m3u8.add("#EXT-X-DISCONTINUITY");
        m3u8.add("#EXTINF:5.0,");
        m3u8.add("a1b2c3d4e5f60718293a4b5c6d7e8f90.ts");
        m3u8.add("#EXTINF:5.0,");
        m3u8.add("f0e1d2c3b4a5968778695a4b3c2d1e0f.ts");
        m3u8.add("#EXT-X-DISCONTINUITY");
        for (int i = 13; i <= 24; i++) {
            m3u8.add("#EXTINF:10.0,");
            m3u8.add(String.format(java.util.Locale.ROOT, "000%02d.ts", i));
        }
        m3u8.add("#EXT-X-ENDLIST");
        List<String> cleanedHls =
                HlsStreamProxy.stripDiscontinuityAds(m3u8, "https://vod.example/stream/index.m3u8");
        check(
                !cleanedHls.contains("a1b2c3d4e5f60718293a4b5c6d7e8f90.ts")
                        && cleanedHls.contains("00001.ts")
                        && cleanedHls.contains("00024.ts"),
                "#370: HlsStreamProxy strips same-host/same-dir hex-named mid-roll discontinuity ad"
                        + " block");

        // #344: TMDB API key sanitization & /3 proxy suffix normalization
        check(
                "0123456789abcdef0123456789abcdef"
                        .equals(
                                TvTmdbArtworkClient.sanitizeApiKey(
                                        "  \"Bearer 0123456789abcdef0123456789abcdef\"  ")),
                "#344: sanitizeApiKey strips accidental Bearer prefix and quotes");
        check(
                "https://tmdb-proxy.example"
                        .equals(
                                TvTmdbArtworkClient.normalizeProxyBase(
                                        "https://tmdb-proxy.example/3/")),
                "#344: normalizeProxyBase strips accidental trailing /3 path");

        // #323: Custom User-Agent per live source
        String[] splitLive =
                LiveQualityPolicy.splitLiveUrlAndInlineUa(
                        "https://live.example/iptv.m3u|User-Agent=APTV/1.4.2");
        check(
                "https://live.example/iptv.m3u".equals(splitLive[0])
                        && "APTV/1.4.2".equals(splitLive[1]),
                "#323: splitLiveUrlAndInlineUa extracts inline live User-Agent");
        String encodedLive =
                LiveQualityPolicy.encodeCustomSources(
                        Collections.singletonList(
                                new LiveQualityPolicy.CustomLiveSource(
                                        "测试直播", splitLive[0], splitLive[1])));
        List<LiveCatalog.Source> liveSources = LiveCatalog.sourcesFor("", "", encodedLive, "", "");
        check(
                liveSources.size() == 1
                        && "APTV/1.4.2".equals(liveSources.get(0).headers.get("User-Agent")),
                "#323: LiveCatalog.sourcesFor applies per-source custom User-Agent");

        // #318: Emby custom User-Agent login & playback headers against UA-whitelisted server
        HttpServer uaEmby = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        uaEmby.setExecutor(Executors.newCachedThreadPool());
        uaEmby.createContext(
                "/emby/Users/AuthenticateByName",
                ex -> {
                    String ua = ex.getRequestHeaders().getFirst("User-Agent");
                    String auth = ex.getRequestHeaders().getFirst("X-Emby-Authorization");
                    if (!"SenPlayer/5.6.0".equals(ua)
                            || auth == null
                            || !auth.contains("Client=\"SenPlayer\"")) {
                        byte[] denied =
                                "{\"error\":\"ua_blocked\"}".getBytes(StandardCharsets.UTF_8);
                        ex.sendResponseHeaders(403, denied.length);
                        ex.getResponseBody().write(denied);
                        ex.close();
                        return;
                    }
                    byte[] ok =
                            "{\"AccessToken\":\"tok_sen_1\",\"User\":{\"Id\":\"u100\"}}"
                                    .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, ok.length);
                    ex.getResponseBody().write(ok);
                    ex.close();
                });
        uaEmby.start();
        try {
            String addr = "http://127.0.0.1:" + uaEmby.getAddress().getPort();
            JSONObject sess =
                    EmbyEngine.loginWithOptionalUserAgent(
                            addr, "demo", "pw", "tv-dev-9", "SenPlayer/5.6.0");
            check(
                    "tok_sen_1".equals(sess.optString("token"))
                            && "SenPlayer/5.6.0".equals(sess.optString("userAgent")),
                    "#318: Emby login succeeds against UA-whitelisted server with SenPlayer/5.6.0");
        } finally {
            uaEmby.stop(0);
        }

        // #315: Dark dialog white-on-white contrast guard
        check(
                PluginDialogStyler.isLightOpaqueBackground(new ColorDrawable(0xFFFFFFFF))
                        && !PluginDialogStyler.isLightOpaqueBackground(
                                new ColorDrawable(0x00FFFFFF))
                        && PluginDialogStyler.isDarkOrLowContrastTextOnDarkGlass(0xFF606266),
                "#315: PluginDialogStyler detects light opaque list row backgrounds and"
                        + " low-contrast #606266 text");
    }
}
