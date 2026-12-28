package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * End-to-end regression suite for the 5 Android Mobile user feedback items:
 * <ol>
 *   <li>Module Management Bottom Sheet ({@link MobileModuleManagerSheet}, settings search index &amp;
 *       on-demand CatPaw/Python/JS/JAR runtime management)
 *   <li>Bilibili session-scoped playback reliability (active inline/mini/detail engine protection,
 *       ephemeral {@code detail_v1} cache bypass, script {@code /proxy} MPD sniff, CDN headers &amp;
 *       1-shot fresh detail retry)
 *   <li>Inline small-window player gestures ({@link PlayerGestureStateMachine} swipe seek,
 *       brightness/volume swipe, {@code >=350ms} long-press speed boost + lock, expanded SeekBar
 *       drag)
 *   <li>Engine consistency ({@code /hls.m3u8} &amp; {@code /seg.<ext>} routes, MPV
 *       {@code allowed_extensions=ALL}, 250ms surface-attach load deferral, TextureView pre-switch)
 *   <li>Blu-ray ISO Dual-Layer Dolby Vision Profile 7 -&gt; Profile 8.1 RPU conversion &amp; BDAV
 *       PID {@code 0x1011}+{@code 0x1015} merger.
 * </ol>
 */
public final class MobileUserFeedbacks2026Checks {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected android-mobile java source root");
        }
        Path srcDir = Paths.get(args[0]);

        verifyItem1MobileModuleManager(srcDir);
        verifyItem2MobileBilibiliReliability(srcDir);
        verifyItem3MobileInlineGesturesAndSeekBar(srcDir);
        verifyItem4MobileMpvEngineConsistency(srcDir);
        verifyItem5MobileDolbyVisionIsoProfile7To81();
        verifyItem6MobileSubscriptionRefreshEffectiveness(srcDir);

        System.out.println("MobileUserFeedbacks2026Checks: ALL " + passed + " CHECKS PASSED");
    }

    private static void verifyItem1MobileModuleManager(Path srcDir) throws Exception {
        Cms.Config cfg =
                Cms.parseConfig(
                        "{"
                                + "\"spider\":\"https://example.com/spider.jar;md5;0123456789abcdef0123456789abcdef\","
                                + "\"sites\":["
                                + "{\"key\":\"cp1\",\"name\":\"猫源站\",\"type\":3,\"api\":\"catpaw://0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef/site\"},"
                                + "{\"key\":\"py1\",\"name\":\"B站Py\",\"type\":3,\"api\":\"https://example.com/bili.py\"},"
                                + "{\"key\":\"dr1\",\"name\":\"DRPY站\",\"type\":3,\"api\":\"csp_Drpy\",\"ext\":\"https://example.com/rule.js\"},"
                                + "{\"key\":\"jar1\",\"name\":\"JAR站\",\"type\":3,\"api\":\"csp_AppYsV2\"},"
                                + "{\"key\":\"cms1\",\"name\":\"直连站\",\"type\":1,\"api\":\"https://example.com/api.php/provide/vod/\"}"
                                + "]}",
                        "https://example.com/config.json");
        MobileModuleManagerSheet.RequirementSummary req =
                MobileModuleManagerSheet.analyzeConfigRequirements(cfg);
        check(
                req.totalSites == 5
                        && req.catpawSites == 1
                        && req.pythonSites == 1
                        && req.jsDrpySites == 1
                        && req.jarSpiderSites == 1
                        && req.distinctJarDeclarations == 1,
                "MobileModuleManagerSheet classifies CatPaw, Python, JS/DRPY and JAR sites");

        List<MobileSettingsIndex.Entry> hitsCat = MobileSettingsIndex.search("猫源", false, false);
        List<MobileSettingsIndex.Entry> hitsMod = MobileSettingsIndex.search("模块管理", false, false);
        boolean foundCat = false;
        boolean foundMod = false;
        for (MobileSettingsIndex.Entry e : hitsCat) {
            if ("ms-module-manager".equals(e.key)) foundCat = true;
        }
        for (MobileSettingsIndex.Entry e : hitsMod) {
            if ("ms-module-manager".equals(e.key)) foundMod = true;
        }
        check(foundCat && foundMod, "MobileSettingsIndex finds ms-module-manager by 猫源 and 模块管理");

        String settingsSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileSettingsScreen.java")),
                        StandardCharsets.UTF_8);
        String pickerSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SourcePicker.java")),
                        StandardCharsets.UTF_8);
        check(
                settingsSrc.contains("ms-module-manager")
                        && pickerSrc.contains("source-mobile-module-manager"),
                "MobileSettingsScreen and SourcePicker expose 模块管理 entry points");
    }

    private static void verifyItem2MobileBilibiliReliability(Path srcDir) throws Exception {
        Cms.Site biliSite = new Cms.Site();
        biliSite.key = "bili_js";
        biliSite.name = "B站影视";
        biliSite.api = "https://example.com/bili.js";
        check(
                SourceController.isEphemeralDetailSite(biliSite),
                "Mobile Bilibili site bypasses stale detail_v1 disk cache");
        check(
                SourceController.hasEphemeralDetailUrls(
                        "{\"list\":[{\"vod_play_url\":\"P1$http://127.0.0.1:19876/proxy?do=bili&siteKey=11223344\"}]}"),
                "Mobile loopback /proxy detail URLs bypass detail_v1 disk cache");
        check(
                !MoviePlayer.isBinaryNetdiskLoopbackProxy(
                        "http://127.0.0.1:19876/proxy?do=bili&bvid=BV1xx"),
                "Mobile loopback /proxy?do=bili is eligible for sniffMime DASH <MPD> detection");
        check(
                MoviePlayer.isBinaryNetdiskLoopbackProxy(
                        "http://127.0.0.1:19876/proxy?do=baidu&fsid=1"),
                "Mobile binary netdisk /proxy?do=baidu stays excluded from sniffMime");

        Map<String, String> headers = new HashMap<>();
        MoviePlayer.applyDefaultOriginHeaders(
                "https://cn-gdgz-fx-01-01.bilivideo.com/upgcxcode/99/88/77.m4s?upsig=123", headers);
        check(
                "https://www.bilibili.com/".equals(headers.get("Referer"))
                        && headers.get("User-Agent") != null,
                "Mobile auto-injects Bilibili Referer and User-Agent on bilivideo CDN");
        check(
                !MediaDiskCache.isCacheableDirectUrl(
                        "https://cn-gdgz-fx-01-01.bilivideo.com/upgcxcode/99/88/77.m4s", ""),
                "Mobile excludes signed bilivideo URLs from MediaDiskCache");

        String inlineSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileInlinePlayer.java")),
                        StandardCharsets.UTF_8);
        String pbCtrlSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("PlaybackController.java")),
                        StandardCharsets.UTF_8);
        check(
                inlineSrc.contains("_freshDetailRetried")
                        && inlineSrc.contains("SourceController.invalidateCachedDetail")
                        && !pbCtrlSrc.contains(
                                "BiliPlayback.offer(a, site, line, ep, () -> resolvePlayer"),
                "Mobile removes pre-play BiliPlayback block and wires 1-shot fresh detail retry");
    }

    private static void verifyItem3MobileInlineGesturesAndSeekBar(Path srcDir) throws Exception {
        final float[] boostedSpeed = {0f};
        final float[] restoredSpeed = {0f};
        PlayerGestureStateMachine sm =
                new PlayerGestureStateMachine(
                        new PlayerGestureStateMachine.ListenerAdapter() {
                            @Override
                            public void onSpeedBoostStart(float speed, int detentIndex) {
                                boostedSpeed[0] = speed;
                            }

                            @Override
                            public void onSpeedBoostEnd(float restored, boolean cancelled) {
                                restoredSpeed[0] = restored;
                            }
                        });
        PlayerGestureStateMachine.Env env = new PlayerGestureStateMachine.Env();
        env.density = 2.0f;
        env.screenWidthPx = 800;
        env.screenHeightPx = 450;
        env.systemGestureInsetLeftPx = 16;
        env.systemGestureInsetRightPx = 16;
        env.systemInsetTopPx = 8;
        env.systemInsetBottomPx = 8;
        env.prepared = true;
        env.playing = true;
        env.durationMs = 120_000;
        env.userNormalSpeed = 1.0f;

        sm.onPointerDown(0, 1, 400f, 220f, 1000L, env);
        sm.onPointerMove(0, 1, 480f, 222f, 1040L, env);
        check(
                sm.getState() == PlayerGestureStateMachine.State.HORIZONTAL_SEEK,
                "Horizontal swipe in small-window player enters HORIZONTAL_SEEK");
        sm.onPointerUp(0, 480f, 222f, 1080L, env);

        sm.onPointerDown(0, 1, 700f, 220f, 2000L, env);
        sm.onPointerMove(0, 1, 702f, 130f, 2040L, env);
        check(
                sm.getState() == PlayerGestureStateMachine.State.VERTICAL_VOLUME,
                "Vertical right-side swipe in small-window player enters VERTICAL_VOLUME");
        sm.onPointerUp(0, 702f, 130f, 2080L, env);

        sm.onPointerDown(0, 1, 400f, 220f, 3000L, env);
        sm.onTick(3380L);
        check(
                sm.getState() == PlayerGestureStateMachine.State.LONG_PRESS_SPEED
                        && boostedSpeed[0] >= 1.9f,
                "350ms hold in small-window player enters LONG_PRESS_SPEED boost");
        sm.onPointerUp(0, 400f, 220f, 3500L, env);
        check(
                sm.getState() == PlayerGestureStateMachine.State.IDLE
                        && Math.abs(restoredSpeed[0] - 1.0f) < 0.01f,
                "Releasing long-press restores normal playback speed in small-window player");

        String inlineSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileInlinePlayer.java")),
                        StandardCharsets.UTF_8);
        check(
                inlineSrc.contains("class InlineGestureController")
                        && inlineSrc.contains("onSpeedBoostStart")
                        && inlineSrc.contains("TouchDelegate")
                        && inlineSrc.contains("requestDisallowInterceptTouchEvent(true)"),
                "MobileInlinePlayer wires InlineGestureController, long-press speed boost, and draggable SeekBar");
    }

    private static void verifyItem4MobileMpvEngineConsistency(Path srcDir) throws Exception {
        String playlist = HlsStreamProxy.register("https://vod.example.com/index.m3u8", null, true);
        check(
                playlist.contains("/hls.m3u8?")
                        && HlsStreamProxy.isHlsPlaylistPath("/hls.m3u8")
                        && HlsStreamProxy.isHlsSegmentPath("/seg.ts")
                        && "/seg.ts"
                                .equals(
                                        HlsStreamProxy.segmentRouteForUrl(
                                                "https://cdn.example.com/fake.png", false))
                        && "allowed_extensions=ALL"
                                .equals(MpvPlayer.resolveLavfDemuxerOptions(playlist))
                        && ""
                                .equals(
                                        MpvPlayer.resolveLavfDemuxerOptions(
                                                "file:///sdcard/local.mp4")),
                "Mobile HlsStreamProxy /hls.m3u8 + MpvPlayer allowed_extensions=ALL work together");

        String mpvSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MpvPlayer.java")),
                        StandardCharsets.UTF_8);
        String liveSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileLivePage.java")),
                        StandardCharsets.UTF_8);
        check(
                mpvSrc.contains("SURFACE_WAIT_FOR_LOAD_MS")
                        && liveSrc.contains("previewEngineMatchesPref"),
                "Mobile MpvPlayer defers loadfile until Surface attach and Live preview honors selected engine");
    }

    private static void verifyItem5MobileDolbyVisionIsoProfile7To81() throws Exception {
        byte[] p7Rbsp = buildProfile7MelRpuRbsp();
        byte[] p7AnnexB = DolbyVisionRpuConverter.wrapRbspAsAnnexBUnspec62(p7Rbsp);
        byte[] p81AnnexB =
                DolbyVisionRpuConverter.extractAndConvertRpuFromAnnexB(
                        p7AnnexB, 0, p7AnnexB.length);
        check(
                p81AnnexB != null && ((p81AnnexB[4] >> 1) & 0x3F) == 62,
                "Mobile DolbyVisionRpuConverter converts Profile 7 RPU to Profile 8.1 Annex-B NAL");

        byte[] m2ts = buildDualLayerM2ts(p7AnnexB);
        CapturingOut out = new CapturingOut();
        BdavM2tsExtractor extractor =
                new BdavM2tsExtractor(
                        androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED);
        extractor.init(out);
        ByteArrayDataSource ds = new ByteArrayDataSource(m2ts);
        ds.open(new DataSpec(Uri.parse("http://127.0.0.1/mobile_uhd.m2ts")));
        DefaultExtractorInput input = new DefaultExtractorInput(ds, 0, m2ts.length);
        PositionHolder pos = new PositionHolder();
        int loops = 0;
        while (loops++ < 256) {
            int res = extractor.read(input, pos);
            if (res == Extractor.RESULT_END_OF_INPUT) break;
            if (res == Extractor.RESULT_SEEK) {
                long seekPos = pos.position;
                ByteArrayDataSource seekDs = new ByteArrayDataSource(m2ts);
                seekDs.open(
                        new DataSpec(
                                Uri.parse("http://127.0.0.1/mobile_uhd.m2ts"),
                                seekPos,
                                m2ts.length - seekPos));
                input = new DefaultExtractorInput(seekDs, seekPos, m2ts.length);
            }
        }

        CapturingTrack bl = out.tracks.get(0x1011);
        check(
                bl != null
                        && bl.format != null
                        && MimeTypes.VIDEO_DOLBY_VISION.equals(bl.format.sampleMimeType)
                        && bl.format.codecs != null
                        && bl.format.codecs.startsWith("dvhe.08.")
                        && !bl.samples.isEmpty(),
                "Mobile BdavM2tsExtractor merges PID 0x1011 + 0x1015 into video/dolby-vision dvhe.08.*");
    }

    private static byte[] buildMinimalDexJar(String marker) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bos)) {
            zos.putNextEntry(new java.util.zip.ZipEntry("classes.dex"));
            zos.write(("dex\n035\0" + marker).getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static void verifyItem6MobileSubscriptionRefreshEffectiveness(Path srcDir)
            throws Exception {
        // 1. Live loopback HTTP verification for Cms.fetchFreshImport + CspEngine spider.jar
        // refresh
        final java.util.concurrent.atomic.AtomicReference<String> lastCacheControl =
                new java.util.concurrent.atomic.AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicReference<String> lastPragma =
                new java.util.concurrent.atomic.AtomicReference<>("");
        final java.util.concurrent.atomic.AtomicReference<byte[]> activeJarPayload =
                new java.util.concurrent.atomic.AtomicReference<>(buildMinimalDexJar("mob_jar_v1"));
        final java.util.concurrent.atomic.AtomicBoolean failJar503 =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        try (java.net.ServerSocket server =
                new java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            Thread acceptLoop =
                    new Thread(
                            () -> {
                                while (!server.isClosed()) {
                                    try (java.net.Socket sock = server.accept()) {
                                        sock.setSoTimeout(3000);
                                        java.io.BufferedReader reader =
                                                new java.io.BufferedReader(
                                                        new java.io.InputStreamReader(
                                                                sock.getInputStream(),
                                                                StandardCharsets.US_ASCII));
                                        String reqLine = reader.readLine();
                                        if (reqLine == null) continue;
                                        String cc = "";
                                        String pragma = "";
                                        String line;
                                        while ((line = reader.readLine()) != null
                                                && !line.isEmpty()) {
                                            int colon = line.indexOf(':');
                                            if (colon > 0) {
                                                String h = line.substring(0, colon).trim();
                                                String v = line.substring(colon + 1).trim();
                                                if ("Cache-Control".equalsIgnoreCase(h)) cc = v;
                                                else if ("Pragma".equalsIgnoreCase(h)) pragma = v;
                                            }
                                        }
                                        lastCacheControl.set(cc);
                                        lastPragma.set(pragma);
                                        java.io.OutputStream out = sock.getOutputStream();
                                        if (reqLine.contains("/spider.jar")) {
                                            if (failJar503.get()) {
                                                out.write(
                                                        "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                                                .getBytes(
                                                                        StandardCharsets.US_ASCII));
                                            } else {
                                                byte[] body = activeJarPayload.get();
                                                String hdr =
                                                        "HTTP/1.1 200 OK\r\nContent-Type: application/java-archive\r\nContent-Length: "
                                                                + body.length
                                                                + "\r\nConnection: close\r\n\r\n";
                                                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                                                out.write(body);
                                            }
                                        } else {
                                            byte[] body =
                                                    "{\"sites\":[{\"key\":\"m1\",\"name\":\"移动端鲜活源\",\"type\":1,\"api\":\"https://vod.example.com/api\"}]}"
                                                            .getBytes(StandardCharsets.UTF_8);
                                            String hdr =
                                                    "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "
                                                            + body.length
                                                            + "\r\nConnection: close\r\n\r\n";
                                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                                            out.write(body);
                                        }
                                        out.flush();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            },
                            "mobile-refresh-test-http");
            acceptLoop.setDaemon(true);
            acceptLoop.start();

            String freshBody = Cms.fetchFreshImport("http://127.0.0.1:" + port + "/sub.json");
            check(
                    freshBody.contains("移动端鲜活源")
                            && lastCacheControl.get().toLowerCase().contains("no-cache")
                            && "no-cache".equalsIgnoreCase(lastPragma.get()),
                    "Mobile Cms.fetchFreshImport sends Cache-Control: no-cache and Pragma: no-cache");

            Path tmpRoot = Files.createTempDirectory("mobile-sub-refresh-test");
            java.io.File filesDir = tmpRoot.resolve("files").toFile();
            filesDir.mkdirs();
            String jarUrl = "http://127.0.0.1:" + port + "/spider.jar";
            java.io.File jarV1 = CspEngine.obtainFromFilesDir(null, filesDir, null, false, jarUrl);
            String shaV1 = CspEngine.digest(jarV1, "SHA-256");

            activeJarPayload.set(buildMinimalDexJar("mob_jar_v2_updated"));
            int invalidated = CspEngine.invalidateHttpJarSelectorsForRefresh(filesDir);
            java.io.File jarV2 = CspEngine.obtainFromFilesDir(null, filesDir, null, false, jarUrl);
            String shaV2 = CspEngine.digest(jarV2, "SHA-256");
            check(
                    invalidated == 1
                            && !shaV1.equals(shaV2)
                            && lastCacheControl.get().toLowerCase().contains("no-cache"),
                    "Mobile CspEngine.invalidateHttpJarSelectorsForRefresh re-downloads updated spider.jar");

            CspEngine.invalidateHttpJarSelectorsForRefresh(filesDir);
            failJar503.set(true);
            java.io.File fallbackJar =
                    CspEngine.obtainFromFilesDir(null, filesDir, null, false, jarUrl);
            check(
                    shaV2.equals(CspEngine.digest(fallbackJar, "SHA-256")),
                    "Mobile CspEngine restores last-good cached JAR if spider host returns 503");

            // 2. Volatile cache purge verification
            java.io.File cacheDir = tmpRoot.resolve("cache").toFile();
            for (String sub :
                    new String[] {"home_snap_v1", "detail_v1", "js-modules", "python-spiders"}) {
                java.io.File d = new java.io.File(cacheDir, sub);
                d.mkdirs();
                Files.write(
                        new java.io.File(d, "cached.dat").toPath(),
                        "stale".getBytes(StandardCharsets.UTF_8));
            }
            SourceController.purgeVolatileRefreshCaches(cacheDir);
            check(
                    !new java.io.File(cacheDir, "home_snap_v1").exists()
                            && !new java.io.File(cacheDir, "detail_v1").exists()
                            && !new java.io.File(cacheDir, "js-modules").exists()
                            && !new java.io.File(cacheDir, "python-spiders").exists(),
                    "Mobile purgeVolatileRefreshCaches clears home snapshots, details, JS, and Python caches");

            // 3A. Multi-warehouse (多仓) active child depot preservation + new depot sync
            java.io.File libDir = tmpRoot.resolve("mob-lib").toFile();
            libDir.mkdirs();
            ConfigLibrary lib = new ConfigLibrary(libDir);
            final String rootUrl = "https://duocang.example.com/root.json";
            final String c1Url = "https://duocang.example.com/child1.json";
            final String c2Url = "https://duocang.example.com/child2.json";
            final String c3Url = "https://duocang.example.com/child3.json";

            final Map<String, String> remote = new HashMap<>();
            remote.put(
                    rootUrl,
                    "{\"urls\":[{\"name\":\"一仓\",\"url\":\""
                            + c1Url
                            + "\"},{\"name\":\"二仓\",\"url\":\""
                            + c2Url
                            + "\"}]}");
            remote.put(
                    c1Url,
                    "{\"spider\":\"./c1.jar\",\"sites\":[{\"key\":\"c1_a\",\"name\":\"一仓线路\",\"type\":1,\"api\":\"https://c1.example.com/api\"}]}");
            remote.put(
                    c2Url,
                    "{\"spider\":\"./c2_v1.jar\",\"sites\":[{\"key\":\"c2_a\",\"name\":\"二仓旧线路\",\"type\":1,\"api\":\"https://c2.example.com/api\"}]}");

            Cms.Config initialRoot =
                    Cms.parseConfigWithFetcher(remote.get(rootUrl), rootUrl, remote::get);
            Cms.Config selectedC2 =
                    Cms.parseConfigWithFetcher(remote.get(c2Url), c2Url, remote::get);
            Cms.Config switchedActive =
                    SourcePicker.retainDepotsAfterMerge(selectedC2, c2Url, initialRoot);
            lib.remember(switchedActive.raw, rootUrl, "主力多仓", "c2_a", 1000L);

            // Upstream adds child3 to root.json AND updates child2.json
            remote.put(
                    rootUrl,
                    "{\"urls\":[{\"name\":\"一仓\",\"url\":\""
                            + c1Url
                            + "\"},{\"name\":\"二仓\",\"url\":\""
                            + c2Url
                            + "\"},{\"name\":\"三仓新增\",\"url\":\""
                            + c3Url
                            + "\"}]}");
            remote.put(
                    c2Url,
                    "{\"spider\":\"./c2_v2.jar\",\"sites\":[{\"key\":\"c2_a\",\"name\":\"二仓新线路\",\"type\":1,\"api\":\"https://c2.example.com/api_v2\"},{\"key\":\"c2_b\",\"name\":\"二仓新线路2\",\"type\":1,\"api\":\"https://c2.example.com/api_b\"}]}");
            remote.put(
                    c3Url,
                    "{\"sites\":[{\"key\":\"c3_a\",\"name\":\"三仓线路\",\"type\":1,\"api\":\"https://c3.example.com/api\"}]}");

            SubscriptionManager.RefreshSummary sumA =
                    SubscriptionManager.refreshDueSubscriptions(
                            lib, rootUrl, switchedActive.raw, 5000L, true, remote::get);
            Cms.Config refreshedA =
                    Cms.parseConfig(sumA.updatedActiveRaw, sumA.updatedActiveOrigin);
            check(
                    sumA.activeChanged
                            && sumA.updatedCount == 1
                            && refreshedA.sites.size() == 2
                            && "二仓新线路".equals(refreshedA.sites.get(0).name)
                            && refreshedA.spider.endsWith("/c2_v2.jar")
                            && refreshedA.depots != null
                            && refreshedA.depots.length() == 3,
                    "Mobile multi-warehouse refresh keeps chosen child2, applies child2 updates, and syncs newly added child3 depot");

            // 3B. Merged sub-warehouse config (merged://) picks up new parent depot even when
            // existing merged member child1+child2 did not change
            java.io.File libDirB = tmpRoot.resolve("mob-lib-merged").toFile();
            libDirB.mkdirs();
            ConfigLibrary libB = new ConfigLibrary(libDirB);
            SubscriptionManager.MergedResult merged12 =
                    SubscriptionManager.mergeSources(
                            Arrays.asList(
                                    new SubscriptionManager.SourceBundle(
                                            "一仓", c1Url, remote.get(c1Url), 1000L),
                                    new SubscriptionManager.SourceBundle(
                                            "二仓", c2Url, remote.get(c2Url), 1000L)));
            // Start with only 2 depots in _marco_depots while remote rootUrl now has 3 depots
            Cms.Config mergedWithOld2Depots =
                    SourcePicker.retainDepotsAfterMerge(
                            merged12.config, merged12.origin, initialRoot);
            libB.remember(remote.get(c1Url), c1Url, "一仓", "", 1000L);
            libB.remember(remote.get(c2Url), c2Url, "二仓", "", 1000L);
            SubscriptionManager.RefreshSummary sumB =
                    SubscriptionManager.refreshDueSubscriptions(
                            libB,
                            merged12.origin,
                            mergedWithOld2Depots.raw,
                            6000L,
                            true,
                            remote::get);
            Cms.Config refreshedB =
                    Cms.parseConfig(sumB.updatedActiveRaw, sumB.updatedActiveOrigin);
            check(
                    sumB.activeChanged
                            && refreshedB.depots != null
                            && refreshedB.depots.length() == 3,
                    "Mobile merged sub-warehouse refresh syncs newly added parent warehouse depots");
        }

        // 4. MobileRootShell & SourceController structural wiring checks
        String scSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SourceController.java")),
                        StandardCharsets.UTF_8);
        String shellSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MobileRootShell.java")),
                        StandardCharsets.UTF_8);
        String pickerSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("SourcePicker.java")),
                        StandardCharsets.UTF_8);
        check(
                !scSrc.contains("a.engineEpoch == snapshotEpoch")
                        && scSrc.contains("MobileRootShell.refreshAfterSubscriptionUpdate(a)")
                        && scSrc.contains("purgeVolatileRefreshCaches(a)")
                        && scSrc.contains("invalidateHttpJarSelectorsForRefresh(a)")
                        && shellSrc.contains("static void refreshAfterSubscriptionUpdate")
                        && pickerSrc.contains("↻ 刷新订阅"),
                "Mobile SourceController avoids engineEpoch false-drop, invalidates MobileRootShell warmShell, and exposes quick refresh in depot sheet");
    }

    private static byte[] buildProfile7MelRpuRbsp() {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(8, 25);
        bw.writeBits(6, 2);
        bw.writeBits(11, 0);
        bw.writeBits(4, 1);
        bw.writeBits(4, 6);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeBits(2, 0);
        bw.writeUe(23);
        bw.writeBits(2, 1);
        bw.writeBit(false);
        bw.writeUe(2);
        bw.writeUe(2);
        bw.writeUe(4);
        bw.writeBit(false);
        bw.writeBits(3, 0);
        bw.writeBit(true);
        bw.writeBit(true);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(0);
        for (int cmp = 0; cmp < 3; cmp++) {
            bw.writeUe(0);
            bw.writeBits(10, 0);
            bw.writeBits(10, 1023);
        }
        bw.writeUe(0);
        bw.writeUe(0);
        for (int cmp = 0; cmp < 3; cmp++) {
            bw.writeUe(0);
            bw.writeUe(0);
            bw.writeBit(false);
            bw.writeSe(0L);
            bw.writeBitsLong(23, 0L);
            bw.writeSe(1L);
            bw.writeBitsLong(23, 0L);
        }
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(0);
        for (int i = 0; i < 9; i++) bw.writeBits(16, i % 4 == 0 ? 8192 : 0);
        for (int i = 0; i < 3; i++) bw.writeBitsLong(32, 0L);
        for (int i = 0; i < 9; i++) bw.writeBits(16, i % 4 == 0 ? 4096 : 0);
        bw.writeBits(16, 0);
        bw.writeBits(16, 0);
        bw.writeBits(16, 0);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(5, 1);
        bw.writeBits(2, 0);
        bw.writeBits(2, 0);
        bw.writeBits(2, 1);
        bw.writeBits(12, 50);
        bw.writeBits(12, 3079);
        bw.writeBits(10, 0);
        bw.writeUe(0);
        bw.alignToByte();

        byte[] body = bw.toByteArray();
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(body, 1, body.length - 1);
        byte[] full = new byte[body.length + 5];
        System.arraycopy(body, 0, full, 0, body.length);
        full[body.length] = (byte) ((crc >>> 24) & 0xFF);
        full[body.length + 1] = (byte) ((crc >>> 16) & 0xFF);
        full[body.length + 2] = (byte) ((crc >>> 8) & 0xFF);
        full[body.length + 3] = (byte) (crc & 0xFF);
        full[body.length + 4] = (byte) 0x80;
        return full;
    }

    private static byte[] buildDualLayerM2ts(byte[] elRpuAnnexB) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(makePsiPacket(0x0000, 0, buildPat(0x0100)), 0, 192);
        out.write(makePsiPacket(0x0100, 0, buildPmt()), 0, 192);

        byte[] bl1 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        buildMinimalHevcVps(),
                        buildMinimalHevcSps(),
                        new byte[] {0, 0, 0, 1, 0x44, 0x01, (byte) 0xC1, 0x73, (byte) 0xD1, 0x24},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x26,
                            0x01,
                            (byte) 0xAF,
                            0x08,
                            0x44,
                            0x22,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            (byte) 0x80
                        });
        byte[] el1 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);
        Map<Integer, Integer> ccByPid = new HashMap<>();
        writePes(out, 0x1015, 90000L, el1, ccByPid);
        writePes(out, 0x1011, 90000L, bl1, ccByPid);

        byte[] bl2 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x02,
                            0x01,
                            (byte) 0xD0,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            0x55,
                            0x66,
                            0x77,
                            (byte) 0x80
                        });
        byte[] el2 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);
        writePes(out, 0x1015, 93750L, el2, ccByPid);
        writePes(out, 0x1011, 93750L, bl2, ccByPid);

        byte[] bl3 =
                concat(
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80},
                        new byte[] {
                            0,
                            0,
                            0,
                            1,
                            0x02,
                            0x01,
                            (byte) 0xD0,
                            0x11,
                            0x22,
                            0x33,
                            0x44,
                            0x55,
                            0x66,
                            0x77,
                            (byte) 0x80
                        },
                        new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80});
        byte[] el3 = concat(new byte[] {0, 0, 0, 1, 0x46, 0x01, (byte) 0x80}, elRpuAnnexB);
        writePes(out, 0x1015, 97500L, el3, ccByPid);
        writePes(out, 0x1011, 97500L, bl3, ccByPid);
        for (int i = 0; i < 8; i++) {
            out.write(makePsiPacket(0x1FFF, i & 0x0F, new byte[0]), 0, 192);
        }
        return out.toByteArray();
    }

    private static byte[] makePsiPacket(int pid, int cc, byte[] sectionWithPointer) {
        byte[] payload = new byte[184];
        Arrays.fill(payload, (byte) 0xFF);
        System.arraycopy(
                sectionWithPointer, 0, payload, 0, Math.min(184, sectionWithPointer.length));
        return makePacket(pid, sectionWithPointer.length > 0, cc, payload);
    }

    private static byte[] buildMinimalHevcVps() {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(4, 0);
        bw.writeBits(2, 3);
        bw.writeBits(6, 0);
        bw.writeBits(3, 0);
        bw.writeBit(true);
        bw.writeBits(16, 0xFFFF);
        bw.writeBits(2, 0);
        bw.writeBit(true);
        bw.writeBits(5, 2);
        bw.writeBitsLong(32, 0x20000000L);
        bw.writeBits(16, 0xB000);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(8, 153);
        bw.writeBit(false);
        bw.writeUe(1);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeBits(6, 0);
        bw.writeUe(0);
        bw.writeBit(false);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.alignToByte();
        return wrapHevcNal(32, bw.toByteArray());
    }

    private static byte[] buildMinimalHevcSps() {
        SimpleBitWriter bw = new SimpleBitWriter();
        bw.writeBits(4, 0);
        bw.writeBits(3, 0);
        bw.writeBit(true);
        bw.writeBits(2, 0);
        bw.writeBit(true);
        bw.writeBits(5, 2);
        bw.writeBitsLong(32, 0x20000000L);
        bw.writeBits(16, 0xB000);
        bw.writeBitsLong(32, 0L);
        bw.writeBits(8, 153);
        bw.writeUe(0);
        bw.writeUe(1);
        bw.writeUe(3840);
        bw.writeUe(2160);
        bw.writeBit(false);
        bw.writeUe(2);
        bw.writeUe(2);
        bw.writeUe(4);
        bw.writeBit(false);
        bw.writeUe(1);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(0);
        bw.writeUe(3);
        bw.writeUe(0);
        bw.writeUe(3);
        bw.writeUe(2);
        bw.writeUe(2);
        bw.writeBit(false);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeUe(0);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.writeBit(true);
        bw.writeBit(false);
        bw.writeBit(false);
        bw.writeBit(true);
        bw.alignToByte();
        return wrapHevcNal(33, bw.toByteArray());
    }

    private static byte[] wrapHevcNal(int nalType, byte[] rbsp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(rbsp.length + 12);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write((nalType << 1) & 0x7E);
        out.write(0x01);
        int zeroRun = 0;
        for (int i = 0; i < rbsp.length; i++) {
            int b = rbsp[i] & 0xFF;
            if (zeroRun >= 2 && b <= 0x03) {
                out.write(0x03);
                zeroRun = 0;
            }
            out.write(b);
            zeroRun = (b == 0) ? (zeroRun + 1) : 0;
        }
        return out.toByteArray();
    }

    private static byte[] buildPat(int pmtPid) {
        ByteArrayOutputStream sec = new ByteArrayOutputStream();
        sec.write(0x00);
        sec.write(0x00);
        int sectionLen = 13;
        sec.write(0xB0 | ((sectionLen >> 8) & 0x0F));
        sec.write(sectionLen & 0xFF);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xC1);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xE0 | ((pmtPid >> 8) & 0x1F));
        sec.write(pmtPid & 0xFF);
        byte[] pre = sec.toByteArray();
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(pre, 1, pre.length - 1);
        sec.write((crc >>> 24) & 0xFF);
        sec.write((crc >>> 16) & 0xFF);
        sec.write((crc >>> 8) & 0xFF);
        sec.write(crc & 0xFF);
        return sec.toByteArray();
    }

    private static byte[] buildPmt() {
        byte[] progDesc = new byte[] {0x05, 0x04, 'H', 'D', 'M', 'V'};
        byte[] elDesc = new byte[] {0x05, 0x04, 'D', 'O', 'V', 'I'};
        int sectionLen = 9 + progDesc.length + 5 + (5 + elDesc.length) + 4;
        ByteArrayOutputStream sec = new ByteArrayOutputStream();
        sec.write(0x00);
        sec.write(0x02);
        sec.write(0xB0 | ((sectionLen >> 8) & 0x0F));
        sec.write(sectionLen & 0xFF);
        sec.write(0x00);
        sec.write(0x01);
        sec.write(0xC1);
        sec.write(0x00);
        sec.write(0x00);
        sec.write(0xE0 | ((0x1011 >> 8) & 0x1F));
        sec.write(0x1011 & 0xFF);
        sec.write(0xF0);
        sec.write(progDesc.length);
        sec.write(progDesc, 0, progDesc.length);
        sec.write(0x24);
        sec.write(0xE0 | ((0x1011 >> 8) & 0x1F));
        sec.write(0x1011 & 0xFF);
        sec.write(0xF0);
        sec.write(0x00);
        sec.write(0x24);
        sec.write(0xE0 | ((0x1015 >> 8) & 0x1F));
        sec.write(0x1015 & 0xFF);
        sec.write(0xF0);
        sec.write(elDesc.length);
        sec.write(elDesc, 0, elDesc.length);
        byte[] pre = sec.toByteArray();
        int crc = DolbyVisionRpuConverter.computeCrc32Mpeg2(pre, 1, pre.length - 1);
        sec.write((crc >>> 24) & 0xFF);
        sec.write((crc >>> 16) & 0xFF);
        sec.write((crc >>> 8) & 0xFF);
        sec.write(crc & 0xFF);
        return sec.toByteArray();
    }

    private static void writePes(
            ByteArrayOutputStream out,
            int pid,
            long pts,
            byte[] payload,
            Map<Integer, Integer> ccByPid) {
        byte[] hdr = new byte[14];
        hdr[2] = 0x01;
        hdr[3] = (byte) 0xE0;
        hdr[6] = (byte) 0x80;
        hdr[7] = (byte) 0x80;
        hdr[8] = 0x05;
        hdr[9] = (byte) (0x21 | (((pts >>> 30) & 0x07) << 1));
        hdr[10] = (byte) ((pts >>> 22) & 0xFF);
        hdr[11] = (byte) (0x01 | (((pts >>> 15) & 0x7F) << 1));
        hdr[12] = (byte) ((pts >>> 7) & 0xFF);
        hdr[13] = (byte) (0x01 | ((pts & 0x7F) << 1));
        byte[] pes = concat(hdr, payload);
        int off = 0;
        Integer cur = ccByPid.get(pid);
        int cc = cur == null ? 0 : cur;
        while (off < pes.length) {
            int n = Math.min(184, pes.length - off);
            byte[] slice = new byte[n];
            System.arraycopy(pes, off, slice, 0, n);
            out.write(makePacket(pid, off == 0, cc, slice), 0, 192);
            off += n;
            cc = (cc + 1) & 0x0F;
        }
        ccByPid.put(pid, cc);
    }

    private static byte[] makePacket(int pid, boolean pusi, int cc, byte[] payload) {
        byte[] pkt = new byte[192];
        pkt[4] = 0x47;
        pkt[5] = (byte) ((pusi ? 0x40 : 0x00) | ((pid >> 8) & 0x1F));
        pkt[6] = (byte) (pid & 0xFF);
        if (payload.length == 184) {
            pkt[7] = (byte) (0x10 | (cc & 0x0F));
            System.arraycopy(payload, 0, pkt, 8, 184);
        } else {
            int stuff = 184 - payload.length;
            pkt[7] = (byte) (0x30 | (cc & 0x0F));
            pkt[8] = (byte) (stuff - 1);
            if (stuff >= 2) {
                pkt[9] = 0x00;
                for (int i = 10; i < 8 + stuff; i++) pkt[i] = (byte) 0xFF;
            }
            System.arraycopy(payload, 0, pkt, 8 + stuff, payload.length);
        }
        return pkt;
    }

    private static byte[] concat(byte[]... arrays) {
        int len = 0;
        for (byte[] a : arrays) len += a.length;
        byte[] res = new byte[len];
        int p = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, res, p, a.length);
            p += a.length;
        }
        return res;
    }

    private static final class SimpleBitWriter {
        private byte[] buf = new byte[128];
        private int bitPos;

        private void ensure(int extra) {
            int need = (bitPos + extra + 7) >>> 3;
            if (need > buf.length) buf = Arrays.copyOf(buf, Math.max(need, buf.length * 2));
        }

        void writeBit(boolean b) {
            ensure(1);
            if (b) buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            bitPos++;
        }

        void writeBits(int n, int value) {
            ensure(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1) != 0) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeBitsLong(int n, long value) {
            ensure(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1L) != 0L) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeUe(long val) {
            long code = val + 1L;
            int bits = 63 - Long.numberOfLeadingZeros(code);
            for (int i = 0; i < bits; i++) writeBit(false);
            writeBit(true);
            if (bits > 0) writeBitsLong(bits, code - (1L << bits));
        }

        void writeSe(long val) {
            long codeNum = val <= 0L ? (-2L * val) : (2L * val - 1L);
            writeUe(codeNum);
        }

        void alignToByte() {
            int rem = bitPos & 7;
            if (rem != 0) {
                ensure(8 - rem);
                bitPos += (8 - rem);
            }
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, (bitPos + 7) >>> 3);
        }
    }

    private static final class CapturingOut implements ExtractorOutput {
        final Map<Integer, CapturingTrack> tracks = new HashMap<>();

        @Override
        public TrackOutput track(int id, int type) {
            CapturingTrack t = tracks.get(id);
            if (t == null) {
                t = new CapturingTrack();
                tracks.put(id, t);
            }
            return t;
        }

        @Override
        public void endTracks() {}

        @Override
        public void seekMap(SeekMap seekMap) {}
    }

    private static final class CapturingTrack implements TrackOutput {
        Format format;
        final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        final List<byte[]> samples = new ArrayList<>();

        @Override
        public void format(Format format) {
            this.format = format;
        }

        @Override
        public int sampleData(
                androidx.media3.common.DataReader input,
                int length,
                boolean allowEndOfInput,
                int sampleDataPart)
                throws java.io.IOException {
            byte[] buf = new byte[length];
            int n = input.read(buf, 0, length);
            if (n < 0) return androidx.media3.common.C.RESULT_END_OF_INPUT;
            pending.write(buf, 0, n);
            return n;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            byte[] buf = new byte[length];
            data.readBytes(buf, 0, length);
            pending.write(buf, 0, length);
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            byte[] all = pending.toByteArray();
            pending.reset();
            if (all.length >= size) {
                byte[] sample = new byte[size];
                System.arraycopy(all, 0, sample, 0, size);
                samples.add(sample);
                if (all.length > size) pending.write(all, size, all.length - size);
            }
        }
    }
}
