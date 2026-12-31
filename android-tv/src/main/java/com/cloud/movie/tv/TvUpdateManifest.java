// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.util.Base64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** A station selects a channel. Only the publisher can name an artifact. */
final class TvUpdateManifest {
    private static final int LIMIT = 65536;
    private static final int ENVELOPE_BYTES =
            "{\"schema\":1,\"payload\":\"\",\"signature\":\"\"}".length();
    private static final String TESTFLIGHT = "https://testflight.apple.com/join/";
    private static final String APP_STORE = "https://apps.apple.com/";
    private static final long MAX_TIME = 9007199254740991L;

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("更新清单无效");
    }

    private static void exact(JSONObject o, String... names) throws IOException {
        require(o != null && o.length() == names.length);
        for (String name : names) require(o.has(name) && !o.isNull(name));
    }

    private static String text(JSONObject o, String key) throws Exception {
        require(o.get(key) instanceof String);
        return o.getString(key);
    }

    private static long positive(JSONObject o, String key, long max) throws Exception {
        Object raw = o.get(key);
        require(raw instanceof Integer || raw instanceof Long);
        long value = ((Number) raw).longValue();
        require(value > 0 && value <= max);
        return value;
    }

    private static byte[] decode(String value) throws IOException {
        require(!value.isEmpty() && value.length() <= LIMIT);
        byte[] bytes = Base64.decode(value, Base64.NO_WRAP);
        require(value.equals(Base64.encodeToString(bytes, Base64.NO_WRAP)));
        return bytes;
    }

    private static String repository(JSONObject o) throws Exception {
        String repo = text(o, "repository");
        require(repo.matches("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}"));
        int slash = repo.indexOf('/');
        String owner = repo.substring(0, slash), name = repo.substring(slash + 1);
        require(
                !owner.endsWith("-")
                        && !owner.contains("--")
                        && !name.equals(".")
                        && !name.equals("..")
                        && !name.toLowerCase(Locale.ROOT).endsWith(".git"));
        return repo;
    }

    static boolean proxy(String raw) {
        if (raw == null
                || raw.length() > 240
                || !raw.startsWith("https://")
                || !raw.substring(8).matches("[a-z0-9.-]+/(?:[a-zA-Z0-9._~-]+/)*")
                || raw.contains("/./")
                || raw.contains("/../")) return false;
        String host = raw.substring(8, raw.indexOf('/', 8));
        String[] labels = host.split("\\.", -1);
        if (labels.length < 2
                || host.equals("github.com")
                || host.equals("raw.githubusercontent.com")) return false;
        for (String label : labels)
            if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) return false;
        String suffix = labels[labels.length - 1];
        return suffix.matches("[a-z]{2,63}")
                && !suffix.matches(
                        "localhost|local|lan|internal|home|arpa|onion|test|invalid|example|localdomain|intranet");
    }

    static UpdateManager.Release verify(
            JSONObject response, String requested, int installed, int sdk, String abi, long now)
            throws Exception {
        return verify(response, requested, installed, sdk, abi, now, CloudTvUpdateKey.SPKI);
    }

    // Package-local seam for a temporary offline publisher. No key is ever read from a response.
    static UpdateManager.Release verify(
            JSONObject response,
            String requested,
            int installed,
            int sdk,
            String abi,
            long now,
            String spki)
            throws Exception {
        exact(response, "state", "repository", "channel", "proxies", "manifest");
        require("available".equals(text(response, "state")));
        String selected = text(response, "channel");
        require("stable".equals(requested) || "preview".equals(requested));
        require(
                "stable".equals(selected)
                        || "preview".equals(selected) && selected.equals(requested));
        JSONArray list = response.getJSONArray("proxies");
        require(list.length() <= 6);
        Set<String> seen = new HashSet<>();
        String[] proxies = new String[list.length()];
        for (int i = 0; i < proxies.length; i++) {
            require(list.get(i) instanceof String);
            proxies[i] = list.getString(i);
            require(proxy(proxies[i]) && seen.add(proxies[i]));
        }
        JSONObject envelope = response.getJSONObject("manifest");
        exact(envelope, "schema", "payload", "signature");
        positive(envelope, "schema", 1);
        // Both canonical Base64 strings are ASCII. Android JSONObject can escape their slashes.
        String body = text(envelope, "payload"), proof = text(envelope, "signature");
        require(ENVELOPE_BYTES + body.length() + proof.length() <= LIMIT);
        byte[] payload = decode(body), signature = decode(proof);
        require(signature.length == 384);
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(
                KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decode(spki))));
        verifier.update(payload);
        require(verifier.verify(signature));
        JSONObject doc =
                new JSONObject(
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(ByteBuffer.wrap(payload))
                                .toString());
        exact(doc, "schema", "repository", "serial", "issuedAt", "expiresAt", "releases");
        positive(doc, "schema", 1);
        positive(doc, "serial", MAX_TIME);
        String repo = repository(doc);
        require(repo.equalsIgnoreCase(repository(response)));
        long issued = positive(doc, "issuedAt", MAX_TIME),
                expires = positive(doc, "expiresAt", MAX_TIME);
        require(
                issued <= now + 300000
                        && expires > now
                        && expires > issued
                        && expires - issued <= 366L * 86400000);
        JSONArray releases = doc.getJSONArray("releases");
        require(releases.length() <= 8);
        JSONObject match = null;
        Map<String, JSONObject> byPlatform = new HashMap<>();
        seen.clear();
        for (int i = 0; i < releases.length(); i++) {
            JSONObject item = releases.getJSONObject(i);
            validateEntry(item, repo);
            String platform = item.getString("platform"), channel = item.getString("channel");
            require(seen.add(platform + ":" + channel));
            JSONObject old = byPlatform.put(platform, item);
            if (old != null
                    && (old.getInt("build") == item.getInt("build")
                            || old.getString("versionName").equals(item.getString("versionName"))))
                require(sameArtifacts(old, item));
            if ("android-tv".equals(platform) && selected.equals(channel)) match = item;
        }
        require(
                match != null
                        && UpdatePolicy.newer(match.getInt("build"), installed)
                        && match.getInt("minOS") <= sdk
                        && match.getJSONObject("artifacts").has(abi));
        // Reuse the old TV edition, minSdk, version, hash and split checks after signature
        // validation.
        match.put("schema", 2)
                .put("versionCode", match.getInt("build"))
                .put("minSdk", match.getInt("minOS"));
        return new UpdateManager.Release(match, selected, abi, repo, proxies, expires);
    }

    private static boolean sameArtifacts(JSONObject a, JSONObject b) throws Exception {
        for (String field : new String[] {"build", "versionName", "minOS"})
            if (!a.get(field).equals(b.get(field))) return false;
        JSONObject first = a.getJSONObject("artifacts"), second = b.getJSONObject("artifacts");
        if (first.length() != second.length()) return false;
        for (Iterator<String> i = first.keys(); i.hasNext(); ) {
            String key = i.next();
            JSONObject x = first.getJSONObject(key), y = second.getJSONObject(key);
            for (Iterator<String> f = x.keys(); f.hasNext(); ) {
                String name = f.next();
                if (!x.get(name).equals(y.get(name))) return false;
            }
        }
        return true;
    }

    private static void validateEntry(JSONObject r, String repo) throws Exception {
        exact(r, "platform", "channel", "versionName", "build", "minOS", "notes", "artifacts");
        String platform = text(r, "platform"),
                channel = text(r, "channel"),
                version = text(r, "versionName");
        require(
                platform.matches("android-tv|android-mobile|windows|ios")
                        && channel.matches("stable|preview")
                        && version.length() <= 48
                        && version.matches(
                                "[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*)?")
                        && (!channel.equals("stable") || !version.contains("-")));
        positive(r, "build", 2147483646);
        positive(r, "minOS", 999);
        String notes = text(r, "notes");
        require(notes.length() <= 2000 && StandardCharsets.UTF_8.newEncoder().canEncode(notes));
        JSONObject artifacts = r.getJSONObject("artifacts");
        require(artifacts.length() > 0);
        String tag = "cloudtv-" + platform + "-v" + version;
        String root = "https://github.com/" + repo + "/releases/";
        for (Iterator<String> it = artifacts.keys(); it.hasNext(); ) {
            String abi = it.next();
            JSONObject file = artifacts.getJSONObject(abi);
            String url = text(file, "url");
            if ("ios".equals(platform)) {
                exact(file, "url");
                require(
                        "arm64".equals(abi)
                                && url.length() <= 512
                                && (url.equals(root + "tag/" + tag)
                                        || url.startsWith(TESTFLIGHT)
                                                && url.substring(TESTFLIGHT.length())
                                                        .matches("[a-zA-Z0-9]+")
                                        || url.startsWith(APP_STORE)
                                                && url.substring(APP_STORE.length())
                                                        .matches(
                                                                "(?:[a-zA-Z]{2}/)?app/(?:[a-zA-Z0-9_-]+/)?id[0-9]+")));
            } else {
                exact(file, "url", "size", "sha256");
                boolean win = platform.equals("windows");
                require(win ? abi.equals("x64") : abi.matches("arm64-v8a|armeabi-v7a"));
                positive(file, "size", win ? Integer.MAX_VALUE : UpdatePolicy.MAX_APK);
                require(text(file, "sha256").matches("[0-9a-f]{64}"));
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
                                        + (win ? ".zip" : ".apk")));
            }
        }
    }
}
