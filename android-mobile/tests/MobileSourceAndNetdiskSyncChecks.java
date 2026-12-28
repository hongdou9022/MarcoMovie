package com.pilipala.marcomovie;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite covering:
 * 1. Multi-repo sub-depot single/batch deletion, persistence across sub-depot switches, and restore.
 * 2. Source route/site deletion, persistence, restore, and MobileSettingsScreen / Index wiring.
 * 3. Mobile Netdisk -> Source Config Center sync (Wex/AiWex prefs, default SharedPreferences
 *    unblocking, ObservingSharedPreferences, DuoDuo Pan cache, PG cache files, Cloud-drive JSON,
 *    and CspEngine pure-DEX loader eviction).
 */
public final class MobileSourceAndNetdiskSyncChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readUtf8(Path root, String rel) throws IOException {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        Path root = args.length > 0 ? Paths.get(args[0]) : Paths.get(".").toAbsolutePath();

        // -----------------------------------------------------------------
        // 1. Multi-repo sub-depot deletion, stability & restore
        // -----------------------------------------------------------------
        Cms.Config repoA = new Cms.Config();
        repoA.warehouse = "https://warehouse.example/multi.json";
        repoA.origin = "https://warehouse.example/sub_a.json";
        repoA.depots =
                new JSONArray()
                        .put(
                                new JSONObject()
                                        .put("name", "主线子仓A")
                                        .put("url", "https://warehouse.example/sub_a.json"))
                        .put(
                                new JSONObject()
                                        .put("name", "备用子仓B")
                                        .put("url", "https://warehouse.example/sub_b.json"))
                        .put(
                                new JSONObject()
                                        .put("name", "失效子仓C")
                                        .put("url", "https://warehouse.example/sub_c.json"));

        Cms.Config repoB = new Cms.Config();
        repoB.warehouse = "https://warehouse.example/multi.json";
        repoB.origin = "https://warehouse.example/sub_b.json";
        repoB.depots = new JSONArray(repoA.depots.toString());

        String keyA = SourcePicker.depotProfileKey(repoA, repoA.origin);
        String keyB = SourcePicker.depotProfileKey(repoB, repoB.origin);
        check(
                keyA.equals(keyB) && keyA.contains("https://warehouse.example/multi.json"),
                "depotProfileKey stays identical across sub-depot switches inside the same multi-repo");

        JSONObject savedDepots = new JSONObject();
        int added =
                SourcePicker.recordRemovedDepots(
                        savedDepots,
                        Arrays.asList(
                                repoA.depots.getJSONObject(1),
                                repoA.depots.getJSONObject(2),
                                repoA.depots.getJSONObject(2)));
        check(
                added == 2 && SourcePicker.listRemovedDepots(savedDepots).size() == 2,
                "recordRemovedDepots records batch deletions and deduplicates entries");

        SourcePicker.applyDepotEditsToConfig(repoA, savedDepots);
        SourcePicker.applyDepotEditsToConfig(repoB, savedDepots);
        check(
                repoA.depots.length() == 1
                        && "https://warehouse.example/sub_a.json"
                                .equals(repoA.depots.getJSONObject(0).getString("url"))
                        && repoB.depots.length() == 1,
                "applyDepotEditsToConfig strips deleted sub-depots consistently across sub-depot switches");

        boolean restoredOne =
                SourcePicker.restoreRemovedDepot(
                        savedDepots, "https://warehouse.example/sub_b.json");
        check(
                restoredOne && SourcePicker.listRemovedDepots(savedDepots).size() == 1,
                "restoreRemovedDepot restores a single sub-depot while keeping remaining deletions hidden");

        boolean restoredAll = SourcePicker.restoreRemovedDepot(savedDepots, null);
        check(
                restoredAll && SourcePicker.listRemovedDepots(savedDepots).isEmpty(),
                "restoreRemovedDepot(null) restores all deleted sub-depots cleanly");

        // -----------------------------------------------------------------
        // 2. Source route/site deletion & MobileSettings wiring
        // -----------------------------------------------------------------
        Cms.Config srcCfg =
                Cms.parseConfig(
                        "{\"sites\":["
                                + "{\"key\":\"s1\",\"name\":\"线路一\",\"type\":1,\"api\":\"https://src.example/1\"},"
                                + "{\"key\":\"s2\",\"name\":\"线路二\",\"type\":1,\"api\":\"https://src.example/2\"},"
                                + "{\"key\":\"s3\",\"name\":\"线路三\",\"type\":1,\"api\":\"https://src.example/3\"}"
                                + "]}",
                        "https://src.example/cfg.json");
        JSONObject siteSaved =
                new JSONObject().put("removed", new JSONArray().put(srcCfg.sites.get(1).siteId()));
        SourcePicker.applyEditsToConfig(srcCfg, siteSaved);
        check(
                srcCfg.sites.size() == 2
                        && "s1".equals(srcCfg.sites.get(0).key)
                        && "s3".equals(srcCfg.sites.get(1).key),
                "SourcePicker.applyEditsToConfig removes deleted source routes deterministically");

        String settingsSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/MobileSettingsScreen.java");
        String pickerSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/SourcePicker.java");
        boolean indexedManageSources = false;
        for (MobileSettingsIndex.Entry e : MobileSettingsIndex.all()) {
            if ("ms-manage-sources".equals(e.key)) {
                indexedManageSources = true;
                break;
            }
        }
        check(
                indexedManageSources
                        && settingsSrc.contains("\"ms-manage-sources\"")
                        && settingsSrc.contains("片源与线路管理")
                        && pickerSrc.contains("removeDepotsInPlace(")
                        && pickerSrc.contains("showMobileRestoreRemovedDepotsSheet(")
                        && pickerSrc.contains("恢复已删子仓"),
                "MobileSettingsScreen, MobileSettingsIndex, and SourcePicker wire dedicated route & sub-depot deletion/restore UI");

        // -----------------------------------------------------------------
        // 3. Mobile Netdisk -> Source Config Center Sync Fixes (TV 0.7.22 parity)
        // -----------------------------------------------------------------
        check(
                !NetdiskCookieSync.isExcludedAppPrefName("com.pilipala.marcomovie_preferences.xml")
                        && !NetdiskCookieSync.isExcludedAppPrefName(
                                "com.pilipala.marcomovie_preferences")
                        && !NetdiskCookieSync.isExcludedAppPrefName("NewWexFnw_preferences.xml")
                        && !NetdiskCookieSync.isExcludedAppPrefName("AiWex_preferences.xml")
                        && NetdiskCookieSync.isExcludedAppPrefName("movie.xml")
                        && NetdiskCookieSync.isExcludedAppPrefName("movie_mobile.xml")
                        && NetdiskCookieSync.isExcludedAppPrefName("spUtils.xml")
                        && NetdiskCookieSync.isExcludedAppPrefName("marco_netdisk_vault.xml"),
                "isExcludedAppPrefName allows com.pilipala.marcomovie_preferences & Wex prefs while keeping app/encrypted prefs excluded");

        check(
                NetdiskCookieSync.recordObservedPluginPref("CustomConfigCenter_prefs")
                        && NetdiskCookieSync.recordObservedPluginPrefKey(
                                "CustomConfigCenter_prefs", "quark_cookie")
                        && NetdiskCookieSync.observedPluginPrefNames()
                                .contains("CustomConfigCenter_prefs")
                        && NetdiskCookieSync.observedPluginPrefKeys("CustomConfigCenter_prefs")
                                .contains("quark_cookie")
                        && !NetdiskCookieSync.recordObservedPluginPref("spUtils"),
                "Observed plugin SharedPreferences registry captures dynamic Config Center pref names & keys while ignoring excluded prefs");

        Cms.Site aiWexSite = new Cms.Site();
        aiWexSite.api = "csp_AiWexConfig";
        check(
                NetdiskCookieSync.usesWexPreferences(aiWexSite)
                        && NetdiskCookieSync.isGuardCloudDriveSite("csp_MyDriveGuard")
                        && NetdiskCookieSync.isGuardCloudDriveSite("csp_ConfigGuard"),
                "usesWexPreferences & isGuardCloudDriveSite recognize AiWex, MyDriveGuard, and ConfigGuard config centers");

        File sandbox = Files.createTempDirectory("mm-netdisk-cc-sync-").toFile();
        try {
            File tvDir = new File(sandbox, "TV");
            File aiWexDir = new File(sandbox, "AiWex");
            File panDir = new File(sandbox, "DuoDuo");
            tvDir.mkdirs();
            aiWexDir.mkdirs();
            panDir.mkdirs();

            Map<String, String> vault = new LinkedHashMap<>();
            vault.put("quark", "__pus=qk_test_123456; __puus=qk_puus_999999");
            vault.put("uc", "__pus=uc_test_123456; __puus=uc_puus_888888");
            vault.put("uc_tv", "uctv_ref_token_1234567890abcdef");
            vault.put(
                    "baidu",
                    "BDUSS=baidu_bduss_1234567890; STOKEN=baidu_stoken_987654; BAIDUID=bid_111");
            vault.put("ali", "0123456789abcdef0123456789abcdef");
            vault.put("115", "UID=115_uid_12345; CID=115_cid_67890; SEID=115_seid_abcde");
            vault.put("139", "Basic MTNfMTM5X2F1dGhfdG9rZW4xMjM0NTY=");

            int dirWritten =
                    NetdiskCookieSync.mirrorVaultToDirectories(
                            vault,
                            Collections.singletonList(tvDir),
                            Collections.singletonList(aiWexDir),
                            Arrays.asList(tvDir, aiWexDir),
                            Collections.<File>emptyList(),
                            "quark,uc,baidu,ali");
            int panWritten =
                    NetdiskCookieSync.mirrorVaultToPanDirs(
                            vault, Collections.singletonList(panDir));

            // Verify cloud-drive.json, Cloud-drive.txt, config_center.json, AiWex JSON, PG cache
            // files
            JSONObject cdJson =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(
                                    new File(tvDir, "cloud-drive.json"), 65536));
            JSONObject aiWexCfg =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(
                                    new File(aiWexDir, "wexfnwconfig.json"), 65536));
            JSONObject bdPg =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(
                                    new File(tvDir, ".baidu_user.pg"), 65536));
            JSONObject aliPg =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(new File(tvDir, ".ali.pg"), 65536));
            JSONObject ydPg =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(new File(tvDir, ".yd_user.pg"), 65536));
            File quarkNoExt = new File(tvDir, ".quark_user");
            File cdTxt = new File(tvDir, "Cloud-drive.txt");

            // Verify DuoDuo Pan cache files
            JSONObject ddQuark =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(new File(panDir, ".quark"), 65536));
            JSONObject ddBaidu =
                    new JSONObject(
                            NetdiskCookieSync.readTextFile(new File(panDir, ".baidu"), 65536));

            check(
                    dirWritten > 0
                            && panWritten >= 3
                            && vault.get("quark").equals(cdJson.optString("quarkCookie"))
                            && vault.get("uc").equals(cdJson.optString("ucCookie"))
                            && vault.get("ali").equals(cdJson.optString("token"))
                            && cdTxt.isFile()
                            && quarkNoExt.isFile()
                            && vault.get("quark").equals(aiWexCfg.optString("quark_cookie"))
                            && "baidu_bduss_1234567890".equals(bdPg.optString("bduss"))
                            && "baidu_stoken_987654".equals(bdPg.optString("stoken"))
                            && vault.get("ali").equals(aliPg.optString("refresh_token"))
                            && vault.get("139").equals(ydPg.optString("auth"))
                            && vault.get("quark")
                                    .equals(ddQuark.getJSONObject("user").optString("cookie"))
                            && "baidu_bduss_1234567890"
                                    .equals(ddBaidu.getJSONObject("user").optString("bduss")),
                    "mirrorVaultToDirectories & mirrorVaultToPanDirs write cloud-drive, AiWex, DuoDuo Pan cache, and full PG files");

            // Verify panAuthorizedExt produces scoped loopback grant URLs
            JSONObject panAuth = NetdiskCookieSync.panAuthorizedExt("scope_demo", vault, 9982);
            check(
                    panAuth != null
                            && panAuth.optString("quark")
                                    .contains("/file/account/scope_demo/quark?grant=")
                            && panAuth.optString("baidu")
                                    .contains("/file/account/scope_demo/baidu?grant=")
                            && panAuth.optString("ali")
                                    .contains("/file/account/scope_demo/ali?grant="),
                    "panAuthorizedExt builds scoped loopback credential endpoints for Pan static priming");

            // Verify purge removes all new PG variants cleanly
            NetdiskCookieSync.purgeDriveFromDirectory(tvDir, "quark");
            NetdiskCookieSync.purgeDriveFromDirectory(tvDir, "baidu");
            check(
                    !new File(tvDir, ".quark_user.pg").exists()
                            && !new File(tvDir, ".quark_user").exists()
                            && !new File(tvDir, ".baidu_user.pg").exists()
                            && !new File(tvDir, ".baidu_user").exists(),
                    "purgeDriveFromDirectory removes both .pg and non-.pg cache files on logout");
        } finally {
            deleteTree(sandbox);
        }

        // Verify CspEngine, SourceController & AndroidManifest wiring
        String cspSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/CspEngine.java");
        String scSrc =
                readUtf8(
                        root,
                        "android-mobile/src/main/java/com/pilipala/marcomovie/SourceController.java");
        String manifestSrc = readUtf8(root, "android-mobile/src/main/AndroidManifest.xml");
        check(
                cspSrc.contains("ObservingSharedPreferences")
                        && cspSrc.contains("evictPureDexLoadersForCookieSync()")
                        && cspSrc.contains("NATIVE_LIB_SHAS")
                        && cspSrc.contains("NetdiskCookieSync.repairPoisonedSpiderPrefs(")
                        && scSrc.contains("CspEngine.evictPureDexLoadersForCookieSync()")
                        && manifestSrc.contains("MANAGE_EXTERNAL_STORAGE")
                        && manifestSrc.contains("requestLegacyExternalStorage=\"true\""),
                "CspEngine ObservingSharedPreferences, pure-DEX loader eviction, spUtils self-heal, and manifest storage support wired");

        System.out.println(
                "ALL MOBILE SOURCE & NETDISK SYNC CHECKS PASSED (" + passed + " checks)");
    }
}
