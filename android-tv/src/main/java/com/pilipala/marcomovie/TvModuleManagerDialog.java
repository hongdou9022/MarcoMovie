package com.pilipala.marcomovie;

import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
 * TV Module Management Center ("模块管理"): allows users to inspect, install/stage on demand, toggle,
 * pre-download, repair, or reclaim disk space for source runtime modules (CatPaw/Node.js 猫源,
 * CPython 3.11 Python 源, QuickJS + drpy2 脚本源, CatVod JAR/DEX 爬虫源, and System WebView 异步嗅探兜底).
 */
final class TvModuleManagerDialog {
    private TvModuleManagerDialog() {}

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
            if (totalSites <= 0) return "当前尚未导入片源订阅，可按需预装所需运行模块";
            StringBuilder sb = new StringBuilder();
            sb.append("当前订阅共 ").append(totalSites).append(" 站：");
            int parts = 0;
            if (catpawSites > 0) {
                sb.append("猫源 ").append(catpawSites).append(" 站");
                parts++;
            }
            if (pythonSites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("Python ").append(pythonSites).append(" 站");
            }
            if (jsDrpySites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("JS/DRPY ").append(jsDrpySites).append(" 站");
            }
            if (jarSpiderSites > 0) {
                if (parts++ > 0) sb.append(" · ");
                sb.append("JAR ").append(jarSpiderSites).append(" 站");
            }
            if (parts == 0) {
                sb.append("均为直连 CMS / 媒体库源（无需额外扩展模块）");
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

    /**
     * Stages and SHA-256-verifies embedded CatPaw Node host scripts and/or DRPY2 runtime scripts
     * from APK assets into {@code files/catpaw/} on demand.
     */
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

    /**
     * Cleans staged CatPaw/DRPY runtime scripts while preserving user-imported {@code <64-hex>}
     * CatPaw subscription bundles.
     */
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
        return TvWebViewCompat.probe(ctx).displayPackageAndVersion();
    }

    static String statusSummary(MainActivity a) {
        if (a == null || a.prefs == null) return "按需安装与管理猫源、Python、JS/DRPY、JAR 与画质字幕扩展";
        int enabledCount = 0;
        if (TvHardwareCapability.isEffectiveEnabled(a, a.prefs, Prefs.CATPAW_NODE_ENABLED, true)) {
            enabledCount++;
        }
        if (TvHardwareCapability.isEffectiveEnabled(
                a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true)) {
            enabledCount++;
        }
        if (a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)) enabledCount++;
        if (a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) enabledCount++;
        if (TvWebViewCompat.isEffectiveJsFallbackAllowed(a, a.prefs)) enabledCount++;
        boolean pyInstalled = NativePythonEngine.isRuntimeExtracted(a);
        boolean catStaged = isCatPawHostStaged(a);
        int jarCount = CspEngine.cachedJarCount(a);
        int presetInstalled = 0;
        for (TvModuleCatalog.ModuleSpec spec : TvModuleCatalog.presetModules()) {
            if (TvModuleCatalog.isInstalled(a, spec)) presetInstalled++;
        }
        return "核心 "
                + enabledCount
                + "/5 · 扩展 "
                + presetInstalled
                + "/"
                + TvModuleCatalog.presetModules().size()
                + " · 猫源"
                + (catStaged ? "已就绪" : "按需")
                + " · Python"
                + (pyInstalled ? "已安装" : "按需")
                + (jarCount > 0 ? (" · " + jarCount + " JAR") : "");
    }

    private static boolean isActivityAlive(MainActivity a) {
        if (a == null || a.isFinishing()) return false;
        return Build.VERSION.SDK_INT < 17 || !a.isDestroyed();
    }

    static void show(final MainActivity a, final Runnable onChanged) {
        if (a == null || a.isFinishing()) return;
        final Dialog dialog = new TvRemoteDialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().getDecorView().setTag("app-dialog");
            if (a.isTvDevice()) {
                dialog.getWindow().getDecorView().setSystemUiVisibility(5894);
            }
        }

        final LinearLayout panel = a.vertical();
        panel.setTag("tv-module-manager-dialog");
        panel.setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(20));
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        if (a.isTvDevice()) {
            panel.setBackground(
                    TvGlassTier.createLiquidPanel(a, a.dp(22), TvGlassTier.currentTier(a)));
        } else {
            a.glass(panel, 22);
        }

        // Top Header Row
        LinearLayout topRow = a.row();
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = a.vertical();
        TextView titleTv = a.text("模块管理中心", 20f, MainActivity.WHITE);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleCol.addView(titleTv);
        final TextView subtitleTv = a.text("", 12.5f, 0xffb9c5cd);
        titleCol.addView(subtitleTv);
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        final Runnable[] renderCards = new Runnable[1];
        final boolean[] busy = {false};

        final Button smartBtn =
                a.navButton(
                        "⚡ 按当前订阅一键适配",
                        "tv-module-smart-adapt",
                        () -> {
                            if (busy[0]) {
                                a.toast("正在执行模块操作，请稍候…");
                                return;
                            }
                            runSmartAdapt(
                                    a,
                                    dialog,
                                    busy,
                                    () -> {
                                        if (dialog.isShowing() && renderCards[0] != null) {
                                            renderCards[0].run();
                                        }
                                        if (dialog.isShowing() && onChanged != null) {
                                            onChanged.run();
                                        }
                                    });
                        });
        smartBtn.setTextSize(13f);
        smartBtn.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        sLp.rightMargin = a.dp(10);
        topRow.addView(smartBtn, sLp);

        Button closeBtn = a.navButton("完成", "tv-module-close", dialog::dismiss);
        closeBtn.setTextSize(13f);
        closeBtn.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
        topRow.addView(closeBtn, new LinearLayout.LayoutParams(-2, a.dp(38)));

        panel.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 12);

        ScrollView scroll =
                new ScrollView(a) {
                    @Override
                    protected void dispatchDraw(android.graphics.Canvas canvas) {
                        int save = canvas.save();
                        canvas.clipRect(
                                getScrollX(),
                                getScrollY(),
                                getScrollX() + getWidth(),
                                getScrollY() + getHeight());
                        super.dispatchDraw(canvas);
                        canvas.restoreToCount(save);
                    }
                };
        scroll.setTag("scroll-viewport-clip");
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        final LinearLayout listHost = a.vertical();
        listHost.setClipChildren(false);
        listHost.setClipToPadding(false);
        listHost.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(8));
        scroll.addView(listHost, new LinearLayout.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        renderCards[0] =
                () -> {
                    RequirementSummary req = analyzeConfigRequirements(a.config);
                    TvHardwareCapability.Report hwReport = TvHardwareCapability.probe(a);
                    TvWebViewCompat.ProbeResult wvProbe = TvWebViewCompat.probe(a);
                    subtitleTv.setText(
                            req.describeShort() + "\n本机配置：" + hwReport.snapshot.summaryLabel());
                    listHost.removeAllViews();

                    Runnable refreshUi =
                            () -> {
                                if (!isActivityAlive(a)) return;
                                a.closeEngines();
                                if (dialog.isShowing() && renderCards[0] != null) {
                                    renderCards[0].run();
                                }
                                if (dialog.isShowing() && onChanged != null) onChanged.run();
                            };

                    addSectionHeader(a, listHost, "核心片源运行引擎（已按本机硬件自动评估）");

                    // 1. 猫源模块 (CatPaw / Node.js)
                    boolean catEnabled =
                            TvHardwareCapability.isEffectiveEnabled(
                                    a, a.prefs, Prefs.CATPAW_NODE_ENABLED, true);
                    boolean catGuarded = NodeRuntime.isDisabledByCrashGuard(a);
                    boolean catStaged = isCatPawHostStaged(a);
                    int catBundles = countImportedCatPawBundles(a);
                    long catBytes = catPawDiskBytes(a);
                    TvModuleCatalog.Suitability catSuit =
                            TvModuleCatalog.evaluateCoreSuitability(
                                    "catpaw", hwReport, wvProbe, req.catpawSites > 0);
                    String catBadge =
                            !catEnabled
                                    ? "已停用"
                                    : (catGuarded
                                            ? "闪退保护中"
                                            : (catStaged || catBundles > 0 ? "已就绪" : "按需待装"));
                    int catBadgeColor =
                            !catEnabled
                                    ? 0xff9ca3af
                                    : (catGuarded
                                            ? 0xfffbbf24
                                            : (catStaged || catBundles > 0
                                                    ? 0xff34d399
                                                    : 0xff60a5fa));
                    String catMeta =
                            "适配：猫源 catpaw://、.js.md5 / config.js 猫源配置包及 Node 隔离守护源\n"
                                    + "占用："
                                    + formatBytes(catBytes)
                                    + (catBundles > 0 ? (" · 已导入服务包 " + catBundles + " 个") : "")
                                    + (req.catpawSites > 0
                                            ? (" · 当前订阅匹配 " + req.catpawSites + " 站")
                                            : "")
                                    + (!catSuit.note.isEmpty() ? (" · " + catSuit.note) : "")
                                    + (catGuarded
                                            ? (" · 上次启动触发保护("
                                                    + NodeRuntime.crashGuardReason(a)
                                                    + ")，点击安装/修复可重置")
                                            : "");
                    LinearLayout catActions = a.row();
                    addActionBtn(
                            a,
                            catActions,
                            catEnabled ? "停用模块" : "启用模块",
                            "tv-mod-catpaw-toggle",
                            () -> {
                                boolean next = !catEnabled;
                                a.prefs.edit().putBoolean(Prefs.CATPAW_NODE_ENABLED, next).apply();
                                if (next) NodeRuntime.resetCrashGuard(a);
                                refreshUi.run();
                            });
                    addActionBtn(
                            a,
                            catActions,
                            catStaged && !catGuarded ? "校验 / 修复" : "按需安装",
                            "tv-mod-catpaw-install",
                            () -> {
                                if (busy[0]) return;
                                busy[0] = true;
                                a.toast("正在校验并释放猫源运行模块…");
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
                                                            if (!isActivityAlive(a)) return;
                                                            a.toast("猫源模块已安装就绪");
                                                            refreshUi.run();
                                                        });
                                            } catch (Exception e) {
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            if (!isActivityAlive(a)) return;
                                                            a.notice("猫源模块安装失败：" + e.getMessage());
                                                        });
                                            }
                                        });
                            });
                    if (CatPawSettings.available(a)) {
                        addActionBtn(
                                a,
                                catActions,
                                "猫源配置面板",
                                "tv-mod-catpaw-panel",
                                () -> CatPawSettings.choose(a));
                    }
                    if (catStaged) {
                        addActionBtn(
                                a,
                                catActions,
                                "清理运行缓存",
                                "tv-mod-catpaw-clean",
                                () -> {
                                    if (busy[0]) {
                                        a.toast("正在执行其他模块操作，请稍候…");
                                        return;
                                    }
                                    long freed = cleanStagedCatPawRuntime(a, false);
                                    a.toast("已清理猫源运行脚本缓存 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    listHost.addView(
                            buildModuleCard(
                                    a,
                                    "猫源模块 · CatPaw / Node.js",
                                    catBadge,
                                    catBadgeColor,
                                    catSuit,
                                    catMeta,
                                    catActions));

                    // 2. Python 爬虫模块 (CPython 3.11)
                    boolean pyEnabled =
                            TvHardwareCapability.isEffectiveEnabled(
                                    a, a.prefs, Prefs.NATIVE_PYTHON_ENABLED, true);
                    boolean pyAvail = NativePythonEngine.isAvailable();
                    boolean pyExtracted = NativePythonEngine.isRuntimeExtracted(a);
                    boolean pyInMem = NativePythonEngine.isInterpreterLoadedInMemory();
                    long pyBytes = NativePythonEngine.runtimeDiskBytes(a);
                    TvModuleCatalog.Suitability pySuit =
                            !pyAvail
                                    ? new TvModuleCatalog.Suitability(
                                            TvModuleCatalog.SuitabilityTier.UNSUPPORTED,
                                            "当前架构未内置 CPython")
                                    : TvModuleCatalog.evaluateCoreSuitability(
                                            "python", hwReport, wvProbe, req.pythonSites > 0);
                    String pyBadge =
                            !pyAvail
                                    ? "当前架构不支持"
                                    : (!pyEnabled ? "已停用" : (pyExtracted ? "已安装" : "按需待装"));
                    int pyBadgeColor =
                            !pyAvail || !pyEnabled
                                    ? 0xff9ca3af
                                    : (pyExtracted ? 0xff34d399 : 0xff60a5fa);
                    String pyMeta =
                            "适配：.py 爬虫源、py_* 扩展源及本地 Python 脚本（内置 CPython 3.11 + 标准库/证书包）\n"
                                    + "占用："
                                    + (pyExtracted
                                            ? formatBytes(pyBytes)
                                            : "0 B（未释放标准库，点击按需安装或首次打开 py 源自动释放）")
                                    + (req.pythonSites > 0
                                            ? (" · 当前订阅匹配 " + req.pythonSites + " 站")
                                            : "")
                                    + (!pySuit.note.isEmpty() ? (" · " + pySuit.note) : "");
                    LinearLayout pyActions = a.row();
                    addActionBtn(
                            a,
                            pyActions,
                            pyEnabled ? "停用模块" : "启用模块",
                            "tv-mod-py-toggle",
                            () -> {
                                a.prefs
                                        .edit()
                                        .putBoolean(Prefs.NATIVE_PYTHON_ENABLED, !pyEnabled)
                                        .apply();
                                refreshUi.run();
                            });
                    if (pyAvail) {
                        addActionBtn(
                                a,
                                pyActions,
                                pyExtracted ? "修复重装" : "按需安装",
                                "tv-mod-py-install",
                                () -> {
                                    if (busy[0]) return;
                                    busy[0] = true;
                                    a.toast("正在后台解压安装 CPython 3.11 标准库与扩展包…");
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
                                                                if (!isActivityAlive(a)) return;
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
                                                                if (!isActivityAlive(a)) return;
                                                                a.notice(
                                                                        "Python 模块安装失败："
                                                                                + e.getMessage());
                                                            });
                                                }
                                            });
                                });
                        if (pyExtracted || pyBytes > 0L) {
                            addActionBtn(
                                    a,
                                    pyActions,
                                    pyInMem ? "清理脚本缓存" : "卸载释放空间",
                                    "tv-mod-py-clean",
                                    () -> {
                                        if (busy[0]) {
                                            a.toast("正在执行其他模块操作，请稍候…");
                                            return;
                                        }
                                        long freed =
                                                NativePythonEngine.clearExtractedRuntimeFiles(a);
                                        a.toast(
                                                pyInMem
                                                        ? "已清理 Python 脚本缓存 ("
                                                                + formatBytes(freed)
                                                                + ")，核心运行库将在重启后可彻底卸载"
                                                        : "已卸载释放 Python 运行包 ("
                                                                + formatBytes(freed)
                                                                + ")");
                                        refreshUi.run();
                                    });
                        }
                    }
                    listHost.addView(
                            buildModuleCard(
                                    a,
                                    "Python 爬虫模块 · CPython 3.11",
                                    pyBadge,
                                    pyBadgeColor,
                                    pySuit,
                                    pyMeta,
                                    pyActions));

                    // 3. JS / DRPY 脚本模块 (QuickJS + drpy2)
                    boolean jsEnabled =
                            a.prefs.getBoolean(Prefs.JS_DRPY_ENABLED, true)
                                    && a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true);
                    boolean drpyStaged = isDrpyRuntimeStaged(a);
                    long drpyBytes = drpyRuntimeBytes(a);
                    TvModuleCatalog.Suitability jsSuit =
                            TvModuleCatalog.evaluateCoreSuitability(
                                    "js_drpy", hwReport, wvProbe, req.jsDrpySites > 0);
                    String jsBadge = !jsEnabled ? "已停用" : (drpyStaged ? "已就绪" : "按需待装");
                    int jsBadgeColor =
                            !jsEnabled ? 0xff9ca3af : (drpyStaged ? 0xff34d399 : 0xff60a5fa);
                    String jsMeta =
                            "适配：drpy2 / drpy_js 规则源、猫影视 ES6 JS 脚本源 (.js / .mjs) 及 B站/网盘脚本线路\n"
                                    + "占用：QuickJS 内核内置 · DRPY2 运行库 "
                                    + formatBytes(drpyBytes)
                                    + (req.jsDrpySites > 0
                                            ? (" · 当前订阅匹配 " + req.jsDrpySites + " 站")
                                            : "");
                    LinearLayout jsActions = a.row();
                    addActionBtn(
                            a,
                            jsActions,
                            jsEnabled ? "停用模块" : "启用模块",
                            "tv-mod-js-toggle",
                            () -> {
                                boolean next = !jsEnabled;
                                android.content.SharedPreferences.Editor ed =
                                        a.prefs.edit().putBoolean(Prefs.JS_DRPY_ENABLED, next);
                                if (next) ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                                ed.apply();
                                refreshUi.run();
                            });
                    addActionBtn(
                            a,
                            jsActions,
                            drpyStaged ? "校验 / 修复" : "按需安装",
                            "tv-mod-js-install",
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
                                                            if (!isActivityAlive(a)) return;
                                                            a.toast("JS / DRPY2 运行模块已校验就绪");
                                                            refreshUi.run();
                                                        });
                                            } catch (Exception e) {
                                                a.ui.post(
                                                        () -> {
                                                            busy[0] = false;
                                                            if (!isActivityAlive(a)) return;
                                                            a.notice(
                                                                    "DRPY2 校验失败：" + e.getMessage());
                                                        });
                                            }
                                        });
                            });
                    if (drpyStaged) {
                        addActionBtn(
                                a,
                                jsActions,
                                "清理运行缓存",
                                "tv-mod-js-clean",
                                () -> {
                                    if (busy[0]) {
                                        a.toast("正在执行其他模块操作，请稍候…");
                                        return;
                                    }
                                    long freed = cleanStagedCatPawRuntime(a, true);
                                    a.toast("已清理 DRPY2 缓存文件 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    listHost.addView(
                            buildModuleCard(
                                    a,
                                    "JS / DRPY 脚本模块 · QuickJS + drpy2",
                                    jsBadge,
                                    jsBadgeColor,
                                    jsSuit,
                                    jsMeta,
                                    jsActions));

                    // 4. JAR 爬虫模块 (CatVod Spider DEX)
                    boolean cspEnabled = a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true);
                    int jarCached = CspEngine.cachedJarCount(a);
                    long jarBytes = CspEngine.cachedJarBytes(a);
                    TvModuleCatalog.Suitability jarSuit =
                            TvModuleCatalog.evaluateCoreSuitability(
                                    "jar_spider", hwReport, wvProbe, req.jarSpiderSites > 0);
                    String jarBadge =
                            !cspEnabled
                                    ? "已停用"
                                    : (jarCached > 0 ? ("已缓存 " + jarCached + " 个") : "按需加载");
                    int jarBadgeColor =
                            !cspEnabled ? 0xff9ca3af : (jarCached > 0 ? 0xff34d399 : 0xff60a5fa);
                    String jarMeta =
                            "适配：影视仓 / TVBox 通用 csp_* 第三方 Spider JAR / DEX 插件包（支持 SHA-256/MD5 校验）\n"
                                    + "占用："
                                    + formatBytes(jarBytes)
                                    + (req.jarSpiderSites > 0
                                            ? (" · 当前订阅匹配 "
                                                    + req.jarSpiderSites
                                                    + " 站 ("
                                                    + req.distinctJarDeclarations
                                                    + " 个 JAR 包)")
                                            : "");
                    LinearLayout jarActions = a.row();
                    addActionBtn(
                            a,
                            jarActions,
                            cspEnabled ? "停用模块" : "启用模块",
                            "tv-mod-jar-toggle",
                            () -> {
                                a.prefs
                                        .edit()
                                        .putBoolean(Prefs.EXPERIMENTAL_CSP, !cspEnabled)
                                        .apply();
                                refreshUi.run();
                            });
                    if (req.distinctJarDeclarations > 0) {
                        addActionBtn(
                                a,
                                jarActions,
                                "预下载当前源 JAR",
                                "tv-mod-jar-preload",
                                () -> {
                                    if (busy[0]) return;
                                    busy[0] = true;
                                    a.toast("正在预下载并校验当前订阅 Spider JAR…");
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
                                                                if (!isActivityAlive(a)) return;
                                                                a.toast(
                                                                        "已就绪 "
                                                                                + count
                                                                                + " 个 Spider JAR 插件包");
                                                                refreshUi.run();
                                                            });
                                                } catch (Exception e) {
                                                    a.ui.post(
                                                            () -> {
                                                                busy[0] = false;
                                                                if (!isActivityAlive(a)) return;
                                                                a.notice(
                                                                        "JAR 预下载失败："
                                                                                + e.getMessage());
                                                            });
                                                }
                                            });
                                });
                    }
                    if (jarCached > 0 || jarBytes > 0L) {
                        addActionBtn(
                                a,
                                jarActions,
                                "清理 JAR 缓存",
                                "tv-mod-jar-clean",
                                () -> {
                                    if (busy[0]) {
                                        a.toast("正在执行其他模块操作，请稍候…");
                                        return;
                                    }
                                    long freed = CspEngine.clearCachedJars(a);
                                    a.toast("已清理 JAR 插件缓存 (" + formatBytes(freed) + ")");
                                    refreshUi.run();
                                });
                    }
                    listHost.addView(
                            buildModuleCard(
                                    a,
                                    "JAR 爬虫模块 · CatVod Spider",
                                    jarBadge,
                                    jarBadgeColor,
                                    jarSuit,
                                    jarMeta,
                                    jarActions));

                    // 5. WebView 异步嗅探兜底模块
                    boolean wvPrefEnabled = a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true);
                    boolean wvEffective = wvPrefEnabled && wvProbe.safeForJsFallback;
                    TvModuleCatalog.Suitability wvSuit =
                            TvModuleCatalog.evaluateCoreSuitability(
                                    "webview", hwReport, wvProbe, false);
                    String wvBadge =
                            wvProbe.crashGuardTripped
                                    ? "闪退保护中"
                                    : (wvProbe.isLegacyLowChromium()
                                            ? "旧版已保护"
                                            : (wvEffective ? "已启用" : "已停用"));
                    int wvBadgeColor =
                            wvProbe.crashGuardTripped
                                    ? 0xfffbbf24
                                    : (wvProbe.isLegacyLowChromium()
                                            ? 0xfff87171
                                            : (wvEffective ? 0xff34d399 : 0xff9ca3af));
                    String wvMeta =
                            "适配：复杂异步 DOM / WASM 脚本源兜底与网页视频流嗅探解析\n"
                                    + "系统组件："
                                    + wvProbe.displayPackageAndVersion()
                                    + " · "
                                    + wvProbe.statusSummary();
                    LinearLayout wvActions = a.row();
                    addActionBtn(
                            a,
                            wvActions,
                            wvPrefEnabled ? "停用模块" : "启用模块",
                            "tv-mod-wv-toggle",
                            () -> {
                                boolean next = !wvPrefEnabled;
                                a.prefs.edit().putBoolean(Prefs.WEBVIEW_JS_FALLBACK, next).apply();
                                if (next) TvWebViewCompat.resetCrashGuard(a);
                                refreshUi.run();
                            });
                    if (wvProbe.crashGuardTripped) {
                        addActionBtn(
                                a,
                                wvActions,
                                "重置闪退保护",
                                "tv-mod-wv-reset-guard",
                                () -> {
                                    TvWebViewCompat.resetCrashGuard(a);
                                    a.toast("已重置 WebView 闪退保护状态");
                                    refreshUi.run();
                                });
                    }
                    if (!wvProbe.crashGuardTripped && !wvProbe.isLegacyLowChromium()) {
                        addActionBtn(
                                a,
                                wvActions,
                                "清理 WebView 缓存",
                                "tv-mod-wv-clean",
                                () -> {
                                    TvWebViewCompat.GuardToken guard = null;
                                    try {
                                        guard =
                                                TvWebViewCompat.acquireNativeGuard(
                                                        a, "webview_clear_cache");
                                        WebView w =
                                                new WebView(
                                                        TvWebViewCompat.resolveSafeWebViewContext(
                                                                a));
                                        TvWebViewCompat.applyLegacySafety(w);
                                        w.clearCache(true);
                                        w.destroy();
                                        a.toast("已清理 WebView 页面与脚本缓存");
                                    } catch (Throwable e) {
                                        if (TvWebViewCompat.isFatalWebViewThrowable(e)) {
                                            TvWebViewCompat.recordWebViewCrash(a, e.getMessage());
                                        }
                                        a.notice("当前系统 WebView 组件不可用");
                                        refreshUi.run();
                                    } finally {
                                        if (guard != null) guard.close();
                                    }
                                });
                    }
                    listHost.addView(
                            buildModuleCard(
                                    a,
                                    "WebView 异步嗅探模块 · System WebView",
                                    wvBadge,
                                    wvBadgeColor,
                                    wvSuit,
                                    wvMeta,
                                    wvActions));

                    // 6. 可选 Python 扩展依赖包（国内 PyPI 镜像 + SHA-256 校验）
                    addSectionHeader(a, listHost, "Python 爬虫扩展包（清华 / 阿里 / 中科大镜像 · SHA-256 校验）");
                    for (TvModuleCatalog.ModuleSpec spec : TvModuleCatalog.presetModules()) {
                        if (spec.category != TvModuleCatalog.Category.PYTHON_EXT) continue;
                        listHost.addView(
                                buildPresetDownloadCard(
                                        a, spec, hwReport, req.pythonSites > 0, busy, refreshUi));
                    }

                    // 7. 播放器画质与字幕增强模块（国内 CDN 镜像 + SHA-256 校验）
                    addSectionHeader(a, listHost, "播放器画质与字幕增强包（国内 CDN 镜像 · SHA-256 校验）");
                    for (TvModuleCatalog.ModuleSpec spec : TvModuleCatalog.presetModules()) {
                        if (spec.category != TvModuleCatalog.Category.PLAYER_MEDIA) continue;
                        listHost.addView(
                                buildPresetDownloadCard(
                                        a, spec, hwReport, req.pythonSites > 0, busy, refreshUi));
                    }
                };

        renderCards[0].run();

        int width = Math.min(a.dp(880), Math.max(a.dp(540), (int) (a.windowWidth() * 0.84f)));
        int height = Math.min(a.dp(620), Math.max(a.dp(420), (int) (a.windowHeight() * 0.86f)));
        dialog.setContentView(panel);
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(width, height);
        }
        a.ui.post(smartBtn::requestFocus);
    }

    private static void runSmartAdapt(
            final MainActivity a,
            final Dialog dialog,
            final boolean[] busy,
            final Runnable onDoneUi) {
        final Cms.Config cfg = a.config;
        final RequirementSummary req = analyzeConfigRequirements(cfg);
        final TvHardwareCapability.Report hwReport = TvHardwareCapability.probe(a);
        final TvWebViewCompat.ProbeResult wvProbe = TvWebViewCompat.probe(a);
        busy[0] = true;
        a.toast("正在按本机配置与当前订阅一键适配模块…");
        a.worker.execute(
                () -> {
                    final StringBuilder report = new StringBuilder();
                    try {
                        android.content.SharedPreferences.Editor ed = a.prefs.edit();
                        boolean catAllowed =
                                hwReport.catpawNode.supported
                                        || TvHardwareCapability.isBorderlineOverrideEnabled(
                                                a.prefs);
                        boolean pyAllowed =
                                NativePythonEngine.isAvailable()
                                        && (hwReport.nativePython.supported
                                                || TvHardwareCapability.isBorderlineOverrideEnabled(
                                                        a.prefs));
                        if ((req.catpawSites > 0 || !req.needsAnyModule()) && catAllowed) {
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
                        if (req.pythonSites > 0 && pyAllowed) {
                            NativePythonEngine.installOrRepairRuntimeFiles(
                                    a.getApplication(), false);
                            ed.putBoolean(Prefs.NATIVE_PYTHON_ENABLED, true);
                            ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                            report.append("Python ");
                        }
                        int jarsLoaded = 0;
                        if (req.jarSpiderSites > 0 && req.distinctJarDeclarations > 0) {
                            ed.putBoolean(Prefs.EXPERIMENTAL_CSP, true);
                            try {
                                jarsLoaded = CspEngine.preloadConfigJars(a, cfg);
                                report.append("JAR(").append(jarsLoaded).append(") ");
                            } catch (Exception ignored) {
                            }
                        }
                        if (!wvProbe.safeForJsFallback) {
                            ed.putBoolean(Prefs.WEBVIEW_JS_FALLBACK, false);
                            report.append("已开启旧版WebView防闪退 ");
                        }
                        ed.apply();
                        final String doneText =
                                report.length() == 0
                                        ? "当前订阅无需额外扩展模块，已保持精简就绪"
                                        : ("已按本机配置适配：" + report.toString().trim());
                        a.ui.post(
                                () -> {
                                    busy[0] = false;
                                    if (!isActivityAlive(a)) return;
                                    a.closeEngines();
                                    a.toast(doneText);
                                    if (onDoneUi != null) onDoneUi.run();
                                });
                    } catch (Exception e) {
                        a.ui.post(
                                () -> {
                                    busy[0] = false;
                                    if (!isActivityAlive(a)) return;
                                    if (dialog.isShowing()) {
                                        a.notice("一键适配部分模块失败：" + e.getMessage());
                                    } else {
                                        a.toast("一键适配部分模块失败：" + e.getMessage());
                                    }
                                    if (onDoneUi != null) onDoneUi.run();
                                });
                    }
                });
    }

    private static void addSectionHeader(MainActivity a, LinearLayout listHost, String title) {
        TextView tv = a.text(title, 12.5f, 0xff93c5fd);
        tv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = a.dp(6);
        lp.bottomMargin = a.dp(8);
        listHost.addView(tv, lp);
    }

    private static View buildPresetDownloadCard(
            final MainActivity a,
            final TvModuleCatalog.ModuleSpec spec,
            TvHardwareCapability.Report hwReport,
            boolean hasPythonSites,
            final boolean[] busy,
            final Runnable refreshUi) {
        boolean installed = TvModuleCatalog.isInstalled(a, spec);
        long bytes = TvModuleCatalog.installedBytes(a, spec);
        TvModuleCatalog.Suitability suit =
                TvModuleCatalog.evaluatePresetSuitability(spec, hwReport, hasPythonSites);
        String badge = installed ? "已安装" : "可下载";
        int badgeColor = installed ? 0xff34d399 : 0xff60a5fa;
        String meta =
                spec.description
                        + "\n体积："
                        + (installed
                                ? (formatBytes(bytes) + " · 许可 " + spec.license)
                                : (spec.sizeHint + " · 许可 " + spec.license))
                        + (!suit.note.isEmpty() ? (" · " + suit.note) : "");
        LinearLayout actions = a.row();
        boolean blockedUnsupported = suit.tier == TvModuleCatalog.SuitabilityTier.UNSUPPORTED;
        if (!blockedUnsupported) {
            addActionBtn(
                    a,
                    actions,
                    installed ? "校验重装" : "国内镜像安装",
                    "tv-mod-preset-install:" + spec.id,
                    () -> {
                        if (busy[0]) {
                            a.toast("正在执行其他模块操作，请稍候…");
                            return;
                        }
                        busy[0] = true;
                        a.toast("正在通过国内镜像下载并校验 " + spec.title + "…");
                        a.worker.execute(
                                () -> {
                                    try {
                                        TvModuleCatalog.downloadAndInstall(
                                                a,
                                                spec,
                                                msg ->
                                                        AppLog.i(
                                                                "TvModuleCatalog",
                                                                spec.id + " " + msg));
                                        a.ui.post(
                                                () -> {
                                                    busy[0] = false;
                                                    if (!isActivityAlive(a)) return;
                                                    a.toast(
                                                            spec.title
                                                                    + " 已安装并校验通过 ("
                                                                    + formatBytes(
                                                                            TvModuleCatalog
                                                                                    .installedBytes(
                                                                                            a,
                                                                                            spec))
                                                                    + ")");
                                                    refreshUi.run();
                                                });
                                    } catch (Exception e) {
                                        a.ui.post(
                                                () -> {
                                                    busy[0] = false;
                                                    if (!isActivityAlive(a)) return;
                                                    a.notice(
                                                            spec.title + " 安装失败：" + e.getMessage());
                                                });
                                    }
                                });
                    });
        }
        if (installed) {
            addActionBtn(
                    a,
                    actions,
                    "卸载释放",
                    "tv-mod-preset-uninstall:" + spec.id,
                    () -> {
                        if (busy[0]) {
                            a.toast("正在执行其他模块操作，请稍候…");
                            return;
                        }
                        long freed = TvModuleCatalog.uninstallModule(a, spec);
                        a.toast("已卸载 " + spec.title + " (" + formatBytes(freed) + ")");
                        refreshUi.run();
                    });
        }
        return buildModuleCard(a, spec.title, badge, badgeColor, suit, meta, actions);
    }

    private static View buildModuleCard(
            MainActivity a,
            String title,
            String badgeText,
            int badgeColor,
            TvModuleCatalog.Suitability suitability,
            String meta,
            LinearLayout actionsRow) {
        LinearLayout card = a.vertical();
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(16), a.dp(13), a.dp(16), a.dp(13));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(14));
        bg.setColor(0x22ffffff);
        bg.setStroke(Math.max(1, a.dp(1)), 0x26ffffff);
        card.setBackground(bg);

        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleTv = a.text(title, 15.5f, MainActivity.WHITE);
        titleTv.setTypeface(null, Typeface.BOLD);
        header.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        if (suitability != null && suitability.tier != null) {
            TextView suitBadge = a.text(suitability.tier.label, 11f, suitability.tier.color);
            suitBadge.setTypeface(null, Typeface.BOLD);
            suitBadge.setPadding(a.dp(9), a.dp(3), a.dp(9), a.dp(3));
            suitBadge.setBackground(a.bg((suitability.tier.color & 0x00ffffff) | 0x24000000, 999));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.rightMargin = a.dp(6);
            header.addView(suitBadge, slp);
        }

        TextView badge = a.text(badgeText, 11.5f, badgeColor);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        badge.setBackground(a.bg((badgeColor & 0x00ffffff) | 0x26000000, 999));
        header.addView(badge);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView metaTv = a.text(meta, 12.2f, 0xffc7d2dc);
        metaTv.setPadding(0, a.dp(6), 0, a.dp(10));
        card.addView(metaTv, new LinearLayout.LayoutParams(-1, -2));

        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        actionsRow.setClipChildren(false);
        actionsRow.setClipToPadding(false);
        actionsRow.setPadding(0, a.dp(3), 0, a.dp(3));
        card.addView(actionsRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.bottomMargin = a.dp(10);
        card.setLayoutParams(clp);
        return card;
    }

    private static void addActionBtn(
            MainActivity a, LinearLayout row, String label, String tag, Runnable onClick) {
        Button btn = a.navButton(label, tag, onClick);
        btn.setTextSize(12.2f);
        btn.setPadding(a.dp(13), a.dp(5), a.dp(13), a.dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(34));
        lp.rightMargin = a.dp(8);
        row.addView(btn, lp);
    }
}
