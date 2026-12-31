// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.CookieJar;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Public, unauthenticated GETs. The DNS filter supplies the addresses used by the socket itself. */
final class TvUpdateTransport {
    private static final class Client {
        static final OkHttpClient INSTANCE =
                TvDualStackHttp.newClientBuilder(
                                new Dispatcher(),
                                host -> publicAnswers(InetAddress.getAllByName(host)),
                                new ConnectionPool(0, 1, TimeUnit.SECONDS))
                        .proxy(Proxy.NO_PROXY)
                        .cookieJar(CookieJar.NO_COOKIES)
                        .authenticator(Authenticator.NONE)
                        .proxyAuthenticator(Authenticator.NONE)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .connectTimeout(8, TimeUnit.SECONDS)
                        .readTimeout(20, TimeUnit.SECONDS)
                        .build();
    }

    static List<InetAddress> publicAnswers(InetAddress[] addresses) throws UnknownHostException {
        if (addresses.length == 0) throw new UnknownHostException();
        for (InetAddress a : addresses) {
            if (a.isAnyLocalAddress()
                    || a.isLoopbackAddress()
                    || a.isLinkLocalAddress()
                    || a.isSiteLocalAddress()
                    || a.isMulticastAddress()) throw new UnknownHostException();
            byte[] bytes = a.getAddress();
            int first = bytes[0] & 255, second = bytes[1] & 255, third = bytes[2] & 255;
            if (bytes.length == 4) {
                if (first == 0
                        || first >= 224
                        || first == 100 && second >= 64 && second <= 127
                        || first == 192
                                && (second == 0 && (third == 0 || third == 2)
                                        || second == 88 && third == 99)
                        || first == 198
                                && (second == 18 || second == 19 || second == 51 && third == 100)
                        || first == 203 && second == 0 && third == 113)
                    throw new UnknownHostException();
            } else if (bytes.length != 16
                    || (first & 224) != 32
                    || first == 63 && second == 255 && third < 16
                    || first == 32
                            && (second == 2
                                    || second == 1
                                            && (third <= 1
                                                    || third == 13 && (bytes[3] & 255) == 184))) {
                throw new UnknownHostException();
            }
        }
        return Arrays.asList(addresses);
    }

    static boolean redirect(String next) {
        try {
            URI u = new URI(next);
            return "https".equals(u.getScheme())
                    && u.getRawAuthority() != null
                    && ("release-assets.githubusercontent.com".equals(u.getRawAuthority())
                            || "objects.githubusercontent.com".equals(u.getRawAuthority()))
                    && u.getRawPath().startsWith("/")
                    && !u.getRawPath().contains("%")
                    && u.getRawFragment() == null
                    && u.normalize().equals(u);
        } catch (Exception invalid) {
            return false;
        }
    }

    // The initial URL is either a fixed legacy feed or a release route already checked by policy.
    static HttpURLConnection open(String address, long offset) throws Exception {
        int origin = address.indexOf("https://github.com/");
        if (origin < 0) {
            if (!UpdatePolicy.feeds("stable", false)[0].equals(address)
                    && !UpdatePolicy.feeds("preview", false)[0].equals(address))
                throw new IOException("update feed origin");
        } else if (origin > 0 && !TvUpdateManifest.proxy(address.substring(0, origin))) {
            throw new IOException("update proxy origin");
        }
        for (int hop = 0; hop < 6; hop++) {
            Request.Builder builder =
                    new Request.Builder()
                            .url(address)
                            .header("User-Agent", "MarcoMovie-Updater")
                            .header("Accept-Encoding", "identity");
            if (offset > 0) builder.header("Range", "bytes=" + offset + "-");
            Call call = Client.INSTANCE.newCall(builder.build());
            Response response = call.execute();
            if (response.isRedirect()) {
                String next = response.header("Location");
                response.close();
                if (next == null || !redirect(next)) throw new IOException("update redirect");
                address = next;
                continue;
            }
            if (response.code() != 200
                    && !(offset > 0 && (response.code() == 206 || response.code() == 416))) {
                response.close();
                throw new IOException("HTTP " + response.code());
            }
            return new HttpURLConnection(response.request().url().url()) {
                public void connect() {}

                public boolean usingProxy() {
                    return false;
                }

                public void disconnect() {
                    call.cancel();
                    response.close();
                }

                public int getResponseCode() {
                    return response.code();
                }

                public String getHeaderField(String name) {
                    return response.header(name);
                }

                public InputStream getInputStream() throws IOException {
                    if (response.body() == null) throw new IOException("empty response");
                    return response.body().byteStream();
                }
            };
        }
        throw new IOException("update redirect limit");
    }
}
