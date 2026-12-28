package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM regression suite covering:
 * 1) TVBox / 影视仓 / OK影视 search suggest (360影视 fallback, SEO suffix recovery, 1-char CJK,
 *    sequel promotion, ASCII literal priority, no single-char hijack, no premature auto-search)
 *    & search matching (wide recall + relevance ranking + optional exact-contains toggle).
 * 2) Hardened external search Intent (com.pilipala.marcomovie.action.SEARCH & ACTION_SEARCH),
 *    sanitization, rate limit, Privacy Space block, cold-start/onNewIntent wiring & Settings toggle.
 * 3) TV brand voice search (voice transcript normalization, RecognizerIntent & remote keys).
 * 4) MiTV4 API 23 / 128MB playback crash (abeb0f579b73) & Issue #356 hardening (deferred FFmpeg
 *    probing, API 23 relaxed probe skip, <=192MB IJK decoder mode, live headroom cap, sync
 *    pre-API-30 breadcrumb clear & stage diagnostics).
 * 5) Open TV GitHub Issues #353 (TvScrollView null/bounds), #352 (4K/HDR SurfaceView guard +
 *    grace period), #351 (CatalogScreen & HomeScreen ambient glow), and #305 (Accept-Encoding:
 *    identity header).
 */
public final class TvSearchVoiceIntentAndIssueFixesChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String readSrc(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static Cms.Video video(String id, String title) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        return v;
    }

    private static MediaCodecInfo fakeAudioCodec(String name, String mime) {
        return MediaCodecInfo.newInstance(name, mime, mime, null, true, false, true, false, false);
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        checkSearchSuggestAndMatching(root);
        checkExternalSearchAndVoice(root);
        checkApi23And192MbCrashHardening(root);
        checkOpenTvIssues(root);
        checkAdversarialRedTeamVectors(root);
        System.out.println("ALL PASS (" + checks + " TV search/voice/intent/crash/issue checks)");
    }

    private static void checkSearchSuggestAndMatching(Path root) throws Exception {
        Path assets = root.resolve("android-tv/src/main/assets/search");
        PhoneticSearchIndex master =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        Files.newInputStream(assets.resolve("title-phrases.txt")));
        PhoneticSearchIndex cold = master.newSession(true);

        // 1a. 360影视 suggest parser + combineOnlineResults
        String so360Json =
                "{\"errno\":0,\"data\":{\"longData\":{\"rows\":["
                        + "{\"titleTxt\":\"庆余年\",\"en_id\":\"abc1\"},"
                        + "{\"titleTxt\":\"庆余年第二季\",\"en_id\":\"abc2\"}"
                        + "]},\"suglist\":["
                        + "{\"word\":\"庆余年完整版\"},"
                        + "{\"word\":\"青云志\"}"
                        + "]}}";
        TvOnlineSuggest.Result so360 =
                TvOnlineSuggest.parse360KanSuggestDetailed(so360Json, "qyn", cold, 12);
        check(
                so360.titles.contains("庆余年")
                        && so360.titles.contains("庆余年第二季")
                        && so360.isCatalog("庆余年")
                        && so360.isCatalog("庆余年第二季")
                        && !so360.titles.contains("庆余年完整版"),
                "parse360KanSuggestDetailed parses catalog rows, recovers/dedupes clean titles");

        TvOnlineSuggest.Result sparseIqiyi =
                new TvOnlineSuggest.Result(
                        Collections.singletonList("庆余年"),
                        Collections.singleton(PhoneticSearchIndex.suggestionDedupeKey("庆余年")));
        TvOnlineSuggest.Result combined =
                TvOnlineSuggest.combineOnlineResults(sparseIqiyi, so360, 12);
        check(
                combined.titles.size() >= 3
                        && "庆余年".equals(combined.titles.get(0))
                        && combined.titles.contains("庆余年第二季")
                        && combined.titles.contains("青云志"),
                "combineOnlineResults supplements sparse primary results with fallback without duplicates");

        // 1b. 1-char CJK titles allowed & recoverable SEO suffix
        check(
                "影".equals(TvOnlineSuggest.cleanSuggestTitle("影"))
                        && "影".equals(TvOnlineSuggest.cleanSuggestTitle("《影》"))
                        && "".equals(TvOnlineSuggest.cleanSuggestTitle("a")),
                "cleanSuggestTitle accepts 1-char CJK movie titles like 影 while rejecting 1-char ASCII");
        check(
                "凡人修仙传".equals(TvOnlineSuggest.recoverCleanTitleFromNoise("凡人修仙传完整版", false))
                        && "汉宫飞燕"
                                .equals(
                                        TvOnlineSuggest.recoverCleanTitleFromNoise(
                                                "汉宫飞燕电视剧", false))
                        && "".equals(TvOnlineSuggest.recoverCleanTitleFromNoise("韩国犯罪电影全集", false))
                        && "".equals(TvOnlineSuggest.recoverCleanTitleFromNoise("庆余年预告", false)),
                "recoverCleanTitleFromNoise strips safe suffixes while never keeping trailers or category spam");

        // 1c. Sequel promotion in mergeDetailedSuggestions (online catalog sequel beats stale local
        // list)
        TvOnlineSuggest.Result qynOnline =
                new TvOnlineSuggest.Result(
                        Arrays.asList("庆余年", "庆余年第二季"),
                        new java.util.LinkedHashSet<>(
                                Arrays.asList(
                                        PhoneticSearchIndex.suggestionDedupeKey("庆余年"),
                                        PhoneticSearchIndex.suggestionDedupeKey("庆余年第二季"))));
        List<String> qynMerged =
                TvOnlineSuggest.mergeDetailedSuggestions(
                        qynOnline, Arrays.asList("清源诺", "青岩念", "轻语暖", "情缘难"), "qyn", cold, 8);
        check(
                qynMerged.size() >= 2
                        && "庆余年".equals(qynMerged.get(0))
                        && "庆余年第二季".equals(qynMerged.get(1)),
                "mergeDetailedSuggestions promotes online catalog sequel 庆余年第二季 right behind 庆余年");

        // 1d. Literal ASCII title priority in PhoneticSearchIndex even in pinyinInput mode
        PhoneticSearchIndex asciiSession = master.newSession(true);
        asciiSession.learnHotTitles(Arrays.asList("JOJO的奇妙冒险", "家有儿女"));
        List<String> jojoRes = asciiSession.suggestTitles("jojo", 8, true);
        check(
                !jojoRes.isEmpty() && "JOJO的奇妙冒险".equals(jojoRes.get(0)),
                "PhoneticSearchIndex ranks literal ASCII prefix JOJO的奇妙冒险 #1 in pinyinInput mode (got "
                        + jojoRes
                        + ")");

        // 1e. No truncated single-char hijack & TVBox typing auto-search suppression
        PinyinKeyboardModel kbd =
                new PinyinKeyboardModel(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")));
        kbd.input("fanr");
        check(
                !kbd.candidates().isEmpty()
                        && !GlobalSearchScreen.hasFullSyllableCandidate(
                                kbd.composition(), kbd.candidates()),
                "hasFullSyllableCandidate rejects truncated prefix candidate 'fan' for initials 'fanr'");
        kbd.clear();
        kbd.input("he");
        check(
                GlobalSearchScreen.hasFullSyllableCandidate(kbd.composition(), kbd.candidates()),
                "hasFullSyllableCandidate accepts true single-syllable 'he'");
        check(
                GlobalSearchScreen.shouldSuppressTvTypingAutoSearch(true, true, false, false)
                        && GlobalSearchScreen.shouldSuppressTvTypingAutoSearch(
                                true, false, true, false)
                        && !GlobalSearchScreen.shouldSuppressTvTypingAutoSearch(
                                false, true, false, false)
                        && !GlobalSearchScreen.shouldSuppressTvTypingAutoSearch(
                                true, false, false, false),
                "shouldSuppressTvTypingAutoSearch prevents premature multi-source spider storms during TV initials typing");

        // 1f. TVBox / OK影视 search matcher: wide recall + relevance ranking + optional exact mode
        SearchVariants.VideoMatch wideQyn = TvSearchMatcher.tvBoxSearchMatcher("庆余", false);
        Cms.Video vQyn = video("1", "庆余年");
        Cms.Video vQyn2 = video("2", "庆余年第二季");
        Cms.Video vActor = video("3", "功夫");
        Cms.Video vJunk = video("4", "暂无相关资源");
        check(
                wideQyn.test(vQyn)
                        && wideQyn.test(vQyn2)
                        && wideQyn.test(vActor)
                        && !wideQyn.test(vJunk),
                "TVBox wide mode accepts partial titles & actor hits while rejecting placeholder junk");

        SearchVariants.VideoMatch exactQyn = TvSearchMatcher.tvBoxSearchMatcher("庆余", true);
        check(
                exactQyn.test(vQyn)
                        && exactQyn.test(vQyn2)
                        && !exactQyn.test(vActor)
                        && !exactQyn.test(vJunk),
                "TVBox exact mode retains normalized substring containment (庆余 -> 庆余年) and drops non-matching titles");
        check(
                TvSearchMatcher.matchesTvBoxExact("地球", video("10", "流浪地球"))
                        && TvSearchMatcher.matchesTvBoxExact("白娘子", video("11", "新白娘子传奇"))
                        && TvSearchMatcher.matchesTvBoxExact("战狼2", video("12", "战狼II"))
                        && !TvSearchMatcher.matchesTvBoxExact("up", video("13", "Superman")),
                "TVBox exact mode supports substring/sequel variants and guards short-ASCII word boundaries");

        // Ranking puts exact > prefix > contains > actor-only > short-drama
        Cms.Site siteA = new Cms.Site();
        siteA.key = "a";
        siteA.name = "A";
        Cms.Video vExact = video("e1", "流浪地球");
        Cms.Video vPrefix = video("e2", "流浪地球2");
        Cms.Video vContains = video("e3", "重启流浪地球计划");
        Cms.Video vFallback = video("e4", "星际探险");
        List<TvSearchMatcher.Hit> mixedHits =
                Arrays.asList(
                        new TvSearchMatcher.Hit(siteA, vFallback),
                        new TvSearchMatcher.Hit(siteA, vContains),
                        new TvSearchMatcher.Hit(siteA, vPrefix),
                        new TvSearchMatcher.Hit(siteA, vExact));
        List<TvSearchMatcher.Hit> rankedHits =
                TvSearchMatcher.rankHitsForAllTab("流浪地球", mixedHits, false);
        check(
                rankedHits.get(0).video == vExact
                        && rankedHits.get(1).video == vPrefix
                        && rankedHits.get(2).video == vContains
                        && rankedHits.get(3).video == vFallback,
                "rankHitsForAllTab stably elevates exact > prefix > contains > spider-returned hits");
    }

    private static void checkExternalSearchAndVoice(Path root) throws Exception {
        check(
                Prefs.KEYS.length == 46,
                "Prefs.KEYS invariant remains strictly 46 after adding external search & exact-match prefs");
        check(
                TvSettingsRegistry.CAT_SOURCES.equals(
                        TvSettingsRegistry.categoryIdForRowTag(
                                "setting-" + Prefs.TV_EXTERNAL_SEARCH_ENABLED)),
                "TvSettingsRegistry registers TV_EXTERNAL_SEARCH_ENABLED under CAT_SOURCES");

        check(
                "庆余年"
                                .equals(
                                        TvExternalSearch.resolveKeyword(
                                                TvExternalSearch.ACTION_EXTERNAL_SEARCH,
                                                "  庆余年\r\n",
                                                null))
                        && "流浪地球"
                                .equals(
                                        TvExternalSearch.resolveKeyword(
                                                TvExternalSearch.ACTION_ANDROID_SEARCH,
                                                null,
                                                "流浪地球"))
                        && ""
                                .equals(
                                        TvExternalSearch.resolveKeyword(
                                                "android.intent.action.MAIN", "庆余年", "庆余年")),
                "TvExternalSearch resolves custom & standard SEARCH actions, strips control chars, ignores other actions");

        StringBuilder longKw = new StringBuilder();
        for (int i = 0; i < 120; i++) longKw.append('剧');
        String clamped =
                TvExternalSearch.resolveKeyword(
                        TvExternalSearch.ACTION_EXTERNAL_SEARCH, longKw.toString(), null);
        check(
                clamped.codePointCount(0, clamped.length()) == 80,
                "TvExternalSearch bounds external search keywords to 80 code points");

        check(
                TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 2000L, 0L)
                        && !TvExternalSearch.shouldDispatch(false, false, false, "庆余年", 2000L, 0L)
                        && !TvExternalSearch.shouldDispatch(true, true, false, "庆余年", 2000L, 0L)
                        && !TvExternalSearch.shouldDispatch(true, false, true, "庆余年", 2000L, 0L)
                        && !TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 2500L, 2000L)
                        && TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 2800L, 2000L),
                "TvExternalSearch enforces toggle, Privacy Space, blocking dialog, and 800ms rate limit");

        check(
                "熊出没".equals(TvExternalSearch.normalizeVoiceTranscript("我想看熊出没。"))
                        && "庆余年".equals(TvExternalSearch.normalizeVoiceTranscript("帮我搜索庆余年！"))
                        && "影".equals(TvExternalSearch.normalizeVoiceTranscript("影。"))
                        && "三体"
                                .equals(
                                        TvExternalSearch.pickVoiceResult(
                                                Arrays.asList("   ", "播放三体？", "三体"))),
                "TvExternalSearch cleans Chinese TV ASR punctuation & spoken command prefixes");

        String manifest = readSrc(root, "android-tv/src/main/AndroidManifest.xml");
        check(
                manifest.contains("com.pilipala.marcomovie.action.SEARCH")
                        && manifest.contains("android.intent.action.SEARCH"),
                "AndroidManifest declares com.pilipala.marcomovie.action.SEARCH and ACTION_SEARCH");

        String mainSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                mainSrc.contains("protected void onNewIntent(Intent intent)")
                        && mainSrc.contains("dispatchPendingExternalSearchIfReady()")
                        && mainSrc.contains("RecognizerIntent.ACTION_RECOGNIZE_SPEECH")
                        && mainSrc.contains("KEYCODE_VOICE_ASSIST")
                        && mainSrc.contains("KEYCODE_SEARCH"),
                "MainActivity wires cold-start/onNewIntent external search, RecognizerIntent voice, and remote voice/search keys");
    }

    private static void checkApi23And192MbCrashHardening(Path root) throws Exception {
        check(
                !DecoderRenderersFactory.shouldProbeRelaxedVideoCodecs(23, 0)
                        && DecoderRenderersFactory.shouldProbeRelaxedVideoCodecs(24, 0)
                        && !DecoderRenderersFactory.shouldProbeRelaxedVideoCodecs(28, 2),
                "DecoderRenderersFactory skips relaxed setCodecs(null) OMX probe on Android 6.0 (API 23)");

        check(
                DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                23, 128, false, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        && DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                29, 192, false, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        && !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                29, 256, false, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        && !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                23,
                                128,
                                false,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER),
                "DecoderRenderersFactory defers eager FFmpeg dlopen on pre-API-26/<=192MB only in ON mode");

        List<MediaCodecInfo> amlPlusGoogleAac =
                Arrays.asList(
                        fakeAudioCodec("OMX.amlogic.audio.decoder.ffmpeg", MimeTypes.AUDIO_AAC),
                        fakeAudioCodec("OMX.google.aac.decoder", MimeTypes.AUDIO_AAC));
        List<MediaCodecInfo> amlOnlyAc3 =
                Collections.singletonList(
                        fakeAudioCodec("OMX.amlogic.audio.decoder.ac3", MimeTypes.AUDIO_AC3));
        check(
                DecoderRenderersFactory.hasReliablePlatformAudioCodec(
                                MimeTypes.AUDIO_AAC, amlPlusGoogleAac)
                        && !DecoderRenderersFactory.hasReliablePlatformAudioCodec(
                                MimeTypes.AUDIO_AC3, amlOnlyAc3),
                "hasReliablePlatformAudioCodec detects clean AOSP AAC fallback without dlopen while requiring FFmpeg for AC-3");

        check(
                FfmpegAudioRenderer.isStandardPlatformAudioMime(MimeTypes.AUDIO_AAC)
                        && FfmpegAudioRenderer.isStandardPlatformAudioMime(MimeTypes.AUDIO_MPEG)
                        && !FfmpegAudioRenderer.isStandardPlatformAudioMime(MimeTypes.AUDIO_AC3)
                        && !FfmpegAudioRenderer.isStandardPlatformAudioMime(MimeTypes.AUDIO_DTS),
                "FfmpegAudioRenderer distinguishes standard AOSP audio from surround/cinema audio");

        // Issue #356: <=192MB IJK Auto mode keeps decoderMode=0 instead of forcing 3 (PREFER)
        check(
                MoviePlayer.resolveEffectiveDecoderMode(-1, 0, true, 192, false) == 0
                        && MoviePlayer.resolveEffectiveDecoderMode(-1, 0, true, 128, false) == 0
                        && MoviePlayer.resolveEffectiveDecoderMode(-1, 0, true, 256, true) == 0
                        && MoviePlayer.resolveEffectiveDecoderMode(-1, 0, true, 256, false) == 3
                        && MoviePlayer.resolveEffectiveDecoderMode(-1, 2, true, 192, false) == 2
                        && MoviePlayer.resolveEffectiveDecoderMode(1, 0, true, 192, false) == 1,
                "MoviePlayer.resolveEffectiveDecoderMode prevents Issue #356 forced PREFER mode on <=192MB IJK TVs");

        // Live heap headroom safety clamp on 128MB/192MB TVs
        int mb = 1024 * 1024;
        check(
                TvExoLoadControl.clampToLiveHeadroom(16 * mb, 128, false, 18L * mb) == 9 * mb
                        && TvExoLoadControl.clampToLiveHeadroom(16 * mb, 128, false, 4L * mb)
                                == 4 * mb
                        && TvExoLoadControl.clampToLiveHeadroom(24 * mb, 192, false, 144L * mb)
                                == 24 * mb
                        && TvExoLoadControl.clampToLiveHeadroom(32 * mb, 256, false, 16L * mb)
                                == 32 * mb,
                "TvExoLoadControl.clampToLiveHeadroom protects 128MB/192MB TVs under low headroom without hurting normal headroom");

        // Pre-API-30 breadcrumb stage diagnostics + sync same-PID cleanup
        File tmpDir = Files.createTempDirectory("tv-crash-stage-").toFile();
        try {
            long ts = System.currentTimeMillis() - 4000L;
            CrashReportStore.updatePreApi30PhaseBreadcrumb(
                    tmpDir,
                    CrashReportStore.ExitPhase.PLAYER_OPENING,
                    7777,
                    ts,
                    0,
                    0,
                    0,
                    140,
                    "0.7.28",
                    null,
                    "ATTACH_PREPARE heap=42/128MB");
            CrashReportStore.CrashReport tpl = new CrashReportStore.CrashReport();
            tpl.sdkInt = 23;
            check(
                    CrashReportStore.collectPreApi30Breadcrumb(tmpDir, 8888, ts + 2000L, tpl),
                    "collectPreApi30Breadcrumb harvests staged pre-API-30 breadcrumb");
            List<CrashReportStore.CrashReport> reports = CrashReportStore.loadReports(tmpDir);
            check(
                    reports.size() == 1
                            && reports.get(0)
                                    .stackTrace
                                    .contains("OpeningStage: ATTACH_PREPARE heap=42/128MB"),
                    "harvested pre-API-30 report preserves opening sub-stage & heap diagnostics");
        } finally {
            for (File f : tmpDir.listFiles() == null ? new File[0] : tmpDir.listFiles()) {
                if (f.isDirectory()) {
                    for (File sub : f.listFiles() == null ? new File[0] : f.listFiles())
                        sub.delete();
                }
                f.delete();
            }
            tmpDir.delete();
        }
    }

    private static void checkOpenTvIssues(Path root) throws Exception {
        // Issue #353: TvScrollView null child & childCount clamp in updateRange & dispatchDraw
        String scrollSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/TvScrollView.java");
        check(
                scrollSrc.contains("if (child == null || child.getVisibility() == GONE) continue;")
                        && scrollSrc.contains("int end = Math.min(lastLast, childCount - 1);")
                        && scrollSrc.contains(
                                "if (child != null && child.getVisibility() != GONE)"),
                "Issue #353: TvScrollView guards null child and out-of-bounds index in updateRange & dispatchDraw");

        // Issue #305 / PR #306: Accept-Encoding: identity always set, overriding case variants
        Map<String, String> inHeaders = new LinkedHashMap<>();
        inHeaders.put("User-Agent", "TestUA");
        inHeaders.put("accept-encoding", "gzip, deflate");
        Map<String, String> outHeaders = MoviePlayer.sanitizeHeadersForAddress(null, inHeaders);
        check(
                "identity".equals(outHeaders.get("Accept-Encoding"))
                        && !outHeaders.containsKey("accept-encoding")
                        && "TestUA".equals(outHeaders.get("User-Agent")),
                "Issue #305: MoviePlayer.sanitizeHeadersForAddress enforces Accept-Encoding: identity");

        // Issue #352: 4K/HDR TV streams never auto-downgrade SurfaceView -> TextureView & get 8s
        // grace
        check(
                !PlaybackController.shouldAllowBlackScreenTextureViewFallback(
                                true, true, 1920, 1080)
                        && !PlaybackController.shouldAllowBlackScreenTextureViewFallback(
                                true, false, 3840, 2160)
                        && PlaybackController.shouldAllowBlackScreenTextureViewFallback(
                                true, false, 1920, 1080)
                        && PlaybackController.shouldAllowBlackScreenTextureViewFallback(
                                false, true, 3840, 2160),
                "Issue #352: TV 4K/HDR streams are guarded against TextureView black-screen fallback");

        PlaybackOutputState hdrState = new PlaybackOutputState(1, false, true);
        hdrState.setHighResolutionOrHdr(true);
        hdrState.onSurfaceAttached(101, true, 1000L);
        hdrState.onDecoderPrepared(1000L, true);
        hdrState.onVideoTrackPresence(true, 1000L);
        hdrState.onPlayStateChanged(true, true, 1000L);
        check(
                hdrState.evaluateWatchdog(6500L, false) == PlaybackOutputState.WatchdogAction.NONE
                        && hdrState.evaluateWatchdog(9200L, false)
                                == PlaybackOutputState.WatchdogAction.REBIND_SURFACE,
                "Issue #352: 4K/HDR watchdog grants 8s initial first-frame grace before rebinding SurfaceView");

        // Issue #351: CatalogScreen mounts HomeAmbient & HomeScreen unpauses before syncing poster
        String catalogSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/CatalogScreen.java");
        String homeSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/HomeScreen.java");
        check(
                catalogSrc.contains("HomeAmbient catalogAmbient")
                        && catalogSrc.contains("catalogAmbient.posterReady(this)")
                        && catalogSrc.contains("catalogAmbient.follow(img)"),
                "Issue #351: CatalogScreen.videos mounts HomeAmbient and follows focused posters");
        int unpauseIdx = homeSrc.indexOf("ambient.setNavigationPaused(false);");
        int settleSyncIdx = homeSrc.indexOf("shouldSyncFocusedPosterAmbientOnSettle(", unpauseIdx);
        check(
                unpauseIdx > 0 && settleSyncIdx > unpauseIdx && settleSyncIdx - unpauseIdx < 400,
                "Issue #351: HomeScreen.settleNavigation unpauses ambient before syncing focused poster");
    }

    private static void checkAdversarialRedTeamVectors(Path root) throws Exception {
        // 1. Voice transcript normalization must NEVER corrupt real Chinese movie/drama titles
        check(
                "打开生活的正确方式".equals(TvExternalSearch.normalizeVoiceTranscript("打开生活的正确方式"))
                        && "搜索".equals(TvExternalSearch.normalizeVoiceTranscript("搜索"))
                        && "搜索风云".equals(TvExternalSearch.normalizeVoiceTranscript("搜索风云"))
                        && "想看你微笑".equals(TvExternalSearch.normalizeVoiceTranscript("想看你微笑"))
                        && "搜索".equals(TvExternalSearch.normalizeVoiceTranscript("我想看搜索。"))
                        && "影".equals(TvExternalSearch.normalizeVoiceTranscript("我想看影"))
                        && "庆余年".equals(TvExternalSearch.normalizeVoiceTranscript("搜索 庆余年"))
                        && "三体".equals(TvExternalSearch.normalizeVoiceTranscript("打开：三体！")),
                "Red-team: voice transcript normalization preserves real titles starting with 打开/搜索/想看 while stripping true commands");

        // 2. External search adversarial Intent payloads (surrogate pairs, control chars, flood)
        StringBuilder emojis = new StringBuilder();
        for (int i = 0; i < 95; i++) emojis.append("\uD83C\uDFAC"); // 🎬 surrogate pair
        String boundedEmoji =
                TvExternalSearch.resolveKeyword(
                        TvExternalSearch.ACTION_EXTERNAL_SEARCH, emojis.toString(), null);
        check(
                boundedEmoji.codePointCount(0, boundedEmoji.length()) == 80
                        && !Character.isHighSurrogate(
                                boundedEmoji.charAt(boundedEmoji.length() - 1)),
                "Red-team: 80-codepoint external search cap preserves surrogate-pair integrity");

        String ctrl =
                TvExternalSearch.resolveKeyword(
                        TvExternalSearch.ACTION_EXTERNAL_SEARCH,
                        "\u0000\u0007庆余年\r\n\t第二季\u001B",
                        null);
        check(
                ctrl.contains("庆余年")
                        && !ctrl.contains("\u0000")
                        && !ctrl.contains("\r")
                        && !ctrl.contains("\n")
                        && !ctrl.contains("\u001B"),
                "Red-team: external search strips null/CRLF/control characters cleanly");

        check(
                !TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 2799L, 2000L)
                        && TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 2800L, 2000L)
                        && TvExternalSearch.shouldDispatch(true, false, false, "庆余年", 500L, 0L)
                        && ""
                                .equals(
                                        TvExternalSearch.resolveKeyword(
                                                "android.intent.action.VIEW", "庆余年", "庆余年")),
                "Red-team: external search boundary cooldown (799ms vs 800ms) and action spoof rejection");

        String mainSrc =
                readSrc(root, "android-tv/src/main/java/com/pilipala/marcomovie/MainActivity.java");
        check(
                mainSrc.contains(
                                "final boolean externalSearchLaunched = dispatchPendingExternalSearchIfReady();")
                        && mainSrc.contains("} else if (!externalSearchLaunched")
                        && mainSrc.contains(
                                "if (!back.isEmpty()) {\n                leavePlayback();"),
                "Red-team: MainActivity prevents startup modal hijack over external search and guards empty back stack on playback teardown");

        // 3. Pre-API-30 CrashReportStore async/sync race protection
        File raceDir = Files.createTempDirectory("tv-crash-race-").toFile();
        try {
            java.util.concurrent.atomic.AtomicInteger serial =
                    new java.util.concurrent.atomic.AtomicInteger(10);
            int staleOpenSerial = serial.incrementAndGet(); // 11 (queued PLAYER_OPENING)
            serial.incrementAndGet(); // 12 (sync PLAYER_RELEASE already executed!)
            boolean wroteStale =
                    CrashReportStore.updatePreApi30PhaseBreadcrumbIfCurrent(
                            staleOpenSerial,
                            serial,
                            raceDir,
                            CrashReportStore.ExitPhase.PLAYER_OPENING,
                            9999,
                            System.currentTimeMillis(),
                            0,
                            0,
                            0,
                            140,
                            "0.7.28",
                            null,
                            "ENTER_PAGE heap=30/128MB");
            CrashReportStore.CrashReport tpl = new CrashReportStore.CrashReport();
            tpl.sdkInt = 23;
            boolean harvested =
                    CrashReportStore.collectPreApi30Breadcrumb(
                            raceDir, 10000, System.currentTimeMillis() + 5000L, tpl);
            check(
                    !wroteStale && !harvested && CrashReportStore.loadReports(raceDir).isEmpty(),
                    "Red-team: stale async PLAYER_OPENING after sync PLAYER_RELEASE is discarded with zero false crash report");
        } finally {
            for (File f : raceDir.listFiles() == null ? new File[0] : raceDir.listFiles()) {
                if (f.isDirectory()) {
                    for (File sub : f.listFiles() == null ? new File[0] : f.listFiles())
                        sub.delete();
                }
                f.delete();
            }
            raceDir.delete();
        }

        // 4. TvOnlineSuggest fallback latency budget & malformed payload resilience
        check(
                TvOnlineSuggest.shouldQueryNextSuggestBackend(0, 500L, false)
                        && TvOnlineSuggest.shouldQueryNextSuggestBackend(3, 2199L, false)
                        && !TvOnlineSuggest.shouldQueryNextSuggestBackend(4, 100L, false)
                        && !TvOnlineSuggest.shouldQueryNextSuggestBackend(
                                0, TvOnlineSuggest.MAX_FALLBACK_BUDGET_MS, false)
                        && !TvOnlineSuggest.shouldQueryNextSuggestBackend(0, 100L, true),
                "Red-team: TvOnlineSuggest bounds cascading fallback latency under dead/slow networks");

        check(
                TvOnlineSuggest.parseIqiyiSuggestDetailed("<html>502</html>", "qyn", null, 8)
                                .isEmpty()
                        && TvOnlineSuggest.parseYoukuSuggestDetailed("{broken", "qyn", null, 8)
                                .isEmpty()
                        && TvOnlineSuggest.parse360KanSuggestDetailed(
                                        "{\"data\":null}", "qyn", null, 8)
                                .isEmpty()
                        && "".equals(TvOnlineSuggest.recoverCleanTitleFromNoise("电视剧", false))
                        && ""
                                .equals(
                                        TvExternalSearch.pickVoiceResult(
                                                Collections.<String>emptyList())),
                "Red-team: suggest parsers & noise recovery safely reject HTML/malformed JSON/generic stems");

        // 5. TvSearchMatcher punctuation / C++ / single-letter ASCII / junk placeholder defenses
        check(
                !TvSearchMatcher.matchesTvBoxExact("!!!", video("p1", "???"))
                        && TvSearchMatcher.matchesTvBoxExact("C++", video("p2", "C++ Primer 教学"))
                        && !TvSearchMatcher.matchesTvBoxExact("C++", video("p3", "C语言入门"))
                        && TvSearchMatcher.matchesTvBoxExact("C", video("p4", "C语言"))
                        && !TvSearchMatcher.matchesTvBoxExact("C", video("p5", "Cat Story"))
                        && !TvSearchMatcher.tvBoxSearchMatcher("庆余年", false)
                                .test(video("p6", "没有找到相关片源")),
                "Red-team: TvSearchMatcher handles punctuation-only, C++ vs C, short ASCII boundary, and junk placeholders");

        // 6. GlobalSearchScreen Snapshot exactMatch isolation & stale suggestion ticket guard
        String gssSrc =
                readSrc(
                        root,
                        "android-tv/src/main/java/com/pilipala/marcomovie/GlobalSearchScreen.java");
        check(
                gssSrc.contains("saved.exactMatch == isExactSearchEnabled()")
                        && gssSrc.contains("renderedSuggestionTicket == suggestionSerial")
                        && gssSrc.contains("query.equals(lastRenderedSuggestionQuery)"),
                "Red-team: GlobalSearchScreen isolates Snapshot by exactMatch mode and blocks stale suggestion panel flashes");
    }
}
