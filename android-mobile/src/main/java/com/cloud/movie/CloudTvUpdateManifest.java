// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.util.Base64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Device policy for the signed GitHub index. The website cannot supply the verification key. */
final class CloudTvUpdateManifest {
    private static final int MAX = 65536;
    private static final String MOBILE = "android-mobile";

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("网站更新清单无效");
    }

    private static void exact(JSONObject o, String... keys) throws IOException {
        require(o != null && o.length() == keys.length);
        for (String k : keys) require(o.has(k));
    }

    private static long number(JSONObject o, String key, long max) throws IOException {
        Object v = o.opt(key);
        require(v instanceof Integer || v instanceof Long);
        long n = ((Number) v).longValue();
        require(n > 0 && n <= max);
        return n;
    }

    private static String text(JSONObject o, String key) throws IOException {
        Object v = o.opt(key);
        require(v instanceof String);
        return (String) v;
    }

    private static byte[] decode(String s) throws Exception {
        require(!s.isEmpty() && s.length() <= MAX);
        byte[] bytes = Base64.decode(s, Base64.NO_WRAP);
        require(Base64.encodeToString(bytes, Base64.NO_WRAP).equals(s));
        return bytes;
    }

    private static String repository(JSONObject data) throws Exception {
        String s = text(data, "repository");
        require(
                s.matches("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}")
                        && !s.substring(0, s.indexOf('/')).contains("--")
                        && !s.contains("-/")
                        && !s.endsWith("/.")
                        && !s.endsWith("/..")
                        && !s.toLowerCase(Locale.ROOT).endsWith(".git"));
        return s;
    }

    static boolean proxy(String value) {
        if (value == null
                || value.length() > 240
                || !value.startsWith("https://")
                || !value.endsWith("/")) return false;
        String[] parts = value.substring(8).split("/", -1);
        String host = parts[0];
        if (host.length() > 253
                || !host.contains(".")
                || host.equals("github.com")
                || host.equals("raw.githubusercontent.com")) return false;
        for (String label : host.split("\\.", -1))
            if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) return false;
        String tld = host.substring(host.lastIndexOf('.') + 1);
        if (!tld.matches("[a-z]{2,63}")
                || tld.matches(
                        "localhost|local|lan|internal|home|arpa|onion|test|invalid|example|localdomain|intranet"))
            return false;
        for (int i = 1; i < parts.length - 1; i++) {
            String p = parts[i];
            if (!p.matches("[A-Za-z0-9._~-]+") || p.equals(".") || p.equals("..")) return false;
        }
        return true;
    }

    private static String[] routes(JSONArray list, String url) throws Exception {
        require(list.length() <= 6);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (int i = 0; i < list.length(); i++) {
            Object prefix = list.get(i);
            require(prefix instanceof String && proxy((String) prefix) && out.add(prefix + url));
        }
        out.add(url);
        return out.toArray(new String[0]);
    }

    private static void release(JSONObject r, String repo) throws Exception {
        exact(r, "platform", "channel", "versionName", "build", "minOS", "notes", "artifacts");
        String platform = text(r, "platform"), channel = text(r, "channel");
        String version = text(r, "versionName"), notes = text(r, "notes");
        require(
                platform.matches("android-mobile|android-tv|windows|ios")
                        && channel.matches("preview|stable")
                        && version.length() <= 48
                        && version.matches(
                                "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9a-zA-Z]+(?:\\.[0-9a-zA-Z]+)*)?")
                        && (!"stable".equals(channel) || !version.contains("-"))
                        && notes.length() <= 2000
                        && StandardCharsets.UTF_8.newEncoder().canEncode(notes));
        number(r, "build", Integer.MAX_VALUE - 1);
        number(r, "minOS", 999);
        JSONObject assets = r.getJSONObject("artifacts");
        require(assets.length() > 0);
        String root = "https://github.com/" + repo + "/releases/";
        String tag = "cloudtv-" + platform + "-v" + version;
        for (Iterator<String> it = assets.keys(); it.hasNext(); ) {
            String abi = it.next();
            JSONObject asset = assets.getJSONObject(abi);
            String url = text(asset, "url");
            if ("ios".equals(platform)) {
                exact(asset, "url");
                String testFlight = "https://testflight.apple.com/join/";
                String store = "https://apps.apple.com/";
                require(
                        abi.equals("arm64")
                                && url.length() <= 512
                                && (url.equals(root + "tag/" + tag)
                                        || (url.startsWith(testFlight)
                                                && url.substring(testFlight.length())
                                                        .matches("[A-Za-z0-9]+"))
                                        || (url.startsWith(store)
                                                && url.substring(store.length())
                                                        .matches(
                                                                "(?:[A-Za-z]{2}/)?app/(?:[A-Za-z0-9_-]+/)?id[0-9]+"))));
                continue;
            }
            exact(asset, "size", "sha256", "url");
            boolean windows = "windows".equals(platform);
            require(windows ? abi.equals("x64") : abi.matches("arm64-v8a|armeabi-v7a"));
            number(asset, "size", windows ? Integer.MAX_VALUE : UpdatePolicy.MAX_APK);
            require(text(asset, "sha256").matches("[0-9a-f]{64}"));
            require(
                    url.equals(
                            root
                                    + "download/"
                                    + tag
                                    + "/MarcoMovie-"
                                    + version
                                    + "-"
                                    + platform
                                    + "-"
                                    + abi
                                    + (windows ? ".zip" : ".apk")));
        }
    }

    private static void consistent(JSONObject a, JSONObject b) throws Exception {
        if (!a.getString("platform").equals(b.getString("platform"))) return;
        boolean sameCode = a.getInt("build") == b.getInt("build");
        boolean sameName = a.getString("versionName").equals(b.getString("versionName"));
        if (!sameCode && !sameName) return;
        JSONObject x = a.getJSONObject("artifacts"), y = b.getJSONObject("artifacts");
        require(
                sameCode
                        && sameName
                        && a.getInt("minOS") == b.getInt("minOS")
                        && x.length() == y.length());
        for (Iterator<String> it = x.keys(); it.hasNext(); ) {
            String abi = it.next();
            JSONObject p = x.getJSONObject(abi), q = y.getJSONObject(abi);
            require(
                    p.getString("url").equals(q.getString("url"))
                            && p.optLong("size") == q.optLong("size")
                            && p.optString("sha256").equals(q.optString("sha256")));
        }
    }

    static UpdateManager.Release verify(
            JSONObject response, String requested, int build, String abi, int sdk, long now)
            throws Exception {
        exact(response, "state", "repository", "channel", "proxies", "manifest");
        String repository = repository(response), selected = text(response, "channel");
        require(
                "available".equals(text(response, "state"))
                        && requested.matches("stable|preview")
                        && ("stable".equals(selected)
                                || ("preview".equals(requested) && "preview".equals(selected))));
        JSONObject envelope = response.getJSONObject("manifest");
        exact(envelope, "schema", "payload", "signature");
        require(number(envelope, "schema", 1) == 1);
        String encoded = text(envelope, "payload"), signature = text(envelope, "signature");
        require(encoded.length() + signature.length() + 40 <= MAX);
        byte[] raw = decode(encoded), sig = decode(signature);
        require(sig.length == 384);
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(
                KeyFactory.getInstance("RSA")
                        .generatePublic(new X509EncodedKeySpec(decode(CloudTvUpdateKey.SPKI))));
        verifier.update(raw);
        require(verifier.verify(sig));
        JSONObject doc =
                new JSONObject(
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(ByteBuffer.wrap(raw))
                                .toString());
        exact(doc, "schema", "repository", "serial", "issuedAt", "expiresAt", "releases");
        String repo = repository(doc);
        require(repo.equalsIgnoreCase(repository) && number(doc, "schema", 1) == 1);
        long serial = number(doc, "serial", 9007199254740991L);
        long issued = number(doc, "issuedAt", 9007199254740991L);
        long expires = number(doc, "expiresAt", 9007199254740991L);
        require(
                issued <= now + 300000
                        && expires > now
                        && expires > issued
                        && expires - issued <= 366L * 86400000);
        JSONArray releases = doc.getJSONArray("releases");
        require(releases.length() <= 8);
        Set<String> seen = new HashSet<>();
        JSONObject choice = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.getJSONObject(i);
            release(r, repo);
            String platform = r.getString("platform"), channel = r.getString("channel");
            require(seen.add(platform + ":" + channel));
            for (int j = 0; j < i; j++) consistent(r, releases.getJSONObject(j));
            if (!MOBILE.equals(platform)
                    || !("stable".equals(channel) || selected.equals(channel))
                    || r.getInt("build") <= build
                    || r.getInt("minOS") > sdk
                    || !r.getJSONObject("artifacts").has(abi)) continue;
            if (choice == null
                    || r.getInt("build") > choice.getInt("build")
                    || (r.getInt("build") == choice.getInt("build") && "stable".equals(channel)))
                choice = r;
        }
        require(choice != null && choice.getString("channel").equals(selected));
        String url = choice.getJSONObject("artifacts").getJSONObject(abi).getString("url");
        return new UpdateManager.Release(
                choice,
                requested,
                abi,
                routes(response.getJSONArray("proxies"), url),
                repo,
                serial,
                issued,
                expires,
                Base64.encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(raw), Base64.NO_WRAP));
    }
}
