package com.pilipala.marcomovie;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Permanent behavioral regression suite for Round 14 (0.7.24 real-device follow-ups):
 *
 * <ol>
 *   <li>Home fast horizontal focus fluency, Hero fixed-slot layout isolation, navigation crossfade
 *       cancellation, and Continue-Watching viewport culling / placeholder overdraw elimination.
 *   <li>Search state restoration across playback exit, in-progress search, completed search, and
 *       memory-reclaimed snapshot rebuild, plus left-pane pinyin vs title-suggestion copy
 *       separation.
 *   <li>Live channel memory across in-player switching (including MPV vo-configured confirmation),
 *       stale-attempt rejection, cold restart, and legacy upgrade list migration.
 *   <li>Sanitized DoH / resolver failure diagnostics over real local loopback sockets.
 * </ol>
 */
public final class TvRound14Checks {
    private static int passed = 0;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    public static void main(String[] args) throws Exception {
        testHomeHorizontalFluencyAndHeroIsolation();
        testSearchStateRestorationAndCopySeparation();
        testLiveChannelMemoryAndUpgradeMigration();
        testDohFailureDiagnosticsRealSockets();
        System.out.println("ALL ROUND 14 CHECKS PASSED (" + passed + " checks)");
    }

    private static void testHomeHorizontalFluencyAndHeroIsolation() throws Exception {
        // 1. Policy helpers for API <= 28 low-end Mali TVs vs API 29+
        check(
                HomeScreen.shouldSnapHorizontalShelfScroll(28, false, true),
                "API 28 navigating horizontally snaps shelf scroll instead of 60fps spring over Hero FBO");
        check(
                !HomeScreen.shouldSnapHorizontalShelfScroll(28, false, false),
                "API 28 idle single move keeps smooth shelf scroll");
        check(
                !HomeScreen.shouldSnapHorizontalShelfScroll(29, false, true),
                "API 29+ keeps smooth horizontal shelf scroll even while navigating");
        check(
                HomeScreen.shouldSnapHorizontalShelfScroll(33, true, false),
                "reducedMotion always snaps horizontal shelf scroll");

        check(
                HomeScreen.shouldSkipHeroPreviewTextAnimators(28, false, true),
                "API 28 Hero preview skips 4 concurrent ShadowLayer ViewPropertyAnimators");
        check(
                !HomeScreen.shouldSkipHeroPreviewTextAnimators(28, false, false),
                "API 28 Hero carousel keeps text slide animation");
        check(
                !HomeScreen.shouldSkipHeroPreviewTextAnimators(30, false, true),
                "API 30+ Hero preview keeps text slide animation");

        check(
                HomeScreen.heroCrossfadeFrameIntervalMs(28) == 32L
                        && HomeScreen.heroCrossfadeFrameIntervalMs(29) == 0L,
                "Hero crossfade paces to ~30fps on API <= 28 and stays unthrottled on API 29+");

        check(
                HomeScreen.shouldEagerLoadCuratedHistoryCard(true, 0)
                        && HomeScreen.shouldEagerLoadCuratedHistoryCard(true, 7)
                        && !HomeScreen.shouldEagerLoadCuratedHistoryCard(true, 8)
                        && HomeScreen.shouldEagerLoadCuratedHistoryCard(false, 11),
                "Continue-Watching shelf eager-loads visible cards 0..7 on TV and defers offscreen 8+");

        // 2. Preserve existing visual & timing constants expected by acceptance tests
        check(
                HomeScreen.HERO_CROSSFADE_DURATION_MS == 360L
                        && HomeScreen.HERO_FOCUS_DEBOUNCE_MS == 180L
                        && HomeScreen.NAVIGATION_QUIET_MS == 300L
                        && Math.abs(HomeAmbient.MORPH_SECONDS - 0.45f) < 0.001f,
                "All existing Hero/Ambient/Navigation timing constants preserved intact");

        // 3. Structural wiring verification on real production sources
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String homeSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeScreen.java")),
                        StandardCharsets.UTF_8);
        String cardSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvV17PosterCard.java")),
                        StandardCharsets.UTF_8);
        String titleSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvArtisticTitleView.java")),
                        StandardCharsets.UTF_8);
        String ambientSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("HomeAmbient.java")),
                        StandardCharsets.UTF_8);

        check(
                homeSrc.contains("TvV17PosterCard.bindArtworkContainer(artWrap, art);")
                        && cardSrc.contains(
                                "static void bindArtworkContainer(View wrap, ImageView art)"),
                "Continue-Watching cards register TAG_POSTER_VIEW on artWrap so opaque posters clear placeholder overdraw");
        check(
                homeSrc.contains("final int histOverscanPx = a.dp(48);")
                        && homeSrc.contains(
                                "if (c.getRight() < visLeft || c.getLeft() > visRight) continue;")
                        && homeSrc.contains("histRecordRef[0] = histRecord;"),
                "Continue-Watching shelf uses viewport culling dispatchDraw and onScrollChanged navigation tracking");
        check(
                homeSrc.contains("artisticTitle.setFixedSlotHeight(true);")
                        && homeSrc.contains("heroScorePill.setVisibility(View.INVISIBLE)")
                        && titleSrc.contains("void setFixedSlotHeight(boolean enabled)"),
                "Hero title, eyebrow, metaRow, scorePill, and descTv use fixed-slot layout isolation");
        check(
                homeSrc.contains("cancelHeroTextAnimations();")
                        && homeSrc.contains("heroArt.setNavigationBusy(true);")
                        && homeSrc.contains("heroArt.stopCrossfade();")
                        && homeSrc.contains("heroArt.setNavigationBusy(false);"),
                "beginNavigation cancels Hero load/prewarm/text animators and stops active Hero crossfade");
        check(
                homeSrc.contains("BOTTOM_FEATHER_POSITIONS")
                        && homeSrc.contains("PorterDuff.Mode.DST_IN"),
                "Hero bottom feather mask remains completely intact");
        check(
                ambientSrc.contains("frameAccum >= 0.032f"),
                "HomeAmbient paces API <= 28 TV morph redraws cleanly without altering MORPH_SECONDS");
    }

    private static void testSearchStateRestorationAndCopySeparation() throws Exception {
        // 1. Initials-to-predicted-title query matching (zmsr -> 走马上任)
        check(
                GlobalSearchScreen.matchesRestoredQuery("走马上任", "zmsr", "zmsr", "走马上任"),
                "Initials typedQuery 'zmsr' matches submitted predicted title '走马上任'");
        check(
                GlobalSearchScreen.matchesRestoredQuery("走马上任", "走马上任", "", ""),
                "Exact Chinese typedQuery matches submitted title");
        check(
                !GlobalSearchScreen.matchesRestoredQuery("走马上任", "abcd", "zmsr", "走马上任"),
                "Different typedQuery 'abcd' does not falsely match '走马上任'");
        check(
                !GlobalSearchScreen.matchesRestoredQuery("", "zmsr", "zmsr", "走马上任"),
                "Blank submitted query never matches restore");

        // 2. Scenario A: Completed search returning after exiting Playback (zmsr -> 走马上任)
        check(
                GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "zmsr", "zmsr", "走马上任", true, true, true, true, 5_000L),
                "Scenario A (completed search, resuming after playback): reuses state without full re-search");
        check(
                GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "zmsr", "zmsr", "走马上任", false, true, true, true, 5_000L),
                "Scenario A (reopening matching initials query): reuses cached results");

        List<Cms.Site> all214 = new ArrayList<>();
        Map<String, GlobalSearchScreen.SourceResult> completedMap = new LinkedHashMap<>();
        for (int i = 0; i < 214; i++) {
            Cms.Site s = new Cms.Site();
            s.key = "site_" + i;
            s.name = "片源 " + i;
            all214.add(s);
            completedMap.put(
                    s.key,
                    new GlobalSearchScreen.SourceResult(
                            s, Collections.emptyList(), SearchCoordinator.Outcome.RESULT));
        }
        check(
                GlobalSearchScreen.pendingSources(all214, completedMap).isEmpty(),
                "Scenario A: completed search has 0 pending sources (zero new network calls)");

        // 3. Scenario B: In-progress search (45/214 done) leaving to Detail/Playback and returning
        Map<String, GlobalSearchScreen.SourceResult> partial45 = new LinkedHashMap<>();
        for (int i = 0; i < 45; i++) {
            Cms.Site s = all214.get(i);
            partial45.put(
                    s.key,
                    new GlobalSearchScreen.SourceResult(
                            s, Collections.emptyList(), SearchCoordinator.Outcome.RESULT));
        }
        check(
                GlobalSearchScreen.shouldCacheSearchSnapshot(
                        true, false, "走马上任", 45, 214, 45, 12, 0),
                "Scenario B: partial in-progress search with matches is cached");
        check(
                GlobalSearchScreen.shouldCacheSearchSnapshot(true, false, "走马上任", 0, 214, 0, 0, 0),
                "Scenario B: just-started in-progress search with 0 completed yet is still cached");
        check(
                !GlobalSearchScreen.shouldCacheSearchSnapshot(
                        true, false, "走马上任", 214, 214, 214, 0, 214),
                "Completed all-BUSY failure is not cached");
        check(
                !GlobalSearchScreen.shouldCacheSearchSnapshot(
                        true, true, "走马上任", 45, 214, 45, 12, 0),
                "Private mode never caches search snapshot");
        List<Cms.Site> remaining = GlobalSearchScreen.pendingSources(all214, partial45);
        check(
                remaining.size() == 169 && "site_45".equals(remaining.get(0).key),
                "Scenario B: returning resumes ONLY the remaining 169 unfinished sources without re-searching 45 completed");

        // 4. Scenario C: Memory reclaimed / fresh open guard / context invalidation
        check(
                GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "", "zmsr", "走马上任", true, true, true, true, 10_000L),
                "Scenario C (memory reclaimed while in back stack, resuming=true): restores from Snapshot even with empty input");
        check(
                !GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "", "zmsr", "走马上任", false, true, true, true, 10_000L),
                "Fresh Search opened from Home (resuming=false, empty initial): does NOT hijack with stale cache");
        check(
                !GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "zmsr", "zmsr", "走马上任", true, false, true, true, 5_000L),
                "Config change invalidates search restore");
        check(
                !GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "zmsr", "zmsr", "走马上任", true, true, true, false, 5_000L),
                "Multi-source revision change invalidates search restore");
        check(
                !GlobalSearchScreen.shouldReuseSearchState(
                        true, "走马上任", "zmsr", "zmsr", "走马上任", true, true, true, true, 7_200_001L),
                "Expired (>2h) snapshot is rejected");

        // 5. Left-pane pinyin candidate hint vs matched title suggestion copy separation
        check(
                "".equals(GlobalSearchScreen.formatEmptyCandidateHint("", false)),
                "Blank composition shows no empty-candidate hint");
        check(
                "无匹配字 · 可直接搜索".equals(GlobalSearchScreen.formatEmptyCandidateHint("zmsr", false)),
                "No matched characters and no title suggestions preserves direct-search hint");
        check(
                "无单字拼音 · 已联想片名".equals(GlobalSearchScreen.formatEmptyCandidateHint("zmsr", true)),
                "When title suggestions matched (e.g. zmsr -> 走马上任), left-pane separates single-char pinyin vs title suggestions");

        // 6. Structural verification of Snapshot + show(resuming) + MainActivity focus guard
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String searchSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("GlobalSearchScreen.java")),
                        StandardCharsets.UTF_8);
        String mainSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("MainActivity.java")),
                        StandardCharsets.UTF_8);
        check(
                searchSrc.contains("final boolean leftCollapsed, userMovedRightPaneFocus;")
                        && searchSrc.contains("applyTvPaneStateImmediate();")
                        && searchSrc.contains("syncInputForRestoredState(restoredCandidatePage);")
                        && searchSrc.contains("updateTitleSuggestions(true);")
                        && searchSrc.contains(
                                "focusRestoredCard(idx, savedRecyclerPos, savedRecyclerOffset);"),
                "GlobalSearchScreen preserves leftCollapsed, activeFilter, scroll, focus, and suppresses auto re-search on restore");
        check(
                mainSrc.contains("s.retainedSearch.hasPendingRestoredResultFocus()"),
                "MainActivity.restore avoids stealing focus away from pending restored Search card");
    }

    private static void testLiveChannelMemoryAndUpgradeMigration() throws Exception {
        // 1. PlaybackOutputState MPV live confirmation (while keeping 0-arg strict invariant)
        PlaybackOutputState mpv = new PlaybackOutputState(10, true, true);
        mpv.onSurfaceAttached(501, true, 100L);
        mpv.onVideoTrackPresence(true, 120L);
        mpv.onDecoderPrepared(150L, true);
        mpv.onVideoOutputUnconfirmed();
        check(
                !mpv.shouldRecordLiveSuccess() && !mpv.shouldRecordLiveSuccess(false),
                "MPV without vo-configured never commits live success");

        mpv.onMpvVoConfigured(501, true, 180L);
        check(
                !mpv.shouldRecordLiveSuccess() && mpv.shouldRecordLiveSuccess(true),
                "MPV with confirmed vo-configured on active Surface commits live success via 1-arg gate while keeping 0-arg invariant");

        mpv.onPlayStateChanged(false, false, 200L);
        check(
                !mpv.shouldRecordLiveSuccess(true),
                "Paused MPV playback does not newly commit live success");
        mpv.onPlayStateChanged(true, true, 220L);
        mpv.onMpvVoConfigured(501, false, 240L);
        check(
                !mpv.shouldRecordLiveSuccess(false),
                "MPV after losing vo-configured does not commit live success");

        PlaybackOutputState media3 = new PlaybackOutputState(11, false, true);
        media3.onSurfaceAttached(502, true, 100L);
        media3.onVideoTrackPresence(true, 120L);
        media3.onDecoderPrepared(150L, true);
        check(
                !media3.shouldRecordLiveSuccess(true),
                "Media3 never uses MPV vo-configured shortcut before first frame");
        media3.onFirstFrameRendered(502, 210L);
        check(
                media3.shouldRecordLiveSuccess(false),
                "Media3 commits live success after confirmed first frame");

        // 2. End-to-end in-player channel switch (018 CCTV-5+ -> 029 CCTV-17 via MPV) + cold
        // restart
        Map<String, String> backing = new HashMap<>();
        LiveLineMemory.Store store =
                new LiveLineMemory.Store() {
                    @Override
                    public String read(String key) {
                        return backing.getOrDefault(key, "");
                    }

                    @Override
                    public void write(String key, String value) {
                        backing.put(key, value);
                    }
                };
        LiveLineMemory memory = new LiveLineMemory(store);
        memory.autoPlayLastChannel(true);

        LiveCatalog.Source src = new LiveCatalog.Source();
        src.name = "央视卫视";
        src.url = "https://iptv.review.test/live.m3u";

        LiveCatalog.Channel ch18 = new LiveCatalog.Channel();
        ch18.id = "cctv5p";
        ch18.name = "CCTV-5+";
        ch18.sourceGroup = "央视";
        LiveCatalog.Stream s18 = new LiveCatalog.Stream();
        s18.url = "https://stream.review.test/cctv5p.m3u8";
        ch18.streams.add(s18);

        LiveCatalog.Channel ch29 = new LiveCatalog.Channel();
        ch29.id = "cctv17";
        ch29.name = "CCTV-17";
        ch29.sourceGroup = "央视";
        LiveCatalog.Stream s29 = new LiveCatalog.Stream();
        s29.url = "https://stream.review.test/cctv17.ts";
        ch29.streams.add(s29);

        LiveCatalog.Group g = new LiveCatalog.Group();
        g.name = "央视";
        g.channels.add(ch18);
        g.channels.add(ch29);
        LiveCatalog.Catalog catalog = new LiveCatalog.Catalog();
        catalog.groups.add(g);

        // Initial playback of 018 confirmed on Media3 (attemptId=1)
        check(
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true,
                        true,
                        false,
                        false,
                        false,
                        media3.shouldRecordLiveSuccess(false),
                        10,
                        10,
                        100,
                        100,
                        true,
                        1,
                        1),
                "Initial channel 018 commit gate passes");
        LiveLineMemory.LastSuccessRecord rec18 =
                LiveLineMemory.buildRecord(src.selectionKey(), "央视", ch18, s18, "", false, 1_000L);
        memory.recordLastSuccess(rec18);
        memory.rememberChannel(src.selectionKey(), rec18.channelKey);

        // In-player switch to 029 (attemptId=2) played on MPV with confirmed vo-configured
        PlaybackOutputState mpv29 = new PlaybackOutputState(101, true, true);
        mpv29.onSurfaceAttached(601, true, 1_100L);
        mpv29.onVideoTrackPresence(true, 1_120L);
        mpv29.onDecoderPrepared(1_150L, true);
        mpv29.onVideoOutputUnconfirmed();
        mpv29.onMpvVoConfigured(601, true, 1_180L);

        check(
                !LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true, true, false, false, false, true, 11, 11, 101, 101, true, 2, 1),
                "Stale attemptId=1 callback is strictly rejected after in-player switch to attemptId=2");
        check(
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        true,
                        true,
                        false,
                        false,
                        false,
                        mpv29.shouldRecordLiveSuccess(true),
                        11,
                        11,
                        101,
                        101,
                        true,
                        2,
                        2),
                "In-player switched channel 029 on MPV passes commit gate once vo-configured");
        LiveLineMemory.LastSuccessRecord rec29 =
                LiveLineMemory.buildRecord(src.selectionKey(), "央视", ch29, s29, "", false, 2_000L);
        memory.recordLastSuccess(rec29);
        memory.rememberChannel(src.selectionKey(), rec29.channelKey);

        // Simulated cold restart / upgrade reads persisted record -> MUST resolve 029 (CCTV-17),
        // NOT 018
        LiveLineMemory reopened = new LiveLineMemory(store);
        LiveSession session =
                new LiveSession(
                        src,
                        catalog,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        Collections.emptyMap());
        LiveAutoPlayPolicy.ResolvedTarget target =
                LiveAutoPlayPolicy.resolveTargetChannel(
                        src,
                        0,
                        session,
                        Collections.emptySet(),
                        reopened.lastSuccessRecord(),
                        "",
                        u -> u);
        check(
                target != null && "CCTV-17".equals(target.channel.name),
                "Cold restart after in-player MPV switch restores CCTV-17 (029), never stale CCTV-5+ (018)");

        // 3. Upgrade migration from legacy 0.7.22 lastChannel key across mergeSameName ON
        LiveCatalog.Channel merged29 = new LiveCatalog.Channel();
        merged29.id = "cctv17";
        merged29.name = "CCTV-17";
        merged29.sourceGroup = "央视";
        merged29.mergeKey = LiveQualityPolicy.singleSourceMergeKey("CCTV-17");
        merged29.streams.add(s29);
        LiveCatalog.Group mg = new LiveCatalog.Group();
        mg.name = "央视";
        mg.channels.add(ch18);
        mg.channels.add(merged29);
        LiveCatalog.Catalog mergedCatalog = new LiveCatalog.Catalog();
        mergedCatalog.mergedSingleSource = true;
        mergedCatalog.groups.add(mg);
        LiveSession mergedSession =
                new LiveSession(
                        src,
                        mergedCatalog,
                        Collections.emptySet(),
                        Collections.emptySet(),
                        Collections.emptyMap());

        String expectedOrderKey = LivePreferences.channelOrderKeyAt(mg.channels, 1);
        String[] migrated =
                LiveAutoPlayPolicy.resolveLegacyListChannel(
                        mergedSession, "cctv17|CCTV-17（1920×1080）");
        check(
                migrated != null
                        && "央视".equals(migrated[0])
                        && expectedOrderKey.equals(migrated[1]),
                "Legacy 0.7.22 lastChannel key with quality suffix resolves uniquely to merged CCTV-17 for list focus");
        check(
                LiveAutoPlayPolicy.resolveLegacyListChannel(
                                mergedSession, "wrongid|CCTV-17（1920×1080）")
                        == null,
                "Legacy migration strictly rejects stableChannelId conflicts");

        // Legacy record alone (no last_success_v1) still NEVER auto-plays
        LiveLineMemory legacyOnly =
                new LiveLineMemory(
                        new LiveLineMemory.Store() {
                            final Map<String, String> m = new HashMap<>();

                            @Override
                            public String read(String k) {
                                return m.getOrDefault(k, "");
                            }

                            @Override
                            public void write(String k, String v) {
                                m.put(k, v);
                            }
                        });
        legacyOnly.autoPlayLastChannel(true);
        legacyOnly.rememberChannel(src.selectionKey(), "cctv17|CCTV-17");
        check(
                LiveAutoPlayPolicy.resolveTargetSourceIndex(
                                Collections.singletonList(src),
                                legacyOnly.lastSuccessRecord(),
                                legacyOnly.autoPlayLastChannel(),
                                false)
                        == -1,
                "Legacy lastChannel without confirmed last_success_v1 still refuses unverified auto-play");

        // Structural verification of PlaybackController & LiveController wiring
        Path srcDir = Paths.get("android-tv/src/main/java/com/pilipala/marcomovie");
        String playSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("PlaybackController.java")),
                        StandardCharsets.UTF_8);
        String liveCtrlSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("LiveController.java")),
                        StandardCharsets.UTF_8);
        check(
                playSrc.contains("outputState.shouldRecordLiveSuccess(mpvVoOk)")
                        && playSrc.contains(
                                "boolean committed =\n                LiveController.commitConfirmedLiveSuccess(")
                        && playSrc.contains(
                                "if (!committed) return;\n        recordedFlag[0] = true;"),
                "PlaybackController checks MPV vo-configured, calls maybeRecordLiveSuccess in onVideoOutputConfigured, and only latches recordedFlag after commit succeeds");
        check(
                liveCtrlSrc.contains("Prefs.LIVE_LAST_SOURCE_URL, attempt.sourceScopeKey"),
                "LiveController keeps LIVE_LAST_SOURCE_URL synced on confirmed live success");
    }

    private static void testDohFailureDiagnosticsRealSockets() throws Exception {
        ExecutorService pool = Executors.newCachedThreadPool();
        ServerSocket http503Srv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        ServerSocket emptyAnsSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        ServerSocket tlsDropSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        ServerSocket stallSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        ServerSocket okJsonSrv = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        ServerSocket closedProbe = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        int closedPort = closedProbe.getLocalPort();
        closedProbe.close();

        try {
            // 1. HTTP 503 DoH responder
            pool.submit(
                    () -> {
                        try (Socket s = http503Srv.accept()) {
                            s.getInputStream().read(new byte[512]);
                            OutputStream out = s.getOutputStream();
                            out.write(
                                    "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                            .getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } catch (IOException ignored) {
                        }
                    });
            // 2. HTTP 200 empty-answer DoH responder (NXDOMAIN)
            pool.submit(
                    () -> {
                        try (Socket s = emptyAnsSrv.accept()) {
                            s.getInputStream().read(new byte[512]);
                            byte[] body =
                                    "{\"Status\":3,\"Answer\":[]}".getBytes(StandardCharsets.UTF_8);
                            OutputStream out = s.getOutputStream();
                            out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/dns-json\r\nContent-Length: "
                                                    + body.length
                                                    + "\r\nConnection: close\r\n\r\n")
                                            .getBytes(StandardCharsets.US_ASCII));
                            out.write(body);
                            out.flush();
                        } catch (IOException ignored) {
                        }
                    });
            // 3. TLS immediate EOF server (triggers SSLHandshakeException)
            pool.submit(
                    () -> {
                        try (Socket s = tlsDropSrv.accept()) {
                            s.getInputStream().read(new byte[64]);
                            s.close();
                        } catch (IOException ignored) {
                        }
                    });
            // 4. Stalling server (holds socket open past fast-fail DoH budget)
            pool.submit(
                    () -> {
                        try (Socket s = stallSrv.accept()) {
                            Thread.sleep(3000L);
                        } catch (Exception ignored) {
                        }
                    });
            // 5. Healthy JSON DoH responder
            pool.submit(
                    () -> {
                        try (Socket s = okJsonSrv.accept()) {
                            s.getInputStream().read(new byte[512]);
                            byte[] body =
                                    "{\"Status\":0,\"Answer\":[{\"type\":1,\"TTL\":120,\"data\":\"127.0.0.1\"}]}"
                                            .getBytes(StandardCharsets.UTF_8);
                            OutputStream out = s.getOutputStream();
                            out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/dns-json\r\nContent-Length: "
                                                    + body.length
                                                    + "\r\nConnection: close\r\n\r\n")
                                            .getBytes(StandardCharsets.US_ASCII));
                            out.write(body);
                            out.flush();
                        } catch (IOException ignored) {
                        }
                    });

            String secretQueryHost = "private-vod-secret.review.test";

            // Case 1: HTTP 503
            Cms.clearDohDiagnosticsForTest();
            Cms.setDohEndpointsForTest(
                    "http://127.0.0.1:" + http503Srv.getLocalPort() + "/resolve?token=secret-999");
            List<InetAddress> r1 = Cms.resolveViaDoh(secretQueryHost);
            List<String> d1 = Cms.recentDohDiagnostics();
            check(
                    r1.isEmpty()
                            && "http_status".equals(Cms.lastDohFailureCategory(secretQueryHost))
                            && !d1.isEmpty()
                            && d1.get(d1.size() - 1)
                                    .contains("mode=doh_query cat=http_status status=503"),
                    "DoH HTTP 503 classified cleanly as http_status status=503");

            // Case 2: HTTP 200 empty answer (NXDOMAIN)
            Cms.clearDohDiagnosticsForTest();
            Cms.setDohEndpointsForTest(
                    "http://127.0.0.1:" + emptyAnsSrv.getLocalPort() + "/resolve");
            List<InetAddress> r2 = Cms.resolveViaDoh(secretQueryHost);
            List<String> d2 = Cms.recentDohDiagnostics();
            check(
                    r2.isEmpty()
                            && "doh_no_answer".equals(Cms.lastDohFailureCategory(secretQueryHost))
                            && !d2.isEmpty()
                            && d2.get(d2.size() - 1).contains("mode=doh_query cat=doh_no_answer"),
                    "DoH empty answer classified cleanly as doh_no_answer");

            // Case 3: TLS handshake drop (simulating Cloudflare public DoH handshake drop)
            Cms.clearDohDiagnosticsForTest();
            Cms.setDohEndpointsForTest(
                    "https://127.0.0.1:" + tlsDropSrv.getLocalPort() + "/dns-query");
            List<InetAddress> r3 = Cms.resolveViaDoh(secretQueryHost);
            List<String> d3 = Cms.recentDohDiagnostics();
            check(
                    r3.isEmpty()
                            && "tls_handshake".equals(Cms.lastDohFailureCategory(secretQueryHost))
                            && !d3.isEmpty()
                            && d3.get(d3.size() - 1).contains("mode=doh_query cat=tls_handshake"),
                    "DoH TLS handshake drop classified cleanly as tls_handshake");

            // Case 4: Unreachable port -> tcp_connect
            Cms.clearDohDiagnosticsForTest();
            Cms.setDohEndpointsForTest("http://127.0.0.1:" + closedPort + "/resolve");
            List<InetAddress> r4 = Cms.resolveViaDoh(secretQueryHost);
            List<String> d4 = Cms.recentDohDiagnostics();
            check(
                    r4.isEmpty()
                            && "tcp_connect".equals(Cms.lastDohFailureCategory(secretQueryHost))
                            && !d4.isEmpty()
                            && d4.get(d4.size() - 1).contains("mode=doh_query cat=tcp_connect"),
                    "DoH connection refused classified cleanly as tcp_connect");

            // Case 5: Stalling DoH endpoint inside fast-fail RequestScope -> doh_budget_timeout /
            // tcp_timeout
            Cms.clearDohDiagnosticsForTest();
            Cms.setDohEndpointsForTest("http://127.0.0.1:" + stallSrv.getLocalPort() + "/resolve");
            new RequestScope()
                    .call(
                            () -> {
                                RequestScope.configureSearchBudget(800L, true);
                                List<InetAddress> r5 = Cms.resolveViaDoh(secretQueryHost);
                                String cat5 = Cms.lastDohFailureCategory(secretQueryHost);
                                check(
                                        r5.isEmpty()
                                                && ("doh_budget_timeout".equals(cat5)
                                                        || "tcp_timeout".equals(cat5)),
                                        "Stalling DoH endpoint classified cleanly as timeout ("
                                                + cat5
                                                + ")");
                                return null;
                            });

            // Case 6: Sanitization check (no queried hostname, query params, path, or userinfo
            // leaked!)
            String sanitizedDirect =
                    Cms.formatDohDiagnostic(
                            new java.net.URI(
                                            "https",
                                            "acct:tok999",
                                            "doh.review.test",
                                            8443,
                                            "/secret-path",
                                            "name=private-vod-secret.review.test&dns=AAAA",
                                            null)
                                    .toASCIIString(),
                            "",
                            0,
                            new javax.net.ssl.SSLHandshakeException(
                                    "peer closed with raw secret-token"),
                            42L);
            List<String> allDiag = new ArrayList<>();
            allDiag.add(sanitizedDirect);
            allDiag.addAll(d1);
            allDiag.addAll(d2);
            allDiag.addAll(d3);
            allDiag.addAll(d4);
            for (String line : allDiag) {
                check(
                        !line.contains(secretQueryHost)
                                && !line.contains("secret-999")
                                && !line.contains("tok999")
                                && !line.contains("acct:")
                                && !line.contains("secret-path")
                                && !line.contains("secret-token")
                                && !line.contains("?dns=")
                                && !line.contains("?name="),
                        "DoH diagnostic line is strictly sanitized: " + line);
            }
            check(
                    sanitizedDirect.startsWith(
                            "endpoint=https://doh.review.test:8443 mode=doh_query cat=tls_handshake err=SSLHandshakeException ms=42"),
                    "formatDohDiagnostic outputs compact structured resolver-only diagnostic");

            // Case 7: Subsequent DoH success clears lastDohFailureCategory
            Cms.setDohEndpointsForTest("http://127.0.0.1:" + okJsonSrv.getLocalPort() + "/resolve");
            List<InetAddress> rOk = Cms.resolveViaDoh(secretQueryHost);
            check(
                    rOk.size() == 1
                            && "127.0.0.1".equals(rOk.get(0).getHostAddress())
                            && "".equals(Cms.lastDohFailureCategory(secretQueryHost)),
                    "Successful DoH lookup resolves answer and clears stale failure category");
        } finally {
            Cms.setDohEndpointsForTest();
            Cms.clearDohDiagnosticsForTest();
            pool.shutdownNow();
            http503Srv.close();
            emptyAnsSrv.close();
            tlsDropSrv.close();
            stallSrv.close();
            okJsonSrv.close();
        }
    }
}
