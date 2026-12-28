package com.pilipala.marcomovie;

import android.view.View;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Pure-JVM regression & adversarial checks for the 4 Android TV user feedback items:
 * 1. Native crash (SIGABRT) hardening & Android 11+ tombstone summary extraction.
 * 2. Detail horizontal episode focus card file size & resolution/clarity badges.
 * 3. Custom wallpaper auto-disabling detail artwork & cross-page TV wallpaper backdrop.
 * 4. Redesigned compact multi-column TV SourcePicker layout with left functional sidebar rail.
 */
public final class TvFeedbackBatchChecks {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static String readTvSrc(String relPath) throws Exception {
        Path p = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie").resolve(relPath);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static String readTvCpp(String relPath) throws Exception {
        Path p = Paths.get("android-tv/src/main/cpp").resolve(relPath);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static void testNativeTombstoneAndCrashHardening() throws Exception {
        // 1a. Android 11 text tombstone extraction + PII/URL sanitization
        String textTombstone =
                "*** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
                        + "Build fingerprint: 'Hisense/VIDAA_TV/V1N_X:11/RTM1/1:user/release-keys'\n"
                        + "pid: 8821, tid: 8910, name: marco-python >>> com.pilipala.marcomovie <<<\n"
                        + "signal 6 (SIGABRT), code -1 (SI_QUEUE), fault addr --------\n"
                        + "Abort message: 'Fatal Python error: PyEval_RestoreThread from https://secret.example/token=abc123'\n"
                        + "backtrace:\n"
                        + "    #00 pc 000000000004e2ac  /apex/com.android.runtime/lib/bionic/libc.so (abort+164)\n"
                        + "    #01 pc 0000000000018a10  /data/app/~~abc/com.pilipala.marcomovie/lib/arm/libmarco_python.so (nativeCall+84)\n"
                        + "    #02 pc 0000000000123456  /data/app/~~abc/com.pilipala.marcomovie/lib/arm/libpython3.11.so (Py_FatalError+32)\n";
        String summary =
                CrashReportStore.extractNativeTombstoneSummary(
                        new ByteArrayInputStream(textTombstone.getBytes(StandardCharsets.UTF_8)));
        check(
                summary.contains("Native thread: marco-python")
                        && summary.contains("signal 6 (SIGABRT)")
                        && summary.contains("Abort message:")
                        && summary.contains("libmarco_python.so (nativeCall+84)")
                        && summary.contains("libpython3.11.so (Py_FatalError+32)")
                        && !summary.contains("secret.example")
                        && !summary.contains("abc123")
                        && !summary.contains("/data/app/"),
                "Android 11 text tombstone extracts thread/signal/abort/frames while stripping private paths & URLs");

        // 1b. Authentic Android 12+ protobuf3 tombstone (ZERO NUL bytes, SIGABRT precedes
        // abort_message)
        byte[] protoBytes =
                ("\010\004\022\030Hisense/VIDAA_TV/V1N_X:12\032\007SIGABRT\022\045"
                                + "JNI DETECTED ERROR IN APPLICATION: invalid ref\022\025"
                                + "libwebviewchromium.so\022\022libmarco_python.so\022\011libart.so")
                        .getBytes(StandardCharsets.ISO_8859_1);
        String protoSummary =
                CrashReportStore.extractNativeTombstoneSummary(
                        new ByteArrayInputStream(protoBytes));
        check(
                protoSummary.contains("Native signal: SIGABRT")
                        && protoSummary.contains("Abort clue:")
                        && protoSummary.contains("JNI DETECTED ERROR")
                        && protoSummary.contains("Native libs:")
                        && protoSummary.contains("libwebviewchromium.so")
                        && protoSummary.contains("libmarco_python.so"),
                "Android 12+ zero-NUL protobuf3 tombstone extracts real abort clue (not masked by SIGABRT) and .so basenames");

        // 1b2. APK-embedded offset frame + thread-name URL sanitization in text tombstone
        String apkFrameTombstone =
                "pid: 9001, tid: 9002, name: https://secret.example/api?token=xyz >>> com.pilipala.marcomovie <<<\n"
                        + "signal 6 (SIGABRT), code -1\n"
                        + "backtrace:\n"
                        + "    #00 pc 00018a10  /data/app/base.apk!libmarco_python.so (offset 0x123000) (nativeCall+84)\n";
        String apkSummary =
                CrashReportStore.extractNativeTombstoneSummary(
                        new ByteArrayInputStream(
                                apkFrameTombstone.getBytes(StandardCharsets.UTF_8)));
        check(
                apkSummary.contains("libmarco_python.so (nativeCall+84)")
                        && !apkSummary.contains("secret.example")
                        && !apkSummary.contains("token=xyz"),
                "Text tombstone strips APK prefix + (offset 0x...) and sanitizes URLs/tokens in thread name");

        // 1c. Adversarial null, empty, and oversized (>300 KiB) streams never throw or hang
        check(
                CrashReportStore.extractNativeTombstoneSummary(null).isEmpty()
                        && CrashReportStore.extractNativeTombstoneSummary(
                                        new ByteArrayInputStream(new byte[0]))
                                .isEmpty(),
                "Null and empty tombstone streams return empty string safely");
        byte[] huge = new byte[320 * 1024];
        for (int i = 0; i < huge.length; i++) huge[i] = (byte) ((i % 64 == 63) ? '\n' : 'A');
        String hugeRes =
                CrashReportStore.extractNativeTombstoneSummary(new ByteArrayInputStream(huge));
        check(
                hugeRes != null && hugeRes.length() <= 4096,
                "Oversized tombstone stream is bounded cleanly without OOM");

        // 1d. Native GIL race fix in python_bridge.c + WebView detach hardening
        String bridgeC = readTvCpp("python_bridge.c");
        int saveThreadIdx = bridgeC.lastIndexOf("PyEval_SaveThread()");
        int storeInitAfterSave =
                bridgeC.indexOf(
                        "atomic_store_explicit(&g_initialized, 1, memory_order_release)",
                        saveThreadIdx);
        check(
                bridgeC.contains("<stdatomic.h>")
                        && bridgeC.contains("if (Py_IsInitialized())")
                        && saveThreadIdx > 0
                        && storeInitAfterSave > saveThreadIdx,
                "python_bridge.c releases GIL via PyEval_SaveThread() before publishing atomic g_initialized");

        String fnosDlgSrc = readTvSrc("TvFnosConnectDialog.java");
        String wvJsSrc = readTvSrc("WebViewJsEngine.java");
        String crashSrc = readTvSrc("CrashReportStore.java");
        check(
                fnosDlgSrc.contains("removeJavascriptInterface(\"marcoFnosBridge\")")
                        && fnosDlgSrc.contains("removeView(wv)")
                        && wvJsSrc.contains("removeView(wv)")
                        && crashSrc.contains("REASON_CRASH_NATIVE")
                        && crashSrc.contains("extractNativeTombstoneSummary("),
                "WebView teardown detaches views before destroy() and Api30ExitReasonHelper collects native tombstones");
    }

    private static void testEpisodeFocusCardSizeAndResolution() throws Exception {
        // 2a. Explicit, decimal, and compact bracketed/unbracketed file size parsing
        long gb14 = TvEpisodeFocusCard.parseFileSizeTokenBytes("第01集 4K HDR 14.62GB");
        long gib4 = TvEpisodeFocusCard.parseFileSizeTokenBytes("S01E01 1080P 4.82 GiB");
        long mb850 = TvEpisodeFocusCard.parseFileSizeTokenBytes("E02 850MB 杜比");
        long shortBracket12g = TvEpisodeFocusCard.parseFileSizeTokenBytes("第03集 [12G] 2160P");
        long shortParen8g = TvEpisodeFocusCard.parseFileSizeTokenBytes("第04集 (8G) 蓝光原盘");
        long shortBare14g = TvEpisodeFocusCard.parseFileSizeTokenBytes("第05集 14G 4K");
        long short850m = TvEpisodeFocusCard.parseFileSizeTokenBytes("第06集 850M 1080P");
        long tb12 = TvEpisodeFocusCard.parseFileSizeTokenBytes("全集合集 [1.2T]");
        long telecom5g = TvEpisodeFocusCard.parseFileSizeTokenBytes("5G极速专线 4G流畅 3G兼容");
        long bracketTelecom5g = TvEpisodeFocusCard.parseFileSizeTokenBytes("[5G]极速线路 【4G】高清");
        long runtime90m = TvEpisodeFocusCard.parseFileSizeTokenBytes("电影正片 120m 第01集 (90m)");
        long sceneDotSize =
                TvEpisodeFocusCard.parseFileSizeTokenBytes("Show.S01E01.2160p.14.6G.mkv");
        long sceneAfterDigit1 = TvEpisodeFocusCard.parseFileSizeTokenBytes("Show.S01E01.14.6G.mkv");
        long sceneAfterDigit2 =
                TvEpisodeFocusCard.parseFileSizeTokenBytes("Show.2160p.H265.12G.mkv");
        long sceneAfterDigit3 =
                TvEpisodeFocusCard.parseFileSizeTokenBytes("Show.2160p.DDP5.1.12.5G.mkv");
        long sceneAfterYear = TvEpisodeFocusCard.parseFileSizeTokenBytes("Movie.2026.4.82G.mkv");
        long sceneShortM = TvEpisodeFocusCard.parseFileSizeTokenBytes("Show.S01E01.850M.mkv");
        long slashWrapped = TvEpisodeFocusCard.parseFileSizeTokenBytes("4K/14.6GB/HDR");
        long jimiWord = TvEpisodeFocusCard.parseFileSizeTokenBytes("第01集 14.6GB 极米4K");
        long oversizedDecG = TvEpisodeFocusCard.parseFileSizeTokenBytes("100000.12G");
        long middleDotSize = TvEpisodeFocusCard.parseFileSizeTokenBytes("第01集·12G·4K");
        long afterSpeedSize = TvEpisodeFocusCard.parseFileSizeTokenBytes("5MB/s 12.5GB");
        long yearOnly = TvEpisodeFocusCard.parseFileSizeTokenBytes("2026 第01集");

        check(
                "14.62 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(gb14))
                        && "4.82 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(gib4))
                        && "850 MB".equals(TvEpisodeFocusCard.formatFileSizeBytes(mb850))
                        && "12.00 GB"
                                .equals(TvEpisodeFocusCard.formatFileSizeBytes(shortBracket12g))
                        && "8.00 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(shortParen8g))
                        && "14.00 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(shortBare14g))
                        && "850 MB".equals(TvEpisodeFocusCard.formatFileSizeBytes(short850m))
                        && "1.20 TB".equals(TvEpisodeFocusCard.formatFileSizeBytes(tb12))
                        && "14.60 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneDotSize))
                        && "14.60 GB"
                                .equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneAfterDigit1))
                        && "12.00 GB"
                                .equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneAfterDigit2))
                        && "12.50 GB"
                                .equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneAfterDigit3))
                        && "4.82 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneAfterYear))
                        && "850 MB".equals(TvEpisodeFocusCard.formatFileSizeBytes(sceneShortM))
                        && "14.60 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(slashWrapped))
                        && "14.60 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(jimiWord))
                        && "12.00 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(middleDotSize))
                        && "12.50 GB".equals(TvEpisodeFocusCard.formatFileSizeBytes(afterSpeedSize))
                        && oversizedDecG == 0L
                        && telecom5g == 0L
                        && bracketTelecom5g == 0L
                        && runtime90m == 0L
                        && yearOnly == 0L,
                "parseFileSizeTokenBytes handles all dot/slash/middle-dot scene names while rejecting 90m/120m durations, 5MB/s, oversized numbers, and telecom 4G/5G");

        // 2b. Structured details/media + scraped fallback file size extraction
        Cms.Episode epMedia = new Cms.Episode();
        epMedia.name = "第01集";
        epMedia.media = new JSONObject("{\"size\": 3221225472, \"width\": 3840, \"height\": 2160}");
        check(
                "3.00 GB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epMedia, null)),
                "extractFileSizeLabel reads numeric size from ep.media");

        Cms.Episode epClean = new Cms.Episode();
        epClean.name = "第02集";
        TvSeriesScraper.ScrapedEpisode scraped =
                new TvSeriesScraper.ScrapedEpisode(
                        1,
                        "Show.S01E02.2160p.DV.Atmos.[16.5G].mkv",
                        1,
                        2,
                        2,
                        false,
                        "",
                        "第02集",
                        "",
                        false,
                        false,
                        "",
                        "",
                        "",
                        "",
                        "第02集",
                        "4K · DV · 16.5GB");
        check(
                "16.50 GB".equals(TvEpisodeFocusCard.extractFileSizeLabel(epClean, scraped)),
                "extractFileSizeLabel falls back to scraped specSummary/rawName when episode name was cleaned");

        // 2c. Resolution / clarity is always prioritized as slot #0 alongside HDR/DV/Audio
        Cms.Line line = new Cms.Line();
        line.name = "夸克4K原盘";
        Cms.Episode epHdr = new Cms.Episode();
        epHdr.name = "第01集 杜比视界 全景声 60fps 2160p 18.4GB";
        List<String> specs = TvEpisodeFocusCard.extractEpisodeSpecLabels(line, epHdr, null, null);
        check(
                !specs.isEmpty() && "4K".equals(specs.get(0)),
                "Resolution '4K' is strictly prioritized at slot #0 even when DV/Atmos/FPS tags precede it");

        List<String> mediaSpecs =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, epMedia, null, null);
        check(
                !mediaSpecs.isEmpty() && "4K".equals(mediaSpecs.get(0)),
                "Structured 3840x2160 width/height in ep.media yields 4K resolution badge");

        Cms.Episode epPlain = new Cms.Episode();
        epPlain.name = "第07集";
        Cms.Video vidRemarks = new Cms.Video();
        vidRemarks.remarks = "更新至第10集 蓝光原盘";
        List<String> remarkSpecs =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, epPlain, vidRemarks, null);
        check(
                !remarkSpecs.isEmpty() && "蓝光原盘".equals(remarkSpecs.get(0)),
                "Clarity falls back to video.remarks ('蓝光原盘') when episode/line lack explicit tags");

        // Adversarial resolution dedup & DTS-HD / URL / 480P / cross-line remarks checks
        Cms.Episode epDtsHd = new Cms.Episode();
        epDtsHd.name = "Show.S01E01.DTS-HD.MA.2160p.mkv";
        List<String> dtsSpecs =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, epDtsHd, null, null);
        check(
                !dtsSpecs.isEmpty() && "4K".equals(dtsSpecs.get(0)) && !dtsSpecs.contains("高清"),
                "DTS-HD never false-positives as '高清' and ranks 2160p -> '4K' first");

        Cms.Episode ep480 = new Cms.Episode();
        ep480.name = "第01集 480P";
        List<String> sdSpecs = TvEpisodeFocusCard.extractEpisodeSpecLabels(null, ep480, null, null);
        check(
                sdSpecs.size() == 1 && "480P".equals(sdSpecs.get(0)),
                "480P never duplicates alongside MediaBadges 'SD'");

        Cms.Episode epUrlHd = new Cms.Episode();
        epUrlHd.name = "第01集";
        epUrlHd.url = "https://cdn.example.test/hd/01.m3u8";
        List<String> urlHdSpecs =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, epUrlHd, null, null);
        check(!urlHdSpecs.contains("高清"), "URL path '/hd/' never false-positives as '高清'");

        Cms.Video remarks1080 = new Cms.Video();
        remarks1080.remarks = "更新至10集 1080P 杜比视界";
        List<String> noConflict4k =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, epMedia, remarks1080, null);
        check(
                noConflict4k.size() == 1 && "4K".equals(noConflict4k.get(0)),
                "4K episode never gets conflicting '1080p' or cross-line 'DV' leaked from video.remarks");

        Cms.Episode ep720 = new Cms.Episode();
        ep720.name = "第01集";
        ep720.media = new JSONObject("{\"width\": 1280, \"height\": 720}");
        List<String> noDvLeak =
                TvEpisodeFocusCard.extractEpisodeSpecLabels(null, ep720, remarks1080, null);
        check(
                noDvLeak.size() == 1 && "720P".equals(noDvLeak.get(0)),
                "720p episode with structured resolution never leaks 'DV' from series video.remarks");

        // 2d. Structural check: wrapping BadgeFlowLayout + dedicated resolution & size tags
        String cardSrc = readTvSrc("TvEpisodeFocusCard.java");
        check(
                cardSrc.contains("MediaBadgeView.BadgeFlowLayout")
                        && cardSrc.contains("\"episode-card-resolution\"")
                        && cardSrc.contains("\"episode-card-size\"")
                        && cardSrc.contains("extractFileSizeLabel(episode, scraped)"),
                "TvEpisodeFocusCard uses wrapping BadgeFlowLayout so resolution and file size pills never clip");
    }

    private static void testWallpaperAutoDisablesDetailPosterAndSpansPages() throws Exception {
        // 3a. Pure policy helpers
        check(
                HomeAmbient.shouldDisableDetailArtworkForBgMode(Prefs.BG_MODE_WALLPAPER)
                        && !HomeAmbient.shouldDisableDetailArtworkForBgMode(Prefs.BG_MODE_ADAPTIVE)
                        && !HomeAmbient.shouldDisableDetailArtworkForBgMode(Prefs.BG_MODE_GRADIENT)
                        && !HomeAmbient.shouldDisableDetailArtworkForBgMode(Prefs.BG_MODE_DARK),
                "Only BG_MODE_WALLPAPER automatically disables detail page poster artwork");

        check(
                HomeAmbient.shouldUseWallpaperOnDetail(true, false)
                        && !HomeAmbient.shouldUseWallpaperOnDetail(true, true)
                        && !HomeAmbient.shouldUseWallpaperOnDetail(false, false)
                        && !HomeAmbient.shouldUseWallpaperOnDetail(false, true),
                "Detail page reveals custom wallpaper iff wallpaper is active and detail artwork is disabled");

        // 3b. Source wiring checks across all wallpaper setters and multi-page backdrop host
        String settingsSrc = readTvSrc("SettingsScreen.java");
        String uploadSrc = readTvSrc("WallpaperUploadDialog.java");
        String remoteSrc = readTvSrc("TvRemoteConfigDialog.java");
        String mainSrc = readTvSrc("MainActivity.java");
        String detailSrc = readTvSrc("TvV17DetailScreen.java");
        String surfaceSrc = readTvSrc("TvPageSurface.java");
        check(
                settingsSrc.contains("HomeAmbient.applyWallpaperModePrefs(")
                        && uploadSrc.contains("HomeAmbient.applyWallpaperModePrefs(")
                        && remoteSrc.contains("HomeAmbient.applyWallpaperModePrefs(")
                        && mainSrc.contains("void ensureTvWallpaperBackdrop(")
                        && mainSrc.contains("ensureTvWallpaperBackdrop(nextRoot)")
                        && detailSrc.contains("HomeAmbient.shouldUseWallpaperOnDetail(")
                        && detailSrc.contains("Color.TRANSPARENT")
                        && surfaceSrc.contains("HomeAmbient.isTvWallpaperActive("),
                "All wallpaper setters auto-disable TV_DETAIL_ARTWORK and TV pages share the custom wallpaper backdrop");
    }

    private static void testRedesignedTvSourcePickerLayout() throws Exception {
        // 4a. Compact TV site grid column density across 1080p, 720p, and large-font TVs
        check(
                SourcePicker.computeTvCompactSiteColumns(1420, 2.0f, 1.0f) == 4
                        && SourcePicker.computeTvCompactSiteColumns(1160, 2.0f, 1.0f) == 4
                        && SourcePicker.computeTvCompactSiteColumns(1378, 2.0f, 1.25f) == 3
                        && SourcePicker.computeTvCompactSiteColumns(854, 2.0f, 1.0f) == 3
                        && SourcePicker.computeTvCompactSiteColumns(600, 2.0f, 1.0f) == 2
                        && SourcePicker.computeTvCompactSiteColumns(400, 2.0f, 1.0f) == 1,
                "SourcePicker.computeTvCompactSiteColumns gives 4 cols on 1080p TV and adapts cleanly to 720p & large fonts");

        // 4b. Left rail width scales cleanly and never exceeds 25% of inner dialog width
        int rail1080 = SourcePicker.computeTvRailWidthPx(1768, 2.0f, 1.0f);
        int railNarrow = SourcePicker.computeTvRailWidthPx(1000, 2.0f, 1.0f);
        check(
                rail1080 >= 296 && rail1080 <= 364 && railNarrow <= 250,
                "SourcePicker.computeTvRailWidthPx keeps left sidebar compact and bounded <= 25% width");

        // 4c. 4-column deterministic grid focus stability (including ragged last row & LEFT rail
        // exit)
        check(
                SourcePicker.computeNextGridPosition(0, 4, 26, View.FOCUS_LEFT)
                                == SourcePicker.GRID_EXIT_LEFT
                        && SourcePicker.computeNextGridPosition(12, 4, 26, View.FOCUS_LEFT)
                                == SourcePicker.GRID_EXIT_LEFT
                        && SourcePicker.computeNextGridPosition(13, 4, 26, View.FOCUS_LEFT) == 12
                        && SourcePicker.computeNextGridPosition(3, 4, 26, View.FOCUS_RIGHT)
                                == SourcePicker.GRID_HOLD
                        && SourcePicker.computeNextGridPosition(23, 4, 26, View.FOCUS_DOWN) == 25
                        && SourcePicker.computeNextGridPosition(24, 4, 26, View.FOCUS_DOWN)
                                == SourcePicker.GRID_EXIT_DOWN
                        && SourcePicker.computeNextGridPosition(25, 4, 26, View.FOCUS_DOWN)
                                == SourcePicker.GRID_EXIT_DOWN
                        && SourcePicker.computeNextGridPosition(2, 4, 26, View.FOCUS_UP)
                                == SourcePicker.GRID_EXIT_UP,
                "4-column SourcePicker grid handles LEFT-to-rail from any row, right-edge hold, and ragged final row");

        // 4d. Structural check: TV split layout, sidebar rail, compact card height, and D-pad
        // wiring
        String pickerSrc = readTvSrc("SourcePicker.java");
        check(
                pickerSrc.contains("\"source-tv-sidebar\"")
                        && pickerSrc.contains("\"source-tv-split\"")
                        && pickerSrc.contains("tvSplit.setClipChildren(true)")
                        && pickerSrc.contains("railScroll.setClipChildren(true)")
                        && pickerSrc.contains("computeTvCompactSiteColumns(")
                        && pickerSrc.contains("focusLeftRail()")
                        && pickerSrc.contains("focusContentFromRail()")
                        && pickerSrc.contains("catPawAvailable == curCatPaw")
                        && (pickerSrc.contains("a.dp(tv ? 42 : 60)")
                                || pickerSrc.contains("a.dp(tv ? 44 : 60)"))
                        && pickerSrc.contains("titleView.setSingleLine(true)"),
                "SourcePicker TV layout clips sidebar scroll, validates full shell cache key, and wires compact cards + rail");
        String danmuDlgSrc = readTvSrc("TvDanmuSearchDialog.java");
        String danmuPanelSrc = readTvSrc("DanmuSettingsPanel.java");
        check(
                danmuDlgSrc.contains("sv.setClipChildren(true)")
                        && danmuDlgSrc.contains("sv.setClipToPadding(true)")
                        && danmuDlgSrc.contains("sv.setClipToOutline(true)")
                        && danmuDlgSrc.contains("panes.setClipChildren(true)")
                        && danmuDlgSrc.contains("statusLabel.setMaxLines(2)")
                        && danmuPanelSrc.contains("scroll.setClipChildren(true)")
                        && danmuPanelSrc.contains("scrollCap.setClipChildren(true)"),
                "Manual danmaku search dialog and danmaku settings dialog strictly clip scrollable viewports so scrolled rows never bleed outside borders");
    }

    public static void main(String[] args) throws Exception {
        testNativeTombstoneAndCrashHardening();
        testEpisodeFocusCardSizeAndResolution();
        testWallpaperAutoDisablesDetailPosterAndSpansPages();
        testRedesignedTvSourcePickerLayout();
        System.out.println("PASS " + passed + " TV feedback batch regression & adversarial checks");
    }
}
