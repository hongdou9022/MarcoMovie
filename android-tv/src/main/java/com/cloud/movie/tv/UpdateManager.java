// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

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
        Release(JSONObject o, String channel, boolean mobile) throws Exception {
            super(o, channel, mobile, android.os.Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a");
        }

        Release(
                JSONObject data,
                String channel,
                String abi,
                String repository,
                String[] proxies,
                long expiresAt)
                throws Exception {
            super(data, channel, false, abi, repository, proxies, expiresAt);
        }
    }

    private static UpdateManager instance;
    private static volatile boolean awaitingStation;

    static void expectStation() {
        awaitingStation = true;
    }

    interface Website extends Connector {
        String scope();

        boolean current();

        // null is reserved for an authenticated HTTP 404.
        Answer query(String channel, int installed, int sdk, String abi) throws Exception;
    }

    static final class Answer {
        final Release release;
        final String status;

        Answer(Release release, String status) {
            this.release = release;
            this.status = status;
        }
    }

    private volatile Website site;
    private volatile boolean automaticOffer;
    private volatile long attemptedAt;
    private volatile Release verifiedReady;
    private volatile boolean retryOnConnection;

    static synchronized UpdateManager get(Context c) {
        if (instance == null) instance = new UpdateManager(c.getApplicationContext());
        return instance;
    }

    final Context context;
    final SharedPreferences prefs;
    final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t =
                                new Thread(
                                        () -> {
                                            try {
                                                android.os.Process.setThreadPriority(
                                                        android.os.Process
                                                                .THREAD_PRIORITY_BACKGROUND);
                                            } catch (Throwable ignored) {
                                            }
                                            r.run();
                                        },
                                        "tv-update-check");
                        t.setDaemon(true);
                        return t;
                    });
    final Handler main = new Handler(Looper.getMainLooper());
    volatile Release available;
    volatile String message = "尚未检查更新";
    volatile boolean busy;
    volatile int percent = -1;
    private volatile boolean cancel;
    private volatile HttpURLConnection activeConnection;
    private Runnable listener;
    private long noticedCode;

    synchronized void bind(Website next) {
        if (!next.current()) return;
        awaitingStation = false;
        Website previous = site;
        if (previous != null && previous.current()) return;
        site = next;
        if (previous == null && next.scope().isEmpty() && prefs.getInt("bound", 0) == 0) return;
        if (!next.scope().isEmpty()) prefs.edit().putInt("bound", 1).apply();
        available = null;
        verifiedReady = null;
        retryOnConnection = false;
        automaticOffer = false;
        noticedCode = attemptedAt = 0;
        if (busy) cancel();
        message = next.scope().isEmpty() ? "请登录网站后检查更新" : "已连接网站";
        changed();
        worker.execute(
                () -> {
                    if (site != next || !next.current()) return;
                    // A legacy offer must not survive joining a station or changing accounts.
                    prefs.edit()
                            .remove("metadata")
                            .remove("partial_sha")
                            .remove("pending_code")
                            .apply();
                    new File(folder(), "release.part").delete();
                    if (previous != null
                            || next.scope().isEmpty()
                            || !next.scope().equals(prefs.getString("download_owner", "")))
                        clearDownload();
                    if (!next.scope().isEmpty()) automatic();
                });
    }

    private boolean valid(Website owner) {
        return site == owner && (owner == null ? !awaitingStation : owner.current());
    }

    private static boolean signedIn(Website owner) {
        return owner != null && !owner.scope().isEmpty();
    }

    synchronized Release offer() {
        Release r = available;
        return r != null
                        && valid(site)
                        && (r.expiresAt == 0 || r.expiresAt > System.currentTimeMillis())
                ? r
                : null;
    }

    private String skipKey() {
        Website owner = site;
        return "skip." + (owner == null ? "" : owner.scope()) + "." + channel();
    }

    synchronized void skip(Release expected) {
        if (expected != null && expected == offer())
            prefs.edit().putInt(skipKey(), expected.code).apply();
    }

    boolean cancelled() {
        return cancel;
    }

    synchronized Website beginAction(Release expected, String status) {
        if (site == null || busy || expected == null || expected != offer()) return null;
        busy = true;
        cancel = false;
        message = status;
        return site;
    }

    // Install/export finishes on the UI queue. A new account may already have tried to
    // start its first check while this callback was still pending.
    synchronized boolean finishAction(Website owner) {
        busy = false;
        if (valid(owner)) return true;
        if (signedIn(site) && attemptedAt == 0) automatic();
        changed();
        return false;
    }

    interface Connector {
        HttpURLConnection open(String address, long offset) throws Exception;
    }

    final Connector connector;
    private final String[] supportedAbis;

    private UpdateManager(Context c) {
        this(c, c.getSharedPreferences("updates", 0), UpdateManager::open);
    }

    UpdateManager(Context c, SharedPreferences preferences, Connector connection) {
        this(c, preferences, connection, Build.SUPPORTED_ABIS);
    }

    UpdateManager(Context c, SharedPreferences preferences, Connector connection, String[] abis) {
        supportedAbis = abis;
        context = c;
        prefs = preferences;
        connector = connection;
        int code = installedCode(c), old = prefs.getInt("installed_code", code);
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
                    || available.minSdk > Build.VERSION.SDK_INT) clearOffer();
        } else if (code > old) {
            clearOffer();
        }
        if (code > old) {
            // A manual upgrade can stop below the version already being downloaded.
            if (available != null) {
                File part = new File(folder(), "release.part");
                if (!available.sha.equals(prefs.getString("partial_sha", ""))
                        || part.length() == 0
                        || part.length() > available.size) {
                    prefs.edit().remove("partial_sha").apply();
                    part.delete();
                }
                if (!available.sha.equals(prefs.getString("download_sha", ""))
                        || apk().length() != available.size) {
                    prefs.edit().remove("download_sha").apply();
                    apk().delete();
                }
            }
            prefs.edit()
                    .putString("result", "已升级至 " + installedVersion(context) + "。" + bridgeNote())
                    .remove("pending_code")
                    .remove("last_attempt")
                    .apply();
        } else if (prefs.contains("pending_code"))
            prefs.edit()
                    .putString("result", "上次安装未完成，当前版本仍可使用。可重新选择安装。")
                    .remove("pending_code")
                    .apply();
        prefs.edit().putInt("installed_code", code).apply();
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
        return mobileEdition(context);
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
        if (!"com.cloud.movie.tv".equals(context.getPackageName())
                || info.metaData == null
                || !"tv".equals(info.metaData.getString("com.cloud.movie.tv.EDITION")))
            throw new IllegalStateException("无法识别安装版本");
        return false;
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
        main.post(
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
        Release r = offer();
        // Signed files are inspected by the update worker, never by a UI progress tick.
        if (r != null && r.expiresAt != 0) return r == verifiedReady;
        return r != null
                && r.code > installedCode(context)
                && apk().isFile()
                && apk().length() == r.size
                && r.sha.equals(prefs.getString("download_sha", ""));
    }

    boolean consumeNotice() {
        return consumeNotice(true);
    }

    synchronized boolean consumeNotice(boolean canPrompt) {
        if (!canPrompt) return false;
        Release r = offer();
        if (r == null
                || !automaticOffer
                || busy
                || prefs.getInt(skipKey(), 0) == r.code
                || (r.expiresAt == 0 && r.code <= installedCode(context))
                || noticedCode == r.code
                || "off".equals(mode())) return false;
        noticedCode = r.code;
        return true;
    }

    void setMode(String value) {
        if (!Arrays.asList("notify", "download", "off").contains(value)) return;
        prefs.edit().putString("mode", value).apply();
        if ("off".equals(value)) cancel = true;
        changed();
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
        attemptedAt = 0;
        verifiedReady = null;
        message = "渠道已切换，请检查更新";
        changed();
        return true;
    }

    void automatic() {
        automatic(null);
    }

    synchronized void reconnected() {
        if (!busy && signedIn(site) && retryOnConnection && !"off".equals(mode())) check(false);
    }

    boolean automatic(Runnable onFinished) {
        Website owner = site;
        long last = signedIn(owner) ? attemptedAt : prefs.getLong("last_attempt", 0);
        if (!"off".equals(mode()) && System.currentTimeMillis() - last >= 6 * 60 * 60 * 1000L) {
            return check(false, onFinished);
        }
        return false;
    }

    synchronized void check(boolean manual) {
        check(manual, null);
    }

    synchronized boolean check(boolean manual, final Runnable onFinished) {
        if (busy) return false;
        final Website owner = site;
        if (!valid(owner) || (!signedIn(owner) && prefs.getInt("bound", 0) != 0)) {
            message = "请连接网站后检查更新";
            changed();
            return false;
        }
        busy = true;
        cancel = false;
        automaticOffer = false;
        retryOnConnection = false;
        if (signedIn(owner)) available = null;
        message = "正在检查更新…";
        percent = -1;
        changed();
        final String channel = channel();
        attemptedAt = System.currentTimeMillis();
        if (!signedIn(owner)) prefs.edit().putLong("last_attempt", attemptedAt).apply();
        worker.execute(
                () -> {
                    try {
                        int installed = installedCode(context);
                        if (installed == Integer.MAX_VALUE)
                            throw new IOException("installed version");
                        if (!valid(owner)) return;
                        boolean mobile = mobileEdition();
                        Answer answer = signedIn(owner) ? query(owner, installed, channel) : null;
                        if (cancel || !valid(owner)) throw new InterruptedIOException();
                        JSONObject data = answer == null ? readRelease(channel) : null;
                        Release r =
                                answer == null
                                        ? new Release(data, channel, mobile)
                                        : answer.release;
                        if (cancel || !valid(owner)) throw new InterruptedIOException();
                        if (r == null) {
                            clearOffer();
                            message = answer.status;
                            return;
                        }
                        if (!UpdatePolicy.newer(r.code, installed)) {
                            clearOffer();
                            message = "当前渠道暂无更高版本（本机 " + installedVersion(context) + "）";
                        } else if (!supportsAbi(r) || r.minSdk > Build.VERSION.SDK_INT) {
                            clearOffer();
                            message =
                                    !supportsAbi(r)
                                            ? "新版不支持当前设备架构，已停止下载"
                                            : "发现新版，但其系统版本要求不适合本机，已停止下载";
                        } else {
                            if (r.expiresAt != 0
                                    && owner.scope().equals(prefs.getString("download_owner", ""))
                                    && r.sha.equals(prefs.getString("download_sha", ""))) {
                                try {
                                    verifyApk(context, apk(), r);
                                    verifiedReady = r;
                                } catch (PackageStateUnavailable retry) {
                                    throw retry;
                                } catch (Exception damaged) {
                                    clearDownload();
                                }
                            }
                            synchronized (this) {
                                if (!valid(owner) || cancel) return;
                                available = r;
                                automaticOffer = !manual || owner == null;
                                message = "发现新版 " + r.version;
                            }
                            if (!signedIn(owner))
                                prefs.edit().putString("metadata", data.toString()).apply();
                            if ("download".equals(mode())
                                    && !ready()
                                    && (manual || prefs.getInt(skipKey(), 0) != r.code))
                                downloadFile(r);
                        }
                    } catch (InterruptedIOException e) {
                        retryOnConnection = !cancel && signedIn(owner) && available == null;
                        message = cancel ? "已取消，当前版本不受影响" : "网络连接超时，请稍后重试";
                    } catch (Exception e) {
                        message =
                                e instanceof PackageStateUnavailable
                                        ? e.getMessage()
                                        : "检查或下载失败，请检查网络后重试；现有版本仍可使用";
                        if (signedIn(owner) && valid(owner) && available == null) {
                            retryOnConnection = true;
                            message = "网站更新检查或清单验证失败，请稍后重试";
                        }
                    } finally {
                        if (!valid(owner)) message = "网站账号已切换";
                        busy = false;
                        percent = -1;
                        changed();
                        if (onFinished != null) {
                            try {
                                onFinished.run();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
        return true;
    }

    synchronized void download() {
        Release r = offer();
        if (busy || r == null) return;
        if (r.minSdk > Build.VERSION.SDK_INT
                || (r.expiresAt == 0 && r.code <= installedCode(context))) return;
        busy = true;
        cancel = false;
        worker.execute(
                () -> {
                    try {
                        downloadFile(confirm(r, true));
                    } catch (InterruptedIOException e) {
                        message =
                                cancel
                                        ? "下载已取消"
                                        : r.expiresAt == 0 ? "下载超时，已保留进度，可再次下载继续" : "下载超时，请重试";
                    } catch (Exception e) {
                        message =
                                e instanceof PackageStateUnavailable
                                        ? e.getMessage()
                                        : "下载或校验失败，未安装。请重新检查更新";
                    } finally {
                        busy = false;
                        percent = -1;
                        changed();
                    }
                });
    }

    private void clearOffer() {
        available = null;
        prefs.edit().remove("metadata").remove("partial_sha").apply();
        clearDownload();
        new File(folder(), "release.part").delete();
    }

    private void clearDownload() {
        verifiedReady = null;
        prefs.edit().remove("download_sha").remove("download_owner").apply();
        apk().delete();
    }

    void cancel() {
        cancel = true;
        HttpURLConnection active = activeConnection;
        if (active != null) workerCancel(active);
        message = "正在取消…";
        changed();
    }

    private void workerCancel(HttpURLConnection active) {
        new Thread(active::disconnect, "MarcoMovie-cancel-update").start();
    }

    private Answer query(Website owner, int installed, String requested) throws Exception {
        if (installed == Integer.MAX_VALUE || !valid(owner)) throw new IOException("account");
        String abi = android.os.Process.is64Bit() ? "arm64-v8a" : "armeabi-v7a";
        Answer answer = owner.query(requested, installed, Build.VERSION.SDK_INT, abi);
        if (!valid(owner)) throw new IOException("account");
        return answer;
    }

    // Recheck station policy before a later user action. A previous 404 is not permission
    // to keep using GitHub after the station has enabled or disabled its own policy.
    private Release confirm(Release r, boolean refreshRoutes) throws Exception {
        Website owner = site;
        if (r != offer() || cancel) throw new InterruptedIOException();
        if (!signedIn(owner)) return r;
        try {
            Answer answer = query(owner, installedCode(context), channel());
            synchronized (this) {
                if (r != offer() || cancel || !valid(owner)) throw new InterruptedIOException();
                if (answer == null && r.expiresAt == 0) return r;
                Release fresh = answer == null ? null : answer.release;
                if (fresh == null
                        || r.expiresAt == 0
                        || fresh.code != r.code
                        || fresh.size != r.size
                        || !fresh.sha.equals(r.sha)
                        || fresh.preview != r.preview
                        || fresh.minSdk != r.minSdk
                        || !fresh.url.equals(r.url)) throw new IOException("website offer changed");
                if (refreshRoutes) available = fresh;
                return refreshRoutes ? fresh : r;
            }
        } catch (Exception unavailable) {
            synchronized (this) {
                if (r == available && !cancel) available = null;
            }
            throw unavailable;
        }
    }

    private HttpURLConnection openPublic(String address, long offset) throws Exception {
        Website owner = site;
        if (cancel || !valid(owner)) throw new InterruptedIOException();
        return (owner == null ? connector : owner).open(address, offset);
    }

    private void downloadSigned(Release r) throws Exception {
        File dir = folder();
        for (int route = 0; route < r.downloads.length; route++) {
            if (cancel || offer() != r) throw new InterruptedIOException();
            if (dir.getUsableSpace() < r.size + 16 * 1024 * 1024L) throw new IOException("space");
            File part = File.createTempFile("tv-route-", ".part", dir);
            try {
                percent = 0;
                message =
                        route == r.downloads.length - 1
                                ? "正在从 GitHub 直连下载"
                                : "正在从下载线路 " + (route + 1) + " 下载";
                changed();
                try {
                    transfer(r, part, r.downloads[route]);
                    if (offer() != r || cancel) throw new InterruptedIOException();
                    verifyApk(context, part, r);
                } catch (PackageStateUnavailable retry) {
                    throw retry;
                } catch (Exception rejected) {
                    if (offer() != r || cancel) throw new InterruptedIOException();
                    if (route + 1 == r.downloads.length) throw new IOException("download failed");
                    continue;
                }
                promote(r, part);
                return;
            } finally {
                if (part.exists() && !part.delete())
                    throw new IOException("discard partial update");
            }
        }
    }

    private void promote(Release r, File part) throws Exception {
        Website owner = site;
        if (cancel || offer() != r || !valid(owner)) throw new InterruptedIOException();
        if (apk().exists() && !apk().delete()) throw new IOException("replace");
        if (!part.renameTo(apk())) throw new IOException("rename");
        prefs.edit()
                .putString("download_sha", r.sha)
                .putString("download_owner", owner == null ? "" : owner.scope())
                .remove("partial_sha")
                .apply();
        if (r.expiresAt != 0 && offer() == r) verifiedReady = r;
        message = "新版已下载并校验，选择“安装已下载版本”继续";
    }

    private void downloadFile(Release r) throws Exception {
        if (r.expiresAt != 0) {
            downloadSigned(r);
            return;
        }
        File part = new File(folder(), "release.part");
        if (!r.sha.equals(prefs.getString("partial_sha", "")) || part.length() > r.size) {
            if (part.exists() && !part.delete()) throw new IOException("discard stale partial APK");
            prefs.edit().putString("partial_sha", r.sha).apply();
        }
        percent = (int) (part.length() * 100 / r.size);
        boolean verified = false;
        try {
            Exception failure = null;
            boolean valid = false;
            String[] sources = r.downloads;
            for (int source = 0; source < sources.length && !valid; source++) {
                for (int attempt = 0; attempt < 2 && part.length() < r.size; attempt++) {
                    if (cancel) throw new InterruptedIOException();
                    long beforeLen = part.length();
                    if (part.getParentFile().getUsableSpace()
                            < r.size - beforeLen + 16 * 1024 * 1024L)
                        throw new IOException("space");
                    message = "正在从 CloudTV 下载 " + r.version;
                    changed();
                    try {
                        transfer(r, part, sources[source]);
                        failure = null;
                    } catch (IOException e) {
                        failure = e;
                        if (cancel) throw new InterruptedIOException();
                        if (e.getMessage() != null && e.getMessage().contains("404")) break;
                        if (sources.length > 1
                                && source == 0
                                && attempt == 0
                                && part.length() == beforeLen) {
                            break;
                        }
                    }
                }
                if (part.length() == r.size) {
                    try {
                        verifyApk(context, part, r);
                        valid = true;
                    } catch (PackageStateUnavailable retry) {
                        throw retry;
                    } catch (Exception e) {
                        failure = e;
                        if (!part.delete()) throw new IOException("discard invalid APK", e);
                    }
                }
            }
            if (!valid) {
                if (failure != null) throw failure;
                throw new IOException("short download");
            }
            promote(r, part);
            verified = true;
        } finally {
            if (cancel) {
                part.delete();
                prefs.edit().remove("partial_sha").apply();
            }
            if (!verified && !cancel && part.exists()) message = "下载中断，已保留进度，可再次下载继续";
        }
    }

    private void transfer(Release r, File part, String address) throws Exception {
        long offset = part.length();
        HttpURLConnection conn = openPublic(address, offset);
        activeConnection = conn;
        try {
            int status = conn.getResponseCode();
            String contentType = conn.getHeaderField("Content-Type");
            if (r.expiresAt != 0
                    && contentType != null
                    && contentType.toLowerCase(Locale.ROOT).contains("html"))
                throw new IOException("unexpected update response");
            if (status == 416 && offset > 0) {
                if (!part.delete()) throw new IOException("discard invalid range");
                percent = 0;
                throw new IOException("restart download");
            }
            long start =
                    UpdatePolicy.resumeOffset(
                            offset, status, conn.getHeaderField("Content-Range"), r.size);
            long declared = conn.getContentLength();
            if (r.expiresAt != 0) {
                String header = conn.getHeaderField("Content-Length");
                if (header != null && !Long.toString(r.size).equals(header.trim()))
                    throw new IOException("length");
            }
            if (declared > 0 && declared != r.size - start) throw new IOException("size");
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 128 * 1024);
                    OutputStream out =
                            new BufferedOutputStream(
                                    new FileOutputStream(part, start > 0), 128 * 1024)) {
                byte[] bytes = new byte[128 * 1024];
                long total = start;
                int n, last = -1;
                while ((n = in.read(bytes)) != -1) {
                    if (cancel || r != offer()) throw new InterruptedIOException();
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
                out.flush();
                if (total != r.size) throw new IOException("short download");
            }
        } finally {
            activeConnection = null;
            conn.disconnect();
        }
    }

    File verifiedDownload(Release release) throws Exception {
        if (release == null
                || release != offer()
                || !supportsAbi(release)
                || (release.preview && !"preview".equals(channel()))
                || (release.expiresAt == 0
                        && !(release.preview ? "preview" : "stable").equals(channel())))
            throw new IOException("update changed");
        if (signedIn(site)) confirm(release, false);
        File file = apk();
        try {
            verifyApk(context, file, release);
            if (release != offer()) throw new IOException("update changed");
            return file;
        } catch (PackageStateUnavailable retry) {
            throw retry;
        } catch (Exception invalid) {
            // Leave the offer available, but make the next action a fresh download.
            verifiedReady = null;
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
                                        "com.cloud.movie.tv.EDITION"));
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
            c.setConnectTimeout(8000);
            c.setReadTimeout(20000);
            if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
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
        for (String address : UpdatePolicy.feeds(channel, mobileEdition())) {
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
        HttpURLConnection c = openPublic(address, 0);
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
