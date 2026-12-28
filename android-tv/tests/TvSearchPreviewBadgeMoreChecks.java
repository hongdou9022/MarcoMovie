package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * Pure-JVM regression checks for:
 * 1) OK影视-style online search suggestions + PhoneticSearchIndex scj/我是传奇 fix
 * 2) Seek frame preview software single-I-frame fallback, gzip/fMP4/ByteRange HLS, and PTS=-1 fix
 * 3) 6-pack selectable TV media spec badges + Apple TV style TvPlayerMoreSheet
 */
public final class TvSearchPreviewBadgeMoreChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String readSrc(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        checkSearchSuggest(root);
        checkSeekPreviewFixes(root);
        checkBadgePacksAndAppleTvMoreSheet(root);
        checkHardwareCapabilityGating(root);
        checkDetailRedesignAndCloudQrFix(root);
        checkBorderlineOverrideAndMultiRepoCookieSync(root);
        checkSideBranchMpvHistoryAndFastRetry(root);
        checkAdversarialRedTeamFixes(root);
        checkSixItemTvUpgrades(root);
        checkTvSoundbarAndHisenseEarcPassthrough(root);
        System.out.println("ALL PASS (" + checks + " TV checks)");
    }

    private static void checkSearchSuggest(Path root) throws Exception {
        Path assets = root.resolve("android-tv/src/main/assets/search");
        PhoneticSearchIndex master =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        Files.newInputStream(assets.resolve("title-phrases.txt")));
        PhoneticSearchIndex cold = master.newSession(true);

        List<String> scj = cold.suggestTitles("scj", 8, true);
        check(
                !scj.isEmpty() && "三叉戟".equals(scj.get(0)),
                "offline 'scj' ranks 三叉戟 #1 (got " + scj + ")");
        check(!scj.contains("我是传奇"), "offline 'scj' NEVER suggests 我是传奇 (got " + scj + ")");

        List<String> wscq = cold.suggestTitles("wscq", 8, true);
        check(
                !wscq.isEmpty() && "我是传奇".equals(wscq.get(0)),
                "offline 'wscq' still ranks 我是传奇 #1 (got " + wscq + ")");

        // Synthetic dictionary containing ONLY "我是传奇" must never predict it for "scj"
        PhoneticSearchIndex minimal =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        new java.io.ByteArrayInputStream(
                                "我是传奇\n".getBytes(StandardCharsets.UTF_8)));
        check(
                minimal.suggestTitles("scj", 8, true).isEmpty(),
                "index containing only 我是传奇 produces zero hits for 'scj'");
        check(
                !minimal.isStrongTitlePrediction("我是传奇", "scj"),
                "isStrongTitlePrediction rejects 我是传奇 for 'scj'");
        check(
                cold.isStrongTitlePrediction("三叉戟", "scj"),
                "isStrongTitlePrediction accepts 三叉戟 for 'scj'");

        // iQIYI Suggest JSON parsing + SEO spam filtering + deduplication
        String iqiyiJson =
                "{\"code\":\"A00000\",\"data\":["
                        + "{\"aid\":245109301,\"name\":\"三叉戟\",\"cname\":\"电视剧\"},"
                        + "{\"aid\":0,\"name\":\"三叉戟电视剧全集免费\"},"
                        + "{\"aid\":0,\"name\":\"三叉戟免费观看\"},"
                        + "{\"aid\":0,\"name\":\"三叉戟预告\"},"
                        + "{\"aid\":245109302,\"name\":\"三叉戟2\",\"cname\":\"电视剧\"},"
                        + "{\"aid\":245109303,\"name\":\"《三叉戟》\",\"cname\":\"电视剧\"},"
                        + "{\"aid\":245109304,\"name\":\"锁春记\",\"cname\":\"电视剧\"},"
                        + "{\"aid\":245109305,\"name\":\"三城记\",\"cname\":\"电影\"}"
                        + "]}";
        List<String> parsed = TvOnlineSuggest.parseIqiyiSuggestJson(iqiyiJson, "scj", cold, 8);
        check(
                parsed.equals(Arrays.asList("三叉戟", "三叉戟2", "锁春记", "三城记")),
                "TvOnlineSuggest strips SEO noise/trailers, dedupes brackets, keeps exact order (got "
                        + parsed
                        + ")");

        // Merging online + curated local alias
        List<String> mergedAlias =
                TvOnlineSuggest.mergeSuggestions(
                        Arrays.asList("超级战队"), Arrays.asList("肖申克的救赎"), "cj1995", cold, 8);
        check(
                mergedAlias.contains("肖申克的救赎"),
                "mergeSuggestions preserves local curated hits alongside online results (got "
                        + mergedAlias
                        + ")");

        List<String> mergedScj =
                TvOnlineSuggest.mergeSuggestions(
                        Arrays.asList("三叉戟", "三叉戟2", "锁春记"),
                        Arrays.asList("锁春记", "三城记"),
                        "scj",
                        cold,
                        8);
        check(
                mergedScj.equals(Arrays.asList("三叉戟", "三叉戟2", "锁春记", "三城记")),
                "mergeSuggestions preserves online popularity first & deduplicates local exact hits (got "
                        + mergedScj
                        + ")");

        check(
                "三叉戟"
                        .equals(
                                TvOnlineSuggest.selectAutoPrediction(
                                        mergedScj, "scj", cold, false, true)),
                "selectAutoPrediction selects 三叉戟 for 'scj'");
        check(
                ""
                        .equals(
                                TvOnlineSuggest.selectAutoPrediction(
                                        Collections.singletonList("我是传奇"),
                                        "scj",
                                        minimal,
                                        false,
                                        false)),
                "selectAutoPrediction refuses weak local prediction");

        // Strict privacy isolation
        TvOnlineSuggest.clearCache();
        check(
                TvOnlineSuggest.fetch("scj", true, cold, 8).isEmpty()
                        && TvOnlineSuggest.peekCached("scj", true).isEmpty(),
                "TvOnlineSuggest strictly blocks network and cache in privateMode");

        // Regression: gh -> 光环 & hgf -> 黑寡妇 (creator/SEO filter, media-tag catalog, detailed
        // merge, Youku fallback, and GlobalSearchScreen suggestionSerial lifecycle)
        String iqiyiGhJson =
                "{\"code\":\"A00000\",\"data\":["
                        + "{\"aid\":131468,\"name\":\"古惑仔3之只手遮天\",\"cname\":\"电影\","
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"电影\"}]}},"
                        + "{\"aid\":0,\"name\":\"古惑仔\","
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"系列\"}]}},"
                        + "{\"aid\":0,\"name\":\"古惑仔系列电影\","
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"系列\"}]}},"
                        + "{\"aid\":0,\"name\":\"观鹤纪\",\"presentation_element\":{}},"
                        + "{\"aid\":0,\"name\":\"过火\",\"presentation_element\":{}},"
                        + "{\"aid\":0,\"name\":\"GHJOK\","
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"创作者\"}]}},"
                        + "{\"aid\":0,\"name\":\"GHS动画\","
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"创作者\"}]}}"
                        + "]}";
        TvOnlineSuggest.Result ghOnline =
                TvOnlineSuggest.parseIqiyiSuggestDetailed(iqiyiGhJson, "gh", cold, 8);
        check(
                !ghOnline.titles.contains("GHJOK")
                        && !ghOnline.titles.contains("GHS动画")
                        && !ghOnline.titles.contains("古惑仔系列电影")
                        && ghOnline.isCatalog("古惑仔")
                        && ghOnline.isCatalog("古惑仔3之只手遮天")
                        && !ghOnline.isCatalog("过火"),
                "parseIqiyiSuggestDetailed strips creator/SEO noise and distinguishes media-tagged catalog items (got "
                        + ghOnline.titles
                        + ")");

        List<String> ghLocal = cold.suggestTitles("gh", 8, true);
        List<String> ghMerged =
                TvOnlineSuggest.mergeDetailedSuggestions(ghOnline, ghLocal, "gh", cold, 8);
        check(
                !ghMerged.isEmpty()
                        && "光环".equals(ghMerged.get(0))
                        && ghMerged.contains("古惑仔")
                        && "光环"
                                .equals(
                                        TvOnlineSuggest.selectAutoPrediction(
                                                ghMerged, "gh", cold, false, true)),
                "detailed merge ranks curated exact '光环' #1 for 'gh' ahead of non-catalog '过火' and keeps '古惑仔' (got "
                        + ghMerged
                        + ")");

        String iqiyiHgfJson =
                "{\"code\":\"A00000\",\"data\":["
                        + "{\"aid\":0,\"name\":\"黑寡妇\",\"is_known_query\":true,"
                        + "\"presentation_element\":{\"tags\":[{\"name\":\"电影\"}]}},"
                        + "{\"aid\":0,\"name\":\"汉宫飞燕电视剧\",\"presentation_element\":{}},"
                        + "{\"aid\":0,\"name\":\"汉宫飞燕\",\"is_known_query\":true,\"presentation_element\":{}}"
                        + "]}";
        TvOnlineSuggest.Result hgfOnline =
                TvOnlineSuggest.parseIqiyiSuggestDetailed(iqiyiHgfJson, "hgf", cold, 8);
        check(
                !hgfOnline.isEmpty()
                        && "黑寡妇".equals(hgfOnline.titles.get(0))
                        && hgfOnline.isCatalog("黑寡妇")
                        && !hgfOnline.titles.contains("汉宫飞燕电视剧")
                        && hgfOnline.titles.contains("汉宫飞燕"),
                "parseIqiyiSuggestDetailed marks '黑寡妇' as movie catalog and strips trailing '电视剧' SEO noise (got "
                        + hgfOnline.titles
                        + ")");

        List<String> hgfMerged =
                TvOnlineSuggest.mergeDetailedSuggestions(
                        hgfOnline, cold.suggestTitles("hgf", 8, true), "hgf", cold, 8);
        check(
                !hgfMerged.isEmpty()
                        && "黑寡妇".equals(hgfMerged.get(0))
                        && Collections.frequency(hgfMerged, "黑寡妇") == 1
                        && "黑寡妇"
                                .equals(
                                        TvOnlineSuggest.selectAutoPrediction(
                                                hgfMerged, "hgf", cold, false, true)),
                "detailed merge ranks deduplicated '黑寡妇' #1 for 'hgf' (got " + hgfMerged + ")");

        // Youku Soku fallback parser
        String youkuHgfJson =
                "{\"q\":\"hgf\",\"r\":["
                        + "{\"kq\":3,\"w\":\"黑寡妇\",\"k\":1},"
                        + "{\"kq\":3,\"w\":\"汉宫飞燕\",\"k\":1},"
                        + "{\"kq\":6,\"w\":\"韩国犯罪电影全集\",\"k\":4}"
                        + "]}";
        TvOnlineSuggest.Result youkuHgf =
                TvOnlineSuggest.parseYoukuSuggestDetailed(youkuHgfJson, "hgf", cold, 8);
        check(
                !youkuHgf.isEmpty()
                        && "黑寡妇".equals(youkuHgf.titles.get(0))
                        && youkuHgf.isCatalog("黑寡妇")
                        && youkuHgf.titles.contains("汉宫飞燕")
                        && !youkuHgf.titles.contains("韩国犯罪电影全集"),
                "parseYoukuSuggestDetailed fallback parses catalog titles and filters SEO noise (got "
                        + youkuHgf.titles
                        + ")");

        // GlobalSearchScreen explicit-submit online-resolve classifier & cancelWork lifecycle guard
        check(
                GlobalSearchScreen.isAsciiInitialsToken("gh")
                        && GlobalSearchScreen.isAsciiInitialsToken("hgf")
                        && GlobalSearchScreen.isAsciiInitialsToken("zl2")
                        && !GlobalSearchScreen.isAsciiInitialsToken("g")
                        && !GlobalSearchScreen.isAsciiInitialsToken("2026")
                        && !GlobalSearchScreen.isAsciiInitialsToken("光环"),
                "GlobalSearchScreen.isAsciiInitialsToken accepts 2+ char letter-leading initials and rejects 1-char/digit/CJK");
        check(
                GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, true, false, "hgf", "", false, false, false)
                        && !GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, true, true, "hgf", "", false, false, false)
                        && !GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, true, false, "hgf", "", false, true, false)
                        && !GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, true, false, "he", "", true, false, false)
                        && !GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, false, false, "hgf", "", false, false, false)
                        && !GlobalSearchScreen.shouldResolveOnlineBeforeExplicitSubmit(
                                true, true, false, "", "hgf", false, false, false),
                "shouldResolveOnlineBeforeExplicitSubmit triggers only on TV explicit submit with unresolved public-mode initials composition");

        String searchSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/GlobalSearchScreen.java");
        int cancelWorkStart = searchSrc.indexOf("void cancelWork() {");
        int cancelWorkEnd = searchSrc.indexOf("void clearCards() {", cancelWorkStart);
        check(
                cancelWorkStart > 0 && cancelWorkEnd > cancelWorkStart,
                "located GlobalSearchScreen.cancelWork() body for lifecycle regression guard");
        String cancelWorkBody = searchSrc.substring(cancelWorkStart, cancelWorkEnd);
        check(
                !cancelWorkBody.contains("suggestionSerial")
                        && !cancelWorkBody.contains("onlineSuggestWork")
                        && !cancelWorkBody.contains("pendingOnlineSuggest")
                        && searchSrc.contains("cancelOnlineSuggestionWork()")
                        && searchSrc.contains("acceptsOnlineTitleSuggestions(")
                        && searchSrc.contains("TvOnlineSuggest.submit("),
                "GlobalSearchScreen.cancelWork() never invalidates suggestionSerial or kills TvOnlineSuggest on scheduleSearch/auto-search");
    }

    private static void checkSeekPreviewFixes(Path root) throws Exception {
        // Software decoder selection
        check(
                TvSoftwareFrameExtractor.isSoftwareCodecName("c2.android.avc.decoder")
                        && TvSoftwareFrameExtractor.isSoftwareCodecName("c2.android.hevc.decoder")
                        && TvSoftwareFrameExtractor.isSoftwareCodecName("OMX.google.h264.decoder")
                        && !TvSoftwareFrameExtractor.isSoftwareCodecName(
                                "OMX.amlogic.hevc.decoder.awesome")
                        && !TvSoftwareFrameExtractor.isSoftwareCodecName("c2.mtk.avc.decoder"),
                "TvSoftwareFrameExtractor selects software-only codecs and skips TV hardware VPU codecs");

        int[] sz4k = TvSoftwareFrameExtractor.computeTargetSize(3840, 2160, 256, 144);
        check(
                sz4k[0] == 256 && sz4k[1] == 144,
                "4K 16:9 scales to compact 256x144 thumbnail (" + sz4k[0] + "x" + sz4k[1] + ")");

        // YUV420 planar -> RGB conversion sanity (pure white Y=235, U=128, V=128)
        byte[] yP = new byte[16];
        byte[] uP = new byte[4];
        byte[] vP = new byte[4];
        Arrays.fill(yP, (byte) 235);
        Arrays.fill(uP, (byte) 128);
        Arrays.fill(vP, (byte) 128);
        int[] rgb =
                TvSoftwareFrameExtractor.convertYuv420PlanesToRgb(
                        yP, 4, 1, uP, 2, 1, vP, 2, 1, 0, 0, 4, 4, 2, 2);
        check(
                rgb != null && rgb.length == 4 && rgb[0] == 0xFFFFFFFF,
                "YUV420-to-RGB converter produces accurate RGB pixels");

        // HLS playbackMode supports #EXT-X-MAP (fMP4) & #EXT-X-BYTERANGE while strict mode rejects
        // them
        URI base = URI.create("https://cdn.example.test/vod/index.m3u8");
        String fmp4Playlist =
                "#EXTM3U\n"
                        + "#EXT-X-VERSION:7\n"
                        + "#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"720@0\"\n"
                        + "#EXTINF:4.0,\n"
                        + "#EXT-X-BYTERANGE:102400@720\n"
                        + "media.m4s\n"
                        + "#EXTINF:4.0,\n"
                        + "#EXT-X-BYTERANGE:98304\n"
                        + "media.m4s\n"
                        + "#EXT-X-ENDLIST\n";
        TvPreviewHlsIndex pbIdx = TvPreviewHlsIndex.parseForPlayback(base, fmp4Playlist);
        check(
                pbIdx.segments.size() == 2
                        && pbIdx.segments.get(0).mapUri.equals(base.resolve("init.mp4"))
                        && pbIdx.segments.get(0).mapByteRangeOffset == 0L
                        && pbIdx.segments.get(0).mapByteRangeLength == 720L
                        && pbIdx.segments.get(0).byteRangeOffset == 720L
                        && pbIdx.segments.get(0).byteRangeLength == 102400L
                        && pbIdx.segments.get(1).byteRangeOffset == 103120L
                        && pbIdx.segments.get(1).byteRangeLength == 98304L,
                "TvPreviewHlsIndex.parseForPlayback parses fMP4 #EXT-X-MAP and sequential #EXT-X-BYTERANGE");

        boolean strictRejected = false;
        try {
            TvPreviewHlsIndex.parse(base, fmp4Playlist);
        } catch (java.io.IOException expected) {
            strictRejected = true;
        }
        check(strictRejected, "strict TvPreviewHlsIndex.parse continues rejecting fMP4/ByteRange");

        // Loopback HTTP test for gzip HLS playlist + explicit byte range in playbackMode
        final String playlistText = "#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n";
        ByteArrayOutputStream gzBuf = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(gzBuf)) {
            gz.write(playlistText.getBytes(StandardCharsets.UTF_8));
        }
        final byte[] gzBytes = gzBuf.toByteArray();
        final byte[] rangePayload = new byte[2048];
        for (int i = 0; i < rangePayload.length; i++) rangePayload[i] = (byte) (i & 0xFF);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                ex -> {
                    try {
                        String p = ex.getRequestURI().getPath();
                        if ("/gz.m3u8".equals(p)) {
                            ex.getResponseHeaders().set("Content-Encoding", "gzip");
                            ex.sendResponseHeaders(200, gzBytes.length);
                            ex.getResponseBody().write(gzBytes);
                        } else if ("/media.m4s".equals(p)) {
                            String rng = ex.getRequestHeaders().getFirst("Range");
                            if ("bytes=100-355".equals(rng)) {
                                ex.getResponseHeaders()
                                        .set(
                                                "Content-Range",
                                                "bytes 100-355/" + rangePayload.length);
                                ex.sendResponseHeaders(206, 256);
                                ex.getResponseBody().write(rangePayload, 100, 256);
                            } else {
                                ex.sendResponseHeaders(400, -1);
                            }
                        } else {
                            ex.sendResponseHeaders(404, -1);
                        }
                    } finally {
                        ex.close();
                    }
                });
        server.start();
        try {
            int port = server.getAddress().getPort();
            TvPreviewRangeFile.Budget pbBudget =
                    TvPreviewRangeFile.Budget.forPlayback(null, true, Collections.emptyMap(), null);
            byte[] decodedGz =
                    TvSeekStoryboard.download(
                            URI.create("http://127.0.0.1:" + port + "/gz.m3u8"), 65536, pbBudget);
            check(
                    playlistText.equals(new String(decodedGz, StandardCharsets.UTF_8)),
                    "TvSeekStoryboard.download decompresses gzip HLS playlist in playbackMode");

            byte[] sliced =
                    TvSeekStoryboard.download(
                            URI.create("http://127.0.0.1:" + port + "/media.m4s"),
                            65536,
                            pbBudget,
                            true,
                            100L,
                            256L);
            check(
                    sliced.length == 256 && (sliced[0] & 0xFF) == 100 && (sliced[255] & 0xFF) == 99,
                    "TvSeekStoryboard.download honors explicit ByteRange offset/length");

            boolean strictGzipRejected = false;
            try {
                TvSeekStoryboard.download(
                        URI.create("http://127.0.0.1:" + port + "/gz.m3u8"),
                        65536,
                        new TvPreviewRangeFile.Budget());
            } catch (java.io.IOException expected) {
                strictGzipRejected = true;
            }
            check(strictGzipRejected, "strict non-playbackMode download still rejects gzip");
        } finally {
            server.stop(0);
        }

        // Source contracts for seek preview fixes
        String hlsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvHlsFramePreview.java");
        String prevSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekFramePreview.java");
        check(
                hlsSrc.contains("TvSeekFramePreview.decodeStill(r, -1L)")
                        && hlsSrc.contains("TvSoftwareFrameExtractor.decodeFromDataSource"),
                "TvHlsFramePreview decodes any-PTS sync frame (-1L) with software extractor fallback");
        check(
                prevSrc.contains("extractionFailedNoFrame = false;")
                        && prevSrc.contains("TvSoftwareFrameExtractor.decodeFromDataSource")
                        && prevSrc.contains("preferSoftwareDecoder"),
                "TvSeekFramePreview resets sticky failure flag and uses software extractor fallback");
    }

    private static void checkBadgePacksAndAppleTvMoreSheet(Path root) throws Exception {
        List<TvMediaBadgePacks.BuiltinPackMeta> packs = TvMediaBadgePacks.listBuiltinPacks();
        check(packs.size() == 6, "TvMediaBadgePacks ships 6 built-in cinema styles");
        check(
                TvMediaBadgePacks.PACK_MONO_PURE.equals(TvMediaBadgePacks.DEFAULT_PACK_ID)
                        && TvMediaBadgePacks.PACK_MONO_PURE.equals(
                                TvMediaBadgePacks.normalizePackId("unknown:pack"))
                        && TvMediaBadgePacks.PACK_CINEMA_PRISM.equals(
                                TvMediaBadgePacks.normalizePackId(
                                        TvMediaBadgePacks.PACK_CINEMA_PRISM))
                        && TvMediaBadgePacks.PACK_TV_FRAMELESS.equals(
                                TvMediaBadgePacks.normalizePackId(
                                        TvMediaBadgePacks.PACK_TV_FRAMELESS)),
                "pack ID normalization handles all 6 built-in IDs and defaults safely");

        check(
                "res_4k".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("4K"))
                        && "res_4k".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("4K UHD"))
                        && "dr_dv".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("Dolby Vision"))
                        && "dr_hdr10plus"
                                .equals(TvMediaBadgePacks.resolveCanonicalBadgeId("HDR10+"))
                        && "vid_hevc".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("H.265"))
                        && "aud_atmos".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("Atmos"))
                        && "src_remux".equals(TvMediaBadgePacks.resolveCanonicalBadgeId("REMUX")),
                "canonical badge ID resolver maps 4K/DV/HDR10+/HEVC/Atmos/REMUX accurately");

        check(
                TvMediaBadgePacks.resolveBundledMonoIdsForLabel("DV · ATMOS")
                        .equals(Arrays.asList("dr_dv", "aud_atmos")),
                "compound 'DV · ATMOS' resolves both dr_dv and aud_atmos monochrome icons");
        check(
                TvMediaBadgePacks.resolveBundledMonoIdsForLabel("TrueHD 7.1")
                        .equals(Arrays.asList("aud_truehd", "ch_7_1")),
                "compound 'TrueHD 7.1' resolves both aud_truehd and ch_7_1 monochrome icons");

        // Verify all 46 bundled pure-white PNGs + manifest.json exist in android-tv assets
        Path monoDir = root.resolve("android-tv/src/main/assets/media_badges/mono_160");
        check(
                Files.isRegularFile(monoDir.resolve("manifest.json")),
                "mono_160 manifest.json bundled in android-tv");
        long pngCount =
                Files.walk(monoDir)
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".png"))
                        .count();
        check(
                pngCount == 46L,
                "all 46 bundled 160px pure-white PNG badges exist in android-tv ("
                        + pngCount
                        + ")");

        // TvPlayerMoreSheet focus/section resolver
        List<TvPlayerMoreSheet.Section> sections =
                Arrays.asList(
                        new TvPlayerMoreSheet.Section(
                                "ep",
                                "剧集与时间",
                                Arrays.asList(
                                        TvPlayerMoreSheet.Item.action(0, "上一集", "", null),
                                        TvPlayerMoreSheet.Item.action(1, "从头重播", "", null))),
                        new TvPlayerMoreSheet.Section(
                                "av",
                                "画面与声音",
                                Arrays.asList(
                                        TvPlayerMoreSheet.Item.nav(2, "画面比例", "", "适应画面", null))),
                        new TvPlayerMoreSheet.Section(
                                "ui",
                                "界面与外观",
                                Arrays.asList(
                                        TvPlayerMoreSheet.Item.nav(5, "媒体徽章样式", "", "极简纯白", null),
                                        TvPlayerMoreSheet.Item.toggle(
                                                6, "快进画面预览", "", true, null))));
        int[] loc5 = TvPlayerMoreSheet.findInitialTabAndItem(sections, 5);
        int[] loc6 = TvPlayerMoreSheet.findInitialTabAndItem(sections, 6);
        int[] locBad = TvPlayerMoreSheet.findInitialTabAndItem(sections, 99);
        check(
                loc5[0] == 2
                        && loc5[1] == 0
                        && loc6[0] == 2
                        && loc6[1] == 1
                        && locBad[0] == 0
                        && locBad[1] == 0,
                "TvPlayerMoreSheet.findInitialTabAndItem restores exact tab and control focus");

        // Glasswork & zero-setShadowLayer hardware safety contracts
        String badgeSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvMediaBadgePacks.java");
        String moreSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvPlayerMoreSheet.java");
        String chromeSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/PlayerChrome.java");
        String controlsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackControls.java");
        String settingsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/SettingsScreen.java");

        check(
                !badgeSrc.contains(".setShadowLayer(") && !moreSrc.contains(".setShadowLayer("),
                "zero raw setShadowLayer calls in TvMediaBadgePacks and TvPlayerMoreSheet");
        check(
                badgeSrc.contains("TvGlassTier.createLiquidPanel")
                        && moreSrc.contains("TvGlassTier.createLiquidPanel")
                        && badgeSrc.contains("new TvRemoteDialog(a)")
                        && moreSrc.contains("new TvRemoteDialog(a)"),
                "badge pack picker and Apple TV more sheet use TvRemoteDialog + Liquid Glass panel");
        check(
                chromeSrc.contains("TvMediaBadgePacks.activePackId(a)")
                        && chromeSrc.contains("void refreshBadgeStyle()"),
                "PlayerChrome tracks active badge pack in signature and supports instant refresh");
        check(
                controlsSrc.contains("TvPlayerMoreSheet.show(")
                        && controlsSrc.contains("showBadgeStylePicker(")
                        && settingsSrc.contains("Prefs.TV_MEDIA_BADGE_PACK"),
                "PlaybackControls and SettingsScreen wire Apple TV more sheet and badge style picker");
    }

    private static void checkHardwareCapabilityGating(Path root) throws Exception {
        // Profile 1: 1GB severe low-RAM stick (Android 6.0, GLES 2.0, single VPU, no tunnel/AVR)
        TvHardwareCapability.Report low1g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                23,
                                960L * 1024L * 1024L,
                                128,
                                128L * 1024L * 1024L,
                                true,
                                4,
                                2,
                                0,
                                false,
                                1,
                                false,
                                false,
                                "",
                                false,
                                false));
        check(
                !low1g.seekPreview.supported
                        && !low1g.anime4k.supported
                        && !low1g.tunneledPlayback.supported
                        && !low1g.hdrToneMapping.supported
                        && !low1g.hdmiPassthrough.supported
                        && !low1g.catpawNode.supported
                        && !low1g.nativePython.supported
                        && !low1g.episodeCards.supported
                        && low1g.detailArtwork.supported
                        && !low1g.cinemaGlass.supported
                        && low1g.disabledFeatureCount() == 8,
                "1GB low-RAM Android 6 TV disables 8 heavy features by default while keeping detail HD artwork open");

        // Profile 2: 1.5GB Android 7.1 budget box (single VPU, GLES 3.0)
        TvHardwareCapability.Report mid15g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                25,
                                1500L * 1024L * 1024L,
                                192,
                                256L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                0,
                                false,
                                1,
                                false,
                                false,
                                "",
                                false,
                                false));
        check(
                !mid15g.seekPreview.supported
                        && !mid15g.anime4k.supported
                        && !mid15g.tunneledPlayback.supported
                        && !mid15g.hdrToneMapping.supported
                        && !mid15g.catpawNode.supported
                        && mid15g.nativePython.supported
                        && mid15g.episodeCards.supported
                        && mid15g.detailArtwork.supported,
                "1.5GB Android 7.1 single-VPU box locks seekPreview/Anime4K/tunnel/libplacebo/Node while keeping Python & episode cards");

        // Profile 3: 2GB mainstream Android 9 TV (4-core, GLES 3.1, single VPU, no tunnel/AVR)
        TvHardwareCapability.Report main2g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                28,
                                1920L * 1024L * 1024L,
                                256,
                                384L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                1,
                                false,
                                1,
                                true,
                                false,
                                "",
                                true,
                                false));
        check(
                main2g.seekPreview.supported
                        && main2g.hdrToneMapping.supported
                        && main2g.catpawNode.supported
                        && main2g.nativePython.supported
                        && main2g.episodeCards.supported
                        && !main2g.anime4k.supported
                        && !main2g.tunneledPlayback.supported
                        && !main2g.hdmiPassthrough.supported
                        && !main2g.cinemaGlass.supported,
                "2GB Android 9 TV enables seekPreview/libplacebo/Node while locking Anime4K(needs 3GB+)/tunnel/HDMI AVR");

        // Profile 4: 4GB flagship Android 12 TV with dual VPU, tunneled codec, and HDMI eARC AVR
        TvHardwareCapability.Report flagship4g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                31,
                                3900L * 1024L * 1024L,
                                512,
                                512L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                2,
                                true,
                                2,
                                true,
                                true,
                                "AC3/E-AC3/DTS/TrueHD",
                                true,
                                true));
        check(
                flagship4g.seekPreview.supported
                        && flagship4g.anime4k.supported
                        && flagship4g.tunneledPlayback.supported
                        && flagship4g.hdrToneMapping.supported
                        && flagship4g.hdmiPassthrough.supported
                        && flagship4g.catpawNode.supported
                        && flagship4g.nativePython.supported
                        && flagship4g.episodeCards.supported
                        && flagship4g.detailArtwork.supported
                        && flagship4g.cinemaGlass.supported
                        && flagship4g.disabledFeatureCount() == 0,
                "4GB Android 12 flagship TV with eARC unlocks all hardware features");

        // Profile 5: Android 7.1 2GB TV with true dual-instance hardware VPU supports seekPreview
        TvHardwareCapability.Report dualVpuApi25 =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                25,
                                2048L * 1024L * 1024L,
                                256,
                                256L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                0,
                                false,
                                2,
                                false,
                                false,
                                "",
                                false,
                                false));
        check(
                dualVpuApi25.seekPreview.supported,
                "2GB Android 7.1 TV with multi-instance HW VPU allows seekPreview");

        // TvSeekPreviewPreference hard-blocks when hardwareCapable=false
        final boolean[] stored = {true};
        android.content.SharedPreferences fakePrefs =
                (android.content.SharedPreferences)
                        java.lang.reflect.Proxy.newProxyInstance(
                                android.content.SharedPreferences.class.getClassLoader(),
                                new Class<?>[] {android.content.SharedPreferences.class},
                                (proxy, method, mArgs) -> {
                                    switch (method.getName()) {
                                        case "getBoolean":
                                            return stored[0];
                                        case "registerOnSharedPreferenceChangeListener":
                                        case "unregisterOnSharedPreferenceChangeListener":
                                            return null;
                                        default:
                                            return null;
                                    }
                                });
        java.util.List<Boolean> prefEvents = new java.util.ArrayList<>();
        TvSeekPreviewPreference hwLockedPref =
                new TvSeekPreviewPreference(fakePrefs, prefEvents::add, false);
        hwLockedPref.onSharedPreferenceChanged(fakePrefs, Prefs.TV_SEEK_PREVIEW);
        hwLockedPref.close();
        check(
                prefEvents.isEmpty(),
                "TvSeekPreviewPreference(hardwareCapable=false) never activates preview even when pref=true");

        // TvPlayerMoreSheet skips disabled items when resolving initial focus
        List<TvPlayerMoreSheet.Section> gatedSections =
                Collections.singletonList(
                        new TvPlayerMoreSheet.Section(
                                "ui",
                                "界面与外观",
                                Arrays.asList(
                                        TvPlayerMoreSheet.Item.disabledToggle(
                                                10, "快进画面预览", "硬件受限", "硬件受限"),
                                        TvPlayerMoreSheet.Item.nav(
                                                11, "媒体徽章样式", "", "极简纯白", null))));
        int[] resolvedLoc = TvPlayerMoreSheet.findInitialTabAndItem(gatedSections, 10);
        check(
                resolvedLoc[0] == 0 && resolvedLoc[1] == 1,
                "TvPlayerMoreSheet skips greyed-out disabled toggle and focuses next enabled item");

        // Source contracts: greyed-out non-focusable UI + runtime enforcement across consumers
        String settingsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/SettingsScreen.java");
        String moreSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvPlayerMoreSheet.java");
        String movieSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MoviePlayer.java");
        String mpvSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java");
        String guardSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/GuardEngine.java");
        String sourceSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/SourceController.java");
        String seekSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekFramePreview.java");

        check(
                settingsSrc.contains("TvHardwareCapability.gateFor(a, key)")
                        && settingsSrc.contains("row.setAlpha(0.46f);")
                        && settingsSrc.contains("row.setFocusable(false);")
                        && settingsSrc.contains("row.setClickable(false);"),
                "SettingsScreen greys out and locks unsupported hardware toggles");
        check(
                moreSrc.contains("if (item.disabled)")
                        && moreSrc.contains("row.setAlpha(0.48f);")
                        && moreSrc.contains("row.setFocusable(false);"),
                "TvPlayerMoreSheet greys out and locks unsupported hardware toggles");
        check(
                movieSrc.contains("TvHardwareCapability.isEffectiveEnabled(")
                        && mpvSrc.contains("TvHardwareCapability.isEffectiveEnabled(")
                        && guardSrc.contains("TvHardwareCapability.isEffectiveEnabled(")
                        && sourceSrc.contains("TvHardwareCapability.isEffectiveEnabled(")
                        && seekSrc.contains(
                                "TvHardwareCapability.isSeekPreviewUnlocked(host, host.prefs)"),
                "all runtime players and engines enforce TvHardwareCapability gates");
    }

    private static void checkDetailRedesignAndCloudQrFix(Path root) throws Exception {
        // 1. Genuine episode file size extraction (structured JSON, Emby MediaSources, filename,
        // zero fabrication)
        Cms.Episode epJson = new Cms.Episode();
        epJson.name = "第01集";
        epJson.url = "https://cdn.example/ep1.mkv";
        epJson.details = new org.json.JSONObject().put("sizeBytes", 5_175_435_264L);
        check(
                "4.82 GB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epJson)),
                "TvEpisodeFocusCard formats structured sizeBytes accurately (4.82 GB)");

        Cms.Episode epEmby = new Cms.Episode();
        epEmby.name = "S01E02";
        epEmby.details =
                new org.json.JSONObject()
                        .put(
                                "MediaSources",
                                new org.json.JSONArray()
                                        .put(new org.json.JSONObject().put("Size", 891_289_600L)));
        check(
                "850 MB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epEmby)),
                "TvEpisodeFocusCard extracts genuine Emby MediaSources[0].Size (850 MB)");

        Cms.Episode epName = new Cms.Episode();
        epName.name = "第03集 [4K HDR HEVC 3.65GB]";
        epName.url = "https://pan.example/s01e03.mkv";
        check(
                "3.65 GB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epName)),
                "TvEpisodeFocusCard parses explicit GB size token from episode name");

        Cms.Episode epDecimalG = new Cms.Episode();
        epDecimalG.name = "E04_1.6G.mp4";
        check(
                "1.60 GB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epDecimalG)),
                "TvEpisodeFocusCard parses decimal G size token from episode name");

        Cms.Episode epHls5g = new Cms.Episode();
        epHls5g.name = "第05集 5G超清线路";
        epHls5g.url = "https://cdn.example/index.m3u8";
        check(
                TvEpisodeFocusCard.extractFileSizeLabel(epHls5g).isEmpty(),
                "TvEpisodeFocusCard returns empty size for HLS / 5G label without fabricating numbers");

        Cms.Line sizedLine = new Cms.Line();
        sizedLine.name = "夸克4K原盘";
        sizedLine.episodes.add(epJson);
        sizedLine.episodes.add(epName);
        check(
                TvEpisodeFocusCard.extractAverageLineFileSizeLabel(sizedLine).startsWith("均 "),
                "TvEpisodeFocusCard computes genuine average line file size");

        Cms.Line hlsLine = new Cms.Line();
        hlsLine.name = "极速线路";
        hlsLine.episodes.add(epHls5g);
        check(
                TvEpisodeFocusCard.extractAverageLineFileSizeLabel(hlsLine).isEmpty(),
                "TvEpisodeFocusCard hides average size when line has zero real sizes");

        List<String> epSpecs = TvEpisodeFocusCard.extractEpisodeSpecLabels(sizedLine, epName);
        check(
                !epSpecs.isEmpty() && epSpecs.size() <= 3,
                "TvEpisodeFocusCard extracts up to 3 genuine media spec badges per episode");

        check(
                "E01".equals(TvEpisodeFocusCard.compactEpisodeBadge("第 1 集", epJson, null)),
                "TvEpisodeFocusCard formats compact E01 still thumbnail badge");

        // 2. Detail Screen 2-column horizontal layout, smart compact default, source drawer, and no
        // skip intro/outro
        check(
                TvV17DetailScreen.computeHorizontalEpisodeColumns(1800, 2.0f) == 2
                        && TvV17DetailScreen.computeHorizontalEpisodeColumns(1150, 2.0f) == 1,
                "TvV17DetailScreen uses 2-column horizontal episode layout on TV landscape screens");

        Cms.Line plainLong = new Cms.Line();
        plainLong.name = "普通线路";
        for (int i = 1; i <= 60; i++) {
            Cms.Episode e = new Cms.Episode();
            e.name = "第" + i + "集";
            e.url = "https://cdn.example/" + i + ".m3u8";
            plainLong.episodes.add(e);
        }
        check(
                TvV17DetailScreen.shouldDefaultToCompactGrid(null, plainLong, 60)
                        && !TvV17DetailScreen.shouldDefaultToCompactGrid(null, sizedLine, 24),
                "TvV17DetailScreen defaults >50 plain episodes to compact grid and <=50 or rich episodes to 2-col horizontal cards");

        Cms.Site s1 = new Cms.Site();
        s1.key = "quark_site";
        s1.name = "夸克4K";
        Cms.Video v1 = new Cms.Video();
        v1.id = "v1";
        v1.title = "测试剧集";
        v1.lines.add(sizedLine);
        check(
                TvDetailSourceDrawer.formatHeroTriggerLabel(s1, v1, 0, 4).contains("4源")
                        && TvDetailSourceDrawer.buildDisplayCandidates(s1, v1, null).size() == 1,
                "TvDetailSourceDrawer formats hero source/line trigger and pins active source");

        String detSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvV17DetailScreen.java");
        String hostSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/TvDetailHost.java");
        String epCardSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvEpisodeFocusCard.java");
        String drawerSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvDetailSourceDrawer.java");
        check(
                detSrc.contains("detail-source-drawer-trigger")
                        && detSrc.contains("detail-more-trigger")
                        && detSrc.contains("episodes-view-mode")
                        && detSrc.contains("episodes-source-drawer")
                        && !hostSrc.contains("片头片尾与剧集刮削")
                        && epCardSrc.contains("new TvSpecBadgeView(")
                        && drawerSrc.contains("new TvSpecBadgeView(")
                        && !epCardSrc.contains(".setShadowLayer(")
                        && !drawerSrc.contains(".setShadowLayer("),
                "Detail redesign integrates TvDetailSourceDrawer, 1-click view mode, TvSpecBadgeView, removes skip intro/outro, and avoids raw shadow layers");

        // 3. Cloud QR focus-leak & Home key-penetration fix contracts
        String qrSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/NetdiskQrBubble.java");
        String accSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/AccountPanel.java");
        String mainSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                qrSrc.contains("anchor.getLocationOnScreen(loc)")
                        && qrSrc.contains("new TvRemoteDialog(a)")
                        && qrSrc.contains("isSessionWindowShowing(")
                        && qrSrc.contains("AccountPanel.setTvOverlaySuspended(host, false)")
                        && accSrc.contains("dialog.getCurrentFocus()")
                        && mainSrc.contains("if (isTvDevice() && isOwnModalDialogShowing())")
                        && mainSrc.contains("NetdiskQrBubble.isBubblePopupShowing()"),
                "Cloud QR fix uses TvRemoteDialog + getLocationOnScreen, stabilizes AccountPanel layout focus, and blocks modal key penetration in MainActivity");
    }

    private static void checkBorderlineOverrideAndMultiRepoCookieSync(Path root) throws Exception {
        // 1. Borderline hardware override confirmation switch (real 1501 MiB MiTV-ASTP0 profile)
        TvHardwareCapability.Report miTv15g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                28,
                                1501L * 1024L * 1024L,
                                256,
                                384L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                2,
                                false,
                                9,
                                true,
                                false,
                                "",
                                false,
                                false));
        check(
                miTv15g.hasMarginalFeatures()
                        && miTv15g.marginalFeatureCount() == 4
                        && miTv15g.seekPreview.marginal
                        && miTv15g.hdrToneMapping.marginal
                        && miTv15g.catpawNode.marginal
                        && miTv15g.anime4k.marginal
                        && !miTv15g.tunneledPlayback.marginal
                        && !miTv15g.hdmiPassthrough.marginal
                        && !miTv15g.cinemaGlass.marginal,
                "1501 MiB Android 9 GLES 3.2 TV marks seekPreview/hdrToneMapping/catpawNode/anime4k as Advanced-Unlockable while keeping tunnel(no HW)/HDMI(no AVR)/cinemaGlass hard-locked");

        TvHardwareCapability.Report low1g =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                23,
                                900L * 1024L * 1024L,
                                128,
                                128L * 1024L * 1024L,
                                true,
                                4,
                                2,
                                0,
                                false,
                                1,
                                false,
                                false,
                                "",
                                false,
                                false));
        check(
                low1g.hasMarginalFeatures()
                        && low1g.marginalFeatureCount() == 3
                        && low1g.seekPreview.marginal
                        && low1g.nativePython.marginal
                        && low1g.episodeCards.marginal
                        && low1g.detailArtwork.supported
                        && !low1g.catpawNode.marginal
                        && !low1g.hdrToneMapping.marginal
                        && !low1g.anime4k.marginal
                        && !low1g.tunneledPlayback.marginal
                        && !low1g.hdmiPassthrough.marginal,
                "1 GB Android 6 GLES2 TV exposes Advanced Unlock only for non-hardware-bound gates (seekPreview/Python/episodeCards) while keeping detailArtwork open and API/GPU/HW gates hard-locked");

        String riskMsg = miTv15g.buildBorderlineRiskMessage();
        check(
                riskMsg.contains("进阶解锁")
                        && riskMsg.contains("快进预览")
                        && riskMsg.contains("HDR 色调映射")
                        && riskMsg.contains("CatPaw Node")
                        && riskMsg.contains("Anime4K 超分"),
                "Advanced Unlock dialog message explains concrete anomalies for all unlockable switches");

        final java.util.Map<String, Boolean> prefMap = new java.util.HashMap<>();
        prefMap.put(TvHardwareCapability.PREF_BORDERLINE_OVERRIDE, false);
        prefMap.put(Prefs.TV_SEEK_PREVIEW, true);
        android.content.SharedPreferences fakePrefs =
                (android.content.SharedPreferences)
                        java.lang.reflect.Proxy.newProxyInstance(
                                android.content.SharedPreferences.class.getClassLoader(),
                                new Class<?>[] {android.content.SharedPreferences.class},
                                (proxy, method, mArgs) -> {
                                    switch (method.getName()) {
                                        case "getBoolean":
                                            Boolean v = prefMap.get(mArgs[0]);
                                            return v != null ? v : (Boolean) mArgs[1];
                                        case "registerOnSharedPreferenceChangeListener":
                                        case "unregisterOnSharedPreferenceChangeListener":
                                            return null;
                                        default:
                                            return null;
                                    }
                                });
        check(
                !TvHardwareCapability.isGateUnlocked(miTv15g.seekPreview, fakePrefs)
                        && !TvHardwareCapability.isGateUnlocked(miTv15g.hdrToneMapping, fakePrefs)
                        && !TvHardwareCapability.isGateUnlocked(miTv15g.catpawNode, fakePrefs),
                "All 3 borderline gates remain locked while PREF_BORDERLINE_OVERRIDE is false");

        java.util.List<Boolean> seekEvents = new java.util.ArrayList<>();
        TvSeekPreviewPreference marginalPref =
                new TvSeekPreviewPreference(fakePrefs, seekEvents::add, false, true);
        check(
                seekEvents.isEmpty(),
                "TvSeekPreviewPreference keeps seek preview disabled before borderline override confirmation");

        prefMap.put(TvHardwareCapability.PREF_BORDERLINE_OVERRIDE, true);
        check(
                TvHardwareCapability.isGateUnlocked(miTv15g.seekPreview, fakePrefs)
                        && TvHardwareCapability.isGateUnlocked(miTv15g.hdrToneMapping, fakePrefs)
                        && TvHardwareCapability.isGateUnlocked(miTv15g.catpawNode, fakePrefs)
                        && TvHardwareCapability.isGateUnlocked(miTv15g.anime4k, fakePrefs)
                        && !TvHardwareCapability.isGateUnlocked(miTv15g.tunneledPlayback, fakePrefs)
                        && !TvHardwareCapability.isGateUnlocked(miTv15g.hdmiPassthrough, fakePrefs),
                "Enabling PREF_BORDERLINE_OVERRIDE unlocks all 4 Advanced-Unlockable gates on GLES3.2 1.5GB TV while keeping hard-locked hardware gates locked");
        marginalPref.onSharedPreferenceChanged(
                fakePrefs, TvHardwareCapability.PREF_BORDERLINE_OVERRIDE);
        marginalPref.close();
        check(
                seekEvents.size() == 2 && Boolean.TRUE.equals(seekEvents.get(0)),
                "TvSeekPreviewPreference dynamically activates when borderline override is confirmed");

        // 2. Multi-repo cloud cookie sync adaptations (ZX peizhi.json, GTLY token.json, HJM/EYH
        // TVBox/, Fuma aliyun.json, Moyu/Dongli)
        java.util.Map<String, String> vault = new java.util.LinkedHashMap<>();
        vault.put("quark", "__pus=qk_test_12345; __puus=qk_puus_99999");
        vault.put("uc", "__pus=uc_test_12345; __puus=uc_puus_99999");
        vault.put(
                "uc_tv",
                "{\"access_token\":\"uctv_acc_token_123456\",\"refresh_token\":\"uctv_ref_token_123456\",\"device_id\":\"dev_machine_987654\"}");
        vault.put("ali", "ali_refresh_token_1234567890abcdef");
        vault.put("baidu", "BDUSS=bduss_1234567890; STOKEN=stoken_1234567890");
        vault.put("115", "UID=12345_A1_1700000000; CID=cid123456789; SEID=seid123456789");
        vault.put("139", "Basic dXNlcjpwYXNzMTIzNDU2");
        vault.put("189", "{\"username\":\"189user\",\"password\":\"189pass\"}");
        vault.put("123", "{\"username\":\"123user\",\"password\":\"123pass\"}");
        vault.put("thunder", "{\"username\":\"xluser\",\"password\":\"xlpass\"}");
        vault.put("pikpak", "{\"username\":\"ppuser\",\"password\":\"pppass\"}");
        vault.put("bili", "SESSDATA=bili_sess_1234567890; bili_jct=abc12345");

        Object zxExt =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "{\"commonConfig\":\"https://example.test/z/json/peizhi.json\",\"siteUrl\":\"https://example.test/\"}",
                        "测试网盘",
                        "csp_kongbai",
                        vault,
                        9978);
        check(
                zxExt instanceof String
                        && ((String) zxExt).contains("http://127.0.0.1:9978/file/TV/peizhi.json"),
                "rewriteSiteExtForRuntime redirects commonConfig peizhi.json to LocalProxy TV/peizhi.json");

        Object gtlyExt =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "https://example.test/gao/lib/token.json$$$./json/pushshare.txt$$$db$$$1",
                        "云盘分享",
                        "csp_PushShare",
                        vault,
                        9978);
        check(
                gtlyExt instanceof String
                        && ((String) gtlyExt)
                                .startsWith("http://127.0.0.1:9978/file/TV/token.json$$$"),
                "rewriteSiteExtForRuntime redirects token.json$$$ pointer to LocalProxy TV/token.json");

        Path tmp = Files.createTempDirectory("marco-multi-repo-cookie-sync-");
        try {
            java.io.File tvDir = tmp.resolve("TV").toFile();
            java.io.File tvBoxDir = tmp.resolve("TVBox").toFile();
            java.io.File fatcatDir = tmp.resolve("fatcat").toFile();
            java.io.File tvfanDir = tmp.resolve("tvfan").toFile();
            java.io.File tvDataCookieDir = tmp.resolve("TVData/cookie").toFile();
            NetdiskCookieSync.mirrorVaultToDirectories(
                    vault,
                    Collections.singletonList(tvDir),
                    Arrays.asList(tvBoxDir, fatcatDir, tvfanDir, tvDataCookieDir),
                    Collections.singletonList(tvDir));

            org.json.JSONObject peizhi =
                    new org.json.JSONObject(
                            new String(
                                    Files.readAllBytes(
                                            new java.io.File(tvDir, "peizhi.json").toPath()),
                                    StandardCharsets.UTF_8));
            org.json.JSONObject tokenJson =
                    new org.json.JSONObject(
                            new String(
                                    Files.readAllBytes(
                                            new java.io.File(tvDir, "token.json").toPath()),
                                    StandardCharsets.UTF_8));
            org.json.JSONObject aliyunJson =
                    new org.json.JSONObject(
                            new String(
                                    Files.readAllBytes(
                                            new java.io.File(tvDir, "aliyun.json").toPath()),
                                    StandardCharsets.UTF_8));
            check(
                    vault.get("115").equals(peizhi.optString("115Cookie"))
                            && vault.get("139").equals(peizhi.optString("ydAuth"))
                            && "189user|189pass".equals(peizhi.optString("tyAuth"))
                            && "123user|123pass".equals(peizhi.optString("p123Auth"))
                            && "dev_machine_987654".equals(peizhi.optString("ucUt"))
                            && "xluser".equals(tokenJson.optString("thunder_username"))
                            && "xlpass".equals(tokenJson.optString("thunder_password"))
                            && "ppuser".equals(tokenJson.optString("pikpak_username"))
                            && vault.get("ali").equals(aliyunJson.optString("refresh_token")),
                    "mirrorVaultToDirectories writes peizhi.json (pipe auth + ucUt + 115Cookie + ydAuth), token.json (split user/pass), and aliyun.json");

            check(
                    new java.io.File(tvBoxDir, "quark_cookie.txt").isFile()
                            && new java.io.File(tvBoxDir, "uc_cookie.txt").isFile()
                            && new java.io.File(tvBoxDir, "baidu.txt").isFile()
                            && new java.io.File(tvBoxDir, "aliyun.txt").isFile()
                            && new java.io.File(tvBoxDir, "cloud123.txt").isFile()
                            && new java.io.File(tvBoxDir, "cloud189.txt").isFile()
                            && new java.io.File(tvBoxDir, "uc_machine_code.txt").isFile()
                            && new java.io.File(tvBoxDir, ".123").isFile()
                            && new java.io.File(tvBoxDir, ".139").isFile()
                            && new java.io.File(tvBoxDir, ".189").isFile()
                            && new java.io.File(tvBoxDir, ".guangya").isFile()
                            && new java.io.File(tvBoxDir, ".xunlei").isFile()
                            && new java.io.File(tvBoxDir, ".bilibili_cookie").isFile()
                            && new java.io.File(tvDir, "quark_user").isFile()
                            && new java.io.File(tvDir, "115_user").isFile()
                            && new java.io.File(tvDir, "aliyundrive_oauth").isFile()
                            && new java.io.File(fatcatDir, "token.txt").isFile()
                            && new java.io.File(fatcatDir, "kk.txt").isFile()
                            && new java.io.File(tvfanDir, "Cloud-drive.txt").isFile()
                            && new java.io.File(tvDataCookieDir, "quark_cookie.txt").isFile(),
                    "mirrorVaultToDirectories covers TVBox/, fatcat/, tvfan/, TVData/cookie/, *_user caches, dot-files, and uc_machine_code.txt");

            // Comment-tolerant harvest of peizhi.json (ZX format with // comments)
            java.io.File harvestDir = tmp.resolve("harvest_peizhi").toFile();
            harvestDir.mkdirs();
            Files.write(
                    new java.io.File(harvestDir, "peizhi.json").toPath(),
                    ("{\n"
                                    + "  \"quarkCookie\": \"__pus=harvest_qk_001\",\n"
                                    + "  \"tyAuth\": \"u189|p189\", // 账号|密码\n"
                                    + "  \"p123Auth\": \"u123|p123\", // 账号|密码\n"
                                    + "  \"ucToken\": \"uctv_rt_harvest_123456\",\n"
                                    + "  \"ucUt\": \"dev_harvest_123456\"\n"
                                    + "}")
                            .getBytes(StandardCharsets.UTF_8));
            java.util.Map<String, String> harvested =
                    NetdiskCookieSync.harvestDirectorySet(
                            Collections.singletonList(harvestDir), Collections.emptyList());
            check(
                    "__pus=harvest_qk_001".equals(harvested.get("quark"))
                            && harvested.get("189") != null
                            && harvested.get("189").contains("\"username\":\"u189\"")
                            && harvested.get("123") != null
                            && harvested.get("123").contains("\"username\":\"u123\"")
                            && harvested.get("uc_tv") != null
                            && harvested.get("uc_tv").contains("dev_harvest_123456"),
                    "harvestDirectorySet parses // commented peizhi.json, pipe credentials, and ucToken+ucUt bundle");

            // LocalProxy sandboxed TV file resolution for new multi-repo namespaces and files
            List<java.io.File> roots =
                    Arrays.asList(tvDir, tvBoxDir, fatcatDir, tvfanDir, tvDataCookieDir);
            check(
                    LocalProxy.resolveSandboxedTvFile("/file/fatcat/token.txt", roots) != null
                            && LocalProxy.resolveSandboxedTvFile("/file/fatcat/kk.txt", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile(
                                            "/file/tvfan/Cloud-drive.txt", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile(
                                            "/file/TVBox/quark_cookie.txt", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile("/file/TV/peizhi.json", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile("/file/TV/token.json", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile("/file/TV/quark_user", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile("/file/TVBox/.guangya", roots)
                                    != null
                            && LocalProxy.resolveSandboxedTvFile(
                                            "/file/TVBox/.bilibili_cookie", roots)
                                    != null,
                    "LocalProxy.resolveSandboxedTvFile serves fatcat/, tvfan/, TVBox/, peizhi.json, token.json, *_user, .guangya, and .bilibili_cookie");

            // AccountPanel config center detection across multi-repo spider families
            Cms.Site fishCenter = new Cms.Site();
            fishCenter.api = "csp_FishConfig";
            fishCenter.key = "FishConfig";
            fishCenter.name = "设置┆中心";
            Cms.Site aowuCenter = new Cms.Site();
            aowuCenter.api = "csp_AAConfigAmns";
            aowuCenter.key = "MyConfig";
            aowuCenter.name = "配置中心";
            Cms.Site pgCenter = new Cms.Site();
            pgCenter.api = "csp_Config";
            pgCenter.key = "网盘配置";
            pgCenter.name = "网盘及彈幕配置";
            check(
                    AccountPanel.isLikelyConfigCenterSite(fishCenter)
                            && AccountPanel.isLikelyConfigCenterSite(aowuCenter)
                            && AccountPanel.isLikelyConfigCenterSite(pgCenter),
                    "AccountPanel.isLikelyConfigCenterSite recognizes FishConfig, AAConfigAmns, and PG csp_Config");
        } finally {
            try (java.util.stream.Stream<Path> walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static void checkSideBranchMpvHistoryAndFastRetry(Path root) throws Exception {
        // 1. MT9653 Android 14 32-bit MPV SIGABRT hardening (crash fingerprint a27b5903af2c)
        check(
                !MpvPlayer.supportsAndroidEglHdrPassthrough()
                        && "no".equals(MpvPlayer.resolveTargetColorspaceHint(false))
                        && "no".equals(MpvPlayer.resolveHdrComputePeak(false))
                        && "no".equals(MpvPlayer.resolveHdrComputePeak(true)),
                "MpvPlayer unconditionally disables target-colorspace-hint and hdr-compute-peak on Android EGL");

        boolean mt9653Unsafe =
                MpvPlayer.isUnsafeGpuNextMaliTvPlatform(false, 34, "mt9653", "freeguy", "", false);
        boolean nonMali64Safe =
                !MpvPlayer.isUnsafeGpuNextMaliTvPlatform(
                        true, 33, "qcom", "kalama", "SM8550", false);
        check(
                mt9653Unsafe && nonMali64Safe,
                "MpvPlayer.isUnsafeGpuNextMaliTvPlatform flags MiTV-MFTR0 (mt9653/freeguy/API 34/32-bit) while allowing non-Mali 64-bit TVs");
        check(
                "gpu".equals(MpvPlayer.selectSafeTvVo(true, false, false, true))
                        && "gpu-next".equals(MpvPlayer.selectSafeTvVo(true, false, true, true))
                        && "gpu-next".equals(MpvPlayer.selectSafeTvVo(false, true, false, true))
                        && "gpu-next".equals(MpvPlayer.selectSafeTvVo(true, false, false, false)),
                "MpvPlayer.selectSafeTvVo starts unsafe 32-bit Mali/MTK TVs with vo=gpu while preserving DV5/Anime4K and non-Mali gpu-next");

        String mpvSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java");
        int attachIdx = mpvSrc.indexOf("private void applyNativeSurfaceAttach(");
        int detachIdx = mpvSrc.indexOf("private void applyNativeSurfaceDetach(");
        String attachBody =
                attachIdx >= 0 && detachIdx > attachIdx
                        ? mpvSrc.substring(attachIdx, detachIdx)
                        : "";
        int sizePos = attachBody.indexOf("\"android-surface-size\"");
        int voPos = attachBody.indexOf("MPVLib.setPropertyString(\"vo\", configuredVo)");
        check(
                sizePos > 0 && voPos > sizePos,
                "MpvPlayer.applyNativeSurfaceAttach sets android-surface-size BEFORE switching vo=configuredVo");
        check(
                !mpvSrc.contains("observeProperty(\"sub-text\"")
                        && mpvSrc.contains("available = Boolean.FALSE;")
                        && mpvSrc.contains("if (!wasInitialized) return;"),
                "MpvPlayer removes unsafe sub-text JNI string observation and never calls MPVLib.destroy() before MPVLib.init()");

        String pbSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackController.java");
        int readySizeIdx = pbSrc.indexOf("ready.setSurfaceSize(");
        int readySurfIdx = pbSrc.indexOf("ready.setSurface(activeSurface[0]);");
        check(
                readySizeIdx > 0 && readySurfIdx > readySizeIdx,
                "PlaybackController configures setSurfaceSize before setSurface on player attach");

        // 2. Android TV Cross-Source Watch History Sync (WatchHistory + TvCrossSourceHistoryMerger)
        WatchHistory.Entry srcA = new WatchHistory.Entry();
        srcA.site = "source_cms";
        srcA.id = "vid_100";
        srcA.title = "庆余年 第一季";
        srcA.poster = "https://img.example.test/qyn.jpg";
        srcA.line = "高速线路";
        srcA.episode = "第05集";
        srcA.index = 4;
        srcA.position = 600_000;
        srcA.duration = 2_700_000;
        srcA.updated = 1_000L;
        srcA.tmdbKey = "tv:95557";
        srcA.doubanId = "25853071";
        srcA.mediaYear = "2019";

        String persisted = WatchHistory.upsert("[]", srcA);
        List<WatchHistory.Entry> roundTrip = WatchHistory.read(persisted);
        check(
                roundTrip.size() == 1
                        && "tv:95557".equals(roundTrip.get(0).tmdbKey)
                        && "25853071".equals(roundTrip.get(0).doubanId)
                        && "2019".equals(roundTrip.get(0).mediaYear),
                "WatchHistory persists and reads tmdbKey/doubanId/mediaYear backward-compatibly");

        // Upsert without metadata preserves existing tmdbKey/doubanId/mediaYear
        WatchHistory.Entry srcAUpdate = WatchHistory.cloneEntry(srcA);
        srcAUpdate.tmdbKey = "";
        srcAUpdate.doubanId = "";
        srcAUpdate.mediaYear = "";
        srcAUpdate.position = 650_000;
        srcAUpdate.updated = 1_500L;
        List<WatchHistory.Entry> preserved =
                WatchHistory.read(WatchHistory.upsert(persisted, srcAUpdate));
        check(
                preserved.size() == 1
                        && preserved.get(0).position == 650_000
                        && "tv:95557".equals(preserved.get(0).tmdbKey)
                        && "25853071".equals(preserved.get(0).doubanId)
                        && "2019".equals(preserved.get(0).mediaYear),
                "WatchHistory.upsert preserves existing tmdbKey/doubanId/mediaYear when incoming update omits them");

        // Cross-source entry on a different netdisk spider (newer progress, missing poster)
        WatchHistory.Entry srcB = new WatchHistory.Entry();
        srcB.site = "source_pan::1a2b3c4d";
        srcB.id = "pan_999";
        srcB.title = "庆余年 4K 臻彩";
        srcB.poster = "";
        srcB.line = "夸克原画";
        srcB.episode = "S01E05";
        srcB.index = 4;
        srcB.position = 1_230_000;
        srcB.duration = 2_700_000;
        srcB.updated = 2_500L;
        srcB.tmdbKey = "tv:95557";
        srcB.mediaYear = "2019";

        // Season 2 entry with SAME tmdbKey tv:95557 must NEVER merge with Season 1!
        WatchHistory.Entry srcS2 = new WatchHistory.Entry();
        srcS2.site = "source_other";
        srcS2.id = "vid_s2";
        srcS2.title = "庆余年 第二季";
        srcS2.line = "蓝光";
        srcS2.episode = "第01集";
        srcS2.index = 0;
        srcS2.position = 300_000;
        srcS2.duration = 2_700_000;
        srcS2.updated = 2_000L;
        srcS2.tmdbKey = "tv:95557";
        srcS2.mediaYear = "2024";

        // Remake with >= 2 year gap must NEVER merge by title!
        WatchHistory.Entry remake1987 = new WatchHistory.Entry();
        remake1987.site = "s1";
        remake1987.id = "m1";
        remake1987.title = "疾风劲草";
        remake1987.mediaYear = "1987";
        remake1987.episode = "正片";
        remake1987.updated = 500L;
        WatchHistory.Entry remake2026 = new WatchHistory.Entry();
        remake2026.site = "s2";
        remake2026.id = "m2";
        remake2026.title = "疾风劲草 (国语版)";
        remake2026.mediaYear = "2026";
        remake2026.episode = "正片";
        remake2026.updated = 600L;

        List<WatchHistory.Entry> rawHist = Arrays.asList(srcA, srcB, srcS2, remake1987, remake2026);
        List<WatchHistory.Entry> collapsedOn =
                TvCrossSourceHistoryMerger.collapseForDisplay(rawHist, null, true);
        List<WatchHistory.Entry> collapsedOff =
                TvCrossSourceHistoryMerger.collapseForDisplay(rawHist, null, false);
        check(
                collapsedOn.size() == 4
                        && collapsedOff.size() == 5
                        && "source_pan::1a2b3c4d".equals(collapsedOn.get(0).site)
                        && collapsedOn.get(0).position == 1_230_000
                        && "https://img.example.test/qyn.jpg".equals(collapsedOn.get(0).poster)
                        && "25853071".equals(collapsedOn.get(0).doubanId),
                "TvCrossSourceHistoryMerger collapses same-work cross-source entries, keeps newest progress, backfills poster/doubanId, and separates S2 & remakes");

        List<String> removalKeys =
                TvCrossSourceHistoryMerger.matchingKeysForRemoval(rawHist, srcB, null, true);
        check(
                removalKeys.size() == 2
                        && removalKeys.contains(srcA.key())
                        && removalKeys.contains(srcB.key())
                        && !removalKeys.contains(srcS2.key()),
                "TvCrossSourceHistoryMerger.matchingKeysForRemoval links all merged cross-source rows for deletion while keeping S2 intact");

        // Cross-source bookmark & episode resume lookup on a brand-new 3rd source
        Cms.Site siteC = new Cms.Site();
        siteC.key = "source_c";
        siteC.name = "新蓝光源";
        Cms.Video videoC = new Cms.Video();
        videoC.id = "c_777";
        videoC.title = "庆余年 (未删减版)";
        videoC.year = "2019";
        videoC.doubanId = "25853071";
        Cms.Line lineC = new Cms.Line();
        lineC.name = "云盘蓝光";
        Cms.Episode ep5 = new Cms.Episode();
        ep5.name = "EP05";
        ep5.url = "https://cdn.example.test/ep5.m3u8";
        Cms.Episode ep6 = new Cms.Episode();
        ep6.name = "EP06";
        ep6.url = "https://cdn.example.test/ep6.m3u8";
        Cms.Episode epTrailer = new Cms.Episode();
        epTrailer.name = "第05集 预告";
        epTrailer.url = "https://cdn.example.test/ep5_pv.m3u8";
        lineC.episodes.addAll(Arrays.asList(ep5, ep6, epTrailer));
        videoC.lines.add(lineC);

        TvCrossSourceHistoryMerger.BookmarkMatchResult bmVideo =
                TvCrossSourceHistoryMerger.findBestBookmarkForVideo(
                        rawHist, siteC, videoC, "", "25853071", "2019", true);
        check(
                bmVideo != null
                        && bmVideo.fromCrossSource
                        && bmVideo.bookmark.position == 1_230_000,
                "TvCrossSourceHistoryMerger.findBestBookmarkForVideo resolves freshest cross-source bookmark for new source");

        TvCrossSourceHistoryMerger.EpisodeResumeMatch bmEp5 =
                TvCrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        rawHist,
                        siteC,
                        videoC,
                        lineC,
                        ep5,
                        0,
                        "tv:95557",
                        "25853071",
                        "2019",
                        true);
        TvCrossSourceHistoryMerger.EpisodeResumeMatch bmEp6 =
                TvCrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        rawHist,
                        siteC,
                        videoC,
                        lineC,
                        ep6,
                        1,
                        "tv:95557",
                        "25853071",
                        "2019",
                        true);
        TvCrossSourceHistoryMerger.EpisodeResumeMatch bmTrailer =
                TvCrossSourceHistoryMerger.findBestBookmarkForEpisode(
                        rawHist,
                        siteC,
                        videoC,
                        lineC,
                        epTrailer,
                        2,
                        "tv:95557",
                        "25853071",
                        "2019",
                        true);
        check(
                bmEp5 != null
                        && bmEp5.fromCrossSource
                        && bmEp5.resumePositionMs == 1_230_000
                        && bmEp5.matchKind == TvCrossSourceHistoryMerger.MATCH_TMDB
                        && bmEp6 == null
                        && bmTrailer == null,
                "TvCrossSourceHistoryMerger.findBestBookmarkForEpisode resumes matching EP05 at 1,230,000ms while blocking EP06 and trailers");

        String continueSub =
                TvV17DetailScreen.formatContinuePlaySubtitle(
                        srcB, "云盘蓝光 · EP05", "跨源续播（来自 某源 · TMDB） · 20:30 / 45:00");
        check(
                continueSub.startsWith("跨源续播（来自 某源 · TMDB）：")
                        && continueSub.contains("20:30 / 45:00"),
                "TvV17DetailScreen.formatContinuePlaySubtitle displays cross-source provenance badge cleanly");

        check(
                TvSettingsRegistry.CAT_DATA_SYNC.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        TvCrossSourceHistoryMerger.SETTING_ROW_TAG))
                        && Prefs.KEYS.length == 46,
                "TvSettingsRegistry registers TV cross-source history sync in data_sync without altering 46 Prefs.KEYS");

        // 3. Transient expired-URL banner fix + fast player() retry before detail()+search()
        check(
                "正在刷新播放地址…".equals(PlaybackController.FRESH_RE_RESOLVE_STATUS_TEXT)
                        && !pbSrc.contains("a.playStatus.setText(\"播放地址已失效"),
                "PlaybackController replaces alarming startup '播放地址已失效' status with neutral '正在刷新播放地址…'");

        Cms.Site pluginSite = new Cms.Site();
        pluginSite.key = "pan_spider";
        pluginSite.api = "csp_Wogg";
        pluginSite.type = 3;
        Cms.Line panLine = new Cms.Line();
        panLine.name = "夸克原画";
        Cms.Episode tokenEp = new Cms.Episode();
        tokenEp.name = "第01集";
        tokenEp.url = "quark_fid_123456$$$token_abc";
        Cms.Line goLine = new Cms.Line();
        goLine.name = "夸克GO原画";
        Cms.Site cmsSite = new Cms.Site();
        cmsSite.key = "cms_http";
        cmsSite.api = "https://cms.example.test/api.php/provide/vod/";
        cmsSite.type = 1;
        check(
                PlaybackController.shouldAttemptFastPlayerReResolve(
                                pluginSite, panLine, tokenEp, "https://cdn.example.test/old.mp4")
                        && !PlaybackController.shouldAttemptFastPlayerReResolve(
                                cmsSite, panLine, tokenEp, "https://cdn.example.test/old.mp4")
                        && !PlaybackController.shouldAttemptFastPlayerReResolve(
                                pluginSite, goLine, tokenEp, "http://127.0.0.1:10078/old"),
                "PlaybackController.shouldAttemptFastPlayerReResolve targets plugin/netdisk lines and skips CMS & GO-proxy lines");

        Cms.Episode freshCdn = new Cms.Episode();
        freshCdn.url = "https://cdn.example.test/new_signed_token.mp4";
        Cms.Episode sameOldCdn = new Cms.Episode();
        sameOldCdn.url = "https://cdn.example.test/old.mp4";
        Cms.Episode dynamicProxy = new Cms.Episode();
        dynamicProxy.url = "http://127.0.0.1:9978/proxy?do=quark&id=123";
        Cms.Episode parseWeb = new Cms.Episode();
        parseWeb.url = "https://web.example.test/v/1";
        parseWeb.media.put("parse", 1);
        check(
                PlaybackController.isUsableFastPlayerReResolveResult(
                                freshCdn, "https://cdn.example.test/old.mp4")
                        && !PlaybackController.isUsableFastPlayerReResolveResult(
                                sameOldCdn, "https://cdn.example.test/old.mp4")
                        && PlaybackController.isUsableFastPlayerReResolveResult(
                                dynamicProxy, "http://127.0.0.1:9978/proxy?do=quark&id=123")
                        && !PlaybackController.isUsableFastPlayerReResolveResult(
                                parseWeb, "https://cdn.example.test/old.mp4"),
                "PlaybackController.isUsableFastPlayerReResolveResult accepts fresh URLs & dynamic proxy retries while rejecting stale static URLs & web parsers");
    }

    private static void checkAdversarialRedTeamFixes(Path root) throws Exception {
        // 1. Player, MPV lifecycle, telemetry honesty, and MoreSheet API 23 / focus safety
        String moreSheetSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvPlayerMoreSheet.java");
        String controlsSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackControls.java");
        String mpvSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java");
        String pbSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/PlaybackController.java");
        String seekSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvSeekFramePreview.java");
        String movieSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MoviePlayer.java");

        check(
                !moreSheetSrc.contains("java.util.function.BiConsumer")
                        && moreSheetSrc.contains("interface SectionRenderer")
                        && moreSheetSrc.contains("renderingSection[0]")
                        && moreSheetSrc.contains("onClosed")
                        && moreSheetSrc.contains("onCancelBack")
                        && controlsSrc.contains("dialogOpen = false;"),
                "TvPlayerMoreSheet avoids API 23 BiConsumer crash, guards re-entrant tab switches, and always clears dialogOpen");

        check(
                mpvSrc.contains("AtomicInteger initState")
                        && mpvSrc.contains("catch (Throwable")
                        && mpvSrc.contains("!\"null\".equalsIgnoreCase(currentVo)")
                        && mpvSrc.contains("!\"null\".equalsIgnoreCase(text)")
                        && mpvSrc.contains("hdr_compute_peak")
                        && mpvSrc.contains("target_colorspace_hint")
                        && movieSrc.contains("lastSurfaceWidth"),
                "MpvPlayer fixes lease-abort race, vo=null false readiness, Throwable leak, truthful HDR telemetry, and MoviePlayer caches DV5 surface size");

        org.json.JSONObject mpvHdrOff = new org.json.JSONObject();
        mpvHdrOff.put("engine", "mpv");
        mpvHdrOff.put("playing", true);
        mpvHdrOff.put("vo", "gpu");
        mpvHdrOff.put("width", 3840);
        mpvHdrOff.put("height", 2160);
        mpvHdrOff.put("video_mime", "hevc");
        mpvHdrOff.put("mpv_primaries", "bt.2020");
        mpvHdrOff.put("mpv_gamma", "pq");
        mpvHdrOff.put("hdr_tone_mapping", false);
        mpvHdrOff.put("hdr_compute_peak", "no");
        mpvHdrOff.put("target_colorspace_hint", "no");
        TvPlaybackTelemetry.Snapshot mpvOffSnap =
                TvPlaybackTelemetry.buildSnapshot(mpvHdrOff, new TvPlaybackTelemetry.HostContext());
        TvPlaybackTelemetry.Card mpvOffVideo = mpvOffSnap.findCard(TvPlaybackTelemetry.CARD_VIDEO);
        String mpvOffHdrVal = "";
        if (mpvOffVideo != null) {
            for (TvPlaybackTelemetry.Row r : mpvOffVideo.rows) {
                if ("HDR 管线".equals(r.label)) mpvOffHdrVal = r.value;
            }
        }
        check(
                mpvOffHdrVal.contains("OpenGL ES") && !mpvOffHdrVal.contains("直通"),
                "TvPlaybackTelemetry never falsely reports HDR passthrough on MPV when target-colorspace-hint is off (got "
                        + mpvOffHdrVal
                        + ")");

        Cms.Episode jxEp = new Cms.Episode();
        jxEp.url = "https://web.example.test/play";
        jxEp.media.put("jx", 1);
        check(
                !PlaybackController.isUsableFastPlayerReResolveResult(
                                jxEp, "https://cdn.example.test/old.mp4")
                        && pbSrc.contains("_fastPlayerReResolve")
                        && pbSrc.contains("DanmuOwnership.GLOBAL.bindThreadScope")
                        && pbSrc.contains("if (!a.privateMode")
                        && seekSrc.contains("private volatile boolean closed"),
                "PlaybackController rejects jx=1 fast retry, preserves full fallback & DanmuOwnership/privacy isolation, and TvSeekFramePreview guards closed/warmRetriever");

        // 2. Cookie sync: real-length tyAuth/p123Auth, aliyun.json isolation, complete purge,
        // LocalProxy DuoDuo isolation
        String tyNorm =
                NetdiskCookieSync.normalizeCredentialValue("189", "13812345678|mySecretPass");
        String p123Norm =
                NetdiskCookieSync.normalizeCredentialValue("123", "13900001111|pass123456");
        check(
                tyNorm.startsWith("{")
                        && tyNorm.contains("\"username\":\"13812345678\"")
                        && tyNorm.contains("\"password\":\"mySecretPass\"")
                        && p123Norm.startsWith("{")
                        && p123Norm.contains("\"username\":\"13900001111\""),
                "NetdiskCookieSync.normalizeCredentialValue converts real-length tyAuth/p123Auth pipe credentials into canonical JSON");

        Path tmpSync = Files.createTempDirectory("marco_adv_sync_");
        try {
            java.io.File tvDir = tmpSync.resolve("TV").toFile();
            java.io.File duoduoDir = tmpSync.resolve("DuoDuo").toFile();
            java.io.File filesDir = tmpSync.resolve("files").toFile();
            tvDir.mkdirs();
            duoduoDir.mkdirs();
            filesDir.mkdirs();
            java.io.File peizhi = new java.io.File(tvDir, "peizhi.json");
            Files.write(
                    peizhi.toPath(),
                    "{\"tyAuth\":\"13812345678|mySecretPass\",\"p123Auth\":\"13900001111|pass123456\"}"
                            .getBytes(StandardCharsets.UTF_8));
            java.util.Map<String, String> harvested =
                    NetdiskCookieSync.harvestDirectorySet(
                            Collections.singletonList(tvDir), Collections.emptyList());
            check(
                    harvested.get("189") != null
                            && harvested.get("189").startsWith("{")
                            && harvested.get("123") != null
                            && harvested.get("123").startsWith("{"),
                    "harvestDirectorySet preserves canonical JSON for real-length tyAuth/p123Auth without recursive clobber");

            // Mirroring must NOT leak tyAuth/p123Auth into aliyun.json or unrelated JSONs
            java.io.File aliyunJson = new java.io.File(tvDir, "aliyun.json");
            Files.write(
                    aliyunJson.toPath(),
                    "{\"refresh_token\":\"old_token_1234567890\"}"
                            .getBytes(StandardCharsets.UTF_8));
            java.io.File unrelatedJson = new java.io.File(tvDir, "local_config.json");
            Files.write(
                    unrelatedJson.toPath(),
                    "{\"custom\":\"keep\"}".getBytes(StandardCharsets.UTF_8));
            java.util.Map<String, String> vault = new java.util.LinkedHashMap<>();
            vault.put("ali", "fresh_ali_refresh_token_1234567890");
            vault.put("189", tyNorm);
            vault.put("123", p123Norm);
            vault.put("quark", "__pus=adv_q_1; __puus=adv_q_2");
            NetdiskCookieSync.mirrorVaultToDirectories(
                    vault,
                    Collections.singletonList(tvDir),
                    Collections.emptyList(),
                    Collections.singletonList(tvDir));
            String aliText =
                    new String(Files.readAllBytes(aliyunJson.toPath()), StandardCharsets.UTF_8);
            String unrelatedText =
                    new String(Files.readAllBytes(unrelatedJson.toPath()), StandardCharsets.UTF_8);
            check(
                    aliText.contains("fresh_ali_refresh_token_1234567890")
                            && !aliText.contains("tyAuth")
                            && !aliText.contains("p123Auth")
                            && !unrelatedText.contains("tyAuth")
                            && !unrelatedText.contains("p123Auth"),
                    "mirrorVaultToDirectories keeps tyAuth/p123Auth out of aliyun.json and unrelated JSON configs");

            // Drpy & Python cache mirror + purge completeness
            java.io.File drpySite = new java.io.File(filesDir, "catpaw/drpy-state/site1");
            drpySite.mkdirs();
            java.io.File drpyLocal = new java.io.File(drpySite, "local.json");
            Files.write(
                    drpyLocal.toPath(),
                    "{\"quark_cookie\":\"old_q=1\",\"other_key\":\"keep\"}"
                            .getBytes(StandardCharsets.UTF_8));
            NetdiskCookieSync.mirrorToDrpyAndPythonCaches(filesDir, vault);
            NetdiskCookieSync.clearDriveFromDrpyAndPythonCaches(filesDir, "quark");
            String pyAfter =
                    new String(
                            Files.readAllBytes(
                                    new java.io.File(filesDir, "py-cache/shared_cookies.json")
                                            .toPath()),
                            StandardCharsets.UTF_8);
            String drpyAfter =
                    new String(Files.readAllBytes(drpyLocal.toPath()), StandardCharsets.UTF_8);
            check(
                    !pyAfter.contains("adv_q_1")
                            && pyAfter.contains("fresh_ali_refresh_token_1234567890")
                            && !drpyAfter.contains("adv_q_1")
                            && drpyAfter.contains("\"other_key\":\"keep\""),
                    "clearDriveFromDrpyAndPythonCaches scrubs logged-out drive from py-cache & drpy-state while preserving other drives");

            // LocalProxy DuoDuo strict isolation + .quark_user whitelist
            java.io.File tvQuark = new java.io.File(tvDir, ".quark");
            java.io.File tvPgUser = new java.io.File(tvDir, ".quark_user");
            Files.write(tvQuark.toPath(), "__pus=tv_plain".getBytes(StandardCharsets.UTF_8));
            Files.write(
                    tvPgUser.toPath(),
                    "{\"cookie\":\"__pus=pg\"}".getBytes(StandardCharsets.UTF_8));
            List<java.io.File> proxyRoots = Arrays.asList(tvDir, duoduoDir);
            check(
                    LocalProxy.resolveSandboxedTvFile("/file/DuoDuo/.quark", proxyRoots) == null
                            && tvPgUser.equals(
                                    LocalProxy.resolveSandboxedTvFile(
                                            "/file/TV/.quark_user", proxyRoots)),
                    "LocalProxy strictly isolates /file/DuoDuo/ from TV/ fallback and whitelists .quark_user");
        } finally {
            deleteTree(tmpSync.toFile());
        }

        // 3. WatchHistory & TvCrossSourceHistoryMerger adversarial guards
        check(
                "[]".equals(WatchHistory.upsert("[]", null)),
                "WatchHistory.upsert safely ignores null/invalid entries without NPE");

        WatchHistory.Entry sUnlabeled = new WatchHistory.Entry();
        sUnlabeled.site = "site_a";
        sUnlabeled.id = "v1";
        sUnlabeled.title = "庆余年";
        sUnlabeled.episode = "第01集";
        sUnlabeled.tmdbKey = "tv:95557";
        sUnlabeled.mediaYear = "2019";
        sUnlabeled.updated = 100L;
        WatchHistory.Entry sTwo = new WatchHistory.Entry();
        sTwo.site = "site_b";
        sTwo.id = "v2";
        sTwo.title = "庆余年 第二季";
        sTwo.episode = "第01集";
        sTwo.tmdbKey = "tv:95557";
        sTwo.mediaYear = "2024";
        sTwo.updated = 200L;
        check(
                TvCrossSourceHistoryMerger.matchKind(
                                TvCrossSourceHistoryMerger.extractIdentity(sUnlabeled),
                                TvCrossSourceHistoryMerger.extractIdentity(sTwo))
                        == TvCrossSourceHistoryMerger.MATCH_NONE,
                "TvCrossSourceHistoryMerger rejects merging unlabeled S1 with explicit S2 under same tv: TMDB key");

        // Embedded title years must NEVER be stripped or falsely merge unrelated works
        WatchHistory.Entry reply1997 = new WatchHistory.Entry();
        reply1997.site = "a";
        reply1997.id = "1";
        reply1997.title = "请回答1997";
        WatchHistory.Entry reply1994 = new WatchHistory.Entry();
        reply1994.site = "b";
        reply1994.id = "2";
        reply1994.title = "请回答1994";
        WatchHistory.Entry reply1988 = new WatchHistory.Entry();
        reply1988.site = "c";
        reply1988.id = "3";
        reply1988.title = "请回答1988";
        WatchHistory.Entry br2049 = new WatchHistory.Entry();
        br2049.site = "d";
        br2049.id = "4";
        br2049.title = "银翼杀手2049";
        WatchHistory.Entry movie1917 = new WatchHistory.Entry();
        movie1917.site = "e";
        movie1917.id = "5";
        movie1917.title = "1917";
        TvCrossSourceHistoryMerger.WorkIdentity id97 =
                TvCrossSourceHistoryMerger.extractIdentity(reply1997);
        TvCrossSourceHistoryMerger.WorkIdentity id94 =
                TvCrossSourceHistoryMerger.extractIdentity(reply1994);
        TvCrossSourceHistoryMerger.WorkIdentity id88 =
                TvCrossSourceHistoryMerger.extractIdentity(reply1988);
        TvCrossSourceHistoryMerger.WorkIdentity id2049 =
                TvCrossSourceHistoryMerger.extractIdentity(br2049);
        TvCrossSourceHistoryMerger.WorkIdentity id1917 =
                TvCrossSourceHistoryMerger.extractIdentity(movie1917);
        check(
                "请回答1997".equals(id97.normalizedBaseTitle)
                        && id97.year.isEmpty()
                        && "请回答1994".equals(id94.normalizedBaseTitle)
                        && "请回答1988".equals(id88.normalizedBaseTitle)
                        && "银翼杀手2049".equals(id2049.normalizedBaseTitle)
                        && "1917".equals(id1917.normalizedBaseTitle)
                        && TvCrossSourceHistoryMerger.matchKind(id97, id94)
                                == TvCrossSourceHistoryMerger.MATCH_NONE
                        && TvCrossSourceHistoryMerger.matchKind(id97, id88)
                                == TvCrossSourceHistoryMerger.MATCH_NONE,
                "TvCrossSourceHistoryMerger preserves embedded title years (请回答1997/1994/1988, 银翼杀手2049, 1917)");

        // Cross-source episode resume: reject S2 candidate against unlabeled S1 & reject 上集 vs 正片
        // on single-ep line
        Cms.Video s2Vid = new Cms.Video();
        s2Vid.title = "庆余年 第二季";
        Cms.Line singleLine = new Cms.Line();
        singleLine.name = "蓝光";
        Cms.Episode ep1 = new Cms.Episode();
        ep1.name = "第01集";
        singleLine.episodes.add(ep1);
        WatchHistory.Entry bmUnlabeledS1 = new WatchHistory.Entry();
        bmUnlabeledS1.title = "庆余年";
        bmUnlabeledS1.episode = "第01集";
        bmUnlabeledS1.position = 120_000;
        bmUnlabeledS1.duration = 2_000_000;
        Cms.Video partVid = new Cms.Video();
        partVid.title = "沙丘";
        Cms.Line partLine = new Cms.Line();
        partLine.name = "主线";
        Cms.Episode fullEp = new Cms.Episode();
        fullEp.name = "正片";
        partLine.episodes.add(fullEp);
        WatchHistory.Entry bmUpper = new WatchHistory.Entry();
        bmUpper.title = "沙丘";
        bmUpper.episode = "上集";
        bmUpper.position = 300_000;
        bmUpper.duration = 2_000_000;
        check(
                HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                        s2Vid, singleLine, ep1, 0, bmUnlabeledS1)
                                == 0
                        && HistoryResumeMatcher.resolveCrossSourceEpisodeResumeMs(
                                        partVid, partLine, fullEp, 0, bmUpper)
                                == 0,
                "HistoryResumeMatcher blocks S2 vs unlabeled S1 and blocks 上集 vs 正片 even on 1-episode lines");

        // Linked deletion must expand cross-device aliases of matched cross-source siblings
        WatchHistory.Entry aliasOld = new WatchHistory.Entry();
        aliasOld.site = "depot1::pan_site::11223344";
        aliasOld.id = "vid_pan";
        aliasOld.title = "三体";
        aliasOld.tmdbKey = "tv:108545";
        aliasOld.updated = 100L;
        WatchHistory.Entry aliasNew = new WatchHistory.Entry();
        aliasNew.site = "pan_site::aabbccdd";
        aliasNew.id = "vid_pan";
        aliasNew.title = "三体";
        aliasNew.tmdbKey = "tv:108545";
        aliasNew.updated = 200L;
        WatchHistory.Entry otherSrc = new WatchHistory.Entry();
        otherSrc.site = "cms_site";
        otherSrc.id = "vid_cms";
        otherSrc.title = "三体";
        otherSrc.tmdbKey = "tv:108545";
        otherSrc.updated = 300L;
        List<String> delKeys =
                TvCrossSourceHistoryMerger.matchingKeysForRemoval(
                        Arrays.asList(aliasOld, aliasNew, otherSrc), otherSrc, null, true);
        check(
                delKeys.contains(aliasOld.key())
                        && delKeys.contains(aliasNew.key())
                        && delKeys.contains(otherSrc.key()),
                "matchingKeysForRemoval removes cross-device aliases of matched cross-source siblings without leaving zombie rows");

        // SourceController.isDedicatedConfigSite must not match arbitrary HTTP script URLs with
        // /config/
        Cms.Site httpCfgSite = new Cms.Site();
        httpCfgSite.key = "vod_js";
        httpCfgSite.name = "普通影视";
        httpCfgSite.api = "https://cdn.example.test/config/vod.js";
        check(
                !SourceController.isDedicatedConfigSite(httpCfgSite),
                "SourceController.isDedicatedConfigSite ignores ordinary HTTP script URLs containing /config/");

        // 4. Detail Drawer dedupe, Search Suggest anti-hijack & JSON null guard, Settings Registry,
        // Shadow & Cache
        Cms.Site dupSite = new Cms.Site();
        dupSite.key = "dup_k";
        dupSite.name = "重复源";
        Cms.Video vA = new Cms.Video();
        vA.id = "1";
        vA.title = "片A";
        Cms.Video vB = new Cms.Video();
        vB.id = "2";
        vB.title = "片A";
        List<TvDetailHost.SourceCandidate> deduped =
                TvDetailSourceDrawer.buildDisplayCandidates(
                        dupSite,
                        vA,
                        Arrays.asList(
                                new TvDetailHost.SourceCandidate(dupSite, vA, vA, 100, 10L),
                                new TvDetailHost.SourceCandidate(dupSite, vB, vB, 90, 20L)));
        check(
                deduped.size() == 1,
                "TvDetailSourceDrawer.buildDisplayCandidates deduplicates repeated site.key candidates");

        Path assets = root.resolve("android-tv/src/main/assets/search");
        PhoneticSearchIndex phonetic =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        Files.newInputStream(assets.resolve("title-phrases.txt")));
        List<String> nullSafeParsed =
                TvOnlineSuggest.parseIqiyiSuggestJson(
                        "{\"data\":[{\"name\":null,\"doc_id\":null},{\"aid\":123,\"name\":\"三叉戟\",\"doc_id\":null}]}",
                        "scj",
                        phonetic,
                        8);
        check(
                nullSafeParsed.equals(Collections.singletonList("三叉戟")),
                "TvOnlineSuggest ignores JSON null name/doc_id without creating literal 'null' chips");
        check(
                ""
                                .equals(
                                        TvOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("NBA季后赛"),
                                                "nba",
                                                phonetic,
                                                false,
                                                true))
                        && ""
                                .equals(
                                        TvOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("我是传奇"),
                                                "scj",
                                                phonetic,
                                                false,
                                                true))
                        && "复仇者联盟4"
                                .equals(
                                        TvOnlineSuggest.selectAutoPrediction(
                                                Collections.singletonList("复仇者联盟4"),
                                                "fl4",
                                                phonetic,
                                                true,
                                                true)),
                "TvOnlineSuggest.selectAutoPrediction prevents ASCII/unrelated hijack while supporting verified numeric alias fl4 -> 复仇者联盟4");

        check(
                TvSettingsRegistry.CAT_SOURCES.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + Prefs.CATPAW_NODE_ENABLED))
                        && TvSettingsRegistry.CAT_PLAYBACK.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + Prefs.TV_MPV_PASSTHROUGH))
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + Prefs.TV_DETAIL_ARTWORK))
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag("setting-tmdb-artwork"))
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + TvHomeRecommendationPolicy.CATEGORY_KEY))
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + TvHomeRecommendationPolicy.GREEN_KEY))
                        && TvSettingsRegistry.CAT_DATA_SYNC.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "settings-restore-safe-copy")),
                "TvSettingsRegistry registers all 7 previously missing setting row tags");

        String subOverlaySrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/SubtitleOverlayView.java");
        String privacySrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/PrivacySpace.java");
        String mainSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                subOverlaySrc.contains("UiCompat.safeShadowRadius(")
                        && privacySrc.contains("TvOnlineSuggest.clearCache()")
                        && mainSrc.contains("NetdiskQrBubble.dismissActive(false)")
                        && mainSrc.contains("TvMediaBadgePacks.clearCache()"),
                "SubtitleOverlayView guards shadow radius, PrivacySpace clears suggest cache, and MainActivity cleans up QR bubble & badge cache");
    }

    private static void checkSixItemTvUpgrades(Path root) throws Exception {
        // Item 1: Android 6 Canvas vector icon replacement
        check(
                "开始播放".equals(TvUiIcon.stripSymbolGlyphs("► 开始播放"))
                        && "切源 / 线路".equals(TvUiIcon.stripSymbolGlyphs("⇄ 切源 / 线路 ▾"))
                        && "视图：紧凑格".equals(TvUiIcon.stripSymbolGlyphs("⊞ 视图：紧凑格"))
                        && "全源搜索".equals(TvUiIcon.stripSymbolGlyphs("🔍 全源搜索"))
                        && "选季".equals(TvUiIcon.stripSymbolGlyphs("☰ 选季 ▾")),
                "TvUiIcon.stripSymbolGlyphs cleanly removes tofu-prone Unicode symbols while preserving readable labels");

        Cms.Site testSite = new Cms.Site();
        testSite.key = "k1";
        testSite.name = "夸克4K";
        Cms.Video testVid = new Cms.Video();
        testVid.id = "v1";
        testVid.title = "光环";
        Cms.Line testLine = new Cms.Line();
        testLine.name = "原画";
        testVid.lines.add(testLine);
        String heroLbl = TvDetailSourceDrawer.formatHeroTriggerLabel(testSite, testVid, 0, 3);
        check(
                !heroLbl.startsWith("⇄") && !heroLbl.endsWith("▾") && heroLbl.contains("3源"),
                "TvDetailSourceDrawer.formatHeroTriggerLabel omits Unicode arrows/chevrons (uses TvUiIcon)");

        // Item 2 & 3: Prefs.KEYS invariant & hardware-capable tunneled playback under Advanced
        // Unlock
        check(Prefs.KEYS.length == 46, "Prefs.KEYS length stays strictly at 46");
        TvHardwareCapability.Report low15gWithTunnel =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                28,
                                1500L * 1024L * 1024L,
                                192,
                                256L * 1024L * 1024L,
                                false,
                                4,
                                3,
                                1,
                                true,
                                1,
                                true,
                                false,
                                "",
                                true,
                                false));
        check(
                low15gWithTunnel.tunneledPlayback.marginal
                        && low15gWithTunnel.detailArtwork.supported,
                "1.5GB TV with genuine HW tunneled codec exposes tunneledPlayback in Advanced Unlock and keeps detailArtwork open");

        // Item 4: Standalone Netdisk Center, File Browser Client & Source Netdisk Enablement Compat
        check(
                TvNetdiskDriveClient.supportsDirectBrowse("quark")
                        && TvNetdiskDriveClient.supportsDirectBrowse("uc")
                        && TvNetdiskDriveClient.supportsDirectBrowse("ali")
                        && TvNetdiskDriveClient.supportsDirectBrowse("baidu")
                        && TvNetdiskDriveClient.supportsDirectBrowse("115")
                        && !TvNetdiskDriveClient.supportsDirectBrowse("pikpak")
                        && "0".equals(TvNetdiskDriveClient.defaultRootFolderId("quark"))
                        && "/".equals(TvNetdiskDriveClient.defaultRootFolderId("baidu"))
                        && "root".equals(TvNetdiskDriveClient.defaultRootFolderId("ali")),
                "TvNetdiskDriveClient supports direct browse for quark/uc/ali/baidu/115 with proper root IDs");

        TvNetdiskDriveClient.FolderPage qPage =
                TvNetdiskDriveClient.parseQuarkListJson(
                        "{\"status\":200,\"code\":0,\"data\":{\"list\":["
                                + "{\"fid\":\"f10\",\"file_name\":\"光环.S01E10.mkv\",\"dir\":false,\"size\":2147483648},"
                                + "{\"fid\":\"d1\",\"file_name\":\"剧集目录\",\"dir\":true,\"size\":0},"
                                + "{\"fid\":\"f2\",\"file_name\":\"光环.S01E02.mkv\",\"dir\":false,\"size\":1073741824},"
                                + "{\"fid\":\"s2\",\"file_name\":\"光环.S01E02.chs.srt\",\"dir\":false,\"size\":42000}"
                                + "]},\"metadata\":{\"_total\":4}}",
                        1);
        check(
                qPage.items.size() == 4
                        && qPage.items.get(0).isDir
                        && "光环.S01E02.mkv".equals(qPage.items.get(1).name)
                        && "光环.S01E10.mkv".equals(qPage.items.get(2).name)
                        && "光环.S01E02.chs.srt".equals(qPage.items.get(3).name),
                "TvNetdiskDriveClient.parseQuarkListJson sorts folders first, then videos naturally (E02 before E10), then subtitles");

        List<TvNetdiskDriveClient.DriveItem> matchedSubs =
                TvNetdiskDriveClient.matchSiblingSubtitles(qPage.items.get(1), qPage.items);
        check(
                matchedSubs.size() == 1 && "s2".equals(matchedSubs.get(0).id),
                "TvNetdiskDriveClient matches sibling subtitle by stem/episode number");

        TvNetdiskDriveClient.FolderPlaybackBundle bundle =
                TvNetdiskDriveClient.buildFolderEpisodeVideo(
                        "quark", "夸克网盘", "光环第一季", qPage.items, qPage.items.get(2));
        check(
                bundle.site != null
                        && "tvnetdisk://quark".equals(bundle.site.api)
                        && bundle.line != null
                        && bundle.line.episodes.size() == 2
                        && bundle.episodeIndex == 1,
                "TvNetdiskDriveClient builds whole-folder playlist on virtual tvnetdisk:// site targeting clicked episode");

        List<TvNetdiskDriveClient.DriveItem> decodedSubs = new java.util.ArrayList<>();
        TvNetdiskDriveClient.DriveItem decodedEp =
                TvNetdiskDriveClient.decodeEpisodePayload(
                        bundle.line.episodes.get(0).url, decodedSubs);
        check(
                decodedEp != null
                        && "f2".equals(decodedEp.id)
                        && "quark".equals(decodedEp.driveKey)
                        && decodedSubs.size() == 1
                        && "s2".equals(decodedSubs.get(0).id),
                "TvNetdiskDriveClient episode payload roundtrips file metadata and sibling subtitles");

        TvNetdiskDriveClient.FolderPage aliPage =
                TvNetdiskDriveClient.parseAliListJson(
                        "{\"items\":[{\"file_id\":\"a1\",\"name\":\"电影\",\"type\":\"folder\"},{\"file_id\":\"a2\",\"name\":\"Demo.4K.mp4\",\"type\":\"file\",\"size\":5000000}],\"next_marker\":\"m2\"}",
                        "drv_res");
        TvNetdiskDriveClient.FolderPage baiduPage =
                TvNetdiskDriveClient.parseBaiduListJson(
                        "{\"errno\":0,\"list\":[{\"fs_id\":101,\"server_filename\":\"剧集\",\"path\":\"/剧集\",\"isdir\":1},{\"fs_id\":102,\"server_filename\":\"ep1.mp4\",\"path\":\"/ep1.mp4\",\"isdir\":0,\"size\":999}]}",
                        1);
        TvNetdiskDriveClient.FolderPage p115Page =
                TvNetdiskDriveClient.parse115ListJson(
                        "{\"state\":true,\"count\":2,\"data\":[{\"cid\":\"c1\",\"n\":\"4K目录\"},{\"fid\":\"f1\",\"pc\":\"pc_abc\",\"n\":\"movie.mkv\",\"s\":8888}]}",
                        1);
        check(
                aliPage.items.size() == 2
                        && aliPage.hasMore
                        && "m2".equals(aliPage.nextCursor)
                        && baiduPage.items.size() == 2
                        && p115Page.items.size() == 2
                        && "pc_abc".equals(p115Page.items.get(1).pickCode),
                "TvNetdiskDriveClient parses Aliyun, Baidu, and 115 folder listings accurately");

        Cms.Video enableCard1 = new Cms.Video();
        enableCard1.title = "启用网盘";
        enableCard1.action = "pankaiguan";
        Cms.Video enableCard2 = new Cms.Video();
        enableCard2.title = "夸克网盘启用开关";
        enableCard2.action = "quark_switch";
        check(
                AccountPanel.isSourceNetdiskEnableCard(enableCard1)
                        && !AccountPanel.isRedundantEmbeddedNetdiskCard(enableCard1)
                        && AccountPanel.isSourceNetdiskEnableCard(enableCard2)
                        && !AccountPanel.isRedundantEmbeddedNetdiskCard(enableCard2)
                        && TvNetdiskCenterScreen.findSourceNetdiskEnableCard(
                                        Arrays.asList(testVid, enableCard1))
                                == enableCard1,
                "Source netdisk enablement cards (启用网盘 / pankaiguan / per-drive enable switches) are never filtered out and are directly invokable");

        String accSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/AccountPanel.java");
        String scSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/SourceController.java");
        String mainSrc2 =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        String centerSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvNetdiskCenterScreen.java");
        String browserSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvNetdiskFileBrowserScreen.java");
        check(
                accSrc.contains("TvNetdiskCenterScreen.open(a)")
                        && scSrc.contains("TvNetdiskDriveClient.ENGINE_PREFIX")
                        && mainSrc2.contains("TvNetdiskFileBrowserScreen.handleBackPressed(this)")
                        && centerSrc.contains("account-open-file-browser")
                        && centerSrc.contains("\"enableNetdiskToggle\"")
                        && browserSrc.contains("TvNetdiskDriveClient.listFolder"),
                "Standalone TV Netdisk Center, File Browser subpage, and tvnetdisk:// engine are wired across AccountPanel/SourceController/MainActivity");

        // Item 5: Detail Episode View global persistence & single bottom source switcher
        check(
                TvV17DetailScreen.normalizeEpisodeViewMode(0) == 0
                        && TvV17DetailScreen.normalizeEpisodeViewMode(1) == 1
                        && TvV17DetailScreen.normalizeEpisodeViewMode(99) == -1
                        && !TvV17DetailScreen.resolveUseCompactEpisodeGrid(true, 0, true)
                        && TvV17DetailScreen.resolveUseCompactEpisodeGrid(true, 1, false)
                        && TvV17DetailScreen.resolveUseCompactEpisodeGrid(false, 0, false)
                        && !TvV17DetailScreen.resolveUseCompactEpisodeGrid(true, -1, false)
                        && TvV17DetailScreen.resolveUseCompactEpisodeGrid(true, -1, true),
                "TvV17DetailScreen resolves global persisted episode view modes (0=cards, 1=compact, -1=auto)");
        String epDrawerLbl =
                TvV17DetailScreen.formatEpisodesSourceDrawerLabel(testSite, testVid, 0, 3);
        String detSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvV17DetailScreen.java");
        check(
                epDrawerLbl.contains("切源")
                        && epDrawerLbl.contains("3源")
                        && detSrc.contains("Prefs.TV_DETAIL_EPISODE_VIEW")
                        && detSrc.contains("sourceDrawerBtn.setVisibility(View.GONE)")
                        && detSrc.contains("TvUiIcon.attach("),
                "Detail screen persists episode view globally, hides duplicate top source button, and formats bottom source switcher with TvUiIcon");

        // Item 6: Home card title font size & weight settings
        check(
                TvV17PosterCard.clampHomeTitleSizeSp(8) == 11
                        && TvV17PosterCard.clampHomeTitleSizeSp(13) == 13
                        && TvV17PosterCard.clampHomeTitleSizeSp(24) == 17
                        && TvV17PosterCard.clampHomeTitleWeight(-1) == 0
                        && TvV17PosterCard.clampHomeTitleWeight(1) == 1
                        && TvV17PosterCard.clampHomeTitleWeight(5) == 2
                        && TvV17PosterCard.computeHomeCardTitleHeightDp(11) >= 26
                        && TvV17PosterCard.computeHomeCardTitleHeightDp(17)
                                > TvV17PosterCard.computeHomeCardTitleHeightDp(13)
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + Prefs.TV_HOME_CARD_TITLE_SIZE_SP))
                        && TvSettingsRegistry.CAT_APPEARANCE_REMOTE.equals(
                                TvSettingsRegistry.categoryIdForRowTag(
                                        "setting-" + Prefs.TV_HOME_CARD_TITLE_WEIGHT)),
                "Home card title size/weight helpers clamp safely, scale row height, and register in TvSettingsRegistry");
        String homeSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/HomeScreen.java");
        check(
                homeSrc.contains("Prefs.TV_HOME_CARD_TITLE_SIZE_SP")
                        && homeSrc.contains("Prefs.TV_HOME_CARD_TITLE_WEIGHT")
                        && homeSrc.contains("TvV17PosterCard.applyHomeCardTitleStyle("),
                "HomeScreen applies configured title font size/weight across cards and invalidates retained cache");
    }

    private static void checkTvSoundbarAndHisenseEarcPassthrough(Path root) throws Exception {
        // 1. Exact real-device Hisense VIDAA eARC case:
        //    AudioManager.getDevices(OUTPUTS) returns only type=2 (TYPE_BUILTIN_SPEAKER)
        //    name="VIDAA_TV" enc=[32(AV3A), 2(PCM), 18(EAC3_JOC), 5(AC3), 6(EAC3)]
        TvHardwareCapability.OutputDeviceSnapshot hisenseVidaaSpeaker =
                new TvHardwareCapability.OutputDeviceSnapshot(
                        TvHardwareCapability.DEVICE_TYPE_BUILTIN_SPEAKER,
                        "VIDAA_TV",
                        new int[] {32, 2, 18, 5, 6});

        // 1a. Works even when SELinux blocks untrusted_app from reading persist.tv.* properties
        TvHardwareCapability.PassthroughProbe vidaaNoProps =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(hisenseVidaaSpeaker),
                        null,
                        null,
                        null,
                        "",
                        false,
                        false);
        check(
                vidaaNoProps.supported()
                        && vidaaNoProps.viaTvSpeakerHal
                        && !vidaaNoProps.viaOemArcProp
                        && "AC3/E-AC3".equals(vidaaNoProps.summary)
                        && "ac3,eac3".equals(vidaaNoProps.mpvSpdifFormats)
                        && vidaaNoProps.verifiedAudioApiEncodings.length == 3,
                "Hisense VIDAA speaker HAL (type=2 enc=[32,2,18,5,6]) unlocks AC3/E-AC3 passthrough even without persist.* properties");

        // 1b. With Hisense persist.tv.sound_output="HDMI eARC" & persist.sys.arc_connect="earc_on"
        String hisenseRoute =
                TvHardwareCapability.parseOemExternalAudioRoute("HDMI eARC", "earc_on");
        check("HDMI eARC".equals(hisenseRoute), "parseOemExternalAudioRoute detects HDMI eARC");
        TvHardwareCapability.PassthroughProbe vidaaWithProps =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(hisenseVidaaSpeaker),
                        null,
                        null,
                        null,
                        hisenseRoute,
                        false,
                        false);
        check(
                vidaaWithProps.supported()
                        && vidaaWithProps.viaOemArcProp
                        && "HDMI eARC · AC3/E-AC3".equals(vidaaWithProps.summary)
                        && "ac3,eac3".equals(vidaaWithProps.mpvSpdifFormats)
                        && vidaaWithProps.verifiedAudioApiEncodings.length == 3,
                "Hisense VIDAA with eARC system properties reports HDMI eARC · AC3/E-AC3 and ac3,eac3");

        // 2. Stereo-only built-in TV speaker (enc=[2] or empty) MUST stay locked (zero false
        // positives)
        TvHardwareCapability.OutputDeviceSnapshot stereoSpeaker =
                new TvHardwareCapability.OutputDeviceSnapshot(
                        TvHardwareCapability.DEVICE_TYPE_BUILTIN_SPEAKER,
                        "TV_SPEAKER",
                        new int[] {2});
        TvHardwareCapability.PassthroughProbe stereoOnly =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(stereoSpeaker),
                        new int[] {2},
                        null,
                        null,
                        TvHardwareCapability.parseOemExternalAudioRoute("TV Speaker", "off"),
                        false,
                        false);
        check(
                !stereoOnly.supported()
                        && stereoOnly.summary.isEmpty()
                        && stereoOnly.mpvSpdifFormats.isEmpty()
                        && stereoOnly.verifiedAudioApiEncodings.length == 0,
                "Stereo-only TV speaker stays locked as 未接功放 with zero false positives");

        // 3. Optical / coaxial S/PDIF (TYPE_LINE_DIGITAL=6) with explicit encodings & IEC61937-only
        TvHardwareCapability.OutputDeviceSnapshot opticalSpdif =
                new TvHardwareCapability.OutputDeviceSnapshot(
                        TvHardwareCapability.DEVICE_TYPE_LINE_DIGITAL,
                        "OPTICAL",
                        new int[] {2, 5, 7});
        TvHardwareCapability.PassthroughProbe opticalProbe =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(opticalSpdif),
                        null,
                        null,
                        null,
                        "",
                        false,
                        false);
        check(
                opticalProbe.supported()
                        && "光纤 · AC3/DTS".equals(opticalProbe.summary)
                        && "ac3,dts".equals(opticalProbe.mpvSpdifFormats),
                "Optical/coaxial TYPE_LINE_DIGITAL sink unlocks AC3/DTS passthrough");

        TvHardwareCapability.OutputDeviceSnapshot opticalIecOnly =
                new TvHardwareCapability.OutputDeviceSnapshot(
                        TvHardwareCapability.DEVICE_TYPE_LINE_DIGITAL,
                        "OPTICAL_IEC",
                        new int[] {13});
        TvHardwareCapability.PassthroughProbe opticalIecProbe =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(opticalIecOnly),
                        null,
                        null,
                        null,
                        "",
                        false,
                        false);
        check(
                opticalIecProbe.supported() && "ac3,dts".equals(opticalIecProbe.mpvSpdifFormats),
                "Optical TYPE_LINE_DIGITAL with IEC61937-only falls back to AC3/DTS");

        // 4. Direct playback probe (API 29-36) & legacy ACTION_HDMI_AUDIO_PLUG sticky broadcast
        TvHardwareCapability.PassthroughProbe directOnly =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(stereoSpeaker),
                        new int[] {5, 6, 7, 29, 14},
                        null,
                        null,
                        "",
                        false,
                        false);
        check(
                directOnly.supported()
                        && "AC3/E-AC3/DTS/DTS-HD/TrueHD".equals(directOnly.summary)
                        && "ac3,eac3,dts,dts-hd,truehd".equals(directOnly.mpvSpdifFormats),
                "Direct playback platform probe unlocks full canonical passthrough formats including DTS-HD MA (29)");

        TvHardwareCapability.PassthroughProbe legacyPlug =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(stereoSpeaker),
                        null,
                        new int[] {2, 5, 6, 7},
                        null,
                        "",
                        false,
                        false);
        check(
                legacyPlug.supported()
                        && "AC3/E-AC3/DTS".equals(legacyPlug.summary)
                        && "ac3,eac3,dts".equals(legacyPlug.mpvSpdifFormats),
                "Legacy ACTION_HDMI_AUDIO_PLUG sticky broadcast unlocks passthrough on older boxes");

        // 5. OEM ARC/eARC property fallback when Audio HAL exposes zero compressed encodings:
        //    unlocks gate & supplies MPV conservative codecs, while keeping
        // verifiedAudioApiEncodings empty
        //    so ExoPlayer never crashes with AudioTrack InitializationException.
        TvHardwareCapability.PassthroughProbe oemPropOnly =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(stereoSpeaker),
                        null,
                        null,
                        null,
                        TvHardwareCapability.parseOemExternalAudioRoute("HDMI eARC", "earc_on"),
                        false,
                        false);
        check(
                oemPropOnly.supported()
                        && oemPropOnly.viaOemArcProp
                        && "HDMI eARC · AC3/E-AC3".equals(oemPropOnly.summary)
                        && "ac3,eac3".equals(oemPropOnly.mpvSpdifFormats)
                        && oemPropOnly.verifiedAudioApiEncodings.length == 0,
                "OEM eARC prop fallback unlocks switch & MPV ac3,eac3 without injecting unverified ExoPlayer encodings");

        // 6. Active Bluetooth-only route suppresses TV-speaker HAL passthrough during active
        // playback
        TvHardwareCapability.PassthroughProbe btActivePlayback =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(hisenseVidaaSpeaker),
                        null,
                        null,
                        null,
                        "",
                        true,
                        true);
        check(
                !btActivePlayback.supported() && btActivePlayback.mpvSpdifFormats.isEmpty(),
                "Active Bluetooth-only playback route suppresses TV-speaker HAL bitstream passthrough");

        // 7. Settings.Global manual surround format parser
        int[] parsedManual =
                TvHardwareCapability.parseEncodedSurroundFormats("5, 6, 18, 2, bad, 14");
        check(
                parsedManual.length == 4
                        && parsedManual[0] == 5
                        && parsedManual[1] == 6
                        && parsedManual[2] == 18
                        && parsedManual[3] == 14,
                "parseEncodedSurroundFormats parses valid bitstream encodings and ignores PCM/malformed entries");

        // 8. Source contract: MpvPlayer and DecoderRenderersFactory share
        // TvHardwareCapability.probePassthrough
        String mpvSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java");
        String decSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/DecoderRenderersFactory.java");
        String hwSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/TvHardwareCapability.java");
        check(
                mpvSrc.contains("TvHardwareCapability.probePassthrough(context, true)")
                        && !mpvSrc.contains("hdmiPassthroughFormats(audio)")
                        && decSrc.contains(
                                "TvHardwareCapability.probePassthrough(appContext, true)")
                        && decSrc.contains("selectMergedPassthroughEncodings(")
                        && hwSrc.contains("PassthroughProbeApi29")
                        && hwSrc.contains("PassthroughProbeApi31")
                        && hwSrc.contains("PassthroughProbeApi33"),
                "MpvPlayer & DecoderRenderersFactory share unified TvHardwareCapability.probePassthrough with API-guarded inner helpers");
    }

    private static void deleteTree(java.io.File f) {
        if (f == null || !f.exists()) return;
        java.io.File[] children = f.listFiles();
        if (children != null) {
            for (java.io.File c : children) deleteTree(c);
        }
        f.delete();
    }
}
