// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/**
 * Executable pure-JVM regression & adversarial checks covering all 5 Android TV fixes:
 * 1. Custom search group management & strict group-scoped search
 * 2. PanSearch netdisk cookie sync across all cloud drives
 * 3. PanSearch obfuscated (homophone / symbol / initials) title artistic ClearLogo resolution
 * 4. Personal netdisk HTTP 412 recovery, Set-Cookie __puus capture & multi-domain cookie routing
 * 5. MPV black-screen surface-first load ordering & progressive stall self-recovery
 */
public final class TvFiveIssuesRegressionChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readTvSrc(String fileName) throws Exception {
        return new String(
                Files.readAllBytes(
                        Paths.get("android-tv/src/main/java/com/pilipala/marcomovie/" + fileName)),
                StandardCharsets.UTF_8);
    }

    private static Cms.Site mkSite(String key, String name, String api, String group) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = api;
        s.group = group;
        s.searchable = true;
        return s;
    }

    public static void main(String[] args) throws Exception {
        testIssue1SearchGroupStoreAndFiltering();
        testIssue2PanSearchCookieSyncAllDrives();
        testIssue3ObfuscatedTitleArtisticLogoMatching();
        testIssue4Netdisk412RecoveryAndCookieDomains();
        testIssue5MpvBlackScreenAndStallRecovery();
        System.out.println("{\"ok\":true,\"checks\":" + passed + "}");
    }

    private static void testIssue1SearchGroupStoreAndFiltering() throws Exception {
        Path tmp = Files.createTempDirectory("tv-search-groups-test-");
        File dir = tmp.toFile();
        try {
            Cms.Site s1 = mkSite("wogg::11aa22bb", "玩偶哥哥", "csp_WoGGGuard", "订阅A");
            Cms.Site s2 = mkSite("feifan::11aa22bb", "非凡资源", "https://ff.example/api", "订阅A");
            Cms.Site s3 = mkSite("guoman::cc33dd44", "国漫站", "https://gm.example/api", "订阅B");
            List<Cms.Site> all = Arrays.asList(s1, s2, s3);

            // CRUD lifecycle
            TvSearchGroupStore.SearchGroup g1 =
                    TvSearchGroupStore.createGroup(
                            dir, "主力4K", Arrays.asList("wogg::11aa22bb", "guoman::cc33dd44"));
            check(g1 != null && "主力4K".equals(g1.name), "Issue #1: create custom search group");
            check(
                    TvSearchGroupStore.createGroup(dir, "主力4K", Collections.emptyList()) == null,
                    "Issue #1: reject duplicate search group name");

            TvSearchGroupStore.SearchGroup g2 =
                    TvSearchGroupStore.createGroup(dir, "空分组", Collections.emptyList());
            check(g2 != null, "Issue #1: create second search group");

            check(
                    TvSearchGroupStore.setActiveScope(dir, g1.scopeToken())
                            && g1.scopeToken().equals(TvSearchGroupStore.activeScope(dir)),
                    "Issue #1: persist active search group scope");

            TvSearchGroupStore.State reloaded = TvSearchGroupStore.load(dir);
            List<Cms.Site> filtered =
                    TvSearchGroupStore.filterSitesByScope(reloaded, all, g1.scopeToken());
            check(
                    filtered.size() == 2
                            && "wogg::11aa22bb".equals(filtered.get(0).key)
                            && "guoman::cc33dd44".equals(filtered.get(1).key),
                    "Issue #1: custom group strictly filters to selected site lines across subscriptions");

            // Empty custom group MUST NOT silently fall back to all sites
            List<Cms.Site> emptyFiltered =
                    TvSearchGroupStore.filterSitesByScope(reloaded, all, g2.scopeToken());
            check(
                    emptyFiltered.isEmpty(),
                    "Issue #1: empty custom group strictly returns 0 sites instead of falling back to all");

            // Re-import resilience: subscription subId changed from 11aa22bb -> 99ee88ff
            Cms.Site reimportedS1 = mkSite("wogg::99ee88ff", "玩偶哥哥", "csp_WoGGGuard", "订阅A");
            reimportedS1.originalKey = "wogg";
            List<Cms.Site> reimportedAll = Arrays.asList(reimportedS1, s2);
            List<Cms.Site> matchedAfterReimport =
                    TvSearchGroupStore.filterSitesByScope(reloaded, reimportedAll, g1.scopeToken());
            check(
                    matchedAfterReimport.size() == 1
                            && "wogg::99ee88ff".equals(matchedAfterReimport.get(0).key),
                    "Issue #1: raw-key fallback preserves group match when subscription subId changes");

            // Rename, move, export/import, delete
            check(
                    TvSearchGroupStore.renameGroup(dir, g1.id, "影院4K")
                            && "影院4K".equals(TvSearchGroupStore.load(dir).findById(g1.id).name),
                    "Issue #1: rename custom search group");
            check(
                    TvSearchGroupStore.moveGroup(dir, g2.id, -1)
                            && g2.id.equals(TvSearchGroupStore.load(dir).groups.get(0).id),
                    "Issue #1: reorder custom search groups");

            JSONObject exported = TvSearchGroupStore.exportJson(dir);
            Path tmp2 = Files.createTempDirectory("tv-search-groups-restore-");
            check(
                    exported != null
                            && TvSearchGroupStore.importJson(tmp2.toFile(), exported)
                            && TvSearchGroupStore.load(tmp2.toFile()).groups.size() == 2
                            && g1.scopeToken()
                                    .equals(TvSearchGroupStore.activeScope(tmp2.toFile())),
                    "Issue #1: backup export & import round-trips custom search groups and active scope");

            check(
                    TvSearchGroupStore.deleteGroup(dir, g1.id)
                            && TvSearchGroupStore.activeScope(dir).isEmpty(),
                    "Issue #1: deleting active custom group resets activeScope cleanly");

            // Wiring checks
            String gsSrc = readTvSrc("GlobalSearchScreen.java");
            String spSrc = readTvSrc("SourcePicker.java");
            String setSrc = readTvSrc("SettingsScreen.java");
            String regSrc = readTvSrc("TvSettingsRegistry.java");
            String srvSrc = readTvSrc("TvRemoteConfigServer.java");
            String htmlSrc = readTvSrc("TvRemoteConsoleHtml.java");
            String dlgSrc = readTvSrc("TvSearchGroupDialog.java");
            String rmtDlgSrc = readTvSrc("TvRemoteConfigDialog.java");
            check(
                    gsSrc.contains("TvSearchGroupStore.activeScope(")
                            && gsSrc.contains("filterSitesByScope(")
                            && gsSrc.contains("TvSearchGroupDialog.show(")
                            && gsSrc.contains("onSearchGroupsChanged(")
                            && !dlgSrc.contains("GlobalSearchScreen.invalidateContext(")
                            && dlgSrc.contains("GlobalSearchScreen.onSearchGroupsChanged(")
                            && !rmtDlgSrc.contains("GlobalSearchScreen::invalidateContext")
                            && rmtDlgSrc.contains("GlobalSearchScreen::onSearchGroupsChanged")
                            && spSrc.contains("source-search-groups")
                            && setSrc.contains("settings-search-groups")
                            && regSrc.contains("settings-search-groups")
                            && srvSrc.contains("handleGroupsAction(")
                            && htmlSrc.contains("createSearchGroup()"),
                    "Issue #1: TV search, SourcePicker, Settings, Registry, live group refresh, and QR Web Console are all wired");
        } finally {
            deleteRec(dir);
        }
    }

    private static void testIssue2PanSearchCookieSyncAllDrives() throws Exception {
        // Auto-grant scope: managed PanSearch + push_agent + extracted pan-search, NOT arbitrary
        // Guard
        Cms.Site panSou = mkSite("pansou:1", "PanSou", "pansou://1", "盘搜");
        Cms.Site pushGuard = mkSite("push_agent", "推送", "csp_PushGuard", "默认");
        Cms.Site ypanSo = mkSite("ypanso", "云盘搜", "csp_YpansoGuard", "盘搜");
        Cms.Site regularGuard = mkSite("wogg", "玩偶", "csp_FakeGuard", "默认");
        check(
                NetdiskCookieSync.isPanAutoGrantSite(panSou)
                        && NetdiskCookieSync.isPanAutoGrantSite(pushGuard)
                        && NetdiskCookieSync.isPanAutoGrantSite(ypanSo)
                        && !NetdiskCookieSync.isPanAutoGrantSite(regularGuard),
                "Issue #2: PanSearch & push_agent auto-read vault while arbitrary third-party Guard stays gated");

        // Canonical drive key normalization
        check(
                "ali".equals(PanSearchHub.canonicalVaultDriveKey("aliyun"))
                        && "189".equals(PanSearchHub.canonicalVaultDriveKey("tianyi"))
                        && "thunder".equals(PanSearchHub.canonicalVaultDriveKey("xunlei"))
                        && "139".equals(PanSearchHub.canonicalVaultDriveKey("yidong"))
                        && "uc".equals(PanSearchHub.canonicalVaultDriveKey("uc")),
                "Issue #2: PanSearchHub canonicalVaultDriveKey normalizes all drive aliases");

        // Empty-ext push_agent & pan-search Guard receive Cloud-drive injection
        Map<String, String> vault = new LinkedHashMap<>();
        vault.put("quark", "__pus=qk1234567890; __puus=qk_sess_123456");
        vault.put("uc", "__pus=uc1234567890; __puus=uc_sess_123456");
        vault.put("baidu", "BDUSS=bduss_valid_token_value_12345678901234567890");
        vault.put("ali", "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4");
        vault.put("115", "UID=123456_A1_1700000000; CID=abcdef123456; SEID=998877665544332211");
        vault.put("189", "COOKIE_LOGIN_USER=tianyi_cookie_value_1234567890");
        vault.put("123", "token=pan123_cookie_value_1234567890");
        vault.put("thunder", "sessionid=xunlei_cookie_value_1234567890");
        vault.put("pikpak", "token=pikpak_cookie_value_1234567890");

        Object pushExt =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        null, "推送", "csp_PushGuard", vault, 9978);
        Object panExt =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        "", "盘搜", "csp_PanSouGuard", vault, 9978);
        check(
                pushExt != null
                        && pushExt.toString().contains("/file/TV/cloud-drive.json")
                        && panExt != null
                        && panExt.toString().contains("/file/TV/cloud-drive.json"),
                "Issue #2: empty-ext csp_PushGuard & csp_PanSouGuard receive Cloud-drive injection");

        // DuoDuo pan cache mirroring covers ALL drives (not just quark/uc/baidu-with-stoken)
        Path panTmp = Files.createTempDirectory("tv-pan-mirror-test-");
        try {
            int written =
                    NetdiskCookieSync.mirrorVaultToPanDirs(
                            vault, Collections.singletonList(panTmp.toFile()));
            check(
                    written >= 8
                            && new File(panTmp.toFile(), ".quark").isFile()
                            && new File(panTmp.toFile(), ".uc").isFile()
                            && new File(panTmp.toFile(), ".baidu").isFile()
                            && new File(panTmp.toFile(), ".ali").isFile()
                            && new File(panTmp.toFile(), ".115").isFile()
                            && new File(panTmp.toFile(), ".tianyi").isFile()
                            && new File(panTmp.toFile(), ".p123").isFile()
                            && new File(panTmp.toFile(), ".xunlei").isFile()
                            && new File(panTmp.toFile(), ".pikpak").isFile(),
                    "Issue #2: mirrorVaultToPanDirs syncs all 9 cloud drives (including ali/115/baidu-BDUSS/cookie-based 189/123/thunder/pikpak)");
        } finally {
            deleteRec(panTmp.toFile());
        }

        // Source wiring verification
        String hubSrc = readTvSrc("PanSearchHub.java");
        String cspSrc = readTvSrc("CspEngine.java");
        String qrSrc = readTvSrc("NetdiskQrBubble.java");
        String syncSrc = readTvSrc("NetdiskCookieSync.java");
        check(
                hubSrc.contains("collectUcShareVideosRecursive(")
                        && hubSrc.contains("TvCloudShareResolver.refreshedUcCookie(")
                        && hubSrc.contains("h.put(\"Origin\", \"https://drive.uc.cn\")")
                        && cspSrc.contains("suppressDrive")
                        && qrSrc.contains("NetdiskCookieSync.mirrorVaultToRuntimeCachesAsync(")
                        && syncSrc.contains("rotateDirectDriveCredential(")
                        && syncSrc.contains("ensureVaultMirrorsForPanSearch("),
                "Issue #2: UC recursive expansion, multi-drive QR suppression, Ali in-place rotation, and instant QR mirroring wired");
    }

    private static void testIssue3ObfuscatedTitleArtisticLogoMatching() throws Exception {
        // 1. Symbol / emoji / separator de-obfuscation
        check(
                "庆余年".equals(TvTitleNormalizer.normalizeTitleForBackdrop("🔥庆🌟余🌟年【4K】"))
                        && "云初令"
                                .equals(
                                        TvTitleNormalizer.normalizeTitleForBackdrop(
                                                "✔️云初令（2026)【4K】24集全❤️"))
                        && "庆余年".equals(TvTitleNormalizer.normalizeTitleForBackdrop("庆*余*年"))
                        && "庆余年".equals(TvTitleNormalizer.normalizeTitleForBackdrop("庆·余·年"))
                        && "庆余年".equals(TvTitleNormalizer.normalizeTitleForBackdrop("庆_余_年"))
                        && "庆余年".equals(TvTitleNormalizer.normalizeTitleForBackdrop("庆 余 年"))
                        && "狂飙".equals(TvTitleNormalizer.normalizeTitleForBackdrop("狂 飙"))
                        && "哈利·波特".equals(TvTitleNormalizer.normalizeTitleForBackdrop("哈利·波特"))
                        && "庆余年 第二季"
                                .equals(
                                        TvTitleNormalizer.normalizeTitleForBackdrop(
                                                "【4K臻彩】庆余年 第二季 2024 HDR10+ 更新至36集"))
                        && "FROM 第二季"
                                .equals(TvTitleNormalizer.normalizeTitleForBackdrop("FROM 第二季")),
                "Issue #3: symbol/emoji/mismatched-bracket/CJK-split de-obfuscation cleans obfuscated names while preserving legitimate titles");

        check(
                "QYN".equals(TvTitleNormalizer.compactPunctuatedInitials("Q.Y.N"))
                        && TvTitleNormalizer.isLikelyObfuscatedInitials("Q.Y.N")
                        && TvTitleNormalizer.isLikelyObfuscatedInitials("qyn2")
                        && !TvTitleNormalizer.isLikelyObfuscatedInitials("FROM")
                        && TvTitleNormalizer.isGenericPanPlaceholderTitle("夸克网盘资源 4K全集")
                        && TvTitleNormalizer.isGenericPanPlaceholderTitle(
                                "https://pan.baidu.com/s/1SyntheticShareFixture01?pwd=abcd"),
                "Issue #3: initials & generic/URL placeholder detectors classify PanSearch obfuscations accurately");

        // Push-expanded URL vod_name must NEVER overwrite real listing title
        Cms.Video pushTarget = new Cms.Video();
        pushTarget.title = "https://pan.baidu.com/s/1SyntheticShareFixture01?pwd=abcd";
        Cms.Video listingOrig = new Cms.Video();
        listingOrig.title = "✔️云初令（2026)【4K】24集全❤️";
        listingOrig.searchQuery = "云初令";
        TvDetailHost.mergeListingFallback(pushTarget, listingOrig);
        check(
                "✔️云初令（2026)【4K】24集全❤️".equals(pushTarget.title)
                        && "云初令".equals(pushTarget.searchQuery),
                "Issue #3: raw share URL returned by push_agent never overwrites real listing title or drops searchQuery");

        check(
                "庆余年"
                                .equals(
                                        TvTitleNormalizer.extractTitleHintFromEpisodeName(
                                                "庆余年.S02E01.2160p.HEVC.mkv"))
                        && "Joy of Life"
                                .equals(
                                        TvTitleNormalizer.extractTitleHintFromEpisodeName(
                                                "Joy.of.Life.S02E01.2160p.mkv"))
                        && TvTitleNormalizer.extractTitleHintFromEpisodeName("第01集.mp4").isEmpty(),
                "Issue #3: episode filename extractor pulls clean series titles and skips bare episode tags");

        // 2. Real bundled PhoneticSearchIndex homophone & initials matching
        try (InputStream chars =
                        new FileInputStream(
                                "android-tv/src/main/assets/search/pinyin-characters.tsv");
                InputStream phrases =
                        new FileInputStream(
                                "android-tv/src/main/assets/search/pinyin-phrases.dict.yaml");
                InputStream titles =
                        new FileInputStream(
                                "android-tv/src/main/assets/search/title-phrases.txt")) {
            PhoneticSearchIndex idx = new PhoneticSearchIndex(chars, phrases, titles);

            check(
                    TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "青鱼年", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "清余年", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "狂标", "狂飙")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(
                                    idx, "糖朝鬼事录", "唐朝诡事录")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "长相丝", "长相思")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "山体", "三体")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "Q.Y.N", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(
                                    idx, "XXZJCF", "现在就出发第四季")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "qyn2", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(
                                    idx, "qingyunian", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "庆Y年", "庆余年")
                            && TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "网盘资源", "庆余年")
                            && !TvTitleNormalizer.isPhoneticallyCompatibleTitle(idx, "繁花", "庆余年"),
                    "Issue #3: PhoneticSearchIndex matches homophones/initials/pinyin/mixed/generic and rejects unrelated works");

            // Dictionary reverse resolution without searchQuery
            check(
                    "庆余年".equals(TvTitleNormalizer.resolveObfuscatedTitle(idx, "青鱼年"))
                            && "唐朝诡事录"
                                    .equals(TvTitleNormalizer.resolveObfuscatedTitle(idx, "糖朝鬼事录"))
                            && "庆余年".equals(TvTitleNormalizer.resolveObfuscatedTitle(idx, "Q.Y.N"))
                            && "庆余年"
                                    .equals(
                                            TvTitleNormalizer.resolveObfuscatedTitle(
                                                    idx, "qingyunian"))
                            && TvTitleNormalizer.resolveObfuscatedTitle(idx, "FROM").isEmpty()
                            && TvTitleNormalizer.resolveObfuscatedTitle(idx, "庆余年").isEmpty(),
                    "Issue #3: dictionary reverse lookup resolves homophones & initials when no searchQuery exists");

            // End-to-end candidate ordering
            Cms.Video obfuscated = new Cms.Video();
            obfuscated.title = "【4K】Q.Y.N 全集";
            obfuscated.searchQuery = "庆余年";
            List<String> cands =
                    TvTitleNormalizer.resolveArtworkCandidateTitles(
                            idx, obfuscated, obfuscated.title, null, "");
            check(
                    !cands.isEmpty() && "庆余年".equals(cands.get(0)),
                    "Issue #3: verified searchQuery is promoted to index 0 ahead of obfuscated initials");

            Cms.Video unrelated = new Cms.Video();
            unrelated.title = "繁花";
            unrelated.searchQuery = "庆余年";
            List<String> unrelatedCands =
                    TvTitleNormalizer.resolveArtworkCandidateTitles(
                            idx, unrelated, unrelated.title, null, "");
            check(
                    !unrelatedCands.isEmpty()
                            && "繁花".equals(unrelatedCands.get(0))
                            && !unrelatedCands.contains("庆余年"),
                    "Issue #3: unrelated searchQuery never hijacks a distinct real drama title");
        }
    }

    private static void testIssue4Netdisk412RecoveryAndCookieDomains() throws Exception {
        // Multi-domain cookie allowlist
        check(
                TvCloudShareResolver.isCookieDomainAllowed("yqall02.baidupcs.com", ".baidu.com")
                        && TvCloudShareResolver.isCookieDomainAllowed("pan.baidu.com", "baidu.com")
                        && TvCloudShareResolver.isCookieDomainAllowed(
                                "cdnfhnfile.115cdn.net", ".115.com")
                        && TvCloudShareResolver.isCookieDomainAllowed("dl-pc.quark.cn", ".quark.cn")
                        && TvCloudShareResolver.isCookieDomainAllowed("dl.ucweb.com", ".uc.cn")
                        && !TvCloudShareResolver.isCookieDomainAllowed(
                                "evil.example.com", ".quark.cn"),
                "Issue #4: multi-domain cookie routing preserves Cookie across baidupcs.com & 115cdn.net redirects");

        check(
                TvCloudShareResolver.shouldInvalidateCachedUrlForStatus(412)
                        && !TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://drive-pc.quark.cn/a.mkv")
                                .isEmpty()
                        && !TvCloudShareResolver.defaultMediaUaForUrl("https://drive.uc.cn/a.mkv")
                                .isEmpty()
                        && TvCloudShareResolver.defaultMediaUaForUrl(
                                        "https://media.example.invalid/a.mkv")
                                .isEmpty(),
                "Issue #4: 412 invalidates cached URL and Quark/UC fallback UAs are resolved cleanly");

        check(
                PlaybackFailure.message(2004, 412).contains("412"),
                "Issue #4: PlaybackFailure surfaces explicit actionable HTTP 412 message");

        // Live local HttpServer verifying transparent 412 -> LeaseRefresher -> fresh __puus
        // recovery
        final byte[] payload =
                "MARCO_412_RECOVERED_STREAM_PAYLOAD_0123456789".getBytes(StandardCharsets.UTF_8);
        final AtomicInteger oldHits = new AtomicInteger(0);
        final AtomicInteger freshHits = new AtomicInteger(0);
        final AtomicInteger refreshCalls = new AtomicInteger(0);
        final String[] seenFreshCookie = {""};

        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;
        server.createContext(
                "/old-stream",
                ex -> {
                    oldHits.incrementAndGet();
                    byte[] body = "Precondition Failed".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(412, body.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                });
        server.createContext(
                "/fresh-stream",
                ex -> {
                    freshHits.incrementAndGet();
                    String ck = ex.getRequestHeaders().getFirst("Cookie");
                    if (ck != null) seenFreshCookie[0] = ck;
                    ex.getResponseHeaders().add("Content-Type", "video/mp4");
                    ex.sendResponseHeaders(200, payload.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(payload);
                    }
                });
        server.start();
        try {
            Map<String, String> staleHeaders = new LinkedHashMap<>();
            staleHeaders.put("Cookie", "__pus=valid; __puus=stale_expired");
            staleHeaders.put("User-Agent", TvCloudShareResolver.QUARK_UA);

            String proxyUrl =
                    TvCloudShareResolver.registerLease(
                            baseUrl + "/old-stream",
                            staleHeaders,
                            "127.0.0.1",
                            () -> true,
                            () -> {
                                refreshCalls.incrementAndGet();
                                Map<String, String> freshHeaders = new LinkedHashMap<>();
                                freshHeaders.put(
                                        "Cookie", "__pus=valid; __puus=fresh_from_download");
                                freshHeaders.put("User-Agent", TvCloudShareResolver.QUARK_UA);
                                return new TvCloudShareResolver.RefreshedLease(
                                        baseUrl + "/fresh-stream", freshHeaders);
                            });
            String leaseId = proxyUrl.substring(proxyUrl.indexOf("lease=") + 6);
            Object[] resp = TvCloudShareResolver.resolveLease(leaseId, Collections.emptyMap());
            check(
                    resp != null && ((Integer) resp[0]) == 200,
                    "Issue #4: TvCloudShareResolver transparently recovers HTTP 412 via LeaseRefresher");
            byte[] got;
            try (InputStream in = (InputStream) resp[2];
                    ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[128];
                int n;
                while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
                got = bos.toByteArray();
            }
            check(
                    Arrays.equals(payload, got)
                            && oldHits.get() == 1
                            && refreshCalls.get() == 1
                            && freshHits.get() == 1
                            && seenFreshCookie[0].contains("__puus=fresh_from_download"),
                    "Issue #4: recovered stream sends refreshed __puus cookie and streams 100% exact bytes");
        } finally {
            server.stop(0);
            TvCloudShareResolver.clearAllLeases();
        }
    }

    private static void testIssue5MpvBlackScreenAndStallRecovery() throws Exception {
        // 1. Strict VO name validation (empty string & "null" must NEVER count as configured VO)
        check(
                MpvPlayer.isValidActiveVoName("gpu")
                        && MpvPlayer.isValidActiveVoName("gpu-next")
                        && !MpvPlayer.isValidActiveVoName("")
                        && !MpvPlayer.isValidActiveVoName(null)
                        && !MpvPlayer.isValidActiveVoName("null"),
                "Issue #5: empty or null current-vo never triggers false-positive voConfigured=true");

        // 2. Native log detector catches aimagereader / EGL / timeout stalls
        check(
                MpvPlayer.isHwdecDirectFailureLog("vo/gpu/hwdec", "hwdec_aimagereader: failed")
                        && MpvPlayer.isHwdecDirectFailureLog(
                                "ffmpeg", "Mapping hardware decoded surface failed")
                        && MpvPlayer.isHwdecDirectFailureLog("vd", "Waiting for frame timed out!")
                        && !MpvPlayer.isHwdecDirectFailureLog("cplayer", "Playing: test.mkv"),
                "Issue #5: MPV log observer classifies direct mediacodec/EGL stalls accurately");

        // 3. Progressive stall recovery state machine
        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                true,
                                true,
                                false,
                                false,
                                0,
                                10_000L,
                                "mediacodec",
                                false)
                        == MpvPlayer.StallRecoveryAction.NONE,
                "Issue #5: confirmed advancing playback never triggers stall recovery");

        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                true,
                                false,
                                false,
                                false,
                                0,
                                3600L,
                                "mediacodec,mediacodec-copy",
                                false)
                        == MpvPlayer.StallRecoveryAction.DOWNGRADE_TO_MEDIACODEC_COPY,
                "Issue #5: Stage 0 -> Stage 1 downgrades stalled direct mediacodec to mediacodec-copy");

        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                true,
                                false,
                                true,
                                false,
                                0,
                                500L,
                                "mediacodec",
                                false)
                        == MpvPlayer.StallRecoveryAction.DOWNGRADE_TO_MEDIACODEC_COPY,
                "Issue #5: immediate aimagereader failure log fast-tracks Stage 1 downgrade");

        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                true,
                                false,
                                false,
                                false,
                                1,
                                4100L,
                                "mediacodec-copy",
                                false)
                        == MpvPlayer.StallRecoveryAction.DOWNGRADE_TO_SW_AND_AUDIO_SAFE,
                "Issue #5: Stage 1 -> Stage 2 downgrades to software decode + audio-safe clock");

        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true, true, true, false, false, false, true, true, false, false,
                                false, 2, 4600L, "no", false)
                        == MpvPlayer.StallRecoveryAction.FALLBACK_ENGINE,
                "Issue #5: Stage 2 -> Stage 3 falls back to Media3 when MPV cannot render frames");

        check(
                MpvPlayer.evaluatePlaybackStallAction(
                                true, true, true, false, false, false, true, true, false, false,
                                false, 2, 10_000L, "no", true)
                        == MpvPlayer.StallRecoveryAction.NONE,
                "Issue #5: DV5 forced tone-map stays on MPV rather than looping back to green Media3");

        // 4. Source wiring verification
        String mpvSrc = readTvSrc("MpvPlayer.java");
        String pcSrc = readTvSrc("PlaybackController.java");
        String voSrc = readTvSrc("VideoOutput.java");
        check(
                mpvSrc.contains("deferredLoadTask")
                        && mpvSrc.contains("MPVLib.setOptionString(\"gpu-api\", \"opengl\")")
                        && mpvSrc.contains(
                                "MPVLib.setOptionString(\"cache-pause-initial\", \"no\")")
                        && mpvSrc.contains("MPVLib.setPropertyString(\"force-window\", \"yes\")")
                        && mpvSrc.contains("MPVLib.addLogObserver(logObserver)")
                        && mpvSrc.contains("MPVLib.removeLogObserver(logObserver)")
                        && pcSrc.contains("checkAndRecoverPlaybackStall(")
                        && pcSrc.contains("explicitMpvSelected")
                        && voSrc.contains(
                                "if (listener != null && w > 0 && h > 0) listener.resized(w, h);"),
                "Issue #5: MPV surface-first loadfile, log observer, explicit MPV SurfaceView, and stall watchdog wired");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRec(c);
            }
        }
        f.delete();
    }
}
