package com.cloud.movie.tv;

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
    static volatile CloudTvTvStation.LoginAttempt cancelOnResponse;
    static volatile int revokedReplies;
    static volatile int mediaRequests, wrongMediaHeader;
    static volatile String lastMediaTag;
    static int passed, rotations, retries, configRequests, meRequests, claims;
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
            String capability = e.getRequestHeaders().getFirst("X-CloudTV-Media");
            if (p.equals("me/media-settings/device")) {
                if (!"2".equals(capability)) wrongMediaHeader++;
                mediaRequests++;
                lastMediaTag = e.getRequestHeaders().getFirst("If-None-Match");
            } else if (capability != null) wrongMediaHeader++;
            String input = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JSONObject body = input.isEmpty() ? new JSONObject() : new JSONObject(input);
            if (p.equals("auth/login")) {
                if (!"qa-example".equals(body.optString("password"))) code = 401;
                else if (mode.equals("vip-required") || mode.equals("device-revoked")) {
                    code = 403;
                    result =
                            new JSONObject()
                                    .put(
                                            "error",
                                            mode.equals("vip-required")
                                                    ? "vip_required"
                                                    : "device_revoked")
                                    .put("detail", "never-show")
                                    .toString();
                } else {
                    who = body.getString("username");
                    kind = body.getString("clientKind");
                    token = UUID.randomUUID().toString();
                    JSONObject user = new JSONObject().put("id", who).put("username", who);
                    if (!mode.equals("missing-role"))
                        user.put("role", mode.equals("old-admin") ? "admin" : "vip");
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
            } else if (p.equals("auth/tv/start")) {
                if (body.getString("installationId").isEmpty() || body.length() != 1) code = 400;
                result =
                        new JSONObject()
                                .put("ticket", "a".repeat(64))
                                .put("secret", "b".repeat(64))
                                .toString();
            } else if (p.equals("auth/tv/exchange")) {
                if (!body.getString("secret").equals("b".repeat(64))
                        || !body.getString("ticket").equals("a".repeat(64))) code = 410;
                else if (mode.equals("qr-pending")) code = 202;
                else if (mode.equals("qr-forbidden")) {
                    code = 403;
                    result = new JSONObject().put("error", "vip_required").toString();
                } else {
                    who = "scanned";
                    kind = "android_tv";
                    token = UUID.randomUUID().toString();
                    result =
                            new JSONObject()
                                    .put("accessToken", token)
                                    .put("refreshToken", UUID.randomUUID().toString())
                                    .put("deviceId", "dev-a")
                                    .put(
                                            "user",
                                            new JSONObject()
                                                    .put("id", who)
                                                    .put("username", who)
                                                    .put(
                                                            "role",
                                                            mode.equals("qr-admin")
                                                                    ? "admin"
                                                                    : "vip"))
                                    .toString();
                }
            } else if (!("Bearer " + token).equals(e.getRequestHeaders().getFirst("Authorization")))
                code = 401;
            else if (p.equals("auth/logout")) revokedReplies++;
            else if (p.equals("me")) {
                meRequests++;
                if (mode.equals("identity-denied")) code = 403;
                else if (mode.equals("identity-outage")) code = 503;
                else
                    result =
                            new JSONObject()
                                    .put("id", who)
                                    .put("kind", kind)
                                    .put("role", mode.equals("old-admin") ? "admin" : "vip")
                                    .put("deviceId", "dev-a")
                                    .put("libraryRevision", 17)
                                    .toString();
            } else if (p.equals("pushes/claim")) claims++;
            else if (p.equals("me/updates")) {
                if (!"GET".equals(e.getRequestMethod())
                        || !input.isEmpty()
                        || !"build=139&abi=armeabi-v7a&os=23&channel=preview"
                                .equals(e.getRequestURI().getRawQuery())) code = 400;
                else result = new JSONObject().put("state", "disabled").toString();
            } else if (p.equals("me/devices")) result = "[{\"id\":\"dev-a\"},{\"id\":\"dev-b\"}]";
            else if (p.equals("me/drive-settings/device")) {
                String tag = e.getRequestHeaders().getFirst("If-None-Match");
                if (!e.getRequestMethod().equals("GET") || !input.isEmpty()) code = 400;
                else if (mode.equals("drive-denied")) code = 403;
                else if (mode.equals("drive-offline")) code = 503;
                else if (mode.equals("drive-304") && "\"d1\"".equals(tag)) code = 304;
                else if (mode.equals("drive-mismatch") && tag != null) code = 304;
                else {
                    JSONObject values =
                            new JSONObject().put("bili", "excluded").put("other", "unsupported");
                    if (!mode.equals("drive-empty"))
                        for (String key :
                                new String[] {
                                    "quark", "uc", "uc_tv", "ali", "115", "189", "139", "123",
                                    "thunder", "baidu", "pikpak"
                                }) values.put(key, "fixture-cookie=" + key);
                    if (mode.equals("drive-invalid")) values.put("uc", "broken\r\nheader");
                    result =
                            new JSONObject()
                                    .put("schemaVersion", 1)
                                    .put("revision", mode.equals("drive-mismatch") ? 2 : 1)
                                    .put("drives", values)
                                    .toString();
                }
                e.getResponseHeaders()
                        .set("ETag", mode.equals("drive-mismatch") ? "\"d2\"" : "\"d1\"");
            } else if (p.equals("me/media-settings/device")) {
                String key = "fixture-key-for-profile-123";
                if (mode.equals("503")) code = 503;
                else if (mode.equals("forbid-profile")) code = 403;
                else if (mode.equals("media-mismatch") && lastMediaTag != null) code = 304;
                else if (mode.equals("full-profile") && "\"v7-full\"".equals(lastMediaTag))
                    code = 304;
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

                    if (mode.equals("full-profile") || mode.equals("media-mismatch")) {
                        media.put(
                                "mdblist",
                                new JSONObject()
                                        .put("mode", "enabled")
                                        .put("apiKey", "fixture-only"));
                        media.put(
                                "ratings",
                                new JSONObject()
                                        .put("managed", true)
                                        .put("tmdb", true)
                                        .put("mdblist", true)
                                        .put("rotten", false)
                                        .put("douban", false));
                    }
                    result = media.toString();
                }
                e.getResponseHeaders()
                        .set(
                                "ETag",
                                mode.equals("full-profile")
                                        ? "\"v7-full\""
                                        : mode.equals("media-mismatch") ? "\"new\"" : "\"v7\"");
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
            if (code == 200 && (p.equals("auth/login") || p.equals("auth/tv/exchange"))) {
                CloudTvTvStation.LoginAttempt pending = cancelOnResponse;
                if (pending != null) pending.cancel();
            }
        } catch (Exception fail) {
            code = 500;
        }
        byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
        e.sendResponseHeaders(code, code == 304 ? -1 : bytes.length);
        if (code != 304) e.getResponseBody().write(bytes);
        e.close();
    }

    static String lease(TvCloudShareResolver.AccessGuard guard) throws IOException {
        String proxy =
                TvCloudShareResolver.registerLease(
                        "https://example.invalid/media",
                        Collections.singletonMap("Cookie", "fixture-only"),
                        ".uc.cn",
                        guard);
        return proxy.substring(proxy.indexOf("lease=") + 6);
    }

    static Map<?, ?> leaseTable() throws Exception {
        // Inspect without calling resolveLease, which could hide a leak by evicting a stale entry.
        java.lang.reflect.Field table = TvCloudShareResolver.class.getDeclaredField("LEASES");
        table.setAccessible(true);
        return (Map<?, ?>) table.get(null);
    }

    static void leaseRace() throws Exception {
        CountDownLatch checking = new CountDownLatch(1), proceed = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result =
                    worker.submit(
                            () -> {
                                try {
                                    lease(
                                            TvCloudShareResolver.leaseGuard(
                                                    () -> {
                                                        checking.countDown();
                                                        try {
                                                            if (!proceed.await(5, TimeUnit.SECONDS))
                                                                throw new AssertionError(
                                                                        "guard locked during cleanup");
                                                        } catch (InterruptedException ex) {
                                                            throw new AssertionError(ex);
                                                        }
                                                        return true;
                                                    }));
                                    return false;
                                } catch (IOException rejected) {
                                    return true;
                                }
                            });
            check(checking.await(5, TimeUnit.SECONDS), "lease registration reached access check");
            TvCloudShareResolver.clearAllLeases();
            String current = lease(TvCloudShareResolver.leaseGuard(() -> true));
            proceed.countDown();
            check(
                    result.get(5, TimeUnit.SECONDS)
                            && leaseTable().size() == 1
                            && leaseTable().containsKey(current),
                    "late lease registration cannot cross proxy reset or evict a new stream");
        } finally {
            proceed.countDown();
            worker.shutdownNow();
            TvCloudShareResolver.clearAllLeases();
        }
    }

    static void driveChecks(CloudTvTvStation s, Context c) throws Exception {
        long gen = s.generation();
        mode = "";
        check(s.refreshDrives(gen), "drive GET publishes account state");
        TvWebsiteDrives profile = s.drives();
        check(
                profile.size() == 11 && !profile.has("bili") && !profile.has("other"),
                "allowlist excludes Bilibili");
        check(
                "fixture-cookie=quark".equals(profile.direct("quark"))
                        && profile.direct("ali") == null,
                "only native providers can read direct credentials");
        TvCloudShareResolver.AccessGuard sameAccount = TvCloudShareResolver.leaseGuard(() -> true);
        String id = lease(sameAccount);
        mode = "drive-304";
        check(!s.refreshDrives(gen) && s.drives() == profile, "matching 304 keeps current profile");
        check(leaseTable().containsKey(id), "matching 304 keeps native playback lease");
        Cms.Site a = Cms.parseConfig(good, "").sites.get(0),
                b = Cms.parseConfig(good, "").sites.get(0);
        profile.grant("ali", a);
        check(
                profile.panExt(b, 9978) == null,
                "same site key does not authorize a different identity");
        JSONObject ext = profile.panExt(a, 9978);
        check(
                ext.length() == 1 && !ext.toString().contains("fixture-cookie"),
                "Pan ext holds only opaque URL for selected drive");
        String token = ext.getString("ali").split("grant=")[1];
        check(
                "fixture-cookie=ali".equals(profile.consume(token, 9978, site -> site == a))
                        && profile.consume(token, 9978, site -> true) == null,
                "one-time token returns the selected credential only");
        String revoked = profile.panExt(a, 9978).getString("ali").split("grant=")[1];
        profile.switchTo(b);
        check(
                profile.consume(revoked, 9978, site -> true) == null && !profile.granted(a),
                "site change revokes old grant");
        profile.grant("ali", a);
        String rotated = profile.panExt(a, 9978).getString("ali").split("grant=")[1];
        mode = "drive-invalid";
        try {
            s.refreshDrives(gen);
            throw new AssertionError("accepted invalid drive");
        } catch (IOException invalid) {
            check(s.drives() == profile, "invalid reply rejected atomically");
        }
        mode = "drive-offline";
        try {
            s.refreshDrives(gen);
            throw new AssertionError("expected outage");
        } catch (IOException expected) {
            check(s.drives() == profile, "outage never changes selected account");
        }
        mode = "drive-mismatch";
        check(
                s.refreshDrives(gen)
                        && s.drives().revision == 2
                        && profile.consume(rotated, 9978, site -> true) == null,
                "mismatched 304 reloads and revokes old tickets");
        check(leaseTable().isEmpty(), "changed drive profile immediately drops cookie references");
        try {
            lease(sameAccount);
            throw new AssertionError("old resolution republished after profile change");
        } catch (IOException expected) {
            check(leaseTable().isEmpty(), "completed old upstream work cannot register");
        }
        try {
            lease(() -> false);
            throw new AssertionError("invalid lease guard");
        } catch (IOException expected) {
            check(leaseTable().isEmpty(), "stale site rejected before publication");
        }
        lease(TvCloudShareResolver.leaseGuard(() -> true));
        mode = "drive-empty";
        check(
                s.refreshDrives(gen) && s.drives().size() == 0,
                "website removal restores local ownership");
        check(leaseTable().isEmpty(), "website removal clears native playback leases");
        mode = "";
        s.refreshDrives(gen);
        lease(TvCloudShareResolver.leaseGuard(() -> true));
        mode = "drive-denied";
        check(
                s.refreshDrives(gen) && s.drives() == TvWebsiteDrives.EMPTY,
                "access denied clears credentials");
        check(leaseTable().isEmpty(), "access denial immediately clears native playback leases");
        mode = "";
        s.refreshDrives(gen);
        check(
                !c.getSharedPreferences("marco_netdisk_vault", 0)
                        .getAll()
                        .toString()
                        .contains("fixture-cookie"),
                "drive response leaves local vault untouched");
    }

    static void reset() throws Exception {
        java.lang.reflect.Field f = CloudTvTvStation.class.getDeclaredField("self");
        f.setAccessible(true);
        f.set(null, null);
    }

    static CloudTvTvStation get(Context c) {
        return CloudTvTvStation.of(c);
    }

    static int disk(Context c) throws Exception {
        Cms.Config cfg = get(c).cachedConfig();
        return cfg == null ? 0 : cfg.sites.size();
    }

    static int available(Context c) throws Exception {
        return get(c).available().sites.size();
    }

    static void memberChecks(MainActivity c, String u) throws Exception {
        CloudTvTvStation s = get(c);
        for (String rejection :
                new String[] {"vip-required", "device-revoked", "old-admin", "missing-role"}) {
            mode = rejection;
            try {
                s.login(u, "fixture", "qa-example");
                throw new AssertionError("unexpected login: " + mode);
            } catch (IOException ex) {
                String expected =
                        mode.equals("device-revoked")
                                ? "此设备已被撤销或类型不匹配"
                                : CloudTvTvStation.VIP_REQUIRED;
                check(
                        expected.equals(ex.getMessage()) && s.name().isEmpty() && !s.persisted(),
                        "safe login refusal " + mode);
            }
        }
        mode = "";
        s.login(u, "vip-example", "qa-example");
        s.refreshArtwork(s.generation());
        check(available(c) == 1, "legacy fixture has an offline catalog");
        android.content.SharedPreferences vault = c.getSharedPreferences("marco_netdisk_vault", 0);
        vault.edit().putString("cred_uc", "local-example").commit();
        reset();
        s = get(c);
        final long old = s.generation();
        int initialClaims = claims, initialEvents = CloudTvTvReceiver.expirations;
        mode = "identity-outage";
        try {
            s.api(old, "pushes/claim", "POST", new JSONObject(), null);
            throw new AssertionError("claim without identity");
        } catch (IOException e) {
            check(
                    s.persisted() && claims == initialClaims,
                    "identity outage blocks claims without revoking offline session");
        }
        mode = "old-admin";
        try {
            s.api(old, "pushes/claim", "POST", new JSONObject(), null);
            throw new AssertionError("claim for restored admin");
        } catch (IOException e) {
            check(
                    s.name().isEmpty()
                            && !s.persisted()
                            && s.metadata().revision < 0
                            && s.cachedConfig() == null
                            && claims == initialClaims,
                    "live non-vip identity clears session before any push claim");
            check(
                    CloudTvTvReceiver.expirations == initialEvents + 1
                            && CloudTvTvReceiver.signedOut == s.generation(),
                    "invalidation notifies UI once");
        }
        reset();
        s = get(c);
        check(
                s.name().isEmpty() && "local-example".equals(vault.getString("cred_uc", "")),
                "restart stays signed out, local credential intact");
        mode = "";
        s.login(u, "vip-example", "qa-example");
        check(disk(c) == 0, "revoked account publication removed");
        reset();
        s = get(c);
        int before = meRequests;
        s.api("pushes/claim", "POST", new JSONObject(), null);
        s.refreshDrives(s.generation());
        check(
                meRequests == before + 1 && claims == initialClaims + 1,
                "restored member checked once before claim and settings");
        TvWebsiteDrives prior = s.drives();
        Cms.Site site = Cms.parseConfig(good, "").sites.get(0);
        prior.grant("uc", site);
        String ticket = prior.panExt(site, 9978).getString("uc").split("grant=")[1];
        lease(TvCloudShareResolver.leaseGuard(() -> true));
        mode = "identity-denied";
        try {
            s.devices(c);
            throw new AssertionError("forbidden identity");
        } catch (IOException e) {
            check(
                    !s.persisted()
                            && s.drives().size() == 0
                            && prior.consume(ticket, 9978, x -> true) == null,
                    "identity denial revokes plugin grant");
        }
        check(leaseTable().isEmpty(), "expired identity immediately clears playback leases");
        mode = "";
        s.login(u, "new-account", "qa-example");
        try {
            s.devices(c, old);
            throw new AssertionError("stale devices read");
        } catch (IOException e) {
            check("new-account".equals(s.name()), "stale devices request cannot touch new account");
        }
        reset();
        s = get(c);
        token = "server-revoked";
        mode = "revoked";
        int attempts = claims;
        try {
            s.api("pushes/claim", "POST", new JSONObject(), null);
            throw new AssertionError("old revoked session");
        } catch (IOException e) {
            check(
                    !s.persisted() && s.name().isEmpty() && claims == attempts,
                    "restored 401 and rejected refresh prevent claim");
            check(
                    CloudTvTvReceiver.expirations == initialEvents + 3,
                    "revoked account notifies exactly once");
        }
        mode = "";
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
            CloudTvTvStation s = get(c);
            try {
                s.login(u, "A", "wrong");
                throw new AssertionError("wrong password");
            } catch (IOException ex) {
                check(s.name().isEmpty(), "wrong credentials do not authenticate");
            }
            s.login(u, "A", "qa-example");
            check("android_tv".equals(kind), "immutable kind");
            int beforeMe = meRequests;
            s.verifyIdentity(c);
            check(
                    meRequests == beforeMe + 1
                            && ViewingLibrary.calls == 1
                            && ViewingLibrary.revision == 17
                            && ViewingLibrary.owner.equals(s.accountScope()),
                    "existing me response forwards scoped library revision once");
            c.privateMode = true;
            s.verifyIdentity(c);
            c.privateMode = false;
            check(ViewingLibrary.calls == 1, "private mode suppresses library revision");
            check(s.devices().length() == 2, "device list through real HTTP");
            String updatePath = "me/updates?build=139&abi=armeabi-v7a&os=23&channel=preview";
            check(
                    "disabled"
                            .equals(
                                    s.api(s.generation(), updatePath, "GET", null, null)
                                            .object()
                                            .getString("state")),
                    "authenticated TV update query");
            for (String bad :
                    new String[] {
                        updatePath + "&extra=1",
                        updatePath.replace("preview", "other"),
                        updatePath.replace("armeabi-v7a", "../other"),
                        updatePath.replace("os=23", "os=-1")
                    }) {
                try {
                    s.api(s.generation(), bad, "GET", null, null);
                    throw new AssertionError("unexpected update query accepted");
                } catch (IOException rejected) {
                    check(true, "update query allowlist");
                }
            }
            check(
                    s.refreshArtwork(s.generation())
                            && s.metadata().revision == 7
                            && s.metadata().credential.startsWith("fixture-"),
                    "authenticated shared website metadata");
            TvWebsiteMetadata sharedMedia = s.metadata();
            check(
                    s.metadata().language.equals("zh-TW")
                            && s.metadata().apiProxy.equals("https://media.example.invalid"),
                    "proxy and language");
            check(
                    s.metadata().imageProxy.equals("https://images.example.invalid"),
                    "TV removes its own path suffix once");
            mode = "not-modified";
            check(!s.refreshArtwork(s.generation()), "conditional shared metadata");
            // Simulate a restart with an older app's encrypted TMDB-only session.
            android.content.SharedPreferences prefs = c.getSharedPreferences("cloudtv_tv_v2", 0);
            JSONObject legacy =
                    new JSONObject(SecureStorage.decrypt(prefs.getString("session", "")));
            legacy.put("tvMediaTag", legacy.remove("tvMediaTagV2"));
            prefs.edit().putString("session", SecureStorage.encrypt(legacy.toString())).apply();
            reset();
            s = get(c);
            mode = "full-profile";
            check(
                    !s.metadata().managed
                            && s.refreshArtwork(s.generation())
                            && lastMediaTag == null,
                    "legacy ETag bypassed even at same revision");
            check(
                    s.metadata().managed
                            && s.metadata().showTmdb
                            && s.metadata().showMdb
                            && !s.metadata().showDouban
                            && !s.metadata().showRotten
                            && "fixture-only".equals(s.metadata().mdbCredential),
                    "administrator ratings policy and MDBList enabled");
            reset();
            s = get(c);
            check(
                    s.metadata().managed
                            && !s.refreshArtwork(s.generation())
                            && "\"v7-full\"".equals(lastMediaTag),
                    "cold full representation honors its own validator");
            int beforeMedia = mediaRequests;
            mode = "media-mismatch";
            check(
                    s.refreshArtwork(s.generation())
                            && mediaRequests == beforeMedia + 2
                            && lastMediaTag == null
                            && s.metadata().managed,
                    "bad 304 retries unconditional with capability");
            mode = "";
            check(
                    s.refreshArtwork(s.generation())
                            && !s.metadata().managed
                            && s.metadata().mdbCredential.isEmpty(),
                    "older station drops stale provider and policy");
            leaseRace();
            driveChecks(s, c);
            reset();
            s = get(c);
            check(s.drives().size() == 0, "drive secrets are never persisted");
            check(
                    s.metadata().credential.startsWith("fixture-"),
                    "metadata restored with own sealed session");
            mode = "bad-profile";
            try {
                s.refreshArtwork(s.generation());
                throw new AssertionError("invalid HTTP proxy");
            } catch (IOException ok) {
                check(s.metadata().revision == 7, "invalid profile rejected atomically");
            }
            mode = "503";
            try {
                s.refreshArtwork(s.generation());
                throw new AssertionError("no metadata");
            } catch (IOException ok) {
                check(s.metadata().credential.startsWith("fixture-"), "offline profile kept");
            }
            mode = "disabled";
            check(
                    s.refreshArtwork(s.generation()) && s.metadata().credential.isEmpty(),
                    "disable clears remote key");
            mode = "forbid-profile";
            check(
                    s.refreshArtwork(s.generation()) && s.metadata().revision < 0,
                    "denied resource drops profile");
            mode = "";
            check(s.refreshArtwork(s.generation()), "profile refreshed");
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
            check(!s.name().isEmpty() && disk(c) == 1, "cold session/cache object reconstruction");
            mode = "503";
            check(available(c) == 1, "offline cold fallback");
            mode = "live";
            check(available(c) == 0, "live only excludes placeholder from VOD");
            Cms.Config liveOnly = s.cachedConfig();
            check(
                    liveOnly != null && liveOnly.sites.isEmpty() && liveOnly.raw.contains("tv.m3u"),
                    "live-only playlist reaches native catalog");
            reset();
            s = get(c);
            mode = "503";
            check(
                    available(c) == 0 && s.cachedConfig().raw.contains("tv.m3u"),
                    "cold offline live cache");
            mode = "empty";
            check(
                    available(c) == 0 && s.cachedConfig() == null,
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
            final CloudTvTvStation concurrent = s;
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
            s.refreshDrives(s.generation());
            TvWebsiteDrives oldDrives = s.drives();
            Cms.Site owned = s.cachedConfig().sites.get(0);
            oldDrives.grant("baidu", owned);
            String oldToken = oldDrives.panExt(owned, 9978).getString("baidu").split("grant=")[1];
            TvCloudShareResolver.AccessGuard former = TvCloudShareResolver.leaseGuard(() -> true);
            lease(former);
            long old = s.generation();
            String oldOwner = s.accountScope();
            android.content.SharedPreferences raw = c.getSharedPreferences("library", 0);
            android.content.SharedPreferences aView = TvScopedLibrary.wrap(c, raw);
            ExecutorService writer = Executors.newSingleThreadExecutor();
            try {
                synchronized (raw) {
                    Future<Boolean> now =
                            writer.submit(
                                    () -> {
                                        aView.edit().putString("overlay", "visible").apply();
                                        return "visible".equals(raw.getString("overlay", ""));
                                    });
                    check(
                            now.get(2, TimeUnit.SECONDS),
                            "ordinary settings apply does not wait for the library projection lock");
                }
            } finally {
                writer.shutdownNow();
            }
            String ka = "ct@" + oldOwner + "@ct_A";
            String list =
                    new JSONArray()
                            .put(new JSONObject().put("site", ka))
                            .put(new JSONObject().put("site", "local_drive"))
                            .toString();
            aView.edit().putString(Prefs.FAVORITES, list).commit();
            check(
                    new JSONArray(aView.getString(Prefs.FAVORITES, "[]")).length() == 2,
                    "own favorite and local row visible");
            check(oldOwner == s.accountScope(), "TV retains scope across focus changes");
            JSONArray cards = new JSONArray();
            for (int i = 0; i < 200; i++)
                cards.put(
                        new JSONObject()
                                .put("site", ka)
                                .put("id", "v" + i)
                                .put("position", 5000 + i));
            cards.put(new JSONObject().put("site", "ct@hidden@ct_Z"));
            raw.edit().putString(Prefs.WATCH_HISTORY, cards.toString()).apply();
            String dock = aView.getString(Prefs.WATCH_HISTORY, "[]");
            check(
                    !dock.contains("hidden") && new JSONArray(dock).length() == 200,
                    "TV hides foreign history");
            boolean reused = true;
            for (int i = 0; i < 200; i++)
                reused &= dock == aView.getString(Prefs.WATCH_HISTORY, "[]");
            check(reused, "200 consecutive dock reads reuse the filtered list");
            c.privateMode = true;
            check(
                    "[]".equals(aView.getString(Prefs.WATCH_HISTORY, "[]")),
                    "no dock cache in private mode");
            c.privateMode = false;
            aView.edit().putString(Prefs.WATCH_HISTORY, list).apply();
            check(
                    ViewingLibrary.previous == 201 && ViewingLibrary.merged == 3,
                    "recorder observes original and merged arrays");
            check(
                    aView.getString(Prefs.WATCH_HISTORY, "[]").equals(list)
                            && raw.getString(Prefs.WATCH_HISTORY, "[]").contains("hidden"),
                    "latest episode survives without discarding foreign rows");
            raw.edit().putString(Prefs.WATCH_HISTORY, "[]").apply();
            check(
                    "[]".equals(aView.getString(Prefs.WATCH_HISTORY, "[]")),
                    "TV notices external history replacement");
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
            check(s.name().isEmpty(), "local logout");
            s.login(u, "B", "qa-example");
            check(
                    leaseTable().isEmpty() && !former.isCurrent(),
                    "logout immediately removes old leases and invalidates in-flight guards");
            check(
                    s.drives().size() == 0
                            && !oldDrives.granted(owned)
                            && oldDrives.consume(oldToken, 9978, site -> true) == null,
                    "logout clears profile and outstanding tickets before another account logs in");
            check(
                    s.metadata().revision < 0 && s.metadata().credential.isEmpty(),
                    "no metadata on account switch");
            check(!oldOwner.equals(s.accountScope()) && disk(c) == 0, "no cache inherited");
            android.content.SharedPreferences bView = TvScopedLibrary.wrap(c, raw);
            check(
                    !bView.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "other account history/favorites hidden");
            check(
                    !aView.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "stale activity cannot read old favorites");
            check(
                    s.refreshArtwork(s.generation())
                            && s.metadata() != sharedMedia
                            && s.metadata().credential.equals(sharedMedia.credential)
                            && s.metadata().apiProxy.equals(sharedMedia.apiProxy)
                            && s.metadata().language.equals(sharedMedia.language),
                    "second TV member fetches the same website metadata independently");
            bView.edit()
                    .putString(
                            Prefs.FAVORITES,
                            new JSONArray()
                                    .put(
                                            new JSONObject()
                                                    .put(
                                                            "site",
                                                            "ct@" + s.accountScope() + "@ct_A"))
                                    .put(new JSONObject().put("site", "local_drive"))
                                    .toString())
                    .apply();
            check(
                    raw.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "foreign writes preserve original owner's data");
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
                    TvScopedLibrary.wrap(c, raw).getString(Prefs.FAVORITES, "[]").contains(ka),
                    "returning owner retains own favorites");
            check(
                    !aView.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "prior A activity cannot read the later A session");
            aView.edit().putString(Prefs.FAVORITES, "[]").apply();
            check(
                    raw.getString(Prefs.FAVORITES, "[]").contains(ka),
                    "late write from prior A cannot delete the current session's favorites");
            check(available(c) == 1, "new valid snapshot");
            mode = "refresh-fault";
            token = "expired";
            check(
                    available(c) == 1 && !s.name().isEmpty(),
                    "transient refresh preserves login and catalog");
            mode = "revoked";
            try {
                available(c);
                throw new AssertionError("revocation");
            } catch (IOException ok) {
                check(s.name().isEmpty(), "revoked refresh signs out");
            }
            mode = "";
            s.login(u, "A", "qa-example");
            s.revoke("dev-a", s.generation());
            check(s.name().isEmpty(), "confirmed own device revoke signs out");
            memberChecks(c, u);
            s = get(c); // The restored-account fixture replaces the process singleton.
            // Dismiss or edit while the server is preparing a successful response.
            int revoked = revokedReplies;
            long signInEpoch = s.generation();
            try {
                cancelOnResponse = new CloudTvTvStation.LoginAttempt(signInEpoch);
                try {
                    s.login(u, "dismissed", "qa-example", cancelOnResponse);
                    throw new AssertionError("late password");
                } catch (IOException ok) {
                    check(
                            s.name().isEmpty() && !s.persisted() && revokedReplies == revoked + 1,
                            "cancelled form revokes late session without publishing an identity");
                }
                CloudTvTvStation.LoginCode changed = s.startCode(u, signInEpoch);
                cancelOnResponse = changed;
                try {
                    s.exchangeCode(changed);
                    throw new AssertionError("late QR");
                } catch (IOException ok) {
                    check(
                            s.name().isEmpty()
                                    && !s.persisted()
                                    && revokedReplies == revoked + 2
                                    && s.generation() == signInEpoch,
                            "edited website invalidates in-flight exchange and releases its session");
                }
            } finally {
                cancelOnResponse = null;
            }
            CloudTvTvStation.LoginCode cancelled = s.startCode(u, s.generation());
            cancelled.cancel();
            try {
                s.exchangeCode(cancelled);
                throw new AssertionError("cancel");
            } catch (IOException ok) {
                check(s.name().isEmpty(), "cancelled QR");
            }
            for (String blocked : new String[] {"qr-admin", "qr-forbidden"}) {
                mode = blocked;
                try {
                    s.exchangeCode(s.startCode(u, s.generation()));
                    throw new AssertionError("non-member QR");
                } catch (IOException expected) {
                    check(
                            CloudTvTvStation.VIP_REQUIRED.equals(expected.getMessage())
                                    && s.name().isEmpty()
                                    && !s.persisted(),
                            "QR denies " + blocked);
                }
            }
            CloudTvTvStation.LoginCode qr = s.startCode(u, s.generation());
            check(
                    qr.qr()
                            .equals(
                                    "cloudtv://login?server="
                                            + java.net.URLEncoder.encode(u, "UTF-8")
                                            + "&ticket="
                                            + "a".repeat(64)),
                    "QR contains no exchange secret");
            mode = "qr-pending";
            check(!s.exchangeCode(qr) && s.name().isEmpty(), "pending does not sign in");
            mode = "";
            check(
                    s.exchangeCode(qr) && s.name().equals("scanned") && s.persisted(),
                    "QR account established");
            reset();
            s = get(c);
            s.verifyIdentity();
            check(s.name().equals("scanned") && s.deviceId().equals("dev-a"), "cold QR session");
            check(
                    wrongMediaHeader == 0 && mediaRequests > 0,
                    "media capability sent only on device metadata including retries");
            System.out.println(
                    "PASS "
                            + passed
                            + " production HTTPS session/cache flow checks · "
                            + "android_tv");
        } finally {
            server.stop(0);
        }
    }
}
