package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Android TV only: secure account, conditional catalog, pairing and playback message I/O.
 * Kept out of the LAN remote and WebDAV pathways. Methods are serialized on receiver's IO executor. */
final class CloudTvTvStation {
    static final String VIP_REQUIRED = "客户端仅支持大会员账号，管理员请登录网页端。";
    // Check restored sessions against /me once per process. A cached role is never authoritative.
    private final Object identityLock = new Object();
    private boolean verifiedVip;
    private static CloudTvTvStation self;

    static synchronized CloudTvTvStation of(Context context) {
        if (self == null) self = new CloudTvTvStation(context.getApplicationContext());
        return self;
    }

    private final SharedPreferences prefs;
    private final Context app;
    private JSONObject session;
    private volatile CloudTvSnapshot snapshot;
    private Cms.Config catalog;

    // UI reads must never wait for the monitor while a catalog or credential
    // transaction is being encrypted, parsed, or written to disk.
    private static final class Identity {
        final long generation;
        final String name, scope, origin, device;

        Identity(long generation, String name, String scope, String origin, String device) {
            this.generation = generation;
            this.name = name;
            this.scope = scope;
            this.origin = origin;
            this.device = device;
        }
    }

    private volatile Identity identity;
    volatile Runnable updateIdentityListener;

    private void notifyUpdateIdentity() {
        Runnable listener = updateIdentityListener;
        if (listener != null) {
            try {
                listener.run();
            } catch (RuntimeException unavailable) {
                // An optional update task must never prevent a login or account revocation.
            }
        }
    }

    private void publishIdentity() throws Exception {
        identity =
                new Identity(
                        epoch,
                        session.optString("name"),
                        sha(session.getString("url") + "\n" + session.getString("id")),
                        session.getString("url"),
                        session.optString("deviceId", ""));
        notifyUpdateIdentity();
    }

    private volatile TvWebsiteMetadata media = TvWebsiteMetadata.EMPTY;

    TvWebsiteMetadata metadata() {
        return media;
    }

    // A restart or logout always requires a fresh authenticated drive response.
    private volatile TvWebsiteDrives drives = TvWebsiteDrives.EMPTY;
    private String driveTag = "";

    TvWebsiteDrives drives() {
        return drives;
    }

    private void setDrives(TvWebsiteDrives profile, String etag) {
        boolean invalidateLeases = drives.size() > 0 || profile == TvWebsiteDrives.EMPTY;
        drives.revokeAll();
        drives = profile;
        if (invalidateLeases) TvCloudShareResolver.clearAllLeases();
        driveTag = etag == null ? "" : etag;
    }

    boolean refreshDrives(long expected) throws Exception {
        String cached;
        synchronized (this) {
            assertGeneration(expected);
            cached = driveTag;
        }
        R response = api(expected, "me/drive-settings/device", "GET", null, cached);
        if (response.code == 304 && (cached.isEmpty() || !cached.equals(response.etag)))
            response = api(expected, "me/drive-settings/device", "GET", null, null);
        synchronized (this) {
            assertGeneration(expected);
            if (!driveTag.equals(cached)) return false;
            if (response.code == 304 && !cached.isEmpty() && cached.equals(response.etag))
                return false;
            if (response.code == 403 || response.code == 404) {
                if (drives == TvWebsiteDrives.EMPTY) return false;
                setDrives(TvWebsiteDrives.EMPTY, "");
                return true;
            }
            if (response.code != 200) throw new IOException("网站网盘配置暂不可用");
            TvWebsiteDrives next = TvWebsiteDrives.read(response.object());
            if (drives.sameAs(next)) {
                driveTag = response.etag == null ? "" : response.etag;
                return false;
            }
            setDrives(next, response.etag);
            return true;
        }
    }

    private CloudTvTvStation(Context app) {
        this.app = app;
        prefs = app.getSharedPreferences("cloudtv_tv_v2", 0);
        try {
            String sealed = prefs.getString("session", "");
            if (!prefs.getBoolean("signedOut", false) && !sealed.isEmpty())
                session = new JSONObject(SecureStorage.decrypt(sealed));
        } catch (Exception ignored) {
            prefs.edit().remove("session").apply();
        }
        if (session != null)
            try {
                media = TvWebsiteMetadata.read(session.optJSONObject("tvMedia"));
            } catch (Exception invalid) {
                session.remove("tvMedia");
                session.remove("tvMediaTag");
                session.remove("tvMediaTagV2");
            }
        if (session != null)
            try {
                publishIdentity();
            } catch (Exception invalid) {
                session = null;
                media = TvWebsiteMetadata.EMPTY;
                prefs.edit().remove("session").apply();
            }
    }

    boolean refreshArtwork(long expected) throws Exception {
        String cached;
        TvWebsiteMetadata previous;
        synchronized (this) {
            assertGeneration(expected);
            previous = media;
            // Never send a validator from the previous TMDB-only representation on upgrade.
            cached =
                    previous == TvWebsiteMetadata.EMPTY
                            ? ""
                            : session.optString("tvMediaTagV2", "");
        }
        R response = api(expected, "me/media-settings/device", "GET", null, cached);
        if (response.code == 304 && (cached.isEmpty() || !cached.equals(response.etag)))
            response = api(expected, "me/media-settings/device", "GET", null, null);
        synchronized (this) {
            assertGeneration(expected);
            if (media != previous) return false;
            if (response.code == 304 && !cached.isEmpty() && cached.equals(response.etag))
                return false;
            if (response.code == 403 || response.code == 404) {
                if (media == TvWebsiteMetadata.EMPTY) return false;
                session.remove("tvMedia");
                session.remove("tvMediaTag");
                session.remove("tvMediaTagV2");
                media = TvWebsiteMetadata.EMPTY;
            } else {
                if (response.code != 200) throw new IOException("网站影片资料设置暂不可用");
                JSONObject profile = response.object();
                TvWebsiteMetadata changed = TvWebsiteMetadata.read(profile);
                session.put("tvMedia", profile).put("tvMediaTagV2", response.etag);
                session.remove("tvMediaTag");
                media = changed;
            }
            persist();
            return true;
        }
    }

    private Identity currentIdentity() throws IOException {
        Identity current = identity;
        if (current == null || current.generation != epoch) throw new IOException("账号已切换或登录已失效");
        return current;
    }

    String accountScope() throws Exception {
        return currentIdentity().scope;
    }

    boolean persisted() {
        return !prefs.getString("session", "").isEmpty() && !prefs.getBoolean("signedOut", false);
    }

    String service() throws Exception {
        return currentIdentity().origin;
    }

    String name() {
        Identity current = identity;
        return current == null || current.generation != epoch ? "" : current.name;
    }

    private void persist() {
        if (session != null)
            try {
                String enc = SecureStorage.encrypt(session.toString());
                if (!enc.isEmpty()) {
                    WorkerPreferences.persist(
                            prefs.edit().putString("session", enc).remove("signedOut"));
                    return;
                }
            } catch (Exception ignored) {
            }
        WorkerPreferences.persist(prefs.edit().remove("session"));
    }

    static String checkedOrigin(String value) throws Exception {
        return TvAccountOrigin.parse(value);
    }

    private static String sha(String value) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x :
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
            b.append(String.format(Locale.ROOT, "%02x", x & 255));
        return b.toString();
    }

    private final Object loginLock = new Object();
    private final java.util.Set<HttpURLConnection> requests =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<HttpURLConnection, Boolean>());

    private void cancelRequests() {
        for (HttpURLConnection connection : requests)
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
            }
    }

    private String installation() throws IOException {
        String install = prefs.getString("installation", "");
        if (!install.isEmpty()) return install;
        install = UUID.randomUUID().toString();
        if (!WorkerPreferences.persist(prefs.edit().putString("installation", install)))
            throw new IOException("安装标识不可用");
        return install;
    }

    private synchronized void checkLogin(long expected) throws IOException {
        if (session != null || epoch != expected) throw new IOException("登录已取消，请重试");
    }

    // The page can cancel without waiting for HTTPS, encryption or a preferences write.
    static class LoginAttempt {
        final long generation;
        private final java.util.concurrent.atomic.AtomicBoolean open =
                new java.util.concurrent.atomic.AtomicBoolean(true);

        LoginAttempt(long generation) {
            this.generation = generation;
        }

        final void cancel() {
            open.set(false);
        }

        final boolean active() {
            return open.get();
        }

        final boolean claim() {
            return open.compareAndSet(true, false);
        }
    }

    private void finishLogin(LoginAttempt attempt, String base, R response) throws Exception {
        if (acceptLogin(attempt, base, response)) return;
        // A late successful response created a real device session. Revoke that response only.
        if (response.code == 200)
            http(
                    base,
                    "auth/logout",
                    "POST",
                    new JSONObject(),
                    required(response.object(), "accessToken"),
                    null);
        throw new IOException("登录已取消");
    }

    private synchronized boolean acceptLogin(LoginAttempt attempt, String base, R response)
            throws Exception {
        if (session != null || epoch != attempt.generation || !attempt.active()) return false;
        if (response.code == 401) throw new IOException("账号或密码错误，或账号不可用");
        if (response.code == 403)
            throw new IOException(
                    "vip_required".equals(response.raw) ? VIP_REQUIRED : "此设备已被撤销或类型不匹配");
        JSONObject data = response.object(), user = data.getJSONObject("user");
        if (!"vip".equals(user.optString("role"))) throw new IOException(VIP_REQUIRED);
        JSONObject accepted =
                new JSONObject()
                        .put("url", base)
                        .put("name", required(user, "username"))
                        .put("id", required(user, "id"))
                        .put("deviceId", required(data, "deviceId"))
                        .put("access", required(data, "accessToken"))
                        .put("refresh", required(data, "refreshToken"));
        if (!attempt.claim()) return false;
        session = accepted;
        verifiedVip = true;
        ++epoch;
        publishIdentity();
        persist();
        return true;
    }

    void login(String url, String user, String password) throws Exception {
        login(url, user, password, new LoginAttempt(epoch));
    }

    void login(String url, String user, String password, LoginAttempt attempt) throws Exception {
        synchronized (loginLock) {
            checkLogin(attempt.generation);
            if (!attempt.active()) throw new IOException("登录已取消");
            String base = checkedOrigin(url);
            R response =
                    http(
                            base,
                            "auth/login",
                            "POST",
                            new JSONObject()
                                    .put("clientKind", "android_tv")
                                    .put("installationId", installation())
                                    .put("username", user.trim())
                                    .put("password", password),
                            null,
                            null);
            finishLogin(attempt, base, response);
        }
    }

    // Only the public ticket is shown on screen. The exchange secret belongs to this dialog.
    static final class LoginCode extends LoginAttempt {
        final String server, ticket;
        private final String secret;

        LoginCode(String base, long gen, JSONObject data) throws Exception {
            super(gen);
            server = base;
            ticket = data.getString("ticket");
            secret = data.getString("secret");
            if (!ticket.matches("[0-9a-f]{64}") || !secret.matches("[0-9a-f]{64}"))
                throw new IOException("无效登录码");
        }

        String qr() throws Exception {
            return "cloudtv://login?server="
                    + URLEncoder.encode(server, "UTF-8")
                    + "&ticket="
                    + ticket;
        }
    }

    LoginCode startCode(String url, long expected) throws Exception {
        synchronized (loginLock) {
            checkLogin(expected);
            String base = checkedOrigin(url);
            R response =
                    http(
                            base,
                            "auth/tv/start",
                            "POST",
                            new JSONObject().put("installationId", installation()),
                            null,
                            null);
            checkLogin(expected);
            return new LoginCode(base, expected, response.object());
        }
    }

    boolean exchangeCode(LoginCode code) throws Exception {
        synchronized (loginLock) {
            checkLogin(code.generation);
            if (!code.active()) throw new IOException("登录已取消");
            R response =
                    http(
                            code.server,
                            "auth/tv/exchange",
                            "POST",
                            new JSONObject().put("ticket", code.ticket).put("secret", code.secret),
                            null,
                            null);
            if (response.code == 202) return false;
            if (response.code == 410) throw new IOException("登录码已失效");
            finishLogin(code, code.server, response);
            return true;
        }
    }

    static final class R {
        final int code;
        final String raw, etag;
        final long revision;

        R(int c, String r, String e, long v) {
            code = c;
            raw = r;
            etag = e;
            revision = v;
        }

        void ok() throws Exception {
            if (code < 200 || code >= 300) throw new IOException("CloudTV " + code);
        }

        JSONObject object() throws Exception {
            ok();
            return new JSONObject(raw);
        }

        JSONArray array() throws Exception {
            ok();
            return new JSONArray(raw);
        }
    }

    static long retryAt(java.net.HttpURLConnection c) {
        long now = System.currentTimeMillis();
        String v = c.getHeaderField("Retry-After");
        if (v == null) return now + 30000;
        try {
            long sec = Long.parseLong(v.trim());
            return sec < 0
                    ? now + 30000
                    : now + Math.min(sec, (Long.MAX_VALUE - now) / 1000L) * 1000L;
        } catch (Exception date) {
            return Math.max(now + 1000L, c.getHeaderFieldDate("Retry-After", now + 30000L));
        }
    }

    private static String libraryFailure(HttpURLConnection h) {
        try (InputStream in = h.getErrorStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) return "";
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > 65536) return "";
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    static String publicError(java.net.HttpURLConnection c) {
        try (java.io.InputStream in = c.getErrorStream()) {
            if (in == null) return "";
            byte[] b = new byte[4096];
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r <= 0) break;
                n += r;
            }
            String e =
                    new JSONObject(new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8))
                            .optString("error");
            return "pending".equals(e) || "vip_required".equals(e) ? e : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private R http(
            String base, String path, String method, JSONObject data, String token, String tag)
            throws Exception {
        return http(base, path, method, data, token, tag, 1);
    }

    private R http(
            String base,
            String path,
            String method,
            JSONObject data,
            String token,
            String tag,
            int librarySchema)
            throws Exception {
        if ((!path.matches("[A-Za-z0-9_/-]+")
                        && !("GET".equals(method)
                                && data == null
                                && path.matches(
                                        "me/updates[?]build=[1-9][0-9]{0,9}&abi=(arm64-v8a|armeabi-v7a)&os=[1-9][0-9]{0,2}&channel=(stable|preview)"))
                        && !path.matches(
                                "me/library/snapshot[?]limit=100(&page=[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+)?"))
                || path.startsWith("/")
                || path.contains("//")) throw new IOException("无效请求");
        HttpURLConnection h =
                (HttpURLConnection)
                        new URL(base + "/api/v2/" + path).openConnection(Proxy.NO_PROXY);
        requests.add(h);
        try {
            h.setConnectTimeout(7500);
            h.setReadTimeout(12000);
            h.setUseCaches(false);
            h.setInstanceFollowRedirects(false);
            h.setRequestMethod(method);
            if (librarySchema == 2 && path.startsWith("me/library/"))
                h.setRequestProperty("X-Library-Schema", "2");
            if ("GET".equals(method) && "me/media-settings/device".equals(path))
                h.setRequestProperty("X-CloudTV-Media", "2");
            if (token != null) h.setRequestProperty("Authorization", "Bearer " + token);
            if (tag != null && !tag.isEmpty())
                h.setRequestProperty("PATCH".equals(method) ? "If-Match" : "If-None-Match", tag);
            if (data != null) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = h.getOutputStream()) {
                    o.write(data.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = h.getResponseCode();
            if (status == 429) return new R(status, "", "", retryAt(h));
            if (status >= 300 && status != 304) {
                String reason =
                        status == 503
                                        || (status == 403
                                                && ("auth/login".equals(path)
                                                        || "auth/tv/exchange".equals(path)))
                                ? publicError(h)
                                : status == 409 && path.startsWith("me/library/")
                                        ? libraryFailure(h)
                                        : "";
                return new R(status, reason, "", 0);
            }
            String e = h.getHeaderField("ETag");
            long revision = 0;
            try {
                revision = Long.parseLong(h.getHeaderField("X-CloudTV-Revision"));
            } catch (Exception ignored) {
            }
            if (status == 304) return new R(status, "", e, revision);
            try (InputStream in = h.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) >= 0) {
                    if (n + out.size() > (path.startsWith("me/updates?") ? 73728 : 4194304))
                        throw new IOException("响应过大");
                    out.write(b, 0, n);
                }
                return new R(
                        status, new String(out.toByteArray(), StandardCharsets.UTF_8), e, revision);
            }
        } finally {
            requests.remove(h);
            h.disconnect();
        }
    }

    private volatile long epoch;

    long generation() {
        return epoch;
    }

    void assertGeneration(long g) throws IOException {
        if (currentIdentity().generation != g) throw new IOException("账号已切换或登录已失效");
    }

    private final Object tokenRotation = new Object();

    private void verifyRestored(long expected) throws Exception {
        synchronized (this) {
            assertGeneration(expected);
            if (verifiedVip) return;
        }
        synchronized (identityLock) {
            synchronized (this) {
                assertGeneration(expected);
                if (verifiedVip) return;
            }
            verifyIdentity(null, expected);
        }
    }

    R api(String path, String method, JSONObject body, String etag) throws Exception {
        return api(generation(), path, method, body, etag);
    }

    R api(long expected, String path, String method, JSONObject body, String etag)
            throws Exception {
        return api(expected, path, method, body, etag, 1);
    }

    R api(
            long expected,
            String path,
            String method,
            JSONObject body,
            String etag,
            int librarySchema)
            throws Exception {
        if (!"me".equals(path)) verifyRestored(expected);
        final String origin, access;
        final long g;
        synchronized (this) {
            g = expected;
            assertGeneration(g);
            origin = session.getString("url");
            access = session.getString("access");
        }
        R r = http(origin, path, method, body, access, etag, librarySchema);
        assertGeneration(g);
        if (r.code != 401 || "auth/logout".equals(path)) return r;
        String fresh;
        synchronized (tokenRotation) {
            String refresh;
            synchronized (this) {
                assertGeneration(g);
                refresh =
                        access.equals(session.getString("access"))
                                ? session.getString("refresh")
                                : null;
            }
            if (refresh != null) {
                R n =
                        http(
                                origin,
                                "auth/refresh",
                                "POST",
                                new JSONObject().put("refreshToken", refresh),
                                null,
                                null);
                synchronized (this) {
                    assertGeneration(g);
                    if (n.code == 401 || n.code == 403) {
                        expire();
                        throw new IOException("登录已失效");
                    }
                    JSONObject j = n.object();
                    String at = required(j, "accessToken"), rt = required(j, "refreshToken");
                    session.put("access", at).put("refresh", rt);
                    persist();
                }
            }
            synchronized (this) {
                assertGeneration(g);
                fresh = session.getString("access");
            }
        }
        r = http(origin, path, method, body, fresh, etag, librarySchema);
        synchronized (this) {
            assertGeneration(g);
            if (r.code == 401) {
                expire();
                throw new IOException("登录已失效");
            }
        }
        return r;
    }

    private static String required(JSONObject j, String key) throws Exception {
        String v = j.getString(key);
        if (v.trim().isEmpty()) throw new IOException("账号响应无效");
        return v;
    }

    String deviceId() throws Exception {
        return currentIdentity().device;
    }

    void verifyIdentity() throws Exception {
        verifyIdentity(null);
    }

    void verifyIdentity(MainActivity a) throws Exception {
        verifyIdentity(a, generation());
    }

    private void verifyIdentity(MainActivity a, long gen) throws Exception {
        R reply = api(gen, "me", "GET", null, null);
        if (reply.code == 403) {
            synchronized (this) {
                assertGeneration(gen);
                expire();
            }
            throw new IOException("登录已失效");
        }
        JSONObject j = reply.object();
        synchronized (this) {
            assertGeneration(gen);
            if (!"vip".equals(j.optString("role"))) {
                expire();
                throw new IOException(VIP_REQUIRED);
            }
            String id = required(j, "deviceId");
            if (!session.getString("id").equals(j.getString("id"))
                    || !"android_tv".equals(j.optString("kind"))
                    || (!deviceId().isEmpty() && !deviceId().equals(id))) {
                expire();
                throw new IOException("设备身份已改变");
            }
            verifiedVip = true;
            if (deviceId().isEmpty()) {
                session.put("deviceId", id);
                publishIdentity();
                persist();
            }
            Object value = j.opt("libraryRevision");
            if (a != null
                    && !a.privateMode
                    && !a.isFinishing()
                    && !a.isDestroyed()
                    && value instanceof Number) {
                long revision = ((Number) value).longValue();
                if (revision >= 0 && revision <= 9007199254740991L)
                    ViewingLibrary.onRevision(a, accountScope(), revision);
            }
        }
    }

    JSONArray devices() throws Exception {
        return devices(null);
    }

    JSONArray devices(MainActivity a, long gen) throws Exception {
        verifyIdentity(a, gen);
        return api(gen, "me/devices", "GET", null, null).array();
    }

    JSONArray devices(MainActivity a) throws Exception {
        return devices(a, generation());
    }

    void revoke(String id, long gen) throws Exception {
        assertGeneration(gen);
        if (!id.matches("[A-Za-z0-9_-]{1,128}")) throw new IOException("无效设备");
        String mine = deviceId();
        if (mine.isEmpty()) throw new IOException("请先核验本机身份");
        api(gen, "me/devices/" + id, "DELETE", null, null).ok();
        synchronized (this) {
            assertGeneration(gen);
            if (mine.equals(id)) clear();
        }
    }

    private AtomicFile cache() throws Exception {
        return cache(accountScope());
    }

    private AtomicFile cache(String owner) throws Exception {
        File dir = new File(app.getNoBackupFilesDir(), "cloudtv-tv");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException();
        return new AtomicFile(new File(dir, owner + ".json"));
    }

    private void install(CloudTvSnapshot next, Cms.Config config) throws Exception {
        String owner = accountScope();
        if (config != null) {
            for (Cms.Site site : config.sites)
                CloudTvManagedSites.remember(owner, site, generation());
        }
        if (catalog != null && (config == null || !Objects.equals(catalog.raw, config.raw)))
            drives.revokeAll();
        catalog = config;
        snapshot = next;
    }

    private static Cms.Config parseCatalog(CloudTvSnapshot value) throws Exception {
        if (value.empty()) return null;
        if (value.count > 0) return Cms.parseConfig(value.playableRaw, "");
        // Only the live picker needs this payload. Never offer a placeholder as a VOD site.
        Cms.Config playlists = new Cms.Config();
        playlists.raw = value.raw;
        playlists.spider = "";
        return playlists;
    }

    long catalogTime() {
        CloudTvSnapshot current = snapshot;
        return current == null ? 0 : current.savedAt;
    }

    String catalogSummary() {
        CloudTvSnapshot current = snapshot;
        return current == null ? "此账号暂无启用线路" : current.summary();
    }

    private final Object publishLock = new Object();

    synchronized Cms.Config cachedConfig() throws Exception {
        if (session == null || prefs.getBoolean("denied." + accountScope(), false)) return null;
        if (snapshot == null) {
            try {
                CloudTvSnapshot saved =
                        new CloudTvSnapshot(
                                new JSONObject(
                                        new String(cache().readFully(), StandardCharsets.UTF_8)));
                install(saved, parseCatalog(saved));
            } catch (Exception missingOrInvalid) {
                return null;
            }
        }
        return catalog;
    }

    String cacheLabel() {
        CloudTvSnapshot current = snapshot;
        return current == null
                ? ""
                : (current.empty() ? "此账号暂无已启用线路 · " : "") + current.cacheLabel();
    }

    int sync() throws Exception {
        return sync(generation());
    }

    private int sync(long g) throws Exception {
        synchronized (publishLock) {
            assertGeneration(g);
            String scope = accountScope();
            CloudTvSnapshot previous;
            synchronized (this) {
                cachedConfig();
                previous = snapshot;
                if (prefs.getLong("retry." + scope, 0) > System.currentTimeMillis())
                    throw new IOException("网站限制请求频率，请稍后重试");
            }
            R r =
                    api(
                            g,
                            "me/subscription/config",
                            "GET",
                            null,
                            previous == null ? null : previous.etag);
            if (r.code == 304
                    && (previous == null || !previous.etag.equals(r.etag) || r.revision <= 0))
                r = api(g, "me/subscription/config", "GET", null, null);
            synchronized (this) {
                assertGeneration(g);
                if (r.code == 429) {
                    prefs.edit().putLong("retry." + scope, r.revision).apply();
                    throw new IOException("网站限制请求频率，请稍后重试");
                }
                if (r.code == 403) {
                    drives.revokeAll();
                    snapshot = null;
                    catalog = null;
                    if (!WorkerPreferences.persist(
                            prefs.edit().putBoolean("denied." + scope, true))) cache().delete();
                    throw new CloudTvSnapshot.AccessDenied();
                }
                CloudTvSnapshot next =
                        CloudTvSnapshot.receive(previous, r.code, r.raw, r.etag, r.revision);
                if (next == previous) return next.count;
                Cms.Config parsed = parseCatalog(next);
                AtomicFile file = cache();
                FileOutputStream out = null;
                try {
                    out = file.startWrite();
                    out.write(next.encode());
                    file.finishWrite(out);
                } catch (Exception failure) {
                    if (out != null) file.failWrite(out);
                    throw failure;
                }
                if (!WorkerPreferences.persist(prefs.edit().remove("denied." + scope)))
                    throw new IOException("无法恢复订阅访问");
                install(next, parsed);
                return next.count;
            }
        }
    }

    static final class Library {
        final List<Cms.Site> sites;
        final String suffix;
        final boolean noLiveFeeds;

        Library(Cms.Config config, CloudTvSnapshot snapshot, String suffix) {
            this.noLiveFeeds = snapshot != null && snapshot.liveCount == 0;
            this.sites = config == null ? new ArrayList<>() : new ArrayList<>(config.sites);
            this.suffix = suffix;
        }
    }

    Library available() throws Exception {
        long g = generation();
        try {
            sync(g);
            synchronized (this) {
                assertGeneration(g);
                return new Library(catalog, snapshot, "");
            }
        } catch (CloudTvSnapshot.AccessDenied denied) {
            throw denied;
        } catch (Exception offline) {
            synchronized (this) {
                assertGeneration(g);
                if (snapshot == null) throw offline;
                return new Library(catalog, snapshot, " · " + snapshot.cacheLabel());
            }
        }
    }

    Cms.Site site(String line, long required) throws Exception {
        return site(line, required, generation());
    }

    Cms.Site site(String line, long required, long gen) throws Exception {
        sync(gen);
        synchronized (this) {
            assertGeneration(gen);
            if (catalog != null && snapshot.revision >= required)
                for (Cms.Site s : catalog.sites)
                    if (CloudTvManagedSites.wireKey(s).equals("ct_" + line)) return s;
            throw new IOException("线路已变化或不可用");
        }
    }

    private void expire() {
        clear();
        CloudTvTvReceiver.sessionExpired(this, epoch);
    }

    private void clear() {
        Identity old = identity;
        ++epoch;
        identity = null;
        notifyUpdateIdentity();
        verifiedVip = false;
        setDrives(TvWebsiteDrives.EMPTY, "");
        media = TvWebsiteMetadata.EMPTY;
        cancelRequests();
        WorkerPreferences.persist(prefs.edit().remove("session").putBoolean("signedOut", true));
        try {
            if (old != null) {
                app.getSharedPreferences("cloudtv_tv_settings", 0)
                        .edit()
                        .remove(old.scope)
                        .remove(old.scope + ".remote")
                        .apply();
                cache(old.scope).delete();
            }
        } catch (Exception ignored) {
        }
        session = null;
        snapshot = null;
        catalog = null;
        persist();
    }

    void logout() {
        JSONObject former;
        synchronized (this) {
            former = session;
            clear();
        }
        if (former != null)
            try {
                http(
                        former.getString("url"),
                        "auth/logout",
                        "POST",
                        new JSONObject(),
                        former.getString("access"),
                        null);
            } catch (Exception offline) {
                /* already signed out locally */
            }
    }
}
