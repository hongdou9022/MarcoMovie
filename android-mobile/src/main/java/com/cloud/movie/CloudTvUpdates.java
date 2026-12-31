// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** The authenticated endpoint and the public APK transport have no shared request state. */
final class CloudTvUpdates implements UpdateManager.Website {
    private final CloudTvSession session;
    private final long generation;
    private final String owner;
    private volatile Call pending;

    static void attach(MainActivity a) {
        CloudTvSession s = CloudTvSession.get(a);
        UpdateManager manager = UpdateManager.get(a);
        Runnable bind =
                () -> {
                    CloudTvUpdates source = new CloudTvUpdates(s);
                    if (source.owner.isEmpty()
                            && !s.hasSiteHistory()
                            && !manager.prefs.getBoolean("joined", false)) return;
                    manager.prefs.edit().putBoolean("joined", true).apply();
                    manager.bind(source);
                };
        s.updateIdentityChanged = bind;
        bind.run();
    }

    CloudTvUpdates(CloudTvSession session) {
        this.session = session;
        generation = session.generation();
        owner = session.ownerAt(generation);
    }

    @Override
    public String owner() {
        return owner;
    }

    @Override
    public long generation() {
        return generation;
    }

    @Override
    public boolean active() {
        return !owner.isEmpty() && owner.equals(session.ownerAt(generation));
    }

    @Override
    public UpdateManager.Decision check(int build, String abi, int sdk, String channel)
            throws Exception {
        session.assertGeneration(generation);
        String kind = session.kind();
        if (!("android_phone".equals(kind) || "android_pad".equals(kind))
                || !abi.matches("arm64-v8a|armeabi-v7a")
                || !channel.matches("preview|stable")
                || build <= 0
                || build == Integer.MAX_VALUE
                || sdk < 1
                || sdk > 999) throw new IOException("invalid update device");
        String path =
                "/api/v2/me/updates?build="
                        + build
                        + "&abi="
                        + abi
                        + "&os="
                        + sdk
                        + "&channel="
                        + channel;
        CloudTvSession.Reply reply = session.call(generation, "GET", path, null, null, null);
        session.assertGeneration(generation);
        if (session.deviceId().isEmpty()) throw new IOException("unbound device");
        if (reply.status == 404)
            return new UpdateManager.Decision(UpdateManager.SITE_NOT_FOUND, null);
        if (reply.status != 200) throw new IOException("update service unavailable");
        JSONObject json = reply.json();
        int status;
        String state = json.optString("state");
        if ("available".equals(state)) {
            return new UpdateManager.Decision(
                    UpdateManager.CHECK_UPDATE_AVAILABLE,
                    CloudTvUpdateManifest.verify(
                            json, channel, build, abi, sdk, System.currentTimeMillis()));
        }
        if (json.length() != 1) throw new IOException("invalid update response");
        switch (state) {
            case "disabled":
                status = UpdateManager.CHECK_DISABLED;
                break;
            case "empty":
                status = UpdateManager.CHECK_EMPTY;
                break;
            case "current":
                status = UpdateManager.CHECK_UP_TO_DATE;
                break;
            case "incompatible":
                status = UpdateManager.CHECK_INCOMPATIBLE;
                break;
            case "unavailable":
                status = UpdateManager.CHECK_UNAVAILABLE;
                break;
            default:
                throw new IOException("invalid update state");
        }
        return new UpdateManager.Decision(status, null);
    }

    // OkHttp connects to these exact results. A preflight lookup followed by
    // URL.openConnection() would permit the second DNS answer to change.
    static boolean publicAddress(InetAddress ip) {
        if (ip.isAnyLocalAddress()
                || ip.isSiteLocalAddress()
                || ip.isLinkLocalAddress()
                || ip.isLoopbackAddress()
                || ip.isMulticastAddress()) return false;
        byte[] raw = ip.getAddress();
        int a = raw[0] & 255, b = raw[1] & 255, c = raw[2] & 255;
        if (raw.length == 4) {
            return a > 0
                    && a < 224
                    && !(a == 100 && b >= 64 && b < 128)
                    && !(a == 192 && ((b == 0 && (c == 0 || c == 2)) || (b == 88 && c == 99)))
                    && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                    && !(a == 203 && b == 0 && c == 113);
        }
        return raw.length == 16
                && (a & 0xe0) == 0x20
                && !(a == 0x20
                        && (b == 2 || (b == 1 && (c < 2 || (c == 13 && (raw[3] & 255) == 184)))))
                && !(a == 0x3f && b == 0xff && c < 16);
    }

    static List<InetAddress> publicDns(String host) throws UnknownHostException {
        List<InetAddress> addresses = Arrays.asList(InetAddress.getAllByName(host));
        for (InetAddress ip : addresses) if (!publicAddress(ip)) throw new UnknownHostException();
        return addresses;
    }

    private static final class Transport {
        static final OkHttpClient client =
                new OkHttpClient.Builder()
                        .proxy(Proxy.NO_PROXY)
                        .cookieJar(CookieJar.NO_COOKIES)
                        .dns(CloudTvUpdates::publicDns)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .retryOnConnectionFailure(false)
                        .connectTimeout(12, TimeUnit.SECONDS)
                        .readTimeout(45, TimeUnit.SECONDS)
                        .build();
    }

    static boolean redirect(String address, String original) {
        if (address == null || address.length() > 8192) return false;
        if (original.equals(address)) return true;
        try {
            URI uri = new URI(address);
            String authority = uri.getRawAuthority();
            return "https".equals(uri.getScheme())
                    && uri.getRawFragment() == null
                    && ("release-assets.githubusercontent.com".equals(authority)
                            || "objects.githubusercontent.com".equals(authority))
                    && uri.getRawPath().matches("/[A-Za-z0-9._~/-]+")
                    && !Arrays.asList(uri.getRawPath().split("/")).contains("..")
                    && uri.normalize().equals(uri);
        } catch (URISyntaxException invalid) {
            return false;
        }
    }

    @Override
    public void cancel() {
        Call call = pending;
        if (call != null) call.cancel();
    }

    @Override
    public void transfer(
            UpdateManager.Release r, String address, File part, UpdateManager.Progress progress)
            throws Exception {
        fetch(Transport.client, r, address, part, progress);
    }

    void fetch(
            OkHttpClient client,
            UpdateManager.Release r,
            String address,
            File part,
            UpdateManager.Progress progress)
            throws Exception {
        if (!Arrays.asList(r.downloads).contains(address)
                || (!address.equals(r.url)
                        && (!address.endsWith(r.url)
                                || !CloudTvUpdateManifest.proxy(
                                        address.substring(0, address.length() - r.url.length())))))
            throw new IOException("invalid route");
        for (int hop = 0; hop < 4; hop++) {
            Request req =
                    new Request.Builder()
                            .url(address)
                            .header("Accept-Encoding", "identity")
                            .header("User-Agent", "CloudTV-Updater")
                            .build();
            Call call = client.newCall(req);
            pending = call;
            try {
                progress.received(0);
                try (Response response = call.execute()) {
                    if (response.isRedirect()) {
                        if (response.headers("Location").size() != 1)
                            throw new IOException("ambiguous redirect");
                        address = response.header("Location");
                        if (!redirect(address, r.url))
                            throw new IOException("invalid update redirect");
                        continue;
                    }
                    if (response.code() != 200
                            || response.body() == null
                            || response.headers("Content-Length").size() > 1
                            || (response.header("Content-Length") != null
                                    && !Long.toString(r.size)
                                            .equals(response.header("Content-Length")))
                            || (response.body().contentLength() >= 0
                                    && response.body().contentLength() != r.size)
                            || response.header("Content-Range") != null
                            || !"identity"
                                    .equalsIgnoreCase(
                                            response.header("Content-Encoding", "identity"))
                            || response.header("Content-Type", "")
                                    .toLowerCase(Locale.ROOT)
                                    .contains("html"))
                        throw new IOException("invalid update transport");
                    try (InputStream in = response.body().byteStream();
                            OutputStream out = new FileOutputStream(part, false)) {
                        byte[] buffer = new byte[32768];
                        long count = 0;
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            if (count + n > r.size) throw new IOException("oversized update");
                            count += n;
                            progress.received(count);
                            out.write(buffer, 0, n);
                        }
                        if (count != r.size) throw new IOException("short update");
                    }
                    return;
                }
            } finally {
                pending = null;
            }
        }
        throw new IOException("too many update redirects");
    }
}
