package com.cloud.movie;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite for the 5 Android Mobile fixes:
 *
 * <ol>
 *   <li>MPV cached playback freeze (~20 min): SDR initial vo=gpu, local cache=no &amp; TS lavf
 *       fflags, VideoFreezeWatchdog 2-stage recovery, and MediaDiskCache active-entry protection.
 *   <li>Home vertical scroll flicker/jitter: lightweight status bar polarity update, hero polarity
 *       hysteresis, posture relayout no-op guard, and non-relayout return-to-top visibility.
 *   <li>Series detail &amp; per-episode still scraping: CMS tag/episode parsing, season-aware smart
 *       TMDB matching, TMDB manual scrape candidates, episode number resolution, and still refresh.
 *   <li>Inline mini-player portrait short-drama aspect retention across episode switches.
 *   <li>Search page left source sidebar activation on standard Android phone widths.
 * </ol>
 */
public final class MobileBugfixWave2Checks {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readUtf8(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void writeBytes(File f, int size) throws Exception {
        byte[] data = new byte[size];
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                for (File child : list) deleteTree(child);
            }
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File repoRoot = args != null && args.length > 0 ? new File(args[0]) : new File(".");
        File srcRoot = new File(repoRoot, "android-mobile/src/main/java/com/cloud/movie");

        checkBug1MpvAndDiskCache(srcRoot);
        checkBug2HomeFlicker(srcRoot);
        checkBug3SeriesAndEpisodeScrape(srcRoot);
        checkBug4InlinePortraitAspect(srcRoot);
        checkBug5SearchSidebar();
        checkRetiredDonationEntry(repoRoot, srcRoot);
        checkBug6AutoScrollCatalogPagination(srcRoot);
        checkWave3OpenIssuesAndStability(srcRoot);

        System.out.println("ALL PASS (" + passed + " mobile bugfix wave-2 checks)");
    }

    private static String sha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(Files.readAllBytes(file.toPath()));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void checkRetiredDonationEntry(File repoRoot, File srcRoot) throws Exception {
        // Keep the legacy asset integrity checks independent from the active CloudTV interface.
        File wechatAsset =
                new File(
                        repoRoot,
                        "android-mobile/src/main/assets/" + MobileAuthorNotice.DONATE_WECHAT_ASSET);
        File alipayAsset =
                new File(
                        repoRoot,
                        "android-mobile/src/main/assets/" + MobileAuthorNotice.DONATE_ALIPAY_ASSET);
        check(
                wechatAsset.isFile()
                        && "bdd17706be7c0925cec3a93c3a5484a82a4a2cf2c1231ab23204b89254d0c045"
                                .equals(sha256Hex(wechatAsset))
                        && alipayAsset.isFile()
                        && "2c231a2f751c9640f9271da3941114967e1a78cc75d02919f6e5c3e4345a12a9"
                                .equals(sha256Hex(alipayAsset)),
                "Donate: bundled WeChat & Alipay QR assets exist and match official SHA-256 digests");
        check(
                "xx阳".equals(MobileAuthorNotice.DONATE_PAYEE_MASKED_NAME)
                        && MobileAuthorNotice.DONATE_PAYEE_VERIFY_TITLE.contains("xx阳")
                        && MobileAuthorNotice.DONATE_PAYEE_VERIFY_DETAIL.contains("xx阳")
                        && MobileAuthorNotice.DONATE_MESSAGE.contains("业余时间独立开发")
                        && MobileAuthorNotice.DONATE_MESSAGE.contains("同样珍贵")
                        && MobileAuthorNotice.DONATE_NOTICE_COMPACT.contains("永久免费")
                        && MobileAuthorNotice.DONATE_WECHAT_ASSET.equals(
                                MobileAuthorNotice.resolveDonateAssetPath(false))
                        && MobileAuthorNotice.DONATE_ALIPAY_ASSET.equals(
                                MobileAuthorNotice.resolveDonateAssetPath(true))
                        && MobileAuthorNotice.resolveDonateSaveFileName(false).endsWith(".jpg")
                        && MobileAuthorNotice.resolveDonateSaveFileName(true).endsWith(".jpg"),
                "Donate: preserves original heartfelt copy, payee xx阳 verification, and asset helpers");
        String mainSrc = readUtf8(new File(srcRoot, "MainActivity.java"));
        String updateSrc = readUtf8(new File(srcRoot, "UpdateScreen.java"));
        String settingsSrc = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        String indexSrc = readUtf8(new File(srcRoot, "MobileSettingsIndex.java"));
        check(
                !mainSrc.contains("MobileAuthorNotice.")
                        && !updateSrc.contains("MobileAuthorNotice.")
                        && !settingsSrc.contains("MobileAuthorNotice.")
                        && !settingsSrc.contains("ms-official-")
                        && !indexSrc.contains("ms-official-")
                        && indexSrc.contains("ms-updates"),
                "Retired donations: no startup, update, settings or search entry, updates remain searchable");
    }

    private static void checkBug1MpvAndDiskCache(File srcRoot) throws Exception {
        // 1A: SDR starts on vo=gpu even when HDR tone-mapping pref is enabled
        check(
                "gpu".equals(MpvPlayer.selectInitialVo(true, false, false)),
                "Bug1: SDR starts on vo=gpu even with HDR tone-mapping preference enabled");
        check(
                "gpu-next".equals(MpvPlayer.selectInitialVo(true, false, true)),
                "Bug1: preflight HDR/Dolby Vision selects vo=gpu-next up front");
        check(
                "gpu-next".equals(MpvPlayer.selectInitialVo(false, true, false)),
                "Bug1: Anime4K shader selects vo=gpu-next up front");
        check(
                "gpu-next".equals(MpvPlayer.selectVo(true, false))
                        && "gpu".equals(MpvPlayer.selectVo(false, false)),
                "Bug1: legacy selectVo contract remains intact");

        // 1B: Local cached media uses zero-copy SDR hwdec, decoded loadfile paths, bounded async
        // cache with cache-pause=no, and B-frame-safe lavf fflags (no +igndts)
        check(
                "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.selectInitialHwdecMode(
                                                0, false, true, false, "", ""))
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.selectInitialHwdecMode(
                                                0, false, true, true, "", ""))
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.selectInitialHwdecMode(
                                                0, true, false, false, "", ""))
                        && "no"
                                .equals(
                                        MpvPlayer.selectInitialHwdecMode(
                                                2, false, true, false, "", "")),
                "Bug1: SDR cached/online streams start on zero-copy mediacodec while HDR/Anime4K/SW keep copy/no");
        check(
                MpvPlayer.isLocalMediaUri("file:///storage/emulated/0/Android/data/cache/ep1.m3u8")
                        && MpvPlayer.isLocalMediaUri("/data/user/0/cache/video.ts")
                        && MpvPlayer.shouldDisableMpvCachePause("file:///cache/ep1.mp4")
                        && !MpvPlayer.shouldDisableMpvCachePause("https://cdn.example/ep1.mp4")
                        && MpvPlayer.resolveLocalDemuxerBufferBytes(true) == 64 * 1024 * 1024
                        && MpvPlayer.resolveLocalDemuxerBufferBytes(false) == 8 * 1024 * 1024,
                "Bug1: local cached media keeps bounded async demuxer cache with cache-pause=no");
        check(
                "/storage/emulated/0/Movies/逐玉 第01集+特典.hls/master.m3u8"
                                .equals(
                                        MpvPlayer.resolveMpvLoadTarget(
                                                "file:///storage/emulated/0/Movies/%E9%80%90%E7%8E%89%20%E7%AC%AC01%E9%9B%86+%E7%89%B9%E5%85%B8.hls/master.m3u8"))
                        && "https://cdn.example/video%201.m3u8"
                                .equals(
                                        MpvPlayer.resolveMpvLoadTarget(
                                                "https://cdn.example/video%201.m3u8")),
                "Bug1: file:// URIs with CJK/spaces/plus decode to raw local paths for FFmpeg HLS/file demuxers");
        check(
                "fflags=+genpts+discardcorrupt"
                        .equals(
                                MpvPlayer.resolveLavfDemuxerOptions(
                                        "file:///storage/emulated/0/offline/ep1/index.m3u8")),
                "Bug1: local cached HLS sets genpts+discardcorrupt without B-frame-breaking +igndts");
        check(
                "fflags=+genpts+discardcorrupt"
                        .equals(MpvPlayer.resolveLavfDemuxerOptions("/cache/offline/ep1.ts")),
                "Bug1: local cached MPEG-TS sets genpts+discardcorrupt without +igndts");
        check(
                "skip_estimate_duration_from_pts=1"
                                .equals(
                                        MpvPlayer.resolveLavfDemuxerOptions(
                                                "http://127.0.0.1:6677/proxy/movie.iso"))
                        && ""
                                .equals(
                                        MpvPlayer.resolveLavfDemuxerOptions(
                                                "https://cdn.example/ep1.mkv")),
                "Bug1: ISO and remote MKV lavf options preserved");

        // 1C: VideoFreezeWatchdog 2-stage detection & recovery
        MpvPlayer.VideoFreezeWatchdog wd = new MpvPlayer.VideoFreezeWatchdog();
        check(
                wd.evaluate(1000L, true, true, false, 1200.0, 24.0, true, 0L, true, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog baseline healthy tick returns NONE");
        check(
                wd.evaluate(3000L, true, true, false, 1202.0, 24.0, true, 0L, true, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog normal 24fps playback returns NONE");
        // Audio advances while video fps drops to 0.0 for >= 5s on vo=gpu-next
        check(
                wd.evaluate(5000L, true, true, false, 1204.0, 0.0, true, 12L, true, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog starts stall window at t=5s");
        check(
                wd.evaluate(8000L, true, true, false, 1207.0, 0.0, true, 25L, true, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog waits for 5s continuous stall before firing");
        check(
                wd.evaluate(10500L, true, true, false, 1209.5, 0.0, true, 40L, true, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_FALLBACK_VO_GPU,
                "Bug1: watchdog Stage 1 downgrades vo=gpu-next to vo=gpu");
        // Cooldown window ignores immediate tick
        check(
                wd.evaluate(13000L, true, true, false, 1212.0, 0.0, true, 55L, false, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog respects post-recovery cooldown");
        // Still frozen after cooldown -> Stage 2 escalates error for Media3 takeover
        check(
                wd.evaluate(17000L, true, true, false, 1216.0, 0.0, true, 70L, false, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog starts Stage 2 window after cooldown");
        check(
                wd.evaluate(22500L, true, true, false, 1221.5, 0.0, true, 100L, false, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_ESCALATE_ERROR,
                "Bug1: watchdog Stage 2 escalates to Media3 fallback if still frozen");

        // Paused or buffering (no time-pos advance) never triggers false positive
        MpvPlayer.VideoFreezeWatchdog wdPause = new MpvPlayer.VideoFreezeWatchdog();
        wdPause.evaluate(1000L, true, true, false, 100.0, 0.0, true, 0L, false, false);
        check(
                wdPause.evaluate(9000L, true, true, false, 100.0, 0.0, true, 0L, false, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "Bug1: watchdog never false-triggers while buffering with stationary time-pos");

        // On vo=gpu directly, Stage 1 recycles VO
        MpvPlayer.VideoFreezeWatchdog wdGpu = new MpvPlayer.VideoFreezeWatchdog();
        wdGpu.evaluate(1000L, true, true, false, 500.0, 24.0, true, 0L, false, false);
        wdGpu.evaluate(3000L, true, true, false, 502.0, 0.0, true, 10L, false, false);
        check(
                wdGpu.evaluate(8500L, true, true, false, 507.5, 0.0, true, 45L, false, false)
                        == MpvPlayer.VideoFreezeWatchdog.ACTION_RECYCLE_VO,
                "Bug1: watchdog Stage 1 recycles vo when already on vo=gpu");

        // 1D: MediaDiskCache protects active session meta.json and prunes oldest blocks first
        File tempRoot = Files.createTempDirectory("marco-diskcache-active-").toFile();
        try {
            MediaDiskCache cache = new MediaDiskCache(tempRoot, 5000L);
            String proxyUrl =
                    cache.register(
                            "https://cdn.example/active-video.mp4",
                            Collections.<String, String>emptyMap());
            String sid = proxyUrl.substring(proxyUrl.indexOf("/kcache/") + 8);
            int q = sid.indexOf('?');
            if (q >= 0) sid = sid.substring(0, q);
            MediaDiskCache.Session activeSession = cache.getSession(sid);
            check(activeSession != null, "Bug1: registered MediaDiskCache session retrievable");

            File staleDir = new File(tempRoot, "stale_old_entry");
            staleDir.mkdirs();
            File staleMeta = new File(staleDir, "meta.json");
            writeBytes(staleMeta, 128);
            writeBytes(new File(staleDir, "b_0.bin"), 4000);
            staleMeta.setLastModified(1000L);

            File activeDir = new File(tempRoot, activeSession.cacheKey);
            activeDir.mkdirs();
            File activeMeta = new File(activeDir, "meta.json");
            writeBytes(activeMeta, 128);
            File b0 = new File(activeDir, "b_0.bin");
            File b1 = new File(activeDir, "b_1.bin");
            File b2 = new File(activeDir, "b_2.bin");
            File b3 = new File(activeDir, "b_3.bin");
            writeBytes(b0, 2000);
            writeBytes(b1, 2000);
            writeBytes(b2, 2000);
            writeBytes(b3, 2000);

            cache.trimIfNeeded();
            check(!staleDir.exists(), "Bug1: trimIfNeeded evicts inactive stale cache directory");
            check(
                    activeDir.isDirectory() && activeMeta.isFile(),
                    "Bug1: trimIfNeeded preserves active playback directory and meta.json");
            check(
                    !b0.exists() && !b1.exists() && b2.isFile() && b3.isFile(),
                    "Bug1: trimIfNeeded prunes oldest blocks first while keeping newest active blocks");
            check(
                    cache.totalCachedBytes() <= 5000L,
                    "Bug1: trimIfNeeded still honors maxBytes cap after active block pruning");
        } finally {
            deleteTree(tempRoot);
        }

        String mpvSrc = readUtf8(new File(srcRoot, "MpvPlayer.java"));
        check(
                mpvSrc.contains("MPVLib.setOptionString(\"framedrop\", \"vo\")")
                        && mpvSrc.contains("selectInitialVo(hdrToneMappingActive, anime4kActive")
                        && mpvSrc.contains("selectInitialHwdecMode(")
                        && mpvSrc.contains("rebindAttachedSurfaceVo(")
                        && mpvSrc.contains("hasValidAttachedSurface()")
                        && mpvSrc.contains("resolveMpvLoadTarget(mediaUri)")
                        && !mpvSrc.contains("+igndts")
                        && !mpvSrc.contains("largeViewportChange")
                        && mpvSrc.contains("MPVLib.observeProperty(\"estimated-vf-fps\"")
                        && mpvSrc.contains("MPVLib.observeProperty(\"vo-delayed-frame-count\"")
                        && mpvSrc.contains("MPV_VIDEO_FREEZE_DETECTED"),
                "Bug1: MpvPlayer wires framedrop, zero-copy SDR hwdec, decoded load target, safe EGL rebind, and freeze watchdog");
    }

    private static void checkBug2HomeFlicker(File srcRoot) throws Exception {
        // Hysteresis around 0.38..0.46 of heroHeight (1000px -> 380..460px deadband)
        check(
                MobileHomePage.computeHeroHeaderOverState(400, 1000, null)
                        && !MobileHomePage.computeHeroHeaderOverState(450, 1000, null),
                "Bug2: initial hero header polarity splits cleanly at 44%");
        check(
                MobileHomePage.computeHeroHeaderOverState(450, 1000, Boolean.TRUE)
                        && !MobileHomePage.computeHeroHeaderOverState(460, 1000, Boolean.TRUE),
                "Bug2: scrolling down stays overHero across 44%..45.9% hysteresis band");
        check(
                !MobileHomePage.computeHeroHeaderOverState(400, 1000, Boolean.FALSE)
                        && MobileHomePage.computeHeroHeaderOverState(379, 1000, Boolean.FALSE),
                "Bug2: scrolling up waits until <38% before flipping back to overHero");

        // Posture relayout guard skips redundant hero teardown when dimensions did not change
        check(
                !MobileHomePage.shouldRebuildHeroForPosture(
                        MobilePostureLayout.HeroLayoutMode.PORTRAIT_CENTERED,
                        1080,
                        1320,
                        MobilePostureLayout.HeroLayoutMode.PORTRAIT_CENTERED,
                        1080,
                        1321),
                "Bug2: posture relayout skips hero teardown when mode and size are unchanged");
        check(
                MobileHomePage.shouldRebuildHeroForPosture(
                                MobilePostureLayout.HeroLayoutMode.PORTRAIT_CENTERED,
                                1080,
                                1320,
                                MobilePostureLayout.HeroLayoutMode.BOOK_LEFT_ART_RIGHT_DECK,
                                1080,
                                1320)
                        && MobileHomePage.shouldRebuildHeroForPosture(
                                MobilePostureLayout.HeroLayoutMode.PORTRAIT_CENTERED,
                                1080,
                                1320,
                                MobilePostureLayout.HeroLayoutMode.PORTRAIT_CENTERED,
                                1080,
                                1500),
                "Bug2: posture relayout still rebuilds hero on real mode or dimension change");

        String homeSrc = readUtf8(new File(srcRoot, "MobileHomePage.java"));
        String mainSrc = readUtf8(new File(srcRoot, "MainActivity.java"));
        String shellSrc = readUtf8(new File(srcRoot, "MobileRootShell.java"));
        check(
                !homeSrc.contains("a.applyMobileSystemBars(")
                        && homeSrc.contains("a.updateMobileStatusBarIconPolarity("),
                "Bug2: MobileHomePage scroll listeners use lightweight updateMobileStatusBarIconPolarity");
        check(
                mainSrc.contains(
                        "void updateMobileStatusBarIconPolarity(boolean forceLightStatusIcons)"),
                "Bug2: MainActivity exposes lightweight status bar icon polarity updater");
        check(
                !shellSrc.contains("toTop.setVisibility(View.GONE)")
                        && shellSrc.contains("scrollActivePageToTop"),
                "Bug2: MobileRootShell avoids mid-fling return-to-top GONE relayout (delegated to Dynamic Pill Brand card)");
    }

    private static void checkBug3SeriesAndEpisodeScrape(File srcRoot) throws Exception {
        // 3A: CMS Chinese category tags
        check(
                "tv".equals(TmdbService.classifyCmsTagKind("国产剧"))
                        && "tv".equals(TmdbService.classifyCmsTagKind("美剧"))
                        && "tv".equals(TmdbService.classifyCmsTagKind("韩剧"))
                        && "tv".equals(TmdbService.classifyCmsTagKind("国产动漫"))
                        && "tv".equals(TmdbService.classifyCmsTagKind("大陆综艺"))
                        && "tv".equals(TmdbService.classifyCmsTagKind("爽文短剧"))
                        && "movie".equals(TmdbService.classifyCmsTagKind("科幻片"))
                        && "movie".equals(TmdbService.classifyCmsTagKind("动作片"))
                        && "".equals(TmdbService.classifyCmsTagKind("")),
                "Bug3: CMS regional/genre tags classify accurately into tv/movie");

        // 3B: Strict query recognizes real CMS Chinese tags & EP01/EP02 lines while rejecting
        // 1080p/4K
        Cms.Video cnDrama = new Cms.Video();
        cnDrama.title = "庆余年 第二季 [4K]";
        cnDrama.tag = "国产剧";
        cnDrama.year = "2024";
        cnDrama.remarks = "全36集";
        Cms.Line dramaLine = new Cms.Line();
        Cms.Episode ep1 = new Cms.Episode();
        ep1.name = "EP01";
        Cms.Episode ep2 = new Cms.Episode();
        ep2.name = "EP02";
        dramaLine.episodes.add(ep1);
        dramaLine.episodes.add(ep2);
        cnDrama.lines.add(dramaLine);

        TmdbService.SmartDetailQuery smart = TmdbService.buildSmartDetailQuery(cnDrama);
        check(
                smart != null
                        && "庆余年".equals(smart.title)
                        && "tv".equals(smart.preferredType)
                        && smart.season == 2
                        && "2024".equals(smart.year),
                "Bug3: buildSmartDetailQuery strips [4K], extracts base title and Season 2");

        // Season 2 CMS year (2024) matches TMDB Season 1 first_air_date (2019-11-26)
        JSONObject qynTmdb =
                new JSONObject()
                        .put("id", 95594)
                        .put("name", "庆余年")
                        .put("original_name", "庆余年")
                        .put("first_air_date", "2019-11-26")
                        .put("vote_count", 180)
                        .put("backdrop_path", "/qyn_bg.jpg");
        JSONObject unrelated =
                new JSONObject()
                        .put("id", 99999)
                        .put("name", "完全不相关剧集")
                        .put("first_air_date", "2024-05-01")
                        .put("vote_count", 500);
        JSONObject picked =
                TmdbService.pickSmartDetailHit(
                        smart, new JSONArray().put(unrelated).put(qynTmdb), "tv");
        check(
                picked == qynTmdb,
                "Bug3: smart matcher accepts Season 2 CMS year against TMDB Season 1 first_air_date");

        // Rejects unrelated low-confidence hits
        JSONObject garbage =
                TmdbService.pickSmartDetailHit(smart, new JSONArray().put(unrelated), "tv");
        check(garbage == null, "Bug3: smart matcher rejects unrelated candidates");

        // 3C: Episode number parsing for reversed/offset/named episodes
        Cms.Episode reversedEp = new Cms.Episode();
        reversedEp.name = "第36集";
        Cms.Episode s02e05 = new Cms.Episode();
        s02e05.name = "S02E05 决战";
        Cms.Episode previewEp = new Cms.Episode();
        previewEp.name = "第5集 预告";
        Cms.Episode bareEp = new Cms.Episode();
        bareEp.name = "04";
        Cms.Episode movieEp = new Cms.Episode();
        movieEp.name = "HD正片";
        check(
                MobileDetailScreen.resolveEpisodeNumberForStill(reversedEp, 0, 0) == 36
                        && MobileDetailScreen.resolveEpisodeNumberForStill(s02e05, 0, 1) == 6
                        && MobileDetailScreen.resolveEpisodeNumberForStill(bareEp, 9, 0) == 4
                        && MobileDetailScreen.resolveEpisodeNumberForStill(previewEp, 4, 0) == -1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(movieEp, 0, 0) == 1,
                "Bug3: resolveEpisodeNumberForStill maps reversed, SxxExx+offset, bare, and skips previews");

        Map<Integer, TmdbService.EpisodeStill> epMap = new HashMap<>();
        epMap.put(
                36,
                new TmdbService.EpisodeStill(
                        36, "大结局", "剧情", "https://image.tmdb.org/t/p/w300/ep36.jpg", "", 45));
        JSONObject boundWork =
                new JSONObject()
                        .put(
                                "episodeStills",
                                new JSONObject()
                                        .put("4", "https://image.tmdb.org/t/p/w300/ep4.jpg"));
        check(
                "https://image.tmdb.org/t/p/w300/ep36.jpg"
                                .equals(
                                        MobileDetailScreen.resolveEpisodeStillUrl(
                                                36, epMap, boundWork))
                        && "https://image.tmdb.org/t/p/w300/ep4.jpg"
                                .equals(
                                        MobileDetailScreen.resolveEpisodeStillUrl(
                                                4, epMap, boundWork))
                        && MobileDetailScreen.resolveEpisodeStillUrl(-1, epMap, boundWork)
                                .isEmpty(),
                "Bug3: resolveEpisodeStillUrl uses live TMDB map and boundWork episodeStills fallback");

        // 3D: MobileScrapeDialog parses TMDB candidates cleanly
        List<JSONObject> tmdbCandidates = new ArrayList<>();
        MobileScrapeDialog.parseTmdb(
                null,
                new JSONObject()
                        .put(
                                "results",
                                new JSONArray()
                                        .put(
                                                new JSONObject()
                                                        .put("id", 95594)
                                                        .put("media_type", "tv")
                                                        .put("name", "庆余年")
                                                        .put("first_air_date", "2019-11-26")
                                                        .put("poster_path", "/p.jpg")
                                                        .put("overview", "范闲的故事"))
                                        .put(
                                                new JSONObject()
                                                        .put("id", 11)
                                                        .put("media_type", "person")
                                                        .put("name", "张若昀"))),
                tmdbCandidates);
        check(
                tmdbCandidates.size() == 1
                        && "tmdb".equals(tmdbCandidates.get(0).optString("provider"))
                        && "tv".equals(tmdbCandidates.get(0).optString("kind"))
                        && "2019".equals(tmdbCandidates.get(0).optString("year"))
                        && MobileScrapeDialog.label(tmdbCandidates.get(0)).contains("TMDB"),
                "Bug3: MobileScrapeDialog parses TMDB candidates and formats TMDB source label");

        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        String chromeSrc = readUtf8(new File(srcRoot, "PlayerChrome.java"));
        String controlsSrc = readUtf8(new File(srcRoot, "PlaybackControls.java"));
        check(
                detailSrc.contains("refreshEpisodeTmdbStills(")
                        && detailSrc.contains("TmdbService.enrichDetailByBindingAsync(")
                        && detailSrc.contains("refreshSynopsisFromTmdb[0].run()")
                        && detailSrc.contains("holder.bindMetadata(")
                        && detailSrc.contains("ep-card-overview:")
                        && detailSrc.contains("showEpisodeSynopsisSheet(")
                        && chromeSrc.contains("MobileDetailScreen.resolveActiveEpisodeTitle(")
                        && controlsSrc.contains("MobileDetailScreen.resolveActiveEpisodeTitle("),
                "Bug3: MobileDetailScreen live-refreshes episode titles/overviews/stills and PlayerChrome/PlaybackControls surface them");

        // 3E: Netdisk filenames + per-episode title/overview scraping & Bangumi overview extraction
        Cms.Episode kdEp = new Cms.Episode();
        kdEp.name = "【韩剧】 12";
        Cms.Episode netdiskEp = new Cms.Episode();
        netdiskEp.name = "[1.74GB] F- 07.mp4";
        Cms.Episode mkvEp = new Cms.Episode();
        mkvEp.name = "我的有罪之人.S01E03.2160p.mkv";
        Cms.Episode libvio02 = new Cms.Episode();
        libvio02.name = "[LIBVIO]求婚大作战日版02";
        Cms.Episode libvio11 = new Cms.Episode();
        libvio11.name = "[LIBVIO]求婚大作战日版11";
        Cms.Episode libvioSp = new Cms.Episode();
        libvioSp.name = "[1.70GB] Q-求婚大作战-长泽雅美 [LIBVIO]求婚大作战日版SP.mp4";
        Cms.Episode dotsAac = new Cms.Episode();
        dotsAac.name = "太阳的后裔.02.1080p.AAC.mp4";
        Cms.Episode groupTail = new Cms.Episode();
        groupTail.name = "太阳的后裔.02.1080p.AAC.HD-GROUP.mp4";
        Cms.Episode cjkTech = new Cms.Episode();
        cjkTech.name = "太阳的后裔02.HD1080P.中韩双字.mp4";
        Cms.Episode bracketEp = new Cms.Episode();
        bracketEp.name = "太阳的后裔[02][1080P][HEVC].mkv";
        Cms.Episode techBefore = new Cms.Episode();
        techBefore.name = "狂飙 4K 02.mp4";
        Cms.Episode singleDigitSep = new Cms.Episode();
        singleDigitSep.name = "求婚大作战 2";
        Cms.Episode yearEp = new Cms.Episode();
        yearEp.name = "请回答1988";
        Cms.Episode ff10 = new Cms.Episode();
        ff10.name = "速度与激情10";
        Cms.Episode dune2 = new Cms.Episode();
        dune2.name = "沙丘2";
        Cms.Episode h265Ep = new Cms.Episode();
        h265Ep.name = "狂飙.H.265.mp4";
        Cms.Episode trailer02 = new Cms.Episode();
        trailer02.name = "花絮02";
        check(
                MobileDetailScreen.resolveEpisodeNumberForStill(kdEp, 0, 0) == 12
                        && MobileDetailScreen.resolveEpisodeNumberForStill(netdiskEp, 0, 0) == 7
                        && MobileDetailScreen.resolveEpisodeNumberForStill(mkvEp, 0, 0) == 3
                        && MobileDetailScreen.resolveEpisodeNumberForStill(
                                        libvio02, 0, 0, "Q-求婚大作战-长泽雅美")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(
                                        libvio11, 0, 0, "Q-求婚大作战-长泽雅美")
                                == 11
                        && MobileDetailScreen.resolveEpisodeNumberForStill(
                                        libvioSp, 11, 0, "Q-求婚大作战-长泽雅美")
                                == -1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(dotsAac, 0, 0, "太阳的后裔")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(groupTail, 0, 0, "太阳的后裔")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(cjkTech, 0, 0, "太阳的后裔")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(bracketEp, 0, 0, "太阳的后裔")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(techBefore, 0, 0, "狂飙")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(
                                        singleDigitSep, 0, 0, "求婚大作战")
                                == 2
                        && MobileDetailScreen.resolveEpisodeNumberForStill(yearEp, 0, 0, "请回答1988")
                                == 1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(ff10, 0, 0, "速度与激情10")
                                == 1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(dune2, 0, 0, "沙丘2") == 1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(h265Ep, 0, 0, "狂飙") == 1
                        && MobileDetailScreen.resolveEpisodeNumberForStill(trailer02, 1, 0, "某剧")
                                == -1,
                "Bug3E: resolveEpisodeNumberForStill extracts real episode numbers from netdisk filenames");

        check(
                "第 2 集"
                                .equals(
                                        EpisodeNameCleaner.clean(
                                                        "[LIBVIO]求婚大作战日版02", "Q-求婚大作战-长泽雅美", 1)
                                                .shortLabel)
                        && "第 11 集"
                                .equals(
                                        EpisodeNameCleaner.clean(
                                                        "[LIBVIO]求婚大作战日版11", "Q-求婚大作战-长泽雅美", 1)
                                                .shortLabel)
                        && "第 2 集"
                                .equals(
                                        EpisodeNameCleaner.clean(
                                                        "太阳的后裔.02.1080p.AAC.mp4", "太阳的后裔", 1)
                                                .shortLabel)
                        && "第 2 集"
                                .equals(
                                        EpisodeNameCleaner.clean(
                                                        "太阳的后裔02.HD1080P.中韩双字.mp4", "太阳的后裔", 1)
                                                .shortLabel)
                        && "第 2 集"
                                .equals(
                                        EpisodeNameCleaner.clean("狂飙 4K 02.mp4", "狂飙", 1)
                                                .shortLabel)
                        && "第 2 集"
                                .equals(
                                        EpisodeNameCleaner.clean(
                                                        "太阳的后裔.02.1080p.AAC.HD-GROUP.mp4",
                                                        "太阳的后裔",
                                                        1)
                                                .shortLabel)
                        && EpisodeNameCleaner.clean("速度与激情10", "速度与激情10", 1).episodeNumber == 1
                        && EpisodeNameCleaner.clean("花絮02", "某剧", 1).episodeNumber == 1
                        && EpisodeNameCleaner.clean("狂飙.H.265.mp4", "狂飙", 1).episodeNumber == 1
                        && EpisodeNameCleaner.clean("请回答1988", "请回答1988", 1).episodeNumber == 1
                        && EpisodeNameCleaner.clean("沙丘2", "沙丘2", 1).episodeNumber == 1
                        && EpisodeNameCleaner.clean("Part 2", "", 1).episodeNumber == 1,
                "Bug3E: EpisodeNameCleaner cleans CJK-attached and tech-tailed episode numbers without sequel/codec false hits");

        check(
                TmdbService.isGenericEpisodeTitle("第 1 集")
                        && TmdbService.isGenericEpisodeTitle("Episode 1")
                        && !TmdbService.isGenericEpisodeTitle("暴露危机")
                        && "暴露危机".equals(TmdbService.mergeEpisodeTitleText("暴露危机", "Episode 1"))
                        && "暴露危机".equals(TmdbService.mergeEpisodeTitleText("第 1 集", "暴露危机"))
                        && "第 1 集".equals(TmdbService.mergeEpisodeTitleText("第 1 集", "Episode 1")),
                "Bug3E: TmdbService preserves real zh-CN titles and upgrades generic placeholders cleanly");

        Map<Integer, TmdbService.EpisodeStill> richMap = new HashMap<>();
        richMap.put(
                1,
                new TmdbService.EpisodeStill(
                        1,
                        "暴露危机",
                        "泰刚集团下任接班人尹伊俊常务的秘书被发现遭人杀害。",
                        "https://image.tmdb.org/t/p/w300/ep1.jpg",
                        "2026-10-19",
                        62));
        String epTitle1 =
                MobileDetailScreen.resolveEpisodeDisplayTitle(
                        1, "第 1 集 · 【韩剧】 01", true, richMap, null, "我的有罪之人", "【韩剧】 01");
        String epOv1 =
                MobileDetailScreen.resolveEpisodeDisplayOverview(
                        1, richMap, null, "我的有罪之人", "【韩剧】 01");
        String subMeta1 =
                MobileDetailScreen.formatEpisodeCardSubMeta(
                        "2026 · ", 1, 1, true, "4K", richMap.get(1));
        JSONObject bgmOvs =
                MobileScrapeDialog.episodeOverviews(
                        new JSONObject()
                                .put(
                                        "data",
                                        new JSONArray()
                                                .put(
                                                        new JSONObject()
                                                                .put("type", 0)
                                                                .put("ep", 2)
                                                                .put("name_cn", "双面人生")
                                                                .put("desc", "白天秘书夜晚刑警"))));
        JSONObject boundWithOv =
                new JSONObject()
                        .put("kind", "tv")
                        .put("title", "我的有罪之人")
                        .put("episodeOverviews", bgmOvs);
        check(
                "暴露危机".equals(epTitle1)
                        && epOv1.contains("尹伊俊")
                        && "第1集 · 62分钟 · 4K".equals(subMeta1)
                        && "白天秘书夜晚刑警".equals(bgmOvs.optString("2"))
                        && "白天秘书夜晚刑警"
                                .equals(
                                        MobileSeriesScrape.episodeOverview(
                                                boundWithOv, "我的有罪之人", "第2集")),
                "Bug3E: resolves per-episode titles, synopses, runtimes, and Bangumi overviews end-to-end");
    }

    private static void checkBug4InlinePortraitAspect(File srcRoot) throws Exception {
        // Episode 1 portrait short drama (720x1280) inside 1080x607 half-screen inline stage
        VideoAspectPolicy.LayoutPlan ep1 =
                MobileInlinePlayer.resolveInlineAspectPlan(
                        1080, 607, 720, 1280, VideoAspectPolicy.MODE_FIT, false, true, 1080, 607);
        check(
                ep1 != null && ep1.viewWidth == 341 && ep1.viewHeight == 607,
                "Bug4: portrait short drama Episode 1 fits cleanly at 341x607 inside 1080x607 stage");

        // Episode switch transient: inlineVideoWidth/Height reset to 0 before onVideoSizeChanged
        VideoAspectPolicy.LayoutPlan switching =
                MobileInlinePlayer.resolveInlineAspectPlan(
                        1080,
                        607,
                        0,
                        0,
                        VideoAspectPolicy.MODE_FIT,
                        false,
                        true,
                        ep1.viewWidth,
                        ep1.viewHeight);
        check(
                switching != null && switching.viewWidth == 341 && switching.viewHeight == 607,
                "Bug4: switching episodes preserves 341x607 instead of stretching to 1080x607");

        // Once Episode 2 reports its real portrait dimensions -> exact 341x607
        VideoAspectPolicy.LayoutPlan ep2Portrait =
                MobileInlinePlayer.resolveInlineAspectPlan(
                        1080, 607, 720, 1280, VideoAspectPolicy.MODE_FIT, false, true, 341, 607);
        check(
                ep2Portrait != null
                        && ep2Portrait.viewWidth == 341
                        && ep2Portrait.viewHeight == 607,
                "Bug4: Episode 2 portrait dimensions lock exact 341x607 aspect");

        // Switching to a landscape episode (1280x720) snaps cleanly back to full 16:9 width
        VideoAspectPolicy.LayoutPlan ep2Landscape =
                MobileInlinePlayer.resolveInlineAspectPlan(
                        1080, 607, 1280, 720, VideoAspectPolicy.MODE_FIT, false, true, 341, 607);
        check(
                ep2Landscape != null
                        && Math.abs(ep2Landscape.viewWidth - 1080) <= 1
                        && ep2Landscape.viewHeight == 607,
                "Bug4: switching from portrait to landscape snaps cleanly to 16:9 stage width");

        // Explicit stretch mode still fills stage
        VideoAspectPolicy.LayoutPlan stretched =
                MobileInlinePlayer.resolveInlineAspectPlan(
                        1080,
                        607,
                        0,
                        0,
                        VideoAspectPolicy.MODE_FILL_STRETCH,
                        false,
                        true,
                        341,
                        607);
        check(
                stretched != null && stretched.viewWidth == 1080 && stretched.viewHeight == 607,
                "Bug4: MODE_FILL_STRETCH still expands intentionally");

        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        String movieSrc = readUtf8(new File(srcRoot, "MoviePlayer.java"));
        check(
                inlineSrc.contains("videoArea.isInLayout() || surfaceView.isInLayout()")
                        && inlineSrc.contains("videoArea.post(this::applyInlineAspect);")
                        && inlineSrc.contains("mp.setSurfaceSize(liveW, liveH);")
                        && inlineSrc.indexOf("mp.setSurfaceSize(liveW, liveH);")
                                < inlineSrc.indexOf("mp.setSurface(renderSurface);"),
                "Bug4: MobileInlinePlayer sets surfaceSize before setSurface and guards layout churn");
        check(
                movieSrc.contains("private void notifyCurrentVideoSizeIfValid()")
                        && movieSrc.contains("notifyCurrentVideoSizeIfValid();"),
                "Bug4: MoviePlayer replays valid video size on listener bind, STATE_READY, and first frame");
    }

    private static void checkBug5SearchSidebar() {
        check(
                MobileLargeScreenPolicy.searchSidebarDp(328, true) == 84,
                "Bug5: 360dp phone (stageDp=328) activates 84dp left search sidebar");
        check(
                MobileLargeScreenPolicy.searchSidebarDp(352, true) == 96
                        && MobileLargeScreenPolicy.searchSidebarDp(360, true) == 96,
                "Bug5: 384dp-392dp phones activate 96dp left search sidebar");
        check(
                MobileLargeScreenPolicy.searchSidebarDp(640, true) == 124
                        && MobileLargeScreenPolicy.searchSidebarDp(900, true) == 156,
                "Bug5: foldable and tablet widths keep 124dp/156dp left sidebar");
        check(
                MobileLargeScreenPolicy.searchSidebarDp(360, false) == 0
                        && MobileLargeScreenPolicy.searchSidebarDp(900, false) == 0,
                "Bug5: disabling search sidebar preference hides left rail on all widths");
        check(
                MobileLargeScreenPolicy.searchSidebarDp(260, true) == 0,
                "Bug5: extreme narrow multi-window sliver (<280dp) falls back to top filter bar");
        check(
                MobileLargeScreenPolicy.searchColumns(328 - 84 - 4, 1f) == 2,
                "Bug5: 360dp phone with 84dp sidebar still renders 2 poster columns cleanly");
    }

    private static void checkBug6AutoScrollCatalogPagination(File srcRoot) throws Exception {
        // 1. Cms.listing parses explicit pagecount, total/limit fallback, XML recordcount/pagesize,
        // and omitted pagecount
        Cms.Listing explicitJson =
                Cms.listing(
                        "{\"page\":1,\"pagecount\":5,\"list\":[{\"vod_id\":\"1\",\"vod_name\":\"片1\"}]}");
        Cms.Listing derivedJson =
                Cms.listing(
                        "{\"page\":1,\"total\":95,\"limit\":20,\"list\":[{\"vod_id\":\"2\",\"vod_name\":\"片2\"}]}");
        Cms.Listing omittedJson =
                Cms.listing("{\"page\":1,\"list\":[{\"vod_id\":\"3\",\"vod_name\":\"片3\"}]}");
        Cms.Listing derivedXml =
                Cms.listing(
                        "<?xml version=\"1.0\"?><rss><list page=\"1\" recordcount=\"45\" pagesize=\"20\">"
                                + "<video><id>x1</id><name>片X</name></video></list></rss>");
        check(
                explicitJson.pageCount == 5
                        && explicitJson.hasExplicitPageCount
                        && derivedJson.pageCount == 5
                        && derivedJson.hasExplicitPageCount
                        && omittedJson.pageCount == 1
                        && !omittedJson.hasExplicitPageCount
                        && derivedXml.pageCount == 3
                        && derivedXml.hasExplicitPageCount,
                "Bug6: Cms.listing parses explicit pagecount, derives pages from total/limit & XML recordcount/pagesize, and flags omitted pagecount");

        // 2. resolveHomeListingWithOrigin remembers first-category fallback ID for seamless page 2+
        // on 推荐
        SourceEngine fallbackEng =
                new SourceEngine() {
                    @Override
                    public String home() {
                        return "{\"class\":[{\"type_id\":\"cat_movie\",\"type_name\":\"电影\"}]}";
                    }

                    @Override
                    public String category(String categoryId, int page) {
                        return "{\"page\":"
                                + page
                                + ",\"pagecount\":12,\"list\":[{\"vod_id\":\"m1\",\"vod_name\":\"示例电影\",\"vod_pic\":\"https://img.example/1.jpg\"}]}";
                    }

                    @Override
                    public String detail(String videoId) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String search(String keyword, int page) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }
                };
        String fbHomeRaw = fallbackEng.home();
        MobileHomePage.ResolvedHomeListing resolved =
                MobileHomePage.resolveHomeListingWithOrigin(
                        fallbackEng, fbHomeRaw, Cms.categories(fbHomeRaw));
        check(
                resolved.fromFirstCategoryFallback
                        && "cat_movie".equals(resolved.effectiveCategoryId)
                        && resolved.listing.pageCount == 12
                        && resolved.listing.videos.size() == 1,
                "Bug6: resolveHomeListingWithOrigin captures first-category fallback ID for infinite pagination on 推荐");

        // 3. Auto-pagination decision gate & bottom scroll proximity
        check(
                MobileHomePage.canAutoLoadNextPage(
                                false, true, false, false, false, 1, 5, true, false, 20)
                        && !MobileHomePage.canAutoLoadNextPage(
                                false, true, false, false, false, 5, 5, true, false, 20)
                        && MobileHomePage.canAutoLoadNextPage(
                                false, true, false, false, false, 1, 1, false, true, 12)
                        && !MobileHomePage.canAutoLoadNextPage(
                                false, true, false, false, false, 1, 1, false, false, 12)
                        && !MobileHomePage.canAutoLoadNextPage(
                                true, true, false, false, false, 1, 5, true, true, 20)
                        && !MobileHomePage.canAutoLoadNextPage(
                                false, true, true, false, false, 1, 5, true, true, 20)
                        && !MobileHomePage.canAutoLoadNextPage(
                                false, true, false, true, false, 1, 5, true, true, 20)
                        && !MobileHomePage.canAutoLoadNextPage(
                                false, true, false, false, true, 1, 5, true, true, 20),
                "Bug6: canAutoLoadNextPage gates explicit pages, implicit spider probing, config sites, in-flight, exhausted, and failed states");

        check(
                !MobileHomePage.isNearScrollBottom(0, 800, 3000, 400)
                        && MobileHomePage.isNearScrollBottom(1900, 800, 3000, 400)
                        && MobileHomePage.isNearScrollBottom(0, 1400, 1100, 400)
                        && !MobileHomePage.isNearScrollBottom(0, 0, 3000, 400),
                "Bug6: isNearScrollBottom triggers near bottom and fills short viewports on tall tablets");

        // 4. Cross-page deduplication stops looping spiders immediately
        java.util.Set<String> seen = new java.util.HashSet<>();
        Cms.Video v1 = new Cms.Video();
        v1.id = "v1";
        v1.title = "片一";
        Cms.Video v2 = new Cms.Video();
        v2.id = "v2";
        v2.title = "片二";
        Cms.Video v1Dup = new Cms.Video();
        v1Dup.id = "v1";
        v1Dup.title = "片一";
        List<Cms.Video> page1Fresh =
                MobileHomePage.filterUnseenVideos(java.util.Arrays.asList(v1, v2), seen);
        List<Cms.Video> page2Repeat =
                MobileHomePage.filterUnseenVideos(java.util.Arrays.asList(v1Dup, v2), seen);
        check(
                page1Fresh.size() == 2 && page2Repeat.isEmpty(),
                "Bug6: filterUnseenVideos deduplicates cross-page repeats so looping sources stop paginating");

        // 5. Static wiring: no manual Load More buttons in MobileHomePage or PersonalNetdiskBrowser
        String homeSrc = readUtf8(new File(srcRoot, "MobileHomePage.java"));
        String netdiskSrc = readUtf8(new File(srcRoot, "PersonalNetdiskBrowser.java"));
        check(
                !homeSrc.contains("\"加载更多影片\"")
                        && !homeSrc.contains("\"加载更多 (\"")
                        && homeSrc.contains("maybeAutoLoadNextPageRef[0].run()")
                        && homeSrc.contains("\"grid-row-spacer\"")
                        && !netdiskSrc.contains("\"加载下一页（当前第 \"")
                        && netdiskSrc.contains("MobileHomePage.isNearScrollBottom("),
                "Bug6 wiring: MobileHomePage & PersonalNetdiskBrowser auto-paginate on downward scroll without manual load-more buttons and preserve flush multi-column rows");
    }

    private static void checkWave3OpenIssuesAndStability(File srcRoot) throws Exception {
        // 1. Crash 7cbc717e0482 / #314 / #312: Mali Android 16+ vo=gpu-next SIGSEGV guard
        check(
                MpvPlayer.isUnsafeGpuNextMaliPlatform(37, "O1_asic", "O1", "XRING O1", false)
                        && MpvPlayer.isUnsafeGpuNextMaliPlatform(37, "mt6991", "dash", "", false)
                        && MpvPlayer.isUnsafeGpuNextMaliPlatform(36, "unknown", "unknown", "", true)
                        && !MpvPlayer.isUnsafeGpuNextMaliPlatform(
                                36, "qcom", "sun", "SM8750", false)
                        && !MpvPlayer.isUnsafeGpuNextMaliPlatform(35, "O1_asic", "O1", "", true),
                "Wave3 Mali guard: flags Android 16+ Mali/Immortalis/XRING/Dimensity without touching Adreno or Android <=15");
        check(
                "gpu".equals(MpvPlayer.selectSafeInitialVo(true, true, true, true))
                        && "gpu-next"
                                .equals(MpvPlayer.selectSafeInitialVo(true, false, true, false))
                        && "gpu".equals(MpvPlayer.selectSafeInitialVo(true, false, false, false)),
                "Wave3 Mali guard: selectSafeInitialVo forces vo=gpu on Android 16+ Mali and preserves gpu-next elsewhere");

        // 2. MPV DASH .mpd direct routing + _mpvFallback SurfaceView HDR restoration
        check(
                PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "https://stream.example.invalid/live/master.mpd", null)
                        && PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "http://127.0.0.1:9978/proxy?do=stream&type=mpd", null)
                        && PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "data:application/dash+xml;base64,PG1wZD4=", null)
                        && !PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                "https://stream.example.invalid/movie.mp4", null),
                "Wave3 DASH routing: detects .mpd, type=mpd query, and data:application/dash+xml");
        JSONObject dashMedia = new JSONObject();
        check(
                PlaybackController.annotateDashMpvCompatibility(
                                "https://stream.example.invalid/hdr.mpd", dashMedia)
                        && dashMedia.optBoolean(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH),
                "Wave3 DASH routing: annotateDashMpvCompatibility marks media");
        PlaybackController.EnginePlan dashPlan =
                PlaybackController.planEngine(PlaybackController.ENGINE_MPV, dashMedia, true);
        check(
                dashPlan.engine == PlaybackController.ENGINE_MEDIA3,
                "Wave3 DASH routing: global MPV routes DASH directly to Media3");
        JSONObject mpvFallbackMedia = new JSONObject().put("_mpvFallback", true);
        JSONObject plainMedia = new JSONObject();
        check(
                !PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MPV,
                                mpvFallbackMedia,
                                "https://stream.example.invalid/movie.mkv",
                                true,
                                false,
                                false)
                        && !PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MPV,
                                dashMedia,
                                "https://stream.example.invalid/hdr.mpd",
                                true,
                                false,
                                false)
                        && PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MPV,
                                plainMedia,
                                "https://stream.example.invalid/movie.mkv",
                                true,
                                false,
                                false),
                "Wave3 HDR surface: _mpvFallback and DASH never trap Media3 on SDR TextureView");

        // 3. Quark spider transient HTTP 404 retry detector
        check(
                CspEngine.isRetryableQuarkTransientError(
                                "{\"url\":\"\",\"msg\":\"[quark](download) 夸克接口异常：HTTP 404\"}")
                        && CspEngine.isRetryableQuarkTransientError(
                                "{\"url\":\"\",\"msg\":\"文件不存在 21001\"}")
                        && !CspEngine.isRetryableQuarkTransientError(
                                "{\"url\":\"\",\"code\":401,\"msg\":\"未登录\"}")
                        && !CspEngine.isRetryableQuarkTransientError(
                                "{\"url\":\"https://stream.example.invalid/v.mp4\",\"msg\":\"ok\"}"),
                "Wave3 Quark 404: detects empty-URL transient 404/21001 while skipping 401 auth and valid URLs");

        // 4. Issue #316: Fullscreen top-left artistic watermark safe-top policy
        check(
                MobilePlayerOverlay.resolveWatermarkSafeTopPx(false, 0, 84) == 0
                        && MobilePlayerOverlay.resolveWatermarkSafeTopPx(false, 28, 84) == 28
                        && MobilePlayerOverlay.resolveWatermarkSafeTopPx(true, 0, 96) == 96,
                "Issue #316: landscape watermark anchors to true top cutout instead of HUD/gesture padding");

        // 5. Issue #301: Episode index lookup for detail highlight synchronization
        Cms.Line epLine = new Cms.Line();
        epLine.name = "线路1";
        Cms.Episode e1 = new Cms.Episode();
        e1.name = "第1集";
        e1.url = "https://stream.example.invalid/ep1.mp4";
        Cms.Episode e2 = new Cms.Episode();
        e2.name = "第2集";
        e2.url = "https://stream.example.invalid/ep2.mp4";
        epLine.episodes.add(e1);
        epLine.episodes.add(e2);
        Cms.Episode e2Copy = new Cms.Episode();
        e2Copy.name = "第2集";
        e2Copy.url = "https://stream.example.invalid/ep2.mp4";
        Cms.Episode missingEp = new Cms.Episode();
        missingEp.name = "第99集";
        missingEp.url = "https://stream.example.invalid/ep99.mp4";
        check(
                MobileDetailScreen.resolveEpisodeIndexInLine(epLine, e1) == 0
                        && MobileDetailScreen.resolveEpisodeIndexInLine(epLine, e2Copy) == 1
                        && MobileDetailScreen.resolveEpisodeIndexInLine(epLine, missingEp) == -1,
                "Issue #301: resolveEpisodeIndexInLine resolves exact, cloned, and missing episodes");

        // 6. Issue #297: Retaining _marco_depots after merging multiple sub-warehouses
        String prevRaw =
                "{\"urls\":[{\"name\":\"仓A\",\"url\":\"https://depot.example.invalid/a.json\"},"
                        + "{\"name\":\"仓B\",\"url\":\"https://depot.example.invalid/b.json\"}],"
                        + "\"sites\":[{\"key\":\"s1\",\"name\":\"源1\",\"type\":1,\"api\":\"https://api.example.invalid/a\"}]}";
        String mergedRaw =
                "{\"sites\":[{\"key\":\"s1\",\"name\":\"源1\",\"type\":1,\"api\":\"https://api.example.invalid/a\"},"
                        + "{\"key\":\"s2\",\"name\":\"源2\",\"type\":1,\"api\":\"https://api.example.invalid/b\"}]}";
        Cms.Config prevCfg = Cms.parseConfig(prevRaw, "https://depot.example.invalid/root.json");
        Cms.Config mergedCfg =
                Cms.parseConfig(mergedRaw, "https://depot.example.invalid/merged.json");
        Cms.Config retainedCfg =
                SourcePicker.retainDepotsAfterMerge(
                        mergedCfg, "https://depot.example.invalid/merged.json", prevCfg);
        check(
                prevCfg.depots.length() == 2
                        && mergedCfg.depots.length() == 0
                        && retainedCfg != null
                        && retainedCfg.depots.length() == 2
                        && retainedCfg.sites.size() == 2,
                "Issue #297: retainDepotsAfterMerge preserves multi-warehouse directory so 切换子仓库 stays visible");

        // 7. Issue #296 / #274 / #266: WebDAV sync deduplicates TV+Mobile duplicates & tombstones
        // superseded key
        WatchHistory.Entry tvEntry = new WatchHistory.Entry();
        tvEntry.site = "csp_demo::a1b2c3d4";
        tvEntry.id = "vod100";
        tvEntry.title = "测试剧集";
        tvEntry.poster = "https://img.example.invalid/poster.jpg";
        tvEntry.line = "线路A";
        tvEntry.episode = "第1集";
        tvEntry.position = 120_000;
        tvEntry.duration = 2_400_000;
        tvEntry.updated = 1_000L;
        WatchHistory.Entry mobEntry = new WatchHistory.Entry();
        mobEntry.site = "csp_demo";
        mobEntry.id = "vod100";
        mobEntry.title = "测试剧集";
        mobEntry.poster = "";
        mobEntry.line = "线路A";
        mobEntry.episode = "第2集";
        mobEntry.position = 300_000;
        mobEntry.duration = 2_400_000;
        mobEntry.updated = 2_000L;
        String tvRemotePayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", tvEntry), "[]", "", null, false, 1_500L);
        String mobLocalHist = WatchHistory.upsert("[]", mobEntry);
        CloudSync.MergeResult synced =
                CloudSync.merge(mobLocalHist, "[]", "", tvRemotePayload, 2_500L);
        List<WatchHistory.Entry> syncedList = WatchHistory.read(synced.historyJson);
        check(
                synced.historyCount == 1
                        && syncedList.size() == 1
                        && "第2集".equals(syncedList.get(0).episode)
                        && "https://img.example.invalid/poster.jpg"
                                .equals(syncedList.get(0).poster),
                "Issue #296: WebDAV merge collapses TV/Mobile duplicate into 1 entry and backfills poster");
        // Re-merging the stale TV snapshot must NOT resurrect the old duplicate
        CloudSync.MergeResult resynced =
                CloudSync.merge(
                        synced.historyJson, "[]", synced.tombstonesJson, tvRemotePayload, 2_600L);
        check(
                resynced.historyCount == 1,
                "Issue #296: re-merging stale TV snapshot does not resurrect collapsed duplicate");
        // A newer TV watch (updated=3000 > tombstone=2000) MUST still win!
        WatchHistory.Entry tvNewer = new WatchHistory.Entry();
        tvNewer.site = "csp_demo::a1b2c3d4";
        tvNewer.id = "vod100";
        tvNewer.title = "测试剧集";
        tvNewer.poster = "https://img.example.invalid/poster.jpg";
        tvNewer.line = "线路A";
        tvNewer.episode = "第3集";
        tvNewer.position = 450_000;
        tvNewer.duration = 2_400_000;
        tvNewer.updated = 3_000L;
        String tvNewerPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", tvNewer), "[]", "", null, false, 3_000L);
        CloudSync.MergeResult newerSynced =
                CloudSync.merge(
                        resynced.historyJson,
                        "[]",
                        resynced.tombstonesJson,
                        tvNewerPayload,
                        3_500L);
        List<WatchHistory.Entry> newerList = WatchHistory.read(newerSynced.historyJson);
        check(
                newerSynced.historyCount == 1
                        && newerList.size() == 1
                        && "第3集".equals(newerList.get(0).episode),
                "Issue #296: newer TV play still supersedes earlier mobile progress cleanly");

        // 8. Static wiring: #315 light-mode catalog contrast, Settings sheet flicker fix, #321
        // clarity
        String imgSrc = readUtf8(new File(srcRoot, "ImageLoader.java"));
        String catSrc = readUtf8(new File(srcRoot, "CatalogScreen.java"));
        String sheetSrc = readUtf8(new File(srcRoot, "MobileBottomSheet.java"));
        String settingsSrc = readUtf8(new File(srcRoot, "MobileSettingsScreen.java"));
        String shellSrc = readUtf8(new File(srcRoot, "MobileRootShell.java"));
        String inlineSrc = readUtf8(new File(srcRoot, "MobileInlinePlayer.java"));
        check(
                imgSrc.contains("a.isTvDevice() ? MainActivity.DARK : a.mobilePalette().bgCanvas")
                        && catSrc.contains("a.renderPage(tv ? title : \"\"")
                        && catSrc.contains("a.renderPage(tv ? s.name : \"\""),
                "Issue #315: Atmosphere respects mobile Light/Dark bgCanvas and CatalogScreen avoids duplicate white mobile title");
        check(
                sheetSrc.contains("final View scrim = new View(a);")
                        && sheetSrc.contains("boolean lightBars = !MobileTheme.of(a).isDark;")
                        && sheetSrc.contains("sheet.setVisibility(View.INVISIBLE);")
                        && settingsSrc.contains("populate(shell, body, sv);")
                        && settingsSrc.contains("addOnPreDrawListener(")
                        && shellSrc.contains("boolean animateOverlaySwap ="),
                "Settings flicker fix: isolated scrim view, theme-matched status bar polarity, in-place scroll-locked reload, and suppressed same-subpage swap animation");
        String indexSrc = readUtf8(new File(srcRoot, "MobileSettingsIndex.java"));
        check(
                settingsSrc.contains("随播放控件显示或隐藏")
                        && indexSrc.contains("随播放控件")
                        && inlineSrc.contains(
                                "MobileDetailScreen.syncActiveEpisodeHighlight(a, line, ep);"),
                "Issues #321 & #301: clear follow-controls hint/search index and inline episode highlight sync wired");

        // 9. Adversarial audit regressions (Wave 3 hardening)
        // 9a. MobileInlinePlayer API 23/24/25 SurfaceView guard + playbackErrored loop guard
        check(
                !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                23, false, false, false, false, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                24, false, true, false, false, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                25, false, true, false, false, false, 0, false)
                        && MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                26, false, true, false, false, false, 0, false)
                        && MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                24, false, false, false, false, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, true, false, false, false, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, false, false, true, false, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, false, false, false, true, false, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, false, false, false, false, true, 0, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, false, false, false, false, false, 1, false)
                        && !MobileInlinePlayer.shouldSwitchInlineToSurfaceView(
                                34, false, false, false, false, false, 0, true),
                "Audit 9a: shouldSwitchInlineToSurfaceView guards API 23, API 24-25 SystemPlayer, MPV, mini/PiP, and compatible output");

        // 9b. isMpvPlannedForVideoOutput precedence matches planEngine (TRY_MPV_FALLBACK >
        // _systemFallback/_softwareFallback)
        JSONObject tryMpvAfterSys =
                new JSONObject()
                        .put("_systemFallback", true)
                        .put("_softwareFallback", true)
                        .put(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK, true);
        JSONObject tryMpvBlockedByDash =
                new JSONObject()
                        .put("_systemFallback", true)
                        .put(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK, true)
                        .put(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH, true);
        check(
                PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MEDIA3,
                                tryMpvAfterSys,
                                "https://stream.example.invalid/movie.mkv",
                                true,
                                false,
                                false)
                        && PlaybackController.planEngine(
                                                PlaybackController.ENGINE_MEDIA3,
                                                tryMpvAfterSys,
                                                true)
                                        .engine
                                == PlaybackController.ENGINE_MPV
                        && !PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MEDIA3,
                                tryMpvBlockedByDash,
                                "https://stream.example.invalid/movie.mkv",
                                true,
                                false,
                                false),
                "Audit 9b: isMpvPlannedForVideoOutput matches planEngine precedence for TRY_MPV_FALLBACK vs _systemFallback/_softwareFallback");

        // 9c. Query-param DASH skips MediaDiskCache & fallback ladder skips TRY_MPV_FALLBACK on
        // DASH
        check(
                !MediaDiskCache.isCacheableDirectUrl(
                                "https://stream.example.invalid/play?format=mpd&id=1", null)
                        && !MediaDiskCache.isCacheableDirectUrl(
                                "https://stream.example.invalid/play?type=dash&id=1", null)
                        && MediaDiskCache.isCacheableDirectUrl(
                                "https://stream.example.invalid/play.mp4?token=1", null),
                "Audit 9c: MediaDiskCache never wraps query-param DASH manifests in /kcache/");
        JSONObject kcacheDashMedia = new JSONObject();
        check(
                PlaybackController.annotateDashMpvCompatibility(
                                "https://stream.example.invalid/play?type=mpd",
                                "http://127.0.0.1:9978/kcache/abc123",
                                kcacheDashMedia)
                        && kcacheDashMedia.optBoolean(
                                PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH),
                "Audit 9c: 3-arg annotateDashMpvCompatibility checks raw URL even when effective URL is proxied");
        JSONObject dashFallbackProbe =
                new JSONObject()
                        .put("_softwareFallback", true)
                        .put("_fallbackMode", 2)
                        .put("_systemFallback", true)
                        .put(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH, true);
        String nextDashStep =
                PlaybackController.advanceFallbackPlan(
                        dashFallbackProbe,
                        PlaybackController.ENGINE_SYSTEM,
                        true,
                        true,
                        true,
                        false);
        check(
                nextDashStep == null
                        && !dashFallbackProbe.optBoolean(
                                PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK),
                "Audit 9c: advanceFallbackPlan never queues TRY_MPV_FALLBACK on DASH streams");
        Cms.Episode dashInlineEp = new Cms.Episode();
        dashInlineEp.name = "第1集";
        dashInlineEp.url = "https://stream.example.invalid/hdr.mpd";
        dashInlineEp.media = dashFallbackProbe;
        int inlineDashRec =
                MobileInlinePlayer.decideNetdiskStreamRecovery(
                        null,
                        dashInlineEp,
                        PlaybackController.ENGINE_MEDIA3,
                        true,
                        true,
                        false,
                        false,
                        true);
        check(
                inlineDashRec == MobileInlinePlayer.NETDISK_RECOVERY_FAIL
                        && !dashFallbackProbe.optBoolean(
                                PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK),
                "Audit 9c: inline netdisk recovery never queues TRY_MPV_FALLBACK on DASH streams");

        // 9d. #297 retainDepotsAfterMerge keeps deleted depots from previous.raw, supports bare
        // arrays,
        //     and SubscriptionManager.preserveWarehouseMetadata retains _marco_depots on refresh
        String rawWith4Depots =
                "{\"_marco_warehouse\":\"https://depot.example.invalid/root.json\","
                        + "\"_marco_depots\":["
                        + "{\"name\":\"仓A\",\"url\":\"https://depot.example.invalid/a.json\"},"
                        + "{\"name\":\"仓B\",\"url\":\"https://depot.example.invalid/b.json\"},"
                        + "{\"name\":\"仓C\",\"url\":\"https://depot.example.invalid/c.json\"}"
                        + "],"
                        + "\"sites\":[{\"key\":\"s1\",\"name\":\"源1\",\"type\":1,\"api\":\"https://api.example.invalid/a\"}]}";
        Cms.Config filteredPrev =
                Cms.parseConfig(rawWith4Depots, "https://depot.example.invalid/root.json");
        // Simulate user deleting 仓C in-memory via applyDepotEditsToConfig
        filteredPrev.depots =
                new org.json.JSONArray()
                        .put(filteredPrev.depots.optJSONObject(0))
                        .put(filteredPrev.depots.optJSONObject(1));
        Cms.Config bareArraySelected =
                Cms.parseConfig(
                        "[{\"key\":\"s2\",\"name\":\"源2\",\"type\":1,\"api\":\"https://api.example.invalid/b\"}]",
                        "https://depot.example.invalid/b.json");
        Cms.Config retainedUnfiltered =
                SourcePicker.retainDepotsAfterMerge(
                        bareArraySelected, "https://depot.example.invalid/b.json", filteredPrev);
        check(
                retainedUnfiltered != null
                        && retainedUnfiltered.depots.length() == 3
                        && "https://depot.example.invalid/root.json"
                                .equals(retainedUnfiltered.warehouse),
                "Audit 9d: retainDepotsAfterMerge preserves deleted depots from previous.raw and handles bare array configs");
        String rebuiltMergedJson =
                "{\"sites\":[{\"key\":\"s1\",\"name\":\"源1\",\"type\":1,\"api\":\"https://api.example.invalid/a\"}]}";
        String preservedRefresh =
                SubscriptionManager.preserveWarehouseMetadata(rebuiltMergedJson, rawWith4Depots);
        Cms.Config preservedParsed = Cms.parseConfig(preservedRefresh, "merged://sub_test");
        check(
                preservedParsed.depots.length() == 3
                        && "https://depot.example.invalid/root.json"
                                .equals(preservedParsed.warehouse),
                "Audit 9d: SubscriptionManager.preserveWarehouseMetadata keeps _marco_depots across merged refresh");

        // 9e. #296 CloudSync: unrelated shows with same base site + numeric vod_id never collide,
        //     clock-skew loser tombstone never kills newer mobile plays, and syncHistory=false
        // never leaks hist: tombs
        WatchHistory.Entry showA = new WatchHistory.Entry();
        showA.site = "depot0::csp_AppYsV2";
        showA.id = "1234";
        showA.title = "庆余年";
        showA.episode = "第1集";
        showA.position = 100_000;
        showA.updated = 1_000L;
        WatchHistory.Entry showB = new WatchHistory.Entry();
        showB.site = "depot1::csp_AppYsV2";
        showB.id = "1234";
        showB.title = "三体";
        showB.episode = "第2集";
        showB.position = 200_000;
        showB.updated = 2_000L;
        String collidingLocal = WatchHistory.upsert(WatchHistory.upsert("[]", showA), showB);
        CloudSync.MergeResult noFalseDrop = CloudSync.merge(collidingLocal, "[]", "", null, 3_000L);
        check(
                noFalseDrop.historyCount == 2
                        && !noFalseDrop.tombstonesJson.contains("depot0::csp_AppYsV2"),
                "Audit 9e: unrelated shows sharing base site + numeric vod_id are preserved without tombstoning");

        // Clock skew: TV clock fast (+300s) wins over Mobile (+60s); Mobile later plays Ep3 at
        // +120s
        WatchHistory.Entry tvFast = new WatchHistory.Entry();
        tvFast.site = "csp_clock::11223344";
        tvFast.id = "42";
        tvFast.title = "时空剧集";
        tvFast.episode = "第1集";
        tvFast.position = 50_000;
        tvFast.updated = 1_300_000L;
        WatchHistory.Entry mobEp2 = new WatchHistory.Entry();
        mobEp2.site = "csp_clock";
        mobEp2.id = "42";
        mobEp2.title = "时空剧集";
        mobEp2.episode = "第2集";
        mobEp2.position = 90_000;
        mobEp2.updated = 1_060_000L;
        String tvFastPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", tvFast), "[]", "", null, false, 1_300_000L);
        CloudSync.MergeResult skewFirst =
                CloudSync.merge(
                        WatchHistory.upsert("[]", mobEp2), "[]", "", tvFastPayload, 1_065_000L);
        CloudSync.Tombstones skewTombs = CloudSync.Tombstones.read(skewFirst.tombstonesJson);
        check(
                skewFirst.historyCount == 1 && skewTombs.get("hist:" + mobEp2.key()) == 1_060_000L,
                "Audit 9e: superseded sibling is tombstoned at loser's own timestamp (clock-skew safe)");
        WatchHistory.Entry mobEp3 = new WatchHistory.Entry();
        mobEp3.site = "csp_clock";
        mobEp3.id = "42";
        mobEp3.title = "时空剧集";
        mobEp3.episode = "第3集";
        mobEp3.position = 180_000;
        mobEp3.updated = 1_120_000L; // > loser tombstone 1_060_000, < skewed TV clock 1_300_000
        CloudSync.MergeResult skewNext =
                CloudSync.merge(
                        WatchHistory.upsert("[]", mobEp3),
                        "[]",
                        skewFirst.tombstonesJson,
                        null,
                        1_125_000L);
        check(
                skewNext.historyCount == 1
                        && "第3集".equals(WatchHistory.read(skewNext.historyJson).get(0).episode),
                "Audit 9e: subsequent mobile play survives fast-clock TV tombstone");

        // syncHistory == false must never write hist: tombstones
        String dupLocalHist = WatchHistory.upsert(WatchHistory.upsert("[]", tvEntry), mobEntry);
        CloudSync.MergeResult subOnlyMerge =
                CloudSync.merge(dupLocalHist, "[]", "", null, true, false, null, 5_000L);
        check(
                !subOnlyMerge.tombstonesJson.contains("hist:"),
                "Audit 9e: syncHistory=false never pollutes tombstonesJson with hist: tombstones");

        // 9f. Static wiring checks for remaining audit fixes
        String mainSrc = readUtf8(new File(srcRoot, "MainActivity.java"));
        String ctrlSrc = readUtf8(new File(srcRoot, "SourceController.java"));
        String detailSrc = readUtf8(new File(srcRoot, "MobileDetailScreen.java"));
        String netdiskLibSrc = readUtf8(new File(srcRoot, "PersonalNetdiskLibrary.java"));
        check(
                settingsSrc.contains("shell.a.mobileShell != shell")
                        && settingsSrc.contains("vto.removeOnPreDrawListener(this)")
                        && settingsSrc.contains("if (!UiCompat.isAttached(sv))"),
                "Audit 9f: MobileSettingsScreen guards detached/finishing reload and ViewTreeObserver leak");
        check(
                mainSrc.contains("!isTvDevice() ? mobilePalette().textSecondary : MUTED")
                        && mainSrc.contains("!isTvDevice() ? mobilePalette().textPrimary : WHITE")
                        && ctrlSrc.contains(
                                "!a.isTvDevice() ? a.mobilePalette().textSecondary : MainActivity.MUTED")
                        && ctrlSrc.contains("SubscriptionManager.isMergedOrigin(origin)"),
                "Audit 9f: Light-mode renderPage/paragraph/loading contrast & merged origin protection wired");
        check(
                detailSrc.contains("findLineIndexInVideo(state.video, line, ep)")
                        && detailSrc.contains("bindPrimaryPlayButton(")
                        && detailSrc.contains("renderMobileEpisodes(")
                        && inlineSrc.contains("playbackErrored = true;")
                        && inlineSrc.contains("&& !playbackErrored")
                        && netdiskLibSrc.contains("boolean sleptFor404 = false;")
                        && netdiskLibSrc.contains("boolean resavedFor404 = false;")
                        && netdiskLibSrc.contains("if (!guard.isCurrent()) return null;"),
                "Audit 9f: Detail rebind/multipage/line-hop, inline failure loop guard, and Quark 404/412 retry budget wired");

        // 10. Round 2 adversarial audit regressions
        // 10a. Mali Android 16+ vo=gpu still promotes hwdec to mediacodec-copy for HDR tone-mapping
        check(
                MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, true, true, "mediacodec,mediacodec-copy", "gpu")
                        && !MpvPlayer.shouldPromoteHdrHardwarePipeline(
                                true, true, true, "mediacodec-copy", "gpu"),
                "Audit 10a: shouldPromoteHdrHardwarePipeline promotes hwdec even when vo is forced to gpu on Mali Android 16+");

        // 10b. MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI alone does not trap Media3 on SDR TextureView
        JSONObject staleForceDoviOnly =
                new JSONObject().put(PlaybackController.MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
        check(
                !PlaybackController.isMpvPlannedForVideoOutput(
                                PlaybackController.ENGINE_MEDIA3,
                                staleForceDoviOnly,
                                "https://stream.example.invalid/movie.mkv",
                                true,
                                false,
                                false)
                        && PlaybackController.planEngine(
                                                PlaybackController.ENGINE_MEDIA3,
                                                staleForceDoviOnly,
                                                true)
                                        .engine
                                == PlaybackController.ENGINE_MEDIA3,
                "Audit 10b: isMpvPlannedForVideoOutput matches planEngine when only FORCE_MPV_SOFTWARE_DOVI remains");

        // 10c. Order-independent equal-timestamp cross-device tie-breaking never causes mutual
        // tombstoning
        WatchHistory.Entry tieTv = new WatchHistory.Entry();
        tieTv.site = "csp_tie::a1b2c3d4";
        tieTv.id = "777";
        tieTv.title = "同刻剧集";
        tieTv.episode = "第1集";
        tieTv.position = 0;
        tieTv.duration = 2_400_000;
        tieTv.updated = 9_000L;
        WatchHistory.Entry tieMob = new WatchHistory.Entry();
        tieMob.site = "csp_tie";
        tieMob.id = "777";
        tieMob.title = "同刻剧集";
        tieMob.episode = "第1集";
        tieMob.position = 0;
        tieMob.duration = 2_400_000;
        tieMob.updated = 9_000L;
        String tieTvPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", tieTv), "[]", "", null, false, 9_000L);
        String tieMobPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", tieMob), "[]", "", null, false, 9_000L);
        CloudSync.MergeResult tieOnMob =
                CloudSync.merge(WatchHistory.upsert("[]", tieMob), "[]", "", tieTvPayload, 9_100L);
        CloudSync.MergeResult tieOnTv =
                CloudSync.merge(WatchHistory.upsert("[]", tieTv), "[]", "", tieMobPayload, 9_100L);
        List<WatchHistory.Entry> tieMobWin = WatchHistory.read(tieOnMob.historyJson);
        List<WatchHistory.Entry> tieTvWin = WatchHistory.read(tieOnTv.historyJson);
        // Merge both devices' outputs together — neither must delete the surviving winner!
        CloudSync.MergeResult tieReconverged =
                CloudSync.merge(
                        tieOnMob.historyJson,
                        "[]",
                        tieOnMob.tombstonesJson,
                        tieOnTv.payloadJson,
                        9_200L);
        check(
                tieMobWin.size() == 1
                        && tieTvWin.size() == 1
                        && tieMobWin.get(0).key().equals(tieTvWin.get(0).key())
                        && tieReconverged.historyCount == 1,
                "Audit 10c: order-independent tie-breaker elects identical winner on all devices without mutual tombstoning");

        // 10d. Cross-video episode isolation: generic line name + "第2集" with distinct URLs never
        // collide
        Cms.Video vidA = new Cms.Video();
        Cms.Line lineA = new Cms.Line();
        lineA.name = "量子资源";
        Cms.Episode epA2 = new Cms.Episode();
        epA2.name = "第2集";
        epA2.url = "https://cdn.example.invalid/showA_ep2.m3u8";
        lineA.episodes.add(epA2);
        vidA.lines.add(lineA);
        Cms.Video vidB = new Cms.Video();
        Cms.Line lineB = new Cms.Line();
        lineB.name = "量子资源";
        Cms.Episode epB2 = new Cms.Episode();
        epB2.name = "第2集";
        epB2.url = "https://cdn.example.invalid/showB_ep2.m3u8";
        lineB.episodes.add(epB2);
        vidB.lines.add(lineB);
        check(
                MobileDetailScreen.resolveEpisodeIndexInLine(lineB, epA2) == -1
                        && MobileDetailScreen.findLineIndexInVideo(vidB, lineA, epA2) == -1
                        && MobileDetailScreen.findLineIndexInVideo(vidA, lineA, epA2) == 0,
                "Audit 10d: distinct episode URLs prevent cross-video highlight hijacking on generic line/episode names");

        // 10e. Static wiring checks for Round 2 fixes
        String playCtrlSrc = readUtf8(new File(srcRoot, "PlaybackController.java"));
        String subMgrSrc = readUtf8(new File(srcRoot, "SubscriptionManager.java"));
        String chromeSrc = readUtf8(new File(srcRoot, "PlayerChrome.java"));
        String overlaySrc = readUtf8(new File(srcRoot, "MobilePlayerOverlay.java"));
        check(
                inlineSrc.contains("PlaybackEngineCleanup.release(mp);")
                        && readUtf8(new File(srcRoot, "PlaybackEngineCleanup.java"))
                                .contains("detachListeners(player);")
                        && inlineSrc.contains("PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH")
                        && playCtrlSrc.contains("requiresMpvForBlurayOrM2ts(ep.url, null, ep)")
                        && playCtrlSrc.contains("ep.media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_DASH);")
                        && subMgrSrc.contains("preserveWarehouseMetadata(parsed.raw, activeRaw)")
                        && chromeSrc.contains("a.mobilePlayerOverlay.refreshSafeInsets()")
                        && overlaySrc.contains("void refreshSafeInsets()")
                        && imgSrc.contains(
                                "MobileTheme.withAlpha(p.isDark ? 0x0A0B0E : p.bgCanvas, veilAlpha)")
                        && catSrc.contains("CrossSourceHistoryMerger.matchingKeysForRemoval(")
                        && sheetSrc.contains("SYSTEM_UI_FLAG_LIGHT_STATUS_BAR")
                        && sheetSrc.contains("sheet.getHeight() + bottomMargin")
                        && settingsSrc.contains(
                                "if (!UiCompat.isAttached(sv)) {\n                return;"),
                "Audit 10e: Round 2 fixes wired across inline launch, quality failover, refresh, insets, light veil, history removal, bottom sheet, and settings scroll");

        // 11. Round 3 adversarial audit regressions
        // 11a. CloudSync: deterministic pre-sort prevents order-dependent bucketing divergence on
        //      non-transitive optional tmdbKey AND same-key merge backfills tmdbKey/poster
        WatchHistory.Entry dune1 = new WatchHistory.Entry();
        dune1.site = "depot0::vod";
        dune1.id = "100";
        dune1.title = "沙丘";
        dune1.tmdbKey = "movie:841";
        dune1.episode = "正片";
        dune1.position = 10_000;
        dune1.updated = 3_000L;
        WatchHistory.Entry dune2 = new WatchHistory.Entry();
        dune2.site = "depot1::vod";
        dune2.id = "100";
        dune2.title = "沙丘";
        dune2.tmdbKey = "movie:438631";
        dune2.episode = "正片";
        dune2.position = 10_000;
        dune2.updated = 2_000L;
        WatchHistory.Entry duneTv = new WatchHistory.Entry();
        duneTv.site = "vod::11223344";
        duneTv.id = "100";
        duneTv.title = "沙丘";
        duneTv.tmdbKey = "";
        duneTv.episode = "正片";
        duneTv.position = 20_000;
        duneTv.updated = 4_000L;
        String dev1Local = WatchHistory.upsert(WatchHistory.upsert("[]", dune1), dune2);
        String dev2Local = WatchHistory.upsert(WatchHistory.upsert("[]", dune2), dune1);
        String duneTvPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", duneTv), "[]", "", null, false, 4_000L);
        CloudSync.MergeResult dev1Res = CloudSync.merge(dev1Local, "[]", "", duneTvPayload, 4_100L);
        CloudSync.MergeResult dev2Res = CloudSync.merge(dev2Local, "[]", "", duneTvPayload, 4_100L);
        CloudSync.MergeResult reconvergedDune =
                CloudSync.merge(
                        dev1Res.historyJson,
                        "[]",
                        dev1Res.tombstonesJson,
                        dev2Res.payloadJson,
                        4_200L);
        check(
                dev1Res.historyCount == 2
                        && dev2Res.historyCount == 2
                        && dev1Res.tombstonesJson.equals(dev2Res.tombstonesJson)
                        && reconvergedDune.historyCount == 2,
                "Audit 11a: deterministic pre-sort produces identical buckets/tombstones across device orderings");

        // Same-key WebDAV merge preserves locally enriched tmdbKey/poster when remote is newer
        WatchHistory.Entry sameLocal = new WatchHistory.Entry();
        sameLocal.site = "wogg";
        sameLocal.id = "555";
        sameLocal.title = "富元数据剧";
        sameLocal.poster = "https://img.example.invalid/wogg.jpg";
        sameLocal.tmdbKey = "tv:99999";
        sameLocal.doubanId = "1234567";
        sameLocal.mediaYear = "2025";
        sameLocal.episode = "第1集";
        sameLocal.position = 10_000;
        sameLocal.updated = 1_000L;
        WatchHistory.Entry sameRemote = new WatchHistory.Entry();
        sameRemote.site = "wogg";
        sameRemote.id = "555";
        sameRemote.title = "富元数据剧";
        sameRemote.poster = "";
        sameRemote.tmdbKey = "";
        sameRemote.doubanId = "";
        sameRemote.mediaYear = "";
        sameRemote.episode = "第2集";
        sameRemote.position = 30_000;
        sameRemote.updated = 2_000L;
        String sameRemotePayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", sameRemote), "[]", "", null, false, 2_000L);
        CloudSync.MergeResult sameMerged =
                CloudSync.merge(
                        WatchHistory.upsert("[]", sameLocal), "[]", "", sameRemotePayload, 2_100L);
        List<WatchHistory.Entry> sameList = WatchHistory.read(sameMerged.historyJson);
        check(
                sameList.size() == 1
                        && "第2集".equals(sameList.get(0).episode)
                        && "tv:99999".equals(sameList.get(0).tmdbKey)
                        && "1234567".equals(sameList.get(0).doubanId)
                        && "2025".equals(sameList.get(0).mediaYear)
                        && "https://img.example.invalid/wogg.jpg".equals(sameList.get(0).poster),
                "Audit 11a: same-key WebDAV merge preserves enriched tmdbKey/doubanId/mediaYear/poster");

        // 11b. PlaybackController.applyCandidateHeaders clears stale DASH/DoVi/fallback flags
        Cms.Episode qEp = new Cms.Episode();
        qEp.media =
                new JSONObject()
                        .put(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH, true)
                        .put(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS, true)
                        .put(PlaybackController.MEDIA_KEY_PROACTIVE_DOVI_MPV, true)
                        .put(PlaybackController.MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true)
                        .put(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK, true);
        PlaybackController.applyCandidateHeaders(
                null, qEp, new JSONObject().put("url", "https://stream.example.invalid/sdr.mp4"));
        check(
                !qEp.media.optBoolean(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH)
                        && !qEp.media.optBoolean(
                                PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                        && !qEp.media.optBoolean(PlaybackController.MEDIA_KEY_PROACTIVE_DOVI_MPV)
                        && !qEp.media.optBoolean(
                                PlaybackController.MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI)
                        && !qEp.media.optBoolean(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK),
                "Audit 11b: applyCandidateHeaders clears stale DASH/HLS/DoVi/fallback flags on quality switch");

        // 11c. Static wiring checks for remaining Round 3 fixes
        String diskCacheSrc = readUtf8(new File(srcRoot, "MediaDiskCache.java"));
        String cspSrc = readUtf8(new File(srcRoot, "CspEngine.java"));
        String normalizedInlineSrc = inlineSrc.replaceAll("\\s+", " ");
        check(
                inlineSrc.contains("final int syncSerial = loadSerial;")
                        && normalizedInlineSrc.contains("if (closed || syncSerial != loadSerial")
                        && playCtrlSrc.contains("oldSurface.listen(null);")
                        && playCtrlSrc.contains("oldSurface.release();")
                        && diskCacheSrc.contains("synchronized (activeServingKeys)")
                        && diskCacheSrc.contains(
                                "boolean isDash = !isHls && looksLikeDashPayload(ct, firstBlock);")
                        && cspSrc.contains("&& upstream != 404")
                        && cspSrc.contains("|| directQuarkStatus == 404")
                        && netdiskLibSrc.contains("boolean usedTranscoded = false;")
                        && netdiskLibSrc.contains(
                                "if (!usedTranscoded && fileNameLower.endsWith(\".iso\"))")
                        && subMgrSrc.contains("if (rebuildBundles.size() == activeMembers.size())"),
                "Audit 11c: Round 3 fixes wired across cookie-sync serial, fullscreen swap, disk cache, CspEngine 404, PersonalNetdiskLibrary guard/.iso, and SubscriptionManager");

        // 12. Round 4 adversarial audit regressions
        // 12a. CloudSync.sameHistory detects backfilled poster & title (changed == true)
        WatchHistory.Entry missingPosterLocal = new WatchHistory.Entry();
        missingPosterLocal.site = "wogg";
        missingPosterLocal.id = "888";
        missingPosterLocal.title = "三体";
        missingPosterLocal.poster = "";
        missingPosterLocal.episode = "第2集";
        missingPosterLocal.position = 120_000;
        missingPosterLocal.duration = 2_700_000;
        missingPosterLocal.updated = 2_000L;
        WatchHistory.Entry olderWithPosterRemote = new WatchHistory.Entry();
        olderWithPosterRemote.site = "wogg";
        olderWithPosterRemote.id = "888";
        olderWithPosterRemote.title = "三体";
        olderWithPosterRemote.poster = "https://img.example.invalid/santi.jpg";
        olderWithPosterRemote.episode = "第1集";
        olderWithPosterRemote.position = 60_000;
        olderWithPosterRemote.duration = 2_700_000;
        olderWithPosterRemote.updated = 1_000L;
        String olderPosterPayload =
                CloudSync.exportPayload(
                        WatchHistory.upsert("[]", olderWithPosterRemote),
                        "[]",
                        "",
                        null,
                        false,
                        1_000L);
        CloudSync.MergeResult posterBackfillRes =
                CloudSync.merge(
                        WatchHistory.upsert("[]", missingPosterLocal),
                        "[]",
                        "",
                        olderPosterPayload,
                        2_500L);
        check(
                posterBackfillRes.changed
                        && "https://img.example.invalid/santi.jpg"
                                .equals(
                                        WatchHistory.read(posterBackfillRes.historyJson)
                                                .get(0)
                                                .poster),
                "Audit 12a: backfilling poster/title marks MergeResult.changed == true");

        // 12b. SubscriptionManager.preserveWarehouseMetadata wraps bare JSON site array [...]
        String bareRefresh = "[{\"key\":\"s1\",\"name\":\"S1-v2\",\"type\":3,\"api\":\"csp_S1\"}]";
        String barePreserved =
                SubscriptionManager.preserveWarehouseMetadata(bareRefresh, rawWith4Depots);
        Cms.Config bareParsed =
                Cms.parseConfig(barePreserved, "https://depot.example.invalid/bare.json");
        check(
                bareParsed.depots.length() == 3 && bareParsed.sites.size() == 1,
                "Audit 12b: preserveWarehouseMetadata wraps bare JSON site arrays without losing _marco_depots");

        // 12c. PlaybackController.applyCandidateHeaders preserves episode-level Cookie/Referer/UA
        Cms.Episode hdrEp = new Cms.Episode();
        hdrEp.media =
                new JSONObject()
                        .put(
                                "header",
                                new JSONObject()
                                        .put("Cookie", "sid=abc")
                                        .put("Referer", "https://example.invalid/ref")
                                        .put("User-Agent", "BaseUA"));
        PlaybackController.applyCandidateHeaders(
                null,
                hdrEp,
                new JSONObject()
                        .put("url", "https://stream.example.invalid/q2.mp4")
                        .put("headers", new JSONObject().put("user-agent", "OverrideUA")));
        check(
                "sid=abc".equals(hdrEp.headers.get("Cookie"))
                        && "https://example.invalid/ref".equals(hdrEp.headers.get("Referer"))
                        && "OverrideUA".equals(hdrEp.headers.get("user-agent"))
                        && !hdrEp.headers.containsKey("User-Agent"),
                "Audit 12c: applyCandidateHeaders preserves episode-level headers and applies case-insensitive candidate overrides");

        // 12d. Static wiring checks for CspEngine HLS lease release, MediaDiskCache exact block
        // guard,
        //      and PersonalNetdiskLibrary trimQuarkTempFolderBestEffort guard
        check(
                cspSrc.contains("if (HlsStreamProxy.looksLikeHls(next.upstreamUrl, \"\"))")
                        && cspSrc.contains("proxy.releaseLease(next);")
                        && diskCacheSrc.contains(
                                "cached != null && cached.length >= expectedBlockLen")
                        && diskCacheSrc.contains(
                                "catch (java.io.FileNotFoundException prunedConcurrently)")
                        && diskCacheSrc.contains("firstBlock.length == expectedFirstLen")
                        && diskCacheSrc.contains("firstBlock.length == BLOCK_SIZE")
                        && netdiskLibSrc.contains(
                                "httpRequest(\"GET\", url, quarkCookieHeaders(cookies, false), null, cookies);\n            if (!guard.isCurrent()) return;"),
                "Audit 12d: Round 4 fixes wired across Quark HLS handoff, MediaDiskCache truncation/TOCTOU guards, and temp-folder deletion guard");
    }
}
