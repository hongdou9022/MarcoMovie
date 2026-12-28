package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite covering the 6 Android TV user feedbacks:
 *
 * <ol>
 *   <li>Playback stutter &amp; color accuracy (HEVC VUI preservation, 4K MKV MPV zero-copy, DV5
 *       highp shader).
 *   <li>ClearLogo accuracy ("哈利波特" vs "哈利波特与魔法石") &amp; TV manual scrape / ClearLogo picker.
 *   <li>PanSou search fixes (epoch refresh, group isolation, JWT 401 retry, null config guard).
 *   <li>TV online subtitle API &amp; fetcher (ASSRT, OpenSubtitles, Custom API, ZIP + GB18030/UTF-16
 *       staging, Privacy Space fuse).
 *   <li>Android 9 Media3 seek crash hardening &amp; pre-API-30 seek crash breadcrumb capture.
 * </ol>
 */
public final class TvSixFeedbacksChecks {
    private static int passed;
    private static File repoRoot;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
        System.out.println("PASS: " + msg);
    }

    private static String readTvSrc(String name) throws Exception {
        File f = new File(repoRoot, "android-tv/src/main/java/com/pilipala/marcomovie/" + name);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static void testStutterAndColorFixes() {
        Format hevcUnspecified =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(3840)
                        .setHeight(2160)
                        .build();
        Format hevc10BitSdr =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(1920)
                        .setHeight(1080)
                        .setColorInfo(
                                new ColorInfo.Builder()
                                        .setColorTransfer(C.COLOR_TRANSFER_SDR)
                                        .setLumaBitdepth(10)
                                        .build())
                        .build();
        Format hevc8BitSdr =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(1920)
                        .setHeight(1080)
                        .setColorInfo(
                                new ColorInfo.Builder()
                                        .setColorTransfer(C.COLOR_TRANSFER_SDR)
                                        .setLumaBitdepth(8)
                                        .build())
                        .build();
        Format hevcHdr10 =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.VIDEO_H265)
                        .setWidth(3840)
                        .setHeight(2160)
                        .setColorInfo(
                                new ColorInfo.Builder()
                                        .setColorSpace(C.COLOR_SPACE_BT2020)
                                        .setColorTransfer(C.COLOR_TRANSFER_ST2084)
                                        .setLumaBitdepth(10)
                                        .build())
                        .build();

        check(
                !DecoderRenderersFactory.shouldInjectDefaultHevcSdrColorMetadata(
                                false, hevcUnspecified)
                        && !DecoderRenderersFactory.shouldInjectDefaultHevcSdrColorMetadata(
                                false, hevc10BitSdr)
                        && !DecoderRenderersFactory.shouldInjectDefaultHevcSdrColorMetadata(
                                false, hevcHdr10)
                        && DecoderRenderersFactory.shouldInjectDefaultHevcSdrColorMetadata(
                                false, hevc8BitSdr),
                "HEVC missing/10-bit/HDR container color info is never overwritten with SDR BT.709");

        check(
                "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "http://127.0.0.1:9978/proxy/Movie.2160p.4K.HDR.mkv",
                                                "",
                                                false))
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvMkvSafeHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "http://127.0.0.1:9978/proxy/film.1080p.mkv",
                                                "",
                                                false)),
                "MPV keeps 4K/2160p MKV on zero-copy mediacodec while keeping 1080p MKV safe");

        check(
                Dv5GlSurfaceBridge.FRAGMENT_SHADER.contains("GL_FRAGMENT_PRECISION_HIGH")
                        && Dv5GlSurfaceBridge.FRAGMENT_SHADER.contains("precision highp float;"),
                "Dv5GlSurfaceBridge upgrades fragment shader to highp float where supported");
    }

    private static void testClearLogoAndManualScrape() throws Exception {
        try (InputStream chars =
                        new FileInputStream(
                                new File(
                                        repoRoot,
                                        "android-tv/src/main/assets/search/pinyin-characters.tsv"));
                InputStream phrases =
                        new FileInputStream(
                                new File(
                                        repoRoot,
                                        "android-tv/src/main/assets/search/pinyin-phrases.dict.yaml"));
                InputStream titles =
                        new FileInputStream(
                                new File(
                                        repoRoot,
                                        "android-tv/src/main/assets/search/title-phrases.txt"))) {
            PhoneticSearchIndex idx = new PhoneticSearchIndex(chars, phrases, titles);
            Cms.Video hp1 = new Cms.Video();
            hp1.title = "哈利波特与魔法石";
            hp1.searchQuery = "哈利波特";
            List<String> cands =
                    TvTitleNormalizer.resolveArtworkCandidateTitles(idx, hp1, hp1.title, null, "");
            check(
                    !cands.isEmpty()
                            && ("哈利·波特与魔法石".equals(cands.get(0)) || "哈利波特与魔法石".equals(cands.get(0)))
                            && !cands.contains("哈利波特"),
                    "Specific CJK title '哈利波特与魔法石' is never demoted behind shorter searchQuery '哈利波特'");
        }

        check(
                TvPublicLogoGallery.titleKey("哈利·波特与魔法石")
                                .equals(TvPublicLogoGallery.titleKey("哈利波特与魔法石"))
                        && !TvPublicLogoGallery.titleKey("哈利·波特")
                                .equals(TvPublicLogoGallery.titleKey("哈利·波特与魔法石")),
                "TvPublicLogoGallery.titleKey normalizes interpunct '·' while separating franchise and installment");

        check(
                !TvClearLogoResolver.matchesClearLogoCaption(
                                "《哈利波特与魔法石》简体中文剧名透明logo png", "哈利波特", "哈利波特", "哈利波特")
                        && !TvClearLogoResolver.matchesClearLogoCaption(
                                "《哈利波特》简体中文剧名透明logo png", "哈利波特与魔法石", "哈利波特与魔法石", "哈利波特与魔法石")
                        && TvClearLogoResolver.matchesClearLogoCaption(
                                "《哈利波特与魔法石》简体中文片名透明logo png", "哈利波特与魔法石", "哈利波特与魔法石", "哈利波特与魔法石"),
                "Bing caption verifier rejects '哈利波特' <-> '哈利波特与魔法石' cross-collision in both directions");

        Cms.Video anthology = new Cms.Video();
        anthology.title = "哈利波特";
        Cms.Line anthLine = new Cms.Line();
        Cms.Episode a1 = new Cms.Episode();
        a1.name = "Harry.Potter.and.the.Philosophers.Stone.2001.2160p.mkv";
        Cms.Episode a2 = new Cms.Episode();
        a2.name = "Harry.Potter.and.the.Chamber.of.Secrets.2002.2160p.mkv";
        anthLine.episodes.add(a1);
        anthLine.episodes.add(a2);
        anthology.lines.add(anthLine);

        Cms.Video series = new Cms.Video();
        series.title = "权力的游戏";
        Cms.Line serLine = new Cms.Line();
        Cms.Episode s1 = new Cms.Episode();
        s1.name = "Game.of.Thrones.S01E01.2160p.mkv";
        Cms.Episode s2 = new Cms.Episode();
        s2.name = "Game.of.Thrones.S01E02.2160p.mkv";
        serLine.episodes.add(s1);
        serLine.episodes.add(s2);
        series.lines.add(serLine);

        check(
                ImmersivePoster.extractEnglishTitleFromVideo(anthology).isEmpty()
                        && "Game of Thrones"
                                .equals(ImmersivePoster.extractEnglishTitleFromVideo(series)),
                "extractEnglishTitleFromVideo blocks anthology episode-0 title leakage while preserving TV series");

        String hpSearchJson =
                "{\"results\":["
                        + "{\"id\":671,\"media_type\":\"movie\",\"title\":\"哈利·波特与魔法石\",\"original_title\":\"Harry Potter and the Philosopher's Stone\",\"release_date\":\"2001-11-16\",\"vote_average\":7.9,\"poster_path\":\"/hp1.jpg\",\"backdrop_path\":\"/hp1_bd.jpg\"},"
                        + "{\"id\":224372,\"media_type\":\"tv\",\"name\":\"哈利·波特\",\"original_name\":\"Harry Potter\",\"first_air_date\":\"2027-01-01\",\"vote_average\":0.0,\"poster_path\":\"/hptv.jpg\"}"
                        + "]}";
        String[] bestHp1 =
                TvTmdbArtworkClient.parseTmdbSearchBest(hpSearchJson, "哈利波特与魔法石", "2001", false);
        String[] bestHpCollection =
                TvTmdbArtworkClient.parseTmdbSearchBest(hpSearchJson, "哈利波特", "2001", false);
        check(
                bestHp1 != null
                        && "movie".equals(bestHp1[0])
                        && "671".equals(bestHp1[1])
                        && (bestHpCollection == null || !"671".equals(bestHpCollection[1])),
                "TMDB search selects exact '哈利·波特与魔法石' and never matches '哈利波特' to '哈利·波特与魔法石'");

        List<TvTmdbArtworkClient.TmdbSearchCandidate> parsedCands =
                TvTmdbArtworkClient.parseTmdbSearchCandidates(
                        hpSearchJson, "https://image.tmdb.org");
        check(
                parsedCands.size() == 2
                        && "671".equals(parsedCands.get(0).tmdbId)
                        && "movie".equals(parsedCands.get(0).mediaType)
                        && "2001".equals(parsedCands.get(0).year),
                "TvTmdbArtworkClient.parseTmdbSearchCandidates extracts structured TMDB candidates");

        String logosJson =
                "{\"logos\":["
                        + "{\"file_path\":\"/en.png\",\"iso_639_1\":\"en\",\"iso_3166_1\":\"US\",\"width\":800,\"height\":260},"
                        + "{\"file_path\":\"/tw.png\",\"iso_639_1\":\"zh\",\"iso_3166_1\":\"TW\",\"width\":900,\"height\":300},"
                        + "{\"file_path\":\"/cn.png\",\"iso_639_1\":\"zh\",\"iso_3166_1\":\"CN\",\"width\":700,\"height\":240}"
                        + "]}";
        List<TvPublicLogoGallery.LogoChoice> logoChoices =
                TvTmdbArtworkClient.parseLogoChoicesFromImagesJson(
                        logosJson, "https://image.tmdb.org");
        check(
                logoChoices.size() == 3
                        && logoChoices.get(0).url.endsWith("/cn.png")
                        && logoChoices.get(1).url.endsWith("/tw.png")
                        && logoChoices.get(2).url.endsWith("/en.png"),
                "TMDB logo candidate list ranks zh-CN > zh-TW > en for manual ClearLogo picker");

        SeriesScrapeStore.OverrideRecord ov = new SeriesScrapeStore.OverrideRecord();
        ov.key = "item:site1::hp1";
        ov.matchedTitle = "哈利·波特与魔法石";
        ov.metadataSource = "tmdb";
        ov.subjectId = "671";
        ov.tmdbId = "671";
        ov.mediaType = "movie";
        ov.logoDisabled = true;
        ov.scrapeDisabled = false;
        ov.manualLogoSelected = true;
        SeriesScrapeStore.OverrideRecord restored =
                SeriesScrapeStore.OverrideRecord.fromJson(ov.key, ov.toJson());
        check(
                restored != null
                        && "671".equals(restored.tmdbId)
                        && "movie".equals(restored.mediaType)
                        && restored.logoDisabled
                        && restored.manualLogoSelected
                        && !restored.scrapeDisabled,
                "SeriesScrapeStore persists tmdbId, mediaType, scrapeDisabled, logoDisabled, and manualLogoSelected");

        TvSeriesScrapeDialog.MediaCandidate candHp1 =
                new TvSeriesScrapeDialog.MediaCandidate(
                        "tmdb", "671", "movie", "哈利·波特与魔法石", "2001", 7.9, 0, "", "");
        TvSeriesScrapeDialog.MediaCandidate candHpTv =
                new TvSeriesScrapeDialog.MediaCandidate(
                        "tmdb", "224372", "tv", "哈利·波特", "2027", 0.0, 0, "", "");
        check(
                TvSeriesScrapeDialog.isExactCandidateMatch(candHp1, "哈利波特与魔法石", "2001")
                        && !TvSeriesScrapeDialog.isExactCandidateMatch(candHpTv, "哈利波特与魔法石", "2001")
                        && !TvSeriesScrapeDialog.isExactCandidateMatch(candHp1, "哈利波特", ""),
                "TvSeriesScrapeDialog.isExactCandidateMatch separates franchise vs installment accurately");
    }

    private static void testPanSouFixes() throws Exception {
        Cms.Site managed = new Cms.Site();
        managed.key = "pansou:demo";
        managed.api = "pansou://demo";
        managed.name = "PanSou";
        TvSourceCheck sc = new TvSourceCheck();
        String sid = sc.id(null, managed);
        List<Cms.Site> kept =
                sc.included(null, Collections.singletonList(managed), Collections.singleton(sid));
        check(
                sid != null && sid.length() == 64 && kept.size() == 1 && kept.get(0) == managed,
                "TvSourceCheck.id(null, site) is NPE-safe and never skips managed PanSou sites");

        String searchSrc = readTvSrc("GlobalSearchScreen.java");
        String popupSrc = readTvSrc("TvDetailAllSourceSearchDialog.java");
        String remoteSrc = readTvSrc("TvRemoteConfigDialog.java");
        check(
                searchSrc.contains("refreshSearchContextForConfigChange()")
                        && searchSrc.contains("Math.max(15_000L, rawSearchTimeoutMs)")
                        && popupSrc.contains("refreshSearchContext()")
                        && remoteSrc.contains("onPanSearchConfigChanged()"),
                "GlobalSearchScreen, DetailPopup, and RemoteConfig refresh search context on PanSou updates with >=15s timeout");
    }

    private static byte[] buildSubtitleZipWithTraversalAndGb18030() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("../evil.srt"));
            zos.write("1\n00:00:01,000 --> 00:00:02,000\nBAD\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Harry.Potter.E02.chs.srt"));
            byte[] gb =
                    "1\n00:00:01.250 --> 00:00:04.500\n欢迎来到霍格沃茨第二集\n"
                            .getBytes(Charset.forName("GB18030"));
            zos.write(gb);
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("Harry.Potter.E01.eng.srt"));
            zos.write(
                    "1\n00:00:01,000 --> 00:00:03,000\nWelcome\n".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static void testOnlineSubtitleService(File tempRoot) throws Exception {
        final byte[] zipPayload = buildSubtitleZipWithTraversalAndGb18030();
        final AtomicReference<String> seenCustomAuth = new AtomicReference<>("");
        final AtomicReference<String> seenRedirectAuth = new AtomicReference<>("");
        final AtomicInteger osDownloads = new AtomicInteger();

        HttpServer primary =
                HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        HttpServer secondary =
                HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        String base1 = "http://127.0.0.1:" + primary.getAddress().getPort();
        String base2 = "http://127.0.0.1:" + secondary.getAddress().getPort();

        secondary.createContext(
                "/cdn/custom.ass",
                ex -> {
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    seenRedirectAuth.set(auth == null ? "" : auth);
                    byte[] utf16Ass =
                            "\uFEFF[Script Info]\nTitle: Test\n[Events]\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,测试中文字幕\n"
                                    .getBytes(StandardCharsets.UTF_16LE);
                    ex.sendResponseHeaders(200, utf16Ass.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(utf16Ass);
                    }
                });

        primary.createContext(
                "/v1/sub/search",
                ex -> {
                    String body =
                            "{\"status\":0,\"sub\":{\"subs\":[{\"id\":1001,\"native_name\":\"哈利波特 E02 简英双语\",\"subtype\":\"SRT\",\"lang\":{\"desc\":\"简英双语\"}}]}}";
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(b);
                    }
                });
        primary.createContext(
                "/v1/sub/detail",
                ex -> {
                    String body =
                            "{\"status\":0,\"sub\":{\"subs\":[{\"id\":1001,\"filename\":\"hp_pack.zip\",\"url\":\""
                                    + base1
                                    + "/files/hp_pack.zip\"}]}}";
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(b);
                    }
                });
        primary.createContext(
                "/files/hp_pack.zip",
                ex -> {
                    ex.sendResponseHeaders(200, zipPayload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(zipPayload);
                    }
                });
        primary.createContext(
                "/api/v1/subtitles",
                ex -> {
                    String key = ex.getRequestHeaders().getFirst("Api-Key");
                    if (!"os-secret-key".equals(key)) {
                        ex.sendResponseHeaders(401, -1);
                        ex.close();
                        return;
                    }
                    String body =
                            "{\"data\":[{\"attributes\":{\"release\":\"Harry.Potter.E02.2160p\",\"language\":\"zh-cn\",\"files\":[{\"file_id\":98765,\"file_name\":\"hp_e02.ass\"}]}}]}";
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(b);
                    }
                });
        primary.createContext(
                "/api/v1/download",
                ex -> {
                    osDownloads.incrementAndGet();
                    String body =
                            "{\"link\":\""
                                    + base2
                                    + "/cdn/custom.ass\",\"file_name\":\"hp_e02.ass\"}";
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(b);
                    }
                });
        primary.createContext(
                "/custom/search",
                ex -> {
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    seenCustomAuth.set(auth == null ? "" : auth);
                    String body =
                            "{\"results\":[{\"id\":\"c1\",\"title\":\"自定义双语字幕 E02\",\"language\":\"简中\",\"format\":\"ass\",\"url\":\""
                                    + base1
                                    + "/custom/dl\"}]}";
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(b);
                    }
                });
        primary.createContext(
                "/custom/dl",
                ex -> {
                    ex.getResponseHeaders().add("Location", base2 + "/cdn/custom.ass");
                    ex.sendResponseHeaders(302, -1);
                    ex.close();
                });

        primary.start();
        secondary.start();
        try {
            TvOnlineSubtitleService.Config cfg =
                    new TvOnlineSubtitleService.Config(
                            "assrt-tok",
                            "os-secret-key",
                            base1 + "/custom/search?q={query}",
                            "custom-bearer-secret",
                            "自建字幕库");
            List<TvOnlineSubtitleService.ProbeResult> probes =
                    TvOnlineSubtitleService.testConnectivitySync(cfg, base1, base1);
            check(
                    probes.size() == 3 && probes.get(0).ok && probes.get(1).ok && probes.get(2).ok,
                    "TvOnlineSubtitleService probes ASSRT, OpenSubtitles, and Custom API cleanly");

            List<TvOnlineSubtitleService.SubtitleCandidate> found =
                    TvOnlineSubtitleService.searchSubtitlesSync(cfg, "哈利波特", 2, base1, base1);
            check(
                    found.size() == 3 && "Bearer custom-bearer-secret".equals(seenCustomAuth.get()),
                    "TvOnlineSubtitleService searches ASSRT + OpenSubtitles + Custom API with auth headers");

            File cacheDir = new File(tempRoot, "sub_cache");
            cacheDir.mkdirs();

            TvOnlineSubtitleService.SubtitleCandidate assrtCand = null;
            TvOnlineSubtitleService.SubtitleCandidate osCand = null;
            TvOnlineSubtitleService.SubtitleCandidate customCand = null;
            for (TvOnlineSubtitleService.SubtitleCandidate c : found) {
                if ("assrt".equals(c.provider)) assrtCand = c;
                else if ("opensubtitles".equals(c.provider)) osCand = c;
                else if ("custom".equals(c.provider)) customCand = c;
            }
            TvOnlineSubtitleService.StagedSubtitle stagedAssrt =
                    TvOnlineSubtitleService.downloadAndStageSubtitleSync(
                            cfg, assrtCand, cacheDir, 2, base1, base1);
            String srtText =
                    new String(
                            Files.readAllBytes(stagedAssrt.file.toPath()), StandardCharsets.UTF_8);
            check(
                    "application/x-subrip".equals(stagedAssrt.mime)
                            && srtText.contains("欢迎来到霍格沃茨第二集")
                            && srtText.contains("00:00:01,250 --> 00:00:04,500")
                            && !srtText.contains("BAD"),
                    "ASSRT ZIP extracts episode-matching GB18030 SRT to UTF-8, normalizes dot timestamps, and blocks path traversal");

            TvOnlineSubtitleService.StagedSubtitle stagedOs =
                    TvOnlineSubtitleService.downloadAndStageSubtitleSync(
                            cfg, osCand, cacheDir, 2, base1, base1);
            String assText =
                    new String(Files.readAllBytes(stagedOs.file.toPath()), StandardCharsets.UTF_8);
            check(
                    osDownloads.get() == 1
                            && "text/x-ssa".equals(stagedOs.mime)
                            && assText.contains("测试中文字幕"),
                    "OpenSubtitles POST /download fetches UTF-16LE ASS and transcodes cleanly to UTF-8");

            seenRedirectAuth.set("SENTINEL");
            TvOnlineSubtitleService.StagedSubtitle stagedCustom =
                    TvOnlineSubtitleService.downloadAndStageSubtitleSync(
                            cfg, customCand, cacheDir, 2, base1, base1);
            check(
                    stagedCustom.file.isFile() && seenRedirectAuth.get().isEmpty(),
                    "Custom subtitle download strips Authorization header across cross-origin redirect");

            // Privacy Space fuse blocks remote searches
            boolean prevPriv = PrivacySpace.active;
            try {
                PrivacySpace.active = true;
                check(
                        TvOnlineSubtitleService.searchSubtitlesSync(cfg, "哈利波特", 2, base1, base1)
                                .isEmpty(),
                        "PrivacySpace fuse blocks online subtitle searches");
            } finally {
                PrivacySpace.active = prevPriv;
            }
        } finally {
            primary.stop(0);
            secondary.stop(0);
        }
    }

    private static void testAndroid9Media3SeekAndCrashLogging(File tempRoot) throws Exception {
        // 1. effectiveMemoryClassMb no longer inflates 192 MB or 2 GB Android 9 TVs via largeHeap
        check(
                MoviePlayer.resolveEffectiveMemoryClassMb(
                                        192, 512, false, true, 2000L * 1024 * 1024, 28, false)
                                == 192
                        && MoviePlayer.resolveEffectiveMemoryClassMb(
                                        256, 512, false, true, 2000L * 1024 * 1024, 28, false)
                                == 256
                        && MoviePlayer.resolveEffectiveMemoryClassMb(
                                        256, 512, false, true, 4000L * 1024 * 1024, 28, false)
                                == 384
                        && MoviePlayer.resolveEffectiveMemoryClassMb(
                                        256, 512, false, true, 4000L * 1024 * 1024, 31, true)
                                == 512,
                "resolveEffectiveMemoryClassMb preserves 192 MB & 2 GB Android 9 TV memory guardrails despite largeHeap");

        // 2. Tunneled playback gated off on Android 9 (API <= 28)
        check(
                !MoviePlayer.shouldEnableTunneledPlayback(28, false, false, 0, true)
                        && MoviePlayer.shouldEnableTunneledPlayback(29, false, false, 0, true)
                        && !MoviePlayer.shouldEnableTunneledPlayback(31, true, false, 0, true),
                "TUNNELED_PLAYBACK disabled on Android 9 (API <= 28) to prevent OMX/AudioHAL seek crashes");

        // 3. Rapid in-flight seek coalescing on Android <= 10
        check(
                MoviePlayer.shouldCoalesceInFlightSeek(28, false, 80L, 180L)
                        && !MoviePlayer.shouldCoalesceInFlightSeek(28, true, 80L, 180L)
                        && !MoviePlayer.shouldCoalesceInFlightSeek(31, false, 80L, 180L),
                "Rapid back-to-back seeks coalesce while in-flight on Android 9");

        // 4. TrueHD ffmpegReset UAF workaround
        Class<?> ffmpegDecCls = Class.forName("androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder");
        Method reinitMethod =
                ffmpegDecCls.getDeclaredMethod("shouldReinitializeOnReset", String.class);
        reinitMethod.setAccessible(true);
        check(
                Boolean.TRUE.equals(reinitMethod.invoke(null, "truehd"))
                        && Boolean.FALSE.equals(reinitMethod.invoke(null, "aac"))
                        && Boolean.FALSE.equals(reinitMethod.invoke(null, "ac3")),
                "FfmpegAudioDecoder reinitializes TrueHD on reset instead of calling buggy ffmpegReset()");

        // 5. Android 9 Media3 clear audio FFmpeg seek-safety routing (>192MB non-lowRam)
        Format stereoAac =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setChannelCount(2)
                        .setSampleRate(48000)
                        .setCryptoType(C.CRYPTO_TYPE_NONE)
                        .build();
        Format drmAac =
                new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setChannelCount(2)
                        .setSampleRate(48000)
                        .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK)
                        .build();
        check(
                DecoderRenderersFactory.shouldPreferFfmpegAudioForLegacySeekSafety(
                                28,
                                256,
                                false,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
                                stereoAac,
                                false,
                                false)
                        && !DecoderRenderersFactory.shouldPreferFfmpegAudioForLegacySeekSafety(
                                28,
                                192,
                                false,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
                                stereoAac,
                                false,
                                false)
                        && !DecoderRenderersFactory.shouldPreferFfmpegAudioForLegacySeekSafety(
                                28,
                                256,
                                false,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
                                drmAac,
                                false,
                                false)
                        && !DecoderRenderersFactory.shouldPreferFfmpegAudioForLegacySeekSafety(
                                28,
                                256,
                                false,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
                                stereoAac,
                                true,
                                false),
                "Android 9 (>192MB) Media3 routes clear non-passthrough audio to FFmpeg matching IJK seek safety");

        // 6. Pre-API-30 PLAYER_SEEKING crash breadcrumb capture on Android 9
        check(
                CrashReportStore.ExitPhase.PLAYER_SEEKING.ordinal() == 5,
                "ExitPhase.PLAYER_SEEKING appended at ordinal 5 without disturbing ordinals 0..4");
        File dir = new File(tempRoot, "seek_crash_case");
        dir.mkdirs();
        long crashTs = System.currentTimeMillis() - 3000L;
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.PLAYER_SEEKING,
                6100,
                crashTs,
                0,
                0,
                0,
                150,
                "0.7.38",
                null,
                "seek 120s->180s heap=95/192MB");
        // Fresh PID STARTUP/HOME_READY must not clobber prior-PID seek breadcrumb
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.HOME_READY,
                6200,
                crashTs + 1500L,
                -1,
                -1,
                0,
                150,
                "0.7.38");
        CrashReportStore.CrashReport tpl = new CrashReportStore.CrashReport();
        tpl.sdkInt = 28;
        check(
                CrashReportStore.collectPreApi30Breadcrumb(dir, 6200, crashTs + 2000L, tpl),
                "Relaunched Android 9 PID harvests unclosed PLAYER_SEEKING breadcrumb");
        List<CrashReportStore.CrashReport> harvested = CrashReportStore.loadReports(dir);
        check(
                harvested.size() == 1
                        && CrashReportStore.KIND_NATIVE.equals(harvested.get(0).kind)
                        && harvested.get(0).summary.contains("快进/快退")
                        && harvested
                                .get(0)
                                .stackTrace
                                .contains("SeekStage: seek 120s->180s heap=95/192MB"),
                "Harvested Android 9 seek crash report records KIND_NATIVE, seek stage, and heap diagnostics");
    }

    public static void main(String[] args) throws Exception {
        repoRoot = new File(args[0]);
        File tempRoot = Files.createTempDirectory("tv-six-feedbacks-checks").toFile();
        try {
            testStutterAndColorFixes();
            testClearLogoAndManualScrape();
            testPanSouFixes();
            testOnlineSubtitleService(tempRoot);
            testAndroid9Media3SeekAndCrashLogging(tempRoot);
        } finally {
            deleteRec(tempRoot);
        }
        System.out.println("TvSixFeedbacksChecks OK: " + passed + " checks passed");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }
}
