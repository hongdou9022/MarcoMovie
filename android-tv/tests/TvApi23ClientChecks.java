package com.cloud.movie.tv;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URL;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.ConnectionSpec;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** One cold JVM per revision and SDK. All TLS traffic stays on IPv4 loopback. */
public final class TvApi23ClientChecks {
    private static final String HOST = "library.ct109.test";
    private static final char[] PASS = "fixture-only".toCharArray();
    private static final int SDK = Integer.getInteger("fixture.sdk");
    private static final AtomicInteger scans = new AtomicInteger();
    private static final String[] SHARED = {"SYSTEM_CLIENT", "DOH_CLIENT", "PINNED_CLIENT"};

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    // Count the actual issuer reads, forwarding all validation and the full issuer list.
    private static void countScans(Field manager) throws Exception {
        X509TrustManager delegate = Cms.buildCompositeIsrgTrustManager();
        X509Certificate[] issuers = delegate.getAcceptedIssuers();
        check(issuers.length == 2, "isolated system store plus ISRG");
        StringBuilder digest = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(issuers[1].getEncoded())) {
            digest.append(String.format("%02x", b));
        }
        check(
                digest.toString()
                        .equals("96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6"),
                "ISRG Root X1");
        for (X509Certificate issuer : issuers) {
            delegate.checkServerTrusted(new X509Certificate[] {issuer}, "RSA");
        }
        manager.set(
                null,
                new X509TrustManager() {
                    public X509Certificate[] getAcceptedIssuers() {
                        check(!Thread.holdsLock(Cms.class), "issuer lookup under Cms lock");
                        scans.incrementAndGet();
                        return delegate.getAcceptedIssuers();
                    }

                    public void checkServerTrusted(X509Certificate[] chain, String type)
                            throws CertificateException {
                        delegate.checkServerTrusted(chain, type);
                    }

                    public void checkClientTrusted(X509Certificate[] chain, String type)
                            throws CertificateException {
                        delegate.checkClientTrusted(chain, type);
                    }
                });
    }

    private static OkHttpClient[] race(String url) throws Exception {
        OkHttpClient[] clients = new OkHttpClient[5];
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CyclicBarrier start = new CyclicBarrier(3);
        try {
            Future<String> catalog =
                    pool.submit(
                            () -> {
                                start.await(5, TimeUnit.SECONDS);
                                return new RequestScope()
                                        .call(
                                                () -> {
                                                    RequestScope.configureSearchBudget(
                                                            HomeScreen.LIBRARY_HOME_BUDGET_MS,
                                                            true);
                                                    return Cms.fetch(url, null);
                                                });
                            });
            Future<OkHttpClient> art =
                    pool.submit(
                            () -> {
                                start.await(5, TimeUnit.SECONDS);
                                return TvArtworkHttp.client();
                            });
            Future<OkHttpClient> tmdb =
                    pool.submit(
                            () -> {
                                start.await(5, TimeUnit.SECONDS);
                                return TvTmdbArtworkClient.getTmdbOkHttpClient();
                            });
            check("ok".equals(catalog.get(15, TimeUnit.SECONDS)), "HTTP catalog");
            clients[3] = art.get(5, TimeUnit.SECONDS);
            clients[4] = tmdb.get(5, TimeUnit.SECONDS);
            Class<?> shared = Class.forName(TvDualStackHttp.class.getName() + "$SharedClients");
            for (int i = 0; i < SHARED.length; i++) {
                clients[i] = (OkHttpClient) field(shared, SHARED[i]).get(null);
            }
            return clients;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void checkSettings(OkHttpClient[] clients, boolean reuse) throws Exception {
        List<ConnectionSpec> specs =
                Arrays.asList(
                        ConnectionSpec.MODERN_TLS,
                        ConnectionSpec.COMPATIBLE_TLS,
                        ConnectionSpec.CLEARTEXT);
        Object proxy = field(TvDualStackHttp.class, "DYNAMIC_PROXY_SELECTOR").get(null);
        for (int i = 0; i < clients.length; i++) {
            OkHttpClient c = clients[i];
            boolean art = i == 3, tmdb = i == 4;
            check(
                    c.proxy() == null
                            && c.proxySelector() == proxy
                            && c.connectionSpecs().equals(specs)
                            && c.fastFallback()
                            && c.retryOnConnectionFailure(),
                    "transport " + i);
            check((c.dns() == TvDualStackHttp.dualStackSystemDns()) == !tmdb, "DNS " + i);
            check(
                    c.followRedirects() == (art || tmdb) && c.followSslRedirects() == (art || tmdb),
                    "redirects " + i);
            check(
                    c.connectTimeoutMillis() == (art ? 2200 : tmdb ? 3200 : 6500)
                            && c.readTimeoutMillis() == (art ? 2800 : tmdb ? 4200 : 11000)
                            && c.writeTimeoutMillis() == (art ? 10000 : tmdb ? 3200 : 11000)
                            && c.callTimeoutMillis() == (art ? 4000 : 0),
                    "timeouts " + i);
            check(
                    c.dispatcher().getMaxRequests() == (tmdb ? 16 : 48)
                            && c.dispatcher().getMaxRequestsPerHost() == (tmdb ? 8 : 12),
                    "limits " + i);
            if (SDK == 23) {
                check(
                        c.sslSocketFactory() == Cms.getApi23CompositeSocketFactory()
                                && c.x509TrustManager() == Cms.buildCompositeIsrgTrustManager(),
                        "trust " + i);
            }
            for (int j = 0; j < i; j++) {
                OkHttpClient other = clients[j];
                check(
                        c.connectionPool() != other.connectionPool()
                                && c.getRouteDatabase$okhttp() != other.getRouteDatabase$okhttp(),
                        "route isolation");
                check((c.dispatcher() == other.dispatcher()) == (i < 3), "dispatcher isolation");
                check(
                        (c.certificateChainCleaner() == other.certificateChainCleaner()) == reuse,
                        "certificate index reuse");
            }
        }
    }

    private static OkHttpClient[] checkHttp(int expected) throws Exception {
        check(HomeScreen.LIBRARY_HOME_BUDGET_MS == 14_000L, "home budget");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    exchange.sendResponseHeaders(200, 2);
                    exchange.getResponseBody().write(new byte[] {'o', 'k'});
                    exchange.close();
                });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            OkHttpClient[] clients = race(url);
            check(scans.get() == expected, "cold scans=" + scans.get() + ", expected=" + expected);
            check(Arrays.equals(clients, race(url)), "warm client reuse");
            check("ok".equals(Cms.fetch(url, null)), "third HTTP fetch");
            return clients;
        } finally {
            server.stop(0);
        }
    }

    private static KeyStore store(String path) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (FileInputStream stream = new FileInputStream(path)) {
            store.load(stream, PASS);
        }
        return store;
    }

    private static HttpsServer server(KeyStore keys, InetAddress ip) throws Exception {
        KeyManagerFactory km =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, PASS);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress(ip, 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext(
                "/",
                exchange -> {
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                });
        server.start();
        return server;
    }

    private static void request(OkHttpClient client, URL url, Class<? extends IOException> failure)
            throws Exception {
        try (Response r = client.newCall(new Request.Builder().url(url).build()).execute()) {
            check(failure == null && r.code() == 204, "unexpected HTTP success/status " + url);
        } catch (IOException e) {
            if (failure == null || !failure.isInstance(e)) throw e;
        }
    }

    private static int adapter(URL url) throws Exception {
        HttpURLConnection c = TvDualStackHttp.openConnection(url, null, false, true);
        try {
            return c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }

    private static void checkTls(OkHttpClient[] clients, String trusted, String other)
            throws Exception {
        InetAddress ip = InetAddress.getByName("127.0.0.1");
        TvDualStackHttp.setSystemDnsForTest(host -> Collections.singletonList(ip));
        KeyStore second = store(other);
        HttpsServer a = server(store(trusted), ip);
        HttpsServer b = server(second, ip);
        try {
            URL good = new URL("https", HOST, a.getAddress().getPort(), "/");
            URL mismatch = new URL("https", "wrong.ct109.test", a.getAddress().getPort(), "/");
            URL untrusted = new URL("https", HOST, b.getAddress().getPort(), "/");
            for (OkHttpClient c : clients) {
                request(c, good, null);
                request(c, mismatch, SSLPeerUnverifiedException.class);
                request(c, untrusted, SSLHandshakeException.class);
            }
            check(adapter(good) == 204, "adapter system trust");
            TrustManagerFactory tm =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tm.init(second);
            SSLContext override = SSLContext.getInstance("TLS");
            override.init(null, tm.getTrustManagers(), null);
            TvDualStackHttp.setTestTrustConfig(
                    override.getSocketFactory(), (X509TrustManager) tm.getTrustManagers()[0]);
            check(adapter(untrusted) == 204, "adapter test override");
            for (OkHttpClient c : clients) request(c, untrusted, SSLHandshakeException.class);
            TvDualStackHttp.setTestTrustConfig(null, null);
            try {
                adapter(untrusted);
                throw new AssertionError("adapter retained test trust");
            } catch (SSLHandshakeException expected) {
                check(adapter(good) == 204, "adapter trust restored");
            }
        } finally {
            TvDualStackHttp.setTestTrustConfig(null, null);
            TvDualStackHttp.setSystemDnsForTest(null);
            a.stop(0);
            b.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        ProxySelector.setDefault(null);
        Field manager = field(Cms.class, "compositeIsrgTrustManager");
        check(
                manager.get(null) == null && Cms.getApi23CompositeSocketFactory() == null,
                "lazy TLS");
        if (SDK == 23) countScans(manager);
        boolean reuse = SDK == 23 && args[0].equals("current");
        int expected = SDK == 23 ? (reuse ? 1 : 5) : 0;
        OkHttpClient[] clients = checkHttp(expected);
        checkSettings(clients, reuse);
        // JSSE also queries issuers during TLS handshakes, independently of OkHttp setup.
        int setupScans = scans.get();
        check(setupScans == expected, "extra scans through HTTP=" + setupScans);
        checkTls(clients, args[1], args[2]);
        if (SDK >= 24)
            check(
                    manager.get(null) == null && Cms.getApi23CompositeSocketFactory() == null,
                    "unexpected compatibility trust");
        System.out.println(
                "PASS "
                        + args[0]
                        + " SDK "
                        + SDK
                        + " composite setup scans="
                        + setupScans
                        + " clients=5 pools=5 dispatchers=3 TLS and test override isolation");
    }
}
