// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.Closeable;
import java.io.InputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small, bounded random-access reader for public, seekable progressive media. */
final class TvPreviewRangeFile implements Closeable {
    private static final int DEFAULT_BLOCK = 96 * 1024;
    private static final int PLAYBACK_BLOCK = 512 * 1024;
    private static final Pattern RANGE =
            Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+|\\*)", Pattern.CASE_INSENSITIVE);
    private final URL originalUrl;
    private URL url;
    private final Map<String, String> playbackHeaders;
    private final Budget budget;
    private volatile Budget activeCallBudget;
    private final Pages pages;
    private byte[] bytes = new byte[0];
    private long first, length = -1;
    private String validator;
    private int requests;
    private long deadline;

    /**
     * Keeps offset 0 (MP4/MKV header), the final two aligned EOF blocks (MKV Cues / MP4 trailing
     * moov), and recent aligned seek pages. Accessed only on the frame worker.
     */
    static final class Pages {
        private static final int MAX_RECENT_DEFAULT = 6;
        private static final int MAX_RECENT_PLAYBACK = 24;
        final String address;
        String validator;
        long length = -1;
        byte[] first;
        long secondHeaderOffset = -1;
        byte[] secondHeader;
        long tailFirstOffset = -1;
        byte[] tailFirst;
        long tailSecondOffset = -1;
        byte[] tailSecond;
        final LinkedHashMap<Long, byte[]> recent = new LinkedHashMap<>(28, .75f, true);

        Pages(String address) {
            this.address = address;
        }

        synchronized byte[] get(long at) {
            if (at == 0) return first;
            if (at > 0 && at == secondHeaderOffset && secondHeader != null) return secondHeader;
            if (at >= 0 && at == tailFirstOffset && tailFirst != null) return tailFirst;
            if (at >= 0 && at == tailSecondOffset && tailSecond != null) return tailSecond;
            return recent.get(at);
        }

        void put(long at, byte[] bytes, int blockSize) {
            put(at, bytes, blockSize, false);
        }

        synchronized void put(long at, byte[] bytes, int blockSize, boolean playbackMode) {
            if (at == 0) {
                first = bytes;
                return;
            }
            if (blockSize <= 0 || at % blockSize != 0) return;
            if (playbackMode && at == blockSize) {
                secondHeaderOffset = at;
                secondHeader = bytes;
                return;
            }
            if (length > 0) {
                long lastAligned = ((length - 1L) / blockSize) * blockSize;
                long prevAligned = lastAligned >= blockSize ? lastAligned - blockSize : -1L;
                if (at == lastAligned) {
                    tailFirstOffset = at;
                    tailFirst = bytes;
                    return;
                }
                if (prevAligned > 0 && at == prevAligned) {
                    tailSecondOffset = at;
                    tailSecond = bytes;
                    return;
                }
            }
            recent.put(at, bytes);
            int limit = playbackMode ? MAX_RECENT_PLAYBACK : MAX_RECENT_DEFAULT;
            while (recent.size() > limit) {
                recent.remove(recent.keySet().iterator().next());
            }
        }
    }

    static final class Budget {
        private static final java.util.concurrent.Executor DISCONNECT =
                java.util.concurrent.Executors.newSingleThreadExecutor(
                        task -> {
                            Thread thread = new Thread(task, "tv-preview-disconnect");
                            thread.setDaemon(true);
                            return thread;
                        });
        final String userAgent;
        final boolean seekHls;
        final boolean playbackMode;
        final boolean followRedirects;
        final int blockSize;
        final int maxRequests;
        final int timeoutMs;
        final long deadlineMs;
        final Map<String, String> playbackHeaders;
        private volatile int available = 4 * 1024 * 1024;
        private volatile boolean cancelled;
        private HttpURLConnection current;
        volatile Pages sharedPages;

        Budget() {
            this(null);
        }

        Budget(String userAgent) {
            this(userAgent, false);
        }

        Budget(String userAgent, boolean seekHls) {
            this(
                    userAgent,
                    seekHls,
                    false,
                    false,
                    4 * 1024 * 1024,
                    DEFAULT_BLOCK,
                    12,
                    1500,
                    3000L,
                    java.util.Collections.emptyMap(),
                    null);
        }

        private Budget(
                String userAgent,
                boolean seekHls,
                boolean playbackMode,
                boolean followRedirects,
                int budgetBytes,
                int blockSize,
                int maxRequests,
                int timeoutMs,
                long deadlineMs,
                Map<String, String> playbackHeaders,
                Pages sharedPages) {
            this.userAgent = userAgent;
            this.seekHls = seekHls;
            this.playbackMode = playbackMode;
            this.followRedirects = followRedirects;
            this.available = budgetBytes;
            this.blockSize = blockSize;
            this.maxRequests = maxRequests;
            this.timeoutMs = timeoutMs;
            this.deadlineMs = deadlineMs;
            this.playbackHeaders =
                    playbackHeaders == null ? java.util.Collections.emptyMap() : playbackHeaders;
            this.sharedPages = sharedPages;
        }

        static Budget forPlayback(
                String userAgent, boolean seekHls, Map<String, String> headers, Pages reusedPages) {
            return new Budget(
                    userAgent,
                    seekHls,
                    true,
                    true,
                    24 * 1024 * 1024,
                    PLAYBACK_BLOCK,
                    48,
                    3500,
                    6500L,
                    headers,
                    reusedPages);
        }

        static Budget forWarmup(
                String userAgent, boolean seekHls, Map<String, String> headers, Pages reusedPages) {
            return new Budget(
                    userAgent,
                    seekHls,
                    true,
                    true,
                    32 * 1024 * 1024,
                    PLAYBACK_BLOCK,
                    48,
                    4500,
                    15000L,
                    headers,
                    reusedPages);
        }

        void refillForNextFrame() {
            if (!cancelled && playbackMode) {
                available = Math.max(available, 12 * 1024 * 1024);
            }
        }

        boolean active() {
            return !cancelled && available > 0;
        }

        boolean cancelled() {
            return cancelled;
        }

        synchronized void attach(HttpURLConnection connection) throws IOException {
            if (cancelled) throw new IOException("Preview cancelled");
            current = connection;
        }

        synchronized void detach(HttpURLConnection connection) {
            if (current == connection) current = null;
        }

        synchronized void cancel() {
            cancelled = true;
            HttpURLConnection pending = current;
            current = null;
            if (pending != null) DISCONNECT.execute(pending::disconnect);
        }

        void charge(int bytes) throws IOException {
            if (cancelled || bytes > available) throw new IOException("Preview budget exhausted");
            available -= bytes;
        }
    }

    TvPreviewRangeFile(URL url, Budget budget) {
        this(url, budget, java.util.Collections.emptyMap());
    }

    TvPreviewRangeFile(URL url, Budget budget, Map<String, String> playbackHeaders) {
        this.playbackHeaders = playbackHeaders;
        this.originalUrl = url;
        this.url = url;
        this.budget = budget;
        this.deadline = System.nanoTime() + budget.deadlineMs * 1_000_000L;
        String address = url.toExternalForm();
        Pages shared = budget.sharedPages;
        pages = shared != null && address.equals(shared.address) ? shared : new Pages(address);
        length = pages.length;
        validator = pages.validator;
    }

    static boolean isPublicFile(String address, Map<String, String> headers) {
        if (address == null) return false;
        if (headers != null)
            for (String name : headers.keySet()) {
                if (!"User-Agent".equalsIgnoreCase(name) && !"Accept".equalsIgnoreCase(name))
                    return false;
            }
        try {
            URI uri = URI.create(address);
            String path = uri.getPath().toLowerCase(Locale.ROOT);
            return ("http".equalsIgnoreCase(uri.getScheme())
                            || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && (path.endsWith(".mp4") || path.endsWith(".m4v"))
                    && !path.contains("/proxy/")
                    && !path.contains("/stream/");
        } catch (RuntimeException e) {
            return false;
        }
    }

    // Called only for the URL selected by an active, unprotected playback session.
    static boolean isPlaybackFile(String address) {
        try {
            URI uri = URI.create(address);
            String path = uri.getPath().toLowerCase(Locale.ROOT);
            return ("http".equalsIgnoreCase(uri.getScheme())
                            || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getRawFragment() == null
                    && (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mkv"));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /**
     * Broader eligibility for an active VOD playback URL (including Emby /Videos/.../stream,
     * netdisk direct download links, AList, and local proxy streams without a literal .mp4 suffix).
     */
    static boolean isPlaybackMedia(String address, String declaredMime) {
        if (isPlaybackFile(address)) return true;
        if (address == null || address.isEmpty()) return false;
        try {
            URI uri = URI.create(address);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                return false;
            }
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            if (path.endsWith(".m3u8")
                    || path.endsWith(".mpd")
                    || path.endsWith(".ism")
                    || path.endsWith(".iso")
                    || path.contains("/bluray/")) {
                return false;
            }
            String mime = declaredMime == null ? "" : declaredMime.toLowerCase(Locale.ROOT);
            if (mime.contains("mpegurl") || mime.contains("dash+xml")) return false;
            if (path.endsWith(".mov")
                    || path.endsWith(".webm")
                    || path.endsWith(".ts")
                    || path.endsWith(".flv")
                    || path.endsWith(".avi")) {
                return true;
            }
            if (mime.startsWith("video/")
                    || "application/octet-stream".equals(mime)
                    || path.contains("/stream")
                    || path.contains("/proxy")
                    || path.contains("/download")
                    || path.contains("/file/")
                    || path.contains("/videos/")) {
                return true;
            }
            // Active VOD URLs from cloud drives/CDNs often omit file extensions on the path.
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    void setActiveCallBudget(Budget callBudget) {
        this.activeCallBudget = callBudget;
        if (callBudget != null && budget.playbackMode && !budget.cancelled) {
            budget.refillForNextFrame();
            requests = 0;
            deadline = System.nanoTime() + callBudget.deadlineMs * 1_000_000L;
        }
    }

    private Budget effectiveBudget() {
        Budget call = activeCallBudget;
        return call != null ? call : budget;
    }

    long size() throws IOException {
        if (budget.cancelled || (activeCallBudget != null && activeCallBudget.cancelled))
            throw new IOException("Cancelled");
        if (length < 0) fetch(0);
        return length;
    }

    int read(long position, byte[] dest, int offset, int count) throws IOException {
        if (position < 0 || offset < 0 || count < 0 || count > dest.length - offset)
            throw new IOException("Bad range");
        if (budget.cancelled || (activeCallBudget != null && activeCallBudget.cancelled))
            throw new IOException("Cancelled");
        if (count == 0) return 0;
        if (length >= 0 && position >= length) return -1;
        if (position < first || position - first >= bytes.length) {
            int blockSize = budget.blockSize;
            long base = position - position % blockSize;
            byte[] page = pages.get(base);
            if (page != null && position - base < page.length) {
                first = base;
                bytes = page;
            } else {
                long fetchAt = page == null ? base : position;
                // On random mid-file seeks in playbackMode, if the target lies near the tail of
                // an uncached 512 KiB block (<256 KiB remaining) and outside the pinned first-2
                // header and last-2 EOF Cues blocks, start the 512 KiB Range read on a 64 KiB
                // boundary right before position so a 4K IDR keyframe fits in 1 single RTT.
                if (budget.playbackMode
                        && page == null
                        && length > 0
                        && position >= 2L * blockSize
                        && (base + blockSize) - position < 256L * 1024L) {
                    long lastAligned = length > 0 ? ((length - 1L) / blockSize) * blockSize : -1L;
                    long prevAligned = lastAligned >= blockSize ? lastAligned - blockSize : -1L;
                    boolean inTailZone =
                            lastAligned >= 0 && (base == lastAligned || base == prevAligned);
                    if (!inTailZone) {
                        fetchAt = (position / (64L * 1024L)) * (64L * 1024L);
                    }
                }
                fetch(fetchAt);
                if (position >= length) return -1;
                // Some servers honor Range with fewer bytes than requested.
                if (position - first >= bytes.length) fetch(position);
            }
        }
        int start = (int) (position - first);
        int n = Math.min(count, bytes.length - start);
        System.arraycopy(bytes, start, dest, offset, n);
        return n;
    }

    void resetFrameBudget() {
        if (budget.playbackMode && !budget.cancelled) {
            budget.refillForNextFrame();
            requests = 0;
            deadline = System.nanoTime() + budget.deadlineMs * 1_000_000L;
        }
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String bare = host.trim();
        if ("::1".equals(bare)) return true;
        if (bare.startsWith("[")) {
            int close = bare.indexOf(']');
            if (close < 0) return false;
            bare = bare.substring(0, close + 1);
        } else {
            int colon = bare.indexOf(':');
            if (colon >= 0) bare = bare.substring(0, colon);
        }
        return "127.0.0.1".equals(bare)
                || "localhost".equalsIgnoreCase(bare)
                || "[::1]".equals(bare);
    }

    static HttpURLConnection openHttpConnection(URL url) throws IOException {
        if (url != null && isLoopbackHost(url.getHost())) {
            return (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
        }
        return (HttpURLConnection) url.openConnection();
    }

    /**
     * Filters and sanitizes playback headers for a preview target URL. Never forwards raw {@code
     * Origin} to a loopback LocalProxy listener (which rejects cross-origin requests with HTTP
     * 403); rewrites it to {@code X-Movie-Origin} and attaches {@code X-Movie-Chunked-Client: 1}.
     */
    static boolean isSameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        String pa = a.getProtocol();
        String pb = b.getProtocol();
        String ha = a.getHost();
        String hb = b.getHost();
        if (pa == null || pb == null || ha == null || hb == null) return false;
        if (!pa.equalsIgnoreCase(pb) || !ha.equalsIgnoreCase(hb)) return false;
        int portA = a.getPort() > 0 ? a.getPort() : a.getDefaultPort();
        int portB = b.getPort() > 0 ? b.getPort() : b.getDefaultPort();
        return portA == portB;
    }

    static boolean isSafeRedirectTarget(URL initialUrl, URL nextUrl) {
        if (nextUrl == null || nextUrl.getHost() == null || nextUrl.getUserInfo() != null) {
            return false;
        }
        String proto = nextUrl.getProtocol();
        if (!("http".equalsIgnoreCase(proto) || "https".equalsIgnoreCase(proto))) {
            return false;
        }
        boolean initialLoopback = initialUrl != null && isLoopbackHost(initialUrl.getHost());
        boolean nextLoopback = isLoopbackHost(nextUrl.getHost());
        // Never let an external HTTP/HTTPS media host redirect to loopback services.
        return initialLoopback || !nextLoopback;
    }

    static Map<String, String> sanitizeHeadersForTarget(
            URL targetUrl, Map<String, String> playbackHeaders, boolean playbackMode) {
        return sanitizeHeadersForTarget(targetUrl, playbackHeaders, playbackMode, true);
    }

    static Map<String, String> sanitizeHeadersForTarget(
            URL targetUrl,
            Map<String, String> playbackHeaders,
            boolean playbackMode,
            boolean includeCredentials) {
        Map<String, String> out = new LinkedHashMap<>();
        boolean loopback = targetUrl != null && isLoopbackHost(targetUrl.getHost());
        if (playbackHeaders != null) {
            for (Map.Entry<String, String> entry : playbackHeaders.entrySet()) {
                String name = entry.getKey();
                String value = entry.getValue();
                if (name == null || value == null || value.isEmpty()) continue;
                if ("Origin".equalsIgnoreCase(name)) {
                    if (loopback) {
                        out.put("X-Movie-Origin", value);
                    } else if (includeCredentials) {
                        out.put(name, value);
                    }
                } else if ("User-Agent".equalsIgnoreCase(name)
                        || "Referer".equalsIgnoreCase(name)
                        || "Accept".equalsIgnoreCase(name)) {
                    out.put(name, value);
                } else if (includeCredentials
                        && ("Authorization".equalsIgnoreCase(name)
                                || "Cookie".equalsIgnoreCase(name)
                                || (playbackMode
                                        && ("X-Emby-Token".equalsIgnoreCase(name)
                                                || "X-MediaBrowser-Token"
                                                        .equalsIgnoreCase(name))))) {
                    out.put(name, value);
                }
            }
        }
        if (loopback) {
            out.put("X-Movie-Chunked-Client", "1");
        }
        return out;
    }

    private void fetch(long at) throws IOException {
        Budget ioBudget = effectiveBudget();
        if (System.nanoTime() > deadline
                || !budget.active()
                || !ioBudget.active()
                || ++requests > budget.maxRequests)
            throw new IOException("Preview budget exhausted");
        int limit = Math.min(budget.blockSize, Math.min(budget.available, ioBudget.available));
        long end = at + limit - 1;
        if (length >= 0) end = Math.min(end, length - 1);
        URL targetUrl = url;
        int hops = 0;
        boolean retriedExpiredRedirect = false;
        while (true) {
            HttpURLConnection con = openHttpConnection(targetUrl);
            boolean keepAliveClean = false;
            try {
                ioBudget.attach(con);
                if (ioBudget != budget) budget.attach(con);
                con.setConnectTimeout(budget.timeoutMs);
                con.setReadTimeout(budget.timeoutMs);
                con.setInstanceFollowRedirects(false);
                con.setUseCaches(false);
                boolean sameOrigin = isSameOrigin(originalUrl, targetUrl);
                Map<String, String> safeHeaders =
                        sanitizeHeadersForTarget(
                                targetUrl, playbackHeaders, budget.playbackMode, sameOrigin);
                for (Map.Entry<String, String> entry : safeHeaders.entrySet()) {
                    con.setRequestProperty(entry.getKey(), entry.getValue());
                }
                con.setRequestProperty("Range", "bytes=" + at + "-" + end);
                con.setRequestProperty("Accept-Encoding", "identity");
                if (budget.userAgent != null)
                    con.setRequestProperty("User-Agent", budget.userAgent);
                if (validator != null && !budget.playbackMode)
                    con.setRequestProperty("If-Range", validator);
                int status = con.getResponseCode();
                if (budget.followRedirects
                        && hops < 4
                        && (status == 301
                                || status == 302
                                || status == 303
                                || status == 307
                                || status == 308)) {
                    String loc = con.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty())
                        throw new IOException("Range unavailable");
                    URL nextUrl = new URL(targetUrl, loc.trim());
                    if (!isSafeRedirectTarget(originalUrl, nextUrl)) {
                        throw new IOException("Unsafe redirect");
                    }
                    targetUrl = nextUrl;
                    url = nextUrl;
                    hops++;
                    continue;
                }
                if (budget.playbackMode
                        && !retriedExpiredRedirect
                        && (status == 401 || status == 403 || status == 410)
                        && targetUrl != originalUrl
                        && !targetUrl.equals(originalUrl)) {
                    // Signed CDN redirect target may have expired; re-resolve once from
                    // originalUrl.
                    retriedExpiredRedirect = true;
                    targetUrl = originalUrl;
                    url = originalUrl;
                    hops = 0;
                    continue;
                }
                String coding = con.getHeaderField("Content-Encoding");
                if (coding != null && !"identity".equalsIgnoreCase(coding)) {
                    throw new IOException("Invalid range");
                }
                long start;
                long last;
                long total;
                boolean fullResponseBody;
                if (status == 206) {
                    String range = con.getHeaderField("Content-Range");
                    Matcher m = RANGE.matcher(range != null ? range : "");
                    if (!m.matches()) throw new IOException("Invalid range");
                    start = Long.parseLong(m.group(1));
                    last = Long.parseLong(m.group(2));
                    String totalGroup = m.group(3);
                    if ("*".equals(totalGroup)) {
                        if (!budget.playbackMode) throw new IOException("Invalid range");
                        total = length >= 0 ? length : (last + 1L);
                    } else {
                        total = Long.parseLong(totalGroup);
                    }
                    if (start != at
                            || last < at
                            || last > end
                            || total <= last
                            || (length >= 0 && !"*".equals(totalGroup) && length != total))
                        throw new IOException("Inconsistent range");
                    fullResponseBody = true;
                } else if (status == 200 && budget.playbackMode && at == 0) {
                    long cl = -1L;
                    String clHeader = con.getHeaderField("Content-Length");
                    if (clHeader != null) {
                        try {
                            cl = Long.parseLong(clHeader.trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    if (cl <= 0) throw new IOException("Range unavailable");
                    start = 0L;
                    last = Math.min(end, cl - 1L);
                    total = cl;
                    fullResponseBody = (last + 1L == cl);
                } else {
                    throw new IOException("Range unavailable");
                }
                String etag = con.getHeaderField("ETag");
                String version =
                        etag != null && !etag.startsWith("W/")
                                ? etag
                                : con.getHeaderField("Last-Modified");
                if (!budget.playbackMode
                        && length >= 0
                        && (validator == null ? version != null : !validator.equals(version)))
                    throw new IOException("Media changed");
                if (validator == null) validator = version;
                byte[] part = new byte[(int) (last - start + 1)];
                budget.available -= part.length;
                if (ioBudget != budget) ioBudget.available -= part.length;
                try (InputStream input = con.getInputStream()) {
                    int received = 0;
                    while (received < part.length) {
                        if (budget.cancelled || ioBudget.cancelled || System.nanoTime() > deadline)
                            throw new IOException("Preview expired");
                        int n = input.read(part, received, part.length - received);
                        if (n <= 0) throw new IOException("Truncated preview range");
                        received += n;
                    }
                }
                // In active playback mode, preserve HTTP/1.1 keep-alive sockets only when the
                // server's exact Content-Length matches the drained byte count so the socket
                // returns cleanly to the pool without unread trailing bytes.
                long respCl = -1L;
                String respClHeader = con.getHeaderField("Content-Length");
                if (respClHeader != null) {
                    try {
                        respCl = Long.parseLong(respClHeader.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
                keepAliveClean =
                        budget.playbackMode
                                && fullResponseBody
                                && respCl == (long) part.length
                                && !budget.cancelled
                                && !ioBudget.cancelled;
                length = total;
                pages.length = total;
                first = at;
                bytes = part;
                pages.put(at, part, budget.blockSize, budget.playbackMode);
                // Without an entity validator only reuse pages inside this retriever unless in
                // active playback mode for the same session.
                if (validator != null || budget.playbackMode) {
                    pages.validator = validator;
                    pages.length = total;
                    budget.sharedPages = pages;
                }
                return;
            } catch (NumberFormatException malformed) {
                throw new IOException("Invalid range", malformed);
            } finally {
                if (ioBudget != budget) budget.detach(con);
                ioBudget.detach(con);
                if (!keepAliveClean) {
                    con.disconnect();
                }
            }
        }
    }

    @Override
    public void close() {
        bytes = new byte[0];
    }
}
