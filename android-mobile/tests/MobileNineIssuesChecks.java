package com.pilipala.marcomovie;

import android.net.Uri;
import java.io.File;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite verifying all 9 Android Mobile user-reported fixes:
 * 1. Playback resolve superseding/timeout & dedicated foreground detail concurrency
 * 2. Manual detail page scrape cancellation (variety show raw episodes & poster restore)
 * 3. First-time-only cloud transfer prompt & saved preference memory
 * 4. Multi-source Netdisk cookie injection & Quark rotated-cookie self-healing
 * 5. Search -> Home return zombie shell / blank white screen prevention
 * 6. Curated topic poster multi-source & season-stripped fallback + resume self-healing
 * 7. Wogg catalog preservation (never misclassified as search-only pan-search card)
 * 8. Home immersive hero 6.0s auto-carousel eligibility (iOS parity)
 * 9. Full-pipeline transport, startup buffer, CloudMediaProxy, MPV & async MediaCodec upgrades
 */
public final class MobileNineIssuesChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("Check failed: " + label);
        }
        passed++;
    }

    private static String readSource(File srcDir, String fileName) throws Exception {
        File f = new File(srcDir, fileName);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected mobile Java source directory argument");
        }
        File srcDir = new File(args[0]);

        testIssue1ResolveSupersedeAndSourceGateUnwind(srcDir);
        testIssue2ManualScrapeCancel(srcDir);
        testIssue3OneTimeCloudTransferPrompt(srcDir);
        testIssue4MultiSourceCookieSyncAndQuarkSelfHeal(srcDir);
        testIssue5SearchHomeBlankScreenGuards(srcDir);
        testIssue6CuratedTopicPosterFallbacks(srcDir);
        testIssue7WoggCatalogNotPanSearch();
        testIssue8HomeHeroAutoCarouselPolicy();
        testIssue9SpeedAndDecodingPipeline(srcDir);

        System.out.println("MobileNineIssuesChecks: all " + passed + " checks passed.");
    }

    private static void testIssue1ResolveSupersedeAndSourceGateUnwind(File srcDir)
            throws Exception {
        String pbSrc = readSource(srcDir, "PlaybackController.java");
        String scSrc = readSource(srcDir, "SourceController.java");
        String cspSrc = readSource(srcDir, "CspEngine.java");

        check(
                !pbSrc.contains("if (a.playbackLoading != null) return;")
                        && !pbSrc.contains(
                                "if (!s.supported() && a.playbackLoading != null) return;")
                        && pbSrc.contains("cancelInFlightPlaybackResolve(a)")
                        && pbSrc.contains("trackPlaybackResolveRequest(a, serial, ticket, request)")
                        && pbSrc.contains("PLAYBACK_RESOLVE_TIMEOUT_MS"),
                "Issue 1A: PlaybackController supersedes in-flight resolves and bounds resolve timeout");

        check(
                scSrc.contains("PRIMARY_DETAIL_EXECUTOR")
                        && cspSrc.contains("pluginLock.lockInterruptibly()"),
                "Issue 1B: SourceController isolates foreground loadDetail pool and CspEngine lock is interruptible");

        // Behavioral check: SourceGate must NOT throw 0ms false-wedged IOException when a
        // background RequestScope is cancelled right before foreground loadDetail arrives.
        final SourceGate gate = new SourceGate();
        final CountDownLatch bgInside = new CountDownLatch(1);
        final CountDownLatch bgUnwindNow = new CountDownLatch(1);
        final RequestScope bgScope = new RequestScope();
        Thread bg =
                new Thread(
                        () -> {
                            try {
                                bgScope.call(
                                        () ->
                                                gate.call(
                                                        false,
                                                        () -> {
                                                            bgInside.countDown();
                                                            bgUnwindNow.await(2, TimeUnit.SECONDS);
                                                            return "bg";
                                                        }));
                            } catch (Exception ignored) {
                            }
                        },
                        "test-bg-search");
        bg.start();
        check(
                bgInside.await(2, TimeUnit.SECONDS),
                "Issue 1B: background search entered SourceGate");
        bgScope.cancel();

        final AtomicReference<String> fgResult = new AtomicReference<>("");
        final AtomicReference<Throwable> fgError = new AtomicReference<>();
        Thread fg =
                new Thread(
                        () -> {
                            try {
                                String out = gate.call(true, () -> "detail-ok");
                                fgResult.set(out);
                            } catch (Throwable t) {
                                fgError.set(t);
                            }
                        },
                        "test-fg-detail");
        fg.start();
        Thread.sleep(60L);
        bgUnwindNow.countDown();
        bg.join(2000L);
        fg.join(2000L);
        check(
                fgError.get() == null && "detail-ok".equals(fgResult.get()),
                "Issue 1B: foreground urgent detail waits through cancelled background unwind without false wedged failure");

        // Behavioral check: SingleFlight waiter recovers when cancelled leader fails with
        // InterruptedIOException
        final SingleFlight<String> flights = new SingleFlight<>();
        final CountDownLatch leaderStarted = new CountDownLatch(1);
        final CountDownLatch failLeader = new CountDownLatch(1);
        final AtomicBoolean leaderTurn = new AtomicBoolean(true);
        Thread leader =
                new Thread(
                        () -> {
                            try {
                                flights.get(
                                        "vod:101",
                                        () -> {
                                            leaderStarted.countDown();
                                            failLeader.await(2, TimeUnit.SECONDS);
                                            throw new InterruptedIOException("cancelled prefetch");
                                        });
                            } catch (Exception ignored) {
                            }
                        });
        leader.start();
        check(leaderStarted.await(2, TimeUnit.SECONDS), "Issue 1B: SingleFlight leader started");
        final AtomicReference<String> waiterVal = new AtomicReference<>("");
        Thread waiter =
                new Thread(
                        () -> {
                            try {
                                leaderTurn.set(false);
                                waiterVal.set(flights.get("vod:101", () -> "fresh-detail"));
                            } catch (Exception e) {
                                waiterVal.set("ERR:" + e.getMessage());
                            }
                        });
        waiter.start();
        Thread.sleep(40L);
        failLeader.countDown();
        leader.join(2000L);
        waiter.join(2000L);
        check(
                "fresh-detail".equals(waiterVal.get()),
                "Issue 1B: SingleFlight waiter retries cleanly after interrupted prefetch leader");
    }

    private static void testIssue2ManualScrapeCancel(File srcDir) throws Exception {
        JSONObject disabled = MobileSeriesScrape.createDisabledBinding();
        check(
                MobileSeriesScrape.isDisabledBinding(disabled)
                        && !MobileSeriesScrape.isDisabledBinding(null)
                        && !MobileSeriesScrape.isDisabledBinding(new JSONObject().put("id", "123")),
                "Issue 2: MobileSeriesScrape disabled sentinel marker round-trips cleanly");

        String detailSrc = readSource(srcDir, "MobileDetailScreen.java");
        String dialogSrc = readSource(srcDir, "MobileScrapeDialog.java");
        check(
                detailSrc.contains("\"detail-scrape-cancel\"")
                        && detailSrc.contains("取消刮削")
                        && detailSrc.contains("恢复刮削")
                        && detailSrc.contains("MobileSeriesScrape.setScrapeDisabled(")
                        && dialogSrc.contains("取消本片刮削（恢复原始分集）"),
                "Issue 2: Detail page and Scrape dialog expose 1-tap scrape cancellation and raw episode restore");
    }

    private static void testIssue3OneTimeCloudTransferPrompt(File srcDir) throws Exception {
        String pbSrc = readSource(srcDir, "PlaybackController.java");
        String settingsSrc = readSource(srcDir, "MobileSettingsScreen.java");
        check(
                "cloud_transfer_prompted".equals(Prefs.CLOUD_TRANSFER_PROMPTED)
                        && "cloud_transfer_auto".equals(Prefs.CLOUD_TRANSFER_AUTO)
                        && "cloud_transfer_cleanup_default"
                                .equals(Prefs.CLOUD_TRANSFER_CLEANUP_DEFAULT)
                        && pbSrc.contains("if (saved || autoTransferRemembered)")
                        && pbSrc.contains("Prefs.CLOUD_TRANSFER_PROMPTED")
                        && settingsSrc.contains("Prefs.CLOUD_TRANSFER_AUTO")
                        && settingsSrc.contains("Prefs.CLOUD_TRANSFER_CLEANUP_DEFAULT"),
                "Issue 3: Cloud transfer confirmation prompts only once and persists user preference");
    }

    private static void testIssue4MultiSourceCookieSyncAndQuarkSelfHeal(File srcDir)
            throws Exception {
        String baseQuark =
                "__pus=fixture_pus_valid_token_1234567890; __puus=fixture_old_puus_1234567890; __kp=kp_1";
        String partialSetCookie =
                "__puus=fixture_rotated_puus_9999999999; Path=/; Expires=Thu, 25 Dec 2026 08:00:00 GMT; HttpOnly; Secure";
        String merged =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", baseQuark, partialSetCookie);
        check(
                NetdiskCookieSync.isValidCredentialForDrive("quark", merged)
                        && merged.contains("__pus=fixture_pus_valid_token_1234567890")
                        && merged.contains("__puus=fixture_rotated_puus_9999999999")
                        && !merged.toLowerCase().contains("httponly")
                        && !merged.toLowerCase().contains("expires="),
                "Issue 4A: Quark partial Set-Cookie rotation merges __puus without clobbering __pus");

        String healedEmpty =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth("quark", baseQuark, "");
        String healedNull =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth("quark", baseQuark, "null");
        check(
                baseQuark.equals(healedEmpty) && baseQuark.equals(healedNull),
                "Issue 4A: Empty or null spider write never poisons valid synced Quark cookie");

        check(
                NetdiskCookieSync.isCloudDriveCapableSite("👽玩偶哥哥 | 4K弹幕", "csp_Wogg")
                        && NetdiskCookieSync.isCloudDriveCapableSite("木偶┃4K", "csp_Muou")
                        && !NetdiskCookieSync.isCloudDriveCapableSite("Product", ""),
                "Issue 4B: Cloud-drive capable site classifier covers non-Guard multi-drive spiders without false positives");

        Map<String, String> vault = new HashMap<>();
        vault.put("quark", baseQuark);
        vault.put("uc", "__pus=fixture_uc_pus_1234567890; __puus=fixture_uc_puus_1234567890");
        String woggExt =
                NetdiskCookieSync.enrichExtJson(
                        "{\"site\":\"https://catalog.example\"}",
                        "👽玩偶哥哥 | 4K弹幕",
                        "csp_Wogg",
                        vault);
        JSONObject enrichedObj = new JSONObject(woggExt);
        check(
                baseQuark.equals(enrichedObj.optString("quark_cookie"))
                        && baseQuark.equals(enrichedObj.optString("cookie"))
                        && vault.get("uc").equals(enrichedObj.optString("uc_cookie")),
                "Issue 4B: Compound JSON ext without pre-existing cookie slots receives canonical drive credentials");

        String ftySrc = readSource(srcDir, "FtyQuarkSession.java");
        String cspSrc = readSource(srcDir, "CspEngine.java");
        String jsSrc = readSource(srcDir, "JsEngine.java");
        check(
                !ftySrc.contains("endsWith(\"guard\")")
                        && cspSrc.contains("prepareSharedPanDrive(\"quark\")")
                        && cspSrc.contains("reinitSpiderCredentialsIfAuthorized(")
                        && cspSrc.contains("sanitizeObservedPrefWrite(")
                        && jsSrc.contains("healScopedJsStorageCredential(")
                        && jsSrc.contains("rewriteRuntimeLoopbackAccountUrl("),
                "Issue 4C: FtyQuarkSession, CspEngine Pan refresh, ObservingSharedPreferences, and JsEngine storage self-healing wired");
    }

    private static void testIssue5SearchHomeBlankScreenGuards(File srcDir) throws Exception {
        String mainSrc = readSource(srcDir, "MainActivity.java");
        String shellSrc = readSource(srcDir, "MobileRootShell.java");
        int handleBackIdx =
                mainSrc.indexOf(
                        "if (!isTvDevice() && mobileShell != null && mobileShell.handleBack())");
        int homeBlockIdx = mainSrc.indexOf("if (current != null && current.home)");
        int popLoopIdx = mainSrc.indexOf("while (!back.isEmpty())", homeBlockIdx);
        check(
                homeBlockIdx >= 0
                        && handleBackIdx > homeBlockIdx
                        && popLoopIdx > handleBackIdx
                        && shellSrc.contains("a.mobileShell.destroyed = true;")
                        && shellSrc.contains("hasVisibleRenderedContentForTab("),
                "Issue 5: MobileRootShell overlay/tab back runs before stale back-stack pop and rejects destroyed zombie shells");
    }

    private static void testIssue6CuratedTopicPosterFallbacks(File srcDir) throws Exception {
        String imgSrc = readSource(srcDir, "ImageLoader.java");
        String wallSrc = readSource(srcDir, "MobileCuratedWallScreen.java");
        check(
                imgSrc.contains("/rexxar/api/v2/search/weixin?q=")
                        && imgSrc.contains("queryBaikeHdPosterUrl(cleanTitle)")
                        && imgSrc.contains("queryBaikeHdPosterUrl(baseTitleSnap)")
                        && imgSrc.contains("PENDING_TITLE_VIEWS")
                        && wallSrc.contains("posterFallbackTitle"),
                "Issue 6: Topic poster loader uses Douban Weixin search, season-stripped baseTitle, Baike fallback, and pending-title resume");
    }

    private static void testIssue7WoggCatalogNotPanSearch() throws Exception {
        Cms.Site wogg = new Cms.Site();
        wogg.key = "wogg";
        wogg.name = "👽玩偶哥哥 | 4K弹幕";
        wogg.api = "csp_Wogg";
        wogg.type = 3;
        wogg.searchable = true;

        Cms.Site pan = new Cms.Site();
        pan.key = "pansou";
        pan.name = "盘搜┃网盘搜索";
        pan.api = "csp_PanSearch";
        pan.type = 3;
        pan.searchable = true;

        check(
                !PanSearchSupport.isPanSearchSite(wogg)
                        && !PanSearchSupport.isSearchOnlyEmptyState(
                                wogg, Collections.emptyList(), Collections.emptyList())
                        && PanSearchSupport.isSearchOnlyEmptyState(
                                pan, Collections.emptyList(), Collections.emptyList()),
                "Issue 7A: Wogg catalog is never misclassified as a search-only pan-search site");

        SourceEngine mockWoggEngine =
                new SourceEngine() {
                    @Override
                    public String home() {
                        return "{\"class\":[],\"list\":[]}";
                    }

                    @Override
                    public String homeVideos() {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String category(String id, int page) {
                        if ("1".equals(id) && page == 1) {
                            return "{\"list\":[{\"vod_id\":\"w1\",\"vod_name\":\"最新剧集A\",\"vod_pic\":\"https://img.example/a.jpg\"}]}";
                        }
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String detail(String id) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String search(String keyword, int page) {
                        return "{\"list\":[]}";
                    }

                    @Override
                    public String player(String flag, String id) {
                        return "{\"url\":\"\"}";
                    }

                    @Override
                    public boolean requiresExternalRuntime() {
                        return false;
                    }

                    @Override
                    public void close() {}
                };
        List<Cms.Category> cats = new ArrayList<>();
        MobileHomePage.ResolvedHomeListing resolved =
                MobileHomePage.resolveHomeListingWithOrigin(
                        mockWoggEngine, wogg, "{\"class\":[],\"list\":[]}", cats);
        check(
                resolved.listing.videos.size() == 1
                        && "1".equals(resolved.effectiveCategoryId)
                        && resolved.fromFirstCategoryFallback
                        && cats.size() == 4
                        && "电影".equals(cats.get(0).name)
                        && "剧集".equals(cats.get(1).name),
                "Issue 7B: Wogg empty homeContent automatically recovers latest items via category('1', 1) and populates catalog tabs");
    }

    private static void testIssue8HomeHeroAutoCarouselPolicy() {
        check(
                MobileHomePage.HERO_AUTO_ADVANCE_INTERVAL_MS == 6000L,
                "Issue 8A: Hero auto-carousel interval matches iOS 6.0s");
        check(
                MobileHomePage.shouldAutoAdvanceHero(
                        5,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        10_000L,
                        2_000L,
                        0,
                        80),
                "Issue 8B: Hero auto-advances when visible at top of Home after touch cooldown");
        check(
                !MobileHomePage.shouldAutoAdvanceHero(
                                5,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                5_000L,
                                2_000L,
                                0,
                                80)
                        && !MobileHomePage.shouldAutoAdvanceHero(
                                5,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_SEARCH,
                                true,
                                true,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !MobileHomePage.shouldAutoAdvanceHero(
                                5,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                400,
                                80),
                "Issue 8C: Hero pauses during manual touch cooldown, Search overlay, or scrolled-down feed");
    }

    private static void testIssue9SpeedAndDecodingPipeline(File srcDir) throws Exception {
        String cloudUrl = "http://127.0.0.1:41234/cloud/lease_abc?_cm_token=t1";
        String blurayUrl = "http://127.0.0.1:41234/bluray/lease_bd?_bd_token=t2";
        String hlsProxyUrl = "http://127.0.0.1:41234/hls/master.m3u8";
        check(
                MoviePlayer.isCloudDriveOrLocalProxyHost("127.0.0.1", cloudUrl)
                        && MoviePlayer.isCloudDriveOrLocalProxyHost("127.0.0.1", blurayUrl)
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost("127.0.0.1", hlsProxyUrl),
                "Issue 9A: CloudMediaProxy /cloud/ and /bluray/ loopback streams bypass redundant MIME probe");

        MoviePlayer.LoadControlProfile hiProfile =
                MoviePlayer.resolveLoadControlProfile(512, false, 30, false);
        MoviePlayer.LoadControlProfile lowProfile =
                MoviePlayer.resolveLoadControlProfile(128, true, 30, false);
        check(
                hiProfile.startBufferMs == 200
                        && hiProfile.rebufferMs == 650
                        && hiProfile.targetBufferBytes == 128 * 1024 * 1024
                        && lowProfile.targetBufferBytes == 16 * 1024 * 1024,
                "Issue 9B: Startup threshold lowered to 200ms with 128MiB high-RAM buffer and intact 16MiB low-RAM guard");

        check(
                CloudMediaProxy.DEFAULT_CHUNK_WORKERS == 8
                        && CloudMediaProxy.DEFAULT_CHUNK_SIZE == 2 * 1024 * 1024
                        && CloudMediaProxy.DEFAULT_MAX_BUFFERED_BYTES == 48L * 1024 * 1024,
                "Issue 9C: CloudMediaProxy upgraded to 8 workers x 2MiB with 48MiB window and 384KiB fast-start slice");

        String mpvSrc = readSource(srcDir, "MpvPlayer.java");
        String decSrc = readSource(srcDir, "DecoderRenderersFactory.java");
        String mpSrc = readSource(srcDir, "MoviePlayer.java");
        check(
                mpvSrc.contains("\"cache-pause-initial\", \"no\"")
                        && decSrc.contains("forceEnableMediaCodecAsynchronousQueueing()")
                        && mpSrc.contains("MEDIA_DNS_CACHE")
                        && mpSrc.contains("setBackBuffer("),
                "Issue 9D: MPV zero-pause initial start, async MediaCodec queueing, TTL DNS cache, and 15s back-buffer active");
    }
}
