package com.cloud.movie;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.json.JSONObject;

/** Independent CloudTV native session; no WebDAV fallback, browser cookies or redirects. Call off the UI thread. */
final class CloudTvSession {
    private final SharedPreferences prefs;
    private final Context app;
    private JSONObject active;
    static final String VIP_REQUIRED = "客户端仅支持大会员账号，管理员请登录网页端。";
    // Do not infer authorization from a saved username or a cached role. A restored
    // session must pass /me before any online data request, once per app process.
    private final Object identityLock = new Object();
    private volatile boolean verifiedVip;
    private static final String VAULT = "cloudtv_mobile_session";
    private static CloudTvSession singleton;
    volatile Runnable updateIdentityChanged;
    private final boolean previousSite;

    boolean hasSiteHistory() {
        return previousSite;
    }

    private void notifyUpdateIdentity() {
        Runnable listener = updateIdentityChanged;
        if (listener == null) return;
        try {
            listener.run();
        } catch (RuntimeException ignored) {
            // Optional update state must never interrupt credential invalidation or login.
        }
    }

    static synchronized CloudTvSession get(Context c) {
        if (singleton == null) singleton = new CloudTvSession(c.getApplicationContext());
        return singleton;
    }

    private volatile MobileWebsiteMetadata media = MobileWebsiteMetadata.EMPTY;

    MobileWebsiteMetadata metadata() {
        return media;
    }

    // A sealed profile can be shown in account settings before /me, but may not
    // authorize requests to a provider until this process has verified the owner.
    MobileWebsiteMetadata verifiedMetadata() {
        Identity owner = currentIdentity;
        MobileWebsiteMetadata snapshot = media;
        return owner != null && verifiedVip && owner == currentIdentity
                ? snapshot
                : MobileWebsiteMetadata.EMPTY;
    }

    private volatile MobileWebsiteDrives drives = MobileWebsiteDrives.empty();

    MobileWebsiteDrives drives() {
        return drives;
    }

    private CloudTvSession(Context c) {
        app = c;
        prefs = c.getSharedPreferences(VAULT, Context.MODE_PRIVATE);
        String sealed = prefs.getString("sealed", "");
        previousSite = !sealed.isEmpty() || prefs.getBoolean("signedOut", false);
        if (!prefs.getBoolean("signedOut", false) && !sealed.isEmpty())
            try {
                active = new JSONObject(SecureStorage.decrypt(sealed));
            } catch (Exception ignored) {
                prefs.edit().remove("sealed").apply();
            }
        if (active != null)
            try {
                media = MobileWebsiteMetadata.read(active.optJSONObject("websiteMedia"));
            } catch (Exception invalid) {
                active.remove("websiteMedia");
                active.remove("mediaTag");
            }
        if (active != null)
            try {
                publishIdentity();
                persistedState = true;
            } catch (Exception invalid) {
                active = null;
                media = MobileWebsiteMetadata.EMPTY;
            }
    }

    // Runs on the serial preferences worker, separate from the catalog and its public ETag.
    boolean syncMetadata(long gen) throws Exception {
        String tag;
        synchronized (this) {
            assertGeneration(gen);
            tag = media.revision < 0 ? "" : active.optString("mediaTag", "");
        }
        Reply reply =
                call(
                        gen,
                        "GET",
                        "/api/v2/me/media-settings/device",
                        null,
                        tag.isEmpty() ? null : "If-None-Match",
                        tag);
        if (reply.status == 304 && (tag.isEmpty() || !tag.equals(reply.etag)))
            reply = call(gen, "GET", "/api/v2/me/media-settings/device", null, null, null);
        synchronized (this) {
            assertGeneration(gen);
            if (reply.status == 304 && !tag.isEmpty() && tag.equals(reply.etag)) return false;
            if (reply.status == 403 || reply.status == 404) {
                if (media == MobileWebsiteMetadata.EMPTY) return false;
                media = MobileWebsiteMetadata.EMPTY;
                active.remove("websiteMedia");
                active.remove("mediaTag");
            } else {
                if (reply.status != 200) throw new IOException("网站影视元数据暂不可用");
                JSONObject json = reply.json();
                MobileWebsiteMetadata next = MobileWebsiteMetadata.read(json);
                active.put("websiteMedia", json).put("mediaTag", reply.etag);
                media = next;
            }
            keep();
            return true;
        }
    }

    // Unlike website metadata the credentials, ETag and grants live only for this process.
    boolean syncDrives(long gen) throws Exception {
        MobileWebsiteDrives before;
        synchronized (this) {
            assertGeneration(gen);
            before = drives;
        }
        String path = "/api/v2/me/drive-settings/device";
        Reply reply =
                call(
                        gen,
                        "GET",
                        path,
                        null,
                        before.etag.isEmpty() ? null : "If-None-Match",
                        before.etag);
        if (reply.status == 304 && (before.etag.isEmpty() || !before.etag.equals(reply.etag)))
            reply = call(gen, "GET", path, null, null, null);
        synchronized (this) {
            assertGeneration(gen);
            if (before != drives) return false;
            if (reply.status == 304 && !before.etag.isEmpty() && before.etag.equals(reply.etag))
                return false;
            MobileWebsiteDrives next;
            if (reply.status == 403 || reply.status == 404) {
                if (before.revision < 0) return false;
                next = MobileWebsiteDrives.empty();
            } else if (reply.status == 200) {
                next = MobileWebsiteDrives.read(reply.body, reply.etag);
                if (before.sameAs(next)) return false;
            } else throw new IOException("网站网盘设置暂不可用");
            before.clear();
            drives = next;
            return true;
        }
    }

    static String origin(String value) throws Exception {
        return MobileAccountOrigin.parse(value);
    }

    static String identity(String s) throws Exception {
        byte[] bytes =
                MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    private void keep() {
        if (active == null) {
            persistedState = false;
            WorkerPreferences.persist(prefs.edit().remove("sealed"));
            return;
        }
        String ciphertext;
        try {
            ciphertext = SecureStorage.encrypt(active.toString());
            if (ciphertext == null || ciphertext.isEmpty()) throw new IOException();
        } catch (Exception unavailable) {
            persistedState = false;
            WorkerPreferences.persist(prefs.edit().remove("sealed"));
            return;
        }
        persistedState =
                WorkerPreferences.persist(
                        prefs.edit().putString("sealed", ciphertext).remove("signedOut"));
    }

    // Readers must not wait for credential encryption or a synchronous disk write.
    private static final class Identity {
        final String owner, username, kind, service, device;

        Identity(JSONObject a) throws Exception {
            service = a.getString("origin");
            owner = identity(service + "\n" + a.getString("userId"));
            username = a.getString("username");
            kind = a.getString("kind");
            device = a.optString("deviceId", "");
        }
    }

    private volatile Identity currentIdentity;
    private volatile boolean persistedState;

    private void publishIdentity() throws Exception {
        currentIdentity = new Identity(active);
        notifyUpdateIdentity();
    }

    private Identity readIdentity() throws IOException {
        Identity i = currentIdentity;
        if (i == null) throw new IOException("请先登录 CloudTV");
        return i;
    }

    String owner() throws Exception {
        return readIdentity().owner;
    }

    // UI readers must not take the session monitor while the worker saves a token or catalogue.
    String ownerAt(long expected) {
        Identity identity = currentIdentity;
        return identity != null && expected == epoch ? identity.owner : "";
    }

    String username() {
        Identity i = currentIdentity;
        return i == null ? "" : i.username;
    }

    boolean persisted() {
        return persistedState;
    }

    String kind() throws Exception {
        return readIdentity().kind;
    }

    String service() throws Exception {
        return readIdentity().service;
    }

    private void ensure() throws IOException {
        if (active == null) throw new IOException("请先登录 CloudTV");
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

    void login(String raw, String name, String password) throws Exception {
        synchronized (loginLock) {
            long started;
            synchronized (this) {
                started = epoch;
                if (active != null) throw new IOException("请先退出当前账号");
            }
            String base = origin(raw),
                    install = prefs.getString("installation", ""),
                    kind = prefs.getString("kind", "");
            if (install.isEmpty()) {
                install = UUID.randomUUID().toString();
                kind =
                        app.getResources().getConfiguration().smallestScreenWidthDp >= 600
                                ? "android_pad"
                                : "android_phone";
                if (!WorkerPreferences.persist(
                        prefs.edit().putString("installation", install).putString("kind", kind)))
                    throw new IOException("无法登记安装实例");
            }
            Reply r =
                    request(
                            base,
                            "/api/v2/auth/login",
                            "POST",
                            new JSONObject()
                                    .put("username", name.trim())
                                    .put("password", password)
                                    .put("clientKind", kind)
                                    .put("installationId", install),
                            null,
                            null,
                            null);
            if (r.status == 401) throw new IOException("账号或密码错误，或账号不可用");
            if (r.status == 403)
                throw new IOException(
                        "vip_required".equals(r.body) ? VIP_REQUIRED : "此设备已被撤销或类型不匹配");
            r.ok();
            JSONObject b = r.json(), user = b.getJSONObject("user");
            if (!"vip".equals(user.optString("role"))) throw new IOException(VIP_REQUIRED);
            JSONObject next =
                    new JSONObject()
                            .put("origin", base)
                            .put("userId", required(user, "id"))
                            .put("username", required(user, "username"))
                            .put("kind", kind)
                            .put("deviceId", required(b, "deviceId"))
                            .put("access", required(b, "accessToken"))
                            .put("refresh", required(b, "refreshToken"));
            synchronized (this) {
                if (epoch != started || active != null) throw new IOException("登录已取消，请重试");
                drives.clear();
                drives = MobileWebsiteDrives.empty();
                active = next;
                verifiedVip = true;
                ++epoch;
                keep();
                publishIdentity();
            }
        }
    }

    private volatile long epoch;

    long generation() {
        return epoch;
    }

    private void expire() {
        invalidate();
        CloudTvMobilePanel.sessionExpired(this, epoch);
    }

    private void invalidate() {
        Identity former = currentIdentity;
        currentIdentity = null;
        persistedState = false;
        verifiedVip = false;
        ++epoch;
        notifyUpdateIdentity();
        media = MobileWebsiteMetadata.EMPTY;
        drives.clear();
        drives = MobileWebsiteDrives.empty();
        cancelRequests();
        try {
            if (active != null) {
                // Clear the durable credential before deleting subsidiary caches.
                WorkerPreferences.persist(
                        prefs.edit().remove("sealed").putBoolean("signedOut", true));
                if (former != null) {
                    String key = former.owner;
                    new CloudTvManagedCatalog(app).clear(key);
                    WorkerPreferences.persist(
                            app.getSharedPreferences("cloudtv_pref_baseline", 0)
                                    .edit()
                                    .remove(key)
                                    .remove(key + ".remote"));
                }
            }
        } catch (IllegalStateException guard) {
            throw guard;
        } catch (Exception ignored) {
        } finally {
            active = null;
            keep();
        }
    }

    void logout() {
        final JSONObject former;
        synchronized (this) {
            former = active;
            invalidate();
        }
        if (former != null)
            try {
                request(
                        former.getString("origin"),
                        "/api/v2/auth/logout",
                        "POST",
                        new JSONObject(),
                        former.getString("access"),
                        null,
                        null);
            } catch (Exception offline) {
                /* local logout already committed */
            }
    }

    private final Object rotation = new Object();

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

    Reply call(String method, String path, JSONObject body, String header, String value)
            throws Exception {
        return call(generation(), method, path, body, header, value);
    }

    Reply call(
            long expected, String method, String path, JSONObject body, String header, String value)
            throws Exception {
        if (!"/api/v2/me".equals(path)) verifyRestored(expected);
        final long gen;
        final String base, initial;
        synchronized (this) {
            assertGeneration(expected);
            gen = expected;
            base = active.getString("origin");
            initial = active.getString("access");
        }
        Reply r = request(base, path, method, body, initial, header, value);
        assertGeneration(gen);
        if (r.status != 401 || "/api/v2/auth/logout".equals(path)) return r;
        final String token;
        synchronized (rotation) {
            String oldRefresh;
            synchronized (this) {
                assertGeneration(gen);
                oldRefresh =
                        initial.equals(active.getString("access"))
                                ? active.getString("refresh")
                                : null;
            }
            if (oldRefresh != null) {
                Reply refresh =
                        request(
                                base,
                                "/api/v2/auth/refresh",
                                "POST",
                                new JSONObject().put("refreshToken", oldRefresh),
                                null,
                                null,
                                null);
                synchronized (this) {
                    assertGeneration(gen);
                    if (refresh.status == 401 || refresh.status == 403) {
                        expire();
                        throw new IOException("CloudTV 登录已失效");
                    }
                    refresh.ok();
                    JSONObject j = refresh.json();
                    String access = required(j, "accessToken"), fresh = required(j, "refreshToken");
                    active.put("access", access).put("refresh", fresh);
                    keep();
                }
            }
            synchronized (this) {
                assertGeneration(gen);
                token = active.getString("access");
            }
        }
        r = request(base, path, method, body, token, header, value);
        synchronized (this) {
            assertGeneration(gen);
            if (r.status == 401) {
                expire();
                throw new IOException("CloudTV 登录已失效");
            }
        }
        return r;
    }

    void assertGeneration(long gen) throws IOException {
        readIdentity();
        if (gen != epoch) throw new IOException("账号已切换");
    }

    private static String required(JSONObject obj, String key) throws Exception {
        String s = obj.getString(key);
        if (s.trim().isEmpty()) throw new IOException("账号响应无效");
        return s;
    }

    String deviceId() throws Exception {
        return readIdentity().device;
    }

    void verifyIdentity() throws Exception {
        verifyIdentity(null);
    }

    void verifyIdentity(MainActivity a) throws Exception {
        verifyIdentity(a, generation());
    }

    private void verifyIdentity(MainActivity a, long gen) throws Exception {
        Reply r = call(gen, "GET", "/api/v2/me", null, null, null);
        if (r.status == 403) {
            synchronized (this) {
                assertGeneration(gen);
                expire();
            }
            throw new IOException("CloudTV 登录已失效");
        }
        r.ok();
        JSONObject obj = r.json();
        if (!"vip".equals(obj.optString("role"))) {
            synchronized (this) {
                assertGeneration(gen);
                expire();
            }
            throw new IOException(VIP_REQUIRED);
        }
        synchronized (this) {
            assertGeneration(gen);
            String id = required(obj, "deviceId");
            if (!active.getString("userId").equals(obj.getString("id"))
                    || !kind().equals(obj.optString("kind"))
                    || (!deviceId().isEmpty() && !deviceId().equals(id))) {
                expire();
                throw new IOException("账号身份已改变");
            }
            verifiedVip = true;
            if (deviceId().isEmpty()) {
                active.put("deviceId", id);
                keep();
                publishIdentity();
            }
            Object value = obj.opt("libraryRevision");
            if (a != null
                    && !a.privateMode
                    && !a.isFinishing()
                    && !a.isDestroyed()
                    && value instanceof Number) {
                long revision = ((Number) value).longValue();
                if (revision >= 0 && revision <= 9007199254740991L)
                    ViewingLibrary.onRevision(a, owner(), revision);
            }
        }
    }

    org.json.JSONArray devices() throws Exception {
        return devices(null);
    }

    org.json.JSONArray devices(MainActivity a) throws Exception {
        long gen = generation();
        verifyIdentity(a, gen);
        Reply r = call(gen, "GET", "/api/v2/me/devices", null, null, null);
        r.ok();
        return new org.json.JSONArray(r.body);
    }

    void revoke(String id, long gen) throws Exception {
        assertGeneration(gen);
        if (!id.matches("[A-Za-z0-9_-]{1,128}")) throw new IOException("无效设备");
        String mine = deviceId();
        if (mine.isEmpty()) throw new IOException("设备身份未确认");
        Reply r = call(gen, "DELETE", "/api/v2/me/devices/" + id, null, null, null);
        r.ok();
        synchronized (this) {
            assertGeneration(gen);
            if (id.equals(mine)) invalidate();
        }
    }

    static final class Reply {
        final int status;
        final String body, etag;
        long revision;

        Reply(int s, String b, String e) {
            status = s;
            body = b;
            etag = e;
        }

        Reply at(long value) {
            revision = value;
            return this;
        }

        JSONObject json() throws Exception {
            return new JSONObject(body);
        }

        void ok() throws IOException {
            if (status < 200 || status >= 300)
                throw new IOException("CloudTV 请求失败（" + status + "）");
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

    private Reply request(
            String base,
            String path,
            String method,
            JSONObject body,
            String auth,
            String header,
            String value)
            throws Exception {
        boolean update =
                "GET".equals(method)
                        && body == null
                        && path.matches(
                                "/api/v2/me/updates[?]build=[1-9][0-9]{0,9}"
                                        + "&abi=(arm64-v8a|armeabi-v7a)&os=[1-9][0-9]{0,2}&channel=(stable|preview)");
        if (!path.startsWith("/api/v2/")
                || path.contains("..")
                || (!update
                        && path.indexOf('?') >= 0
                        && !path.matches(
                                "/api/v2/me/library/snapshot[?]limit=100(&page=[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+)?"))
                || path.indexOf('#') >= 0) throw new IOException("无效 API");
        HttpURLConnection h =
                (HttpURLConnection) new URL(base + path).openConnection(Proxy.NO_PROXY);
        requests.add(h);
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(8000);
            h.setReadTimeout(12000);
            h.setUseCaches(false);
            h.setRequestMethod(method);
            if (auth != null) h.setRequestProperty("Authorization", "Bearer " + auth);
            if (header != null
                    && ("If-Match".equals(header)
                            || "If-None-Match".equals(header)
                            || ("X-Library-Schema".equals(header)
                                    && path.startsWith("/api/v2/me/library/")
                                    && "2".equals(value)))
                    && value != null) h.setRequestProperty(header, value);
            if (body != null) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = h.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = h.getResponseCode();
            if (status == 429) return new Reply(status, "", null).at(retryAt(h));
            if (status >= 300 && status != 304)
                return new Reply(
                        status,
                        status == 503 || (status == 403 && "/api/v2/auth/login".equals(path))
                                ? publicError(h)
                                : status == 409 && path.startsWith("/api/v2/me/library/")
                                        ? libraryFailure(h)
                                        : "",
                        null);
            long rev = 0;
            try {
                rev = Long.parseLong(h.getHeaderField("X-CloudTV-Revision"));
            } catch (Exception ignored) {
            }
            if (status == 304) return new Reply(status, "", h.getHeaderField("ETag")).at(rev);
            try (InputStream in = h.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) != -1) {
                    if (out.size() + n > (update ? 68 * 1024 : 4 * 1024 * 1024))
                        throw new IOException("CloudTV 响应超出限制");
                    out.write(b, 0, n);
                }
                return new Reply(
                                status,
                                new String(out.toByteArray(), StandardCharsets.UTF_8),
                                h.getHeaderField("ETag"))
                        .at(rev);
            }
        } finally {
            requests.remove(h);
            h.disconnect();
        }
    }
}
