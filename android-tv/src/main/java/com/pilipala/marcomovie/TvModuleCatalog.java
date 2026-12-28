// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * TV Module Catalog & hardened China-mirror downloader for optional Python extension wheels,
 * Anime4K GLSL super-resolution shaders, and CJK subtitle fonts.
 *
 * <p>Every downloadable artifact is pinned to an immutable version with a live-verified SHA-256
 * digest, bounded streaming download, Zip-Slip / zip-bomb protection, and atomic install/uninstall
 * strictly under {@code filesDir}. Never modifies {@link Prefs#KEYS} (stays at 46 keys).
 */
final class TvModuleCatalog {
    static final String MODULES_ROOT_DIR = "modules_v1";
    static final String SHADERS_SUBDIR = "shaders";
    static final String FONTS_SUBDIR = "fonts";
    static final String PY_EXT_PACKAGES_REL = "modules_v1/py-ext-packages";
    static final String CJK_SUBTITLE_FONT_FILE = "LXGWWenKaiLite-Regular.ttf";
    static final String CJK_SUBTITLE_DEFAULT_FONT_FILE = "subfont.ttf";
    static final String CJK_SUBTITLE_FONT_FAMILY = "LXGW WenKai Lite";
    static final String ANIME4K_RESTORE_FILE = "Anime4K_Restore_CNN_S.glsl";
    static final String ANIME4K_UPSCALE_M_FILE = "Anime4K_Upscale_CNN_x2_M.glsl";

    static final String ID_PY_HTML5LIB = "py_html5lib";
    static final String ID_PY_JSONPATH = "py_jsonpath";
    static final String ID_PY_MEDIA_UTILS = "py_media_utils";
    static final String ID_MPV_ANIME4K_PACK = "mpv_anime4k_pack";
    static final String ID_MPV_CJK_FONT = "mpv_cjk_font";

    static final long MAX_ARTIFACT_BYTES = 20L * 1024L * 1024L;
    static final long MAX_WHEEL_UNCOMPRESSED_BYTES = 32L * 1024L * 1024L;
    static final int MAX_WHEEL_ENTRIES = 2048;
    static final int MAX_REDIRECT_HOPS = 5;

    private static final java.util.concurrent.ConcurrentHashMap<String, Object> MODULE_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Object lockForModule(String moduleId) {
        String key = moduleId == null ? "" : moduleId;
        Object existing = MODULE_LOCKS.get(key);
        if (existing != null) return existing;
        Object created = new Object();
        Object prev = MODULE_LOCKS.putIfAbsent(key, created);
        return prev != null ? prev : created;
    }

    private static File appFilesDir(Context ctx) {
        if (ctx == null) return null;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        return appCtx.getFilesDir();
    }

    static final String[] PYPI_CHINA_MIRRORS = {
        "https://pypi.tuna.tsinghua.edu.cn",
        "https://mirrors.aliyun.com/pypi",
        "https://pypi.mirrors.ustc.edu.cn",
        "https://files.pythonhosted.org"
    };

    static final String[] GITHUB_CDN_CHINA_MIRRORS = {
        "https://fastly.jsdelivr.net/gh",
        "https://cdn.jsdelivr.net/gh",
        "https://gcore.jsdelivr.net/gh"
    };

    enum Category {
        PYTHON_EXT,
        PLAYER_MEDIA
    }

    enum InstallKind {
        PYTHON_WHEEL,
        SHADER_FILE,
        FONT_FILE
    }

    enum SuitabilityTier {
        RECOMMENDED("推荐安装", 0xff34d399),
        COMPATIBLE("兼容可用", 0xff60a5fa),
        CAUTION_LOW_RAM("内存紧张慎装", 0xfffbbf24),
        UNSUPPORTED("本机不支持", 0xfff87171);

        final String label;
        final int color;

        SuitabilityTier(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    static final class Suitability {
        final SuitabilityTier tier;
        final String note;

        Suitability(SuitabilityTier tier, String note) {
            this.tier = tier;
            this.note = note == null ? "" : note;
        }
    }

    static final class ArtifactSpec {
        final String fileName;
        final String sha256;
        final long maxBytes;
        final List<String> mirrorUrls;

        ArtifactSpec(String fileName, String sha256, long maxBytes, List<String> mirrorUrls) {
            this.fileName = fileName;
            this.sha256 = sha256.toLowerCase(Locale.ROOT);
            this.maxBytes = maxBytes;
            this.mirrorUrls = Collections.unmodifiableList(new ArrayList<>(mirrorUrls));
        }
    }

    static final class ModuleSpec {
        final String id;
        final String title;
        final Category category;
        final InstallKind installKind;
        final String license;
        final String sizeHint;
        final String description;
        final List<ArtifactSpec> artifacts;
        final List<String> expectedFiles;

        ModuleSpec(
                String id,
                String title,
                Category category,
                InstallKind installKind,
                String license,
                String sizeHint,
                String description,
                List<ArtifactSpec> artifacts,
                List<String> expectedFiles) {
            this.id = id;
            this.title = title;
            this.category = category;
            this.installKind = installKind;
            this.license = license;
            this.sizeHint = sizeHint;
            this.description = description;
            this.artifacts = Collections.unmodifiableList(new ArrayList<>(artifacts));
            this.expectedFiles = Collections.unmodifiableList(new ArrayList<>(expectedFiles));
        }
    }

    interface ProgressListener {
        void onProgress(String message);
    }

    private static final List<ModuleSpec> PRESET_MODULES = buildPresetModules();

    private TvModuleCatalog() {}

    static List<String> pypiMirrorUrls(String packagePath) {
        List<String> urls = new ArrayList<>(PYPI_CHINA_MIRRORS.length);
        for (String mirror : PYPI_CHINA_MIRRORS) {
            urls.add(mirror + packagePath);
        }
        return urls;
    }

    static List<String> githubAssetMirrorUrls(
            String owner, String repo, String tag, String repoRelPath) {
        List<String> urls = new ArrayList<>(GITHUB_CDN_CHINA_MIRRORS.length + 1);
        for (String cdn : GITHUB_CDN_CHINA_MIRRORS) {
            urls.add(cdn + "/" + owner + "/" + repo + "@" + tag + "/" + repoRelPath);
        }
        urls.add(
                "https://raw.githubusercontent.com/"
                        + owner
                        + "/"
                        + repo
                        + "/"
                        + tag
                        + "/"
                        + repoRelPath);
        return urls;
    }

    private static List<ModuleSpec> buildPresetModules() {
        List<ModuleSpec> list = new ArrayList<>(5);

        list.add(
                new ModuleSpec(
                        ID_PY_HTML5LIB,
                        "Python HTML5 容错解析包 (html5lib)",
                        Category.PYTHON_EXT,
                        InstallKind.PYTHON_WHEEL,
                        "MIT",
                        "~170 KB",
                        "内置 html5lib + webencodings + six 纯 Python 轮子，增强不规范网页 HTML DOM 容错解析（全 TV 架构通用）",
                        Arrays.asList(
                                new ArtifactSpec(
                                        "html5lib-1.1-py2.py3-none-any.whl",
                                        "0d78f8fde1c230e99fe37986a60526d7049ed4bf8a9fadbad5f00e22e58e041d",
                                        2L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/6c/dd/a834df6482147d48e225a49515aabc28974ad5a4ca3215c18a882565b028/html5lib-1.1-py2.py3-none-any.whl")),
                                new ArtifactSpec(
                                        "webencodings-0.6.1-py3-none-any.whl",
                                        "7fab6269c8bf237c657876b52058ccb182e861518d1c695c1a9aaa8c1c105d5b",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/77/c6/040cbc72480d789a5f40d63fb484d3106554c4dfa2d2b70ad5022057750f/webencodings-0.6.1-py3-none-any.whl")),
                                new ArtifactSpec(
                                        "six-1.17.0-py2.py3-none-any.whl",
                                        "4721f391ed90541fddacab5acf947aa0d3dc7d27b2e1e8eda2be8970586c3274",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/b7/ce/149a00dd41f10bc29e5921b496af8b574d8413afcd5e30dfa0ed46c2cc5e/six-1.17.0-py2.py3-none-any.whl"))),
                        Arrays.asList(
                                "html5lib/__init__.py", "webencodings/__init__.py", "six.py")));

        list.add(
                new ModuleSpec(
                        ID_PY_JSONPATH,
                        "Python JSONPath / JMESPath 提取包",
                        Category.PYTHON_EXT,
                        InstallKind.PYTHON_WHEEL,
                        "Apache-2.0 / MIT",
                        "~120 KB",
                        "提供 jsonpath_ng + ply + jmespath 纯 Python 轮子，加速复杂 JSON 接口字段提取与筛选",
                        Arrays.asList(
                                new ArtifactSpec(
                                        "jsonpath_ng-1.6.1-py3-none-any.whl",
                                        "8f22cd8273d7772eea9aaa84d922e0841aa36fdb8a2c6b7f6c3791a16a9bc0be",
                                        2L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/16/0a/3b1ee3721b4bd684b0e29c724ab82ed3b2c0e42285beb8bf9e18de8c903f/jsonpath_ng-1.6.1-py3-none-any.whl")),
                                new ArtifactSpec(
                                        "ply-3.11-py2.py3-none-any.whl",
                                        "096f9b8350b65ebd2fd1346b12452efe5b9607f7482813ffca50c22722a807ce",
                                        2L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/a3/58/35da89ee790598a0700ea49b2a66594140f44dec458c07e8e3d4979137fc/ply-3.11-py2.py3-none-any.whl")),
                                new ArtifactSpec(
                                        "jmespath-1.1.0-py3-none-any.whl",
                                        "a5663118de4908c91729bea0acadca56526eb2698e83de10cd116ae0f4e97c64",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/14/2f/967ba146e6d58cf6a652da73885f52fc68001525b4197effc174321d70b4/jmespath-1.1.0-py3-none-any.whl"))),
                        Arrays.asList(
                                "jsonpath_ng/__init__.py",
                                "ply/__init__.py",
                                "jmespath/__init__.py")));

        list.add(
                new ModuleSpec(
                        ID_PY_MEDIA_UTILS,
                        "Python HLS / XML / 编码识别扩展包",
                        Category.PYTHON_EXT,
                        InstallKind.PYTHON_WHEEL,
                        "MIT / LGPL",
                        "~260 KB",
                        "扩展 m3u8 清单解析、iso8601、xmltodict / defusedxml 安全解析与 chardet 中文编码自动识别",
                        Arrays.asList(
                                new ArtifactSpec(
                                        "m3u8-5.3.0-py3-none-any.whl",
                                        "acd096c9ed243e4cfdff6bbe3e3966fa28edcf0366139690cc70c786a6cfd717",
                                        2L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/c6/6c/70c660672da63af533925055f5b7339ce1bd13d90bbb9132123f5fba1308/m3u8-5.3.0-py3-none-any.whl")),
                                new ArtifactSpec(
                                        "iso8601-2.1.0-py3-none-any.whl",
                                        "aac4145c4dcb66ad8b648a02830f5e2ff6c24af20f4f482689be402db2429242",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/6c/0c/f37b6a241f0759b7653ffa7213889d89ad49a2b76eb2ddf3b57b2738c347/iso8601-2.1.0-py3-none-any.whl")),
                                new ArtifactSpec(
                                        "xmltodict-1.1.1-py3-none-any.whl",
                                        "6bf5d7f787c3faa3d6925421162bc403bc8bc8294a915cbf710b23f3b7beed96",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/47/9d/7ebe9cb05267a65a8217f724aea0e50071a084402e6e0f76f51434d94c2e/xmltodict-1.1.1-py3-none-any.whl")),
                                new ArtifactSpec(
                                        "defusedxml-0.7.1-py2.py3-none-any.whl",
                                        "a352e7e428770286cc899e2542b6cdaedb2b4953ff269a210103ec58f6198a61",
                                        1L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/07/6c/aa3f2f849e01cb6a001cd8554a88d4c77c5c1a31c95bdf1cf9301e6d9ef4/defusedxml-0.7.1-py2.py3-none-any.whl")),
                                new ArtifactSpec(
                                        "chardet-5.2.0-py3-none-any.whl",
                                        "e1cf59446890a00105fe7b7912492ea04b6e6f06d4b742b2c788469e34c82970",
                                        2L * 1024L * 1024L,
                                        pypiMirrorUrls(
                                                "/packages/38/6f/f5fbc992a329ee4e0f288c1fe0e2ad9485ed064cac731ed2fe47dcc38cbf/chardet-5.2.0-py3-none-any.whl"))),
                        Arrays.asList(
                                "m3u8/__init__.py",
                                "iso8601/__init__.py",
                                "xmltodict.py",
                                "defusedxml/__init__.py",
                                "chardet/__init__.py")));

        list.add(
                new ModuleSpec(
                        ID_MPV_ANIME4K_PACK,
                        "Anime4K 进阶画质增强着色器包 (v4.0.1)",
                        Category.PLAYER_MEDIA,
                        InstallKind.SHADER_FILE,
                        "MIT",
                        "54 KB",
                        "安装 Anime4K_Restore_CNN_S 降噪修复 + Upscale_CNN_x2_M 进阶超分 GLSL 着色器，开启 MPV Anime4K 时自动加载",
                        Arrays.asList(
                                new ArtifactSpec(
                                        ANIME4K_RESTORE_FILE,
                                        "97c24dc370ab300c108bfaa09db7f175aeff343674842c299cf3940a3d330427",
                                        512L * 1024L,
                                        githubAssetMirrorUrls(
                                                "bloc97",
                                                "Anime4K",
                                                "v4.0.1",
                                                "glsl/Restore/Anime4K_Restore_CNN_S.glsl")),
                                new ArtifactSpec(
                                        ANIME4K_UPSCALE_M_FILE,
                                        "716e02098a68f0d648761f2b96b4dd139e1cb09b174bb369fca3aa34328fff7e",
                                        512L * 1024L,
                                        githubAssetMirrorUrls(
                                                "bloc97",
                                                "Anime4K",
                                                "v4.0.1",
                                                "glsl/Upscale/Anime4K_Upscale_CNN_x2_M.glsl"))),
                        Arrays.asList(ANIME4K_RESTORE_FILE, ANIME4K_UPSCALE_M_FILE)));

        list.add(
                new ModuleSpec(
                        ID_MPV_CJK_FONT,
                        "霞鹜文楷精简中文字幕字体包 (v1.500)",
                        Category.PLAYER_MEDIA,
                        InstallKind.FONT_FILE,
                        "OFL-1.1",
                        "11.7 MB",
                        "为 MPV 外挂/内封 ASS 与 SRT 字幕提供清晰优雅的开源中文文楷字体，解决电视盒子缺字显示方块问题",
                        Collections.singletonList(
                                new ArtifactSpec(
                                        CJK_SUBTITLE_FONT_FILE,
                                        "ea588ffbd845d3296775677772cbdaa205643b413ba05df8693b9150bff745f8",
                                        MAX_ARTIFACT_BYTES,
                                        githubAssetMirrorUrls(
                                                "lxgw",
                                                "LxgwWenKai-Lite",
                                                "v1.500",
                                                "fonts/TTF/LXGWWenKaiLite-Regular.ttf"))),
                        Collections.singletonList(CJK_SUBTITLE_FONT_FILE)));

        return Collections.unmodifiableList(list);
    }

    static List<ModuleSpec> presetModules() {
        return PRESET_MODULES;
    }

    static ModuleSpec findPreset(String id) {
        if (id == null) return null;
        for (ModuleSpec spec : PRESET_MODULES) {
            if (spec.id.equals(id)) return spec;
        }
        return null;
    }

    static Suitability evaluateCoreSuitability(
            String coreId,
            TvHardwareCapability.Report hwReport,
            TvWebViewCompat.ProbeResult wvProbe,
            boolean siteNeedsModule) {
        if ("catpaw".equals(coreId)) {
            if (hwReport != null && !hwReport.catpawNode.supported) {
                return hwReport.catpawNode.marginal
                        ? new Suitability(
                                SuitabilityTier.CAUTION_LOW_RAM, hwReport.catpawNode.shortTag)
                        : new Suitability(
                                SuitabilityTier.UNSUPPORTED, hwReport.catpawNode.shortTag);
            }
            return new Suitability(
                    siteNeedsModule ? SuitabilityTier.RECOMMENDED : SuitabilityTier.COMPATIBLE,
                    siteNeedsModule ? "当前订阅包含猫源" : "本机内存与 CPU 满足运行要求");
        }
        if ("python".equals(coreId)) {
            if (hwReport != null && !hwReport.nativePython.supported) {
                return hwReport.nativePython.marginal
                        ? new Suitability(
                                SuitabilityTier.CAUTION_LOW_RAM, hwReport.nativePython.shortTag)
                        : new Suitability(
                                SuitabilityTier.UNSUPPORTED, hwReport.nativePython.shortTag);
            }
            return new Suitability(
                    siteNeedsModule ? SuitabilityTier.RECOMMENDED : SuitabilityTier.COMPATIBLE,
                    siteNeedsModule ? "当前订阅包含 Python 源" : "内置 CPython 3.11 就绪");
        }
        if ("js_drpy".equals(coreId) || "jar_spider".equals(coreId)) {
            return new Suitability(
                    siteNeedsModule ? SuitabilityTier.RECOMMENDED : SuitabilityTier.COMPATIBLE,
                    siteNeedsModule ? "当前订阅需要此引擎" : "轻量通用引擎");
        }
        if ("webview".equals(coreId)) {
            if (wvProbe != null && !wvProbe.safeForJsFallback) {
                return new Suitability(
                        wvProbe.crashGuardTripped
                                ? SuitabilityTier.CAUTION_LOW_RAM
                                : SuitabilityTier.UNSUPPORTED,
                        wvProbe.statusSummary());
            }
            return new Suitability(SuitabilityTier.COMPATIBLE, "Chromium 内核版本满足兜底要求");
        }
        return new Suitability(SuitabilityTier.COMPATIBLE, "");
    }

    static Suitability evaluatePresetSuitability(
            ModuleSpec spec, TvHardwareCapability.Report hwReport, boolean hasPythonSites) {
        if (spec == null) return new Suitability(SuitabilityTier.COMPATIBLE, "");
        if (spec.category == Category.PYTHON_EXT) {
            if (hwReport != null && !hwReport.nativePython.supported) {
                return hwReport.nativePython.marginal
                        ? new Suitability(
                                SuitabilityTier.CAUTION_LOW_RAM, "内存较紧张，需先在硬件解锁后开启 Python 引擎")
                        : new Suitability(
                                SuitabilityTier.UNSUPPORTED, hwReport.nativePython.shortTag);
            }
            return new Suitability(
                    hasPythonSites ? SuitabilityTier.RECOMMENDED : SuitabilityTier.COMPATIBLE,
                    hasPythonSites ? "当前订阅含 Python 源，建议安装" : "纯 Python 轻量扩展包");
        }
        if (ID_MPV_ANIME4K_PACK.equals(spec.id)) {
            if (hwReport != null && !hwReport.anime4k.supported) {
                if (hwReport.snapshot.glEsMajorVersion > 0
                        && hwReport.snapshot.glEsMajorVersion < 3) {
                    return new Suitability(SuitabilityTier.UNSUPPORTED, "GPU 不支持 OpenGL ES 3.0+");
                }
                return hwReport.anime4k.marginal
                        ? new Suitability(SuitabilityTier.CAUTION_LOW_RAM, "建议 3GB+ 内存设备开启 Anime4K")
                        : new Suitability(SuitabilityTier.UNSUPPORTED, hwReport.anime4k.shortTag);
            }
            return new Suitability(SuitabilityTier.RECOMMENDED, "本机 GPU 与内存支持 Anime4K 进阶滤镜");
        }
        if (ID_MPV_CJK_FONT.equals(spec.id)) {
            return new Suitability(SuitabilityTier.RECOMMENDED, "零 GPU 负担，修复 MPV 中文字幕方块");
        }
        return new Suitability(SuitabilityTier.COMPATIBLE, "");
    }

    static File moduleTargetDir(File filesDir, ModuleSpec spec) {
        if (spec.installKind == InstallKind.PYTHON_WHEEL) {
            return new File(new File(filesDir, PY_EXT_PACKAGES_REL), spec.id);
        }
        if (spec.installKind == InstallKind.SHADER_FILE) {
            return new File(new File(filesDir, MODULES_ROOT_DIR), SHADERS_SUBDIR);
        }
        return new File(new File(filesDir, MODULES_ROOT_DIR), FONTS_SUBDIR);
    }

    static boolean isInstalled(Context ctx, ModuleSpec spec) {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null || spec == null) return false;
        return isInstalled(filesDir, spec);
    }

    static boolean isInstalled(File filesDir, ModuleSpec spec) {
        if (filesDir == null || spec == null) return false;
        File dir = moduleTargetDir(filesDir, spec);
        if (!dir.isDirectory()) return false;
        for (String rel : spec.expectedFiles) {
            File f = new File(dir, rel);
            if (!f.isFile() || f.length() <= 0L) return false;
        }
        return !spec.expectedFiles.isEmpty();
    }

    static long installedBytes(Context ctx, ModuleSpec spec) {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null || spec == null) return 0L;
        return installedBytes(filesDir, spec);
    }

    static long installedBytes(File filesDir, ModuleSpec spec) {
        if (filesDir == null || spec == null) return 0L;
        File dir = moduleTargetDir(filesDir, spec);
        if (spec.installKind == InstallKind.PYTHON_WHEEL) {
            return computeTreeBytes(dir);
        }
        long total = 0L;
        for (String rel : spec.expectedFiles) {
            File f = new File(dir, rel);
            if (f.isFile()) total += Math.max(0L, f.length());
        }
        return total;
    }

    static List<File> installedAnime4kShaders(Context ctx) {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null) return Collections.emptyList();
        return installedAnime4kShaders(filesDir);
    }

    static List<File> installedAnime4kShaders(File filesDir) {
        if (filesDir == null) return Collections.emptyList();
        File shaderDir = new File(new File(filesDir, MODULES_ROOT_DIR), SHADERS_SUBDIR);
        File restore = new File(shaderDir, ANIME4K_RESTORE_FILE);
        File upscale = new File(shaderDir, ANIME4K_UPSCALE_M_FILE);
        if (restore.isFile()
                && restore.length() > 0L
                && upscale.isFile()
                && upscale.length() > 0L) {
            return Arrays.asList(restore, upscale);
        }
        return Collections.emptyList();
    }

    static File installedSubtitleFontsDir(Context ctx) {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null) return null;
        return installedSubtitleFontsDir(filesDir);
    }

    static File installedSubtitleFontsDir(File filesDir) {
        if (filesDir == null) return null;
        File fontsDir = new File(new File(filesDir, MODULES_ROOT_DIR), FONTS_SUBDIR);
        File ttf = new File(fontsDir, CJK_SUBTITLE_FONT_FILE);
        if (ttf.isFile() && ttf.length() > 100_000L) {
            ensureMpvSubfontAlias(fontsDir, ttf);
            return fontsDir;
        }
        return null;
    }

    private static void ensureMpvSubfontAlias(File fontsDir, File sourceTtf) {
        if (fontsDir == null || sourceTtf == null || !sourceTtf.isFile()) return;
        File subfont = new File(fontsDir, CJK_SUBTITLE_DEFAULT_FONT_FILE);
        if (subfont.isFile() && subfont.length() == sourceTtf.length()) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                if (subfont.exists()) subfont.delete();
                android.system.Os.symlink(sourceTtf.getAbsolutePath(), subfont.getAbsolutePath());
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            copyFileSync(sourceTtf, subfont);
        } catch (Throwable ignored) {
        }
    }

    static void downloadAndInstall(Context ctx, ModuleSpec spec, ProgressListener progress)
            throws IOException {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null) {
            throw new IOException("应用存储目录不可用");
        }
        downloadAndInstall(filesDir, spec, null, false, progress);
    }

    static void downloadAndInstall(
            File filesDir,
            ModuleSpec spec,
            OkHttpClient customClient,
            boolean allowLoopbackHttpForTests,
            ProgressListener progress)
            throws IOException {
        if (filesDir == null || spec == null) {
            throw new IOException("模块参数无效");
        }
        synchronized (lockForModule(spec.id)) {
            OkHttpClient baseClient =
                    customClient != null
                            ? customClient
                            : new OkHttpClient.Builder()
                                    .connectTimeout(12, TimeUnit.SECONDS)
                                    .readTimeout(30, TimeUnit.SECONDS)
                                    .build();
            OkHttpClient client =
                    baseClient
                            .newBuilder()
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .build();
            File stageRoot =
                    new File(
                            new File(filesDir, MODULES_ROOT_DIR),
                            ".stage_" + spec.id + "_" + System.nanoTime());
            if (!stageRoot.mkdirs()) {
                throw new IOException("无法创建模块临时下载目录");
            }
            try {
                List<File> verifiedDownloads = new ArrayList<>(spec.artifacts.size());
                for (int i = 0; i < spec.artifacts.size(); i++) {
                    ArtifactSpec art = spec.artifacts.get(i);
                    if (progress != null) {
                        progress.onProgress(
                                "正在下载 ("
                                        + (i + 1)
                                        + "/"
                                        + spec.artifacts.size()
                                        + ")："
                                        + art.fileName);
                    }
                    File partFile = new File(stageRoot, art.fileName + ".part");
                    downloadVerifiedArtifact(client, art, partFile, allowLoopbackHttpForTests);
                    verifiedDownloads.add(partFile);
                }

                File targetDir = moduleTargetDir(filesDir, spec);
                if (spec.installKind == InstallKind.PYTHON_WHEEL) {
                    File extractStage = new File(stageRoot, "unpacked");
                    if (!extractStage.mkdirs()) {
                        throw new IOException("无法创建扩展解压目录");
                    }
                    for (File whl : verifiedDownloads) {
                        extractWheelSafely(whl, extractStage);
                    }
                    File parent = targetDir.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("无法创建 Python 扩展目录");
                    }
                    deleteTree(targetDir);
                    if (!extractStage.renameTo(targetDir)) {
                        copyTree(extractStage, targetDir);
                    }
                } else {
                    if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
                        throw new IOException("无法创建模块目标目录");
                    }
                    for (int i = 0; i < spec.artifacts.size(); i++) {
                        ArtifactSpec art = spec.artifacts.get(i);
                        File src = verifiedDownloads.get(i);
                        File dst = new File(targetDir, art.fileName);
                        if (dst.exists() && !dst.delete()) {
                            throw new IOException("无法覆盖旧模块文件: " + art.fileName);
                        }
                        if (!src.renameTo(dst)) {
                            copyFileSync(src, dst);
                        }
                        if (spec.installKind == InstallKind.FONT_FILE
                                && CJK_SUBTITLE_FONT_FILE.equals(art.fileName)) {
                            ensureMpvSubfontAlias(targetDir, dst);
                        }
                    }
                }
                if (!isInstalled(filesDir, spec)) {
                    throw new IOException("模块安装完整性校验未通过：" + spec.id);
                }
            } finally {
                deleteTree(stageRoot);
            }
        }
    }

    static long uninstallModule(Context ctx, ModuleSpec spec) {
        File filesDir = appFilesDir(ctx);
        if (filesDir == null || spec == null) return 0L;
        return uninstallModule(filesDir, spec);
    }

    static long uninstallModule(File filesDir, ModuleSpec spec) {
        if (filesDir == null || spec == null) return 0L;
        synchronized (lockForModule(spec.id)) {
            File dir = moduleTargetDir(filesDir, spec);
            if (spec.installKind == InstallKind.PYTHON_WHEEL) {
                long bytes = computeTreeBytes(dir);
                deleteTree(dir);
                return bytes;
            }
            long freed = 0L;
            for (String rel : spec.expectedFiles) {
                File f = new File(dir, rel);
                if (f.isFile()) {
                    long len = Math.max(0L, f.length());
                    if (f.delete()) freed += len;
                }
            }
            if (spec.installKind == InstallKind.FONT_FILE) {
                File alias = new File(dir, CJK_SUBTITLE_DEFAULT_FONT_FILE);
                if (alias.exists()) alias.delete();
            }
            return freed;
        }
    }

    static boolean isPrivateOrLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return true;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if ("localhost".equals(h)
                || h.endsWith(".localhost")
                || h.endsWith(".local")
                || "::1".equals(h)
                || "0:0:0:0:0:0:0:1".equals(h)
                || "0.0.0.0".equals(h)
                || h.startsWith("127.")
                || h.startsWith("10.")
                || h.startsWith("192.168.")
                || h.startsWith("169.254.")
                || h.startsWith("fc")
                || h.startsWith("fd")
                || h.startsWith("fe80:")) {
            return true;
        }
        if (h.startsWith("172.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return true;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return false;
    }

    static boolean isAllowedDownloadUrl(String url, boolean allowLoopbackHttpForTests) {
        if (url == null) return false;
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (allowLoopbackHttpForTests
                && (lower.startsWith("http://127.0.0.1:")
                        || lower.startsWith("http://localhost:"))) {
            return true;
        }
        if (!lower.startsWith("https://")) return false;
        try {
            java.net.URI uri = java.net.URI.create(trimmed);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return false;
            if (!allowLoopbackHttpForTests && isPrivateOrLoopbackHost(host)) return false;
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static void downloadVerifiedArtifact(
            OkHttpClient client, ArtifactSpec art, File dstFile, boolean allowLoopbackHttpForTests)
            throws IOException {
        IOException lastError = null;
        long limit = Math.min(MAX_ARTIFACT_BYTES, Math.max(1024L, art.maxBytes));
        for (String startUrl : art.mirrorUrls) {
            if (!isAllowedDownloadUrl(startUrl, allowLoopbackHttpForTests)) {
                lastError = new IOException("拒绝非安全下载链接: " + startUrl);
                continue;
            }
            if (dstFile.exists()) dstFile.delete();
            try {
                String currentUrl = startUrl;
                for (int hop = 0; hop <= MAX_REDIRECT_HOPS; hop++) {
                    Request req =
                            new Request.Builder()
                                    .url(currentUrl)
                                    .header("User-Agent", "MarcoMovie-TV/ModuleManager")
                                    .build();
                    try (Response resp = client.newCall(req).execute()) {
                        int code = resp.code();
                        if (code == 301
                                || code == 302
                                || code == 303
                                || code == 307
                                || code == 308) {
                            if (hop >= MAX_REDIRECT_HOPS) {
                                throw new IOException("镜像重定向次数过多 (" + startUrl + ")");
                            }
                            String loc = resp.header("Location");
                            if (loc == null || loc.trim().isEmpty()) {
                                throw new IOException("镜像重定向缺少 Location (" + currentUrl + ")");
                            }
                            okhttp3.HttpUrl resolved = resp.request().url().resolve(loc.trim());
                            String nextUrl = resolved == null ? "" : resolved.toString();
                            if (!isAllowedDownloadUrl(nextUrl, allowLoopbackHttpForTests)) {
                                throw new IOException("拒绝不安全的重定向目标: " + nextUrl);
                            }
                            currentUrl = nextUrl;
                            continue;
                        }
                        if (!resp.isSuccessful()) {
                            throw new IOException("镜像返回 HTTP " + code + " (" + currentUrl + ")");
                        }
                        ResponseBody body = resp.body();
                        if (body == null) {
                            throw new IOException("镜像响应为空 (" + currentUrl + ")");
                        }
                        long cl = body.contentLength();
                        if (cl > limit) {
                            throw new IOException("模块体积超出上限: " + cl);
                        }
                        String actualSha =
                                streamToFileWithSha256(body.byteStream(), dstFile, limit);
                        if (!art.sha256.equalsIgnoreCase(actualSha)) {
                            dstFile.delete();
                            throw new IOException(
                                    "SHA-256 校验失败: 期望 "
                                            + art.sha256.substring(0, 12)
                                            + "… 实际 "
                                            + actualSha.substring(0, 12)
                                            + "…");
                        }
                        return;
                    }
                }
            } catch (IOException err) {
                dstFile.delete();
                lastError = err;
            }
        }
        throw lastError != null ? lastError : new IOException("所有国内镜像下载均失败：" + art.fileName);
    }

    private static String streamToFileWithSha256(InputStream in, File dst, long maxBytes)
            throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 不可用", e);
        }
        long total = 0L;
        byte[] buf = new byte[16384];
        try (FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) continue;
                total += n;
                if (total > maxBytes) {
                    throw new IOException("下载内容超过安全大小上限");
                }
                md.update(buf, 0, n);
                out.write(buf, 0, n);
            }
            out.getFD().sync();
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    /**
     * Extracts a verified pure-Python wheel (ZIP) into {@code targetDir} with strict Zip-Slip path
     * canonicalization, zip-bomb byte/entry ceilings, and {@code .dist-info/} metadata skipping.
     */
    static void extractWheelSafely(File wheelFile, File targetDir) throws IOException {
        String canonicalRoot = targetDir.getCanonicalPath();
        String rootPrefix =
                canonicalRoot.endsWith(File.separator)
                        ? canonicalRoot
                        : canonicalRoot + File.separator;
        long totalUncompressed = 0L;
        int entryCount = 0;
        byte[] buf = new byte[8192];
        try (ZipInputStream zis =
                new ZipInputStream(new BufferedInputStream(new FileInputStream(wheelFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_WHEEL_ENTRIES) {
                    throw new IOException("压缩包条目数量超过安全限制");
                }
                String rawName = entry.getName();
                if (rawName == null || rawName.isEmpty()) continue;
                String normalized = rawName.replace('\\', '/');
                if (normalized.startsWith("/")
                        || normalized.contains("../")
                        || normalized.equals("..")
                        || normalized.endsWith("/..")) {
                    throw new IOException("检测到非法压缩路径 (Zip-Slip): " + rawName);
                }
                int firstSlash = normalized.indexOf('/');
                String topDir = firstSlash > 0 ? normalized.substring(0, firstSlash) : normalized;
                if (topDir.endsWith(".dist-info")
                        || topDir.endsWith(".data")
                        || topDir.equals("__pycache__")) {
                    zis.closeEntry();
                    continue;
                }
                File outFile = new File(targetDir, normalized);
                String canonicalOut = outFile.getCanonicalPath();
                if (!canonicalOut.startsWith(rootPrefix)) {
                    throw new IOException("压缩路径越界 (Zip-Slip): " + rawName);
                }
                if (entry.isDirectory()) {
                    if (!outFile.isDirectory() && !outFile.mkdirs()) {
                        throw new IOException("无法创建解压目录: " + normalized);
                    }
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("无法创建父目录: " + normalized);
                    }
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        int n;
                        while ((n = zis.read(buf)) != -1) {
                            totalUncompressed += n;
                            if (totalUncompressed > MAX_WHEEL_UNCOMPRESSED_BYTES) {
                                throw new IOException("压缩包解压体积超过安全上限");
                            }
                            fos.write(buf, 0, n);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }

    private static long computeTreeBytes(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return Math.max(0L, file.length());
        long sum = 0L;
        File[] children = file.listFiles();
        if (children != null) {
            for (File c : children) sum += computeTreeBytes(c);
        }
        return sum;
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteTree(c);
            }
        }
        file.delete();
    }

    private static void copyTree(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) {
                throw new IOException("无法创建目录: " + dst.getAbsolutePath());
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) {
                    copyTree(c, new File(dst, c.getName()));
                }
            }
        } else {
            copyFileSync(src, dst);
        }
    }

    private static void copyFileSync(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        try (InputStream in = new FileInputStream(src);
                FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.getFD().sync();
        }
    }
}
