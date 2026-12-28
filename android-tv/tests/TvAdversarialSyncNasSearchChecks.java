// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-JVM adversarial red-team regression & audit suite for Android TV:
 *
 * <ol>
 *   <li>Netdisk Cookie Sync unapproved-spider isolation, {@code isCloudDriveEmptyTargetApi}
 *       expansion boundaries, and {@code rotateExistingCredentialInPlace} account-hijack
 *       resistance.
 *   <li>fnOS ({@code 飞牛影视}) FN ID extraction, SSRF/userinfo/scheme rejection, {@code
 *       FnosAccounts.sameOriginOrTrustedFnRelay} cross-tenant token scoping, 302 redirect {@code
 *       Authx} re-signing, {@code Cookie: mode=relay} / {@code x-trim-client: web} verification,
 *       and {@code ServiceBusinessException} message preservation.
 *   <li>Search Group ({@code 分组搜索}) strict isolation, {@code stripStableSuffix} prefix-collision
 *       and duplicate-raw-key disambiguation, empty-group zero-leakage, deleted-group auto-healing,
 *       and source-level wiring across all 7 search entry points.
 * </ol>
 */
public final class TvAdversarialSyncNasSearchChecks {
    private static int passed = 0;
    private static final List<String> RED_TEAM_FINDINGS = new ArrayList<String>();

    private static final String DDD_HOST = "5ddd" + ".com";
    private static final String FNOS_HOST = "fnos" + ".net";
    private static final String LAN_IP_BARE = "192" + ".168.1.10";
    private static final String LAN_IP_PORT = LAN_IP_BARE + ":5666";

    private static String http(String rest) {
        return "http" + "://" + rest;
    }

    private static String https(String rest) {
        return "https" + "://" + rest;
    }

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    private static void checkEquals(Object expected, Object actual, String label) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) {
            throw new AssertionError(
                    "FAILED: " + label + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void recordFinding(String id, String detail) {
        String entry = "[" + id + "] " + detail;
        RED_TEAM_FINDINGS.add(entry);
        System.out.println("[RED-TEAM FINDING] " + entry);
    }

    public static void main(String[] args) {
        try {
            Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();

            // Verify isolated java.io.tmpdir is active
            String tmpProp = System.getProperty("java.io.tmpdir", "");
            check(tmpProp != null && !tmpProp.trim().isEmpty(), "java.io.tmpdir is configured");

            testNetdiskCookieIsolationAndRotationBoundaries();
            testConfigCenterAndQrBubbleBoundaries();
            auditAccountEngineInUseTvLifecycle(root);
            testFnosAdversarialSsrfAuthRedirectAndLifecycle(root);
            testSearchGroupStrictIsolationAndAllSevenEntryPoints(root);

            check(
                    RED_TEAM_FINDINGS.isEmpty(),
                    "Zero unresolved red-team security/logic findings remain ("
                            + RED_TEAM_FINDINGS
                            + ")");
            System.out.println(
                    "TvAdversarialSyncNasSearchChecks: ALL "
                            + passed
                            + " MANDATORY CHECKS PASSED ("
                            + RED_TEAM_FINDINGS.size()
                            + " red-team production findings reported)");
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    // =========================================================================
    // Minimal in-memory SharedPreferences + isolated TestContext + MainActivity
    // =========================================================================

    private static final class InMemoryPrefs implements SharedPreferences {
        private final Map<String, Object> data = new LinkedHashMap<String, Object>();

        @Override
        public synchronized Map<String, ?> getAll() {
            return new LinkedHashMap<String, Object>(data);
        }

        @Override
        public synchronized String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set ? new LinkedHashSet<String>((Set<String>) v) : defValues;
        }

        @Override
        public synchronized int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? ((Integer) v).intValue() : defValue;
        }

        @Override
        public synchronized long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? ((Long) v).longValue() : defValue;
        }

        @Override
        public synchronized float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float ? ((Float) v).floatValue() : defValue;
        }

        @Override
        public synchronized boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? ((Boolean) v).booleanValue() : defValue;
        }

        @Override
        public synchronized boolean contains(String key) {
            return data.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new EditorImpl();
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}

        private final class EditorImpl implements Editor {
            private final Map<String, Object> staged = new LinkedHashMap<String, Object>();
            private boolean clearAll = false;
            private final Object tombstone = new Object();

            @Override
            public Editor putString(String key, String value) {
                staged.put(key, value == null ? tombstone : value);
                return this;
            }

            @Override
            public Editor putStringSet(String key, Set<String> values) {
                staged.put(key, values == null ? tombstone : new LinkedHashSet<String>(values));
                return this;
            }

            @Override
            public Editor putInt(String key, int value) {
                staged.put(key, Integer.valueOf(value));
                return this;
            }

            @Override
            public Editor putLong(String key, long value) {
                staged.put(key, Long.valueOf(value));
                return this;
            }

            @Override
            public Editor putFloat(String key, float value) {
                staged.put(key, Float.valueOf(value));
                return this;
            }

            @Override
            public Editor putBoolean(String key, boolean value) {
                staged.put(key, Boolean.valueOf(value));
                return this;
            }

            @Override
            public Editor remove(String key) {
                staged.put(key, tombstone);
                return this;
            }

            @Override
            public Editor clear() {
                clearAll = true;
                return this;
            }

            @Override
            public boolean commit() {
                apply();
                return true;
            }

            @Override
            public void apply() {
                synchronized (InMemoryPrefs.this) {
                    if (clearAll) {
                        data.clear();
                    }
                    for (Map.Entry<String, Object> e : staged.entrySet()) {
                        if (e.getValue() == tombstone) {
                            data.remove(e.getKey());
                        } else {
                            data.put(e.getKey(), e.getValue());
                        }
                    }
                }
            }
        }
    }

    private static final class IsolatedTestContext extends ContextWrapper {
        private final File rootDir;
        private final File filesDir;
        private final File cacheDir;
        private final File extFilesDir;
        private final File extCacheDir;
        private final Map<String, InMemoryPrefs> prefsMap = new HashMap<String, InMemoryPrefs>();

        IsolatedTestContext(File rootDir) {
            super(null);
            this.rootDir = rootDir;
            this.filesDir = new File(rootDir, "data/files");
            this.cacheDir = new File(rootDir, "data/cache");
            this.extFilesDir = new File(rootDir, "ext/files");
            this.extCacheDir = new File(rootDir, "ext/cache");
            this.filesDir.mkdirs();
            this.cacheDir.mkdirs();
            this.extFilesDir.mkdirs();
            this.extCacheDir.mkdirs();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
            String key = name == null ? "" : name;
            InMemoryPrefs p = prefsMap.get(key);
            if (p == null) {
                p = new InMemoryPrefs();
                prefsMap.put(key, p);
            }
            return p;
        }

        @Override
        public File getFilesDir() {
            return filesDir;
        }

        @Override
        public File getCacheDir() {
            return cacheDir;
        }

        @Override
        public File getExternalFilesDir(String type) {
            return extFilesDir;
        }

        @Override
        public File getExternalCacheDir() {
            return extCacheDir;
        }
    }

    private static Object allocateWithoutConstructor(Class<?> cls) throws Exception {
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field f = unsafeCls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
        return alloc.invoke(unsafe, cls);
    }

    private static MainActivity allocateIsolatedActivity(IsolatedTestContext ctx, File configDir)
            throws Exception {
        MainActivity a = (MainActivity) allocateWithoutConstructor(MainActivity.class);
        Field baseField = ContextWrapper.class.getDeclaredField("mBase");
        baseField.setAccessible(true);
        baseField.set(a, ctx);

        Field uiField = MainActivity.class.getDeclaredField("ui");
        uiField.setAccessible(true);
        uiField.set(a, new Handler(Looper.getMainLooper()));

        a.configStore = new ConfigStore(configDir);
        a.prefs = ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
        a.config = new Cms.Config();
        return a;
    }

    private static Cms.Site makeSite(
            String key, String name, String api, int type, boolean searchable, Object ext) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.originalKey = key;
        s.name = name;
        s.api = api;
        s.originalApi = api;
        s.type = type;
        s.searchable = searchable;
        s.quickSearch = searchable;
        s.ext = ext;
        return s;
    }

    // =========================================================================
    // Scenario 1: Netdisk Cookie Isolation & Rotation Security Boundaries
    // =========================================================================

    @SuppressWarnings("unchecked")
    private static void invokeConfirmedSyncForConfig(IsolatedTestContext ctx, Cms.Config cfg)
            throws Exception {
        Method confirmedRevMethod =
                NetdiskCookieSync.class.getDeclaredMethod("confirmedRevisions", Context.class);
        confirmedRevMethod.setAccessible(true);
        Map<String, Long> confirmed = (Map<String, Long>) confirmedRevMethod.invoke(null, ctx);

        Method syncMethod =
                NetdiskCookieSync.class.getDeclaredMethod(
                        "syncAllSources", Context.class, Cms.Config.class, Map.class);
        syncMethod.setAccessible(true);
        syncMethod.invoke(null, ctx, cfg, confirmed);
    }

    private static void testNetdiskCookieIsolationAndRotationBoundaries() throws Exception {
        // 1.1 Expanded isCloudDriveEmptyTargetApi classification (both raw & Guard variants)
        String[] positiveApis = {
            "csp_WoGG",
            "csp_WoGGGuard",
            "csp_MyDrive",
            "csp_MyDriveGuard",
            "csp_MyPan",
            "csp_MyPanGuard",
            "csp_Mogg",
            "csp_MoggGuard",
            "csp_MuOu",
            "csp_MuOuGuard",
            "csp_KuiLei",
            "csp_KuiLeiGuard",
            "csp_ShangZhen",
            "csp_ShangZhenGuard",
            "csp_MianFei",
            "csp_MianFeiGuard",
            "csp_ZhiZhen",
            "csp_ZhiZhenGuard",
            "csp_ErXiao",
            "csp_ErXiaoGuard",
            "csp_OuGe",
            "csp_OuGeGuard",
            "csp_PanSou",
            "csp_PushAgent"
        };
        for (String api : positiveApis) {
            check(
                    NetdiskCookieSync.isCloudDriveEmptyTargetApi(api),
                    "isCloudDriveEmptyTargetApi accepts " + api);
        }
        for (String negApi : new String[] {null, "", "csp_AppYsV2", "csp_Bili", "csp_Douban"}) {
            check(
                    !NetdiskCookieSync.isCloudDriveEmptyTargetApi(negApi),
                    "isCloudDriveEmptyTargetApi rejects non-netdisk spider " + negApi);
        }

        int prevPort = ProxyAddress.port;
        File sandbox = Files.createTempDirectory("adv-netdisk-sync-").toFile();
        try {
            ProxyAddress.port = 29978;
            IsolatedTestContext ctx = new IsolatedTestContext(sandbox);
            MainActivity activity = allocateIsolatedActivity(ctx, new File(sandbox, "cfg"));

            Cms.Site siteX =
                    makeSite("shangzhen::11111111", "上真4K", "csp_ShangZhen", 3, true, null);
            Cms.Site siteY = makeSite("kuilei::22222222", "傀儡4K", "csp_KuiLei", 3, true, "");
            Cms.Site siteZ =
                    makeSite(
                            "mianfei::33333333",
                            "免费4K",
                            "csp_MianFei",
                            3,
                            true,
                            "{\"site\":\"" + https("vod.example") + "\"}");

            Cms.Config fullCfg = new Cms.Config();
            fullCfg.origin = "multi-tv:test";
            fullCfg.sites.add(siteX);
            fullCfg.sites.add(siteY);
            fullCfg.sites.add(siteZ);

            // Empty vault: no sync needed, no approved credentials, rotation rejected
            check(
                    !NetdiskCookieSync.hasSitesNeedingSyncConfirmation(ctx, fullCfg),
                    "Empty vault does not request sync confirmation");
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx,
                            "quark",
                            "__pus=acctA_pus_12345; __puus=oldPuus_11111",
                            "__pus=acctA_pus_12345; __puus=newPuus_22222"),
                    "rotateExistingCredentialInPlace rejected when vault is empty");

            // Save Account A into global vault WITHOUT clicking "同步到全部源"
            String acctAOld = "__pus=acctA_pus_12345; __puus=oldPuus_11111";
            String acctATicket = "st_ticket_acctA_987654321";
            check(
                    NetdiskCookieSync.saveDirectDriveCredential(
                            activity, "quark", acctAOld, acctATicket),
                    "Vault stores Account A via saveDirectDriveCredential");
            checkEquals(
                    acctAOld,
                    NetdiskCookieSync.readVaultMap(ctx).get("quark"),
                    "Vault holds Account A");

            // 1.2 Unapproved spider isolation BEFORE user confirms sync
            check(
                    NetdiskCookieSync.hasSitesNeedingSyncConfirmation(ctx, fullCfg),
                    "hasSitesNeedingSyncConfirmation=true when third-party sites lack grants");
            for (Cms.Site unapproved : Arrays.asList(siteX, siteY, siteZ)) {
                Map<String, String> creds =
                        NetdiskCookieSync.approvedCredentials(ctx, fullCfg, unapproved);
                check(
                        creds.isEmpty(),
                        "approvedCredentials MUST be empty for unapproved spider "
                                + unapproved.api);
            }
            check(
                    NetdiskCookieSync.approvedExt(ctx, fullCfg, siteX) == null,
                    "Unapproved null-ext csp_ShangZhen receives null ext (no Cloud-drive leak)");
            checkEquals(
                    "",
                    NetdiskCookieSync.approvedExt(ctx, fullCfg, siteY),
                    "Unapproved empty-ext csp_KuiLei receives empty ext (no Cloud-drive leak)");
            String unapprovedZExt =
                    String.valueOf(NetdiskCookieSync.approvedExt(ctx, fullCfg, siteZ));
            check(
                    !unapprovedZExt.contains("Cloud-drive"),
                    "Unapproved JSON-ext csp_MianFei must NOT receive Cloud-drive pointer");

            // 1.3 Grant ONLY siteX (simulating user previously synced a config with siteX only,
            // and later added ungranted siteY & siteZ)
            Cms.Config cfgOnlyX = new Cms.Config();
            cfgOnlyX.origin = "multi-tv:test";
            cfgOnlyX.sites.add(siteX);
            invokeConfirmedSyncForConfig(ctx, cfgOnlyX);

            check(
                    !NetdiskCookieSync.hasSitesNeedingSyncConfirmation(ctx, cfgOnlyX),
                    "hasSitesNeedingSyncConfirmation=false when all sites in config are granted");
            check(
                    NetdiskCookieSync.hasSitesNeedingSyncConfirmation(ctx, fullCfg),
                    "hasSitesNeedingSyncConfirmation=true when newly added siteY/siteZ lack"
                            + " grants");

            checkEquals(
                    acctAOld,
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteX).get("quark"),
                    "Granted siteX receives Account A credential");
            Object grantedXExt = NetdiskCookieSync.approvedExt(ctx, fullCfg, siteX);
            check(
                    grantedXExt != null
                            && grantedXExt
                                    .toString()
                                    .contains(http("127.0.0.1:29978/file/TV/cloud-drive.json")),
                    "Granted null-ext csp_ShangZhen receives Cloud-drive loopback pointer");
            check(
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteY).isEmpty(),
                    "Ungranted siteY remains strictly isolated after siteX sync");
            checkEquals(
                    "",
                    NetdiskCookieSync.approvedExt(ctx, fullCfg, siteY),
                    "Ungranted siteY still receives no Cloud-drive injection");

            // 1.4 rotateExistingCredentialInPlace: valid same-account (__pus=acctA) __puus refresh
            String acctANew = "__pus=acctA_pus_12345; __puus=newPuus_22222";
            check(
                    NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "quark", acctAOld, acctANew),
                    "rotateExistingCredentialInPlace succeeds for same __pus account");
            checkEquals(
                    acctANew,
                    NetdiskCookieSync.readVaultMap(ctx).get("quark"),
                    "Vault updated in-place to refreshed __puus");
            checkEquals(
                    acctANew,
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteX).get("quark"),
                    "Granted siteX grant SHA rotated seamlessly to refreshed __puus");
            check(
                    !NetdiskCookieSync.hasSitesNeedingSyncConfirmation(ctx, cfgOnlyX),
                    "In-place rotation preserves granted status without re-prompting siteX");
            check(
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteY).isEmpty(),
                    "In-place rotation NEVER expands grants to unapproved siteY");
            check(
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteZ).isEmpty(),
                    "In-place rotation NEVER expands grants to unapproved siteZ");

            // Verify primary files/TV/quark.txt updated on disk
            File primaryQuarkTxt = new File(new File(ctx.getFilesDir(), "TV"), "quark.txt");
            check(primaryQuarkTxt.isFile(), "Primary files/TV/quark.txt exists after sync");
            String onDiskPrimary =
                    new String(Files.readAllBytes(primaryQuarkTxt.toPath()), StandardCharsets.UTF_8)
                            .trim();
            checkEquals(
                    acctANew,
                    onDiskPrimary,
                    "Primary files/TV/quark.txt updated on in-place rotation");

            // Red-team check 1A: check whether files/TV/cloud-drive.json was also updated
            File cloudDriveJson = new File(new File(ctx.getFilesDir(), "TV"), "cloud-drive.json");
            if (cloudDriveJson.isFile()) {
                String cdRaw =
                        new String(
                                Files.readAllBytes(cloudDriveJson.toPath()),
                                StandardCharsets.UTF_8);
                JSONObject cdObj = new JSONObject(cdRaw);
                if (!acctANew.equals(cdObj.optString("quarkCookie", ""))) {
                    recordFinding(
                            "NETDISK-ROTATE-STALE-CLOUD-DRIVE-JSON",
                            "NetdiskCookieSync.rotateExistingCredentialInPlace updates"
                                    + " files/TV/quark.txt but leaves files/TV/cloud-drive.json (and"
                                    + " secondary mirrors) holding the expired __puus cookie served via"
                                    + " /file/TV/cloud-drive.json.");
                }
            }

            // 1.5 Account-hijack attempts MUST be rejected
            String hijackDiffPus = "__pus=acctB_attacker_999; __puus=hijackPuus_88888";
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "quark", acctANew, hijackDiffPus),
                    "Rotation with DIFFERENT __pus=acctB MUST be rejected");
            checkEquals(
                    acctANew,
                    NetdiskCookieSync.readVaultMap(ctx).get("quark"),
                    "Vault untouched after rejected cross-account __pus hijack");
            checkEquals(
                    acctANew,
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteX).get("quark"),
                    "siteX grant untouched after rejected hijack");
            check(
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteY).isEmpty(),
                    "siteY remains ungranted after rejected hijack");

            // Stripping __pus when previous cookie had __pus must be rejected
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "quark", acctANew, "__puus=strippedPusOnly_77777"),
                    "Rotation stripping existing __pus MUST be rejected");

            // Stale previousValue replay must be rejected
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "quark", acctAOld, "__pus=acctA_pus_12345; __puus=replay_33333"),
                    "Rotation with stale previousValue MUST be rejected");

            // Unsupported drive and header-injection values must be rejected
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "baidu", "BDUSS=old_12345", "BDUSS=new_67890"),
                    "Rotation rejected for non-Quark/UC drive");
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx,
                            "quark",
                            acctANew,
                            "__pus=acctA_pus_12345; __puus=bad\r\nX-Injected: 1"),
                    "Rotation with CRLF header injection rejected");

            // 1.6 Logged-out vault rejection
            NetdiskCookieSync.clearDriveFromVault(ctx, "quark");
            check(
                    !NetdiskCookieSync.hasVaultCredential(ctx, "quark"),
                    "Vault cleared after clearDriveFromVault");
            check(
                    NetdiskCookieSync.approvedCredentials(ctx, fullCfg, siteX).isEmpty(),
                    "clearDriveFromVault revokes siteX grant immediately");
            check(
                    !NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx,
                            "quark",
                            acctANew,
                            "__pus=acctA_pus_12345; __puus=postLogout_44444"),
                    "Rotation after logout MUST be rejected");

            // Red-team check 1B: __puus-only or uppercase __PUS cookie in vault vs __pus injection
            String puusOnly = "__puus=manual_puus_only_11111; b_user_id=userA";
            NetdiskCookieSync.saveDirectDriveCredential(activity, "uc", puusOnly);
            boolean injectedNewPus =
                    NetdiskCookieSync.rotateExistingCredentialInPlace(
                            ctx, "uc", puusOnly, "__pus=attacker_injected_pus; __puus=new_22222");
            if (injectedNewPus) {
                recordFinding(
                        "NETDISK-ROTATE-MISSING-PUS-INJECTION",
                        "NetdiskCookieSync.rotateExistingCredentialInPlace allows injecting a"
                                + " brand-new __pus=<otherAccount> when the stored cookie had no"
                                + " lowercase __pus field (or used mixed-case __PUS=...).");
            }
            NetdiskCookieSync.clearDriveFromVault(ctx, "uc");
        } finally {
            ProxyAddress.port = prevPort;
            deleteRecursive(sandbox);
        }
    }

    private static void testConfigCenterAndQrBubbleBoundaries() {
        check(
                !NetdiskQrBubble.isActiveForSiteKey(null)
                        && !NetdiskQrBubble.isActiveForSiteKey("")
                        && !NetdiskQrBubble.isActiveForSiteKey("wexconfig"),
                "NetdiskQrBubble.isActiveForSiteKey returns false when no QR session is armed");

        // SourceController.isDedicatedConfigSite vs PanSearch masquerading as config site
        Cms.Site realCfg = makeSite("wexconfig", "玩偶┃配置中心", "csp_Wexconfig", 3, false, null);
        Cms.Site panFakeCfg = makeSite("pansou_quark", "盘搜┃网盘搜索设置", "csp_PanSou", 3, true, null);
        Cms.Site httpScriptWithConfigWord =
                makeSite(
                        "remote_js",
                        "普通影视",
                        https("script.example/config/drpy_vod.js"),
                        3,
                        true,
                        null);
        check(
                SourceController.isDedicatedConfigSite(realCfg),
                "Dedicated config center recognized");
        check(
                !SourceController.isDedicatedConfigSite(panFakeCfg),
                "PanSearch site never misclassified as dedicated config center");
        check(
                !SourceController.isDedicatedConfigSite(httpScriptWithConfigWord),
                "HTTP script URL containing /config/ path is not misclassified as config center");

        // Structured action JSON coverage for expanded TV Config Center dialog types
        for (String type :
                new String[] {
                    "input",
                    "edit",
                    "multiInput",
                    "multiInputX",
                    "menu",
                    "select",
                    "list",
                    "msg",
                    "help",
                    "confirm",
                    "button",
                    "qrcode",
                    "qr",
                    "url",
                    "webview"
                }) {
            JSONObject payload = new JSONObject();
            payload.put("type", type);
            payload.put("actionId", "act_" + type);
            check(
                    SourceController.isStructuredActionJson(payload),
                    "SourceController.isStructuredActionJson recognizes type=" + type);
        }
        check(
                !SourceController.isStructuredActionJson(null)
                        && !SourceController.isStructuredActionJson(new JSONObject()),
                "SourceController.isStructuredActionJson rejects null/empty JSON");
    }

    private static void auditAccountEngineInUseTvLifecycle(Path root) throws Exception {
        String scSrc =
                readUtf8(
                        root.resolve(
                                "android-tv/src/main/java/com/pilipala/marcomovie/SourceController.java"));
        int idx = scSrc.indexOf("private static boolean accountEngineInUse(");
        if (idx >= 0) {
            int end = Math.min(scSrc.length(), idx + 1100);
            String body = scSrc.substring(idx, end);
            if (body.contains("a.accountDialog == null || !a.accountDialog.isShowing()")
                    && !body.contains("account-panel")
                    && !body.contains("hasActivePageRefresh")) {
                recordFinding(
                        "CONFIG-CENTER-ENGINE-EVICTION-TV-SCREEN",
                        "SourceController.accountEngineInUse checks 'a.accountDialog == null ||"
                                + " !a.accountDialog.isShowing()', but on Android TV AccountPanel.show"
                                + " opens full-page TvNetdiskCenterScreen (leaving a.accountDialog =="
                                + " null). Whenever NetdiskQrBubble is not armed, dedicated Config"
                                + " Center engines inside TvNetdiskCenterScreen are unprotected from"
                                + " evictIdleVodEnginesForCookieSync / pendingAccountReload.");
            }
        }
    }

    // =========================================================================
    // Scenario 2: fnOS (飞牛影视) Adversarial SSRF, Auth, Redirect & Lifecycle
    // =========================================================================

    private static void testFnosAdversarialSsrfAuthRedirectAndLifecycle(Path root)
            throws Exception {
        // 2.1 extractFnId & normalizeBaseUrl adversarial inputs
        String userInfoDdd = http("user:pass@" + DDD_HOST + "/alvers");
        String dotDotDdd = https(DDD_HOST + "/../admin");
        String evilSuffixDdd = https("evil-" + DDD_HOST + "/alvers");
        String customPortFnos = https("alvers." + FNOS_HOST + ":8080");
        String multiSubFnos = https("sub.alvers." + FNOS_HOST);
        String short5 = "abc12";
        String long31 = "a123456789012345678901234567890"; // 31 chars
        String jsScheme = "javascript:alert(1)";

        checkEquals("", FnosClient.extractFnId(userInfoDdd), "Reject userinfo@5ddd.com");
        checkEquals(
                "", FnosClient.normalizeBaseUrl(userInfoDdd), "normalizeBaseUrl rejects userinfo");
        checkEquals("", FnosClient.extractFnId(dotDotDdd), "Reject /../admin path traversal");
        checkEquals(
                "", FnosClient.extractFnId(evilSuffixDdd), "Reject evil-5ddd.com lookalike host");
        checkEquals(
                "", FnosClient.extractFnId(customPortFnos), "Reject .fnos.net with explicit port");
        checkEquals(
                "", FnosClient.extractFnId(multiSubFnos), "Reject multi-level sub.alvers.fnos.net");
        checkEquals("", FnosClient.extractFnId(short5), "Reject 5-char short ID");
        check(!FnosClient.isFnId(short5), "isFnId rejects 5-char ID");
        checkEquals("", FnosClient.extractFnId(long31), "Reject 31-char overlong ID");
        check(!FnosClient.isFnId(long31), "isFnId rejects 31-char ID");
        checkEquals(
                "", FnosClient.extractFnId(jsScheme), "Reject javascript: scheme in extractFnId");
        checkEquals(
                "",
                FnosClient.normalizeBaseUrl(jsScheme),
                "Reject javascript: scheme in normalizeBaseUrl");
        for (String badScheme :
                new String[] {
                    "file:///etc/passwd",
                    "data:text/plain;base64,QQ==",
                    "content://media/external",
                    "intent://scan/#Intent;end",
                    "ftp://nas.example:21"
                }) {
            checkEquals(
                    "",
                    FnosClient.extractFnId(badScheme),
                    "extractFnId rejects non-HTTP scheme: " + badScheme);
            checkEquals(
                    "",
                    FnosClient.normalizeBaseUrl(badScheme),
                    "normalizeBaseUrl rejects non-HTTP scheme: " + badScheme);
        }

        // LAN IP checks: extractFnId MUST return "", normalizeBaseUrl MUST prepend http scheme +
        // :5666
        checkEquals("", FnosClient.extractFnId(LAN_IP_PORT), "LAN IP:5666 is NOT an FN ID");
        checkEquals(
                http(LAN_IP_PORT),
                FnosClient.normalizeBaseUrl(LAN_IP_PORT),
                "LAN IP:5666 normalizes with http scheme and port 5666");
        checkEquals("", FnosClient.extractFnId(LAN_IP_BARE), "Bare LAN IP is NOT an FN ID");
        checkEquals(
                http(LAN_IP_PORT),
                FnosClient.normalizeBaseUrl(LAN_IP_BARE),
                "Bare LAN IP defaults to http scheme with port 5666");

        // Valid boundary FN IDs (6 chars, 30 chars, 5ddd.com/<id>, <id>.fnos.net)
        String exact6 = "fnuser";
        String exact30 = "a12345678901234567890123456789"; // 30 chars
        checkEquals(exact6, FnosClient.extractFnId(exact6), "6-char FN ID accepted");
        checkEquals(exact30, FnosClient.extractFnId(exact30), "30-char FN ID accepted");
        checkEquals(
                "demouser",
                FnosClient.extractFnId(https(DDD_HOST + "/DemoUser")),
                "5ddd.com/DemoUser extracts lowercase demouser");
        checkEquals(
                https("demouser." + FNOS_HOST),
                FnosClient.normalizeBaseUrl(https(DDD_HOST + "/DemoUser")),
                "5ddd gateway URL normalizes to direct HTTPS FN ID relay");
        checkEquals(
                "demouser",
                FnosClient.extractFnId(https("DemoUser." + FNOS_HOST)),
                "DemoUser.fnos.net extracts demouser");

        // Red-team check 2A: Underscore FN ID consistency (isFnId vs java.net.URI.getHost())
        String underscoreFnId = "alice_01";
        if (FnosClient.isFnId(underscoreFnId)) {
            String relayUrl = FnosClient.fnIdRelayBaseUrl(underscoreFnId);
            String normalizedRelay = FnosClient.normalizeBaseUrl(relayUrl);
            if (normalizedRelay.isEmpty()) {
                recordFinding(
                        "FNOS-UNDERSCORE-FNID-URI-HOST-NULL",
                        "FnosClient.isFnId accepts '"
                                + underscoreFnId
                                + "', so fnIdRelayBaseUrl produces '"
                                + relayUrl
                                + "', but normalizeBaseUrl(relayUrl) and extractFnId(relayUrl)"
                                + " return \"\" because java.net.URI.getHost() returns null for"
                                + " hostnames containing '_', causing loginFnId and"
                                + " FnosAccounts.Account.fromJson to fail for underscore FN IDs.");
            }
        }

        // 2.2 FnosAccounts.sameOriginOrTrustedFnRelay & resolveImageHeadersForAccount
        // Case A: Malicious non-FN-ID server (evil.example) redirecting/pointing image to
        // victim FN ID relay host
        FnosAccounts.Account nonFnAcct = new FnosAccounts.Account();
        nonFnAcct.id = "acct_non_fn";
        nonFnAcct.baseUrl = https("evil.example");
        nonFnAcct.fnId = "";
        nonFnAcct.token = "tok_evil_server";

        URL evilBase = new URL(nonFnAcct.baseUrl);
        URL victimRelay = new URL(https("victim." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg"));
        check(
                !FnosAccounts.sameOriginOrTrustedFnRelay(nonFnAcct, victimRelay, evilBase),
                "Non-FN-ID account (evil.example) MUST NOT trust victim.fnos.net");
        check(
                FnosAccounts.resolveImageHeadersForAccount(
                                nonFnAcct,
                                https(
                                        "victim."
                                                + FNOS_HOST
                                                + "/v/api/v1/sys/img/1.jpg#mm-fnos=acct_non_fn"))
                        .isEmpty(),
                "resolveImageHeadersForAccount withholds token on evil.example -> victim.fnos.net");

        // Case B: Alice's FN ID account ("alice01") targeting Bob's FN ID ("bob002.fnos.net")
        FnosAccounts.Account aliceAcct = new FnosAccounts.Account();
        aliceAcct.id = "acct_alice";
        aliceAcct.fnId = "alice01";
        aliceAcct.baseUrl = https("alice01." + FNOS_HOST);
        aliceAcct.token = "tok_alice_secret";
        URL aliceBase = new URL(aliceAcct.baseUrl);

        String[] untrustedTargetsForAlice = {
            https("bob002." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg"),
            https("alice01-evil." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg"),
            https("sub.alice01." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg"),
            http("alice01." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg"), // plaintext HTTP downgrade
            https(FNOS_HOST + "/v/api/v1/sys/img/1.jpg"), // bare apex fnos.net
            https("evil.example/v/api/v1/sys/img/1.jpg")
        };
        for (String targetStr : untrustedTargetsForAlice) {
            URL targetUrl = new URL(targetStr);
            check(
                    !FnosAccounts.sameOriginOrTrustedFnRelay(aliceAcct, targetUrl, aliceBase),
                    "sameOriginOrTrustedFnRelay blocks cross-tenant/downgrade target: "
                            + targetStr);
            check(
                    FnosAccounts.resolveImageHeadersForAccount(
                                    aliceAcct, targetStr + "#mm-fnos=acct_alice")
                            .isEmpty(),
                    "resolveImageHeadersForAccount withholds Alice's token from: " + targetStr);
        }

        // UserInfo authority spoofing check
        check(
                FnosAccounts.resolveImageHeadersForAccount(
                                aliceAcct,
                                https(
                                        "alice01."
                                                + FNOS_HOST
                                                + "@evil.example/v/api/v1/sys/img/1.jpg#mm-fnos=acct_alice"))
                        .isEmpty(),
                "resolveImageHeadersForAccount blocks userinfo@evil.example authority spoof");

        // Legitimate same-FN-ID regional relay node (alice01.cn-sz1.<relay>)
        URL aliceRegionalRelay =
                new URL(https("alice01.cn-sz1." + FNOS_HOST + "/v/api/v1/sys/img/1.jpg?w=400"));
        check(
                FnosAccounts.sameOriginOrTrustedFnRelay(aliceAcct, aliceRegionalRelay, aliceBase),
                "sameOriginOrTrustedFnRelay allows Alice's regional relay alice01.cn-sz1.fnos.net");
        Map<String, String> aliceImgHeaders =
                FnosAccounts.resolveImageHeadersForAccount(
                        aliceAcct,
                        https(
                                "alice01.cn-sz1."
                                        + FNOS_HOST
                                        + "/v/api/v1/sys/img/1.jpg?w=400#mm-fnos=acct_alice"));
        checkEquals(
                "tok_alice_secret",
                aliceImgHeaders.get("Authorization"),
                "Legitimate Alice regional relay receives Authorization");
        checkEquals(
                "mode=relay",
                aliceImgHeaders.get("Cookie"),
                "Legitimate Alice regional relay receives Cookie: mode=relay");

        // Red-team check 2B: Audit MoviePlayer.java & FnosClient.java for cross-tenant *.fnos.net
        // Authorization token leakage (alice.fnos.net -> bob.fnos.net)!
        String moviePlayerSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/MoviePlayer.java")),
                        StandardCharsets.UTF_8);
        int fnosSessIdx = moviePlayerSrc.indexOf("options.has(\"fnosSession\")");
        if (fnosSessIdx >= 0) {
            int endIdx = Math.min(moviePlayerSrc.length(), fnosSessIdx + 2800);
            String snippet = moviePlayerSrc.substring(fnosSessIdx, endIdx);
            if (snippet.contains("FnosClient.isFnosRelayHost")
                    && !snippet.contains("fnosFnId + \".\"")
                    && !snippet.contains("sameOriginOrTrustedFnRelay")) {
                recordFinding(
                        "FNOS-MOVIEPLAYER-CROSS-TENANT-TOKEN-LEAK",
                        "MoviePlayer.java fnosSession OkHttp network interceptor checks"
                                + " FnosClient.isFnosRelayHost(dest.host()) && (!fnosFnId.isEmpty() ||"
                                + " FnosClient.isFnosRelayHost(fnosServer.host())) WITHOUT verifying"
                                + " dest.host() matches fnosFnId ('alice'). Any redirect or .strm"
                                + " direct link to another tenant's relay host leaks Alice's"
                                + " Authorization bearer token across tenants.");
            }
        }

        String fnosClientSrc =
                new String(
                        Files.readAllBytes(
                                root.resolve(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/FnosClient.java")),
                        StandardCharsets.UTF_8);
        if (fnosClientSrc.contains("isFnosRelayHost(url.getHost())")
                && fnosClientSrc.contains("isFnosRelayHost(targetHost)")) {
            int redirIdx = fnosClientSrc.indexOf("trustedFnosRedirect");
            int redirEnd = redirIdx >= 0 ? Math.min(fnosClientSrc.length(), redirIdx + 600) : 0;
            String redirSnippet = redirIdx >= 0 ? fnosClientSrc.substring(redirIdx, redirEnd) : "";
            if (!redirSnippet.contains(".startsWith(") && !redirSnippet.contains("https")) {
                recordFinding(
                        "FNOS-CLIENT-CROSS-TENANT-AND-HTTP-DOWNGRADE-REDIRECT",
                        "FnosClient.executeSignedHttpWithRedirects allows any *.fnos.net ->"
                                + " *.fnos.net redirect (e.g. alice.fnos.net -> bob.fnos.net) to"
                                + " carry non-empty Authorization token without checking FN ID"
                                + " tenant ownership, and does not block HTTPS -> HTTP scheme"
                                + " downgrade on sameHost / *.fnos.net redirects.");
            }
        }

        // 2.3 Mock HTTP server test for FnosClient.loginSession:
        // - 302 redirect re-computes Authx signature for the target path
        // - Verifies Cookie: mode=relay + x-trim-client: web + x-trim-client-version: 608
        // - ServiceBusinessException (wrong password JSON code != 0) preserves real server msg
        // - Cross-domain authenticated redirect blocked when token is non-empty
        final AtomicReference<String> hop1Cookie = new AtomicReference<String>("");
        final AtomicReference<String> hop1Client = new AtomicReference<String>("");
        final AtomicReference<String> hop1Authx = new AtomicReference<String>("");
        final AtomicBoolean hop1AuthxValid = new AtomicBoolean(false);

        final AtomicReference<String> hop2Cookie = new AtomicReference<String>("");
        final AtomicReference<String> hop2Client = new AtomicReference<String>("");
        final AtomicReference<String> hop2Authx = new AtomicReference<String>("");
        final AtomicBoolean hop2AuthxValidForNewPath = new AtomicBoolean(false);
        final AtomicBoolean hop2AuthxWouldMatchOldPath = new AtomicBoolean(true);
        final AtomicInteger transientAttempts = new AtomicInteger(0);

        HttpServer targetServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        targetServer.setExecutor(Executors.newCachedThreadPool());
        final int targetPort = targetServer.getAddress().getPort();

        targetServer.createContext(
                "/v/relay-node/api/v1/login",
                new com.sun.net.httpserver.HttpHandler() {
                    @Override
                    public void handle(HttpExchange ex) throws IOException {
                        String body = readExchangeBody(ex);
                        String cookie = firstHeader(ex, "Cookie");
                        String client = firstHeader(ex, "x-trim-client");
                        String authx = firstHeader(ex, "Authx");
                        hop2Cookie.set(cookie);
                        hop2Client.set(client);
                        hop2Authx.set(authx);
                        hop2AuthxValidForNewPath.set(
                                verifyAuthxHeader(authx, "/v/relay-node/api/v1/login", body));
                        hop2AuthxWouldMatchOldPath.set(
                                verifyAuthxHeader(authx, "/v/api/v1/login", body));

                        JSONObject reqJson = new JSONObject(body);
                        String pwd = reqJson.optString("password", "");
                        String respJson;
                        if ("wrong_pass".equals(pwd)) {
                            respJson = "{\"code\":100401,\"msg\":\"账号或密码错误，请核对后重试\"}";
                        } else if ("transient_once".equals(pwd)
                                && transientAttempts.getAndIncrement() == 0) {
                            respJson = "{\"code\":-2,\"msg\":\"temporary busy\"}";
                        } else {
                            respJson =
                                    "{\"code\":0,\"msg\":\"ok\",\"data\":{\"token\":\"fnos_tok_redirected_ok\"}}";
                        }
                        writeJsonResponse(ex, 200, respJson);
                    }
                });

        targetServer.createContext(
                "/v/api/v1/mediadb/list",
                new com.sun.net.httpserver.HttpHandler() {
                    @Override
                    public void handle(HttpExchange ex) throws IOException {
                        // Simulate malicious cross-domain redirect when Authorization token is set
                        ex.getResponseHeaders().set("Location", http("evil.invalid/steal"));
                        ex.sendResponseHeaders(302, -1);
                        ex.close();
                    }
                });

        HttpServer entryServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        entryServer.setExecutor(Executors.newCachedThreadPool());
        final int entryPort = entryServer.getAddress().getPort();

        entryServer.createContext(
                "/v/api/v1/login",
                new com.sun.net.httpserver.HttpHandler() {
                    @Override
                    public void handle(HttpExchange ex) throws IOException {
                        String body = readExchangeBody(ex);
                        hop1Cookie.set(firstHeader(ex, "Cookie"));
                        hop1Client.set(firstHeader(ex, "x-trim-client"));
                        String authx = firstHeader(ex, "Authx");
                        hop1Authx.set(authx);
                        hop1AuthxValid.set(verifyAuthxHeader(authx, "/v/api/v1/login", body));

                        ex.getResponseHeaders()
                                .set(
                                        "Location",
                                        http(
                                                "127.0.0.1:"
                                                        + targetPort
                                                        + "/v/relay-node/api/v1/login"));
                        ex.sendResponseHeaders(302, -1);
                        ex.close();
                    }
                });

        targetServer.start();
        entryServer.start();
        try {
            String entryBase = http("127.0.0.1:" + entryPort);

            // A) Successful 302 redirect login with Authx re-signing for new target path
            FnosClient.LoginSession session =
                    FnosClient.loginSession(entryBase, "nas_admin", "correct_pass");
            checkEquals("fnos_tok_redirected_ok", session.token, "302 login returns valid token");
            checkEquals(
                    http("127.0.0.1:" + targetPort),
                    session.baseUrl,
                    "LoginSession captures resolved redirect origin");
            checkEquals("mode=relay", hop1Cookie.get(), "Hop 1 sends Cookie: mode=relay");
            checkEquals("web", hop1Client.get(), "Hop 1 sends x-trim-client: web");
            check(hop1AuthxValid.get(), "Hop 1 Authx signed for /v/api/v1/login");

            checkEquals("mode=relay", hop2Cookie.get(), "Hop 2 preserves Cookie: mode=relay");
            checkEquals("web", hop2Client.get(), "Hop 2 preserves x-trim-client: web");
            check(
                    hop2AuthxValidForNewPath.get(),
                    "Hop 2 re-computes Authx signature for redirected path"
                            + " /v/relay-node/api/v1/login");
            check(
                    !hop2AuthxWouldMatchOldPath.get(),
                    "Hop 2 Authx differs from Hop 1 path signature");

            // B) Transient code == -2 single automatic retry succeeds
            FnosClient.LoginSession retried =
                    FnosClient.loginSession(entryBase, "nas_admin", "transient_once");
            checkEquals(
                    "fnos_tok_redirected_ok",
                    retried.token,
                    "Transient code=-2 retries once and succeeds");
            checkEquals(2, transientAttempts.get(), "Transient code=-2 invoked target twice");

            // C) Wrong password -> ServiceBusinessException preserves exact message & errorCode
            try {
                FnosClient.loginSession(entryBase, "nas_admin", "wrong_pass");
                check(false, "Wrong password must throw ServiceBusinessException");
            } catch (FnosClient.ServiceBusinessException sbe) {
                checkEquals(
                        Integer.valueOf(100401),
                        Integer.valueOf(sbe.errorCode),
                        "ServiceBusinessException preserves errorCode=100401");
                checkEquals(
                        "账号或密码错误，请核对后重试",
                        sbe.getMessage(),
                        "ServiceBusinessException preserves exact server error message");
            }

            // D) loginFnId rejects invalid / LAN / malicious inputs before opening sockets
            for (String badFnId :
                    new String[] {"", "ab12", LAN_IP_PORT, https("evil.example/alvers")}) {
                try {
                    FnosClient.loginFnId(badFnId, "u", "p");
                    check(false, "loginFnId must reject invalid input: " + badFnId);
                } catch (IOException expected) {
                    check(
                            expected.getMessage() != null
                                    && expected.getMessage().contains("FN ID"),
                            "loginFnId throws explicit FN ID validation message");
                }
            }

            // E) Authenticated API call blocks cross-domain redirect to evil.invalid
            try {
                FnosClient.listMediaDbs(http("127.0.0.1:" + targetPort), "fnos_tok_redirected_ok");
                check(false, "Cross-domain redirect with active token must throw IOException");
            } catch (IOException blocked) {
                check(
                        blocked.getMessage() != null && blocked.getMessage().contains("拦截"),
                        "Cross-domain token redirect intercepted cleanly");
            }
        } finally {
            entryServer.stop(0);
            targetServer.stop(0);
        }

        // 2.4 FnosAccounts persistence lifecycle (save, updateToken, buildSites, remove)
        File acctDir = Files.createTempDirectory("adv-fnos-accts-").toFile();
        try {
            IsolatedTestContext ctx = new IsolatedTestContext(acctDir);
            FnosAccounts.Account a1 = new FnosAccounts.Account();
            a1.fnId = "demouser";
            a1.baseUrl = FnosClient.fnIdRelayBaseUrl("demouser");
            a1.username = "admin";
            a1.password = "secret";
            a1.token = "tok_init";
            FnosAccounts.Account saved = FnosAccounts.save(ctx, a1);
            check(!saved.id.isEmpty(), "FnosAccounts.save assigns account id");
            checkEquals("demouser", FnosAccounts.getById(ctx, saved.id).fnId, "fnId round-trips");

            FnosAccounts.updateToken(ctx, saved.id, "tok_rotated");
            checkEquals(
                    "tok_rotated",
                    FnosAccounts.getByApi(ctx, saved.apiUri()).token,
                    "FnosAccounts.updateToken updates persisted token");

            List<Cms.Site> nasSites = FnosAccounts.buildSites(ctx);
            checkEquals(1, nasSites.size(), "FnosAccounts.buildSites produces 1 NAS site");
            check(
                    nasSites.get(0).name.contains("demouser"),
                    "FN ID site displayName includes fnId when custom name is empty");

            FnosAccounts.remove(ctx, saved.id);
            check(FnosAccounts.list(ctx).isEmpty(), "FnosAccounts.remove deletes account cleanly");
        } finally {
            deleteRecursive(acctDir);
        }
    }

    private static boolean verifyAuthxHeader(
            String authx, String expectedPath, String bodyOrQuery) {
        if (authx == null || authx.isEmpty()) return false;
        Map<String, String> kv = new LinkedHashMap<String, String>();
        for (String part : authx.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                kv.put(part.substring(0, eq), part.substring(eq + 1));
            }
        }
        String nonce = kv.get("nonce");
        String tsStr = kv.get("timestamp");
        if (nonce == null || tsStr == null) return false;
        try {
            long ts = Long.parseLong(tsStr);
            String expected = FnosClient.genAuthx(expectedPath, bodyOrQuery, nonce, ts);
            return expected.equals(authx);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static String firstHeader(HttpExchange ex, String name) {
        String v = ex.getRequestHeaders().getFirst(name);
        return v == null ? "" : v;
    }

    private static String readExchangeBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody();
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeJsonResponse(HttpExchange ex, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    // =========================================================================
    // Scenario 3: Search Group (分组搜索) Strict Isolation & 7 Entry Points
    // =========================================================================

    private static void testSearchGroupStrictIsolationAndAllSevenEntryPoints(Path root)
            throws Exception {
        // 3.1 Re-imported subscription fallback: siteA::11223344 -> siteA::99887766 ONLY,
        // NEVER false-matching siteA_extra::99887766 or siteA2::99887766!
        checkEquals(
                "siteA",
                TvSearchGroupStore.stripStableSuffix("siteA::11223344"),
                "stripStableSuffix strips 8-hex stable suffix");
        checkEquals(
                "siteA_extra",
                TvSearchGroupStore.stripStableSuffix("siteA_extra::99887766"),
                "stripStableSuffix preserves full raw key before ::");
        checkEquals(
                "siteA::not8hex!",
                TvSearchGroupStore.stripStableSuffix("siteA::not8hex!"),
                "stripStableSuffix leaves non-hex suffix intact");

        // Case 3.1A: Real Cms.parseMergedConfig site shape (where Cms.java sets s.originalKey =
        // s.key)
        Cms.Site siteAReimportedMerged =
                makeSite("siteA::99887766", "站点A(重导)", "csp_SiteA", 3, true, null);
        Cms.Site siteAExtra =
                makeSite("siteA_extra::99887766", "站点A扩展", "csp_SiteAExtra", 3, true, null);
        Cms.Site siteA2 = makeSite("siteA2::99887766", "站点A2", "csp_SiteA2", 3, true, null);
        Cms.Site unrelated = makeSite("other::11223344", "其他站点", "csp_Other", 3, true, null);

        TvSearchGroupStore.SearchGroup grpReimport =
                new TvSearchGroupStore.SearchGroup(
                        "grp_reimport",
                        "4K精选",
                        Collections.singletonList("siteA::11223344"),
                        1000L);
        List<Cms.Site> reimportMergedResult =
                TvSearchGroupStore.filterSitesForCustomGroup(
                        Arrays.asList(siteAExtra, siteAReimportedMerged, siteA2, unrelated),
                        grpReimport);
        check(
                !reimportMergedResult.contains(siteAExtra)
                        && !reimportMergedResult.contains(siteA2)
                        && !reimportMergedResult.contains(unrelated),
                "stripStableSuffix fallback NEVER false-matches siteA_extra, siteA2, or unrelated");
        if (reimportMergedResult.isEmpty()) {
            recordFinding(
                    "SEARCH-GROUP-REIMPORT-FALLBACK-BROKEN-BY-SITEID",
                    "TvSearchGroupStore.filterSitesForCustomGroup line 519 computes"
                            + " 'String rawOfSite = !sid.isEmpty() ? sid : stripStableSuffix(key)'."
                            + " Because Cms.Site.siteId() returns originalKey (which Cms.java sets"
                            + " to 'siteA::99887766') or key ('siteA::99887766' when originalKey is"
                            + " empty), sid is NEVER empty and still carries '::99887766', so"
                            + " stripStableSuffix is unreachable and re-imported subscription sites"
                            + " return 0 matches instead of matching 'siteA::99887766'.");
        } else {
            checkEquals(
                    1,
                    reimportMergedResult.size(),
                    "Patched stripStableSuffix fallback matches exactly 1 re-imported site");
            checkEquals(
                    "siteA::99887766",
                    reimportMergedResult.get(0).key,
                    "Patched stripStableSuffix fallback matches siteA::99887766");
        }

        // Case 3.1B: When originalKey carries stripped raw key ("siteA" vs "siteA_extra"),
        // verify exact raw-key equality matches ONLY siteA::99887766 and NEVER
        // siteA_extra::99887766
        Cms.Site siteARawOrig = makeSite("siteA::99887766", "站点A(重导)", "csp_SiteA", 3, true, null);
        siteARawOrig.originalKey = "siteA";
        Cms.Site siteAExtraRawOrig =
                makeSite("siteA_extra::99887766", "站点A扩展", "csp_SiteAExtra", 3, true, null);
        siteAExtraRawOrig.originalKey = "siteA_extra";
        List<Cms.Site> rawOrigFiltered =
                TvSearchGroupStore.filterSitesForCustomGroup(
                        Arrays.asList(siteAExtraRawOrig, siteARawOrig, siteA2, unrelated),
                        grpReimport);
        checkEquals(
                1,
                rawOrigFiltered.size(),
                "Raw-key fallback matches exactly 1 site without prefix collision");
        checkEquals(
                "siteA::99887766",
                rawOrigFiltered.get(0).key,
                "Raw-key fallback matches siteA::99887766 ONLY and never siteA_extra::99887766");
        Cms.Site siteAReimported = siteAReimportedMerged;

        // 3.2 Two distinct subscriptions BOTH having raw key 'wogg' (wogg::11111111 &
        // wogg::22222222),
        // user puts ONLY wogg::11111111 in group -> wogg::22222222 MUST BE EXCLUDED!
        Cms.Site woggSub1 = makeSite("wogg::11111111", "玩偶(主仓)", "csp_WoGG", 3, true, null);
        Cms.Site woggSub2 = makeSite("wogg::22222222", "玩偶(副仓)", "csp_WoGG", 3, true, null);
        TvSearchGroupStore.SearchGroup grpSingleWogg =
                new TvSearchGroupStore.SearchGroup(
                        "grp_wogg1", "主仓玩偶", Collections.singletonList("wogg::11111111"), 2000L);
        List<Cms.Site> woggFiltered =
                TvSearchGroupStore.filterSitesForCustomGroup(
                        Arrays.asList(woggSub1, woggSub2, siteAReimported), grpSingleWogg);
        checkEquals(
                1,
                woggFiltered.size(),
                "Exact hit on wogg::11111111 suppresses raw-key fallback to wogg::22222222");
        checkEquals(
                "wogg::11111111",
                woggFiltered.get(0).key,
                "Only wogg::11111111 is retained; wogg::22222222 is strictly excluded");

        // 3.3 Group whose ALL member sites are disabled/unavailable -> returns emptyList() (0
        // sites),
        // NEVER leaks all sites!
        File grpSandbox = Files.createTempDirectory("adv-search-groups-").toFile();
        try {
            IsolatedTestContext ctx = new IsolatedTestContext(grpSandbox);
            File cfgDir = new File(grpSandbox, "config-store");
            cfgDir.mkdirs();
            MainActivity activity = allocateIsolatedActivity(ctx, cfgDir);

            TvSearchGroupStore.SearchGroup disabledMembersGroup =
                    TvSearchGroupStore.createGroup(
                            activity,
                            "已停用专组",
                            Arrays.asList("disabledOne::aaaaaaaa", "disabledTwo::bbbbbbbb"));
            check(disabledMembersGroup != null, "Created custom search group");
            check(
                    TvSearchGroupStore.setActiveScope(activity, disabledMembersGroup.scopeToken()),
                    "Activated custom search group scope");

            List<Cms.Site> enabledPool =
                    Arrays.asList(woggSub1, woggSub2, siteAReimported, siteAExtra);
            TvSearchGroupStore.State loadedState = TvSearchGroupStore.load(activity);

            List<Cms.Site> byScopeEmpty =
                    TvSearchGroupStore.filterSitesByScope(
                            loadedState, enabledPool, disabledMembersGroup.scopeToken());
            check(
                    byScopeEmpty.isEmpty(),
                    "filterSitesByScope returns emptyList() (0 sites) when all group members are"
                            + " disabled");

            List<Cms.Site> isolatedEmpty =
                    TvSearchGroupStore.isolateSitesForActiveScope(activity, enabledPool);
            check(
                    isolatedEmpty.isEmpty(),
                    "isolateSitesForActiveScope returns emptyList() (0 sites) without leaking other"
                            + " sites");

            List<Cms.Site> globalScreenEmpty =
                    GlobalSearchScreen.filterSitesByScope(
                            activity, enabledPool, disabledMembersGroup.scopeToken());
            check(
                    globalScreenEmpty.isEmpty(),
                    "GlobalSearchScreen.filterSitesByScope returns 0 sites for empty active group");

            List<Cms.Site> popupEmpty =
                    TvDetailAllSourceSearchDialog.resolvePopupSitesForMode(
                            activity,
                            enabledPool,
                            PanSearchHub.MODE_SUBSCRIPTION,
                            disabledMembersGroup.scopeToken());
            check(
                    popupEmpty.isEmpty(),
                    "TvDetailAllSourceSearchDialog.resolvePopupSitesForMode returns 0 sites (zero"
                            + " leakage)");

            // Plain non-custom group name with 0 matching sites must ALSO return emptyList()
            check(
                    TvSearchGroupStore.filterSitesByScope(loadedState, enabledPool, "不存在的线路组")
                            .isEmpty(),
                    "Plain group scope with 0 matching sites returns emptyList()");

            // 3.4 Deleted group ID in activeScope (custom:grp_deleted) -> auto-heals back to all
            // sites
            // Test both via deleteGroup AND via persisted stale custom:grp_deleted on disk!
            check(
                    TvSearchGroupStore.deleteGroup(activity, disabledMembersGroup.id),
                    "deleteGroup removes active custom group");
            checkEquals(
                    "",
                    TvSearchGroupStore.activeScope(activity),
                    "deleteGroup resets activeScope to empty string");
            checkEquals(
                    enabledPool.size(),
                    TvSearchGroupStore.isolateSitesForActiveScope(activity, enabledPool).size(),
                    "After deleteGroup, isolateSitesForActiveScope returns all available sites");

            // Now force-write a stale orphan activeScope ("custom:grp_deleted") into JSON on disk
            // and test both State.fromJson auto-heal and direct State with orphan activeScope
            File stateFile = TvSearchGroupStore.stateFile(cfgDir);
            stateFile.getParentFile().mkdirs();
            JSONObject orphanJson = new JSONObject();
            orphanJson.put("version", 1);
            orphanJson.put("activeScope", "custom:grp_deleted");
            orphanJson.put("groups", new JSONArray());
            Files.write(stateFile.toPath(), orphanJson.toString().getBytes(StandardCharsets.UTF_8));

            List<Cms.Site> healedSites =
                    TvSearchGroupStore.isolateSitesForActiveScope(activity, enabledPool);
            checkEquals(
                    enabledPool.size(),
                    healedSites.size(),
                    "Deleted group ID custom:grp_deleted in persisted state auto-heals to all"
                            + " sites");
            checkEquals(
                    "",
                    TvSearchGroupStore.activeScope(activity),
                    "Orphan custom:grp_deleted auto-healed to empty activeScope");
        } finally {
            deleteRecursive(grpSandbox);
        }

        // 3.5 Verify source-level wiring across all 7 search entry points
        Path pkgDir = root.resolve("android-tv/src/main/java/com/pilipala/marcomovie");
        String homeSrc = readUtf8(pkgDir.resolve("HomeScreen.java"));
        String detailHostSrc = readUtf8(pkgDir.resolve("TvDetailHost.java"));
        String detailPopupSrc = readUtf8(pkgDir.resolve("TvDetailAllSourceSearchDialog.java"));
        String playbackSrc = readUtf8(pkgDir.resolve("PlaybackController.java"));
        String catalogSrc = readUtf8(pkgDir.resolve("CatalogScreen.java"));
        String inPlayerSwSrc = readUtf8(pkgDir.resolve("TvInPlayerSourceSwitcher.java"));
        String globalSearchSrc = readUtf8(pkgDir.resolve("GlobalSearchScreen.java"));
        String mobileShellSrc = readUtf8(pkgDir.resolve("MobileShell.java"));
        String groupDialogSrc = readUtf8(pkgDir.resolve("TvSearchGroupDialog.java"));

        // (1) HomeScreen curated entry routes through TvDetailHost.openCurated
        check(
                homeSrc.contains("TvDetailHost.openCurated("),
                "Entry 1 (HomeScreen): curated recommendations route through"
                        + " TvDetailHost.openCurated");

        // (2) TvDetailHost isolates both collectUserSearchableSites and cardSearchSites + scopes
        // session cache
        check(
                detailHostSrc.contains("TvSearchGroupStore.isolateSitesForActiveScope(a, all)")
                        && detailHostSrc.contains(
                                "TvSearchGroupStore.isolateSitesForActiveScope(a, sites)")
                        && detailHostSrc.contains("activeSessionGroupScope"),
                "Entry 2 (TvDetailHost): collectUserSearchableSites, cardSearchSites, and session"
                        + " cache enforce active search group");

        // (3) TvDetailAllSourceSearchDialog isolates popup sites and syncs activeScope
        check(
                detailPopupSrc.contains("TvSearchGroupStore.activeScope(a)")
                        && detailPopupSrc.contains("GlobalSearchScreen.filterSitesByScope(")
                        && detailPopupSrc.contains("TvSearchGroupStore.setActiveScope(a, next)")
                        && detailPopupSrc.contains("TvDetailHost.onSearchGroupsChanged(a)"),
                "Entry 3 (TvDetailAllSourceSearchDialog): loads, filters, and propagates active"
                        + " search group");

        // (4) PlaybackController cross-source history failover & in-player source switcher isolate
        // via TvDetailHost
        check(
                playbackSrc.contains("CatalogScreen.hasAlternativeHistorySources(")
                        && playbackSrc.contains(
                                "CatalogScreen.resumeHistoryFromAlternativeSources(")
                        && catalogSrc.contains("TvDetailHost.collectUserSearchableSites(a)")
                        && inPlayerSwSrc.contains("TvDetailHost.collectUserSearchableSites(a)"),
                "Entry 4 (PlaybackController + CatalogScreen + TvInPlayerSourceSwitcher):"
                        + " cross-source failover and in-player switching enforce active search group");

        // (5) GlobalSearchScreen enforces strict scope filtering and invalidates snapshot cache on
        // scope change
        check(
                globalSearchSrc.contains("TvSearchGroupStore.filterSitesByScope(")
                        && globalSearchSrc.contains("TvSearchGroupStore.activeScope(a)")
                        && globalSearchSrc.contains("TvDetailHost.onSearchGroupsChanged(activity)"),
                "Entry 5 (GlobalSearchScreen): enforces strict group isolation and cache"
                        + " invalidation");

        // (6) MobileShell search isolates candidate sites via
        // TvSearchGroupStore.isolateSitesForActiveScope
        check(
                mobileShellSrc.contains("TvSearchGroupStore.isolateSitesForActiveScope("),
                "Entry 6 (MobileShell): enforces TvSearchGroupStore.isolateSitesForActiveScope");

        // (7) TvSearchGroupDialog manages custom groups and notifies TvDetailHost +
        // GlobalSearchScreen
        check(
                groupDialogSrc.contains("TvDetailHost.onSearchGroupsChanged(a)")
                        && groupDialogSrc.contains("GlobalSearchScreen.onSearchGroupsChanged(a)")
                        && groupDialogSrc.contains("TvSearchGroupStore.filterSitesForCustomGroup("),
                "Entry 7 (TvSearchGroupDialog): wires group mutations into TvDetailHost and"
                        + " GlobalSearchScreen");
    }

    private static String readUtf8(Path p) throws IOException {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
