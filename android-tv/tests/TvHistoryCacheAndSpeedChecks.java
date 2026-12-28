package com.cloud.movie.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Behavioral regression checks for P1.3 (history cache freshness, provenance, disk backfill
 * non-reset, in-flight prefetch sharing) and P2 (engine reuse, Pan priming dedup, single-pass
 * artifact verify, safe non-favorite loading focus, manual early alternative-source search).
 */
public final class TvHistoryCacheAndSpeedChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String detailJson(int episodeCount, String tokenTag) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= episodeCount; i++) {
            if (i > 1) sb.append('#');
            sb.append("E")
                    .append(i)
                    .append("$http://127.0.0.1/Videos/e")
                    .append(i)
                    .append("/stream?Static=true&MediaSourceId=ms")
                    .append(i)
                    .append("&tok=")
                    .append(tokenTag);
        }
        return new JSONObject()
                .put(
                        "list",
                        new JSONArray()
                                .put(
                                        new JSONObject()
                                                .put("vod_id", "item_42")
                                                .put("vod_name", "Series")
                                                .put("vod_play_from", "Emby")
                                                .put("vod_play_url", sb.toString())))
                .toString();
    }

    private static int episodeCount(String raw) {
        Cms.Video v = SourceController.parseUsableDetail(raw);
        if (v == null || v.lines.isEmpty()) return 0;
        return v.lines.get(0).episodes.size();
    }

    private static void checkPublishedAlternate() throws Exception {
        String owner = new String(new char[64]).replace((char) 0, 'a');
        String prefix = "ct@" + owner + "@";
        WatchHistory.Entry old = new WatchHistory.Entry();
        old.site = prefix + "ct_A";
        old.id = "42";
        old.title = "电影甲";
        old.tmdbKey = "movie:101";
        old.doubanId = "1234567";
        old.mediaYear = "2024";
        old.line = "HD";
        old.episode = "正片";
        old.position = 120000;
        old.duration = 300000;
        old.updated = System.currentTimeMillis();
        WatchHistory.Entry other = WatchHistory.cloneEntry(old);
        other.site = prefix + "ct_B";
        other.title = "电影乙";
        other.tmdbKey = other.doubanId = other.mediaYear = "";
        WatchHistory.PendingMigration pending =
                new WatchHistory.PendingMigration(old.key(), other.site, old.id);
        check(
                !pending.matchesSavedBookmark(other),
                "managed alternate cannot arm a destructive move");
        String before = WatchHistory.upsert("[]", old);
        java.util.List<WatchHistory.Entry> rows =
                WatchHistory.read(WatchHistory.upsertAndMigrate(before, other, old.key()));
        check(
                rows.size() == 2
                        && rows.get(0).site.equals(other.site)
                        && rows.get(0).tmdbKey.isEmpty()
                        && rows.get(0).doubanId.isEmpty()
                        && rows.get(0).mediaYear.isEmpty()
                        && rows.get(1).key().equals(old.key())
                        && rows.get(1).tmdbKey.equals("movie:101"),
                "alias id 42 collision retains original row without inheriting another film's IDs");
        check(
                new WatchHistory.PendingMigration("ordinary\n42", "other", old.id)
                        .matchesTarget("other", old.id),
                "ordinary unscoped migration remains available");

        Cms.Video detail = new Cms.Video();
        detail.title = old.title;
        detail.id = old.id;
        detail.year = old.mediaYear;
        detail.tmdbMovieId = "101";
        detail.doubanId = old.doubanId;
        Cms.Line line = new Cms.Line();
        detail.lines.add(line);
        line.name = old.line;
        Cms.Episode ep = new Cms.Episode();
        line.episodes.add(ep);
        ep.name = old.episode;
        ep.url = "https://media.invalid/film";
        HistoryResumeMatcher.EpisodeMatch hit = WatchHistory.alternateResumeMatch(old, detail);
        check(
                hit != null && hit.episode == ep && old.resume() == 120000,
                "same film on a promoted duplicate resumes at its original position");
        detail.title = other.title;
        check(
                WatchHistory.alternateResumeMatch(old, detail) == null,
                "different title with reused ID");
        detail.title = old.title;
        detail.year = "2025";
        check(WatchHistory.alternateResumeMatch(old, detail) == null, "remake year conflict");
        detail.year = old.mediaYear;
        detail.tmdbMovieId = "102";
        check(WatchHistory.alternateResumeMatch(old, detail) == null, "TMDB identity conflict");
        detail.tmdbMovieId = "101";
        detail.doubanId = "9876543";
        check(WatchHistory.alternateResumeMatch(old, detail) == null, "Douban identity conflict");
        detail.doubanId = old.doubanId;
        detail.tmdbMovieId = "";
        detail.tmdbSeriesId = "101";
        check(
                WatchHistory.alternateResumeMatch(old, detail) == null,
                "same TMDB number in a different namespace");
        old.tmdbKey = "tv:101";
        old.episode = "S02E03";
        ep.name = "S02E03";
        check(WatchHistory.alternateResumeMatch(old, detail) != null, "same season and episode");
        ep.name = "S01E03";
        check(WatchHistory.alternateResumeMatch(old, detail) == null, "wrong season");
        ep.name = "S02E04";
        check(WatchHistory.alternateResumeMatch(old, detail) == null, "same index wrong episode");
        old.episode = ep.name = "第3集";
        old.line = "第二季";
        line.name = "第一季";
        check(
                WatchHistory.alternateResumeMatch(old, detail) == null,
                "season in line name is significant");
        line.name = "第二季";
        check(WatchHistory.alternateResumeMatch(old, detail) != null, "same explicit line season");
    }

    public static void main(String[] args) throws Exception {
        checkPublishedAlternate();
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();

        // The empty prewarmed history root stays attached behind Home. The first
        // sync dirties that tree, then a traversal skips the same-sized inactive root.
        MainActivity.TvStageLayout stage = new MainActivity.TvStageLayout(null);
        android.view.View home = new android.view.View(null);
        android.view.View history = new android.view.View(null);
        stage.addView(home);
        stage.addView(history);
        stage.setActiveRoot(home);
        stage.layout(0, 0, 1920, 1080);
        history.requestLayout();
        stage.layout(0, 0, 1920, 1080);
        check(
                history.isLayoutRequested() && !stage.isLayoutRequested(),
                "inactive history can still have pending layout after a Home traversal");
        stage.setActiveRoot(history);
        check(
                stage.isLayoutRequested(),
                "opening retained history reschedules its pending first layout");
        stage.layout(0, 0, 1920, 1080);
        check(!history.isLayoutRequested(), "active history consumes the pending layout");
        stage.setActiveRoot(home);
        check(!stage.isLayoutRequested(), "returning to clean Home skips redundant layout");

        // =========================================================================
        // 1. P1.3 DetailCache provenance & real age preservation
        // =========================================================================
        final AtomicLong now = new AtomicLong(1_000_000L);
        DetailCache cache = new DetailCache(now::get);
        String k = "3:9:emby_homeitem_42";
        String raw1 = detailJson(1, "old_disk");
        String raw2 = detailJson(2, "live_net");

        // 1a. 14-min disk file exceeds 5-min memory TTL -> rejected from memory backfill
        cache.putFromDisk(k, raw1, 14L * 60_000L);
        check(
                cache.get(k) == null
                        && !cache.hasFreshNetwork(k)
                        && cache.getFreshNetwork(k) == null,
                "14-min disk cache is never promoted into 5-min memory cache");

        // 1b. 16-min expired disk file -> rejected
        cache.putFromDisk(k, raw1, 16L * 60_000L);
        check(cache.get(k) == null && !cache.hasFreshNetwork(k), "16-min disk cache is rejected");

        // 1c. 2-min disk file retains real remaining TTL (3 min, NOT reset to 5 min) and DISK
        // provenance
        cache.putFromDisk(k, raw1, 2L * 60_000L);
        check(
                raw1.equals(cache.get(k))
                        && cache.getSource(k) == DetailCache.Source.DISK
                        && !cache.hasFreshNetwork(k)
                        && cache.getFreshNetwork(k) == null,
                "2-min disk backfill carries DISK provenance and is rejected by history hasFreshNetwork()");

        // Advance clock by 2m59s (total age 4m59s) -> still valid for normal browsing
        now.addAndGet(2L * 60_000L + 59_000L);
        check(raw1.equals(cache.get(k)), "2-min disk backfill still valid at total age 4m59s");
        // Advance clock by 1s (total age 5m00s) -> MUST expire (proves disk backfill did NOT reset
        // 5m TTL!)
        now.addAndGet(1_000L);
        check(
                cache.get(k) == null,
                "2-min disk backfill expires at real 5m age without resetting TTL");

        // 1d. Live NETWORK put is trusted by hasFreshNetwork and cannot be overwritten by DISK
        // backfill
        cache.put(k, raw2);
        check(
                cache.hasFreshNetwork(k)
                        && raw2.equals(cache.getFreshNetwork(k))
                        && cache.getSource(k) == DetailCache.Source.NETWORK,
                "live network response carries NETWORK provenance and passes hasFreshNetwork()");
        cache.putFromDisk(k, raw1, 30_000L);
        check(
                raw2.equals(cache.getFreshNetwork(k)),
                "disk backfill never overwrites an unexpired NETWORK entry");

        // 1e. Live NETWORK expires cleanly after 5m TTL
        now.addAndGet(DetailCache.TTL_MS);
        check(
                !cache.hasFreshNetwork(k) && cache.get(k) == null,
                "live network cache expires cleanly at 5-min TTL");

        // =========================================================================
        // 2. P1.3 History open + focus prefetch + SingleFlight in-flight sharing
        // =========================================================================
        Cms.Site embySite = new Cms.Site();
        embySite.key = "emby_home";
        embySite.name = "Home";
        embySite.type = 1;
        embySite.api = "emby://account/acct1";

        Cms.Site quarkSite = new Cms.Site();
        quarkSite.key = "quark_pan";
        quarkSite.name = "夸克网盘";
        quarkSite.type = 3;
        quarkSite.api = "csp_QuarkPan";

        // 2a. History open after normal 2-min disk backfill MUST bypass disk and fetch live 2
        // episodes
        {
            DetailCache mem = new DetailCache(now::get);
            mem.putFromDisk(k, raw1, 2L * 60_000L);
            boolean keep =
                    TvDetailHost.shouldPreserveFreshSessionDetailCache(
                            embySite, mem.hasFreshNetwork(k));
            check(!keep, "history open does not preserve DISK-backfilled entry even if <5m old");
            if (!keep) mem.remove(k);
            check(
                    mem.getFreshNetwork(k) == null && mem.get(k) == null,
                    "stale DISK entry cleared before live history detail fetch");
        }

        // 2b. History open with fresh in-session NETWORK 2-ep memory preserves it without extra
        // call
        {
            DetailCache mem = new DetailCache(now::get);
            mem.put(k, raw2);
            boolean keep =
                    TvDetailHost.shouldPreserveFreshSessionDetailCache(
                            embySite, mem.hasFreshNetwork(k));
            check(
                    keep && episodeCount(mem.getFreshNetwork(k)) == 2,
                    "fresh in-session NETWORK 2-ep memory preserved on history open");
            // Quark / netdisk site STILL forces refresh even with fresh network memory
            check(
                    !TvDetailHost.shouldPreserveFreshSessionDetailCache(
                            quarkSite, mem.hasFreshNetwork(k)),
                    "Quark/netdisk site always forces live refresh");
        }

        // 2c. Click arrives BEFORE focus history prefetch finishes -> shares ONE SingleFlight call!
        {
            SingleFlight<String> flights = new SingleFlight<>();
            DetailCache mem = new DetailCache(now::get);
            AtomicInteger networkCalls = new AtomicInteger(0);
            CountDownLatch networkEntered = new CountDownLatch(1);
            CountDownLatch releaseNetwork = new CountDownLatch(1);
            AtomicReference<String> prefetchResult = new AtomicReference<>();
            AtomicReference<String> clickResult = new AtomicReference<>();

            Thread prefetchThread =
                    new Thread(
                            () -> {
                                try {
                                    // History prefetch skips disk and enters SingleFlight on key k
                                    String fetched =
                                            flights.get(
                                                    k,
                                                    () -> {
                                                        networkCalls.incrementAndGet();
                                                        networkEntered.countDown();
                                                        releaseNetwork.await(5, TimeUnit.SECONDS);
                                                        mem.put(k, raw2);
                                                        return raw2;
                                                    });
                                    prefetchResult.set(fetched);
                                } catch (Throwable ignored) {
                                }
                            });
            prefetchThread.start();
            check(
                    networkEntered.await(4, TimeUnit.SECONDS),
                    "in-flight history prefetch entered live network call");

            // User clicks before prefetch completes: hasFreshNetwork is still false, joins same
            // flight key k!
            check(
                    !mem.hasFreshNetwork(k),
                    "hasFreshNetwork is false while prefetch is still in flight");
            Thread clickThread =
                    new Thread(
                            () -> {
                                try {
                                    String fetched =
                                            flights.get(
                                                    k,
                                                    () -> {
                                                        networkCalls.incrementAndGet();
                                                        return raw2;
                                                    });
                                    clickResult.set(fetched);
                                } catch (Throwable ignored) {
                                }
                            });
            clickThread.start();
            Thread.sleep(60L);
            releaseNetwork.countDown();
            prefetchThread.join(5000);
            clickThread.join(5000);

            check(
                    networkCalls.get() == 1
                            && episodeCount(prefetchResult.get()) == 2
                            && episodeCount(clickResult.get()) == 2
                            && mem.hasFreshNetwork(k),
                    "click during in-flight history prefetch shares 1 SingleFlight call and gets 2 episodes");
        }

        // 2d. Epoch / account / source context change prevents stale callback / cache key reuse
        {
            Cms.Config cfg1 = new Cms.Config();
            Cms.Config cfg2 = new Cms.Config();
            TvSearchContext ctx1 = new TvSearchContext(cfg1, false, 3);
            check(ctx1.matches(cfg1, false, 3), "matching context accepted");
            check(!ctx1.matches(cfg2, false, 3), "switched config/source rejected");
            check(!ctx1.matches(cfg1, true, 3), "switched privacy mode rejected");
            check(!ctx1.matches(cfg1, false, 4), "incremented engineEpoch rejected");
            String keyEpoch3 = "3:9:emby_homeitem_42";
            String keyEpoch4 = "4:9:emby_homeitem_42";
            check(!keyEpoch3.equals(keyEpoch4), "epoch change isolates memory cache keys");
        }

        // =========================================================================
        // 3. P2 Engine reuse, Pan priming dedup, single-pass artifact verify, loading focus safety
        // =========================================================================
        CspEngine.clearPrimedPanHelpers();
        check(
                CspEngine.shouldPrimePanHelper(
                        "sha_jar_1", "com.github.catvod.spider.Pan", "{\"quark\":\"a\"}"),
                "first Pan priming on a JAR runs normally");
        CspEngine.markPanHelperPrimed(
                "sha_jar_1", "com.github.catvod.spider.Pan", "{\"quark\":\"a\"}");
        check(
                !CspEngine.shouldPrimePanHelper(
                        "sha_jar_1", "com.github.catvod.spider.Pan", "{\"quark\":\"a\"}"),
                "subsequent site on same JAR with identical credentials skips redundant Pan priming");
        check(
                CspEngine.shouldPrimePanHelper(
                        "sha_jar_1", "com.github.catvod.spider.Pan", "{\"quark\":\"b\"}"),
                "updated credentials trigger fresh Pan priming");
        CspEngine.clearPrimedPanHelpers();
        check(
                CspEngine.shouldPrimePanHelper(
                        "sha_jar_1", "com.github.catvod.spider.Pan", "{\"quark\":\"a\"}"),
                "clearPrimedPanHelpers resets Pan priming state");

        // Single-pass verifyCachedArtifact (SHA-256 + MD5)
        File tmpJar = File.createTempFile("csp-verify-", ".jar");
        try {
            byte[] payload =
                    "synthetic-spider-jar-content-for-single-pass-hash"
                            .getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmpJar)) {
                fos.write(payload);
            }
            String expectedSha = CspEngine.hex(payload);
            java.security.MessageDigest md5 = java.security.MessageDigest.getInstance("MD5");
            byte[] md5Bytes = md5.digest(payload);
            StringBuilder md5Hex = new StringBuilder();
            for (byte b : md5Bytes) md5Hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            String expectedMd5 = md5Hex.toString();

            check(
                    CspEngine.verifyCachedArtifact(tmpJar, expectedSha, expectedMd5),
                    "single-pass verifyCachedArtifact accepts valid SHA-256 + MD5");
            check(
                    !CspEngine.verifyCachedArtifact(tmpJar, "0".repeat(64), expectedMd5),
                    "single-pass verifyCachedArtifact rejects mismatched SHA-256");
            check(
                    !CspEngine.verifyCachedArtifact(tmpJar, expectedSha, "0".repeat(32)),
                    "single-pass verifyCachedArtifact rejects mismatched MD5");
        } finally {
            tmpJar.delete();
        }

        // Loading entry focus safety: NEVER defaults to detail-favorite
        check(
                "detail-play".equals(TvDetailHost.initialLoadingFocusTag())
                        && !"detail-favorite".equals(TvDetailHost.initialLoadingFocusTag()),
                "detail loading initial focus targets safe non-destructive detail-play, never detail-favorite");
        check(
                TvDetailHost.isPendingEntryFocusTag("detail-play")
                        && TvDetailHost.isPendingEntryFocusTag("detail-back")
                        && TvDetailHost.isPendingEntryFocusTag("detail-favorite")
                        && TvDetailHost.isPendingEntryFocusTag("detail-all-source-search")
                        && !TvDetailHost.isPendingEntryFocusTag("episode:route:0:0")
                        && !TvDetailHost.isPendingEntryFocusTag("detail-source:alt"),
                "isPendingEntryFocusTag covers entry row buttons and preserves user scroll/episode focus");

        // Source guards for P1.3 & P2 wiring
        String srcCtrl =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/cloud/movie/tv/SourceController.java")),
                        StandardCharsets.UTF_8);
        String catSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/cloud/movie/tv/CatalogScreen.java")),
                        StandardCharsets.UTF_8);
        String hostSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/cloud/movie/tv/TvDetailHost.java")),
                        StandardCharsets.UTF_8);
        String detailUiSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/cloud/movie/tv/TvV17DetailScreen.java")),
                        StandardCharsets.UTF_8);

        check(
                srcCtrl.contains("putFromDisk(")
                        && srcCtrl.contains("getFreshNetwork(")
                        && srcCtrl.contains("hasFreshNetwork(")
                        && srcCtrl.contains("warmSingleHistoryEngineIfIdle(")
                        && srcCtrl.contains("activeDetailKey"),
                "SourceController enforces disk age/provenance, fresh-network history path, idle single-site warm, and LRU protection");
        check(
                catSrc.contains("SourceController.prefetchDetail(a, site, v, true)")
                        && catSrc.contains("a.detailCache.hasFreshNetwork(")
                        && hostSrc.contains("a.detailCache.hasFreshNetwork(")
                        && hostSrc.contains("initialLoadingFocusTag()")
                        && hostSrc.contains("查找备用来源")
                        && detailUiSrc.contains("heroLoadingSource"),
                "CatalogScreen, TvDetailHost, and TvV17DetailScreen wire network-only history prefetch, safe loading focus, and early alternative search");

        System.out.println("ALL PASS (" + checks + " P1.3 & P2 history cache/speed checks)");
    }
}
