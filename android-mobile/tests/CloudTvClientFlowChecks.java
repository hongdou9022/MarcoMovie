package com.cloud.movie;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.security.KeyStore;
import javax.net.ssl.*;
import com.sun.net.httpserver.*;
import org.json.*;

/** Real production session and snapshot I/O over localhost HTTPS. No Android UI, Worker or device Keystore claim. */
public class CloudTvClientFlowChecks {
    static int passed, rotations, retries, configRequests, meRequests;
    static volatile String who = "", kind = "", token = "", mode = "";
    static final CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1);
    static final String good =
            "{\"sites\":[{\"key\":\"ct_A\",\"name\":\"A\",\"type\":1,\"api\":\"https://media.example.invalid/cms\"}]}";

    static void check(boolean yes, String what) {
        if (!yes) throw new AssertionError(what);
        passed++;
    }

    static void handler(HttpExchange e) throws IOException {
        int code = 200;
        String result = "{}";
        try {
            String p = e.getRequestURI().getPath().replace("/api/v2/", "");
            String input = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JSONObject body = input.isEmpty() ? new JSONObject() : new JSONObject(input);
            if (p.equals("auth/login")) {
                if (!"qa-example".equals(body.optString("password"))) code = 401;
                else if (mode.equals("vip-required") || mode.equals("device-denied")) {
                    code = 403;
                    result =
                            new JSONObject()
                                    .put(
                                            "error",
                                            mode.equals("vip-required")
                                                    ? "vip_required"
                                                    : "device_revoked")
                                    .put("detail", "untrusted server message")
                                    .toString();
                } else {
                    who = body.getString("username");
                    kind = body.getString("clientKind");
                    token = UUID.randomUUID().toString();
                    JSONObject user = new JSONObject().put("id", who).put("username", who);
                    if (!mode.equals("missing-role"))
                        user.put("role", mode.equals("admin-login") ? "admin" : "vip");
                    result =
                            new JSONObject()
                                    .put("accessToken", token)
                                    .put("refreshToken", UUID.randomUUID().toString())
                                    .put("deviceId", "dev-a")
                                    .put("user", user)
                                    .toString();
                }
            } else if (p.equals("auth/refresh")) {
                rotations++;
                if (mode.equals("revoked")) code = 401;
                else if (mode.equals("refresh-fault")) code = 503;
                else {
                    token = UUID.randomUUID().toString();
                    result =
                            new JSONObject()
                                    .put("accessToken", token)
                                    .put("refreshToken", UUID.randomUUID().toString())
                                    .toString();
                }
            } else if (!("Bearer " + token).equals(e.getRequestHeaders().getFirst("Authorization")))
                code = 401;
            else if (p.equals("me")) {
                meRequests++;
                if (mode.equals("me-offline")) code = 503;
                result =
                        new JSONObject()
                                .put("role", mode.equals("admin-me") ? "admin" : "vip")
                                .put("id", who)
                                .put("kind", kind)
                                .put("deviceId", "dev-a")
                                .put("libraryRevision", 17)
                                .toString();
            } else if (p.equals("me/updates")) {
                if (!"GET".equals(e.getRequestMethod())
                        || !input.isEmpty()
                        || !"build=139&abi=armeabi-v7a&os=23&channel=preview"
                                .equals(e.getRequestURI().getRawQuery())) code = 400;
                else if ("oversized-update".equals(mode)) result = "x".repeat(70 * 1024);
                else result = "{\"state\":\"disabled\"}";
            } else if (p.equals("me/devices")) result = "[{\"id\":\"dev-a\"},{\"id\":\"dev-b\"}]";
            else if (p.equals("me/drive-settings/device")) {
                if (!"GET".equals(e.getRequestMethod()) || !input.isEmpty()) code = 400;
                else if (mode.equals("deny-drives")) code = 403;
                else if (mode.equals("503")) code = 503;
                else if (mode.equals("same-drives")
                        && "\"d8\"".equals(e.getRequestHeaders().getFirst("If-None-Match")))
                    code = 304;
                else {
                    JSONObject values = new JSONObject();
                    if (!mode.equals("clear-drives"))
                        values.put("quark", "__pus=only-for-this-login");
                    if (mode.equals("bad-drives")) values.put("bili", "not-a-drive");
                    result =
                            new JSONObject()
                                    .put("schemaVersion", 1)
                                    .put("revision", 8)
                                    .put("drives", values)
                                    .toString();
                }
                e.getResponseHeaders().set("ETag", "\"d8\"");
            } else if (p.equals("me/media-settings/device")) {
                String key = "fixture-key-for-profile-123";
                if (mode.equals("503")) code = 503;
                else if (mode.equals("forbid-profile")) code = 403;
                else if (mode.equals("not-modified")
                        && "\"v7\"".equals(e.getRequestHeaders().getFirst("If-None-Match")))
                    code = 304;
                else {
                    JSONObject tmdb =
                            new JSONObject()
                                    .put("mode", "enabled")
                                    .put("language", "zh-TW")
                                    .put("apiKey", key)
                                    .put(
                                            "apiProxy",
                                            mode.equals("bad-profile")
                                                    ? "http://bad.invalid"
                                                    : "https://media.example.invalid/3")
                                    .put("imageProxy", "https://images.example.invalid/t/p");
                    if (mode.equals("disabled")) tmdb = new JSONObject().put("mode", "disabled");
                    JSONObject media =
                            new JSONObject()
                                    .put("schemaVersion", 1)
                                    .put("revision", 7)
                                    .put("tmdb", tmdb);
                    media.put(
                                    "mdblist",
                                    new JSONObject()
                                            .put("mode", "enabled")
                                            .put("apiKey", "mdblist-example"))
                            .put(
                                    "ratings",
                                    new JSONObject()
                                            .put("managed", true)
                                            .put("douban", true)
                                            .put("tmdb", true)
                                            .put("mdblist", true)
                                            .put("rotten", false));
                    result = media.toString();
                }
                e.getResponseHeaders().set("ETag", "\"v7\"");
            } else if (p.equals("me/subscription/config")) {
                if (mode.equals("delayed")) {
                    entered.countDown();
                    resume.await(5, TimeUnit.SECONDS);
                }
                configRequests++;
                String tag = e.getRequestHeaders().getFirst("If-None-Match");
                String etag = "\"v1\"";
                long rev = 1;
                if (mode.equals("pending")) {
                    code = 503;
                    result = "{\"error\":\"pending\"}";
                } else if (mode.equals("rate")) {
                    code = 429;
                    e.getResponseHeaders().set("Retry-After", "1");
                } else if (mode.equals("403")) code = 403;
                else if (mode.equals("503")) code = 503;
                else if (mode.equals("bad")) {
                    result = "[bad";
                    etag = "\"bad\"";
                    rev++;
                } else if (mode.equals("live")) {
                    result =
                            "{\"sites\":[],\"lives\":[{\"key\":\"ct_cast\",\"name\":\"Live\",\"url\":\"https://media.example.invalid/tv.m3u\"}]}";
                    etag = "\"live\"";
                    rev = 2;
                } else if (mode.equals("empty")) {
                    result = "{\"sites\":[]}";
                    etag = "\"empty\"";
                    rev = 3;
                } else if (mode.equals("unmatched") && tag != null) {
                    code = 304;
                    etag = "\"other\"";
                } else if (mode.equals("304") && tag != null) code = 304;
                else {
                    result = good;
                    if (mode.equals("unmatched") && tag == null) retries++;
                }
                e.getResponseHeaders().set("ETag", etag);
                e.getResponseHeaders().set("X-CloudTV-Revision", "" + rev);
            }
        } catch (Exception fail) {
            code = 500;
        }
        byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
        e.sendResponseHeaders(code, code == 304 ? -1 : bytes.length);
        if (code != 304) e.getResponseBody().write(bytes);
        e.close();
    }

    static void reset() throws Exception {
        java.lang.reflect.Field f = CloudTvSession.class.getDeclaredField("singleton");
        f.setAccessible(true);
        f.set(null, null);
    }

    static CloudTvSession get(Context c) {
        return CloudTvSession.get(c);
    }

    static int disk(Context c) throws Exception {
        CloudTvManagedCatalog.Snapshot v = new CloudTvManagedCatalog(c).current();
        return v == null ? 0 : v.count;
    }

    static int available(Context c) throws Exception {
        return new CloudTvManagedCatalog(c).available().count;
    }

    static void checkSelectionDuringSave(
            MainActivity c,
            CloudTvSession session,
            android.content.SharedPreferences raw,
            android.content.SharedPreferences scoped,
            String key)
            throws Exception {
        Cms.Site site = new Cms.Site();
        site.key = key;
        c.config = new Cms.Config();
        c.config.sites.add(site);
        long generation = session.generation();
        String owner = session.owner();
        CountDownLatch busy = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer =
                    pool.submit(
                            () -> {
                                synchronized (session) {
                                    synchronized (MobileScopedLibrary.writeLock(raw)) {
                                        busy.countDown();
                                        release.await(8, TimeUnit.SECONDS);
                                    }
                                }
                                return null;
                            });
            check(busy.await(3, TimeUnit.SECONDS), "writer holds session and library locks");
            Future<Boolean> tap =
                    pool.submit(
                            () -> {
                                android.os.Looper.mainThread = Thread.currentThread();
                                try {
                                    scoped.edit().putString(Prefs.SELECTED_SITE, key).apply();
                                    return key.equals(scoped.getString(Prefs.SELECTED_SITE, ""))
                                            && owner.equals(session.ownerAt(generation))
                                            && session.ownerAt(generation - 1).isEmpty();
                                } finally {
                                    android.os.Looper.mainThread = null;
                                }
                            });
            check(
                    tap.get(3, TimeUnit.SECONDS) && !writer.isDone(),
                    "select and read the current scope without waiting for disk-backed monitors");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    static MobileAccountSettings checkAccountWrites(MainActivity c, CloudTvSession session)
            throws Exception {
        MobileAccountSettings settings = new MobileAccountSettings(c, session.generation());
        c.fields.put("resume", true);
        check(
                settings.pending() == 0 && c.journalWrites > 0,
                "initial capture saves baseline and projection");
        int before = c.journalWrites;
        settings.changed();
        settings.conflicts();
        settings.pending();
        check(
                c.journalWrites == before,
                "unchanged account settings views do not rewrite the journal");
        c.fields.put("resume", false);
        c.failJournal = true;
        try {
            settings.changed();
            throw new AssertionError("failed journal accepted");
        } catch (IOException expected) {
            check(c.journalWrites == before + 1, "failed commit reported");
        } finally {
            c.failJournal = false;
        }
        check(
                settings.pending() == 1 && c.journalWrites == before + 2,
                "unchanged projection retries failed disk write");
        check(
                settings.pending() == 1 && c.journalWrites == before + 2,
                "a confirmed retry is not repeated");
        return settings;
    }

    public static void main(String[] args) throws Exception {
        char[] pass = "testfixture123".toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(Path.of(args[0]))) {
            ks.load(in, pass);
        }
        KeyManagerFactory km =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(ks, pass);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(km.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(
                Executors.newCachedThreadPool(
                        r -> {
                            Thread t = new Thread(r);
                            t.setDaemon(true);
                            return t;
                        }));
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", CloudTvClientFlowChecks::handler);
        server.start();
        try {
            MainActivity c = new MainActivity(new File(args[1]));
            c.dp = Integer.parseInt(args[2]);
            String u = "https://localhost:" + server.getAddress().getPort();
            CloudTvSession s = get(c);
            for (String response :
                    Arrays.asList("vip-required", "device-denied", "admin-login", "missing-role")) {
                mode = response;
                try {
                    s.login(u, "ordinary-name", "qa-example");
                    throw new AssertionError("login should be denied");
                } catch (IOException denied) {
                    String expected =
                            mode.equals("device-denied")
                                    ? "此设备已被撤销或类型不匹配"
                                    : CloudTvSession.VIP_REQUIRED;
                    check(
                            expected.equals(denied.getMessage())
                                    && s.username().isEmpty()
                                    && !s.persisted(),
                            "login denial by server role, not username, with safe device/VIP hints: "
                                    + mode);
                }
            }
            mode = "";
            try {
                s.login(u, "A", "wrong");
                throw new AssertionError("wrong password");
            } catch (IOException ex) {
                check(s.username().isEmpty(), "wrong credentials do not authenticate");
            }
            s.login(u, "A", "qa-example");
            check((c.dp >= 600 ? "android_pad" : "android_phone").equals(kind), "immutable kind");
            String updates = "/api/v2/me/updates?build=139&abi=armeabi-v7a&os=23&channel=preview";
            check(
                    "disabled"
                            .equals(
                                    s.call(s.generation(), "GET", updates, null, null, null)
                                            .json()
                                            .getString("state")),
                    "device update check through authenticated HTTPS");
            for (String path :
                    new String[] {
                        updates + "&extra=1",
                        updates.replace("updates", "devices"),
                        updates.replace("preview", "bogus"),
                        updates.replace("armeabi-v7a", "x64")
                    }) {
                try {
                    s.call(s.generation(), "GET", path, null, null, null);
                    throw new AssertionError("unapproved update query");
                } catch (IOException denied) {
                    check("无效 API".equals(denied.getMessage()), "restricted update query");
                }
            }
            mode = "oversized-update";
            try {
                s.call(s.generation(), "GET", updates, null, null, null);
                throw new AssertionError("oversized update response");
            } catch (IOException denied) {
                check(denied.getMessage().contains("超出限制"), "bounded update response");
            } finally {
                mode = "";
            }
            int beforeMe = meRequests;
            s.verifyIdentity(c);
            check(
                    meRequests == beforeMe + 1
                            && ViewingLibrary.calls == 1
                            && ViewingLibrary.revision == 17
                            && ViewingLibrary.owner.equals(s.owner()),
                    "existing me response forwards scoped library revision once");
            c.privateMode = true;
            s.verifyIdentity(c);
            c.privateMode = false;
            check(ViewingLibrary.calls == 1, "private mode suppresses library revision");
            check(s.devices().length() == 2, "device list through real HTTP");
            check(
                    s.syncDrives(s.generation())
                            && s.drives().has("quark")
                            && !s.drives().has("bili"),
                    "authenticated bodyless drive GET");
            MobileWebsiteDrives profile = s.drives();
            String scoped = "a".repeat(64);
            String grant = profile.grant(scoped, "quark");
            check(!grant.isEmpty(), "memory-only site grant");
            mode = "same-drives";
            check(!s.syncDrives(s.generation()) && s.drives() == profile, "independent drive ETag");
            for (String failure : Arrays.asList("bad-drives", "503")) {
                mode = failure;
                try {
                    s.syncDrives(s.generation());
                    throw new AssertionError("bad drive response");
                } catch (IOException ok) {
                    check(
                            s.drives() == profile
                                    && !ok.getMessage().contains("only-for-this-login"),
                            "bad response is atomic and redacted");
                }
            }
            mode = "clear-drives";
            check(
                    s.syncDrives(s.generation())
                            && !s.drives().has("quark")
                            && !profile.active()
                            && profile.granted(scoped, "quark") == null
                            && profile.value("quark") == null,
                    "removal revokes grants and old objects");
            mode = "";
            check(s.syncDrives(s.generation()), "configured again");
            mode = "deny-drives";
            check(
                    s.syncDrives(s.generation()) && s.drives().count() == 0,
                    "denied profile cleared");
            mode = "";
            check(s.syncDrives(s.generation()), "new drive profile");
            check(
                    s.syncMetadata(s.generation())
                            && s.metadata().revision == 7
                            && s.metadata().tmdbKey.startsWith("fixture-"),
                    "authenticated shared website metadata");
            MobileWebsiteMetadata sharedMedia = s.metadata();
            check(
                    s.metadata().language.equals("zh-TW")
                            && s.metadata().apiProxy.equals("https://media.example.invalid/3"),
                    "proxy and language");
            check(
                    s.metadata().ratings
                            && !s.metadata().rotten
                            && s.metadata().listKey.equals("mdblist-example"),
                    "MDBList and independent display flags");
            mode = "not-modified";
            check(!s.syncMetadata(s.generation()), "conditional shared metadata");
            reset();
            s = get(c);
            check(s.drives().count() == 0, "no persisted drive grants or credentials");
            check(
                    s.metadata().tmdbKey.startsWith("fixture-"),
                    "metadata restored with own sealed session");
            check(
                    s.verifiedMetadata() == MobileWebsiteMetadata.EMPTY,
                    "sealed metadata cannot authorize a provider before identity verification");
            check(
                    !s.syncMetadata(s.generation()) && s.verifiedMetadata() == s.metadata(),
                    "verified cold 304 enables the original profile without a new payload");
            mode = "bad-profile";
            try {
                s.syncMetadata(s.generation());
                throw new AssertionError("invalid HTTP proxy");
            } catch (IOException ok) {
                check(s.metadata().revision == 7, "invalid profile rejected atomically");
            }
            mode = "503";
            try {
                s.syncMetadata(s.generation());
                throw new AssertionError("no metadata");
            } catch (IOException ok) {
                check(s.metadata().tmdbKey.startsWith("fixture-"), "offline profile kept");
            }
            mode = "disabled";
            check(
                    s.syncMetadata(s.generation()) && s.metadata().tmdbKey.isEmpty(),
                    "disable clears remote key");
            mode = "forbid-profile";
            check(
                    s.syncMetadata(s.generation()) && s.metadata().revision < 0,
                    "denied resource drops profile");
            check(
                    s.verifiedMetadata() == MobileWebsiteMetadata.EMPTY,
                    "denied media profile no longer authorizes providers");
            mode = "";
            check(s.syncMetadata(s.generation()), "profile refreshed");
            mode = "pending";
            try {
                available(c);
                throw new AssertionError("pending mistaken for empty");
            } catch (CloudTvSnapshot.Unavailable e) {
                check(e.getMessage().contains("等待发布"), "no-cache pending distinguished");
            }
            mode = "";
            check(available(c) == 1, "nonempty publication");
            check(disk(c) == 1, "saved snapshot");
            mode = "rate";
            check(available(c) == 1, "429 retains cached catalog");
            int limited = configRequests;
            check(
                    available(c) == 1 && configRequests == limited,
                    "retry-after suppresses early request");
            Thread.sleep(1100);
            mode = "304";
            check(available(c) == 1, "conditional 304");
            mode = "unmatched";
            check(available(c) == 1 && retries == 1, "bad 304 retried unconditionally");
            mode = "bad";
            check(available(c) == 1, "invalid JSON cannot replace valid snapshot");
            mode = "503";
            check(available(c) == 1, "server failure keeps usable snapshot");
            reset();
            s = get(c);
            check(
                    !s.username().isEmpty() && disk(c) == 1,
                    "cold session/cache object reconstruction");
            mode = "503";
            check(available(c) == 1, "offline cold fallback");
            mode = "live";
            check(available(c) == 0, "live only excludes placeholder from VOD");
            Cms.Config liveOnly = new CloudTvManagedCatalog(c).current().config;
            check(
                    liveOnly != null && liveOnly.sites.isEmpty() && liveOnly.raw.contains("tv.m3u"),
                    "live-only playlist reaches native catalog");
            reset();
            s = get(c);
            mode = "503";
            check(
                    available(c) == 0
                            && new CloudTvManagedCatalog(c).current().config.raw.contains("tv.m3u"),
                    "cold offline live cache");
            mode = "empty";
            check(
                    available(c) == 0 && new CloudTvManagedCatalog(c).current().config == null,
                    "removing last playlist clears catalog");
            mode = "";
            check(available(c) == 1, "normal VOD after live only");
            mode = "empty";
            android.util.AtomicFile.reject = true;
            try {
                check(available(c) == 1, "write fault retains prior publication");
            } finally {
                android.util.AtomicFile.reject = false;
            }
            check(available(c) == 0, "published empty is valid");
            mode = "";
            check(available(c) == 1, "new publication after empty");
            mode = "403";
            try {
                available(c);
                throw new AssertionError("403 exposed fallback");
            } catch (CloudTvSnapshot.AccessDenied ok) {
                check(disk(c) == 0, "403 locks resource");
            }
            reset();
            s = get(c);
            check(disk(c) == 0, "recreated process cannot revive locked cache");
            mode = "503";
            try {
                available(c);
                throw new AssertionError("locked old cache");
            } catch (IOException ok) {
                check(true, "locked while offline");
            }
            mode = "";
            check(available(c) == 1, "reauthorized config");
            token = "changed-on-server";
            final CloudTvSession concurrent = s;
            java.util.concurrent.ExecutorService io = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> first =
                        io.submit(
                                () -> {
                                    concurrent.verifyIdentity();
                                    return true;
                                });
                Future<Boolean> second =
                        io.submit(
                                () -> {
                                    concurrent.verifyIdentity();
                                    return true;
                                });
                check(
                        first.get(10, TimeUnit.SECONDS)
                                && second.get(10, TimeUnit.SECONDS)
                                && rotations == 1,
                        "concurrent 401 rotates once");
            } finally {
                io.shutdownNow();
            }
            long old = s.generation();
            String oldOwner = s.owner();
            android.content.SharedPreferences raw = c.getSharedPreferences("library", 0);
            android.content.SharedPreferences aView = MobileScopedLibrary.wrap(c, raw);
            String ka = "ct@" + oldOwner + "@ct_A";
            String list =
                    new JSONArray()
                            .put(new JSONObject().put("site", ka))
                            .put(new JSONObject().put("site", "local_drive"))
                            .toString();
            checkSelectionDuringSave(c, s, raw, aView, ka);
            MobileAccountSettings aSettings = checkAccountWrites(c, s);
            aView.edit().putString(Prefs.FAVORITES, list).commit();
            check(
                    new JSONArray(aView.getString(Prefs.FAVORITES, "[]")).length() == 2,
                    "own favorite and local row visible");
            check(s.syncDrives(s.generation()), "drives before account switch");
            MobileWebsiteDrives oldDrives = s.drives();
            check(oldOwner == s.owner(), "playback reuses the login scope");
            JSONArray many = new JSONArray();
            for (int n = 0; n < 200; n++)
                many.put(
                        new JSONObject()
                                .put("site", ka)
                                .put("episode", "第" + n + "集")
                                .put("id", "id" + n));
            many.put(new JSONObject().put("site", "ct@hidden@ct_B"));
            raw.edit().putString(Prefs.WATCH_HISTORY, many.toString()).apply();
            String visible = aView.getString(Prefs.WATCH_HISTORY, "[]");
            check(
                    new JSONArray(visible).length() == 200 && !visible.contains("hidden"),
                    "filter a mixed history");
            for (int n = 0; n < 200; n++)
                check(
                        aView.getString(Prefs.WATCH_HISTORY, "[]") == visible,
                        "unchanged playback history reuses projection");
            c.privateMode = true;
            check(
                    aView.getString(Prefs.WATCH_HISTORY, "[]").equals("[]"),
                    "private mode bypasses previous projection");
            c.privateMode = false;
            aView.edit().putString(Prefs.WATCH_HISTORY, list).apply();
            check(
                    ViewingLibrary.previous == 201 && ViewingLibrary.merged == 3,
                    "pass original and merged arrays to recorder");
            check(
                    aView.getString(Prefs.WATCH_HISTORY, "[]").equals(list)
                            && raw.getString(Prefs.WATCH_HISTORY, "[]").contains("hidden"),
                    "new projection preserves hidden row");
            raw.edit().putString(Prefs.WATCH_HISTORY, "[]").apply();
            check(
                    "[]".equals(aView.getString(Prefs.WATCH_HISTORY, "[]")),
                    "background replacement invalidates projection");
            mode = "delayed";
            Thread late =
                    new Thread(
                            () -> {
                                try {
                                    available(c);
                                    throw new AssertionError("stale catalog accepted");
                                } catch (Exception expected) {
                                }
                            });
            final java.util.concurrent.atomic.AtomicBoolean staleError =
                    new java.util.concurrent.atomic.AtomicBoolean();
            late.setUncaughtExceptionHandler((th, ex) -> staleError.set(true));
            late.start();
            check(entered.await(5, TimeUnit.SECONDS), "A request reached transport");
            s.logout();
            mode = "";
            resume.countDown();
            late.join(12000);
            check(
                    !late.isAlive() && !staleError.get(),
                    "late A request cannot publish or return a cached catalog");
            check(s.username().isEmpty(), "local logout");
            s.login(u, "B", "qa-example");
            check(
                    s.metadata().revision < 0 && s.metadata().tmdbKey.isEmpty(),
                    "no metadata on account switch");
            check(!oldOwner.equals(s.owner()) && disk(c) == 0, "no cache inherited");
            android.content.SharedPreferences bView = MobileScopedLibrary.wrap(c, raw);
            check(
                    !bView.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "other account history/favorites hidden");
            check(
                    !aView.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "stale activity cannot read old favorites");
            check(
                    s.syncMetadata(s.generation())
                            && s.metadata() != sharedMedia
                            && s.metadata().tmdbKey.equals(sharedMedia.tmdbKey)
                            && s.metadata().listKey.equals(sharedMedia.listKey)
                            && s.metadata().language.equals(sharedMedia.language)
                            && s.metadata().rotten == sharedMedia.rotten,
                    "second member fetches the same website metadata independently");
            bView.edit()
                    .putString(
                            Prefs.FAVORITES,
                            new JSONArray()
                                    .put(new JSONObject().put("site", "ct@" + s.owner() + "@ct_A"))
                                    .put(new JSONObject().put("site", "local_drive"))
                                    .toString())
                    .apply();
            check(
                    raw.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "foreign writes preserve original owner's data");
            check(
                    !oldDrives.active() && oldDrives.count() == 0 && s.drives().count() == 0,
                    "logout and account switch revoke old drive views");
            check(
                    s.ownerAt(old).isEmpty() && bView.getString(Prefs.SELECTED_SITE, "").isEmpty(),
                    "new account cannot reuse a stale series scope or selected source");
            MobileAccountSettings bSettings = new MobileAccountSettings(c, s.generation());
            check(
                    bSettings.pending() == 0 && c.fields.getBoolean("resume"),
                    "new owner captures restored local preferences");
            int bWrites = c.journalWrites;
            try {
                aSettings.changed();
                throw new AssertionError("late journal edit accepted");
            } catch (IOException stale) {
                check(true, "old preference change task rejected");
            }
            try {
                aSettings.syncEdits();
                throw new AssertionError("late journal sync accepted");
            } catch (IOException stale) {
                check(true, "old preference sync task rejected");
            }
            aSettings.detach();
            check(
                    bSettings.pending() == 0 && c.journalWrites == bWrites,
                    "late cleanup cannot remove the new owner's overlay");
            try {
                s.assertGeneration(old);
                throw new AssertionError("stale epoch");
            } catch (IOException ok) {
                check(true, "old scope invalidated");
            }
            s.logout();
            s.login(u, "A", "qa-example");
            try {
                s.assertGeneration(old);
                throw new AssertionError("A-B-A");
            } catch (IOException ok) {
                check(true, "A-B-A stale rejected");
            }
            check(disk(c) == 0, "logged-out publication not resurrected");
            check(
                    MobileScopedLibrary.wrap(c, raw).getString(Prefs.FAVORITES, "[]").contains(ka),
                    "returning owner retains own favorites");
            check(available(c) == 1, "new valid snapshot");
            mode = "refresh-fault";
            token = "expired";
            check(
                    available(c) == 1 && !s.username().isEmpty(),
                    "transient refresh preserves login and catalog");
            mode = "revoked";
            try {
                available(c);
                throw new AssertionError("revocation");
            } catch (IOException ok) {
                check(s.username().isEmpty(), "revoked refresh signs out");
            }
            mode = "";
            s.login(u, "A", "qa-example");
            s.revoke("dev-a", s.generation());
            check(s.username().isEmpty(), "confirmed own device revoke signs out");
            // A legacy installation stores no role. Recheck /me at the next online request.
            mode = "";
            s.login(u, "legacy", "qa-example");
            check(
                    available(c) == 1 && s.syncMetadata(s.generation()),
                    "legacy profile and publication seeded");
            reset();
            s = get(c);
            int beforeRoleCheck = meRequests, beforeCatalog = configRequests;
            mode = "me-offline";
            check(
                    available(c) == 1
                            && s.persisted()
                            && s.metadata().revision == 7
                            && meRequests == beforeRoleCheck + 1,
                    "offline cold start keeps the signed-in owner's publication and preferences");
            mode = "admin-me";
            int events = CloudTvMobilePanel.calls;
            try {
                available(c);
                throw new AssertionError("old administrator retained");
            } catch (IOException denied) {
                check(
                        meRequests == beforeRoleCheck + 2
                                && configRequests == beforeCatalog
                                && s.username().isEmpty()
                                && !s.persisted()
                                && s.metadata().revision < 0
                                && CloudTvMobilePanel.calls == events + 1
                                && CloudTvMobilePanel.signedOut == s.generation(),
                        "legacy administrator rejected by /me before catalog request or offline fallback");
            }
            reset();
            s = get(c);
            check(s.username().isEmpty(), "expired administrator stays signed out after restart");
            mode = "";
            s.login(u, "legacy", "qa-example");
            check(
                    disk(c) == 0 && s.syncDrives(s.generation()) && s.syncMetadata(s.generation()),
                    "a new authorized login cannot recover a rejected publication");
            MobileWebsiteDrives revokedDrive = s.drives();
            revokedDrive.grant(scoped, "quark");
            events = CloudTvMobilePanel.calls;
            mode = "revoked";
            token = "server-rejected";
            try {
                s.syncDrives(s.generation());
                throw new AssertionError("revoked drive session retained");
            } catch (IOException denied) {
                check(
                        !s.persisted()
                                && s.username().isEmpty()
                                && !revokedDrive.active()
                                && revokedDrive.count() == 0
                                && revokedDrive.granted(scoped, "quark") == null
                                && s.metadata().revision < 0
                                && CloudTvMobilePanel.calls == events + 1,
                        "any background endpoint can revoke the whole account");
            }
            long signedOut = CloudTvMobilePanel.signedOut;
            mode = "";
            s.login(u, "B", "qa-example");
            check(
                    s.generation() != signedOut
                            && s.drives().count() == 0
                            && s.metadata().revision < 0
                            && disk(c) == 0,
                    "a delayed sign-out cannot match another login's generation or supply its profile");
            check(
                    available(c) == 1 && s.syncMetadata(s.generation()),
                    "seed legacy session before server revocation");
            reset();
            s = get(c);
            events = CloudTvMobilePanel.calls;
            int priorRefresh = rotations;
            beforeCatalog = configRequests;
            mode = "revoked";
            token = "rejected-legacy-admin";
            try {
                available(c);
                throw new AssertionError("denied legacy session fell back to disk");
            } catch (IOException expected) {
                check(
                        rotations == priorRefresh + 1
                                && configRequests == beforeCatalog
                                && s.username().isEmpty()
                                && !s.persisted()
                                && s.metadata().revision < 0
                                && CloudTvMobilePanel.calls == events + 1,
                        "cold 401 and denied refresh remove the old session before fallback or protected requests");
            }
            reset();
            s = get(c);
            check(
                    !s.persisted() && s.username().isEmpty(),
                    "revoked cold login stays absent after restart");
            mode = "";
            s.login(u, "A", "qa-example");
            check(
                    disk(c) == 0
                            && s.drives().count() == 0
                            && s.metadata().revision < 0
                            && MobileScopedLibrary.wrap(c, raw)
                                    .getString(Prefs.FAVORITES, "[]")
                                    .contains(ka),
                    "next member keeps own library and sees no revoked account data");
            s.logout();
            System.out.println(
                    "PASS "
                            + passed
                            + " production HTTPS session/cache flow checks · "
                            + (c.dp >= 600 ? "android_pad" : "android_phone"));
        } finally {
            server.stop(0);
        }
    }
}
