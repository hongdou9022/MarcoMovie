package com.cloud.movie.tv;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;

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
        source.url = args[0] + "unfinished";
        try {
            LiveCatalog.load(source);
            throw new AssertionError("TV accepted a partial chunked response");
        } catch (IOException error) {
            if (!LiveCatalog.loadFailure(error).contains("不完整")) throw error;
        }
        source.url += "-recover";
        LiveCatalog.Catalog retried = LiveCatalog.load(source);
        if (retried.channelCount() != 2
                || !retried.groups.get(0).channels.get(1).name.equals("Two"))
            throw new AssertionError("invalid TV retry after missing terminal chunk");
        System.out.println("PASS 2 TV chunk framing checks");
        statusBudget();
    }

    // Exercise the TV URLConnection boundary in the dependency-minimal JVM. The full
    // TV controller suite separately tests the actual OkHttp adapter on loopback.
    private static final class Attempt extends HttpURLConnection {
        static int count;
        final boolean direct;

        Attempt(URL url, boolean direct) {
            super(url);
            this.direct = direct;
        }

        @Override
        public void connect() {}

        @Override
        public void disconnect() {}

        @Override
        public boolean usingProxy() {
            return !direct;
        }

        @Override
        public String getHeaderField(String key) {
            return null;
        }

        @Override
        public int getResponseCode() throws IOException {
            if (++count > 2) throw new AssertionError("proxy and EOF retries stacked");
            switch (url.getPath()) {
                case "/proxy":
                    if (!direct) return 502;
                    throw new SocketException("Connection reset");
                case "/certificate":
                    throw new javax.net.ssl.SSLException("fixture", new EOFException());
                case "/success":
                    if (count == 2 && "identity".equals(getRequestProperty("Accept-Encoding")))
                        return 200;
                    break;
                case "/switch":
                    RequestScope.current().cancel();
                    break;
                case "/slow":
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                    }
                    break;
                default:
                    break;
            }
            throw new IOException("opaque", new EOFException("private"));
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(
                    "Station,ok.ts\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static void statusBudget() throws Exception {
        ProxySelector previous = ProxySelector.getDefault();
        ProxySelector.setDefault(
                new ProxySelector() {
                    public java.util.List<Proxy> select(URI uri) {
                        return java.util.Collections.singletonList(
                                new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 1)));
                    }

                    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {}
                });
        URL.setURLStreamHandlerFactory(
                scheme ->
                        scheme.equals("http")
                                ? new URLStreamHandler() {
                                    protected URLConnection openConnection(URL u) {
                                        return new Attempt(u, false);
                                    }

                                    protected URLConnection openConnection(URL u, Proxy p) {
                                        return new Attempt(u, p == Proxy.NO_PROXY);
                                    }
                                }
                                : null);
        try {
            for (String path :
                    new String[] {"success", "fail", "proxy", "certificate", "switch", "slow"}) {
                Attempt.count = 0;
                LiveCatalog.Source choice = new LiveCatalog.Source();
                choice.url =
                        "http://"
                                + (path.equals("proxy") ? "fixture.invalid" : "localhost")
                                + "/"
                                + path;
                choice.timeoutMs = path.equals("slow") ? 50 : 3000;
                try {
                    LiveCatalog.Catalog result =
                            new RequestScope().call(() -> LiveCatalog.load(choice));
                    if (!path.equals("success") || result.channelCount() != 1 || Attempt.count != 2)
                        throw new AssertionError(path);
                } catch (IOException failure) {
                    if (path.equals("success")) throw failure;
                    if (path.equals("fail") || path.equals("proxy")) {
                        if (Attempt.count != 2
                                || !(failure instanceof LiveCatalog.NoResponse)
                                || !LiveCatalog.loadFailure(failure).contains("响应前")
                                || failure.getCause() == null) throw new AssertionError(path);
                    } else if (Attempt.count != 1
                            || (path.equals("switch")
                                    && !(failure instanceof InterruptedIOException))
                            || (path.equals("slow") && !(failure instanceof SocketTimeoutException))
                            || (path.equals("certificate")
                                    && !(failure instanceof javax.net.ssl.SSLException)))
                        throw new AssertionError(path);
                }
            }
            System.out.println(
                    "PASS 6 TV wrapped status EOF, proxy, TLS, switch and timeout checks");
        } finally {
            ProxySelector.setDefault(previous);
        }
    }
}
