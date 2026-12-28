package com.cloud.movie.tv;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;

/** Real TV OkHttp path with a private DNS delegate, loopback origins and resolver. */
public final class TvResolverChecks {
    private static final List<String> failures = new ArrayList<>();
    private static final AtomicInteger queries = new AtomicInteger();
    private static final AtomicInteger posts = new AtomicInteger();
    private static int checks;
    private static String origin;
    private static InetAddress loopback;

    private static void check(boolean ok, String description) {
        checks++;
        if (!ok) failures.add(description);
    }

    private static void reply(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes("UTF-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void systemAndFallback() throws Exception {
        for (String local :
                Arrays.asList(
                        "nas",
                        "tv.local.",
                        "a.localhost.",
                        "PC.LAN",
                        "home.arpa",
                        "box.home.arpa",
                        "pc.localdomain",
                        "tv\u3002LOCAL",
                        "127.0.0.1.",
                        "[::1]",
                        "192.0.2.1")) {
            check(Cms.resolveViaDoh(local).isEmpty(), "unexpected answer for " + local);
        }
        check(queries.get() == 0, "LAN/literal queries=" + queries);
        queries.set(0);
        AtomicInteger calls = new AtomicInteger();
        TvDualStackHttp.setSystemDnsForTest(
                host -> {
                    calls.incrementAndGet();
                    return Arrays.asList(InetAddress.getByName("::1"), loopback);
                });
        // Only v4 listens. Keep the original name on the successful request.
        check(
                "tv.test".equals(Cms.fetch(origin + "/name", null))
                        && queries.get() == 0
                        && calls.get() == 1,
                "IPv6-first resolution, IPv4 listener");
        check(
                Cms.orderDualStackAddresses(Collections.singletonList(InetAddress.getByName("::1")))
                                .get(0)
                        instanceof Inet6Address,
                "lost IPv6-only route");
        TvDualStackHttp.setSystemDnsForTest(
                host -> {
                    throw new UnknownHostException("isolated DNS");
                });
        try {
            Cms.fetch(origin.replace("tv.test", "nas") + "/name", null);
            check(false, "LAN name used fallback");
        } catch (UnknownHostException expected) {
            check(queries.get() == 0, "LAN query after system failure");
        }
        queries.set(0);
        TvDualStackHttp.evictAllPoolsForTest();
        String body =
                Cms.fetch(
                        origin + "/form",
                        Collections.singletonMap("X-F", "test"),
                        Collections.singletonMap("q", "1"));
        check(
                "POST q=1 test".equals(body) && posts.get() == 1 && queries.get() == 1,
                "pre-send DNS: " + body + ", posts=" + posts + ", queries=" + queries);
        TvDualStackHttp.setSystemDnsForTest(host -> Collections.singletonList(loopback));
        Cms.clearDohCacheForTest();
        queries.set(0);
        posts.set(0);
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, loopback)) {
            closedPort = probe.getLocalPort();
        }
        ProxySelector.setDefault(
                new ProxySelector() {
                    public List<Proxy> select(URI uri) {
                        return Collections.singletonList(
                                new Proxy(
                                        Proxy.Type.HTTP,
                                        new InetSocketAddress(loopback, closedPort)));
                    }

                    public void connectFailed(URI uri, SocketAddress address, IOException e) {}
                });
        try {
            body =
                    Cms.fetch(
                            origin + "/form",
                            Collections.singletonMap("X-F", "test"),
                            Collections.singletonMap("q", "4"));
            check(
                    "POST q=4 test".equals(body) && posts.get() == 1 && queries.get() == 0,
                    "proxy connection refused before POST");
        } finally {
            ProxySelector.setDefault(null);
        }
        posts.set(0);
        try {
            Cms.fetch(origin + "/reject", null, Collections.singletonMap("q", "2"));
            check(false, "lost rejection");
        } catch (Cms.HttpStatusException rejected) {
            check(
                    rejected.status == 403 && posts.get() == 1 && queries.get() == 0,
                    "POST rejection writes=" + posts + ", queries=" + queries);
        }
        posts.set(0);
        try {
            Cms.fetch(origin + "/busy", null, Collections.singletonMap("q", "3"));
            check(false, "lost 503");
        } catch (Cms.HttpStatusException busy) {
            check(busy.status == 503 && posts.get() == 1, "POST 503 writes=" + posts);
        }
        posts.set(0);
        check(
                "GET"
                                .equals(
                                        Cms.fetch(
                                                origin + "/redirect",
                                                null,
                                                Collections.singletonMap("q", "3")))
                        && posts.get() == 1,
                "302 POST to GET");
    }

    private static long millis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static void budgets(String resolver) throws Exception {
        Cms.setDohEndpointsForTest(resolver + "/slow");
        queries.set(0);
        RequestScope budget = new RequestScope();
        budget.call(
                () -> {
                    RequestScope.configureSearchBudget(160, true);
                    long start = System.nanoTime();
                    List<InetAddress> result = Cms.resolveViaDoh("slow.tv.test");
                    long elapsed = millis(start);
                    check(
                            result.isEmpty() && queries.get() == 1 && elapsed < 500,
                            "slow DoH ms=" + elapsed);
                    System.out.println("TV resolver wait " + elapsed + " ms");
                    budget.deadlineNanos = System.nanoTime() - 1;
                    check(
                            Cms.resolveViaDoh("expired.tv.test").isEmpty() && queries.get() == 1,
                            "expired scope started DoH");
                    return null;
                });
        Cms.setDohEndpointsForTest(resolver + "/resolve");
        queries.set(0);
        TvDualStackHttp.setSystemDnsForTest(
                host -> {
                    long begin = System.nanoTime();
                    while (millis(begin) < 1050) {
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    return Collections.singletonList(loopback);
                });
        RequestScope scope = new RequestScope();
        long start = System.nanoTime();
        try {
            scope.call(
                    () -> {
                        RequestScope.configureSearchBudget(180, true);
                        return Cms.fetch(origin.replace("tv.test", "slow.tv.test") + "/name", null);
                    });
            check(false, "late system answer reached origin");
        } catch (IOException expected) {
            check(queries.get() == 0, "late system fallback");
        }
        System.out.println("TV system DNS wait " + millis(start) + " ms");
        check(
                millis(start) < 650
                        && scope.connections.isEmpty()
                        && scope.cancelListeners.isEmpty(),
                "slow system ms=" + millis(start));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TvDualStackHttp.setSystemDnsForTest(
                host -> {
                    entered.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    return Collections.singletonList(loopback);
                });
        RequestScope cancel = new RequestScope();
        FutureTask<String> pending =
                new FutureTask<>(
                        () ->
                                cancel.call(
                                        () -> {
                                            RequestScope.configureSearchBudget(4000, true);
                                            return Cms.fetch(
                                                    origin.replace("tv.test", "cancel.tv.test")
                                                            + "/name",
                                                    null);
                                        }));
        new Thread(pending).start();
        try {
            check(entered.await(2, TimeUnit.SECONDS), "DNS not started");
            cancel.cancel();
            try {
                pending.get(750, TimeUnit.MILLISECONDS);
                check(false, "cancelled request returned normally");
            } catch (ExecutionException e) {
                check(
                        e.getCause() instanceof InterruptedIOException
                                && queries.get() == 0
                                && cancel.connections.isEmpty()
                                && cancel.cancelListeners.isEmpty(),
                        "cancelled DNS cleanup");
            } catch (TimeoutException e) {
                check(false, "cancelled DNS kept caller waiting");
            }
        } finally {
            release.countDown();
        }
        TvDualStackHttp.setSystemDnsForTest(host -> Collections.singletonList(loopback));
        check(Cms.fetch(origin + "/name", null).equals("tv.test"), "recovery after stall");
    }

    private static void tls(String store) throws Exception {
        KeyStore keys = KeyStore.getInstance("PKCS12");
        char[] pass = "fixture-only".toCharArray();
        try (InputStream in = new FileInputStream(store)) {
            keys.load(in, pass);
        }
        KeyManagerFactory km =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, pass);
        SSLContext server = SSLContext.getInstance("TLS");
        server.init(km.getKeyManagers(), null, null);
        HttpsServer tls = HttpsServer.create(new InetSocketAddress(loopback, 0), 0);
        tls.setHttpsConfigurator(new HttpsConfigurator(server));
        tls.createContext("/", ex -> reply(ex, 200, "valid"));
        tls.start();
        try {
            String url = "https://tv.test:" + tls.getAddress().getPort() + "/";
            Cms.clearDohCacheForTest();
            queries.set(0);
            try {
                Cms.fetch(url, null);
                check(false, "untrusted certificate accepted");
            } catch (SSLHandshakeException e) {
                check(
                        Cms.classifyNetworkFailure(e) == Cms.NetworkFailureKind.TLS_CERT_CHAIN
                                && queries.get() == 0,
                        "chain failure triggered fallback");
            }
            TrustManagerFactory trust =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(keys);
            SSLContext client = SSLContext.getInstance("TLS");
            client.init(null, trust.getTrustManagers(), null);
            TvDualStackHttp.setTestTrustConfig(
                    client.getSocketFactory(), (X509TrustManager) trust.getTrustManagers()[0]);
            check("valid".equals(Cms.fetch(url, null)), "valid certificate");
            queries.set(0);
            try {
                Cms.fetchImport(url.replace("tv.test", "wrong.tv.test"));
                check(false, "accepted wrong host");
            } catch (SSLPeerUnverifiedException expected) {
                check(queries.get() == 0, "hostname mismatch triggered fallback");
            }
        } finally {
            TvDualStackHttp.setTestTrustConfig(null, null);
            tls.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        ProxySelector.setDefault(null);
        loopback = InetAddress.getByName("127.0.0.1");
        HttpServer http = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
        ExecutorService workers = Executors.newCachedThreadPool();
        http.setExecutor(workers);
        http.createContext(
                "/name",
                ex -> reply(ex, 200, ex.getRequestHeaders().getFirst("Host").split(":")[0]));
        http.createContext(
                "/form",
                ex -> {
                    posts.incrementAndGet();
                    BufferedReader reader =
                            new BufferedReader(new InputStreamReader(ex.getRequestBody(), "UTF-8"));
                    reply(
                            ex,
                            200,
                            ex.getRequestMethod()
                                    + " "
                                    + reader.readLine()
                                    + " "
                                    + ex.getRequestHeaders().getFirst("X-F"));
                });
        http.createContext(
                "/reject",
                ex -> {
                    posts.incrementAndGet();
                    reply(ex, 403, "rejected");
                });
        http.createContext(
                "/busy",
                ex -> {
                    posts.incrementAndGet();
                    ex.getResponseHeaders().set("Retry-After", "0");
                    reply(ex, 503, "busy");
                });
        http.createContext(
                "/redirect",
                ex -> {
                    posts.incrementAndGet();
                    ex.getResponseHeaders().set("Location", "/method");
                    reply(ex, 302, "moved");
                });
        http.createContext("/method", ex -> reply(ex, 200, ex.getRequestMethod()));
        HttpHandler answer =
                ex -> {
                    queries.incrementAndGet();
                    if (ex.getRequestURI().getPath().equals("/slow")) {
                        try {
                            Thread.sleep(950);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    reply(ex, 200, "{\"Answer\":[{\"type\":1,\"data\":\"127.0.0.1\"}]}");
                };
        http.createContext("/resolve", answer);
        http.createContext("/slow", answer);
        http.start();
        try {
            origin = "http://tv.test:" + http.getAddress().getPort();
            String resolver = "http://127.0.0.1:" + http.getAddress().getPort();
            Cms.setDohEndpointsForTest(resolver + "/resolve");
            systemAndFallback();
            budgets(resolver);
            tls(args[0]);
        } finally {
            http.stop(0);
            workers.shutdownNow();
            TvDualStackHttp.setSystemDnsForTest(null);
        }
        if (!failures.isEmpty()) throw new AssertionError(failures);
        System.out.println("OK " + checks + " TV resolver checks");
    }
}

/** Deterministic connect timeout at the URLConnection seam, no OkHttp in this JVM. */
final class TvConnectTimeout {
    public static void main(String[] args) throws Exception {
        ProxySelector.setDefault(null);
        AtomicInteger attempts = new AtomicInteger();
        URL.setURLStreamHandlerFactory(
                protocol ->
                        !"http".equals(protocol)
                                ? null
                                : new URLStreamHandler() {
                                    protected URLConnection openConnection(URL u) {
                                        return new HttpURLConnection(u) {
                                            public void connect() {}

                                            public boolean usingProxy() {
                                                return false;
                                            }

                                            public void disconnect() {}

                                            public int getResponseCode() throws IOException {
                                                attempts.incrementAndGet();
                                                throw new SocketTimeoutException("connect");
                                            }
                                        };
                                    }
                                });
        try {
            new RequestScope()
                    .call(
                            () -> {
                                RequestScope.configureSearchBudget(900, true);
                                return Cms.fetch("http://timeout.tv.test/", null);
                            });
            throw new AssertionError("timeout lost");
        } catch (SocketTimeoutException expected) {
            if (attempts.get() != 1) throw new AssertionError("timeout attempts=" + attempts);
        }
        System.out.println("OK TV single timeout with insufficient fallback budget");
    }
}
