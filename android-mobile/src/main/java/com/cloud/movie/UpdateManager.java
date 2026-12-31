// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Separate network queue; installs only an official same-signed newer APK after explicit user action. */
final class UpdateManager {
    static final class Release extends UpdateRelease {
        final String requested, repository, digest;
        final long serial, issued, expires;
        Website site;

        Release(JSONObject o, String channel, boolean mobile) throws Exception {
            super(o, channel, mobile, runningAbi());
            requested = channel;
            repository = digest = "";
            serial = issued = expires = 0;
        }

        Release(
                JSONObject item,
                String channel,
                String abi,
                String[] routes,
                String repository,
                long serial,
                long issued,
                long expires,
                String digest)
                throws Exception {
            super(item, abi, routes);
            requested = channel;
            this.repository = repository;
            this.serial = serial;
            this.issued = issued;
            this.expires = expires;
            this.digest = digest;
        }

        boolean signed() {
            return serial != 0;
        }

        boolean timely(long now) {
            return !signed() || (issued <= now + 300000 && expires > now);
        }
    }

    static String runningAbi() {
        return android.os.Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a";
    }

    interface Progress {
        void received(long bytes) throws IOException;
    }

    interface Website {
        String owner();

        long generation();

        boolean active();

        Decision check(int build, String abi, int sdk, String channel) throws Exception;

        void transfer(Release release, String address, File part, Progress progress)
                throws Exception;

        void cancel();
    }

    static final class Decision {
        final int state;
        final Release release;

        Decision(int state, Release release) {
            this.state = state;
            this.release = release;
        }
    }

    private static UpdateManager instance;

    static synchronized UpdateManager get(Context c) {
        if (instance == null) instance = new UpdateManager(c.getApplicationContext());
        return instance;
    }

    static final int CHECK_IDLE = 0;
    static final int CHECK_UP_TO_DATE = 1;
    static final int CHECK_UPDATE_AVAILABLE = 2;
    static final int CHECK_FAILED = 3;
    static final int CHECK_INCOMPATIBLE = 4;
    static final int CHECK_DISABLED = 5;
    static final int CHECK_EMPTY = 6;
    static final int CHECK_UNAVAILABLE = 7;
    static final int SITE_NOT_FOUND = 404;
    private volatile Website website;
    private volatile boolean connectedCheck;
    static final long OPEN_RECHECK_COOLDOWN_MS = 30L * 1000L;
    static final long OFFER_RECHECK_COOLDOWN_MS = 5L * 60L * 1000L;

    final Context context;
    final SharedPreferences prefs;
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Handler main;
    volatile Release available;
    volatile String message = "尚未检查更新";
    volatile boolean busy;
    volatile boolean checking;
    volatile int checkState = CHECK_IDLE;
    volatile int percent = -1;
    private volatile long lastSuccessfulCheckAtMs;
    private int routeGeneration;
    private volatile boolean cancel;
    private volatile HttpURLConnection activeConnection;
    private Runnable listener;
    private long noticedCode;

    synchronized void bind(Website next) {
        Website old = website;
        if (old == next) return;
        if (old != null && next != null) {
            if (next.generation() < old.generation()) return;
            if (next.generation() == old.generation() && old.owner().equals(next.owner())) return;
        }
        website = next;
        routeGeneration++;
        if (busy) {
            cancel = true;
            if (old != null) old.cancel();
            HttpURLConnection active = activeConnection;
            if (active != null) workerCancel(active);
        }
        available = null;
        noticedCode = lastSuccessfulCheckAtMs = 0L;
        connectedCheck = next != null && next.active();
        checkState = CHECK_IDLE;
        message = "尚未检查更新";
        prefs.edit()
                .remove("metadata")
                .remove("partial_sha")
                .remove("download_sha")
                .remove("pending_code")
                .remove("last_attempt")
                .apply();
        worker.execute(
                () -> {
                    apk().delete();
                    new File(folder(), "release.part").delete();
                    new File(folder(), "website.part").delete();
                    if (next == website && connectedCheck) automatic();
                });
        changed();
    }

    boolean current(Release r) {
        return r != null
                && r == available
                && website == r.site
                && r.requested.equals(channel())
                && (r.site == null || r.site.active())
                && r.timely(System.currentTimeMillis());
    }

    Release offer() {
        Release r = available;
        return current(r) ? r : null;
    }

    private static String noticeKey(Release r) {
        return "skip/"
                + (r.site == null ? "legacy" : r.site.owner())
                + "/"
                + r.repository.toLowerCase(Locale.ROOT)
                + "/"
                + (r.preview ? "preview" : "stable");
    }

    void skip(Release r) {
        if (current(r)) prefs.edit().putInt(noticeKey(r), r.code).apply();
    }

    synchronized void later(Release r) {
        if (current(r)) {
            String key = noticeKey(r);
            prefs.edit()
                    .putInt(key + "/later_code", r.code)
                    .putLong(key + "/later", System.currentTimeMillis())
                    .apply();
            noticedCode = 0;
        }
    }

    void reconnected() {
        Website site = website;
        if (site == null || !site.active()) return;
        connectedCheck = true;
        automatic();
    }

    boolean cancelled() {
        return cancel;
    }

    interface Connector {
        HttpURLConnection open(String address, long offset) throws Exception;
    }

    interface SpaceProvider {
        long usableSpace(File dir);
    }

    interface ApkVerifier {
        void verify(Context c, File file, Release r) throws Exception;
    }

    interface PackageEnv {
        int installedCode(Context c);

        String installedVersion(Context c);

        boolean mobileEdition(Context c);

        int sdkInt();
    }

    private static final PackageEnv SYSTEM_ENV =
            new PackageEnv() {
                @Override
                public int installedCode(Context c) {
                    return UpdateManager.installedCode(c);
                }

                @Override
                public String installedVersion(Context c) {
                    return UpdateManager.installedVersion(c);
                }

                @Override
                public boolean mobileEdition(Context c) {
                    return UpdateManager.mobileEdition(c);
                }

                @Override
                public int sdkInt() {
                    return Build.VERSION.SDK_INT;
                }
            };

    static final class InsufficientSpaceException extends IOException {
        final long usableBytes;
        final long requiredBytes;

        InsufficientSpaceException(long usableBytes, long requiredBytes) {
            super("space");
            this.usableBytes = usableBytes;
            this.requiredBytes = requiredBytes;
        }
    }

    final Connector connector;
    private final String[] supportedAbis;
    final SpaceProvider spaceProvider;
    final ApkVerifier apkVerifier;
    final PackageEnv packageEnv;

    private UpdateManager(Context c) {
        this(c, c.getSharedPreferences("updates", 0), UpdateManager::open);
    }

    UpdateManager(Context c, SharedPreferences preferences, Connector connection) {
        this(c, preferences, connection, Build.SUPPORTED_ABIS);
    }

    UpdateManager(Context c, SharedPreferences preferences, Connector connection, String[] abis) {
        this(
                c,
                preferences,
                connection,
                File::getUsableSpace,
                UpdateManager::verifyApk,
                SYSTEM_ENV,
                abis);
    }

    UpdateManager(
            Context c,
            SharedPreferences preferences,
            Connector connection,
            SpaceProvider space,
            ApkVerifier verifier) {
        this(c, preferences, connection, space, verifier, SYSTEM_ENV);
    }

    UpdateManager(
            Context c,
            SharedPreferences preferences,
            Connector connection,
            SpaceProvider space,
            ApkVerifier verifier,
            PackageEnv env) {
        this(c, preferences, connection, space, verifier, env, Build.SUPPORTED_ABIS);
    }

    private UpdateManager(
            Context c,
            SharedPreferences preferences,
            Connector connection,
            SpaceProvider space,
            ApkVerifier verifier,
            PackageEnv env,
            String[] abis) {
        supportedAbis = abis;
        context = c;
        prefs = preferences;
        connector = connection;
        spaceProvider = space != null ? space : File::getUsableSpace;
        apkVerifier = verifier != null ? verifier : UpdateManager::verifyApk;
        packageEnv = env != null ? env : SYSTEM_ENV;
        int code = packageEnv.installedCode(c), old = prefs.getInt("installed_code", code);
        if (code == Integer.MAX_VALUE) {
            message = "无法读取当前版本，请稍后重试";
            return;
        }
        if (prefs.contains("metadata")) {
            try {
                available =
                        new Release(
                                new JSONObject(prefs.getString("metadata", "")),
                                channel(),
                                mobileEdition());
            } catch (PackageStateUnavailable retry) {
                message = retry.getMessage();
                return;
            } catch (Exception malformed) {
                available = null;
            }
            if (available == null
                    || !supportsAbi(available)
                    || available.code <= code
                    || available.minSdk > packageEnv.sdkInt()) clearOffer();
        } else if (code > old) {
            clearOffer();
        }
        if (code > old) {
            // An intermediate manual install may leave a newer download in progress.
            if (available != null) {
                File partial = new File(folder(), "release.part");
                if (!available.sha.equals(prefs.getString("partial_sha", ""))
                        || !partial.isFile()
                        || partial.length() == 0
                        || partial.length() > available.size) {
                    prefs.edit().remove("partial_sha").apply();
                    partial.delete();
                }
                if (!available.sha.equals(prefs.getString("download_sha", ""))
                        || !apk().isFile()
                        || apk().length() != available.size) {
                    prefs.edit().remove("download_sha").apply();
                    apk().delete();
                }
            }
            prefs.edit()
                    .putString(
                            "result",
                            "已升级至 " + packageEnv.installedVersion(context) + "。" + bridgeNote())
                    .remove("pending_code")
                    .remove("last_attempt")
                    .apply();
        } else if (prefs.contains("pending_code"))
            prefs.edit()
                    .putString("result", "上次安装未完成，当前版本仍可使用。可重新选择安装。")
                    .remove("pending_code")
                    .apply();
        prefs.edit().putInt("installed_code", code).apply();
        checkState = available != null ? CHECK_UPDATE_AVAILABLE : CHECK_IDLE;
        message = prefs.getString("result", "尚未检查更新");
    }

    private boolean supportsAbi(Release release) {
        return Arrays.asList(supportedAbis).contains(release.abi);
    }

    private static long packageCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    static int installedCode(Context c) {
        try {
            long code = packageCode(c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
            return code > 0 && code < Integer.MAX_VALUE ? (int) code : Integer.MAX_VALUE;
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    private boolean mobileEdition() {
        return packageEnv.mobileEdition(context);
    }

    static final class PackageStateUnavailable extends IllegalStateException {
        PackageStateUnavailable(Exception cause) {
            super("系统暂时无法读取应用信息，请稍后重试", cause);
        }
    }

    private static boolean mobileEdition(Context context) {
        ApplicationInfo info;
        try {
            info =
                    context.getPackageManager()
                            .getApplicationInfo(
                                    context.getPackageName(), PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            throw new PackageStateUnavailable(e);
        }
        if (info == null) throw new PackageStateUnavailable(null);
        if (!"com.cloud.movie".equals(context.getPackageName())
                || info.metaData == null
                || !"mobile".equals(info.metaData.getString("com.cloud.movie.EDITION")))
            throw new IllegalStateException("无法识别安装版本");
        return true;
    }

    String channel() {
        return prefs.getString("channel", "preview");
    }

    String mode() {
        return prefs.getString("mode", "notify");
    }

    static String installedVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "未知";
        }
    }

    String bridgeNote() {
        return "配置、收藏与观看记录保留在本机。";
    }

    synchronized void listen(Runnable callback) {
        listener = callback;
    }

    private void changed() {
        Runnable snapshot;
        synchronized (this) {
            snapshot = listener;
        }
        if (snapshot == null) return;
        Handler h = main;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            main = h;
        }
        h.post(
                () -> {
                    Runnable callback;
                    synchronized (this) {
                        callback = listener;
                    }
                    if (callback != null) callback.run();
                });
    }

    File folder() {
        File f = new File(context.getCacheDir(), "updates");
        f.mkdirs();
        return f;
    }

    File apk() {
        return new File(folder(), "release.apk");
    }

    boolean ready() {
        Release r = available;
        return current(r)
                && r.code > packageEnv.installedCode(context)
                && apk().isFile()
                && apk().length() == r.size
                && r.sha.equals(prefs.getString("download_sha", ""));
    }

    synchronized boolean consumeNotice() {
        Release r = available;
        if (!current(r) || busy) return false;
        String key = noticeKey(r);
        long elapsed = System.currentTimeMillis() - prefs.getLong(key + "/later", 0);
        if ((prefs.getInt(key + "/later_code", -1) == r.code
                        && elapsed >= 0
                        && elapsed < 6 * 60 * 60 * 1000L)
                || prefs.getInt(key, -1) == r.code
                || r.code <= packageEnv.installedCode(context)
                || noticedCode == r.code
                || "off".equals(mode())) return false;
        noticedCode = r.code;
        return true;
    }

    void setMode(String value) {
        if (!Arrays.asList("notify", "download", "off").contains(value)) return;
        prefs.edit().putString("mode", value).apply();
        if ("off".equals(value) && busy) cancel();
        else changed();
    }

    synchronized boolean setChannel(String value) {
        if (busy || !Arrays.asList("stable", "preview").contains(value)) return false;
        prefs.edit()
                .putString("channel", value)
                .remove("pending_code")
                .remove("metadata")
                .remove("download_sha")
                .remove("last_attempt")
                .apply();
        available = null;
        apk().delete();
        new File(folder(), "release.part").delete();
        prefs.edit().remove("partial_sha").apply();
        noticedCode = 0;
        checkState = CHECK_IDLE;
        lastSuccessfulCheckAtMs = 0L;
        message = "渠道已切换，请检查更新";
        changed();
        return true;
    }

    boolean shouldAutoCheckOnOpen() {
        return shouldAutoCheckOnOpen(System.currentTimeMillis());
    }

    boolean shouldAutoCheckOnOpen(long nowMs) {
        if (busy || "off".equals(mode())) return false;
        if (website != null && available != null && !current(available)) return true;
        if (ready()) return false;
        long last = lastSuccessfulCheckAtMs;
        long elapsed = last > 0L ? (nowMs - last) : -1L;
        if (available != null) {
            return elapsed < 0L || elapsed >= OFFER_RECHECK_COOLDOWN_MS;
        }
        if ((checkState == CHECK_UP_TO_DATE
                        || checkState == CHECK_INCOMPATIBLE
                        || checkState == CHECK_DISABLED
                        || checkState == CHECK_EMPTY)
                && elapsed >= 0L
                && elapsed < OPEN_RECHECK_COOLDOWN_MS) {
            return false;
        }
        return true;
    }

    synchronized void automatic() {
        if (busy || "off".equals(mode()) || (website != null && !website.active())) return;
        long elapsed = System.currentTimeMillis() - prefs.getLong("last_attempt", 0);
        if (connectedCheck || elapsed < 0 || elapsed >= 6 * 60 * 60 * 1000L) check(false);
    }

    void check(boolean manual) {
        checkInternal(manual, true);
    }

    void checkOnScreenOpen() {
        checkInternal(false, false);
    }

    private synchronized void checkInternal(boolean manual, final boolean allowAutoDownload) {
        if (busy) return;
        busy = true;
        checking = true;
        cancel = false;
        message = "正在检查更新…";
        percent = -1;
        changed();
        final String channel = channel();
        final Website site = website;
        connectedCheck = false;
        final int startRouteGen = routeGeneration;
        prefs.edit().putLong("last_attempt", System.currentTimeMillis()).apply();
        worker.execute(
                () -> {
                    try {
                        int installed = packageEnv.installedCode(context);
                        if (installed <= 0 || installed == Integer.MAX_VALUE)
                            throw new IOException("installed version");
                        Decision decision =
                                site == null ? null : checkSite(site, installed, channel);
                        JSONObject data = null;
                        Release r;
                        if (site == null || decision.state == SITE_NOT_FOUND) {
                            data = readRelease(channel);
                            r = new Release(data, channel, mobileEdition());
                        } else if (decision.state == CHECK_UPDATE_AVAILABLE) {
                            r = decision.release;
                        } else {
                            synchronized (UpdateManager.this) {
                                requireActive(site);
                                clearOffer();
                                recordCheckOutcome(decision.state, startRouteGen);
                                message = stateMessage(decision.state);
                            }
                            return;
                        }
                        requireActive(site);
                        r.site = site;
                        if (!UpdatePolicy.newer(r.code, installed)) {
                            clearOffer();
                            recordCheckOutcome(CHECK_UP_TO_DATE, startRouteGen);
                            message = "当前已是最新版本（本机 " + packageEnv.installedVersion(context) + "）";
                        } else if (!supportsAbi(r) || r.minSdk > packageEnv.sdkInt()) {
                            clearOffer();
                            recordCheckOutcome(CHECK_INCOMPATIBLE, startRouteGen);
                            message =
                                    !supportsAbi(r)
                                            ? "新版不支持当前设备架构，已停止下载"
                                            : "发现新版，但其系统版本要求不适合本机，已停止下载";
                        } else {
                            synchronized (UpdateManager.this) {
                                requireActive(site);
                                available = r;
                                recordCheckOutcome(CHECK_UPDATE_AVAILABLE, startRouteGen);
                                message = "发现新版 " + r.version;
                                if (site == null)
                                    prefs.edit().putString("metadata", data.toString()).apply();
                            }
                            if (allowAutoDownload
                                    && "download".equals(mode())
                                    && !ready()
                                    && prefs.getInt(noticeKey(r), -1) != r.code) {
                                checking = false;
                                changed();
                                downloadFile(r);
                            }
                        }
                    } catch (InsufficientSpaceException e) {
                        recordFailureIfNoOffer(startRouteGen);
                        message = "存储空间不足，无法下载或续传更新，请清理空间后重试";
                        AppLog.w("UpdateManager", "Insufficient space for update", e);
                    } catch (InterruptedIOException e) {
                        if (cancel) {
                            synchronized (UpdateManager.this) {
                                checkState =
                                        available != null ? CHECK_UPDATE_AVAILABLE : CHECK_IDLE;
                            }
                            message = "已取消，当前版本不受影响";
                        } else {
                            recordFailureIfNoOffer(startRouteGen);
                            message = site == null ? "网络连接超时；若已有下载进度，再次下载可继续" : "网站检查超时，请重试";
                        }
                    } catch (Exception e) {
                        recordFailureIfNoOffer(startRouteGen);
                        message =
                                e instanceof PackageStateUnavailable
                                        ? e.getMessage()
                                        : "检查或下载失败，请检查网络后重试；现有版本仍可使用";
                        if (site == null) AppLog.w("UpdateManager", "Check failed", e);
                    } finally {
                        synchronized (UpdateManager.this) {
                            if (site != null
                                    && checking
                                    && website == site
                                    && (checkState == CHECK_FAILED || cancel)) clearOffer();
                            if (site != website) {
                                checkState = CHECK_IDLE;
                                message = "尚未检查更新";
                            }
                            checking = false;
                            percent = -1;
                            busy = false;
                        }
                        changed();
                    }
                });
    }

    private void requireActive(Website site) throws InterruptedIOException {
        if (cancel || website != site || (site != null && !site.active()))
            throw new InterruptedIOException("update scope changed");
    }

    private static String stateMessage(int state) {
        switch (state) {
            case CHECK_DISABLED:
                return "网站管理员已关闭客户端更新";
            case CHECK_EMPTY:
                return "网站暂未发布此渠道的手机版更新";
            case CHECK_INCOMPATIBLE:
                return "新版与当前设备架构或系统不兼容";
            case CHECK_UP_TO_DATE:
                return "当前已是最新版本";
            default:
                return "网站更新服务暂不可用，请稍后重试";
        }
    }

    private Decision checkSite(Website site, int installed, String channel) throws Exception {
        requireActive(site);
        if (!mobileEdition() || installed <= 0 || installed == Integer.MAX_VALUE)
            throw new IOException("unsupported installation");
        Decision d = site.check(installed, runningAbi(), packageEnv.sdkInt(), channel);
        requireActive(site);
        if (d == null) throw new IOException("missing update decision");
        if (d.state == CHECK_UPDATE_AVAILABLE) {
            Release r = d.release;
            if (r == null
                    || !r.signed()
                    || !r.requested.equals(channel)
                    || !r.timely(System.currentTimeMillis())
                    || !r.abi.equals(runningAbi())
                    || !supportsAbi(r)
                    || !UpdatePolicy.newer(r.code, installed)
                    || r.minSdk > packageEnv.sdkInt()) throw new IOException("incompatible update");
            // An equal serial can be rechecked but cannot change bytes.
            String key = "index/" + site.owner() + "/" + r.repository.toLowerCase(Locale.ROOT);
            long serial = prefs.getLong(key, 0);
            if (r.serial < serial
                    || (r.serial == serial
                            && !r.digest.equals(prefs.getString(key + "/digest", ""))))
                throw new IOException("stale update");
            if (r.serial > serial)
                prefs.edit().putLong(key, r.serial).putString(key + "/digest", r.digest).apply();
        }
        return d;
    }

    // Recheck before a separate download or installation. A withdrawal, disabled
    // policy, changed route or unavailable website invalidates the pending offer.
    private void confirmOffer(Release r) throws Exception {
        if (r.site == null) return;
        try {
            if (!current(r)) throw new IOException("update changed");
            Decision d = checkSite(r.site, packageEnv.installedCode(context), r.requested);
            Release selected = d.release;
            if (r.signed()
                    ? (selected == null
                            || !r.digest.equals(selected.digest)
                            || !r.sha.equals(selected.sha)
                            || !Arrays.equals(r.downloads, selected.downloads))
                    : d.state != SITE_NOT_FOUND) throw new IOException("update changed");
        } catch (Exception changed) {
            synchronized (this) {
                if (available == r) {
                    clearOffer();
                    checkState = CHECK_FAILED;
                }
            }
            throw changed;
        }
    }

    private void downloadSigned(Release r) throws Exception {
        File dir = folder(), part = new File(dir, "website.part");
        if (!current(r)) throw new IOException("stale website update");
        if (apk().exists() && !apk().delete()) throw new IOException("replace");
        prefs.edit().remove("download_sha").apply();
        for (String address : r.downloads) {
            requireActive(r.site);
            if (part.exists() && !part.delete()) throw new IOException("discard incomplete route");
            ensureSpaceForResume(dir, r.size, 0);
            percent = 0;
            message = "正在下载 " + r.version;
            changed();
            try {
                r.site.transfer(
                        r,
                        address,
                        part,
                        count -> {
                            requireActive(r.site);
                            if (!current(r) || count > r.size)
                                throw new IOException("update changed");
                            int value = (int) (100L * count / r.size);
                            if (value != percent) {
                                percent = value;
                                changed();
                            }
                        });
                requireActive(r.site);
                if (part.length() != r.size || !r.sha.equals(sha(part)))
                    throw new IOException("digest");
                apkVerifier.verify(context, part, r);
                synchronized (this) {
                    requireActive(r.site);
                    if (!current(r) || !part.renameTo(apk()))
                        throw new IOException("update changed");
                    prefs.edit().putString("download_sha", r.sha).apply();
                    message = "新版已下载并校验，选择“安装已下载版本”继续";
                }
                return;
            } catch (PackageStateUnavailable unavailable) {
                throw unavailable;
            } catch (Exception failure) {
                requireActive(r.site);
                if (!current(r)) throw new IOException("update changed");
            } finally {
                if (part.exists() && !part.delete()) throw new IOException("discard invalid route");
            }
        }
        throw new IOException("all update routes failed");
    }

    private synchronized void recordCheckOutcome(int state, int startRouteGen) {
        checkState = state;
        lastSuccessfulCheckAtMs =
                routeGeneration == startRouteGen ? System.currentTimeMillis() : 0L;
    }

    private synchronized void recordFailureIfNoOffer(int startRouteGen) {
        if (available == null || (website != null && checking)) {
            checkState = routeGeneration == startRouteGen ? CHECK_FAILED : CHECK_IDLE;
        }
    }

    synchronized void download() {
        if (busy || !current(available)) return;
        Release r = available;
        if (r.minSdk > packageEnv.sdkInt() || r.code <= packageEnv.installedCode(context)) return;
        busy = true;
        cancel = false;
        worker.execute(
                () -> {
                    try {
                        confirmOffer(r);
                        downloadFile(r);
                    } catch (InsufficientSpaceException e) {
                        message = "存储空间不足，无法下载或续传更新，请清理空间后重试";
                        AppLog.w("UpdateManager", "Insufficient space for update download", e);
                    } catch (InterruptedIOException e) {
                        message = cancel ? "下载已取消" : r.signed() ? "下载超时，请重试" : "下载超时，已保留进度，可再次下载继续";
                    } catch (Exception e) {
                        message =
                                e instanceof PackageStateUnavailable
                                        ? e.getMessage()
                                        : r.site == null
                                                ? "下载或校验失败，未安装。请重试或从官方发布页下载"
                                                : "下载或网站复核失败，未安装。请重新检查更新";
                        if (r.site == null) AppLog.w("UpdateManager", "Download failed", e);
                    } finally {
                        synchronized (UpdateManager.this) {
                            if (r.site != website) message = "尚未检查更新";
                            percent = -1;
                            busy = false;
                        }
                        changed();
                    }
                });
    }

    synchronized boolean beginPreparation(Release r) {
        if (busy || !current(r) || !ready()) return false;
        busy = true;
        cancel = false;
        return true;
    }

    // Installation/export finishes on the UI queue, which may run after a new login.
    synchronized boolean finishPreparation(Release r) {
        busy = false;
        if (website == r.site && (website == null || website.active())) return true;
        if (connectedCheck) automatic();
        changed();
        return false;
    }

    private void clearOffer() {
        available = null;
        prefs.edit().remove("metadata").remove("download_sha").remove("partial_sha").apply();
        apk().delete();
        new File(folder(), "release.part").delete();
    }

    void cancel() {
        cancel = true;
        Website site = website;
        if (site != null) site.cancel();
        HttpURLConnection active = activeConnection;
        if (active != null) workerCancel(active);
        message = "正在取消…";
        changed();
    }

    private void workerCancel(HttpURLConnection active) {
        new Thread(active::disconnect, "MarcoMovie-cancel-update").start();
    }

    void downloadFile(Release r) throws Exception {
        if (r.signed()) {
            downloadSigned(r);
            return;
        }
        File dir = folder();
        File part = new File(dir, "release.part");
        File staleApk = apk();
        if (staleApk.exists() && !r.sha.equals(prefs.getString("download_sha", ""))) {
            staleApk.delete();
        }
        // Validate existing partial file first before calculating required remaining free space.
        boolean validPartial =
                part.isFile()
                        && r.sha.equals(prefs.getString("partial_sha", ""))
                        && part.length() > 0
                        && part.length() <= r.size;
        if (!validPartial) {
            if (part.exists() && !part.delete()) {
                throw new IOException("discard stale partial APK");
            }
            prefs.edit().putString("partial_sha", r.sha).apply();
        }
        percent = (int) (part.length() * 100 / r.size);
        boolean verified = false;
        boolean spaceFailed = false;
        try {
            Exception failure = null;
            boolean valid = false;

            // If temp file is already complete, verify it first without requiring download space.
            if (part.isFile() && part.length() == r.size) {
                try {
                    apkVerifier.verify(context, part, r);
                    valid = true;
                } catch (PackageStateUnavailable retry) {
                    throw retry;
                } catch (Exception e) {
                    failure = e;
                    if (!part.delete()) throw new IOException("discard invalid APK", e);
                    percent = 0;
                }
            }

            if (!valid) {
                ensureSpaceForResume(dir, r.size, part.isFile() ? part.length() : 0L);
                String[] sources = r.downloads;
                for (int source = 0; source < sources.length && !valid; source++) {
                    for (int attempt = 0; attempt < 2 && part.length() < r.size; attempt++) {
                        if (cancel) throw new InterruptedIOException();
                        ensureSpaceForResume(dir, r.size, part.isFile() ? part.length() : 0L);
                        message = "正在从 CloudTV 下载 " + r.version;
                        changed();
                        try {
                            transfer(r, part, sources[source]);
                            failure = null;
                        } catch (InsufficientSpaceException ise) {
                            spaceFailed = true;
                            throw ise;
                        } catch (IOException e) {
                            failure = e;
                            if (cancel) throw new InterruptedIOException();
                            String msg = e.getMessage();
                            if (msg != null && msg.contains("http 416")) {
                                if (part.exists() && !part.delete()) {
                                    throw new IOException("reset 416 partial APK", e);
                                }
                                percent = 0;
                                continue;
                            }
                            if (msg != null && msg.contains("404")) break;
                        }
                    }
                    if (part.isFile() && part.length() == r.size) {
                        try {
                            apkVerifier.verify(context, part, r);
                            valid = true;
                        } catch (PackageStateUnavailable retry) {
                            throw retry;
                        } catch (Exception e) {
                            failure = e;
                            if (!part.delete()) throw new IOException("discard invalid APK", e);
                            percent = 0;
                        }
                    }
                }
            }
            if (!valid) {
                if (failure != null) throw failure;
                throw new IOException("short download");
            }
            if (cancel) throw new InterruptedIOException();
            if (apk().exists() && !apk().delete()) throw new IOException("replace");
            if (!part.renameTo(apk())) throw new IOException("rename");
            prefs.edit().putString("download_sha", r.sha).remove("partial_sha").apply();
            message = "新版已下载并校验，选择“安装已下载版本”继续";
            verified = true;
        } catch (InsufficientSpaceException ise) {
            spaceFailed = true;
            throw ise;
        } finally {
            if (cancel) {
                part.delete();
                prefs.edit().remove("partial_sha").apply();
            }
            if (!verified && !cancel && !spaceFailed && part.exists()) {
                message = "下载中断，已保留进度，可再次下载继续";
            }
        }
    }

    private void ensureSpaceForResume(File dir, long totalSize, long existingValidBytes)
            throws InsufficientSpaceException {
        long usable = spaceProvider.usableSpace(dir);
        long required = UpdatePolicy.requiredFreeBytes(totalSize, existingValidBytes);
        if (!UpdatePolicy.hasEnoughSpace(usable, totalSize, existingValidBytes)) {
            throw new InsufficientSpaceException(usable, required);
        }
    }

    private void transfer(Release r, File part, String address) throws Exception {
        long offset = part.isFile() ? part.length() : 0L;
        HttpURLConnection conn = connector.open(address, offset);
        activeConnection = conn;
        try {
            long start =
                    UpdatePolicy.resumeOffset(
                            offset,
                            conn.getResponseCode(),
                            conn.getHeaderField("Content-Range"),
                            r.size);
            if (start == 0 && offset > 0) {
                // Server returned 200 (full restart). Truncating part frees `offset` bytes,
                // so usable + offset must still cover totalSize + reserve.
                long effectiveUsable = spaceProvider.usableSpace(part.getParentFile()) + offset;
                long fullRequired = UpdatePolicy.requiredFreeBytes(r.size, 0L);
                if (effectiveUsable < fullRequired) {
                    throw new InsufficientSpaceException(
                            spaceProvider.usableSpace(part.getParentFile()), fullRequired);
                }
            }
            long declared = parseContentLength(conn);
            if (declared == 0 && r.size - start > 0) throw new IOException("size");
            if (declared > 0 && declared != r.size - start) throw new IOException("size");
            try (InputStream in = conn.getInputStream();
                    OutputStream out = new FileOutputStream(part, start > 0)) {
                byte[] bytes = new byte[32768];
                long total = start;
                int n, last = -1;
                while ((n = in.read(bytes)) != -1) {
                    if (cancel) throw new InterruptedIOException();
                    total += n;
                    if (total > r.size) throw new IOException("limit");
                    out.write(bytes, 0, n);
                    int now = (int) (total * 100 / r.size);
                    if (now != last) {
                        last = now;
                        percent = now;
                        changed();
                    }
                }
                if (total != r.size) throw new IOException("short download");
            }
        } finally {
            activeConnection = null;
            conn.disconnect();
        }
    }

    private static long parseContentLength(HttpURLConnection conn) {
        String header = conn.getHeaderField("Content-Length");
        if (header != null && !header.trim().isEmpty()) {
            try {
                return Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return conn.getContentLength();
    }

    File verifiedDownload(Release release) throws Exception {
        if (!current(release) || !supportsAbi(release)) throw new IOException("update changed");
        confirmOffer(release);
        File file = apk();
        try {
            apkVerifier.verify(context, file, release);
            if (!current(release) || cancel) throw new IOException("update changed");
            return file;
        } catch (PackageStateUnavailable retry) {
            throw retry;
        } catch (Exception invalid) {
            // Leave the offer available, but make the next action a fresh download.
            prefs.edit().remove("download_sha").remove("pending_code").apply();
            file.delete();
            throw invalid;
        }
    }

    static void verifyApk(Context c, File file, Release r) throws Exception {
        if (file.length() != r.size || !sha(file).equals(r.sha)) throw new IOException("digest");
        int flags =
                Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES
                        : PackageManager.GET_SIGNATURES;
        PackageInfo current, next;
        try {
            PackageManager pm = c.getPackageManager();
            current = pm.getPackageInfo(c.getPackageName(), flags);
            next =
                    pm.getPackageArchiveInfo(
                            file.getAbsolutePath(), flags | PackageManager.GET_META_DATA);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            throw new PackageStateUnavailable(e);
        }
        if (current == null) throw new PackageStateUnavailable(null);
        if (next == null
                || !c.getPackageName().equals(next.packageName)
                || packageCode(next) != r.code
                || packageCode(current) <= 0
                || packageCode(next) <= packageCode(current)
                || !r.version.equals(next.versionName)
                || next.applicationInfo == null
                || (Build.VERSION.SDK_INT >= 24
                        && (next.applicationInfo.minSdkVersion != r.minSdk
                                || next.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT)))
            throw new IOException("package identity or compatibility");
        boolean nextMobile =
                UpdatePolicy.mobileEdition(
                        next.applicationInfo.metaData == null
                                ? null
                                : next.applicationInfo.metaData.getString(
                                        "com.cloud.movie.EDITION"));
        if (nextMobile != mobileEdition(c)) throw new IOException("安装包类型不匹配");
        Set<String> a = packageSignatures(current), b = packageSignatures(next);
        if (a.isEmpty()) throw new PackageStateUnavailable(null);
        if (!a.equals(b)) throw new IOException("signer");
        UpdatePolicy.verifyNativeAbi(file, r.abi);
    }

    @SuppressWarnings("deprecation")
    private static Set<String> packageSignatures(PackageInfo info) {
        if (info == null) return Collections.emptySet();
        if (Build.VERSION.SDK_INT >= 28) {
            if (info.signingInfo == null) return Collections.emptySet();
            if (info.signingInfo.hasMultipleSigners())
                return signatures(info.signingInfo.getApkContentsSigners());
            android.content.pm.Signature[] history =
                    info.signingInfo.getSigningCertificateHistory();
            // CloudTV requires the exact current signer, even if old certificates overlap.
            if (history == null || history.length == 0) return Collections.emptySet();
            return Collections.singleton(history[history.length - 1].toCharsString());
        }
        return signatures(info.signatures);
    }

    private static Set<String> signatures(android.content.pm.Signature[] signatures) {
        Set<String> result = new HashSet<>();
        if (signatures != null)
            for (android.content.pm.Signature s : signatures) result.add(s.toCharsString());
        return result;
    }

    static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] b = new byte[32768];
            int n;
            while ((n = in.read(b)) != -1) digest.update(b, 0, n);
        }
        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest()) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    static HttpURLConnection open(String address) throws Exception {
        return open(address, 0);
    }

    private static HttpURLConnection open(String address, long offset) throws Exception {
        for (int hops = 0; hops < 6; hops++) {
            if (!UpdatePolicy.transferUrl(address)) throw new IOException("untrusted host");
            HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(12000);
            c.setReadTimeout(45000);
            if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
            if (offset == 0 && address.endsWith(".json")) {
                c.setRequestProperty("Cache-Control", "no-cache");
            }
            c.setRequestProperty("User-Agent", "MarcoMovie-Updater");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setUseCaches(false);
            int status;
            try {
                status = c.getResponseCode();
            } catch (Exception e) {
                c.disconnect();
                throw e;
            }
            if (status == 200 || (offset > 0 && (status == 206 || status == 416))) return c;
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null) throw new IOException("redirect");
                address = new URI(address).resolve(next).toString();
            } else {
                c.disconnect();
                throw new IOException("HTTP " + status);
            }
        }
        throw new IOException("redirect limit");
    }

    private JSONObject readRelease(String channel) throws Exception {
        Exception failure = null;
        boolean mobile = mobileEdition();
        for (String address : UpdatePolicy.feeds(channel, mobile)) {
            if (cancel) throw new InterruptedIOException();
            try {
                return new JSONObject(new String(readFeed(address), "UTF-8"));
            } catch (Exception e) {
                failure = e;
                if (cancel) throw new InterruptedIOException();
            }
        }
        throw failure == null ? new IOException("no update source") : failure;
    }

    private byte[] readFeed(String address) throws Exception {
        HttpURLConnection c = connector.open(address, 0);
        activeConnection = c;
        try (InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            int n;
            while ((n = in.read(bytes)) != -1) {
                if (cancel) throw new InterruptedIOException();
                if (out.size() + n > 32768) throw new IOException("feed limit");
                out.write(bytes, 0, n);
            }
            return out.toByteArray();
        } finally {
            activeConnection = null;
            c.disconnect();
        }
    }
}
