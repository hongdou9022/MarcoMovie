package com.pilipala.marcomovie;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.catpaw.CatPawHost;
import com.pilipala.catpaw.NodeRuntime;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Mobile Module Management Bottom Sheet ("模块管理"): allows users to inspect, install/extract on
 * demand, toggle, pre-download, repair, or clean runtime modules to adapt to diverse sources (猫源
 * CatPaw/Node.js, Python CPython 3.11, JS/DRPY QuickJS + drpy2, CatVod JAR/DEX Spider, and System
 * WebView 异步嗅探兜底).
 */
final class MobileModuleManagerSheet {
    private MobileModuleManagerSheet() {}

    static final class RequirementSummary {
        final int totalSites;
        final int catpawSites;
        final int pythonSites;
        final int jsDrpySites;
        final int jarSpiderSites;
        final int distinctJarDeclarations;

        RequirementSummary(
                int totalSites,
                int catpawSites,
                int pythonSites,
                int jsDrpySites,
                int jarSpiderSites,
                int distinctJarDeclarations) {
            this.totalSites = totalSites;
            this.catpawSites = catpawSites;
            this.pythonSites = pythonSites;
            this.jsDrpySites = jsDrpySites;
            this.jarSpiderSites = jarSpiderSites;
            this.distinctJarDeclarations = distinctJarDeclarations;
        }

        boolean needsAnyModule() {
            return catpawSites > 0 || pythonSites > 0 || jsDrpySites > 0 || jarSpiderSites > 0;
        }

        String describeShort() {
            if (totalSites <= 0) return "尚未导入片源订阅，可按需预装猫源、Python、DRPY 或 JAR 模块";
            StringBuilder sb = new StringBuilder();
            sb.append("当前订阅 ").append(totalSites).append(" 站：");
            int parts = 0;
            if (catpawSites > 0) {
                sb.append("猫源 ").append(catpawSites);
                parts++;
            }
            if (pythonSites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("Py ").append(pythonSites);
            }
            if (jsDrpySites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("JS/DRPY ").append(jsDrpySites);
            }
            if (jarSpiderSites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("JAR ").append(jarSpiderSites);
            }
            if (parts == 0) {
                sb.append("直连 CMS / 媒体库源（无需额外模块）");
            }
            return sb.toString();
        }
    }

    static RequirementSummary analyzeConfigRequirements(Cms.Config cfg) {
        if (cfg == null || cfg.sites == null || cfg.sites.isEmpty()) {
            List<String> jars = CspEngine.collectDistinctJarDeclarations(cfg);
            return new RequirementSummary(0, 0, 0, 0, 0, jars.size());
        }
        int total = 0;
        int catpaw = 0;
        int py = 0;
        int jsDrpy = 0;
        int jar = 0;
        for (Cms.Site s : cfg.sites) {
            if (s == null) continue;
            total++;
            String api = s.api == null ? "" : s.api;
            if (api.startsWith("catpaw://") || GuardEngine.eligible(s)) {
                catpaw++;
            } else if (NativePythonEngine.eligible(s)) {
                py++;
            } else if (DrpyEngine.eligible(s) || JsEngine.eligible(s)) {
                jsDrpy++;
            } else if (CspEngine.eligible(s)) {
                jar++;
            }
        }
        int jarDecls = CspEngine.collectDistinctJarDeclarations(cfg).size();
        return new RequirementSummary(total, catpaw, py, jsDrpy, jar, jarDecls);
    }

    static String formatBytes(long bytes) {
        if (bytes <= 0L) return "0 B";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    static boolean isCatPawHostStaged(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return false;
        File root = new File(ctx.getFilesDir(), "catpaw");
        return new File(root, "host.cjs").isFile() && new File(root, "fetch.cjs").isFile();
    }

    static boolean isDrpyRuntimeStaged(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return false;
        File root = new File(ctx.getFilesDir(), "catpaw");
        return new File(root, "drpy-worker.cjs").isFile()
                && new File(root, "drpy-core.js").isFile()
                && new File(root, "drpy-dependencies.js").isFile();
    }

    static int countImportedCatPawBundles(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0;
        File root = new File(ctx.getFilesDir(), "catpaw");
        File[] children = root.listFiles();
        if (children == null) return 0;
        int count = 0;
        for (File c : children) {
            if (c != null
                    && c.isDirectory()
                    && c.getName().matches("[a-f0-9]{64}")
                    && (new File(c, "index.cjs").isFile() || new File(c, "drpy.json").isFile())) {
                count++;
            }
        }
        return count;
    }

    static long catPawDiskBytes(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0L;
        return computeFileBytes(new File(ctx.getFilesDir(), "catpaw"));
    }

    static long drpyRuntimeBytes(Context ctx) {
        if (ctx == null || ctx.getFilesDir() == null) return 0L;
        File root = new File(ctx.getFilesDir(), "catpaw");
        File[] files = root.listFiles();
        if (files == null) return 0L;
        long sum = 0L;
        for (File f : files) {
            if (f != null && f.isFile() && f.getName().startsWith("drpy-")) {
                sum += Math.max(0L, f.length());
            }
        }
        return sum;
    }

    private static long computeFileBytes(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return Math.max(0L, f.length());
        long sum = 0L;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) sum += computeFileBytes(c);
        }
        return sum;
    }

    static void stageCatPawAndDrpyAssets(Context ctx, boolean includeNodeHost) throws Exception {
        if (ctx == null || ctx.getFilesDir() == null) {
            throw new IOException("应用存储目录不可用");
        }
        File root = new File(ctx.getFilesDir(), "catpaw");
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("无法创建 CatPaw 模块目录");
        }
        if (includeNodeHost) {
            for (String name : new String[] {"host.cjs", "fetch.cjs"}) {
                byte[] data = readAssetBytes(ctx, "catpaw/" + name, 1024 * 1024);
                writeAtomic(new File(root, name), data);
            }
        }
        JSONObject manifest =
                new JSONObject(
                        new String(readAssetBytes(ctx, "catpaw/drpy-assets.json", 65536), "UTF-8"));
        if (manifest.optInt("version") != 1
                || !CatPawHost.DRPY_RUNTIME.equals(manifest.optString("runtime"))) {
            throw new IOException("DRPY 运行资源版本不匹配");
        }
        JSONArray files = manifest.getJSONArray("files");
        for (int i = 0; i < files.length(); i++) {
            JSONObject entry = files.getJSONObject(i);
            String name = entry.getString("name");
            long expectedSize = entry.optLong("bytes", -1L);
            if (!name.matches("drpy[-A-Za-z0-9._]+") || "drpy-assets.json".equals(name)) {
                throw new IOException("DRPY 运行资源名称无效: " + name);
            }
            byte[] data = readAssetBytes(ctx, "catpaw/" + name, 4 * 1024 * 1024);
            if (data.length != expectedSize || !sha256Hex(data).equals(entry.optString("sha256"))) {
                throw new IOException("DRPY 运行资源 SHA-256 校验失败: " + name);
            }
            writeAtomic(new File(root, name), data);
        }
    }

    static long cleanStagedCatPawRuntime(Context ctx, boolean onlyDrpy) {
        if (ctx == null || ctx.getFilesDir() == null) return 0L;
        File root = new File(ctx.getFilesDir(), "catpaw");
        File[] files = root.listFiles();
        if (files == null) return 0L;
        long freed = 0L;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            boolean match =
                    onlyDrpy
                            ? name.startsWith("drpy-")
                            : (name.equals("host.cjs")
                                    || name.equals("fetch.cjs")
                                    || name.startsWith("drpy-"));
            if (match) {
                long len = Math.max(0L, f.length());
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }

    private static byte[] readAssetBytes(Context ctx, String assetPath, int maxBytes)
            throws IOException {
        try (InputStream in = ctx.getAssets().open(assetPath);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxBytes) {
                    throw new IOException("模块资源超出大小限制: " + assetPath);
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAtomic(File dst, byte[] data) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(dst)) {
            out.write(data);
            out.getFD().sync();
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    static String detectWebViewVersionSummary(Context ctx) {
        if (ctx == null) return "未检测";
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PackageInfo info = WebView.getCurrentWebViewPackage();
                if (info != null) {
                    String ver = info.versionName == null ? "" : info.versionName;
                    return info.packageName + (ver.isEmpty() ? "" : " (" + ver + ")");
                }
            } catch (Throwable ignored) {
            }
        }
        return "Android System WebView";
    }

    static String statusSummary(MainActivity a) {
        if (a == null || a.prefs == null) return "按需安装";
        int enabled = 0;
        if (a.prefs.getBoolean(Prefs.CATPAW_NODE_ENABLED, true)) enabled++;
        if (a.prefs.getBoolean(Prefs.NATIVE_PYTHON_ENABLED, true)) enabled++;
        if (a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)) enabled++;
        if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) enabled++;
        if (a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true)) enabled++;
        boolean pyReady = NativePythonEngine.isRuntimeExtracted(a);
        int jars = CspEngine.cachedJarCount(a);
        if (pyReady && jars > 0) return enabled + "/5 · Py+JAR";
        if (pyReady) return enabled + "/5 · Py已装";
        return enabled + "/5 按需";
    }

    static void show(final MainActivity a, final Runnable onChanged) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final LinearLayout content = a.vertical();
        content.setTag("mobile-module-manager-sheet");
        content.setPadding(0, a.dp(2), 0, a.dp(8));

        final TextView reqSummaryTv = a.text("", 12.2f, p.textSecondary);
        reqSummaryTv.setPadding(a.dp(2), 0, a.dp(2), a.dp(8));
        content.addView(reqSummaryTv, new LinearLayout.LayoutParams(-1, -2));

        final boolean[] busy = {false};
        final Runnable[] renderCards = new Runnable[1];

        final TextView smartAdaptBtn = a.text("⚡ 按当前订阅一键适配所需模块", 13f, p.accentOnFill);
        smartAdaptBtn.setTag("mobile-module-smart-adapt");
        smartAdaptBtn.setTypeface(null, Typeface.BOLD);
        smartAdaptBtn.setGravity(Gravity.CENTER);
        smartAdaptBtn.setBackground(MobileTheme.accentPillBg(a, 12));
        smartAdaptBtn.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        MobileMotion.bindPress(smartAdaptBtn, 0.96f);
        smartAdaptBtn.setOnClickListener(
                v -> {
                    if (busy[0]) {
                        a.toast("正在执行模块操作，请稍候…");
                        return;
                    }
                    runSmartAdapt(
                            a,
                            busy,
                            () -> {
                                if (renderCards[0] != null) renderCards[0].run();
                                if (onChanged != null) onChanged.run();
                            });
                });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.bottomMargin = a.dp(12);
        content.addView(smartAdaptBtn, sLp);

        final LinearLayout cardsHost = a.vertical();
        content.addView(cardsHost, new LinearLayout.LayoutParams(-1, -2));

        renderCards[0] =
                () -> {
                    RequirementSummary req = analyzeConfigRequirements(a.config);
                    reqSummaryTv.setText(req.describeShort());
                    cardsHost.removeAllViews();

                    Runnable refreshUi =
                            () -> {
                                a.closeEngines();
                                if (renderCards[0] != null) renderCards[0].run();
                                if (onChanged != null) onChanged.run();
                            };

                    // 1. 猫源模块 (CatPaw / Node.js)
                    boolean catEnabled = a.prefs.getBoolean(Prefs.CATPAW_NODE_ENABLED, true);
                    boolean catGuarded = NodeRuntime.isDisabledByCrashGuard(a);
                    boolean catStaged = isCatPawHostStaged(a);
                    int catBundles = countImportedCatPawBundles(a);
                    long catBytes = catPawDiskBytes(a);
                    String catBadge =
                            !catEnabled
                                    ? "已停用"
                                    : (catGuarded
                                            ? "闪退保护中"
                                            : (catStaged || catBundles > 0 ? "已就绪" : "按需待装"));
                    int catBadgeColor =
                            !catEnabled
                                    ? p.textTertiary
                                    : (catGuarded
                                            ? 0xfff59e0b
                                            : (catStaged ? 0xff10b981 : p.accent));
                    String catMeta =
                            "适配猫源 catpaw://、.js.md5 / config.js 猫源包及 Node 守护源\n"
                                    + "占用 "
                                    + formatBytes(catBytes)
                                    + (catBundles > 0 ? (" · 服务包 " + catBundles + " 个") : "")
                                    + (req.catpawSites > 0
                                            ? (" · 当前订阅 " + req.catpawSites + " 站")
                                            : "")
                                    + (catGuarded ? " · 点击安装/修复可解除闪退保护" : "");
                    LinearLayout catActions = a.row();
                    addPillAction(
                            a,
                            p,
                            catActions,
                            catEnabled ? "停用" : "启用",
                            "mm-catpaw-toggle",
                            false,
                            () -> {
                                boolean next = !catEnabled;
                                a.prefs.edit().putBoolean(Prefs.CATPAW_NODE_ENABLED, next).apply();
                                if (next) NodeRuntime.resetCrashGuard(a);
                                refreshUi.run();
                            });
                    addPillAction(
                            a,
                            p,
                            catActions,
                            catStaged && !catGuarded ? "修复" : "按需安装",
                            "mm-catpaw-install",
                            !catStaged || catGuarded,
                            () -> {
                                if (busy[0]) return;
                                busy[0] = true;
                                a.toast("正在校验并安装猫源模块…");
                                a.worker.execute(
                                        () -> {
                                            try {
                                                NodeRuntime.resetCrashGuard(a);
                                                stageCatPawAndDrpyAssets(a, true);
                                                a.prefs
                                                        .edit()
                                                        .putBoolean(Prefs.CATPAW_NODE_ENABLED, true)
                                                        .apply();
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            a.toast("猫源模块已安装就绪");
                                                            refreshUi.run();
                                                        });
                                            } catch (Exception e) {
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            a.notice("猫源安装失败：" + e.getMessage());
                                                        });
                                            }
                                        });
                            });
                    if (CatPawSettings.available(a)) {
                        addPillAction(
                                a,
                                p,
                                catActions,
                                "猫源配置",
                                "mm-catpaw-panel",
                                false,
                                () -> CatPawSettings.choose(a));
                    }
                    if (catStaged) {
                        addPillAction(
                                a,
                                p,
                                catActions,
                                "清理缓存",
                                "mm-catpaw-clean",
                                false,
                                () -> {
                                    long freed = cleanStagedCatPawRuntime(a, false);
                                    a.toast("已清理猫源运行缓存 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    cardsHost.addView(
                            buildMobileCard(
                                    a,
                                    p,
                                    "猫源模块 · CatPaw / Node.js",
                                    catBadge,
                                    catBadgeColor,
                                    catMeta,
                                    catActions));

                    // 2. Python 爬虫模块 (CPython 3.11)
                    boolean pyEnabled = a.prefs.getBoolean(Prefs.NATIVE_PYTHON_ENABLED, true);
                    boolean pyAvail = NativePythonEngine.isAvailable();
                    boolean pyExtracted = NativePythonEngine.isRuntimeExtracted(a);
                    boolean pyInMem = NativePythonEngine.isInterpreterLoadedInMemory();
                    long pyBytes = NativePythonEngine.runtimeDiskBytes(a);
                    String pyBadge =
                            !pyAvail
                                    ? "不支持"
                                    : (!pyEnabled ? "已停用" : (pyExtracted ? "已安装" : "按需待装"));
                    int pyBadgeColor =
                            !pyAvail || !pyEnabled
                                    ? p.textTertiary
                                    : (pyExtracted ? 0xff10b981 : p.accent);
                    String pyMeta =
                            "适配 .py 爬虫源、py_* 扩展源与本地 Python 脚本 (内置 CPython 3.11)\n"
                                    + "占用 "
                                    + (pyExtracted ? formatBytes(pyBytes) : "0 B（按需释放标准库与依赖）")
                                    + (req.pythonSites > 0
                                            ? (" · 当前订阅 " + req.pythonSites + " 站")
                                            : "");
                    LinearLayout pyActions = a.row();
                    addPillAction(
                            a,
                            p,
                            pyActions,
                            pyEnabled ? "停用" : "启用",
                            "mm-py-toggle",
                            false,
                            () -> {
                                a.prefs
                                        .edit()
                                        .putBoolean(Prefs.NATIVE_PYTHON_ENABLED, !pyEnabled)
                                        .apply();
                                refreshUi.run();
                            });
                    if (pyAvail) {
                        addPillAction(
                                a,
                                p,
                                pyActions,
                                pyExtracted ? "修复重装" : "按需安装",
                                "mm-py-install",
                                !pyExtracted,
                                () -> {
                                    if (busy[0]) return;
                                    busy[0] = true;
                                    a.toast("正在解压安装 CPython 3.11 标准库…");
                                    a.worker.execute(
                                            () -> {
                                                try {
                                                    NativePythonEngine.installOrRepairRuntimeFiles(
                                                            a.getApplication(), true);
                                                    a.prefs
                                                            .edit()
                                                            .putBoolean(
                                                                    Prefs.NATIVE_PYTHON_ENABLED,
                                                                    true)
                                                            .apply();
                                                    a.ui.post(
                                                            () -> {
                                                                busy[0] = false;
                                                                a.toast(
                                                                        "Python 3.11 模块安装完成 ("
                                                                                + formatBytes(
                                                                                        NativePythonEngine
                                                                                                .runtimeDiskBytes(
                                                                                                        a))
                                                                                + ")");
                                                                refreshUi.run();
                                                            });
                                                } catch (Exception e) {
                                                    a.ui.post(
                                                            () -> {
                                                                busy[0] = false;
                                                                a.notice(
                                                                        "Python 安装失败："
                                                                                + e.getMessage());
                                                            });
                                                }
                                            });
                                });
                        if (pyExtracted || pyBytes > 0L) {
                            addPillAction(
                                    a,
                                    p,
                                    pyActions,
                                    pyInMem ? "清理脚本" : "卸载释放",
                                    "mm-py-clean",
                                    false,
                                    () -> {
                                        long freed =
                                                NativePythonEngine.clearExtractedRuntimeFiles(a);
                                        a.toast(
                                                pyInMem
                                                        ? "已清理脚本缓存 ("
                                                                + formatBytes(freed)
                                                                + ")，核心运行库重启后可卸载"
                                                        : "已卸载释放 Python 运行包 ("
                                                                + formatBytes(freed)
                                                                + ")");
                                        refreshUi.run();
                                    });
                        }
                    }
                    cardsHost.addView(
                            buildMobileCard(
                                    a,
                                    p,
                                    "Python 爬虫模块 · CPython 3.11",
                                    pyBadge,
                                    pyBadgeColor,
                                    pyMeta,
                                    pyActions));

                    // 3. JS / DRPY 脚本模块 (QuickJS + drpy2)
                    boolean jsEnabled =
                            a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)
                                    && a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true);
                    boolean drpyStaged = isDrpyRuntimeStaged(a);
                    long drpyBytes = drpyRuntimeBytes(a);
                    String jsBadge = !jsEnabled ? "已停用" : (drpyStaged ? "已就绪" : "按需待装");
                    int jsBadgeColor =
                            !jsEnabled ? p.textTertiary : (drpyStaged ? 0xff10b981 : p.accent);
                    String jsMeta =
                            "适配 drpy2 / drpy_js 规则、猫影视 ES6 JS 源 (.js/.mjs) 及 B站/网盘脚本源\n"
                                    + "QuickJS 内置 · DRPY2 运行库 "
                                    + formatBytes(drpyBytes)
                                    + (req.jsDrpySites > 0
                                            ? (" · 当前订阅 " + req.jsDrpySites + " 站")
                                            : "");
                    LinearLayout jsActions = a.row();
                    addPillAction(
                            a,
                            p,
                            jsActions,
                            jsEnabled ? "停用" : "启用",
                            "mm-js-toggle",
                            false,
                            () -> {
                                boolean next = !jsEnabled;
                                android.content.SharedPreferences.Editor ed =
                                        a.prefs.edit().putBoolean(Prefs.JS_DRPY_ENABLED, next);
                                if (next) ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                                ed.apply();
                                refreshUi.run();
                            });
                    addPillAction(
                            a,
                            p,
                            jsActions,
                            drpyStaged ? "校验修复" : "按需安装",
                            "mm-js-install",
                            !drpyStaged,
                            () -> {
                                if (busy[0]) return;
                                busy[0] = true;
                                a.worker.execute(
                                        () -> {
                                            try {
                                                stageCatPawAndDrpyAssets(a, false);
                                                a.prefs
                                                        .edit()
                                                        .putBoolean(Prefs.JS_DRPY_ENABLED, true)
                                                        .putBoolean(Prefs.EXPERIMENTAL_CSP, true)
                                                        .apply();
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            a.toast("JS / DRPY2 运行模块已就绪");
                                                            refreshUi.run();
                                                        });
                                            } catch (Exception e) {
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            a.notice(
                                                                    "DRPY2 校验失败：" + e.getMessage());
                                                        });
                                            }
                                        });
                            });
                    if (drpyStaged) {
                        addPillAction(
                                a,
                                p,
                                jsActions,
                                "清理缓存",
                                "mm-js-clean",
                                false,
                                () -> {
                                    long freed = cleanStagedCatPawRuntime(a, true);
                                    a.toast("已清理 DRPY2 运行缓存 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    cardsHost.addView(
                            buildMobileCard(
                                    a,
                                    p,
                                    "JS / DRPY 脚本模块 · QuickJS + drpy2",
                                    jsBadge,
                                    jsBadgeColor,
                                    jsMeta,
                                    jsActions));

                    // 4. JAR 爬虫模块 (CatVod Spider DEX)
                    boolean cspEnabled = a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true);
                    int jarCached = CspEngine.cachedJarCount(a);
                    long jarBytes = CspEngine.cachedJarBytes(a);
                    String jarBadge =
                            !cspEnabled
                                    ? "已停用"
                                    : (jarCached > 0 ? ("已缓存 " + jarCached + " 个") : "按需加载");
                    int jarBadgeColor =
                            !cspEnabled ? p.textTertiary : (jarCached > 0 ? 0xff10b981 : p.accent);
                    String jarMeta =
                            "适配影视仓 / TVBox 通用 csp_* Spider JAR / DEX 插件包\n"
                                    + "占用 "
                                    + formatBytes(jarBytes)
                                    + (req.jarSpiderSites > 0
                                            ? (" · 当前订阅 "
                                                    + req.jarSpiderSites
                                                    + " 站 ("
                                                    + req.distinctJarDeclarations
                                                    + " 个 JAR)")
                                            : "");
                    LinearLayout jarActions = a.row();
                    addPillAction(
                            a,
                            p,
                            jarActions,
                            cspEnabled ? "停用" : "启用",
                            "mm-jar-toggle",
                            false,
                            () -> {
                                a.prefs
                                        .edit()
                                        .putBoolean(Prefs.EXPERIMENTAL_CSP, !cspEnabled)
                                        .apply();
                                refreshUi.run();
                            });
                    if (req.distinctJarDeclarations > 0) {
                        addPillAction(
                                a,
                                p,
                                jarActions,
                                "预下载 JAR",
                                "mm-jar-preload",
                                jarCached == 0,
                                () -> {
                                    if (busy[0]) return;
                                    busy[0] = true;
                                    a.toast("正在预下载当前订阅 Spider JAR…");
                                    final Cms.Config cfgSnap = a.config;
                                    a.worker.execute(
                                            () -> {
                                                try {
                                                    int count =
                                                            CspEngine.preloadConfigJars(a, cfgSnap);
                                                    a.prefs
                                                            .edit()
                                                            .putBoolean(
                                                                    Prefs.EXPERIMENTAL_CSP, true)
                                                            .apply();
                                                    a.ui.post(
                                                            () -> {
                                                                busy[0] = false;
                                                                a.toast(
                                                                        "已缓存 "
                                                                                + count
                                                                                + " 个 Spider JAR 插件包");
                                                                refreshUi.run();
                                                            });
                                                } catch (Exception e) {
                                                    a.ui.post(
                                                            () -> {
                                                                busy[0] = false;
                                                                a.notice(
                                                                        "JAR 预下载失败："
                                                                                + e.getMessage());
                                                            });
                                                }
                                            });
                                });
                    }
                    if (jarCached > 0 || jarBytes > 0L) {
                        addPillAction(
                                a,
                                p,
                                jarActions,
                                "清理 JAR",
                                "mm-jar-clean",
                                false,
                                () -> {
                                    long freed = CspEngine.clearCachedJars(a);
                                    a.toast("已清理 JAR 插件缓存 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    cardsHost.addView(
                            buildMobileCard(
                                    a,
                                    p,
                                    "JAR 爬虫模块 · CatVod Spider",
                                    jarBadge,
                                    jarBadgeColor,
                                    jarMeta,
                                    jarActions));

                    // 5. WebView 异步嗅探兜底模块
                    boolean wvEnabled = a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true);
                    String wvPkg = detectWebViewVersionSummary(a);
                    String wvBadge = wvEnabled ? "已启用" : "已停用";
                    int wvBadgeColor = wvEnabled ? 0xff10b981 : p.textTertiary;
                    String wvMeta = "适配复杂异步 DOM / WASM 脚本源兜底与网页视频流嗅探\n系统组件：" + wvPkg;
                    LinearLayout wvActions = a.row();
                    addPillAction(
                            a,
                            p,
                            wvActions,
                            wvEnabled ? "停用" : "启用",
                            "mm-wv-toggle",
                            false,
                            () -> {
                                a.prefs
                                        .edit()
                                        .putBoolean(Prefs.WEBVIEW_JS_FALLBACK, !wvEnabled)
                                        .apply();
                                refreshUi.run();
                            });
                    addPillAction(
                            a,
                            p,
                            wvActions,
                            "清理缓存",
                            "mm-wv-clean",
                            false,
                            () -> {
                                try {
                                    WebView w = new WebView(a);
                                    w.clearCache(true);
                                    w.destroy();
                                    a.toast("已清理 WebView 缓存");
                                } catch (Throwable e) {
                                    a.notice("当前系统 WebView 不可用");
                                }
                            });
                    cardsHost.addView(
                            buildMobileCard(
                                    a,
                                    p,
                                    "WebView 异步嗅探 · System WebView",
                                    wvBadge,
                                    wvBadgeColor,
                                    wvMeta,
                                    wvActions));
                };

        renderCards[0].run();

        MobileBottomSheet.showHandle(
                a, "模块管理", "按需安装猫源、Python、JS/DRPY 与 JAR 爬虫扩展模块", null, null, content, true);
    }

    private static void runSmartAdapt(
            final MainActivity a, final boolean[] busy, final Runnable onDoneUi) {
        final Cms.Config cfg = a.config;
        final RequirementSummary req = analyzeConfigRequirements(cfg);
        busy[0] = true;
        a.toast("正在检测并按需安装当前订阅所需模块…");
        a.worker.execute(
                () -> {
                    final StringBuilder report = new StringBuilder();
                    try {
                        android.content.SharedPreferences.Editor ed = a.prefs.edit();
                        if (req.catpawSites > 0 || !req.needsAnyModule()) {
                            NodeRuntime.resetCrashGuard(a);
                            stageCatPawAndDrpyAssets(a, true);
                            ed.putBoolean(Prefs.CATPAW_NODE_ENABLED, true);
                            report.append("猫源 ");
                        }
                        if (req.jsDrpySites > 0 || !req.needsAnyModule()) {
                            if (req.catpawSites <= 0 && req.needsAnyModule()) {
                                stageCatPawAndDrpyAssets(a, false);
                            }
                            ed.putBoolean(Prefs.JS_DRPY_ENABLED, true);
                            ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                            report.append("JS/DRPY ");
                        }
                        if (req.pythonSites > 0 && NativePythonEngine.isAvailable()) {
                            NativePythonEngine.installOrRepairRuntimeFiles(
                                    a.getApplication(), false);
                            ed.putBoolean(Prefs.NATIVE_PYTHON_ENABLED, true);
                            ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                            report.append("Python ");
                        }
                        if (req.jarSpiderSites > 0 && req.distinctJarDeclarations > 0) {
                            ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                            try {
                                int jars = CspEngine.preloadConfigJars(a, cfg);
                                report.append("JAR(").append(jars).append(") ");
                            } catch (Exception ignored) {
                            }
                        }
                        ed.apply();
                        final String doneText =
                                report.length() == 0
                                        ? "当前订阅无需额外扩展模块，已保持精简就绪"
                                        : ("已按需就绪模块：" + report.toString().trim());
                        a.ui.post(
                                () -> {
                                    busy[0] = false;
                                    a.closeEngines();
                                    a.toast(doneText);
                                    if (onDoneUi != null) onDoneUi.run();
                                });
                    } catch (Exception e) {
                        a.ui.post(
                                () -> {
                                    busy[0] = false;
                                    a.notice("一键适配部分模块失败：" + e.getMessage());
                                    if (onDoneUi != null) onDoneUi.run();
                                });
                    }
                });
    }

    private static View buildMobileCard(
            MainActivity a,
            MobileTheme.Palette p,
            String title,
            String badgeText,
            int badgeColor,
            String meta,
            LinearLayout actionsRow) {
        LinearLayout card = a.vertical();
        card.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(14));
        bg.setColor(p.bgCard);
        bg.setStroke(MobileTheme.hairlinePx(a), p.hairline);
        card.setBackground(bg);

        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = a.text(title, 14.5f, p.textPrimary);
        titleTv.setTypeface(null, Typeface.BOLD);
        header.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badge = a.text(badgeText, 11f, badgeColor);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(a.dp(999));
        badgeBg.setColor((badgeColor & 0x00ffffff) | 0x22000000);
        badge.setBackground(badgeBg);
        header.addView(badge);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView metaTv = a.text(meta, 12f, p.textSecondary);
        metaTv.setPadding(0, a.dp(6), 0, a.dp(10));
        card.addView(metaTv, new LinearLayout.LayoutParams(-1, -2));

        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(actionsRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private static void addPillAction(
            MainActivity a,
            MobileTheme.Palette p,
            LinearLayout row,
            String label,
            String tag,
            boolean primary,
            Runnable onClick) {
        TextView btn = a.text(label, 12f, primary ? p.accentOnFill : p.textPrimary);
        btn.setTag(tag);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        btn.setBackground(
                primary ? MobileTheme.accentPillBg(a, 999) : MobileTheme.subtleBg(a, 999));
        MobileMotion.bindPress(btn, 0.94f);
        btn.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(32));
        lp.rightMargin = a.dp(7);
        row.addView(btn, lp);
    }
}
