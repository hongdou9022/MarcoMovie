package com.cloud.movie;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;

/** Mobile URLConnection fixture. HTTP is in memory. Only TLS uses a loopback socket. */
public final class MobileResolverChecks {
    private static final AtomicInteger lookups = new AtomicInteger();
    private static final AtomicInteger direct = new AtomicInteger();
    private static final AtomicInteger writes = new AtomicInteger();
    private static final AtomicInteger pinned = new AtomicInteger();
    private static final List<String> failures = new ArrayList<>();
    private static int checks;
    private static volatile CountDownLatch started;
    private static volatile CountDownLatch closed;
    private static volatile int fallbackTimeout;

    private static void check(boolean ok, String description) {
        checks++;
        if (!ok) failures.add(description);
    }

    private static final class Fixture extends HttpURLConnection {
        private final boolean resolver;
        private final boolean ip;
        private final CountDownLatch disconnected = new CountDownLatch(1);
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();

        Fixture(URL url) {
            super(url);
            resolver = url.getPath().equals("/dns-query");
            ip = url.getHost().equals("127.0.0.1");
        }

        public void connect() {}

        public boolean usingProxy() {
            return false;
        }

        public void disconnect() {
            disconnected.countDown();
        }

        public OutputStream getOutputStream() {
            return output;
        }

        public int getResponseCode() throws IOException {
            if (resolver) {
                lookups.incrementAndGet();
                if (!ip) throw new AssertionError("non-fixture resolver");
                if (url.getPort() == 2) {
                    started.countDown();
                    // A blocked socket need not react to Thread.interrupt().
                    long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1100);
                    while (disconnected.getCount() > 0 && System.nanoTime() < until) {
                        try {
                            disconnected.await(20, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException ignored) {
                        }
                    }
                    if (disconnected.getCount() == 0) closed.countDown();
                }
                return 200;
            }
            if (url.getPath().endsWith("/proxy-post")) {
                if ("q=1".equals(output.toString("UTF-8"))) writes.incrementAndGet();
                throw new SocketTimeoutException("proxy read after write");
            }
            if (ip) {
                pinned.incrementAndGet();
                fallbackTimeout = getConnectTimeout();
                if (!"q=1".equals(url.getQuery())
                        || !"fixture".equals(getRequestProperty("X-Case")))
                    throw new IOException("request lost query or header");
                return 200;
            }
            direct.incrementAndGet();
            if (url.getPath().equals("/post")) {
                if ("q=1".equals(output.toString("UTF-8"))) writes.incrementAndGet();
                throw new SocketTimeoutException("read after write");
            }
            if (url.getPath().equals("/v6")) throw new NoRouteToHostException("IPv6 unreachable");
            if (url.getPath().equals("/timeout")) throw new SocketTimeoutException("connect");
            if (url.getPath().equals("/local")) throw new UnknownHostException("no LAN answer");
            return 200;
        }

        public String getContentType() {
            return resolver ? "application/dns-json" : "text/plain";
        }

        public InputStream getInputStream() throws IOException {
            String reply = resolver ? "{\"Answer\":[{\"type\":1,\"data\":\"127.0.0.1\"}]}" : "ok";
            return new ByteArrayInputStream(reply.getBytes("UTF-8"));
        }
    }

    private static void endpoint(int port) {
        Cms.setDohEndpointsForTest("http://127.0.0.1:" + port + "/dns-query");
        lookups.set(0);
        direct.set(0);
        pinned.set(0);
    }

    private static void routing() throws Exception {
        endpoint(1);
        for (String name :
                Arrays.asList(
                        "x",
                        "tv.local.",
                        "a.localhost.",
                        "BOX.LaN",
                        "home.arpa",
                        "nas.home.arpa.",
                        "pc.localdomain",
                        "nas\u3002local",
                        "127.0.0.1",
                        "127.0.0.1.",
                        "[::1]")) {
            check(Cms.resolveViaDoh(name).isEmpty(), "LAN or literal leaked " + name);
        }
        try {
            Cms.fetch("http://x/local", null);
            check(false, "unresolved LAN name recovered through fixture");
        } catch (UnknownHostException expected) {
            check(direct.get() == 1, "LAN system attempt count");
        }
        check(lookups.get() == 0, "LAN queries=" + lookups);
        endpoint(1);
        check(
                "ok".equals(Cms.fetch("http://mobile.test/ok", null))
                        && direct.get() == 1
                        && lookups.get() == 0,
                "system success used fallback");

        for (String path : Arrays.asList("/v6", "/timeout")) {
            endpoint(1);
            RequestScope scope = new RequestScope();
            scope.configureSearchBudget(3000);
            String body =
                    scope.call(
                            () ->
                                    Cms.fetch(
                                            "http://mobile.test" + path + "?q=1",
                                            Collections.singletonMap("X-Case", "fixture")));
            check(
                    body.equals("ok")
                            && direct.get() == 1
                            && lookups.get() == 1
                            && pinned.get() == 1,
                    path + " direct=" + direct + " lookup=" + lookups + " pinned=" + pinned);
            check(
                    fallbackTimeout > 0 && fallbackTimeout <= 3000,
                    "fallback timeout=" + fallbackTimeout);
            check(
                    scope.connections.isEmpty() && scope.cancelListeners.isEmpty(),
                    "connections retained");
        }
        endpoint(1);
        try {
            Cms.fetch("http://mobile.test/post", null, Collections.singletonMap("q", "1"));
            check(false, "lost POST failure");
        } catch (SocketTimeoutException expected) {
            check(writes.get() == 1 && lookups.get() == 0, "replayed POST");
        }
        writes.set(0);
        try {
            Cms.fetch(
                    "http://127.0.0.1:1/p/0/proxy/http://mobile.test/proxy-post",
                    null,
                    Collections.singletonMap("q", "1"));
            check(false, "lost local proxy read timeout");
        } catch (SocketTimeoutException expected) {
            check(writes.get() == 1 && lookups.get() == 0, "forwarded POST writes=" + writes);
        }
    }

    private static void deadlines() throws Exception {
        endpoint(2);
        started = new CountDownLatch(1);
        closed = new CountDownLatch(1);
        RequestScope budget = new RequestScope();
        budget.configureSearchBudget(160);
        long start = System.nanoTime();
        List<InetAddress> late = budget.call(() -> Cms.resolveViaDoh("slow.mobile.test"));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        check(started.getCount() == 0 && late.isEmpty() && elapsed < 650, "slow DNS ms=" + elapsed);
        check(closed.await(400, TimeUnit.MILLISECONDS), "budget did not close stalled resolver");
        System.out.println("Mobile resolver wait " + elapsed + " ms");
        int before = lookups.get();
        budget.deadlineNano = System.nanoTime() - 1;
        check(
                budget.call(() -> Cms.resolveViaDoh("expired.mobile.test")).isEmpty()
                        && lookups.get() == before,
                "expired scope started lookup");

        endpoint(2);
        started = new CountDownLatch(1);
        closed = new CountDownLatch(1);
        RequestScope cancel = new RequestScope();
        FutureTask<List<InetAddress>> task =
                new FutureTask<>(() -> cancel.call(() -> Cms.resolveViaDoh("cancel.mobile.test")));
        new Thread(task).start();
        check(started.await(2, TimeUnit.SECONDS), "resolver never started");
        cancel.cancel();
        check(closed.await(500, TimeUnit.MILLISECONDS), "cancel did not disconnect");
        check(
                task.get(2, TimeUnit.SECONDS).isEmpty() && cancel.cancelListeners.isEmpty(),
                "cancel returned an answer or left a listener");
        endpoint(1);
        check(
                Cms.resolveViaDoh("fresh.mobile.test").size() == 1
                        && Cms.resolveViaDoh("fresh.mobile.test").size() == 1
                        && lookups.get() == 1,
                "healthy lookup or cache after timeout");
    }

    private static void certificate(String store) throws Exception {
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
        HttpsServer tls = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tls.setHttpsConfigurator(new HttpsConfigurator(server));
        tls.start();
        try {
            String url = "https://cert.mobile.test:" + tls.getAddress().getPort() + "/cert";
            for (int mode = 0; mode < 3; mode++) {
                endpoint(1);
                try {
                    if (mode == 0) Cms.fetch(url, null);
                    if (mode == 1) Cms.fetchImport(url);
                    if (mode == 2) Cms.openMediaConnection(url, null, "bytes=1-", 1000, 1000);
                    check(false, "untrusted certificate accepted");
                } catch (SSLHandshakeException expected) {
                    check(lookups.get() == 0, "TLS mode " + mode + " triggered DNS fallback");
                }
            }
        } finally {
            tls.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        ProxySelector.setDefault(null);
        URL.setURLStreamHandlerFactory(
                protocol ->
                        !"http".equals(protocol)
                                ? null
                                : new URLStreamHandler() {
                                    protected URLConnection openConnection(URL u) {
                                        return new Fixture(u);
                                    }

                                    protected URLConnection openConnection(URL u, Proxy p) {
                                        return new Fixture(u);
                                    }
                                });
        routing();
        deadlines();
        certificate(args[0]);
        if (!failures.isEmpty()) throw new AssertionError(failures);
        System.out.println("OK " + checks + " mobile resolver checks");
    }
}
