package com.cloud.movie.tv;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateExpiredException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.Dns;

/**
 * Real-socket behavioral regression suite for Android TV dual-stack HTTPS / DoH TLS SNI,
 * certificate chain &amp; hostname verification, IPv4-first + IPv6 fallback, DoH host isolation and
 * anti-recursion, cross-origin redirects, POST/Cookie semantics, proxy direct fallback,
 * {@link RequestScope} cancellation, and sanitized diagnostics.
 */
public final class TvDualStackTlsChecks {
    private static final String HOST_A = "edge.review.test";
    private static final String HOST_B = "second.review.test";
    private static final String HOST_WRONG = "wrong.review.test";
    private static int checks;

    private static SSLContext serverCtxA;
    private static SSLContext serverCtxB;
    private static SSLContext clientTrustAB;
    private static X509TrustManager clientTmAB;
    private static InetAddress v4Loopback;
    private static InetAddress v6Loopback;
    private static boolean v6LoopbackSupported;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    /** Exact TLS ClientHello server_name (SNI) wire parser matching Codex ReviewTls. */
    static String readClientHelloSni(InputStream input) throws Exception {
        DataInputStream d = new DataInputStream(input);
        if (d.readUnsignedByte() != 22) throw new IOException("not TLS record");
        d.readUnsignedShort(); // record version
        int recordLen = d.readUnsignedShort();
        byte[] record = new byte[recordLen];
        d.readFully(record);
        DataInputStream b = new DataInputStream(new ByteArrayInputStream(record));
        if (b.readUnsignedByte() != 1) throw new IOException("not ClientHello");
        b.skipBytes(3 + 2 + 32); // handshake len + client version + random
        b.skipBytes(b.readUnsignedByte()); // session id
        b.skipBytes(b.readUnsignedShort()); // cipher suites
        b.skipBytes(b.readUnsignedByte()); // compression methods
        if (b.available() < 2) return "none";
        int extTotal = b.readUnsignedShort();
        while (extTotal >= 4 && b.available() >= 4) {
            int type = b.readUnsignedShort();
            int len = b.readUnsignedShort();
            if (type == 0) {
                b.readUnsignedShort(); // server_name_list length
                int nameType = b.readUnsignedByte();
                int nameLen = b.readUnsignedShort();
                byte[] host = new byte[nameLen];
                b.readFully(host);
                if (nameType == 0) {
                    return new String(host, StandardCharsets.US_ASCII);
                }
                return "none";
            }
            b.skipBytes(len);
            extTotal -= 4 + len;
        }
        return "none";
    }

    private static SSLContext buildServerContext(String p12Path, char[] pass) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(p12Path)) {
            ks.load(in, pass);
        }
        KeyManagerFactory kmf =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pass);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static void initCryptoFixtures(String p12PathA, String p12PathB) throws Exception {
        char[] pass = "fixture-only".toCharArray();
        serverCtxA = buildServerContext(p12PathA, pass);
        serverCtxB = buildServerContext(p12PathB, pass);

        KeyStore ksA = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(p12PathA)) {
            ksA.load(in, pass);
        }
        KeyStore ksB = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(p12PathB)) {
            ksB.load(in, pass);
        }
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        trustStore.setCertificateEntry("certA", ksA.getCertificate("reviewa"));
        trustStore.setCertificateEntry("certB", ksB.getCertificate("reviewb"));

        TrustManagerFactory tmf =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                clientTmAB = (X509TrustManager) tm;
                break;
            }
        }
        clientTrustAB = SSLContext.getInstance("TLS");
        clientTrustAB.init(null, new TrustManager[] {clientTmAB}, null);

        v4Loopback = InetAddress.getByName("127.0.0.1");
        try {
            v6Loopback = InetAddress.getByName("::1");
            try (ServerSocket probe = new ServerSocket(0, 1, v6Loopback)) {
                v6LoopbackSupported = probe.getLocalPort() > 0;
            }
        } catch (Throwable ignored) {
            v6LoopbackSupported = false;
        }
    }

    private static String captureWireSni(InetAddress bindIp, ThrowingConsumer<Integer> clientAction)
            throws Exception {
        ServerSocket listener = new ServerSocket(0, 2, bindIp);
        listener.setSoTimeout(4000);
        int port = listener.getLocalPort();
        AtomicReference<String> seenSni = new AtomicReference<>("no-connection");
        Thread serverThread =
                new Thread(
                        () -> {
                            try (Socket s = listener.accept()) {
                                s.setSoTimeout(3000);
                                seenSni.set(readClientHelloSni(s.getInputStream()));
                            } catch (Exception e) {
                                seenSni.set("server-err:" + e.getClass().getSimpleName());
                            } finally {
                                try {
                                    listener.close();
                                } catch (Exception ignored) {
                                }
                            }
                        },
                        "tls-wire-sni");
        serverThread.setDaemon(true);
        serverThread.start();
        try {
            clientAction.accept(port);
        } catch (Error err) {
            throw err;
        } catch (Throwable ignored) {
            // Expected IOException/SSLHandshakeException because the wire sniffer closes right
            // after reading ClientHello.
        }
        serverThread.join(4500);
        return seenSni.get();
    }

    @FunctionalInterface
    private interface ThrowingConsumer<T> {
        void accept(T value) throws Exception;
    }

    private static final class CapturedHttpRequest {
        String requestLine = "";
        final Map<String, String> headers = new LinkedHashMap<>();
        String body = "";
    }

    private static CapturedHttpRequest readHttpRequest(Socket s) throws IOException {
        CapturedHttpRequest req = new CapturedHttpRequest();
        InputStream in = s.getInputStream();
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
        String first = reader.readLine();
        if (first == null) return req;
        req.requestLine = first;
        int contentLength = 0;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                req.headers.put(k, v);
                if ("content-length".equals(k)) {
                    try {
                        contentLength = Integer.parseInt(v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (contentLength > 0) {
            char[] buf = new char[contentLength];
            int off = 0;
            while (off < contentLength) {
                int r = reader.read(buf, off, contentLength - off);
                if (r < 0) break;
                off += r;
            }
            req.body = new String(buf, 0, off);
        }
        return req;
    }

    private static void writeHttpResponse(
            Socket s, int status, String extraHeaders, String body) throws IOException {
        byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" OK\r\n");
        sb.append("Connection: close\r\n");
        sb.append("Content-Length: ").append(payload.length).append("\r\n");
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            sb.append(extraHeaders);
        }
        sb.append("\r\n");
        OutputStream out = s.getOutputStream();
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        out.flush();
    }

    private static ServerSocket startMockDohServer(
            final Map<String, String> domainToIp, final List<String> seenQueries) throws Exception {
        ServerSocket mock = new ServerSocket(0, 8, v4Loopback);
        mock.setSoTimeout(8000);
        Thread t =
                new Thread(
                        () -> {
                            while (!mock.isClosed()) {
                                try (Socket s = mock.accept()) {
                                    s.setSoTimeout(3000);
                                    CapturedHttpRequest req = readHttpRequest(s);
                                    seenQueries.add(req.requestLine);
                                    String ip = "127.0.0.1";
                                    for (Map.Entry<String, String> e : domainToIp.entrySet()) {
                                        if (req.requestLine.contains("name=" + e.getKey())) {
                                            ip = e.getValue();
                                            break;
                                        }
                                    }
                                    String json =
                                            "{\"Status\":0,\"Answer\":[{\"type\":1,\"TTL\":60,\"data\":\""
                                                    + ip
                                                    + "\"}]}";
                                    writeHttpResponse(
                                            s,
                                            200,
                                            "Content-Type: application/dns-json\r\n",
                                            json);
                                } catch (Exception ignored) {
                                    if (mock.isClosed()) break;
                                }
                            }
                        },
                        "mock-doh-server");
        t.setDaemon(true);
        t.start();
        return mock;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("Expected two fixture p12 paths");
        }
        initCryptoFixtures(args[0], args[1]);
        try {
            testDualStackAddressOrdering();
            testWireSniAllPaths();
            testDefaultTrustRejectsSelfSignedAndHostnameValidation();
            // An extension can change the URLConnection default between playback and live TV.
            // Its fixture factory trusts our test issuer, but the app's own client must not.
            javax.net.ssl.SSLSocketFactory prior = HttpsURLConnection.getDefaultSSLSocketFactory();
            try {
                HttpsURLConnection.setDefaultSSLSocketFactory(clientTrustAB.getSocketFactory());
                testDefaultTrustRejectsSelfSignedAndHostnameValidation();
            } finally {
                HttpsURLConnection.setDefaultSSLSocketFactory(prior);
            }
            testDualStackIpv4PriorityAndIpv6Fallback();
            testDohHostScopingAndAntiRecursion();
            testCrossOriginRedirectHeaderStrippingAndSni();
            testPostRedirect307AndCookieJar();
            testProxyDirectFallbackWithSni();
            testRequestScopeCancellation();
            testLiveCatalogAndTmdbArtworkPaths();
            testApi23CompositeTrustAndPoolIsolation();
            testSanitizedDiagnosticsAndSourceControllerMessages();
            testStaticSecurityWiring();
        } finally {
            TvDualStackHttp.setTestTrustConfig(null, null);
            TvDualStackHttp.setSystemDnsForTest(null);
            Cms.setDohEndpointsForTest();
        }
        System.out.println("OK " + checks + " TV dual-stack HTTPS / DoH TLS SNI checks passed");
    }

    private static void testDualStackAddressOrdering() throws Exception {
        InetAddress v4a = InetAddress.getByName("198.51.100.1");
        InetAddress v4b = InetAddress.getByName("198.51.100.2");
        InetAddress v6a = InetAddress.getByName("2001:db8::1");
        InetAddress v6b = InetAddress.getByName("2001:db8::2");

        List<InetAddress> v6First = Cms.orderDualStackAddresses(Arrays.asList(v6a, v4a, v6b, v4b));
        check(
                v6First.equals(Arrays.asList(v4a, v4b, v6a, v6b)),
                "orderDualStackAddresses promotes IPv4 ahead of IPv6 while retaining all IPv6 fallbacks");

        List<InetAddress> v4First = Cms.orderDualStackAddresses(Arrays.asList(v4a, v6a));
        check(
                v4First.equals(Arrays.asList(v4a, v6a)),
                "orderDualStackAddresses preserves IPv4-first order and IPv6 fallback");

        List<InetAddress> v6Only = Cms.orderDualStackAddresses(Collections.singletonList(v6a));
        check(
                v6Only.equals(Collections.singletonList(v6a)),
                "orderDualStackAddresses preserves IPv6-only list intact");

        List<InetAddress> deduped = Cms.orderDualStackAddresses(Arrays.asList(v6a, v4a, v4a, v6a));
        check(
                deduped.equals(Arrays.asList(v4a, v6a)),
                "orderDualStackAddresses removes duplicate addresses without losing fallback");

        check(
                v4a.equals(Cms.pickPreferredIpv4IfIpv6First(new InetAddress[] {v6a, v4a}))
                        && Cms.pickPreferredIpv4IfIpv6First(new InetAddress[] {v4a, v6a}) == null
                        && Cms.pickPreferredIpv4IfIpv6First(new InetAddress[] {v6a}) == null,
                "legacy pickPreferredIpv4IfIpv6First helper retains exact dual-stack semantics");
    }

    private static void testWireSniAllPaths() throws Exception {
        TvDualStackHttp.setTestTrustConfig(null, null);

        // 1a. Dual-stack IPv6-first via Cms.openDualStackConnection / system DNS
        TvDualStackHttp.setSystemDnsForTest(
                host ->
                        HOST_A.equalsIgnoreCase(host)
                                ? (v6LoopbackSupported
                                        ? Arrays.asList(v6Loopback, v4Loopback)
                                        : Collections.singletonList(v4Loopback))
                                : Dns.SYSTEM.lookup(host));
        String sniDualStack =
                captureWireSni(
                        v4Loopback,
                        port -> {
                            URL u = new URL("https", HOST_A, port, "/dualstack");
                            HttpURLConnection c = Cms.openDualStackConnection(u, null, false, true);
                            c.setConnectTimeout(2000);
                            c.setReadTimeout(2000);
                            try {
                                c.getResponseCode();
                            } finally {
                                c.disconnect();
                            }
                        });
        check(
                HOST_A.equals(sniDualStack),
                "dual-stack IPv6-first connects via IPv4 and emits real TLS SNI=" + sniDualStack);
        TvDualStackHttp.setSystemDnsForTest(null);

        // 1b. Direct pinned IPv4 via Cms.openConnectionWithOverride
        String sniOverrideV4 =
                captureWireSni(
                        v4Loopback,
                        port -> {
                            URL u = new URL("https", HOST_A, port, "/override-v4");
                            HttpURLConnection c =
                                    Cms.openConnectionWithOverride(u, v4Loopback, true);
                            c.setConnectTimeout(2000);
                            c.setReadTimeout(2000);
                            try {
                                c.getResponseCode();
                            } finally {
                                c.disconnect();
                            }
                        });
        check(
                HOST_A.equals(sniOverrideV4),
                "Cms.openConnectionWithOverride(IPv4) preserves real TLS SNI=" + sniOverrideV4);

        // 1c. Direct pinned IPv6 via Cms.openConnectionWithOverride
        if (v6LoopbackSupported) {
            String sniOverrideV6 =
                    captureWireSni(
                            v6Loopback,
                            port -> {
                                URL u = new URL("https", HOST_A, port, "/override-v6");
                                HttpURLConnection c =
                                        Cms.openConnectionWithOverride(u, v6Loopback, true);
                                c.setConnectTimeout(2000);
                                c.setReadTimeout(2000);
                                try {
                                    c.getResponseCode();
                                } finally {
                                    c.disconnect();
                                }
                            });
            check(
                    HOST_A.equals(sniOverrideV6),
                    "Cms.openConnectionWithOverride(IPv6) preserves real TLS SNI=" + sniOverrideV6);
        }

        // 1d. Mock DoH -> Cms.fetchOnce(..., useDoh=true)
        List<String> dohQueries = Collections.synchronizedList(new java.util.ArrayList<>());
        try (ServerSocket mockDoh =
                startMockDohServer(Collections.singletonMap(HOST_A, "127.0.0.1"), dohQueries)) {
            Cms.setDohEndpointsForTest("http://127.0.0.1:" + mockDoh.getLocalPort() + "/resolve");
            Method fetchOnce =
                    Cms.class.getDeclaredMethod(
                            "fetchOnce",
                            URL.class,
                            Map.class,
                            byte[].class,
                            String.class,
                            boolean.class,
                            boolean.class);
            fetchOnce.setAccessible(true);
            String sniDoh =
                    captureWireSni(
                            v4Loopback,
                            port -> {
                                URL u = new URL("https", HOST_A, port, "/doh-sni");
                                fetchOnce.invoke(
                                        null,
                                        u,
                                        new HashMap<String, String>(),
                                        null,
                                        "review",
                                        false,
                                        true);
                            });
            boolean queriedA =
                    !dohQueries.isEmpty()
                            && dohQueries.get(0).contains("type=A")
                            && dohQueries.get(0).contains(HOST_A);
            check(
                    queriedA && HOST_A.equals(sniDoh),
                    "Cms.fetchOnce(useDoh=true) queries original domain A record and emits real TLS SNI="
                            + sniDoh);

            // 1e. TvTmdbArtworkClient.openDohConnection (poster/backdrop/logo DoH path!)
            String sniTmdbDoh =
                    captureWireSni(
                            v4Loopback,
                            port -> {
                                URL u = new URL("https", HOST_A, port, "/poster.jpg");
                                HttpURLConnection c =
                                        TvTmdbArtworkClient.openDohConnection(u, true, 2000, 2000);
                                try {
                                    c.getResponseCode();
                                } finally {
                                    c.disconnect();
                                }
                            });
            check(
                    HOST_A.equals(sniTmdbDoh),
                    "TvTmdbArtworkClient.openDohConnection preserves real TLS SNI=" + sniTmdbDoh);
        } finally {
            Cms.setDohEndpointsForTest();
        }
    }

    private static void testDefaultTrustRejectsSelfSignedAndHostnameValidation() throws Exception {
        // 2a. Default system trust MUST reject untrusted self-signed cert
        TvDualStackHttp.setTestTrustConfig(null, null);
        ServerSocket untrustedServer =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
        untrustedServer.setSoTimeout(4000);
        int untrustedPort = untrustedServer.getLocalPort();
        Thread tUntrusted =
                new Thread(
                        () -> {
                            try (Socket s = untrustedServer.accept()) {
                                s.setSoTimeout(3000);
                                readHttpRequest(s);
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    untrustedServer.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        tUntrusted.setDaemon(true);
        tUntrusted.start();

        Throwable defaultTrustErr = null;
        HttpURLConnection cUntrusted =
                Cms.openConnectionWithOverride(
                        new URL("https", HOST_A, untrustedPort, "/untrusted"), v4Loopback, true);
        cUntrusted.setConnectTimeout(2500);
        cUntrusted.setReadTimeout(2500);
        try {
            cUntrusted.getResponseCode();
        } catch (Throwable e) {
            defaultTrustErr = e;
        } finally {
            cUntrusted.disconnect();
        }
        tUntrusted.join(4000);
        check(
                defaultTrustErr instanceof SSLHandshakeException
                        && Cms.classifyNetworkFailure(defaultTrustErr)
                                == Cms.NetworkFailureKind.TLS_CERT_CHAIN,
                "default system trust rejects untrusted self-signed certificate as TLS_CERT_CHAIN");

        // 2b & 2c. With isolated fixture trust: matching domain succeeds (HTTP 200 + exact Host),
        // wrong domain MUST fail with SSLPeerUnverifiedException.
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        ServerSocket goodServer =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 4, v4Loopback);
        goodServer.setSoTimeout(4000);
        int goodPort = goodServer.getLocalPort();
        AtomicReference<String> seenHost = new AtomicReference<>("");
        Thread tGood =
                new Thread(
                        () -> {
                            for (int i = 0; i < 2; i++) {
                                try (Socket s = goodServer.accept()) {
                                    s.setSoTimeout(3000);
                                    CapturedHttpRequest req = readHttpRequest(s);
                                    if (!req.requestLine.isEmpty()) {
                                        seenHost.set(req.headers.getOrDefault("host", ""));
                                        writeHttpResponse(
                                                s,
                                                200,
                                                "Content-Type: application/json\r\n",
                                                "{\"ok\":true}");
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            try {
                                goodServer.close();
                            } catch (Exception ignored) {
                            }
                        });
        tGood.setDaemon(true);
        tGood.start();

        HttpURLConnection cMatch =
                Cms.openConnectionWithOverride(
                        new URL("https", HOST_A, goodPort, "/match"), v4Loopback, true);
        int matchCode;
        try {
            matchCode = cMatch.getResponseCode();
        } finally {
            cMatch.disconnect();
        }
        check(
                matchCode == 200 && (HOST_A + ":" + goodPort).equals(seenHost.get()),
                "matching domain succeeds with HTTP 200 and exact Host=" + seenHost.get());

        Throwable mismatchErr = null;
        HttpURLConnection cWrong =
                Cms.openConnectionWithOverride(
                        new URL("https", HOST_WRONG, goodPort, "/wrong"), v4Loopback, true);
        try {
            cWrong.getResponseCode();
        } catch (Throwable e) {
            mismatchErr = e;
        } finally {
            cWrong.disconnect();
        }
        tGood.join(4000);
        check(
                mismatchErr instanceof SSLPeerUnverifiedException
                        && Cms.classifyNetworkFailure(mismatchErr)
                                == Cms.NetworkFailureKind.TLS_HOSTNAME_MISMATCH,
                "mismatched domain is strictly rejected with SSLPeerUnverifiedException");
    }

    private static void testDualStackIpv4PriorityAndIpv6Fallback() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        if (!v6LoopbackSupported) {
            System.out.println("SKIP IPv6 loopback runtime fallback (host OS lacks ::1)");
            return;
        }

        // Bind TLS server ONLY on IPv6 ::1 (nothing listening on 127.0.0.1 at that port).
        // System DNS returns [127.0.0.1, ::1] -> OkHttp tries IPv4, gets ConnectException, and
        // MUST automatically fall back to IPv6 ::1 while sending SNI=edge.review.test!
        ServerSocket v6OnlyServer =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 4, v6Loopback);
        v6OnlyServer.setSoTimeout(5000);
        int v6Port = v6OnlyServer.getLocalPort();
        AtomicReference<String> seenHost = new AtomicReference<>("");
        Thread tV6 =
                new Thread(
                        () -> {
                            for (int i = 0; i < 2; i++) {
                                try (Socket s = v6OnlyServer.accept()) {
                                    s.setSoTimeout(3000);
                                    CapturedHttpRequest req = readHttpRequest(s);
                                    seenHost.set(req.headers.getOrDefault("host", ""));
                                    writeHttpResponse(s, 200, "", "{\"v6\":true}");
                                } catch (Exception ignored) {
                                }
                            }
                            try {
                                v6OnlyServer.close();
                            } catch (Exception ignored) {
                            }
                        });
        tV6.setDaemon(true);
        tV6.start();

        try {
            // Case 1: Dual-stack [::1, 127.0.0.1] where IPv4 refuses -> falls back to IPv6!
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Arrays.asList(v6Loopback, v4Loopback)
                                    : Dns.SYSTEM.lookup(host));
            TvDualStackHttp.evictAllPoolsForTest();
            String bodyFallback =
                    Cms.fetch("https://" + HOST_A + ":" + v6Port + "/fallback-v6", null);
            check(
                    "{\"v6\":true}".equals(bodyFallback)
                            && (HOST_A + ":" + v6Port).equals(seenHost.get()),
                    "dual-stack IPv4-first automatically falls back to IPv6 when IPv4 is unreachable");

            // Case 2: IPv6-only [::1]
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Collections.singletonList(v6Loopback)
                                    : Dns.SYSTEM.lookup(host));
            TvDualStackHttp.evictAllPoolsForTest();
            String bodyV6Only = Cms.fetch("https://" + HOST_A + ":" + v6Port + "/only-v6", null);
            check(
                    "{\"v6\":true}".equals(bodyV6Only),
                    "IPv6-only host connects cleanly over IPv6 with real TLS SNI");
        } finally {
            TvDualStackHttp.setSystemDnsForTest(null);
            tV6.join(4500);
        }
    }

    private static void testDohHostScopingAndAntiRecursion() throws Exception {
        InetAddress ipA = InetAddress.getByName("198.51.100.10");
        InetAddress ipB = InetAddress.getByName("203.0.113.20");
        Dns fallback = host -> Collections.singletonList(ipB);
        TvDualStackHttp.ScopedHostDns scoped =
                new TvDualStackHttp.ScopedHostDns(HOST_A, Collections.singletonList(ipA), fallback);

        check(
                scoped.lookup(HOST_A).equals(Collections.singletonList(ipA))
                        && scoped.lookup(HOST_B).equals(Collections.singletonList(ipB)),
                "ScopedHostDns applies pinned/DoH IP strictly to target host and never leaks to other domains");

        // Anti-recursion: configuring a hostname DoH endpoint must never recurse when resolving
        // that endpoint's own hostname.
        try {
            Cms.setDohEndpointsForTest("https://doh-resolver.invalid/resolve");
            List<InetAddress> selfAddrs = Cms.resolveViaDoh("doh-resolver.invalid");
            check(
                    selfAddrs.isEmpty(),
                    "DoH resolver hostname itself bypasses resolveViaDoh with zero recursion");
        } finally {
            Cms.setDohEndpointsForTest();
        }
    }

    private static void testCrossOriginRedirectHeaderStrippingAndSni() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        ServerSocket serverA =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
        ServerSocket serverB =
                serverCtxB.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
        serverA.setSoTimeout(5000);
        serverB.setSoTimeout(5000);
        int portA = serverA.getLocalPort();
        int portB = serverB.getLocalPort();

        AtomicReference<CapturedHttpRequest> hop0Req = new AtomicReference<>();
        AtomicReference<CapturedHttpRequest> hop1Req = new AtomicReference<>();

        Thread tA =
                new Thread(
                        () -> {
                            try (Socket s = serverA.accept()) {
                                s.setSoTimeout(3000);
                                hop0Req.set(readHttpRequest(s));
                                writeHttpResponse(
                                        s,
                                        302,
                                        "Location: https://" + HOST_B + ":" + portB + "/dest\r\n",
                                        "");
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    serverA.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        Thread tB =
                new Thread(
                        () -> {
                            try (Socket s = serverB.accept()) {
                                s.setSoTimeout(3000);
                                hop1Req.set(readHttpRequest(s));
                                writeHttpResponse(s, 200, "", "{\"redirected\":true}");
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    serverB.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        tA.setDaemon(true);
        tB.setDaemon(true);
        tA.start();
        tB.start();

        List<String> dohQueries = Collections.synchronizedList(new java.util.ArrayList<>());
        Map<String, String> dohMap = new LinkedHashMap<>();
        dohMap.put(HOST_A, "127.0.0.1");
        dohMap.put(HOST_B, "127.0.0.1");
        try (ServerSocket mockDoh = startMockDohServer(dohMap, dohQueries)) {
            // Make system DNS fail for both domains so DoH resolves each hop independently!
            TvDualStackHttp.setSystemDnsForTest(
                    host -> {
                        throw new UnknownHostException("simulated DNS failure for " + host);
                    });
            Cms.setDohEndpointsForTest("http://127.0.0.1:" + mockDoh.getLocalPort() + "/resolve");

            Map<String, String> hdrs = new LinkedHashMap<>();
            hdrs.put("Authorization", "Bearer top-secret-token");
            hdrs.put("Cookie", "session=secret-cookie");
            hdrs.put("X-Safe-Header", "kept");
            Map<String, String> form = new LinkedHashMap<>();
            form.put("k", "v");

            String body =
                    Cms.fetch("https://" + HOST_A + ":" + portA + "/start", hdrs, form, "review");
            tA.join(4000);
            tB.join(4000);

            CapturedHttpRequest r0 = hop0Req.get();
            CapturedHttpRequest r1 = hop1Req.get();
            check(
                    "{\"redirected\":true}".equals(body)
                            && r0 != null
                            && r0.requestLine.startsWith("POST /start ")
                            && "Bearer top-secret-token".equals(r0.headers.get("authorization"))
                            && "session=secret-cookie".equals(r0.headers.get("cookie"))
                            && r1 != null
                            && r1.requestLine.startsWith("GET /dest ")
                            && (HOST_B + ":" + portB).equals(r1.headers.get("host"))
                            && !r1.headers.containsKey("authorization")
                            && !r1.headers.containsKey("cookie")
                            && "kept".equals(r1.headers.get("x-safe-header")),
                    "cross-origin HTTPS DoH redirect uses target cert/SNI, downgrades 302 POST->GET, and strips Authorization/Cookie");
        } finally {
            TvDualStackHttp.setSystemDnsForTest(null);
            Cms.setDohEndpointsForTest();
        }
    }

    private static void testPostRedirect307AndCookieJar() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        ServerSocket server =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 4, v4Loopback);
        server.setSoTimeout(5000);
        int port = server.getLocalPort();

        AtomicReference<CapturedHttpRequest> hop1Req = new AtomicReference<>();
        Thread t =
                new Thread(
                        () -> {
                            try (Socket s0 = server.accept()) {
                                s0.setSoTimeout(3000);
                                readHttpRequest(s0);
                                writeHttpResponse(
                                        s0,
                                        307,
                                        "Set-Cookie: sid=r307ok; Path=/\r\nLocation: /step2\r\n",
                                        "");
                            } catch (Exception ignored) {
                            }
                            try (Socket s1 = server.accept()) {
                                s1.setSoTimeout(3000);
                                hop1Req.set(readHttpRequest(s1));
                                writeHttpResponse(s1, 200, "", "{\"step2\":true}");
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    server.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        t.setDaemon(true);
        t.start();

        try {
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Collections.singletonList(v4Loopback)
                                    : Dns.SYSTEM.lookup(host));
            Map<String, String> form = new LinkedHashMap<>();
            form.put("action", "search");
            form.put("q", "hello");
            String body =
                    Cms.fetch("https://" + HOST_A + ":" + port + "/step1", null, form, "review");
            t.join(4000);
            CapturedHttpRequest r1 = hop1Req.get();
            check(
                    "{\"step2\":true}".equals(body)
                            && r1 != null
                            && r1.requestLine.startsWith("POST /step2 ")
                            && "action=search&q=hello".equals(r1.body)
                            && r1.headers.getOrDefault("cookie", "").contains("sid=r307ok"),
                    "same-origin 307 redirect preserves POST method/body and Set-Cookie redirect jar over OkHttp HTTPS");
        } finally {
            TvDualStackHttp.setSystemDnsForTest(null);
        }
    }

    private static void testProxyDirectFallbackWithSni() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        // Reserve a closed local port to simulate an unreachable HTTP proxy
        int deadProxyPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, v4Loopback)) {
            deadProxyPort = tmp.getLocalPort();
        }

        ServerSocket server =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
        server.setSoTimeout(5000);
        int port = server.getLocalPort();
        AtomicReference<String> seenHost = new AtomicReference<>("");
        Thread t =
                new Thread(
                        () -> {
                            try (Socket s = server.accept()) {
                                s.setSoTimeout(3000);
                                CapturedHttpRequest req = readHttpRequest(s);
                                seenHost.set(req.headers.getOrDefault("host", ""));
                                writeHttpResponse(s, 200, "", "{\"directFallback\":true}");
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    server.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        t.setDaemon(true);
        t.start();

        ProxySelector origProxy = ProxySelector.getDefault();
        try {
            ProxySelector.setDefault(
                    new ProxySelector() {
                        @Override
                        public List<Proxy> select(URI uri) {
                            if (uri != null && HOST_A.equalsIgnoreCase(uri.getHost())) {
                                return Collections.singletonList(
                                        new Proxy(
                                                Proxy.Type.HTTP,
                                                new InetSocketAddress(v4Loopback, deadProxyPort)));
                            }
                            return Collections.singletonList(Proxy.NO_PROXY);
                        }

                        @Override
                        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {}
                    });
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Collections.singletonList(v4Loopback)
                                    : Dns.SYSTEM.lookup(host));
            TvDualStackHttp.evictAllPoolsForTest();

            String body = Cms.fetch("https://" + HOST_A + ":" + port + "/proxied", null);
            t.join(4000);
            check(
                    "{\"directFallback\":true}".equals(body)
                            && (HOST_A + ":" + port).equals(seenHost.get()),
                    "unreachable HTTP proxy falls back directly to target HTTPS host with real SNI and Host");
        } finally {
            ProxySelector.setDefault(origProxy);
            TvDualStackHttp.setSystemDnsForTest(null);
        }
    }

    private static void testRequestScopeCancellation() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        ServerSocket stallServer =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
        stallServer.setSoTimeout(6000);
        int port = stallServer.getLocalPort();
        CountDownLatch accepted = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        Thread t =
                new Thread(
                        () -> {
                            try (Socket s = stallServer.accept()) {
                                s.setSoTimeout(6000);
                                readHttpRequest(s);
                                accepted.countDown();
                                releaseServer.await(5, TimeUnit.SECONDS);
                            } catch (Exception ignored) {
                            } finally {
                                try {
                                    stallServer.close();
                                } catch (Exception ignored) {
                                }
                            }
                        });
        t.setDaemon(true);
        t.start();

        ExecutorService exec = Executors.newSingleThreadExecutor();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean finished = new AtomicBoolean(false);
        try {
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Collections.singletonList(v4Loopback)
                                    : Dns.SYSTEM.lookup(host));
            Future<?> fut =
                    RequestScope.submit(
                            exec,
                            () -> {
                                try {
                                    Cms.fetch("https://" + HOST_A + ":" + port + "/stall", null);
                                } catch (Throwable e) {
                                    thrown.set(e);
                                } finally {
                                    finished.set(true);
                                }
                            });
            check(accepted.await(3, TimeUnit.SECONDS), "stall server accepted TLS request");
            long cancelStart = System.nanoTime();
            fut.cancel(true);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!finished.get() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
            check(
                    finished.get()
                            && thrown.get() instanceof InterruptedIOException
                            && elapsedMs < 2000L,
                    "RequestScope cancellation aborts in-flight OkHttp HTTPS call promptly ("
                            + elapsedMs
                            + "ms)");
        } finally {
            releaseServer.countDown();
            TvDualStackHttp.setSystemDnsForTest(null);
            exec.shutdownNow();
            t.join(3000);
        }
    }

    private static void testLiveCatalogAndTmdbArtworkPaths() throws Exception {
        TvDualStackHttp.setTestTrustConfig(clientTrustAB.getSocketFactory(), clientTmAB);
        ServerSocket server =
                serverCtxA.getServerSocketFactory().createServerSocket(0, 4, v4Loopback);
        server.setSoTimeout(5000);
        int port = server.getLocalPort();
        Thread t =
                new Thread(
                        () -> {
                            for (int i = 0; i < 2; i++) {
                                try (Socket s = server.accept()) {
                                    s.setSoTimeout(3000);
                                    CapturedHttpRequest req = readHttpRequest(s);
                                    if (req.requestLine.contains("/live.m3u")) {
                                        writeHttpResponse(
                                                s,
                                                200,
                                                "Content-Type: audio/x-mpegurl\r\n",
                                                "#EXTM3U\n#EXTINF:-1,CCTV-1\nhttps://stream.example.test/1.m3u8\n");
                                    } else {
                                        writeHttpResponse(
                                                s,
                                                200,
                                                "Content-Type: image/jpeg\r\n",
                                                "JPEGDATA");
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            try {
                                server.close();
                            } catch (Exception ignored) {
                            }
                        });
        t.setDaemon(true);
        t.start();

        try {
            TvDualStackHttp.setSystemDnsForTest(
                    host ->
                            HOST_A.equalsIgnoreCase(host)
                                    ? Collections.singletonList(v4Loopback)
                                    : Dns.SYSTEM.lookup(host));
            LiveCatalog.Source src = new LiveCatalog.Source();
            src.name = "test-live";
            src.url = "https://" + HOST_A + ":" + port + "/live.m3u";
            LiveCatalog.Catalog cat = LiveCatalog.load(src);
            check(
                    cat != null
                            && cat.channelCount() == 1
                            && !cat.groups.isEmpty()
                            && "CCTV-1".equals(cat.groups.get(0).channels.get(0).name),
                    "LiveCatalog.load fetches HTTPS playlist via OkHttp dual-stack transport");

            HttpURLConnection imgConn =
                    TvTmdbArtworkClient.openDohConnection(
                            new URL("https", HOST_A, port, "/poster.jpg"), false, 2000, 2000);
            int code;
            try {
                code = imgConn.getResponseCode();
            } finally {
                imgConn.disconnect();
            }
            check(
                    code == 200,
                    "TvTmdbArtworkClient.openDohConnection succeeds over OkHttp HTTPS without IP URL rewriting");

            // Also verify LiveEpgService.downloadBytes over OkHttp HTTPS dual-stack path
            Method epgDownload =
                    LiveEpgService.class.getDeclaredMethod(
                            "downloadBytes", String.class, Map.class, LiveCatalog.Exchange.class);
            epgDownload.setAccessible(true);
            ServerSocket epgServer =
                    serverCtxA.getServerSocketFactory().createServerSocket(0, 2, v4Loopback);
            epgServer.setSoTimeout(4000);
            int epgPort = epgServer.getLocalPort();
            Thread tEpg =
                    new Thread(
                            () -> {
                                try (Socket s = epgServer.accept()) {
                                    s.setSoTimeout(3000);
                                    readHttpRequest(s);
                                    writeHttpResponse(
                                            s,
                                            200,
                                            "Content-Type: application/xml\r\n",
                                            "<tv><channel id=\"1\"/></tv>");
                                } catch (Exception ignored) {
                                } finally {
                                    try {
                                        epgServer.close();
                                    } catch (Exception ignored) {
                                    }
                                }
                            });
            tEpg.setDaemon(true);
            tEpg.start();
            byte[] epgBytes =
                    (byte[])
                            epgDownload.invoke(
                                    null,
                                    "https://" + HOST_A + ":" + epgPort + "/epg.xml",
                                    Collections.<String, String>emptyMap(),
                                    new LiveCatalog.Exchange(LiveCatalog.Exchange.Kind.XMLTV,
                                            System.nanoTime() + 2000000000L, 0, 0));
            tEpg.join(4000);
            check(
                    epgBytes != null
                            && new String(epgBytes, StandardCharsets.UTF_8).contains("<tv>"),
                    "LiveEpgService.downloadBytes fetches HTTPS XMLTV via OkHttp dual-stack transport");
        } finally {
            TvDualStackHttp.setSystemDnsForTest(null);
            t.join(4000);
        }
    }

    private static void testApi23CompositeTrustAndPoolIsolation() throws Exception {
        X509TrustManager compositeTm = Cms.buildCompositeIsrgTrustManager();
        javax.net.ssl.SSLSocketFactory compositeSf = Cms.buildCompositeIsrgSocketFactory();
        check(
                compositeTm != null
                        && compositeSf != null
                        && compositeTm.getAcceptedIssuers() != null
                        && compositeTm.getAcceptedIssuers().length > 0,
                "API 23 composite [system + ISRG Root X1] TrustManager and SSLSocketFactory build cleanly");

        // Composite TM must still strictly reject untrusted self-signed fixture certs
        boolean rejectedSelfSigned = false;
        try {
            java.security.cert.X509Certificate[] fixtureChain = clientTmAB.getAcceptedIssuers();
            compositeTm.checkServerTrusted(
                    new java.security.cert.X509Certificate[] {fixtureChain[0]}, "RSA");
        } catch (java.security.cert.CertificateException expected) {
            rejectedSelfSigned = true;
        }
        check(
                rejectedSelfSigned,
                "API 23 composite TrustManager strictly rejects untrusted self-signed certificates");

        // ScopedHostDns equality distinguishes hosts and IP lists so OkHttp never conflates routes
        InetAddress ip1 = InetAddress.getByName("198.51.100.1");
        InetAddress ip2 = InetAddress.getByName("198.51.100.2");
        TvDualStackHttp.ScopedHostDns d1 =
                new TvDualStackHttp.ScopedHostDns(
                        HOST_A, Collections.singletonList(ip1), Dns.SYSTEM);
        TvDualStackHttp.ScopedHostDns d1Same =
                new TvDualStackHttp.ScopedHostDns(
                        HOST_A, Collections.singletonList(ip1), Dns.SYSTEM);
        TvDualStackHttp.ScopedHostDns d1DiffIp =
                new TvDualStackHttp.ScopedHostDns(
                        HOST_A, Collections.singletonList(ip2), Dns.SYSTEM);
        TvDualStackHttp.ScopedHostDns d2 =
                new TvDualStackHttp.ScopedHostDns(
                        HOST_B, Collections.singletonList(ip1), Dns.SYSTEM);
        check(
                d1.equals(d1Same) && !d1.equals(d1DiffIp) && !d1.equals(d2),
                "ScopedHostDns equality isolates OkHttp connection reuse by (host, address list)");
    }

    private static void testSanitizedDiagnosticsAndSourceControllerMessages() throws Exception {
        URL sensitive =
                new URL(
                        "https",
                        "sub.review.test",
                        8443,
                        "/private/sub.json?token=SECRET123&pwd=abc");
        URL sensitiveWithUserInfo =
                new URL(
                        "https://"
                                + "demo"
                                + ":"
                                + "secretpass@"
                                + "sub.review.test:8443/private/sub.json?token=SECRET123&pwd=abc");
        String diagUserInfo =
                Cms.formatNetworkDiagnostic(
                        sensitiveWithUserInfo, "system", new UnknownHostException("raw secretpass"));
        String diagDns = Cms.formatNetworkDiagnostic(sensitive, "system", new UnknownHostException("raw secretpass"));
        String diagTcp = Cms.formatNetworkDiagnostic(sensitive, "system", new ConnectException("refused"));
        String diagTimeout = Cms.formatNetworkDiagnostic(sensitive, "doh", new SocketTimeoutException("timed out"));
        String diagHost =
                Cms.formatNetworkDiagnostic(
                        sensitive, "doh", new SSLPeerUnverifiedException("hostname mismatch"));
        String diagCertTime =
                Cms.formatNetworkDiagnostic(
                        sensitive,
                        "system",
                        new SSLHandshakeException("expired")
                                .initCause(new CertificateExpiredException("old")));
        String diagCertChain =
                Cms.formatNetworkDiagnostic(
                        sensitive,
                        "system",
                        new SSLHandshakeException("untrusted")
                                .initCause(new CertPathValidatorException("anchor missing")));
        String diagTls =
                Cms.formatNetworkDiagnostic(
                        sensitive, "system", new SSLHandshakeException("Connection closed by peer"));
        String diagHttp =
                Cms.formatNetworkDiagnostic(sensitive, "doh", new Cms.HttpStatusException(403));

        for (String line :
                Arrays.asList(
                        diagUserInfo,
                        diagDns,
                        diagTcp,
                        diagTimeout,
                        diagHost,
                        diagCertTime,
                        diagCertChain,
                        diagTls,
                        diagHttp)) {
            check(
                    line.contains("endpoint=https://sub.review.test:8443")
                            && !line.contains("secretpass")
                            && !line.contains("SECRET123")
                            && !line.contains("private/sub.json")
                            && !line.contains("token="),
                    "sanitized diagnostic hides credentials, path, and query: " + line);
        }

        check(
                diagDns.contains("cat=dns_no_address")
                        && diagTcp.contains("cat=tcp_connect")
                        && diagTimeout.contains("cat=tcp_timeout")
                        && diagHost.contains("cat=tls_hostname_mismatch")
                        && diagCertTime.contains("cat=tls_cert_time")
                        && diagCertChain.contains("cat=tls_cert_chain")
                        && diagTls.contains("cat=tls_handshake")
                        && diagHttp.contains("cat=http_status status=403"),
                "diagnostics cleanly distinguish DNS, TCP connect/timeout, hostname mismatch, cert time, cert chain, TLS handshake, and HTTP status");

        String msgDns = SourceController.message(new UnknownHostException());
        String msgHost = SourceController.message(new SSLPeerUnverifiedException("bad host"));
        String msgCertTime =
                SourceController.message(
                        new SSLHandshakeException("t")
                                .initCause(new CertificateExpiredException()));
        String msgCertChain =
                SourceController.message(
                        new SSLHandshakeException("c")
                                .initCause(new CertPathValidatorException("no anchor")));
        String msgHandshake = SourceController.message(new SSLHandshakeException("eof"));
        String msgTcp = SourceController.message(new ConnectException("refused"));
        String msgTimeout = SourceController.message(new SocketTimeoutException("timeout"));
        check(
                msgDns.contains("DNS")
                        && msgHost.contains("域名不匹配")
                        && msgCertTime.contains("时间")
                        && msgCertChain.contains("证书链")
                        && msgHandshake.contains("握手")
                        && msgTcp.contains("TCP")
                        && msgTimeout.contains("超时"),
                "SourceController.message renders distinct user diagnostics for each network/TLS category");
    }

    private static void testStaticSecurityWiring() throws Exception {
        Path srcDir =
                Paths.get(
                        "android-tv",
                        "src",
                        "main",
                        "java",
                        "com",
                        "cloud",
                        "movie",
                        "tv");
        String cmsSrc = new String(Files.readAllBytes(srcDir.resolve("Cms.java")), StandardCharsets.UTF_8);
        String tmdbSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvTmdbArtworkClient.java")),
                        StandardCharsets.UTF_8);
        String dualSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvDualStackHttp.java")),
                        StandardCharsets.UTF_8);
        String artSrc =
                new String(
                        Files.readAllBytes(srcDir.resolve("TvArtworkHttp.java")),
                        StandardCharsets.UTF_8);

        check(
                !cmsSrc.contains("new URL(\"https\", ipLiteral")
                        && !tmdbSrc.contains("new URL(\"https\", ipLiteral")
                        && !tmdbSrc.contains("openConnectionWithIpOverride"),
                "zero IP-literal HTTPS URL rewriting remains in Cms.java and TvTmdbArtworkClient.java");

        for (String code : Arrays.asList(dualSrc, tmdbSrc, artSrc)) {
            check(
                    !code.contains("-> true")
                            && !code.contains("return true; // trust")
                            && !code.contains("TrustAll"),
                    "zero trust-all X509TrustManager or always-true HostnameVerifier in dual-stack HTTP classes");
        }
    }
}
