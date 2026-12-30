package com.cloud.movie.tv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.Principal;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.ConnectionSpec;
import okhttp3.Dispatcher;
import okhttp3.Dns;
import okhttp3.Handshake;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.internal.platform.Platform;

/**
 * OkHttp-backed dual-stack / DoH HTTP(S) transport for Android TV.
 *
 * <p>Keeps the original HTTPS URL, hostname, and port intact while steering TCP endpoints through a
 * custom {@link Dns}, so Conscrypt / Android TLS always emits the real SNI {@code server_name}
 * extension and validates the full certificate chain and hostname strictly against the original
 * domain.
 *
 * <p>Key invariants:
 * <ul>
 *   <li>Dual-stack system DNS promotes IPv4 ahead of IPv6 while retaining all IPv6 addresses for
 *       automatic fallback (and IPv6-only hosts remain untouched).</li>
 *   <li>DoH / pinned address lists are scoped strictly to the exact target hostname and never leak
 *       to another domain.</li>
 *   <li>Separate {@link ConnectionPool} instances isolate default system DNS, DoH-resolved, and
 *       explicitly pinned-IP connections.</li>
 *   <li>Zero certificate validation bypass and zero always-true {@link HostnameVerifier}.</li>
 *   <li>Compatible with Android API 23+ (adds composite system + ISRG Root X1 trust on API &lt; 24
 *       while keeping full chain and hostname validation).</li>
 * </ul>
 */
final class TvDualStackHttp {
    private static final int MAX_BUFFERED_REQUEST_BODY_BYTES = 16 * 1024 * 1024;
    private static final List<ConnectionSpec> TLS_CONNECTION_SPECS =
            Collections.unmodifiableList(
                    Arrays.asList(
                            ConnectionSpec.MODERN_TLS,
                            ConnectionSpec.COMPATIBLE_TLS,
                            ConnectionSpec.CLEARTEXT));

    private static volatile Dns systemLookupDelegate = Dns.SYSTEM;
    private static volatile SSLSocketFactory testSslSocketFactory;
    private static volatile X509TrustManager testTrustManager;

    private static final ProxySelector DYNAMIC_PROXY_SELECTOR =
            new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    if (uri != null && ProxyAddress.isLoopbackHost(uri.getHost())) {
                        return Collections.singletonList(Proxy.NO_PROXY);
                    }
                    ProxySelector current = ProxySelector.getDefault();
                    if (current != null && current != this) {
                        try {
                            List<Proxy> selected = current.select(uri);
                            if (selected != null && !selected.isEmpty()) {
                                return selected;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return Collections.singletonList(Proxy.NO_PROXY);
                }

                @Override
                public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                    ProxySelector current = ProxySelector.getDefault();
                    if (current != null
                            && current != this
                            && (uri == null || !ProxyAddress.isLoopbackHost(uri.getHost()))) {
                        try {
                            current.connectFailed(uri, sa, ioe);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };

    // A platform lookup may outlive the search even after Call.cancel(). Confine only
    // deadline-bound lookups to a finite pool; keep ordinary system resolution unchanged.
    private static final class SearchDns {
        static final ThreadPoolExecutor WORKERS = workers();

        private static ThreadPoolExecutor workers() {
            ThreadPoolExecutor pool =
                    new ThreadPoolExecutor(
                            8,
                            8,
                            30L,
                            TimeUnit.SECONDS,
                            new LinkedBlockingQueue<Runnable>(32),
                            r -> {
                                Thread thread = new Thread(r, "tv-search-dns");
                                thread.setDaemon(true);
                                return thread;
                            });
            pool.allowCoreThreadTimeOut(true);
            return pool;
        }

        static List<InetAddress> lookup(Dns system, String hostname) throws UnknownHostException {
            FutureTask<List<InetAddress>> task = new FutureTask<>(() -> system.lookup(hostname));
            Runnable cancel = () -> task.cancel(true);
            RequestScope.onCancel(cancel);
            try {
                if (RequestScope.remainingBudgetMs() <= 0) throw new TimeoutException();
                WORKERS.execute(task);
                return task.get(RequestScope.remainingBudgetMs(), TimeUnit.MILLISECONDS);
            } catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof UnknownHostException) throw (UnknownHostException) cause;
                if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                throw (UnknownHostException)
                        new UnknownHostException("DNS failed").initCause(cause);
            } catch (InterruptedException
                    | TimeoutException
                    | CancellationException
                    | RejectedExecutionException error) {
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                throw (UnknownHostException)
                        new UnknownHostException("DNS stopped").initCause(error);
            } finally {
                RequestScope.offCancel(cancel);
                task.cancel(true);
                WORKERS.remove(task);
            }
        }
    }

    private static final Dns DUAL_STACK_SYSTEM_DNS =
            hostname -> {
                if (hostname == null || hostname.trim().isEmpty()) {
                    throw new UnknownHostException("hostname == null");
                }
                Dns delegate = systemLookupDelegate;
                List<InetAddress> raw =
                        RequestScope.remainingBudgetMs() == Long.MAX_VALUE
                                ? delegate.lookup(hostname)
                                : SearchDns.lookup(delegate, hostname);
                return Cms.orderDualStackAddresses(raw);
            };

    private static final class SharedClients {
        static final Dispatcher DISPATCHER = buildDispatcher();
        static final OkHttpClient SYSTEM_CLIENT =
                buildBaseClient(
                        DISPATCHER,
                        DUAL_STACK_SYSTEM_DNS,
                        new ConnectionPool(12, 3, TimeUnit.MINUTES));
        static final OkHttpClient DOH_CLIENT =
                buildBaseClient(
                        DISPATCHER,
                        DUAL_STACK_SYSTEM_DNS,
                        new ConnectionPool(8, 2, TimeUnit.MINUTES));
        static final OkHttpClient PINNED_CLIENT =
                buildBaseClient(
                        DISPATCHER,
                        DUAL_STACK_SYSTEM_DNS,
                        new ConnectionPool(0, 1, TimeUnit.SECONDS));

        private static Dispatcher buildDispatcher() {
            ThreadPoolExecutor exec =
                    new ThreadPoolExecutor(
                            2,
                            24,
                            30L,
                            TimeUnit.SECONDS,
                            new LinkedBlockingQueue<Runnable>(),
                            r -> {
                                Thread t = new Thread(r, "tv-dualstack-http");
                                t.setDaemon(true);
                                return t;
                            });
            exec.allowCoreThreadTimeOut(true);
            Dispatcher dispatcher = new Dispatcher(exec);
            dispatcher.setMaxRequests(48);
            dispatcher.setMaxRequestsPerHost(12);
            return dispatcher;
        }

        private static OkHttpClient buildBaseClient(
                Dispatcher dispatcher, Dns dns, ConnectionPool pool) {
            Cms.ensureApi23RootTrust();
            return newClientBuilder(dispatcher, dns, pool)
                    .connectTimeout(6500, TimeUnit.MILLISECONDS)
                    .readTimeout(11000, TimeUnit.MILLISECONDS)
                    .writeTimeout(11000, TimeUnit.MILLISECONDS)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(true)
                    .fastFallback(true)
                    .build();
        }
    }

    private TvDualStackHttp() {}

    static Dns dualStackSystemDns() {
        return DUAL_STACK_SYSTEM_DNS;
    }

    static OkHttpClient.Builder newClientBuilder(
            Dispatcher dispatcher, Dns dns, ConnectionPool pool) {
        return newTlsBuilder()
                .dispatcher(dispatcher)
                .dns(dns)
                .proxySelector(DYNAMIC_PROXY_SELECTOR)
                .connectionPool(pool)
                .connectionSpecs(TLS_CONNECTION_SPECS);
    }

    /** Test-only hook for controlling OS DNS results deterministically in offline tests. */
    static void setSystemDnsForTest(Dns custom) {
        systemLookupDelegate = custom != null ? custom : Dns.SYSTEM;
    }

    /** Test-only hook for installing an isolated self-signed fixture trust anchor on desktop JVM. */
    static void setTestTrustConfig(SSLSocketFactory factory, X509TrustManager trustManager) {
        testSslSocketFactory = factory;
        testTrustManager = trustManager;
        SharedClients.SYSTEM_CLIENT.connectionPool().evictAll();
        SharedClients.DOH_CLIENT.connectionPool().evictAll();
        SharedClients.PINNED_CLIENT.connectionPool().evictAll();
    }

    static void evictAllPoolsForTest() {
        SharedClients.SYSTEM_CLIENT.connectionPool().evictAll();
        SharedClients.DOH_CLIENT.connectionPool().evictAll();
        SharedClients.PINNED_CLIENT.connectionPool().evictAll();
    }

    private static OkHttpClient.Builder newTlsBuilder() {
        int sdk = readAndroidSdkInt();
        if (sdk < 14 || sdk >= 24) return new OkHttpClient.Builder();

        // Resolve Cms's lazy state before taking the template lock. Don't cache a failed setup.
        SSLSocketFactory compat = Cms.buildCompositeIsrgSocketFactory();
        X509TrustManager compositeTm = Cms.buildCompositeIsrgTrustManager();
        if (compat == null || compositeTm == null) return new OkHttpClient.Builder();
        return Api23Template.newBuilder(compat, compositeTm);
    }

    // On Android 6 sslSocketFactory() indexes every system issuer. Reuse that index
    // via newBuilder(). The template never sends requests or supplies a live pool.
    private static final class Api23Template {
        private static OkHttpClient template;

        static synchronized OkHttpClient.Builder newBuilder(
                SSLSocketFactory factory, X509TrustManager manager) {
            if (template == null) {
                template =
                        new OkHttpClient.Builder()
                                .proxySelector(DYNAMIC_PROXY_SELECTOR)
                                .sslSocketFactory(factory, manager)
                                .build();
            }
            return template.newBuilder();
        }
    }

    private static int readAndroidSdkInt() {
        try {
            return Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * Opens an OkHttp-backed {@link HttpURLConnection} (or {@link HttpsURLConnection} for HTTPS)
     * that preserves the original URL, hostname, and port while steering TCP connection targets via
     * custom {@link Dns}.
     *
     * @param url original HTTP(S) URL (never rewritten to an IP literal)
     * @param pinnedAddrs optional resolved addresses strictly scoped to {@code url.getHost()}
     * @param useDohPool {@code true} when {@code pinnedAddrs} came from DoH (uses dedicated pool);
     *     {@code false} with non-empty {@code pinnedAddrs} uses a zero-reuse isolated pool
     * @param forceDirect {@code true} to bypass active HTTP proxy ({@link Proxy#NO_PROXY})
     */
    static HttpURLConnection openConnection(
            URL url, List<InetAddress> pinnedAddrs, boolean useDohPool, boolean forceDirect)
            throws IOException {
        if (url == null) throw new IOException("URL is null");
        List<InetAddress> orderedPinned =
                pinnedAddrs == null || pinnedAddrs.isEmpty()
                        ? Collections.<InetAddress>emptyList()
                        : Cms.orderDualStackAddresses(pinnedAddrs);
        if ("https".equalsIgnoreCase(url.getProtocol())) {
            return new OkHttpHttpsUrlConnection(url, orderedPinned, useDohPool, forceDirect);
        }
        return new OkHttpHttpUrlConnection(url, orderedPinned, useDohPool, forceDirect);
    }

    /**
     * Host-scoped {@link Dns}: returns {@code scopedAddresses} ONLY when OkHttp looks up the exact
     * {@code targetHost}, and delegates any other host to {@code fallback} so one domain's DoH or
     * pinned IP can never leak onto another domain.
     */
    static final class ScopedHostDns implements Dns {
        private final String targetHostLower;
        private final List<InetAddress> scopedAddresses;
        private final List<String> addressKeys;
        private final Dns fallback;

        ScopedHostDns(String targetHost, List<InetAddress> scopedAddresses, Dns fallback) {
            this.targetHostLower =
                    targetHost == null ? "" : targetHost.trim().toLowerCase(Locale.ROOT);
            this.scopedAddresses = Collections.unmodifiableList(new ArrayList<>(scopedAddresses));
            List<String> keys = new ArrayList<>(this.scopedAddresses.size());
            for (InetAddress addr : this.scopedAddresses) {
                if (addr != null) keys.add(addr.getHostAddress());
            }
            this.addressKeys = Collections.unmodifiableList(keys);
            this.fallback = fallback != null ? fallback : Dns.SYSTEM;
        }

        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            if (hostname != null
                    && !targetHostLower.isEmpty()
                    && hostname.trim().toLowerCase(Locale.ROOT).equals(targetHostLower)
                    && !scopedAddresses.isEmpty()) {
                return new ArrayList<>(scopedAddresses);
            }
            return fallback.lookup(hostname);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ScopedHostDns)) return false;
            ScopedHostDns that = (ScopedHostDns) o;
            return targetHostLower.equals(that.targetHostLower)
                    && addressKeys.equals(that.addressKeys);
        }

        @Override
        public int hashCode() {
            return Objects.hash(targetHostLower, addressKeys);
        }
    }

    private static X509TrustManager extractTrustManager(SSLSocketFactory factory, int depth) {
        if (factory == null || depth > 3) return null;
        if (factory == Cms.getApi23CompositeSocketFactory()) {
            return Cms.buildCompositeIsrgTrustManager();
        }
        try {
            X509TrustManager extracted = Platform.get().trustManager(factory);
            if (extracted != null) return extracted;
        } catch (Throwable ignored) {
        }
        // Unwrap delegating SSLSocketFactory wrappers (e.g. protocol or SNI wrappers) without
        // ever weakening certificate verification.
        Class<?> cls = factory.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (!SSLSocketFactory.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object inner = f.get(factory);
                    if (inner instanceof SSLSocketFactory && inner != factory) {
                        X509TrustManager tm =
                                extractTrustManager((SSLSocketFactory) inner, depth + 1);
                        if (tm != null) return tm;
                    }
                } catch (Throwable ignored) {
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private static final class AdapterCore {
        final URL url;
        final List<InetAddress> pinnedAddrs;
        final boolean useDohPool;
        final boolean forceDirect;
        final List<String[]> requestHeaders = new ArrayList<>();
        ByteArrayOutputStream postBuffer;
        SSLSocketFactory explicitSslFactory;
        HostnameVerifier explicitHostnameVerifier;

        volatile Call activeCall;
        volatile boolean disconnected;
        Response response;
        IOException executionFailure;
        boolean executed;
        Map<String, List<String>> cachedHeaderFields;

        AdapterCore(
                URL url, List<InetAddress> pinnedAddrs, boolean useDohPool, boolean forceDirect) {
            this.url = url;
            this.pinnedAddrs = pinnedAddrs;
            this.useDohPool = useDohPool;
            this.forceDirect = forceDirect;
        }

        void setRequestProperty(String key, String value) {
            if (key == null || key.isEmpty()) return;
            for (int i = requestHeaders.size() - 1; i >= 0; i--) {
                if (requestHeaders.get(i)[0].equalsIgnoreCase(key)) {
                    requestHeaders.remove(i);
                }
            }
            if (value != null) {
                requestHeaders.add(new String[] {key, value});
            }
        }

        void addRequestProperty(String key, String value) {
            if (key == null || key.isEmpty() || value == null) return;
            requestHeaders.add(new String[] {key, value});
        }

        String getRequestProperty(String key) {
            if (key == null) return null;
            for (int i = requestHeaders.size() - 1; i >= 0; i--) {
                if (requestHeaders.get(i)[0].equalsIgnoreCase(key)) {
                    return requestHeaders.get(i)[1];
                }
            }
            return null;
        }

        Map<String, List<String>> getRequestProperties() {
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (String[] pair : requestHeaders) {
                List<String> list = out.get(pair[0]);
                if (list == null) {
                    list = new ArrayList<>();
                    out.put(pair[0], list);
                }
                list.add(pair[1]);
            }
            return Collections.unmodifiableMap(out);
        }

        OutputStream openOutputStream() throws IOException {
            if (executed) throw new ProtocolException("Already connected");
            if (postBuffer == null) {
                postBuffer =
                        new ByteArrayOutputStream() {
                            @Override
                            public synchronized void write(int b) {
                                if (size() + 1 > MAX_BUFFERED_REQUEST_BODY_BYTES) {
                                    throw new IllegalStateException("Request body too large");
                                }
                                super.write(b);
                            }

                            @Override
                            public synchronized void write(byte[] b, int off, int len) {
                                if (size() + len > MAX_BUFFERED_REQUEST_BODY_BYTES) {
                                    throw new IllegalStateException("Request body too large");
                                }
                                super.write(b, off, len);
                            }
                        };
            }
            return postBuffer;
        }

        synchronized void executeIfNeeded(
                String method, int connectTimeoutMs, int readTimeoutMs, boolean followRedirects)
                throws IOException {
            if (executed) {
                if (executionFailure != null) throw executionFailure;
                return;
            }
            executed = true;
            if (disconnected) {
                executionFailure = new InterruptedIOException("Request cancelled");
                throw executionFailure;
            }
            RequestScope.checkCurrent();

            boolean hasPinned = pinnedAddrs != null && !pinnedAddrs.isEmpty();
            OkHttpClient baseClient =
                    hasPinned
                            ? (useDohPool ? SharedClients.DOH_CLIENT : SharedClients.PINNED_CLIENT)
                            : SharedClients.SYSTEM_CLIENT;

            OkHttpClient.Builder cb =
                    baseClient
                            .newBuilder()
                            .followRedirects(followRedirects)
                            .followSslRedirects(followRedirects);

            int effConnect = connectTimeoutMs > 0 ? connectTimeoutMs : 6500;
            int effRead = readTimeoutMs > 0 ? readTimeoutMs : 11000;
            cb.connectTimeout(effConnect, TimeUnit.MILLISECONDS)
                    .readTimeout(effRead, TimeUnit.MILLISECONDS)
                    .writeTimeout(effRead, TimeUnit.MILLISECONDS);

            long remaining = RequestScope.remainingBudgetMs();
            if (remaining <= 0) {
                executionFailure = new java.net.SocketTimeoutException("Request deadline exceeded");
                throw executionFailure;
            }
            if (remaining < Integer.MAX_VALUE) cb.callTimeout(remaining, TimeUnit.MILLISECONDS);

            if (hasPinned) {
                cb.dns(new ScopedHostDns(url.getHost(), pinnedAddrs, DUAL_STACK_SYSTEM_DNS));
                // Avoid double-connecting a single pinned endpoint on error, while allowing
                // automatic failover across multiple resolved addresses (e.g. IPv4 -> IPv6).
                cb.retryOnConnectionFailure(pinnedAddrs.size() > 1);
                cb.fastFallback(pinnedAddrs.size() > 1);
            } else {
                cb.retryOnConnectionFailure(true);
                cb.fastFallback(true);
            }

            if (forceDirect || ProxyAddress.isLoopbackHost(url.getHost())) {
                cb.proxy(Proxy.NO_PROXY);
            }

            if ("https".equalsIgnoreCase(url.getProtocol())) {
                configureHttpsTrust(cb);
            }

            Request.Builder rb = new Request.Builder().url(url);
            Headers.Builder hb = new Headers.Builder();
            String contentType = null;
            for (String[] pair : requestHeaders) {
                String k = pair[0];
                String v = pair[1];
                if (k == null || k.isEmpty() || v == null) continue;
                String cleanVal = v.replace("\r", "").replace("\n", "");
                if ("Content-Type".equalsIgnoreCase(k)) {
                    contentType = cleanVal;
                }
                try {
                    hb.add(k, cleanVal);
                } catch (IllegalArgumentException nonAscii) {
                    try {
                        hb.addUnsafeNonAscii(k, cleanVal);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            rb.headers(hb.build());

            String upperMethod =
                    method == null || method.trim().isEmpty()
                            ? "GET"
                            : method.trim().toUpperCase(Locale.ROOT);
            if ("POST".equals(upperMethod)
                    || "PUT".equals(upperMethod)
                    || "PATCH".equals(upperMethod)
                    || postBuffer != null) {
                byte[] payload = postBuffer != null ? postBuffer.toByteArray() : new byte[0];
                MediaType mt =
                        MediaType.parse(
                                contentType != null && !contentType.trim().isEmpty()
                                        ? contentType
                                        : "application/x-www-form-urlencoded; charset=UTF-8");
                String sendMethod = "GET".equals(upperMethod) ? "POST" : upperMethod;
                // CMS handles redirects explicitly. A buffered form must not be replayed
                // inside OkHttp (for example on a 503 with Retry-After: 0).
                RequestBody body =
                        new RequestBody() {
                            @Override
                            public MediaType contentType() {
                                return mt;
                            }

                            @Override
                            public long contentLength() {
                                return payload.length;
                            }

                            @Override
                            public void writeTo(okio.BufferedSink sink) throws IOException {
                                sink.write(payload);
                            }

                            @Override
                            public boolean isOneShot() {
                                return !followRedirects && "POST".equals(sendMethod);
                            }
                        };
                rb.method(sendMethod, body);
            } else if ("HEAD".equals(upperMethod)) {
                rb.head();
            } else if ("DELETE".equals(upperMethod)) {
                rb.delete();
            } else {
                rb.method(upperMethod, null);
            }

            OkHttpClient client = cb.build();
            final Call call = client.newCall(rb.build());
            activeCall = call;
            if (disconnected) {
                call.cancel();
                executionFailure = new InterruptedIOException("Request cancelled");
                throw executionFailure;
            }
            Runnable cancelHook = call::cancel;
            RequestScope.onCancel(cancelHook);
            try {
                response = call.execute();
            } catch (IOException ioe) {
                RequestScope scope = RequestScope.current();
                if (disconnected
                        || Thread.currentThread().isInterrupted()
                        || (scope != null && scope.cancelled)) {
                    InterruptedIOException cancelled =
                            new InterruptedIOException("Request cancelled");
                    cancelled.initCause(ioe);
                    executionFailure = cancelled;
                    throw cancelled;
                }
                executionFailure = ioe;
                throw ioe;
            } finally {
                RequestScope.offCancel(cancelHook);
            }
        }

        private void configureHttpsTrust(OkHttpClient.Builder cb) throws IOException {
            SSLSocketFactory testFactory = testSslSocketFactory;
            X509TrustManager testTm = testTrustManager;
            if (testFactory != null && testTm != null) {
                cb.sslSocketFactory(testFactory, testTm);
            } else if (explicitSslFactory != null) {
                X509TrustManager tm = extractTrustManager(explicitSslFactory, 0);
                if (tm == null) {
                    throw new javax.net.ssl.SSLException(
                            "Missing trust manager for explicit TLS factory");
                }
                cb.sslSocketFactory(explicitSslFactory, tm);
            }
            // Keep SharedClients' platform trust (including the pre-24 composite).
            // A process-wide URLConnection factory can change after a plugin loads.
            // It is not a per-request override and may have no compatible trust manager.
            if (explicitHostnameVerifier != null) {
                cb.hostnameVerifier(explicitHostnameVerifier);
            }
        }

        Map<String, List<String>> headerFields() {
            if (response == null) return Collections.emptyMap();
            if (cachedHeaderFields != null) return cachedHeaderFields;
            Map<String, List<String>> out = new LinkedHashMap<>();
            String statusLine =
                    response.protocol().toString().toUpperCase(Locale.ROOT)
                            + " "
                            + response.code()
                            + (response.message().isEmpty() ? "" : " " + response.message());
            out.put(null, Collections.singletonList(statusLine));
            Headers headers = response.headers();
            Map<String, String> canonicalKey = new LinkedHashMap<>();
            for (int i = 0; i < headers.size(); i++) {
                String name = headers.name(i);
                String lower = name.toLowerCase(Locale.ROOT);
                String key = canonicalKey.get(lower);
                if (key == null) {
                    key = name;
                    canonicalKey.put(lower, key);
                }
                List<String> values = out.get(key);
                if (values == null) {
                    values = new ArrayList<>();
                    out.put(key, values);
                }
                values.add(headers.value(i));
            }
            cachedHeaderFields = Collections.unmodifiableMap(out);
            return cachedHeaderFields;
        }

        String headerField(String name) {
            if (response == null || name == null) return null;
            return response.header(name);
        }

        String headerField(int n) {
            if (response == null || n < 0) return null;
            if (n == 0) {
                List<String> status = headerFields().get(null);
                return status != null && !status.isEmpty() ? status.get(0) : null;
            }
            int idx = n - 1;
            Headers headers = response.headers();
            return idx < headers.size() ? headers.value(idx) : null;
        }

        String headerFieldKey(int n) {
            if (response == null || n <= 0) return null;
            int idx = n - 1;
            Headers headers = response.headers();
            return idx < headers.size() ? headers.name(idx) : null;
        }

        InputStream inputStream() throws IOException {
            if (response == null) throw new IOException("No HTTP response");
            if (response.code() >= 400) {
                throw new IOException("HTTP error code: " + response.code());
            }
            ResponseBody body = response.body();
            return body != null ? body.byteStream() : new ByteArrayInputStream(new byte[0]);
        }

        InputStream errorStream() {
            if (response == null || response.code() < 400) return null;
            ResponseBody body = response.body();
            return body != null ? body.byteStream() : null;
        }

        void disconnect() {
            disconnected = true;
            Call call = activeCall;
            if (call != null) {
                try {
                    call.cancel();
                } catch (Throwable ignored) {
                }
            }
            Response r = response;
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final class OkHttpHttpUrlConnection extends HttpURLConnection {
        private final AdapterCore core;

        OkHttpHttpUrlConnection(
                URL url, List<InetAddress> pinnedAddrs, boolean useDohPool, boolean forceDirect) {
            super(url);
            this.core = new AdapterCore(url, pinnedAddrs, useDohPool, forceDirect);
        }

        @Override
        public void connect() throws IOException {
            core.executeIfNeeded(
                    getRequestMethod(),
                    getConnectTimeout(),
                    getReadTimeout(),
                    getInstanceFollowRedirects());
        }

        @Override
        public void disconnect() {
            core.disconnect();
        }

        @Override
        public boolean usingProxy() {
            return !core.forceDirect && ProxyAddress.hasActiveHttpProxy(url);
        }

        @Override
        public void setRequestProperty(String key, String value) {
            core.setRequestProperty(key, value);
        }

        @Override
        public void addRequestProperty(String key, String value) {
            core.addRequestProperty(key, value);
        }

        @Override
        public String getRequestProperty(String key) {
            return core.getRequestProperty(key);
        }

        @Override
        public Map<String, List<String>> getRequestProperties() {
            return core.getRequestProperties();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return core.openOutputStream();
        }

        @Override
        public int getResponseCode() throws IOException {
            connect();
            return core.response.code();
        }

        @Override
        public String getResponseMessage() throws IOException {
            connect();
            return core.response.message();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            connect();
            return core.inputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return core.errorStream();
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            return core.headerFields();
        }

        @Override
        public String getHeaderField(String name) {
            return core.headerField(name);
        }

        @Override
        public String getHeaderField(int n) {
            return core.headerField(n);
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return core.headerFieldKey(n);
        }
    }

    private static final class OkHttpHttpsUrlConnection extends HttpsURLConnection {
        private final AdapterCore core;

        OkHttpHttpsUrlConnection(
                URL url, List<InetAddress> pinnedAddrs, boolean useDohPool, boolean forceDirect) {
            super(url);
            this.core = new AdapterCore(url, pinnedAddrs, useDohPool, forceDirect);
        }

        @Override
        public void setSSLSocketFactory(SSLSocketFactory sf) {
            if (sf == null) throw new IllegalArgumentException("SSLSocketFactory == null");
            super.setSSLSocketFactory(sf);
            core.explicitSslFactory = sf;
        }

        @Override
        public void setHostnameVerifier(HostnameVerifier v) {
            if (v == null) throw new IllegalArgumentException("HostnameVerifier == null");
            super.setHostnameVerifier(v);
            core.explicitHostnameVerifier = v;
        }

        @Override
        public void connect() throws IOException {
            core.executeIfNeeded(
                    getRequestMethod(),
                    getConnectTimeout(),
                    getReadTimeout(),
                    getInstanceFollowRedirects());
        }

        @Override
        public void disconnect() {
            core.disconnect();
        }

        @Override
        public boolean usingProxy() {
            return !core.forceDirect && ProxyAddress.hasActiveHttpProxy(url);
        }

        @Override
        public void setRequestProperty(String key, String value) {
            core.setRequestProperty(key, value);
        }

        @Override
        public void addRequestProperty(String key, String value) {
            core.addRequestProperty(key, value);
        }

        @Override
        public String getRequestProperty(String key) {
            return core.getRequestProperty(key);
        }

        @Override
        public Map<String, List<String>> getRequestProperties() {
            return core.getRequestProperties();
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return core.openOutputStream();
        }

        @Override
        public int getResponseCode() throws IOException {
            connect();
            return core.response.code();
        }

        @Override
        public String getResponseMessage() throws IOException {
            connect();
            return core.response.message();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            connect();
            return core.inputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return core.errorStream();
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            return core.headerFields();
        }

        @Override
        public String getHeaderField(String name) {
            return core.headerField(name);
        }

        @Override
        public String getHeaderField(int n) {
            return core.headerField(n);
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return core.headerFieldKey(n);
        }

        @Override
        public String getCipherSuite() {
            Handshake hs = core.response != null ? core.response.handshake() : null;
            return hs != null ? hs.cipherSuite().javaName() : null;
        }

        @Override
        public Certificate[] getLocalCertificates() {
            Handshake hs = core.response != null ? core.response.handshake() : null;
            if (hs == null || hs.localCertificates().isEmpty()) return null;
            return hs.localCertificates().toArray(new Certificate[0]);
        }

        @Override
        public Certificate[] getServerCertificates() throws SSLPeerUnverifiedException {
            Handshake hs = core.response != null ? core.response.handshake() : null;
            if (hs == null || hs.peerCertificates().isEmpty()) {
                throw new SSLPeerUnverifiedException("Peer not verified");
            }
            return hs.peerCertificates().toArray(new Certificate[0]);
        }

        @Override
        public Principal getPeerPrincipal() throws SSLPeerUnverifiedException {
            Handshake hs = core.response != null ? core.response.handshake() : null;
            if (hs == null || hs.peerPrincipal() == null) {
                throw new SSLPeerUnverifiedException("Peer not verified");
            }
            return hs.peerPrincipal();
        }

        @Override
        public Principal getLocalPrincipal() {
            Handshake hs = core.response != null ? core.response.handshake() : null;
            return hs != null ? hs.localPrincipal() : null;
        }
    }
}
