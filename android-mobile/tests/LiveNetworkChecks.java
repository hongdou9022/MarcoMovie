package com.cloud.movie;

import java.util.concurrent.*;
import java.io.*;
import java.net.*;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/** Real HTTP checks for source switching and credential handling on redirects. */
public final class LiveNetworkChecks {
    public static void main(String[] args) throws Exception {
        LiveCatalog.Source source = new LiveCatalog.Source();
        source.url = args[0] + "cross";
        source.headers.put("authorization", "test-auth");
        source.headers.put("cOoKiE", "test-cookie");
        LiveCatalog.Catalog cross = LiveCatalog.load(source);
        if (cross.channelCount() != 1) throw new AssertionError("redirect");
        for (String name : cross.groups.get(0).channels.get(0).streams.get(0).headers.keySet()) {
            if (name.equalsIgnoreCase("Authorization") || name.equalsIgnoreCase("Cookie"))
                throw new AssertionError("removed credentials restored into redirected stream");
        }
        if (!source.headers.containsKey("authorization") || !source.headers.containsKey("cOoKiE"))
            throw new AssertionError("loading mutated source credentials");
        System.out.println("PASS cross-origin redirect removes mixed-case credentials");
        System.out.println(
                "PASS redirected stream does not restore credentials removed from request");
        source.url = args[0] + "list.php";
        LiveCatalog.Catalog utf16 = LiveCatalog.load(source);
        LiveCatalog.Channel channel = utf16.groups.get(0).channels.get(0);
        if (!channel.name.equals("中文频道")
                || !channel.streams.get(0).url.equals(args[0] + "media/video.m3u8"))
            throw new AssertionError("PHP UTF16 playlist or relative stream decode failed");
        System.out.println("PASS PHP endpoint with UTF16 BOM playlist and relative media");
        if (!channel.streams.get(0).headers.equals(source.headers))
            throw new AssertionError("same-origin playlist lost credentials");
        System.out.println("PASS same-origin stream retains explicit source credentials");
        String url = args[0] + "list.php?token=+/?value";
        for (String ext :
                new String[] {
                    java.util.Base64.getEncoder().encodeToString(url.getBytes("UTF-8")),
                    java.util.Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(url.getBytes("UTF-8")),
                    java.net.URLEncoder.encode(url, "UTF-8")
                }) {
            for (String prefix : new String[] {"proxy://", "http://127.0.0.1:9978/proxy?"}) {
                LiveCatalog.Source wrapped = new LiveCatalog.Source();
                wrapped.url = prefix + "do=live&type=txt&ext=" + ext;
                wrapped.origin = args[0] + "config.json";
                wrapped.headers.put("Origin", "https://origin.test");
                LiveCatalog.Catalog loaded = LiveCatalog.load(wrapped);
                if (loaded.channelCount() != 1
                        || !loaded.origin.equals(url)
                        || !loaded.groups.get(0).channels.get(0).name.equals("中文频道"))
                    throw new AssertionError(
                            "wrapped catalogue did not load or changed literal plus");
                System.out.println(
                        "PASS encoded TVBox directory loads through production HTTP reader");
            }
        }
        LiveCatalog.Source relative = new LiveCatalog.Source();
        relative.url = "proxy://do=live&type=txt&ext=Li9saXN0LnBocA==";
        relative.origin = args[0] + "config.json";
        if (!LiveCatalog.load(relative).origin.equals(args[0] + "list.php"))
            throw new AssertionError("relative wrapped catalogue lost subscription origin");
        System.out.println("PASS relative directory resolves against subscription origin");
        source.url = args[0] + "slow";
        ExecutorService executor = Executors.newSingleThreadExecutor();
        RequestScope scope = new RequestScope();
        CountDownLatch done = new CountDownLatch(1);
        try {
            executor.submit(
                    () -> {
                        try {
                            scope.call(() -> LiveCatalog.load(source));
                        } catch (Exception expected) {
                        } finally {
                            done.countDown();
                        }
                    });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (scope.connections.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            if (scope.connections.isEmpty()) throw new AssertionError("socket not registered");
            scope.cancel();
            if (!done.await(3, TimeUnit.SECONDS))
                throw new AssertionError("cancel did not close request");
            System.out.println("PASS source switch closes in-flight live connection");
        } finally {
            executor.shutdownNow();
        }
        java.util.concurrent.atomic.AtomicInteger proxyHits =
                new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer badProxy =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        com.sun.net.httpserver.HttpServer upstreamOnAltLoopback =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        badProxy.createContext(
                "/",
                exchange -> {
                    proxyHits.incrementAndGet();
                    exchange.sendResponseHeaders(502, -1);
                    exchange.close();
                });
        upstreamOnAltLoopback.createContext(
                "/iptv.php",
                exchange -> {
                    byte[] body =
                            "#EXTM3U\n#EXTINF:-1,测试频道\nhttp://127.0.0.2/live.m3u8\n"
                                    .getBytes("UTF-8");
                    exchange.getResponseHeaders()
                            .set("Content-Type", "audio/x-mpegurl; charset=utf-8");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        badProxy.start();
        upstreamOnAltLoopback.start();
        java.net.ProxySelector origSelector = java.net.ProxySelector.getDefault();
        try {
            final java.net.Proxy proxy =
                    new java.net.Proxy(
                            java.net.Proxy.Type.HTTP,
                            new java.net.InetSocketAddress(
                                    "127.0.0.1", badProxy.getAddress().getPort()));
            java.net.ProxySelector.setDefault(
                    new java.net.ProxySelector() {
                        @Override
                        public java.util.List<java.net.Proxy> select(java.net.URI uri) {
                            return java.util.Collections.singletonList(proxy);
                        }

                        @Override
                        public void connectFailed(
                                java.net.URI uri,
                                java.net.SocketAddress sa,
                                java.io.IOException ioe) {}
                    });
            ProxyAddress.ensureLoopbackDirectProxySelector();
            LiveCatalog.Source localLoop = new LiveCatalog.Source();
            localLoop.url = args[0] + "list.php";
            if (LiveCatalog.load(localLoop).channelCount() != 1 || proxyHits.get() != 0)
                throw new AssertionError("127.0.0.1 live load must bypass system proxy");
            System.out.println("PASS loopback live source bypasses system HTTP proxy");

            boolean altLoopbackReachable = false;
            try (java.net.Socket probe = new java.net.Socket()) {
                probe.connect(
                        new java.net.InetSocketAddress(
                                "127.0.0.2", upstreamOnAltLoopback.getAddress().getPort()),
                        500);
                altLoopbackReachable = true;
            } catch (java.io.IOException ignored) {
            }
            if (altLoopbackReachable) {
                LiveCatalog.Source proxiedUpstream = new LiveCatalog.Source();
                proxiedUpstream.url =
                        "http://127.0.0.2:"
                                + upstreamOnAltLoopback.getAddress().getPort()
                                + "/iptv.php";
                if (LiveCatalog.load(proxiedUpstream).channelCount() != 1 || proxyHits.get() != 1)
                    throw new AssertionError("upstream HTTP 502 from proxy must retry direct once");
                System.out.println(
                        "PASS upstream live source retries direct once after proxy HTTP 502");
            }
        } finally {
            java.net.ProxySelector.setDefault(origSelector);
            badProxy.stop(0);
            upstreamOnAltLoopback.stop(0);
        }
        source.url = args[0] + "chunk-cut";
        try {
            LiveCatalog.load(source);
            throw new AssertionError("missing final chunk accepted");
        } catch (IOException failure) {
            if (!LiveCatalog.loadFailure(failure).contains("不完整")) throw failure;
        }
        source.url = args[0] + "chunk-retry";
        LiveCatalog.Catalog recovered = LiveCatalog.load(source);
        if (recovered.channelCount() != 2
                || !"Fresh".equals(recovered.groups.get(0).channels.get(0).name))
            throw new AssertionError("chunked retry retained a prefix");
        System.out.println("PASS 2 mobile chunk framing checks");
        statusAndRetryBudget();
    }

    // Run last, in the isolated JVM. No real DNS or sockets for these status-line faults.
    private static void statusAndRetryBudget() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ProxySelector saved = ProxySelector.getDefault();
        ProxySelector.setDefault(
                new ProxySelector() {
                    public java.util.List<Proxy> select(URI uri) {
                        return Collections.singletonList(
                                new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 1)));
                    }

                    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {}
                });
        URL.setURLStreamHandlerFactory(
                protocol ->
                        !"http".equals(protocol)
                                ? null
                                : new URLStreamHandler() {
                                    protected URLConnection openConnection(URL u) {
                                        return openConnection(u, null);
                                    }

                                    protected URLConnection openConnection(URL u, Proxy proxy) {
                                        return new HttpURLConnection(u) {
                                            public void disconnect() {}

                                            public void connect() {}

                                            public boolean usingProxy() {
                                                return proxy == null;
                                            }

                                            public int getResponseCode() throws IOException {
                                                int n = calls.incrementAndGet();
                                                if (n > 2)
                                                    throw new AssertionError(
                                                            "stacked mobile retries");
                                                if (u.getPath().equals("/proxy")) {
                                                    if (n == 1 && usingProxy()) return 502;
                                                    if (proxy != Proxy.NO_PROXY)
                                                        throw new AssertionError(
                                                                "expected direct connection");
                                                    throw new SocketException("Connection reset");
                                                }
                                                if (u.getPath().equals("/tls"))
                                                    throw new javax.net.ssl.SSLException(
                                                            "fixture", new EOFException());
                                                if (u.getPath().equals("/cancel"))
                                                    RequestScope.current().cancel();
                                                if (u.getPath().equals("/deadline")) {
                                                    try {
                                                        Thread.sleep(100);
                                                    } catch (InterruptedException e) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                }
                                                if (n == 1 || !u.getPath().equals("/once"))
                                                    throw new IOException(
                                                            "opaque", new EOFException("private"));
                                                if (!"identity"
                                                        .equals(
                                                                getRequestProperty(
                                                                        "Accept-Encoding")))
                                                    throw new AssertionError(
                                                            "retry was not independent");
                                                return 200;
                                            }

                                            public InputStream getInputStream() {
                                                return new ByteArrayInputStream(
                                                        "ok,media.ts\n"
                                                                .getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8));
                                            }

                                            public String getHeaderField(String name) {
                                                return null;
                                            }
                                        };
                                    }
                                });
        try {
            for (String key :
                    new String[] {"once", "twice", "proxy", "tls", "cancel", "deadline"}) {
                calls.set(0);
                LiveCatalog.Source choice = new LiveCatalog.Source();
                choice.url = "http://fixture.invalid/" + key;
                if (key.equals("deadline")) choice.timeoutMs = 50;
                try {
                    LiveCatalog.Catalog list =
                            new RequestScope().call(() -> LiveCatalog.load(choice));
                    if (!key.equals("once") || calls.get() != 2 || list.channelCount() != 1)
                        throw new AssertionError("bad recovery " + key);
                } catch (IOException failure) {
                    if (key.equals("once")) throw failure;
                    if (key.equals("twice") || key.equals("proxy")) {
                        if (calls.get() != 2
                                || !LiveCatalog.loadFailure(failure).contains("响应前")
                                || failure.getCause() == null) throw new AssertionError(key);
                    } else if (calls.get() != 1
                            || (key.equals("tls")
                                    && !(failure instanceof javax.net.ssl.SSLException))
                            || (key.equals("cancel")
                                    && !(failure instanceof InterruptedIOException))
                            || (key.equals("deadline")
                                    && !(failure instanceof SocketTimeoutException)))
                        throw new AssertionError(key);
                }
            }
            System.out.println(
                    "PASS 6 mobile status, proxy, TLS, cancellation and deadline checks");
        } finally {
            ProxySelector.setDefault(saved);
        }
    }
}
