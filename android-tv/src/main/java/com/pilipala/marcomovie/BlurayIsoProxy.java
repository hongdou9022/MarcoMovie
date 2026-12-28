package com.pilipala.marcomovie;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On-demand Blu-ray / DVD / video {@code .iso} streaming proxy for Android TV.
 *
 * <p>Optimized for high-latency cloud-drive HTTP proxies (e.g. Quark/UC/FTY local proxies and
 * AList/Emby/WebDAV streams) and 32-bit low-RAM TV boxes:
 *
 * <ul>
 *   <li>Fast-paths disguised container files (MKV/MP4/TS/M2TS/AVI/FLV renamed to {@code .iso}) on
 *       the very first block read so they stream directly without overhead.
 *   <li>Mounts UDF 2.50 (ECMA-167, including Type 2 Metadata Partitions) and ISO-9660 / Joliet
 *       (ECMA-119) volumes using aligned {@code 256 KiB} block-cached Range reads (capped at 6 MiB
 *       on TV) with full 64-bit {@code long} offsets for multi-gigabyte UHD discs.
 *   <li>Parses {@code BDMV/PLAYLIST/*.mpls} (filtering suspected fake loop playlists), falls back
 *       to largest {@code BDMV/STREAM/*.m2ts}, DVD {@code VIDEO_TS/VTS_XX_1..9.VOB}, or largest
 *       embedded video file, and serves a clean virtual HTTP 206 byte stream using continuous
 *       single-connection extent streaming.
 * </ul>
 */
final class BlurayIsoProxy implements Closeable {
    static final int SECTOR_SIZE = 2048;
    static final int MOUNT_BLOCK_SIZE = 256 * 1024;
    static final int MAX_CACHED_MOUNT_BLOCKS = 24;
    static final long DEFAULT_MOUNT_TIMEOUT_MS = 25_000L;
    private static final int STREAM_COPY_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_CONCURRENT_REQUESTS = 16;
    private static final int MAX_REDIRECTS = 8;

    private static final Set<String> ORIGIN_BOUND_HEADERS =
            Collections.unmodifiableSet(
                    new HashSet<>(
                            Arrays.asList(
                                    "authorization",
                                    "proxy-authorization",
                                    "cookie",
                                    "cookie2",
                                    "x-api-key",
                                    "x-auth-token",
                                    "x-emby-token",
                                    "x-mediabrowser-token",
                                    "x-plex-token")));

    private static final Pattern CONTENT_RANGE_TOTAL_PATTERN =
            Pattern.compile("^bytes\\s+\\d+-\\d+/(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_RANGE_DETAIL_PATTERN =
            Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DVD_VOB_PATTERN =
            Pattern.compile("^VTS_(\\d{2})_([1-9])\\.VOB$", Pattern.CASE_INSENSITIVE);
    private static final String QUARK_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "quark-cloud-drive/3.14.2 Chrome/112.0.5615.165 Electron/24.1.3.8 "
                    + "Safari/537.36 Channel/pckk_other_ch";
    private static final long MAX_HTTP_200_SKIP_BYTES = 2L * 1024L * 1024L;
    private static final int MAX_ACTIVE_LEASES = 8;
    private static final int MAX_SERVE_HEADER_BYTES = 32 * 1024;
    private static final int MAX_SERVE_HEADER_COUNT = 64;
    private static final long MAX_UDF_FILE_SIZE = 1L << 42;
    private static final int MAX_UDF_AED_VISITS = 32;
    private static final int MAX_UDF_EXTENTS = 4096;
    private static final int MAX_DIR_ENTRIES = 16_384;

    interface CancelCheck {
        boolean isCancelled();
    }

    static final class BlurayIsoException extends IOException {
        final String code;

        BlurayIsoException(String code, String message) {
            super(message);
            this.code = code == null ? "iso_error" : code;
        }
    }

    static final class IsoExtent {
        final long isoOffset;
        final long length;

        IsoExtent(long isoOffset, long length) {
            this.isoOffset = isoOffset;
            this.length = length;
        }
    }

    static final class IsoFileEntry {
        final String name;
        final long size;
        final List<IsoExtent> extents;
        final byte[] inlineData;

        IsoFileEntry(String name, long size, List<IsoExtent> extents, byte[] inlineData) {
            this.name = name;
            this.size = size;
            this.extents =
                    extents == null
                            ? Collections.<IsoExtent>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(extents));
            this.inlineData = inlineData;
        }
    }

    static final class IsoDirEntry {
        final String name;
        final boolean isDir;
        final IsoFileEntry file;

        IsoDirEntry(String name, boolean isDir, IsoFileEntry file) {
            this.name = name;
            this.isDir = isDir;
            this.file = file;
        }
    }

    static final class VirtualSegment {
        final long virtualStart;
        final long virtualEnd;
        final IsoFileEntry file;

        VirtualSegment(long virtualStart, long virtualEnd, IsoFileEntry file) {
            this.virtualStart = virtualStart;
            this.virtualEnd = virtualEnd;
            this.file = file;
        }
    }

    static final class PlaylistResolution {
        final String playlistName;
        final List<IsoFileEntry> files;
        final long totalBytes;
        final String fileExt;
        final String contentType;
        final double durationSeconds;
        final Map<Integer, String> pidLanguages;
        final int primaryVideoCodingType;
        final boolean hasDolbyVision;

        PlaylistResolution(
                String playlistName,
                List<IsoFileEntry> files,
                long totalBytes,
                String fileExt,
                String contentType,
                double durationSeconds) {
            this(
                    playlistName,
                    files,
                    totalBytes,
                    fileExt,
                    contentType,
                    durationSeconds,
                    Collections.<Integer, String>emptyMap(),
                    0,
                    false);
        }

        PlaylistResolution(
                String playlistName,
                List<IsoFileEntry> files,
                long totalBytes,
                String fileExt,
                String contentType,
                double durationSeconds,
                Map<Integer, String> pidLanguages,
                int primaryVideoCodingType) {
            this(
                    playlistName,
                    files,
                    totalBytes,
                    fileExt,
                    contentType,
                    durationSeconds,
                    pidLanguages,
                    primaryVideoCodingType,
                    false);
        }

        PlaylistResolution(
                String playlistName,
                List<IsoFileEntry> files,
                long totalBytes,
                String fileExt,
                String contentType,
                double durationSeconds,
                Map<Integer, String> pidLanguages,
                int primaryVideoCodingType,
                boolean hasDolbyVision) {
            this.playlistName = playlistName;
            this.files = Collections.unmodifiableList(new ArrayList<>(files));
            this.totalBytes = totalBytes;
            this.fileExt = fileExt;
            this.contentType = contentType;
            this.durationSeconds = durationSeconds;
            this.pidLanguages =
                    pidLanguages == null || pidLanguages.isEmpty()
                            ? Collections.<Integer, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(pidLanguages));
            this.primaryVideoCodingType = primaryVideoCodingType;
            this.hasDolbyVision = hasDolbyVision;
        }
    }

    interface IsoRangeReader extends Closeable {
        long totalLength() throws IOException;

        byte[] readAt(long offset, int length) throws IOException;

        void streamRange(
                long isoOffset,
                long length,
                OutputStream out,
                AtomicBoolean cancelled,
                Set<HttpURLConnection> activeConns)
                throws IOException;

        @Override
        void close();
    }

    static final class LocalFileIsoReader implements IsoRangeReader {
        private final File file;
        private RandomAccessFile raf;
        private long cachedLength = -1L;
        private volatile boolean closed;

        LocalFileIsoReader(File file) {
            this.file = file;
        }

        private synchronized RandomAccessFile ensureOpen() throws IOException {
            if (closed) throw new IOException("ISO reader closed");
            if (raf != null) return raf;
            if (file == null || !file.isFile()) {
                throw new IOException("ISO 文件不存在");
            }
            raf = new RandomAccessFile(file, "r");
            cachedLength = raf.length();
            return raf;
        }

        @Override
        public synchronized long totalLength() throws IOException {
            ensureOpen();
            return cachedLength;
        }

        @Override
        public synchronized byte[] readAt(long offset, int length) throws IOException {
            if (closed || offset < 0L || length <= 0) return new byte[0];
            RandomAccessFile f = ensureOpen();
            if (offset >= cachedLength) return new byte[0];
            int want = (int) Math.min(length, cachedLength - offset);
            f.seek(offset);
            byte[] buf = new byte[want];
            int total = 0;
            while (total < want) {
                int n = f.read(buf, total, want - total);
                if (n < 0) break;
                total += n;
            }
            return total == want ? buf : Arrays.copyOf(buf, total);
        }

        @Override
        public void streamRange(
                long isoOffset,
                long length,
                OutputStream out,
                AtomicBoolean cancelled,
                Set<HttpURLConnection> activeConns)
                throws IOException {
            if (closed || isoOffset < 0L || length <= 0L) return;
            try (RandomAccessFile local = new RandomAccessFile(file, "r")) {
                long total = local.length();
                if (isoOffset >= total) {
                    throw new EOFException(
                            "ISO local stream offset past EOF: offset="
                                    + isoOffset
                                    + " total="
                                    + total);
                }
                long remaining = length;
                local.seek(isoOffset);
                byte[] buf = new byte[STREAM_COPY_BUFFER_BYTES];
                while (remaining > 0L && !closed && !cancelled.get()) {
                    int take = (int) Math.min(buf.length, remaining);
                    int n = local.read(buf, 0, take);
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    remaining -= n;
                }
                if (remaining > 0L && !closed && !cancelled.get()) {
                    throw new EOFException("ISO local stream truncated: remaining=" + remaining);
                }
            }
        }

        @Override
        public synchronized void close() {
            closed = true;
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
                raf = null;
            }
        }
    }

    static final class HttpRangeIsoReader implements IsoRangeReader {
        private static final class CachedRedirect {
            final URI uri;
            final boolean crossedOrigin;
            final boolean leftVendorCloud;

            CachedRedirect(URI uri, boolean crossedOrigin, boolean leftVendorCloud) {
                this.uri = uri;
                this.crossedOrigin = crossedOrigin;
                this.leftVendorCloud = leftVendorCloud;
            }
        }

        private final URI initialUri;
        private final Map<String, String> headers;
        private final boolean allowPrivateOrigin;
        private volatile CachedRedirect resolvedRedirect;
        private volatile long totalLength = -1L;
        private volatile boolean closed;
        private volatile long readDeadlineMs = Long.MAX_VALUE;
        private final Set<HttpURLConnection> inflightConns =
                Collections.newSetFromMap(new ConcurrentHashMap<HttpURLConnection, Boolean>());

        void setReadDeadlineMs(long deadlineMs) {
            this.readDeadlineMs = deadlineMs;
        }

        private int clampTimeoutToDeadline(int baseMs) throws IOException {
            long deadline = readDeadlineMs;
            if (deadline == Long.MAX_VALUE) return baseMs;
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0L) {
                throw new IOException("ISO 元数据解析超时");
            }
            return (int) Math.max(250L, Math.min(baseMs, remaining));
        }

        private void detachConn(HttpURLConnection conn, Set<HttpURLConnection> activeConns) {
            if (conn == null) return;
            inflightConns.remove(conn);
            if (activeConns != null) activeConns.remove(conn);
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }

        HttpRangeIsoReader(String url, Map<String, String> headers) {
            String normalized = ProxyAddress.normalizeMediaHttpUrl(url.trim());
            this.initialUri = URI.create(normalized);
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.allowPrivateOrigin = isPrivateOrLoopbackHost(initialUri.getHost());
        }

        static boolean sameOrigin(URI a, URI b) {
            if (a == null || b == null) return false;
            String sa = a.getScheme() == null ? "" : a.getScheme().toLowerCase(Locale.ROOT);
            String sb = b.getScheme() == null ? "" : b.getScheme().toLowerCase(Locale.ROOT);
            if (!sa.equals(sb)) return false;
            String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
            String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
            if (!ha.equals(hb)) return false;
            int pa = a.getPort() > 0 ? a.getPort() : ("https".equals(sa) ? 443 : 80);
            int pb = b.getPort() > 0 ? b.getPort() : ("https".equals(sb) ? 443 : 80);
            return pa == pb;
        }

        static boolean isPrivateOrLoopbackHost(String host) {
            if (host == null || host.trim().isEmpty()) return false;
            String h = host.trim().toLowerCase(Locale.ROOT);
            while (h.endsWith(".")) {
                h = h.substring(0, h.length() - 1);
            }
            if (h.startsWith("[") && h.endsWith("]") && h.length() >= 2) {
                h = h.substring(1, h.length() - 1);
            }
            int zoneIdx = h.indexOf('%');
            if (zoneIdx > 0) {
                h = h.substring(0, zoneIdx);
            }
            if (h.isEmpty()) return false;
            if (ProxyAddress.isLoopbackHost(h)
                    || "localhost".equals(h)
                    || h.endsWith(".localhost")
                    || "0.0.0.0".equals(h)) {
                return true;
            }
            if (h.indexOf(':') >= 0) {
                // Literal IPv6 address (never triggers DNS when restricted to hex/colon/dot).
                for (int i = 0; i < h.length(); i++) {
                    char c = h.charAt(i);
                    boolean ok =
                            (c >= '0' && c <= '9')
                                    || (c >= 'a' && c <= 'f')
                                    || c == ':'
                                    || c == '.';
                    if (!ok) return true;
                }
                try {
                    InetAddress addr = InetAddress.getByName(h);
                    return isPrivateOrLoopbackAddress(addr);
                } catch (Exception ignored) {
                    return true;
                }
            }
            // Check IPv4 / non-canonical numeric/octal/hex IP literals without DNS lookups.
            String[] parts = h.split("\\.", -1);
            boolean allNumericOrHex = parts.length >= 1;
            for (String p : parts) {
                if (p.isEmpty()) {
                    allNumericOrHex = false;
                    break;
                }
                boolean hex = p.startsWith("0x");
                int start = hex ? 2 : 0;
                if (start >= p.length()) {
                    allNumericOrHex = false;
                    break;
                }
                for (int i = start; i < p.length(); i++) {
                    char c = p.charAt(i);
                    boolean ok = (c >= '0' && c <= '9') || (hex && c >= 'a' && c <= 'f');
                    if (!ok) {
                        allNumericOrHex = false;
                        break;
                    }
                }
                if (!allNumericOrHex) break;
            }
            if (allNumericOrHex) {
                if (parts.length != 4) {
                    // Reject shorthand IPv4 / integer IP literals (e.g. 127.1, 2130706433,
                    // 0x7f000001).
                    return true;
                }
                int[] octets = new int[4];
                for (int i = 0; i < 4; i++) {
                    String p = parts[i];
                    if (p.startsWith("0x") || (p.length() > 1 && p.startsWith("0"))) {
                        // Treat octal/hex IPv4 literals as non-public to prevent SSRF bypasses.
                        return true;
                    }
                    try {
                        int v = Integer.parseInt(p);
                        if (v < 0 || v > 255) return true;
                        octets[i] = v;
                    } catch (NumberFormatException ignored) {
                        return true;
                    }
                }
                return isPrivateOrLoopbackIpv4(octets[0], octets[1]);
            }
            return false;
        }

        private static boolean isPrivateOrLoopbackIpv4(int b0, int b1) {
            if (b0 == 0 || b0 == 10 || b0 == 127) return true;
            if (b0 == 169 && b1 == 254) return true;
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
            if (b0 == 192 && b1 == 168) return true;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true; // RFC 6598 CGNAT
            return b0 >= 224; // Multicast / reserved
        }

        private static boolean isPrivateOrLoopbackAddress(InetAddress addr) {
            if (addr == null) return true;
            if (addr.isAnyLocalAddress()
                    || addr.isLoopbackAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isSiteLocalAddress()
                    || addr.isMulticastAddress()) {
                return true;
            }
            byte[] raw = addr.getAddress();
            if (raw.length == 4) {
                return isPrivateOrLoopbackIpv4(raw[0] & 0xFF, raw[1] & 0xFF);
            }
            if (raw.length == 16) {
                int b0 = raw[0] & 0xFF;
                int b1 = raw[1] & 0xFF;
                // IPv6 ULA fc00::/7 or link-local fe80::/10
                if ((b0 & 0xFE) == 0xFC) return true;
                if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return true;
                // IPv4-mapped / IPv4-compatible / NAT64 embedded IPv4
                boolean allZeroPrefix = true;
                for (int i = 0; i < 10; i++) {
                    if (raw[i] != 0) {
                        allZeroPrefix = false;
                        break;
                    }
                }
                if (allZeroPrefix
                        && (((raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF)
                                || (raw[10] == 0 && raw[11] == 0))) {
                    return isPrivateOrLoopbackIpv4(raw[12] & 0xFF, raw[13] & 0xFF);
                }
                // RFC 6052 Well-Known NAT64 prefix 64:ff9b::/96 (embedded IPv4 in bytes 12..15)
                if ((raw[0] & 0xFF) == 0x00
                        && (raw[1] & 0xFF) == 0x64
                        && (raw[2] & 0xFF) == 0xFF
                        && (raw[3] & 0xFF) == 0x9B
                        && raw[4] == 0
                        && raw[5] == 0
                        && raw[6] == 0
                        && raw[7] == 0
                        && raw[8] == 0
                        && raw[9] == 0
                        && raw[10] == 0
                        && raw[11] == 0) {
                    return isPrivateOrLoopbackIpv4(raw[12] & 0xFF, raw[13] & 0xFF);
                }
            }
            return false;
        }

        private boolean isAllowedTarget(URI current, URI next) {
            if (next == null) return false;
            String scheme =
                    next.getScheme() == null ? "" : next.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return false;
            String nextHost = next.getHost();
            if (nextHost == null || nextHost.isEmpty() || next.getUserInfo() != null) {
                return false;
            }
            if (sameOrigin(next, initialUri)) {
                return true;
            }
            boolean trustedPrivateHop =
                    allowPrivateOrigin
                            && current != null
                            && isPrivateOrLoopbackHost(current.getHost());
            if (isPrivateOrLoopbackHost(nextHost)) {
                return trustedPrivateHop;
            }
            if (trustedPrivateHop) {
                return true;
            }
            // Defend against DNS rebinding / public-hostname -> private-IP redirects
            // (e.g. 127.0.0.1.nip.io or localtest.me).
            try {
                InetAddress[] resolved = InetAddress.getAllByName(nextHost);
                if (resolved == null || resolved.length == 0) return false;
                for (InetAddress addr : resolved) {
                    if (isPrivateOrLoopbackAddress(addr)) return false;
                }
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }

        private static boolean isBaiduHost(String host) {
            return host != null && (host.endsWith(".baidu.com") || host.endsWith(".baidupcs.com"));
        }

        private static String filterScopedVendorCookie(String targetHost, String rawCookie) {
            if (targetHost == null || rawCookie == null || rawCookie.trim().isEmpty()) return "";
            boolean isQuark = targetHost.endsWith(".quark.cn");
            boolean isUc = !isQuark && targetHost.endsWith(".uc.cn");
            boolean isBaidu = !isQuark && !isUc && isBaiduHost(targetHost);
            if (!isQuark && !isUc && !isBaidu) return "";
            StringBuilder out = new StringBuilder();
            for (String pair : rawCookie.split(";")) {
                String trimmed = pair.trim();
                int eq = trimmed.indexOf('=');
                if (eq <= 0) continue;
                String name = trimmed.substring(0, eq).trim();
                String value = trimmed.substring(eq + 1).trim();
                if (value.isEmpty()) continue;
                boolean allowed;
                if (isQuark) {
                    allowed = "__pus".equalsIgnoreCase(name) || "__puus".equalsIgnoreCase(name);
                } else if (isUc) {
                    allowed =
                            "__pus".equalsIgnoreCase(name)
                                    || "__puus".equalsIgnoreCase(name)
                                    || "__pugs".equalsIgnoreCase(name);
                } else {
                    allowed =
                            "BDUSS".equalsIgnoreCase(name)
                                    || "STOKEN".equalsIgnoreCase(name)
                                    || "BAIDUID".equalsIgnoreCase(name);
                }
                if (!allowed) continue;
                if (out.length() > 0) out.append("; ");
                out.append(name).append('=').append(value);
            }
            return out.toString();
        }

        private boolean isVendorCloudHostForInitial(URI target) {
            if (target == null) return false;
            if (!"https".equalsIgnoreCase(target.getScheme()) || target.getUserInfo() != null) {
                return false;
            }
            int port = target.getPort();
            if (port != -1 && port != 443) return false;
            String targetHost =
                    target.getHost() == null ? "" : target.getHost().toLowerCase(Locale.ROOT);
            String initHost =
                    initialUri.getHost() == null
                            ? ""
                            : initialUri.getHost().toLowerCase(Locale.ROOT);
            return ((initHost.endsWith(".quark.cn") || allowPrivateOrigin)
                            && targetHost.endsWith(".quark.cn"))
                    || ((initHost.endsWith(".uc.cn") || allowPrivateOrigin)
                            && targetHost.endsWith(".uc.cn"))
                    || ((isBaiduHost(initHost) || allowPrivateOrigin) && isBaiduHost(targetHost));
        }

        private void applyHeaders(
                HttpURLConnection conn,
                URI target,
                String range,
                boolean forceQuarkUa,
                boolean crossedOrigin,
                boolean leftVendorCloud) {
            boolean sameOrigin = !crossedOrigin && sameOrigin(target, initialUri);
            boolean targetIsLoopback = ProxyAddress.isLoopbackHost(target.getHost());
            String targetPath = target.getPath() == null ? "" : target.getPath();
            boolean isCloudLeaseLoopback = targetIsLoopback && targetPath.startsWith("/cloud/");
            String targetHost =
                    target.getHost() == null ? "" : target.getHost().toLowerCase(Locale.ROOT);
            boolean sameCloudRoot = !leftVendorCloud && isVendorCloudHostForInitial(target);
            Map<String, String> sourceHeaders =
                    targetIsLoopback
                            ? ProxyAddress.sanitizeLoopbackHeaders(target.getHost(), headers)
                            : headers;
            boolean hasUa = false;
            boolean hasReferer = false;
            boolean hasOrigin = false;
            for (Map.Entry<String, String> entry : sourceHeaders.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null || v == null || k.isEmpty() || v.isEmpty()) continue;
                String lower = k.toLowerCase(Locale.ROOT);
                if ("host".equals(lower)
                        || "range".equals(lower)
                        || "content-length".equals(lower)
                        || "accept-encoding".equals(lower)
                        || "connection".equals(lower)) {
                    continue;
                }
                if (forceQuarkUa && "user-agent".equals(lower)) {
                    continue;
                }
                if (targetIsLoopback
                        && (isCloudLeaseLoopback || !sameOrigin)
                        && ORIGIN_BOUND_HEADERS.contains(lower)) {
                    continue;
                }
                if (!sameOrigin && ORIGIN_BOUND_HEADERS.contains(lower)) {
                    if (sameCloudRoot && "cookie".equals(lower)) {
                        String scoped = filterScopedVendorCookie(targetHost, v);
                        if (!scoped.isEmpty()) {
                            conn.setRequestProperty(k, scoped);
                        }
                    }
                    continue;
                }
                if ("user-agent".equals(lower)) hasUa = true;
                else if ("referer".equals(lower)) hasReferer = true;
                else if ("origin".equals(lower)) hasOrigin = true;
                conn.setRequestProperty(k, v);
            }
            if (!targetIsLoopback && targetHost.endsWith(".quark.cn")) {
                if (forceQuarkUa || !hasUa) {
                    conn.setRequestProperty("User-Agent", QUARK_DEFAULT_UA);
                }
                if (!hasReferer) {
                    conn.setRequestProperty("Referer", "https://pan.quark.cn/");
                }
                if (!hasOrigin) {
                    conn.setRequestProperty("Origin", "https://pan.quark.cn");
                }
            }
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (range != null && !range.isEmpty()) {
                conn.setRequestProperty("Range", range);
            }
        }

        private HttpURLConnection openRangeConnection(
                String range,
                int connectTimeoutMs,
                int readTimeoutMs,
                Set<HttpURLConnection> activeConns)
                throws IOException {
            CachedRedirect cached = resolvedRedirect;
            if (cached != null) {
                HttpURLConnection conn = null;
                try {
                    conn =
                            openRangeConnectionFrom(
                                    cached.uri,
                                    cached.crossedOrigin,
                                    cached.leftVendorCloud,
                                    range,
                                    connectTimeoutMs,
                                    readTimeoutMs,
                                    activeConns);
                    int status = conn.getResponseCode();
                    if (status != 401 && status != 403 && status != 410 && status != 412) {
                        return conn;
                    }
                    detachConn(conn, activeConns);
                    conn = null;
                } catch (IOException cachedErr) {
                    if (conn != null) detachConn(conn, activeConns);
                    if (closed) throw cachedErr;
                } catch (RuntimeException rt) {
                    if (conn != null) detachConn(conn, activeConns);
                    throw rt;
                }
                resolvedRedirect = null;
            }
            return openRangeConnectionFrom(
                    initialUri, false, false, range, connectTimeoutMs, readTimeoutMs, activeConns);
        }

        private HttpURLConnection openRangeConnectionFrom(
                URI startUri,
                boolean initialCrossedOrigin,
                boolean initialLeftVendorCloud,
                String range,
                int connectTimeoutMs,
                int readTimeoutMs,
                Set<HttpURLConnection> activeConns)
                throws IOException {
            URI current = startUri;
            boolean crossedOrigin = initialCrossedOrigin;
            boolean leftVendorCloud = initialLeftVendorCloud;
            boolean forceQuarkUa = false;
            boolean retriedQuark412 = false;
            for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                if (closed) throw new IOException("ISO reader closed");
                if (!sameOrigin(current, initialUri)) {
                    crossedOrigin = true;
                    if (!isVendorCloudHostForInitial(current)) {
                        leftVendorCloud = true;
                    }
                }
                int connTimeout = clampTimeoutToDeadline(connectTimeoutMs);
                int readTimeout = clampTimeoutToDeadline(readTimeoutMs);
                HttpURLConnection conn =
                        ProxyAddress.openHttpConnection(new URL(current.toString()));
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(connTimeout);
                conn.setReadTimeout(readTimeout);
                conn.setRequestMethod("GET");
                applyHeaders(conn, current, range, forceQuarkUa, crossedOrigin, leftVendorCloud);
                inflightConns.add(conn);
                if (activeConns != null) activeConns.add(conn);
                if (closed) {
                    detachConn(conn, activeConns);
                    throw new IOException("ISO reader closed");
                }
                int status;
                try {
                    status = conn.getResponseCode();
                } catch (IOException io) {
                    detachConn(conn, activeConns);
                    throw io;
                } catch (RuntimeException rt) {
                    detachConn(conn, activeConns);
                    throw rt;
                }
                if (status == 412
                        && !retriedQuark412
                        && current.getHost() != null
                        && current.getHost().toLowerCase(Locale.ROOT).endsWith(".quark.cn")) {
                    detachConn(conn, activeConns);
                    retriedQuark412 = true;
                    forceQuarkUa = true;
                    hop--;
                    continue;
                }
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    detachConn(conn, activeConns);
                    if (loc == null || loc.trim().isEmpty() || hop >= MAX_REDIRECTS) {
                        throw new IOException("ISO 重定向失败");
                    }
                    URI next;
                    try {
                        String resolvedStr = new URL(current.toURL(), loc.trim()).toString();
                        next = URI.create(ProxyAddress.normalizeMediaHttpUrl(resolvedStr));
                    } catch (Exception badLoc) {
                        throw new IOException("ISO 重定向地址无效", badLoc);
                    }
                    if (!isAllowedTarget(current, next)) {
                        throw new IOException("ISO 重定向目标不受信任");
                    }
                    if (!sameOrigin(next, initialUri)) {
                        crossedOrigin = true;
                        if (!isVendorCloudHostForInitial(next)) {
                            leftVendorCloud = true;
                        }
                    }
                    current = next;
                    resolvedRedirect = new CachedRedirect(next, crossedOrigin, leftVendorCloud);
                    continue;
                }
                return conn;
            }
            throw new IOException("ISO 重定向次数过多");
        }

        static long parseTotalFromContentRange(String cr) {
            if (cr == null || cr.trim().isEmpty()) return -1L;
            Matcher m = CONTENT_RANGE_TOTAL_PATTERN.matcher(cr.trim());
            if (!m.matches()) return -1L;
            try {
                return Long.parseLong(m.group(1));
            } catch (NumberFormatException ignored) {
                return -1L;
            }
        }

        /** Parses {@code bytes start-end/total} -> {@code [start, end, totalOrNeg1]}, or null. */
        static long[] parseContentRangeDetail(String cr) {
            if (cr == null || cr.trim().isEmpty()) return null;
            Matcher m = CONTENT_RANGE_DETAIL_PATTERN.matcher(cr.trim());
            if (!m.matches()) return null;
            try {
                long start = Long.parseLong(m.group(1));
                long end = Long.parseLong(m.group(2));
                String totStr = m.group(3);
                long tot = "*".equals(totStr) ? -1L : Long.parseLong(totStr);
                if (end < start) return null;
                return new long[] {start, end, tot};
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private void captureTotalLength(HttpURLConnection conn, int status) {
            if (totalLength >= 0L) return;
            if (status == 206) {
                long parsed = parseTotalFromContentRange(conn.getHeaderField("Content-Range"));
                if (parsed > 0L) totalLength = parsed;
            } else if (status == 200) {
                String cl = conn.getHeaderField("Content-Length");
                if (cl != null && !cl.trim().isEmpty()) {
                    try {
                        long parsed = Long.parseLong(cl.trim());
                        if (parsed > 0L) totalLength = parsed;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        @Override
        public long totalLength() throws IOException {
            if (totalLength >= 0L) return totalLength;
            readAt(0L, SECTOR_SIZE);
            return totalLength;
        }

        @Override
        public byte[] readAt(long offset, int length) throws IOException {
            return readAt(offset, length, 6000, 15000, 16);
        }

        byte[] readAt(
                long offset, int length, int connectTimeoutMs, int readTimeoutMs, int maxSubReqs)
                throws IOException {
            if (closed || offset < 0L || length <= 0) return new byte[0];
            if (totalLength >= 0L && offset >= totalLength) return new byte[0];
            long end =
                    totalLength > 0L
                            ? Math.min(offset + length - 1L, totalLength - 1L)
                            : offset + length - 1L;
            int expected = (int) Math.max(0L, end - offset + 1L);
            if (expected <= 0) return new byte[0];
            byte[] out = new byte[expected];
            int got = 0;
            int limit = Math.max(1, maxSubReqs);
            for (int subReq = 0; subReq < limit && got < expected && !closed; subReq++) {
                long reqStart = offset + got;
                long reqEnd =
                        totalLength > 0L
                                ? Math.min(offset + expected - 1L, totalLength - 1L)
                                : offset + expected - 1L;
                if (reqEnd < reqStart) break;
                int wantNow = (int) Math.min(expected - got, reqEnd - reqStart + 1L);
                HttpURLConnection conn =
                        openRangeConnection(
                                "bytes=" + reqStart + "-" + reqEnd,
                                connectTimeoutMs,
                                readTimeoutMs,
                                null);
                try {
                    int status = conn.getResponseCode();
                    if (status == 416) break;
                    if (status != 206 && status != 200) {
                        throw new IOException("ISO Range HTTP " + status);
                    }
                    if (status == 206) {
                        long[] cr = parseContentRangeDetail(conn.getHeaderField("Content-Range"));
                        if (cr == null) {
                            throw new IOException(
                                    "ISO Range missing or invalid Content-Range on HTTP 206");
                        }
                        if (cr[0] != reqStart) {
                            throw new IOException(
                                    "ISO Range start mismatch: expected="
                                            + reqStart
                                            + " actual="
                                            + cr[0]);
                        }
                    } else if (reqStart > MAX_HTTP_200_SKIP_BYTES) {
                        throw new IOException("ISO upstream ignored Range header (HTTP 200)");
                    }
                    captureTotalLength(conn, status);
                    if (totalLength > 0L) {
                        int cappedExpected =
                                (int) Math.min(expected, Math.max(0L, totalLength - offset));
                        if (cappedExpected < expected) {
                            expected = cappedExpected;
                            wantNow = Math.min(wantNow, expected - got);
                        }
                    }
                    if (wantNow <= 0) break;
                    int readThisConn = 0;
                    boolean hitShortEof = false;
                    try (InputStream in = conn.getInputStream()) {
                        if (status == 200 && reqStart > 0L) {
                            try {
                                skipFully(in, reqStart);
                            } catch (EOFException eof) {
                                hitShortEof = true;
                            }
                        }
                        while (!hitShortEof && readThisConn < wantNow && !closed) {
                            int n = in.read(out, got + readThisConn, wantNow - readThisConn);
                            if (n < 0) break;
                            readThisConn += n;
                        }
                    }
                    got += readThisConn;
                    if (hitShortEof || readThisConn <= 0) break;
                    if (totalLength > 0L && offset + got >= totalLength) break;
                } finally {
                    detachConn(conn, null);
                }
            }
            return got == out.length ? out : Arrays.copyOf(out, got);
        }

        @Override
        public void streamRange(
                long isoOffset,
                long length,
                OutputStream out,
                AtomicBoolean cancelled,
                Set<HttpURLConnection> activeConns)
                throws IOException {
            if (closed || isoOffset < 0L || length <= 0L) return;
            long cursor = isoOffset;
            long remaining = length;
            byte[] buf = new byte[STREAM_COPY_BUFFER_BYTES];
            int shortReadRetries = 0;
            while (remaining > 0L && !closed && !cancelled.get()) {
                long reqEnd = cursor + remaining - 1L;
                HttpURLConnection conn =
                        openRangeConnection(
                                "bytes=" + cursor + "-" + reqEnd, 8000, 20000, activeConns);
                try {
                    if (cancelled.get() || closed) return;
                    int status = conn.getResponseCode();
                    if (status == 416) {
                        throw new EOFException("ISO stream HTTP 416: remaining=" + remaining);
                    }
                    if (status != 206 && status != 200) {
                        throw new IOException("ISO stream HTTP " + status);
                    }
                    long promisedChunkLen = -1L;
                    if (status == 206) {
                        long[] cr = parseContentRangeDetail(conn.getHeaderField("Content-Range"));
                        if (cr == null) {
                            throw new IOException(
                                    "ISO stream missing or invalid Content-Range on HTTP 206");
                        }
                        if (cr[0] != cursor) {
                            throw new IOException(
                                    "ISO stream Range start mismatch: expected="
                                            + cursor
                                            + " actual="
                                            + cr[0]);
                        }
                        long span = cr[1] - cr[0];
                        promisedChunkLen = span < Long.MAX_VALUE ? (span + 1L) : Long.MAX_VALUE;
                    } else if (cursor > MAX_HTTP_200_SKIP_BYTES) {
                        throw new IOException(
                                "ISO stream upstream ignored Range header (HTTP 200)");
                    }
                    captureTotalLength(conn, status);
                    long streamedThisConn = 0L;
                    try (InputStream in = conn.getInputStream()) {
                        if (status == 200 && cursor > 0L) {
                            skipFully(in, cursor);
                        }
                        while (remaining > 0L && !closed && !cancelled.get()) {
                            int take = (int) Math.min(buf.length, remaining);
                            int n = in.read(buf, 0, take);
                            if (n < 0) break;
                            if (n > 0) {
                                out.write(buf, 0, n);
                                cursor += n;
                                remaining -= n;
                                streamedThisConn += n;
                            }
                        }
                    }
                    if (remaining > 0L && !closed && !cancelled.get()) {
                        boolean cleanServerCappedChunk =
                                status == 206
                                        && promisedChunkLen > 0L
                                        && streamedThisConn >= promisedChunkLen;
                        if (cleanServerCappedChunk) {
                            shortReadRetries = 0;
                            continue;
                        }
                        if (streamedThisConn > 0L && shortReadRetries < 4) {
                            shortReadRetries++;
                            continue;
                        }
                        break;
                    }
                } finally {
                    detachConn(conn, activeConns);
                }
            }
            if (remaining > 0L && !closed && !cancelled.get()) {
                throw new EOFException("ISO stream truncated: remaining=" + remaining);
            }
        }

        private static void skipFully(InputStream in, long toSkip) throws IOException {
            byte[] discard = new byte[8192];
            long left = toSkip;
            while (left > 0L) {
                int n = in.read(discard, 0, (int) Math.min(discard.length, left));
                if (n < 0) throw new EOFException("Unexpected EOF while skipping ISO range");
                left -= n;
            }
        }

        @Override
        public void close() {
            closed = true;
            for (HttpURLConnection conn : inflightConns) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
            inflightConns.clear();
        }
    }

    /**
     * Aligned {@code 256 KiB} block LRU cache used strictly during filesystem and {@code .mpls}
     * mounting so parsing UDF 2.50 + BDMV metadata requires only 2-3 HTTP requests instead of 20+
     * tiny 2 KiB Range requests.
     */
    static final class BlockCachedReader {
        private final IsoRangeReader inner;
        private final long deadlineMs;
        private final int blockSize;
        private final CancelCheck cancelled;
        private final LinkedHashMap<Long, byte[]> blocks =
                new LinkedHashMap<Long, byte[]>(32, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
                        return size() > MAX_CACHED_MOUNT_BLOCKS;
                    }
                };

        BlockCachedReader(IsoRangeReader inner, long timeoutMs) {
            this(inner, timeoutMs, MOUNT_BLOCK_SIZE, null);
        }

        BlockCachedReader(IsoRangeReader inner, long timeoutMs, int blockSize) {
            this(inner, timeoutMs, blockSize, null);
        }

        BlockCachedReader(
                IsoRangeReader inner, long timeoutMs, int blockSize, CancelCheck cancelled) {
            this.inner = inner;
            this.deadlineMs =
                    timeoutMs > 0L ? (System.currentTimeMillis() + timeoutMs) : Long.MAX_VALUE;
            this.blockSize = Math.max(SECTOR_SIZE, blockSize);
            this.cancelled = cancelled;
            if (inner instanceof HttpRangeIsoReader) {
                ((HttpRangeIsoReader) inner).setReadDeadlineMs(this.deadlineMs);
            }
        }

        void clearReaderDeadline() {
            if (inner instanceof HttpRangeIsoReader) {
                ((HttpRangeIsoReader) inner).setReadDeadlineMs(Long.MAX_VALUE);
            }
        }

        private void checkDeadline() throws IOException {
            if ((cancelled != null && cancelled.isCancelled())
                    || Thread.currentThread().isInterrupted()) {
                throw new IOException("ISO 挂载已取消");
            }
            if (System.currentTimeMillis() > deadlineMs) {
                throw new IOException("ISO 元数据解析超时");
            }
        }

        long totalLength() throws IOException {
            checkDeadline();
            return inner.totalLength();
        }

        private byte[] readBlock(long blockIndex) throws IOException {
            byte[] existing = blocks.get(blockIndex);
            if (existing != null) return existing;
            checkDeadline();
            byte[] data = inner.readAt(blockIndex * (long) blockSize, blockSize);
            if (data != null && data.length > 0) {
                blocks.put(blockIndex, data);
            }
            return data == null ? new byte[0] : data;
        }

        byte[] readSector(long sectorIndex) throws IOException {
            return readBytes(sectorIndex * (long) SECTOR_SIZE, SECTOR_SIZE);
        }

        byte[] readBytes(long offset, int length) throws IOException {
            if (offset < 0L || length <= 0) return new byte[0];
            checkDeadline();
            if (length <= blockSize * 2) {
                long startBlock = offset / blockSize;
                long endBlock = (offset + length - 1L) / blockSize;
                ByteArrayOutputStream out = new ByteArrayOutputStream(length);
                for (long b = startBlock; b <= endBlock; b++) {
                    byte[] blk = readBlock(b);
                    if (blk.length == 0) break;
                    long blkBase = b * (long) blockSize;
                    int sliceStart = (int) Math.max(0L, offset - blkBase);
                    int sliceEnd = (int) Math.min(blk.length, offset + length - blkBase);
                    if (sliceEnd > sliceStart) {
                        out.write(blk, sliceStart, sliceEnd - sliceStart);
                    }
                    if (blk.length < blockSize) break;
                }
                return out.toByteArray();
            }
            return inner.readAt(offset, length);
        }
    }

    static final class UdfPartition {
        final long startSector;
        final long lengthSectors;

        UdfPartition(long startSector, long lengthSectors) {
            this.startSector = startSector;
            this.lengthSectors = lengthSectors;
        }
    }

    static final class UdfPartitionMap {
        final int partitionNumber;
        final boolean isMetadata;
        final long metadataFileLoc;
        final long metadataMirrorLoc;

        static UdfPartitionMap physical(int partitionNumber) {
            return new UdfPartitionMap(partitionNumber, false, 0L, 0L);
        }

        static UdfPartitionMap metadata(
                int partitionNumber, long metadataFileLoc, long metadataMirrorLoc) {
            return new UdfPartitionMap(partitionNumber, true, metadataFileLoc, metadataMirrorLoc);
        }

        private UdfPartitionMap(
                int partitionNumber,
                boolean isMetadata,
                long metadataFileLoc,
                long metadataMirrorLoc) {
            this.partitionNumber = partitionNumber;
            this.isMetadata = isMetadata;
            this.metadataFileLoc = metadataFileLoc;
            this.metadataMirrorLoc = metadataMirrorLoc;
        }
    }

    static final class ParsedUdfFileEntry {
        final boolean isDir;
        final long size;
        final List<IsoExtent> extents;
        final byte[] inlineData;

        ParsedUdfFileEntry(boolean isDir, long size, List<IsoExtent> extents, byte[] inlineData) {
            this.isDir = isDir;
            this.size = size;
            this.extents = extents;
            this.inlineData = inlineData;
        }
    }

    static final class UdfDirChild {
        final String name;
        final boolean isDir;
        final long block;
        final int partRef;

        UdfDirChild(String name, boolean isDir, long block, int partRef) {
            this.name = name;
            this.isDir = isDir;
            this.block = block;
            this.partRef = partRef;
        }
    }

    static final class Iso9660Child {
        final String name;
        final boolean isDir;
        final long sector;
        final long size;
        final boolean multiExtent;

        Iso9660Child(String name, boolean isDir, long sector, long size) {
            this(name, isDir, sector, size, false);
        }

        Iso9660Child(String name, boolean isDir, long sector, long size, boolean multiExtent) {
            this.name = name;
            this.isDir = isDir;
            this.sector = sector;
            this.size = size;
            this.multiExtent = multiExtent;
        }
    }

    /** Virtual UDF 2.50 / ISO-9660 filesystem over an {@link IsoRangeReader}. */
    static final class IsoFilesystem {
        private final BlockCachedReader reader;
        final boolean isUdf;
        private final int blockSize;

        // UDF state
        private final Map<Integer, UdfPartition> udfPhysPartitions = new LinkedHashMap<>();
        private final Map<Integer, UdfPartitionMap> udfMaps = new LinkedHashMap<>();
        private final Map<Integer, List<IsoExtent>> udfMetadataExtents = new LinkedHashMap<>();
        private long udfRootBlock = -1L;
        private int udfRootPartRef = 0;

        // ISO-9660 state
        private long isoRootSector = -1L;
        private long isoRootSize = 0L;
        private boolean isoJoliet = false;

        private IsoFilesystem(BlockCachedReader reader, boolean isUdf, int blockSize) {
            this.reader = reader;
            this.isUdf = isUdf;
            this.blockSize = blockSize;
        }

        static int u16LE(byte[] b, int off) {
            return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
        }

        static long u32LE(byte[] b, int off) {
            return ((long) (b[off] & 0xFF))
                    | (((long) (b[off + 1] & 0xFF)) << 8)
                    | (((long) (b[off + 2] & 0xFF)) << 16)
                    | (((long) (b[off + 3] & 0xFF)) << 24);
        }

        static long u64LE(byte[] b, int off) {
            return u32LE(b, off) | (u32LE(b, off + 4) << 32);
        }

        static IsoFilesystem tryMount(BlockCachedReader reader) throws IOException {
            IsoFilesystem udf = tryMountUdf(reader);
            if (udf != null) return udf;
            return tryMountIso9660(reader);
        }

        private static IsoFilesystem tryMountUdf(BlockCachedReader reader) throws IOException {
            byte[] avdp = reader.readSector(256L);
            if (avdp.length < 32 || u16LE(avdp, 0) != 2) {
                long total = reader.totalLength();
                if (total >= 258L * SECTOR_SIZE) {
                    long totalSectors = total / SECTOR_SIZE;
                    long[] candidates = new long[] {totalSectors - 257L, totalSectors - 1L};
                    for (long candidate : candidates) {
                        if (candidate > 256L) {
                            byte[] alt = reader.readSector(candidate);
                            if (alt.length >= 32 && u16LE(alt, 0) == 2) {
                                avdp = alt;
                                break;
                            }
                        }
                    }
                }
            }
            if (avdp.length < 32 || u16LE(avdp, 0) != 2) return null;

            long mvdsLength = u32LE(avdp, 16);
            long mvdsLocation = u32LE(avdp, 20);
            long rvdsLength = u32LE(avdp, 24);
            long rvdsLocation = u32LE(avdp, 28);

            Map<Integer, UdfPartition> physParts = new LinkedHashMap<>();
            List<UdfPartitionMap> rawMaps = new ArrayList<>();
            long[] lvdMeta = new long[4]; // [blockSize, fsdLength, fsdBlock, fsdPartRef]
            parseUdfVds(reader, mvdsLocation, mvdsLength, physParts, rawMaps, lvdMeta);
            if ((physParts.isEmpty() || lvdMeta[0] <= 0L || lvdMeta[1] == 0L)
                    && rvdsLength >= SECTOR_SIZE
                    && rvdsLocation > 0L) {
                physParts.clear();
                rawMaps.clear();
                Arrays.fill(lvdMeta, 0L);
                parseUdfVds(reader, rvdsLocation, rvdsLength, physParts, rawMaps, lvdMeta);
            }
            int lvdBlockSize = (int) lvdMeta[0];
            long fsdLength = lvdMeta[1];
            long fsdBlock = lvdMeta[2];
            int fsdPartRef = (int) lvdMeta[3];

            if (physParts.isEmpty() || lvdBlockSize <= 0 || fsdLength == 0L) {
                return null;
            }

            IsoFilesystem mounted = new IsoFilesystem(reader, true, lvdBlockSize);
            mounted.udfPhysPartitions.putAll(physParts);
            for (int i = 0; i < rawMaps.size(); i++) {
                mounted.udfMaps.put(i, rawMaps.get(i));
            }
            if (mounted.udfMaps.isEmpty()) {
                int firstPart = physParts.keySet().iterator().next();
                mounted.udfMaps.put(0, UdfPartitionMap.physical(firstPart));
            }

            // Resolve Type 2 UDF 2.50 Metadata Partition maps
            for (int i = 0; i < rawMaps.size(); i++) {
                UdfPartitionMap map = rawMaps.get(i);
                if (!map.isMetadata) continue;
                UdfPartition phys = mounted.udfPhysPartitions.get(map.partitionNumber);
                if (phys == null) continue;
                long[] locs = new long[] {map.metadataFileLoc, map.metadataMirrorLoc};
                for (long candidateLoc : locs) {
                    // In UDF 2.50, 0xFFFFFFFF indicates an unused metadata file/mirror slot;
                    // block 0 inside the physical partition is valid and commonly used!
                    if (candidateLoc == 0xFFFFFFFFL) continue;
                    long feOffset = (phys.startSector + candidateLoc) * (long) lvdBlockSize;
                    byte[] feBytes = reader.readBytes(feOffset, lvdBlockSize);
                    ParsedUdfFileEntry parsed =
                            mounted.parseUdfFileEntryRaw(feBytes, i, map.partitionNumber);
                    if (parsed != null && !parsed.extents.isEmpty()) {
                        mounted.udfMetadataExtents.put(i, parsed.extents);
                        break;
                    }
                }
            }

            // Read File Set Descriptor (FSD)
            long fsdOff = mounted.resolveUdfBlockOffset(fsdPartRef, fsdBlock);
            if (fsdOff < 0L) return null;
            byte[] fsdBytes = reader.readBytes(fsdOff, lvdBlockSize);
            if (fsdBytes.length < 416 || u16LE(fsdBytes, 0) != 256) return null;

            mounted.udfRootBlock = u32LE(fsdBytes, 404);
            mounted.udfRootPartRef = u16LE(fsdBytes, 408);
            return mounted;
        }

        private static void parseUdfVds(
                BlockCachedReader reader,
                long vdsLocation,
                long vdsLength,
                Map<Integer, UdfPartition> physParts,
                List<UdfPartitionMap> rawMaps,
                long[] lvdMeta)
                throws IOException {
            if (vdsLength < SECTOR_SIZE || vdsLocation <= 0L) return;
            long curLoc = vdsLocation;
            long curLen = vdsLength;
            for (int chain = 0; chain < 4; chain++) {
                int sectors = (int) Math.min((curLen + SECTOR_SIZE - 1L) / SECTOR_SIZE, 64L);
                boolean jumped = false;
                for (int i = 0; i < sectors; i++) {
                    byte[] sec = reader.readSector(curLoc + i);
                    if (sec.length < 16) break;
                    int tagId = u16LE(sec, 0);
                    if (tagId == 8) return; // Terminating Descriptor
                    if (tagId == 3 && sec.length >= 28) {
                        // Volume Descriptor Pointer: continue scanning at next VDS extent
                        long nextLen = u32LE(sec, 20);
                        long nextLoc = u32LE(sec, 24);
                        if (nextLen >= SECTOR_SIZE && nextLoc > 0L) {
                            curLen = nextLen;
                            curLoc = nextLoc;
                            jumped = true;
                        }
                        break;
                    }
                    if (tagId == 5 && sec.length >= 196) {
                        int partNum = u16LE(sec, 22);
                        long startSec = u32LE(sec, 188);
                        long lenSec = u32LE(sec, 192);
                        physParts.put(partNum, new UdfPartition(startSec, lenSec));
                    } else if (tagId == 6 && sec.length >= 440) {
                        long bs = u32LE(sec, 212);
                        lvdMeta[0] = bs > 0L && bs <= 65536L ? bs : SECTOR_SIZE;
                        lvdMeta[1] = u32LE(sec, 248);
                        lvdMeta[2] = u32LE(sec, 252);
                        lvdMeta[3] = u16LE(sec, 256);
                        long mapTableLen = u32LE(sec, 264);
                        long numMaps = u32LE(sec, 268);
                        rawMaps.clear();
                        int mapOff = 440;
                        int mapLimit = (int) Math.min(sec.length, 440L + mapTableLen);
                        for (int m = 0; m < numMaps && mapOff + 2 <= mapLimit; m++) {
                            int mType = sec[mapOff] & 0xFF;
                            int mLen = sec[mapOff + 1] & 0xFF;
                            if (mLen < 2 || mapOff + mLen > mapLimit) break;
                            if (mType == 1 && mLen >= 6) {
                                int pNum = u16LE(sec, mapOff + 4);
                                rawMaps.add(UdfPartitionMap.physical(pNum));
                            } else if (mType == 2 && mLen >= 64) {
                                int pNum = u16LE(sec, mapOff + 38);
                                String typeId =
                                        new String(
                                                sec, mapOff + 4, 32, StandardCharsets.ISO_8859_1);
                                boolean nonMetadataType2 =
                                        typeId.contains("Sparable") || typeId.contains("Virtual");
                                if (!nonMetadataType2) {
                                    long metaLoc = u32LE(sec, mapOff + 40);
                                    long metaMirrorLoc = u32LE(sec, mapOff + 44);
                                    rawMaps.add(
                                            UdfPartitionMap.metadata(pNum, metaLoc, metaMirrorLoc));
                                } else {
                                    rawMaps.add(UdfPartitionMap.physical(pNum));
                                }
                            } else {
                                rawMaps.add(UdfPartitionMap.physical(0));
                            }
                            mapOff += mLen;
                        }
                    }
                }
                if (!jumped) return;
            }
        }

        private long resolveUdfBlockOffset(int partitionRef, long logicalBlock) {
            UdfPartitionMap map = udfMaps.get(partitionRef);
            if (map == null) {
                if (udfPhysPartitions.isEmpty()) return -1L;
                UdfPartition first = udfPhysPartitions.values().iterator().next();
                return (first.startSector + logicalBlock) * (long) blockSize;
            }
            if (!map.isMetadata) {
                UdfPartition phys = udfPhysPartitions.get(map.partitionNumber);
                if (phys == null) return -1L;
                return (phys.startSector + logicalBlock) * (long) blockSize;
            }
            List<IsoExtent> metaExtents = udfMetadataExtents.get(partitionRef);
            if (metaExtents == null || metaExtents.isEmpty()) {
                UdfPartition phys = udfPhysPartitions.get(map.partitionNumber);
                if (phys == null) return -1L;
                return (phys.startSector + logicalBlock) * (long) blockSize;
            }
            long byteInMeta = logicalBlock * (long) blockSize;
            for (IsoExtent ext : metaExtents) {
                if (byteInMeta < ext.length) {
                    return ext.isoOffset + byteInMeta;
                }
                byteInMeta -= ext.length;
            }
            return -1L;
        }

        private ParsedUdfFileEntry parseUdfFileEntryRaw(
                byte[] fe, int defaultPartRef, Integer forcePhysicalPartNum) throws IOException {
            if (fe == null || fe.length < 176) return null;
            int tagId = u16LE(fe, 0);
            if (tagId != 261 && tagId != 266) return null;
            int fileType = fe[27] & 0xFF;
            boolean isDir = fileType == 4;
            int icbFlags = u16LE(fe, 34);
            int allocType = icbFlags & 0x07;
            long infoLen = u64LE(fe, 56);
            if (infoLen < 0L || infoLen > MAX_UDF_FILE_SIZE) return null;

            long lEa;
            long lAd;
            long adBaseLong;
            if (tagId == 266) {
                if (fe.length < 216) return null;
                lEa = u32LE(fe, 208);
                lAd = u32LE(fe, 212);
                adBaseLong = 216L + lEa;
            } else {
                lEa = u32LE(fe, 168);
                lAd = u32LE(fe, 172);
                adBaseLong = 176L + lEa;
            }
            if (adBaseLong < 0L || adBaseLong > fe.length || lAd < 0L) return null;
            int adBase = (int) adBaseLong;
            int adEnd = (int) Math.min(fe.length, adBaseLong + lAd);

            if (allocType == 3) {
                long inlineLen = Math.min((long) (adEnd - adBase), infoLen);
                int end = adBase + (int) Math.max(0L, inlineLen);
                byte[] inline = end > adBase ? Arrays.copyOfRange(fe, adBase, end) : new byte[0];
                return new ParsedUdfFileEntry(
                        isDir, inline.length, Collections.<IsoExtent>emptyList(), inline);
            }

            List<IsoExtent> extents = new ArrayList<>();
            parseUdfAdList(
                    fe,
                    adBase,
                    adEnd,
                    allocType,
                    defaultPartRef,
                    forcePhysicalPartNum,
                    extents,
                    new HashSet<Long>(),
                    0);
            return new ParsedUdfFileEntry(isDir, infoLen, extents, null);
        }

        private void parseUdfAdList(
                byte[] buf,
                int start,
                int end,
                int allocType,
                int defaultPartRef,
                Integer forcePhysicalPartNum,
                List<IsoExtent> extents,
                Set<Long> visitedAeds,
                int depth)
                throws IOException {
            if (depth > 8 || extents.size() >= MAX_UDF_EXTENTS) return;
            int pos = start;
            if (allocType == 0) {
                // short_ad (8 bytes)
                while (pos + 8 <= end && extents.size() < MAX_UDF_EXTENTS) {
                    long rawLen = u32LE(buf, pos);
                    int extType = (int) ((rawLen >>> 30) & 0x03L);
                    long len = rawLen & 0x3FFFFFFFL;
                    long blk = u32LE(buf, pos + 4);
                    pos += 8;
                    if (len == 0L) continue;
                    long isoOff;
                    if (forcePhysicalPartNum != null) {
                        UdfPartition phys = udfPhysPartitions.get(forcePhysicalPartNum);
                        isoOff = phys == null ? -1L : (phys.startSector + blk) * (long) blockSize;
                    } else {
                        isoOff = resolveUdfBlockOffset(defaultPartRef, blk);
                    }
                    if (extType == 3 && isoOff >= 0L) {
                        if (visitedAeds.size() < MAX_UDF_AED_VISITS && visitedAeds.add(isoOff)) {
                            int aedReadLen =
                                    (int) Math.min(Math.max(len, (long) blockSize), 256L * 1024L);
                            byte[] aed = reader.readBytes(isoOff, aedReadLen);
                            if (aed.length >= 24 && u16LE(aed, 0) == 258) {
                                long nextLAd = u32LE(aed, 20);
                                parseUdfAdList(
                                        aed,
                                        24,
                                        (int) Math.min(aed.length, 24L + nextLAd),
                                        allocType,
                                        defaultPartRef,
                                        forcePhysicalPartNum,
                                        extents,
                                        visitedAeds,
                                        depth + 1);
                            }
                        }
                        break;
                    } else if (extType == 0 && isoOff >= 0L) {
                        extents.add(new IsoExtent(isoOff, len));
                    }
                }
            } else if (allocType == 1) {
                // long_ad (16 bytes)
                while (pos + 16 <= end && extents.size() < MAX_UDF_EXTENTS) {
                    long rawLen = u32LE(buf, pos);
                    int extType = (int) ((rawLen >>> 30) & 0x03L);
                    long len = rawLen & 0x3FFFFFFFL;
                    long blk = u32LE(buf, pos + 4);
                    int pRef = u16LE(buf, pos + 8);
                    pos += 16;
                    if (len == 0L) continue;
                    long isoOff = resolveUdfBlockOffset(pRef, blk);
                    if (extType == 3 && isoOff >= 0L) {
                        if (visitedAeds.size() < MAX_UDF_AED_VISITS && visitedAeds.add(isoOff)) {
                            int aedReadLen =
                                    (int) Math.min(Math.max(len, (long) blockSize), 256L * 1024L);
                            byte[] aed = reader.readBytes(isoOff, aedReadLen);
                            if (aed.length >= 24 && u16LE(aed, 0) == 258) {
                                long nextLAd = u32LE(aed, 20);
                                parseUdfAdList(
                                        aed,
                                        24,
                                        (int) Math.min(aed.length, 24L + nextLAd),
                                        allocType,
                                        defaultPartRef,
                                        forcePhysicalPartNum,
                                        extents,
                                        visitedAeds,
                                        depth + 1);
                            }
                        }
                        break;
                    } else if (extType == 0 && isoOff >= 0L) {
                        extents.add(new IsoExtent(isoOff, len));
                    }
                }
            } else if (allocType == 2) {
                // ext_ad (20 bytes)
                while (pos + 20 <= end && extents.size() < MAX_UDF_EXTENTS) {
                    long rawLen = u32LE(buf, pos);
                    int extType = (int) ((rawLen >>> 30) & 0x03L);
                    long extLen = rawLen & 0x3FFFFFFFL;
                    long infoLen = u32LE(buf, pos + 8) & 0x3FFFFFFFL;
                    long blk = u32LE(buf, pos + 12);
                    int pRef = u16LE(buf, pos + 16);
                    pos += 20;
                    long len = infoLen > 0L ? infoLen : extLen;
                    if (len == 0L) continue;
                    long isoOff = resolveUdfBlockOffset(pRef, blk);
                    if (extType == 3 && isoOff >= 0L) {
                        if (visitedAeds.size() < MAX_UDF_AED_VISITS && visitedAeds.add(isoOff)) {
                            int aedReadLen =
                                    (int)
                                            Math.min(
                                                    Math.max(extLen, (long) blockSize),
                                                    256L * 1024L);
                            byte[] aed = reader.readBytes(isoOff, aedReadLen);
                            if (aed.length >= 24 && u16LE(aed, 0) == 258) {
                                long nextLAd = u32LE(aed, 20);
                                parseUdfAdList(
                                        aed,
                                        24,
                                        (int) Math.min(aed.length, 24L + nextLAd),
                                        allocType,
                                        defaultPartRef,
                                        forcePhysicalPartNum,
                                        extents,
                                        visitedAeds,
                                        depth + 1);
                            }
                        }
                        break;
                    } else if (extType == 0 && isoOff >= 0L) {
                        extents.add(new IsoExtent(isoOff, len));
                    }
                }
            }
        }

        private static String decodeUdfDstring(byte[] bytes, int off, int len) {
            if (bytes == null || len <= 0 || off + len > bytes.length) return "";
            int compId = bytes[off] & 0xFF;
            if (compId == 8) {
                return new String(bytes, off + 1, len - 1, StandardCharsets.ISO_8859_1);
            }
            if (compId == 16) {
                int pairs = (len - 1) / 2;
                char[] chars = new char[pairs];
                for (int i = 0; i < pairs; i++) {
                    int b0 = bytes[off + 1 + i * 2] & 0xFF;
                    int b1 = bytes[off + 2 + i * 2] & 0xFF;
                    chars[i] = (char) ((b0 << 8) | b1);
                }
                return new String(chars);
            }
            return new String(bytes, off, len, StandardCharsets.UTF_8);
        }

        private byte[] readUdfEntryBytes(ParsedUdfFileEntry entry, int maxBytes)
                throws IOException {
            if (entry == null || maxBytes <= 0) return new byte[0];
            if (entry.inlineData != null) {
                return entry.inlineData.length <= maxBytes
                        ? entry.inlineData
                        : Arrays.copyOf(entry.inlineData, maxBytes);
            }
            if (entry.size <= 0L) return new byte[0];
            int targetLen = (int) Math.min(entry.size, (long) maxBytes);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, targetLen));
            for (IsoExtent ext : entry.extents) {
                if (out.size() >= targetLen) break;
                int need = (int) Math.min(ext.length, targetLen - out.size());
                byte[] chunk = reader.readBytes(ext.isoOffset, need);
                if (chunk.length > 0) out.write(chunk);
            }
            return out.toByteArray();
        }

        private static IsoFilesystem tryMountIso9660(BlockCachedReader reader) throws IOException {
            int pvdBlockSize = SECTOR_SIZE;
            long pvdRootSector = -1L;
            long pvdRootSize = 0L;
            int jolietBlockSize = SECTOR_SIZE;
            long jolietRootSector = -1L;
            long jolietRootSize = 0L;

            for (int secIdx = 16; secIdx < 32; secIdx++) {
                byte[] sec = reader.readSector(secIdx);
                if (sec.length < 190) break;
                if (sec[1] != 0x43
                        || sec[2] != 0x44
                        || sec[3] != 0x30
                        || sec[4] != 0x30
                        || sec[5] != 0x31) {
                    break;
                }
                int volType = sec[0] & 0xFF;
                if (volType == 255) break;
                if (volType == 1 && pvdRootSector < 0L) {
                    int bs = u16LE(sec, 128);
                    pvdBlockSize = bs > 0 ? bs : SECTOR_SIZE;
                    pvdRootSector = u32LE(sec, 156 + 2);
                    pvdRootSize = u32LE(sec, 156 + 10);
                } else if (volType == 2) {
                    int esc0 = sec[88] & 0xFF;
                    int esc1 = sec[89] & 0xFF;
                    int esc2 = sec[90] & 0xFF;
                    if (esc0 == 0x25
                            && esc1 == 0x2F
                            && (esc2 == 0x40 || esc2 == 0x43 || esc2 == 0x45)) {
                        int bs = u16LE(sec, 128);
                        jolietBlockSize = bs > 0 ? bs : SECTOR_SIZE;
                        jolietRootSector = u32LE(sec, 156 + 2);
                        jolietRootSize = u32LE(sec, 156 + 10);
                    }
                }
            }

            if (jolietRootSector >= 0L && jolietRootSize > 0L) {
                IsoFilesystem fs = new IsoFilesystem(reader, false, jolietBlockSize);
                fs.isoRootSector = jolietRootSector;
                fs.isoRootSize = jolietRootSize;
                fs.isoJoliet = true;
                return fs;
            }
            if (pvdRootSector >= 0L && pvdRootSize > 0L) {
                IsoFilesystem fs = new IsoFilesystem(reader, false, pvdBlockSize);
                fs.isoRootSector = pvdRootSector;
                fs.isoRootSize = pvdRootSize;
                fs.isoJoliet = false;
                return fs;
            }
            return null;
        }

        List<IsoDirEntry> listDirectory(String... pathSegments) throws IOException {
            if (isUdf) return listUdfDirectory(pathSegments);
            return listIso9660Directory(pathSegments);
        }

        private List<UdfDirChild> readUdfDirChildren(long block, int partRef) throws IOException {
            long feOff = resolveUdfBlockOffset(partRef, block);
            if (feOff < 0L) return Collections.emptyList();
            byte[] feBytes = reader.readBytes(feOff, blockSize);
            ParsedUdfFileEntry parsed = parseUdfFileEntryRaw(feBytes, partRef, null);
            if (parsed == null || !parsed.isDir) return Collections.emptyList();
            byte[] dirData = readUdfEntryBytes(parsed, 4 * 1024 * 1024);
            List<UdfDirChild> out = new ArrayList<>();
            int pos = 0;
            while (pos + 38 <= dirData.length && out.size() < MAX_DIR_ENTRIES) {
                int tagId = u16LE(dirData, pos);
                if (tagId != 257) break;
                int chars = dirData[pos + 18] & 0xFF;
                int lFi = dirData[pos + 19] & 0xFF;
                long childBlock = u32LE(dirData, pos + 24);
                int childPartRef = u16LE(dirData, pos + 28);
                int lIu = u16LE(dirData, pos + 36);
                int recordLen = ((38 + lIu + lFi + 3) / 4) * 4;
                if (recordLen <= 0 || pos + 38 + lIu + lFi > dirData.length) break;
                boolean isDeleted = (chars & 0x04) != 0;
                boolean isParent = (chars & 0x08) != 0;
                if (!isDeleted && !isParent && lFi > 0) {
                    String name = decodeUdfDstring(dirData, pos + 38 + lIu, lFi).trim();
                    if (!name.isEmpty()) {
                        out.add(
                                new UdfDirChild(
                                        name, (chars & 0x02) != 0, childBlock, childPartRef));
                    }
                }
                pos += recordLen;
            }
            return out;
        }

        private List<IsoDirEntry> listUdfDirectory(String[] pathSegments) throws IOException {
            if (udfRootBlock < 0L) return Collections.emptyList();
            long curBlock = udfRootBlock;
            int curPartRef = udfRootPartRef;
            if (pathSegments != null) {
                for (String seg : pathSegments) {
                    String target = seg.toLowerCase(Locale.ROOT);
                    List<UdfDirChild> children = readUdfDirChildren(curBlock, curPartRef);
                    UdfDirChild matched = null;
                    for (UdfDirChild c : children) {
                        if (c.isDir && c.name.toLowerCase(Locale.ROOT).equals(target)) {
                            matched = c;
                            break;
                        }
                    }
                    if (matched == null) return Collections.emptyList();
                    curBlock = matched.block;
                    curPartRef = matched.partRef;
                }
            }
            List<UdfDirChild> children = readUdfDirChildren(curBlock, curPartRef);
            List<IsoDirEntry> result = new ArrayList<>(children.size());
            for (UdfDirChild c : children) {
                if (c.isDir) {
                    result.add(new IsoDirEntry(c.name, true, null));
                } else {
                    long feOff = resolveUdfBlockOffset(c.partRef, c.block);
                    if (feOff < 0L) continue;
                    byte[] feBytes = reader.readBytes(feOff, blockSize);
                    ParsedUdfFileEntry parsed = parseUdfFileEntryRaw(feBytes, c.partRef, null);
                    if (parsed != null && !parsed.isDir) {
                        result.add(
                                new IsoDirEntry(
                                        c.name,
                                        false,
                                        new IsoFileEntry(
                                                c.name,
                                                parsed.size,
                                                parsed.extents,
                                                parsed.inlineData)));
                    }
                }
            }
            return result;
        }

        private List<Iso9660Child> readIso9660Dir(long sector, long size) throws IOException {
            if (size <= 0L) return Collections.emptyList();
            int capped = (int) Math.min(size, 4L * 1024L * 1024L);
            byte[] bytes = reader.readBytes(sector * (long) blockSize, capped);
            List<Iso9660Child> out = new ArrayList<>();
            int pos = 0;
            while (pos < bytes.length && out.size() < MAX_DIR_ENTRIES) {
                int recLen = bytes[pos] & 0xFF;
                if (recLen == 0) {
                    int nextSectorBoundary = ((pos / blockSize) + 1) * blockSize;
                    if (nextSectorBoundary >= bytes.length) break;
                    pos = nextSectorBoundary;
                    continue;
                }
                if (recLen < 34 || pos + recLen > bytes.length) break;
                long extLoc = u32LE(bytes, pos + 2);
                long dataLen = u32LE(bytes, pos + 10);
                int flags = bytes[pos + 25] & 0xFF;
                int nameLen = bytes[pos + 32] & 0xFF;
                if (pos + 33 + nameLen <= bytes.length && nameLen > 0) {
                    boolean isSpecial =
                            nameLen == 1 && (bytes[pos + 33] == 0 || bytes[pos + 33] == 1);
                    if (!isSpecial) {
                        String name;
                        if (isoJoliet) {
                            int pairs = nameLen / 2;
                            char[] chars = new char[pairs];
                            for (int i = 0; i < pairs; i++) {
                                int b0 = bytes[pos + 33 + i * 2] & 0xFF;
                                int b1 = bytes[pos + 34 + i * 2] & 0xFF;
                                chars[i] = (char) ((b0 << 8) | b1);
                            }
                            name = new String(chars);
                        } else {
                            name =
                                    new String(
                                            bytes, pos + 33, nameLen, StandardCharsets.ISO_8859_1);
                        }
                        int semi = name.indexOf(';');
                        if (semi >= 0) name = name.substring(0, semi);
                        name = name.trim();
                        if (!name.isEmpty()) {
                            out.add(
                                    new Iso9660Child(
                                            name,
                                            (flags & 0x02) != 0,
                                            extLoc,
                                            dataLen,
                                            (flags & 0x80) != 0));
                        }
                    }
                }
                pos += recLen;
            }
            return out;
        }

        private List<IsoDirEntry> listIso9660Directory(String[] pathSegments) throws IOException {
            if (isoRootSector < 0L) return Collections.emptyList();
            long curSector = isoRootSector;
            long curSize = isoRootSize;
            if (pathSegments != null) {
                for (String seg : pathSegments) {
                    String target = seg.toLowerCase(Locale.ROOT);
                    List<Iso9660Child> children = readIso9660Dir(curSector, curSize);
                    Iso9660Child matched = null;
                    for (Iso9660Child c : children) {
                        if (c.isDir && c.name.toLowerCase(Locale.ROOT).equals(target)) {
                            matched = c;
                            break;
                        }
                    }
                    if (matched == null) return Collections.emptyList();
                    curSector = matched.sector;
                    curSize = matched.size;
                }
            }
            List<Iso9660Child> children = readIso9660Dir(curSector, curSize);
            List<IsoDirEntry> result = new ArrayList<>(children.size());
            int idx = 0;
            while (idx < children.size()) {
                Iso9660Child c = children.get(idx);
                if (c.isDir) {
                    result.add(new IsoDirEntry(c.name, true, null));
                    idx++;
                } else {
                    List<IsoExtent> extents = new ArrayList<>();
                    long totalSize = 0L;
                    extents.add(new IsoExtent(c.sector * (long) blockSize, c.size));
                    totalSize += c.size;
                    boolean more = c.multiExtent;
                    idx++;
                    while (more && idx < children.size()) {
                        Iso9660Child next = children.get(idx);
                        if (next.isDir || !c.name.equalsIgnoreCase(next.name)) {
                            break;
                        }
                        extents.add(new IsoExtent(next.sector * (long) blockSize, next.size));
                        totalSize += next.size;
                        more = next.multiExtent;
                        idx++;
                    }
                    result.add(
                            new IsoDirEntry(
                                    c.name,
                                    false,
                                    new IsoFileEntry(c.name, totalSize, extents, null)));
                }
            }
            return result;
        }

        byte[] readFileBytes(IsoFileEntry file, int maxBytes) throws IOException {
            if (file == null || maxBytes <= 0) return new byte[0];
            if (file.inlineData != null) {
                return file.inlineData.length <= maxBytes
                        ? file.inlineData
                        : Arrays.copyOf(file.inlineData, maxBytes);
            }
            if (file.size <= 0L) return new byte[0];
            int targetLen = (int) Math.min(file.size, (long) maxBytes);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, targetLen));
            for (IsoExtent ext : file.extents) {
                if (out.size() >= targetLen) break;
                int need = (int) Math.min(ext.length, targetLen - out.size());
                byte[] chunk = reader.readBytes(ext.isoOffset, need);
                if (chunk.length > 0) out.write(chunk);
            }
            return out.toByteArray();
        }
    }

    static final class ParsedMplsPlayItem {
        final String clipName;
        final long inTimeTicks;
        final long outTimeTicks;
        final Map<Integer, String> pidLanguages;
        final int primaryVideoCodingType;

        ParsedMplsPlayItem(String clipName, long inTimeTicks, long outTimeTicks) {
            this(clipName, inTimeTicks, outTimeTicks, Collections.<Integer, String>emptyMap(), 0);
        }

        ParsedMplsPlayItem(
                String clipName,
                long inTimeTicks,
                long outTimeTicks,
                Map<Integer, String> pidLanguages,
                int primaryVideoCodingType) {
            this.clipName = clipName;
            this.inTimeTicks = inTimeTicks;
            this.outTimeTicks = outTimeTicks;
            this.pidLanguages =
                    pidLanguages == null || pidLanguages.isEmpty()
                            ? Collections.<Integer, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(pidLanguages));
            this.primaryVideoCodingType = primaryVideoCodingType;
        }

        double durationSeconds() {
            return outTimeTicks > inTimeTicks ? (outTimeTicks - inTimeTicks) / 45000.0 : 0.0;
        }
    }

    static final class ParsedMplsPlaylist {
        final String fileName;
        final List<ParsedMplsPlayItem> playItems;
        final double totalDurationSeconds;
        final Map<Integer, String> pidLanguages;
        final int primaryVideoCodingType;

        ParsedMplsPlaylist(
                String fileName, List<ParsedMplsPlayItem> playItems, double totalDurationSeconds) {
            this(
                    fileName,
                    playItems,
                    totalDurationSeconds,
                    Collections.<Integer, String>emptyMap(),
                    0);
        }

        ParsedMplsPlaylist(
                String fileName,
                List<ParsedMplsPlayItem> playItems,
                double totalDurationSeconds,
                Map<Integer, String> pidLanguages,
                int primaryVideoCodingType) {
            this.fileName = fileName;
            this.playItems = playItems;
            this.totalDurationSeconds = totalDurationSeconds;
            this.pidLanguages =
                    pidLanguages == null || pidLanguages.isEmpty()
                            ? Collections.<Integer, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(pidLanguages));
            this.primaryVideoCodingType = primaryVideoCodingType;
        }

        private static int u16BE(byte[] b, int off) {
            return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
        }

        private static long u32BE(byte[] b, int off) {
            return (((long) (b[off] & 0xFF)) << 24)
                    | (((long) (b[off + 1] & 0xFF)) << 16)
                    | (((long) (b[off + 2] & 0xFF)) << 8)
                    | ((long) (b[off + 3] & 0xFF));
        }

        private static String parseIsoLang3(byte[] b, int off) {
            if (off < 0 || off + 3 > b.length) return "";
            char c0 = (char) (b[off] & 0xFF);
            char c1 = (char) (b[off + 1] & 0xFF);
            char c2 = (char) (b[off + 2] & 0xFF);
            if (!isAsciiLetter(c0) || !isAsciiLetter(c1) || !isAsciiLetter(c2)) return "";
            String lang = new String(new char[] {c0, c1, c2}).toLowerCase(Locale.ROOT);
            return "und".equals(lang) ? "" : lang;
        }

        private static boolean isAsciiLetter(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        }

        private static int parseStnTable(
                byte[] bytes, int base, int itemEnd, Map<Integer, String> pidLanguagesOut) {
            int primaryVideoCoding = 0;
            if (itemEnd - base < 34) return 0;
            boolean isMultiAngle = (bytes[base + 10] & 0x10) != 0;
            int cursor = base + 32;
            if (isMultiAngle) {
                if (cursor + 2 > itemEnd) return 0;
                int numAngles = bytes[cursor] & 0xFF;
                cursor += 2;
                if (numAngles > 1) {
                    int extra = (numAngles - 1) * 10;
                    if (extra < 0 || cursor + extra > itemEnd) return 0;
                    cursor += extra;
                }
            }
            if (cursor + 2 > itemEnd) return 0;
            int stnLen = u16BE(bytes, cursor);
            int stnStart = cursor + 2;
            int stnEnd = stnStart + stnLen;
            if (stnLen < 14 || stnEnd > itemEnd) return 0;

            int numVideo = bytes[stnStart + 2] & 0xFF;
            int numAudio = bytes[stnStart + 3] & 0xFF;
            int numPg = bytes[stnStart + 4] & 0xFF;
            int p = stnStart + 14;

            // 1. Primary video streams
            for (int v = 0; v < numVideo && p < stnEnd; v++) {
                int entryLen = bytes[p] & 0xFF;
                int attrPos = p + 1 + entryLen;
                if (attrPos >= stnEnd) return primaryVideoCoding;
                int attrLen = bytes[attrPos] & 0xFF;
                int nextPos = attrPos + 1 + attrLen;
                if (nextPos > stnEnd) return primaryVideoCoding;
                if (v == 0 && attrLen >= 1) {
                    primaryVideoCoding = bytes[attrPos + 1] & 0xFF;
                }
                p = nextPos;
            }
            // 2. Primary audio streams (PID -> ISO-639-2 language)
            for (int a = 0; a < numAudio && p < stnEnd; a++) {
                int entryLen = bytes[p] & 0xFF;
                int attrPos = p + 1 + entryLen;
                if (attrPos >= stnEnd) return primaryVideoCoding;
                int attrLen = bytes[attrPos] & 0xFF;
                int nextPos = attrPos + 1 + attrLen;
                if (nextPos > stnEnd) return primaryVideoCoding;
                int pid = extractStnStreamPid(bytes, p, entryLen);
                if (pid > 0 && attrLen >= 5) {
                    String lang = parseIsoLang3(bytes, attrPos + 3);
                    if (!lang.isEmpty() && !pidLanguagesOut.containsKey(pid)) {
                        pidLanguagesOut.put(pid, lang);
                    }
                }
                p = nextPos;
            }
            // 3. Presentation Graphics (PGS) & Text subtitle streams (PID -> ISO-639-2 language)
            for (int s = 0; s < numPg && p < stnEnd; s++) {
                int entryLen = bytes[p] & 0xFF;
                int attrPos = p + 1 + entryLen;
                if (attrPos >= stnEnd) return primaryVideoCoding;
                int attrLen = bytes[attrPos] & 0xFF;
                int nextPos = attrPos + 1 + attrLen;
                if (nextPos > stnEnd) return primaryVideoCoding;
                int pid = extractStnStreamPid(bytes, p, entryLen);
                if (pid > 0 && attrLen >= 4) {
                    int codingType = bytes[attrPos + 1] & 0xFF;
                    int langOff = codingType == 0x92 ? (attrPos + 3) : (attrPos + 2);
                    if (langOff + 3 <= nextPos) {
                        String lang = parseIsoLang3(bytes, langOff);
                        if (!lang.isEmpty() && !pidLanguagesOut.containsKey(pid)) {
                            pidLanguagesOut.put(pid, lang);
                        }
                    }
                }
                p = nextPos;
            }
            return primaryVideoCoding;
        }

        private static int extractStnStreamPid(byte[] bytes, int entryStart, int entryLen) {
            if (entryLen < 3 || entryStart + 1 + entryLen > bytes.length) return -1;
            int streamType = bytes[entryStart + 1] & 0xFF;
            if (streamType == 1 && entryLen >= 3) {
                return u16BE(bytes, entryStart + 2);
            }
            if (streamType == 2 && entryLen >= 5) {
                return u16BE(bytes, entryStart + 4);
            }
            if ((streamType == 3 || streamType == 4) && entryLen >= 4) {
                return u16BE(bytes, entryStart + 3);
            }
            return -1;
        }

        static ParsedMplsPlaylist parse(String fileName, byte[] bytes) {
            if (bytes == null || bytes.length < 40) return null;
            if (bytes[0] != 'M' || bytes[1] != 'P' || bytes[2] != 'L' || bytes[3] != 'S') {
                return null;
            }
            long playlistStartLong = u32BE(bytes, 8);
            if (playlistStartLong < 40L || playlistStartLong + 10L > bytes.length) return null;
            int playlistStart = (int) playlistStartLong;
            int numPlayItems = u16BE(bytes, playlistStart + 6);
            int pos = playlistStart + 10;
            List<ParsedMplsPlayItem> items = new ArrayList<>();
            Map<Integer, String> mergedLangs = new LinkedHashMap<>();
            int playlistVideoCoding = 0;
            double totalDuration = 0.0;

            for (int i = 0; i < numPlayItems && pos + 2 <= bytes.length; i++) {
                int itemLen = u16BE(bytes, pos);
                if (itemLen < 20 || pos + 2 + itemLen > bytes.length) break;
                int base = pos + 2;
                int itemEnd = base + itemLen;
                String clipName = new String(bytes, base, 5, StandardCharsets.ISO_8859_1).trim();
                long inTime = u32BE(bytes, base + 12);
                long outTime = u32BE(bytes, base + 16);
                Map<Integer, String> itemLangs = new LinkedHashMap<>();
                int itemVideoCoding = parseStnTable(bytes, base, itemEnd, itemLangs);
                if (playlistVideoCoding == 0 && itemVideoCoding != 0) {
                    playlistVideoCoding = itemVideoCoding;
                }
                for (Map.Entry<Integer, String> e : itemLangs.entrySet()) {
                    if (!mergedLangs.containsKey(e.getKey())) {
                        mergedLangs.put(e.getKey(), e.getValue());
                    }
                }
                ParsedMplsPlayItem item =
                        new ParsedMplsPlayItem(
                                clipName, inTime, outTime, itemLangs, itemVideoCoding);
                totalDuration += item.durationSeconds();
                items.add(item);
                pos = itemEnd;
            }
            if (items.isEmpty()) return null;
            return new ParsedMplsPlaylist(
                    fileName, items, totalDuration, mergedLangs, playlistVideoCoding);
        }

        boolean isSuspectedFakeLoop() {
            if (playItems.size() <= 1) return false;
            Map<String, Integer> counts = new HashMap<>();
            int consecutiveDupes = 0;
            for (int i = 0; i < playItems.size(); i++) {
                String key = playItems.get(i).clipName.toUpperCase(Locale.ROOT);
                Integer prev = counts.get(key);
                counts.put(key, prev == null ? 1 : prev + 1);
                if (i > 0 && playItems.get(i - 1).clipName.toUpperCase(Locale.ROOT).equals(key)) {
                    consecutiveDupes++;
                }
            }
            if (consecutiveDupes >= 2) return true;
            int maxSingle = 0;
            for (int c : counts.values()) {
                if (c > maxSingle) maxSingle = c;
            }
            if (maxSingle >= 3) return true;
            if (playItems.size() >= 6 && counts.size() * 1.5 < playItems.size()) return true;
            if (playItems.size() > 40 && counts.size() < playItems.size() * 0.7) return true;
            return false;
        }
    }

    private static final class MplsCandidate {
        final ParsedMplsPlaylist playlist;
        final List<IsoFileEntry> files;
        final long totalBytes;
        final boolean isFakeLoop;

        MplsCandidate(
                ParsedMplsPlaylist playlist,
                List<IsoFileEntry> files,
                long totalBytes,
                boolean isFakeLoop) {
            this.playlist = playlist;
            this.files = files;
            this.totalBytes = totalBytes;
            this.isFakeLoop = isFakeLoop;
        }
    }

    private static final class VobPart {
        final int part;
        final IsoFileEntry file;

        VobPart(int part, IsoFileEntry file) {
            this.part = part;
            this.file = file;
        }
    }

    static PlaylistResolution resolvePlayableEntries(IsoFilesystem fs) throws IOException {
        // 1. Blu-ray BDMV structure
        List<IsoDirEntry> streamDir = fs.listDirectory("BDMV", "STREAM");
        Map<String, IsoFileEntry> m2tsByClip = new LinkedHashMap<>();
        for (IsoDirEntry entry : streamDir) {
            if (entry.isDir || entry.file == null) continue;
            String upper = entry.name.toUpperCase(Locale.ROOT);
            if (upper.endsWith(".M2TS")) {
                String clip = upper.substring(0, upper.length() - 5);
                m2tsByClip.put(clip, entry.file);
            }
        }

        if (!m2tsByClip.isEmpty()) {
            List<MplsCandidate> candidates = new ArrayList<>();
            try {
                List<IsoDirEntry> playlistDir = fs.listDirectory("BDMV", "PLAYLIST");
                List<IsoDirEntry> mplsEntries = new ArrayList<>();
                for (IsoDirEntry entry : playlistDir) {
                    if (entry.isDir || entry.file == null) continue;
                    if (!entry.name.toUpperCase(Locale.ROOT).endsWith(".MPLS")) continue;
                    mplsEntries.add(entry);
                }
                if (mplsEntries.size() > 64) {
                    Collections.sort(
                            mplsEntries,
                            new Comparator<IsoDirEntry>() {
                                @Override
                                public int compare(IsoDirEntry a, IsoDirEntry b) {
                                    return Long.compare(b.file.size, a.file.size);
                                }
                            });
                    mplsEntries = mplsEntries.subList(0, 64);
                }
                for (IsoDirEntry entry : mplsEntries) {
                    byte[] mplsBytes = fs.readFileBytes(entry.file, 2 * 1024 * 1024);
                    ParsedMplsPlaylist parsed = ParsedMplsPlaylist.parse(entry.name, mplsBytes);
                    if (parsed == null) continue;
                    List<IsoFileEntry> files = new ArrayList<>();
                    boolean valid = true;
                    long totalBytes = 0L;
                    for (ParsedMplsPlayItem item : parsed.playItems) {
                        IsoFileEntry f = m2tsByClip.get(item.clipName.toUpperCase(Locale.ROOT));
                        if (f == null || f.size <= 0L || f.size > Long.MAX_VALUE - totalBytes) {
                            valid = false;
                            break;
                        }
                        files.add(f);
                        totalBytes += f.size;
                    }
                    if (valid && !files.isEmpty() && totalBytes > 0L) {
                        candidates.add(
                                new MplsCandidate(
                                        parsed, files, totalBytes, parsed.isSuspectedFakeLoop()));
                    }
                }
            } catch (IOException playlistErr) {
                AppLog.w(
                        "BlurayIsoProxy",
                        "BDMV/PLAYLIST scan partial/failed; using best available stream",
                        playlistErr);
            }

            if (!candidates.isEmpty()) {
                List<MplsCandidate> clean = new ArrayList<>();
                for (MplsCandidate c : candidates) {
                    if (!c.isFakeLoop) clean.add(c);
                }
                List<MplsCandidate> pool = clean.isEmpty() ? candidates : clean;
                Collections.sort(
                        pool,
                        new Comparator<MplsCandidate>() {
                            @Override
                            public int compare(MplsCandidate a, MplsCandidate b) {
                                int durCmp =
                                        Double.compare(
                                                b.playlist.totalDurationSeconds,
                                                a.playlist.totalDurationSeconds);
                                if (durCmp != 0) return durCmp;
                                int sizeCmp = Long.compare(b.totalBytes, a.totalBytes);
                                if (sizeCmp != 0) return sizeCmp;
                                return a.playlist.fileName.compareTo(b.playlist.fileName);
                            }
                        });
                MplsCandidate best = pool.get(0);
                return new PlaylistResolution(
                        best.playlist.fileName,
                        best.files,
                        best.totalBytes,
                        ".m2ts",
                        "video/mp2t",
                        best.playlist.totalDurationSeconds,
                        best.playlist.pidLanguages,
                        best.playlist.primaryVideoCodingType);
            }

            // Fallback: largest .m2ts inside BDMV/STREAM
            IsoFileEntry largestM2ts = null;
            for (IsoFileEntry f : m2tsByClip.values()) {
                if (f.size > 0L && (largestM2ts == null || f.size > largestM2ts.size)) {
                    largestM2ts = f;
                }
            }
            if (largestM2ts != null) {
                return new PlaylistResolution(
                        largestM2ts.name,
                        Collections.singletonList(largestM2ts),
                        largestM2ts.size,
                        ".m2ts",
                        "video/mp2t",
                        0.0);
            }
        }

        // 2. DVD VIDEO_TS/*.VOB fallback
        List<IsoDirEntry> vobDir = fs.listDirectory("VIDEO_TS");
        Map<String, List<VobPart>> titleSets = new LinkedHashMap<>();
        for (IsoDirEntry entry : vobDir) {
            if (entry.isDir || entry.file == null) continue;
            Matcher m = DVD_VOB_PATTERN.matcher(entry.name.toUpperCase(Locale.ROOT));
            if (!m.matches()) continue;
            String setId = m.group(1);
            int part = Integer.parseInt(m.group(2));
            List<VobPart> list = titleSets.get(setId);
            if (list == null) {
                list = new ArrayList<>();
                titleSets.put(setId, list);
            }
            list.add(new VobPart(part, entry.file));
        }
        if (!titleSets.isEmpty()) {
            String bestSetId = null;
            List<VobPart> bestParts = null;
            long bestTotal = -1L;
            for (Map.Entry<String, List<VobPart>> e : titleSets.entrySet()) {
                long sum = 0L;
                boolean overflow = false;
                for (VobPart p : e.getValue()) {
                    if (p.file.size < 0L || p.file.size > Long.MAX_VALUE - sum) {
                        overflow = true;
                        break;
                    }
                    sum += p.file.size;
                }
                if (!overflow && sum > bestTotal) {
                    bestTotal = sum;
                    bestSetId = e.getKey();
                    bestParts = e.getValue();
                }
            }
            if (bestParts != null && bestTotal > 0L) {
                Collections.sort(
                        bestParts,
                        new Comparator<VobPart>() {
                            @Override
                            public int compare(VobPart a, VobPart b) {
                                return Integer.compare(a.part, b.part);
                            }
                        });
                List<IsoFileEntry> files = new ArrayList<>(bestParts.size());
                for (VobPart p : bestParts) files.add(p.file);
                return new PlaylistResolution(
                        "VTS_" + bestSetId, files, bestTotal, ".vob", "video/mpeg", 0.0);
            }
        }
        if (!vobDir.isEmpty()) {
            IsoFileEntry largestVob = null;
            for (IsoDirEntry entry : vobDir) {
                if (entry.isDir || entry.file == null) continue;
                if (entry.name.toUpperCase(Locale.ROOT).endsWith(".VOB")
                        && entry.file.size > 0L
                        && (largestVob == null || entry.file.size > largestVob.size)) {
                    largestVob = entry.file;
                }
            }
            if (largestVob != null) {
                return new PlaylistResolution(
                        largestVob.name,
                        Collections.singletonList(largestVob),
                        largestVob.size,
                        ".vob",
                        "video/mpeg",
                        0.0);
            }
        }

        // 3. Generic data ISO containing a video file at root or 1-level subdir
        IsoFileEntry bestVideo = findLargestVideoFile(fs);
        if (bestVideo != null && bestVideo.size > 0L) {
            String ext = extractVideoExt(bestVideo.name);
            return new PlaylistResolution(
                    bestVideo.name,
                    Collections.singletonList(bestVideo),
                    bestVideo.size,
                    ext,
                    mimeForVideoExt(ext),
                    0.0);
        }

        return null;
    }

    private static IsoFileEntry findLargestVideoFile(IsoFilesystem fs) throws IOException {
        List<IsoDirEntry> root = fs.listDirectory();
        IsoFileEntry best = null;
        int checkedDirs = 0;
        for (IsoDirEntry entry : root) {
            if (!entry.isDir && entry.file != null && isVideoFileName(entry.name)) {
                if (best == null || entry.file.size > best.size) best = entry.file;
            }
        }
        for (IsoDirEntry entry : root) {
            if (entry.isDir && checkedDirs < 8) {
                String upper = entry.name.toUpperCase(Locale.ROOT);
                if ("BDMV".equals(upper)
                        || "CERTIFICATE".equals(upper)
                        || "VIDEO_TS".equals(upper)
                        || "AUDIO_TS".equals(upper)) {
                    continue;
                }
                checkedDirs++;
                for (IsoDirEntry child : fs.listDirectory(entry.name)) {
                    if (!child.isDir && child.file != null && isVideoFileName(child.name)) {
                        if (best == null || child.file.size > best.size) best = child.file;
                    }
                }
            }
        }
        return best;
    }

    private static boolean isVideoFileName(String name) {
        return !extractVideoExt(name).isEmpty();
    }

    private static String extractVideoExt(String name) {
        if (name == null) return "";
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (String ext :
                new String[] {
                    ".m2ts", ".mkv", ".mp4", ".m4v", ".ts", ".mov", ".avi", ".vob", ".mpg", ".mpeg"
                }) {
            if (lower.endsWith(ext)) return ext;
        }
        return "";
    }

    private static String mimeForVideoExt(String ext) {
        if (".m2ts".equals(ext) || ".ts".equals(ext)) return "video/mp2t";
        if (".mkv".equals(ext)) return "video/x-matroska";
        if (".mp4".equals(ext) || ".m4v".equals(ext)) return "video/mp4";
        if (".vob".equals(ext) || ".mpg".equals(ext) || ".mpeg".equals(ext)) return "video/mpeg";
        return "application/octet-stream";
    }

    /** Active local HTTP 206 virtual stream lease for a mounted {@code .iso} disc image. */
    static final class Lease {
        final String id;
        final String token;
        final String streamPath;
        final IsoRangeReader reader;
        final List<VirtualSegment> segments;
        final PlaylistResolution resolution;
        final AtomicBoolean revoked = new AtomicBoolean(false);
        final long createdAtMs = System.currentTimeMillis();
        final Set<HttpURLConnection> activeConns =
                Collections.newSetFromMap(new ConcurrentHashMap<HttpURLConnection, Boolean>());

        Lease(
                String id,
                String token,
                IsoRangeReader reader,
                List<VirtualSegment> segments,
                PlaylistResolution resolution) {
            this.id = id;
            this.token = token;
            this.streamPath = "/bluray/" + id + "/" + token + "/stream" + resolution.fileExt;
            this.reader = reader;
            this.segments = Collections.unmodifiableList(new ArrayList<>(segments));
            this.resolution = resolution;
        }

        void revoke() {
            if (revoked.compareAndSet(false, true)) {
                for (HttpURLConnection conn : activeConns) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
                activeConns.clear();
                reader.close();
            }
        }
    }

    static boolean isIsoTarget(String rawUrlOrPath) {
        return isIsoTarget(rawUrlOrPath, null);
    }

    private static final Pattern EXPLICIT_NON_ISO_EXT_PATTERN =
            Pattern.compile(
                    "(?i)\\.(?:m3u8|m3u|mpd|mp4|mkv|m4v|webm|flv|ts|m2ts|mts|avi|mov|wmv|rmvb|mp3|aac|flac)(?:$|[?&#;\"'\\s\\)\\]）】])");
    private static final Pattern EXPLICIT_NON_ISO_VIDEO_EXT_PATTERN =
            Pattern.compile(
                    "(?i)\\.(?:m3u8|m3u|mpd|mp4|mkv|m4v|webm|flv|ts|m2ts|mts|avi|mov|wmv|rmvb)(?:$|[?&#;\"'\\s\\)\\]）】])");
    private static final Pattern ISO_QUERY_TOKEN_PATTERN =
            Pattern.compile("(?i)\\.iso(?:$|[&\"';\\s\\)\\]】）?#])");
    private static final Pattern ISO_EPISODE_TOKEN_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\.iso(?:$|[^a-z0-9])|(?:^|[^a-z0-9])(?:bdiso|bd[-_.]?iso|dvd[-_.]?iso)(?![a-z0-9])|[\\[\\(【（._\\-\\s]iso[\\]\\)】）])");

    private static String decodePercentUtf8Multi(String input, int maxPasses) {
        String cur = input == null ? "" : input;
        for (int pass = 0; pass < maxPasses && cur.indexOf('%') >= 0; pass++) {
            String next = decodePercentUtf8(cur);
            if (next.equals(cur)) break;
            cur = next;
        }
        return cur;
    }

    static boolean isIsoContentDisposition(String contentDisposition) {
        if (contentDisposition == null || contentDisposition.trim().isEmpty()) return false;
        String decoded = decodePercentUtf8Multi(contentDisposition, 2);
        return ISO_QUERY_TOKEN_PATTERN.matcher(decoded).find();
    }

    static boolean hasIsoMagicAtSector16(byte[] sector16Head) {
        if (sector16Head == null || sector16Head.length < 6) return false;
        // ISO-9660 ("CD001") or UDF VRS ("BEA01" / "NSR02" / "NSR03") at bytes 1..5
        byte b1 = sector16Head[1];
        byte b2 = sector16Head[2];
        byte b3 = sector16Head[3];
        byte b4 = sector16Head[4];
        byte b5 = sector16Head[5];
        if (b1 == 'C' && b2 == 'D' && b3 == '0' && b4 == '0' && b5 == '1') return true;
        if (b1 == 'B' && b2 == 'E' && b3 == 'A' && b4 == '0' && b5 == '1') return true;
        return b1 == 'N' && b2 == 'S' && b3 == 'R' && b4 == '0' && (b5 == '2' || b5 == '3');
    }

    static boolean hasValidUdfAvdp(byte[] avdpHead, long expectedSector) {
        if (avdpHead == null || avdpHead.length < 16) return false;
        if (IsoFilesystem.u16LE(avdpHead, 0) != 2) return false;
        int sum = 0;
        for (int i = 0; i < 16; i++) {
            if (i == 4) continue;
            sum += (avdpHead[i] & 0xFF);
        }
        if ((sum & 0xFF) != (avdpHead[4] & 0xFF)) return false;
        long tagLoc = IsoFilesystem.u32LE(avdpHead, 12);
        return expectedSector < 0L || tagLoc == expectedSector;
    }

    private static boolean allZeroBytes(byte[] buf, int count) {
        if (buf == null || buf.length < count) return false;
        for (int i = 0; i < count; i++) {
            if (buf[i] != 0) return false;
        }
        return true;
    }

    /**
     * Lightweight byte-signature probe (1 small Range request to sector 16 {@code bytes=32768-32775},
     * plus optional 32-byte sector-256 AVDP fallback only if sector 16 is all-zero) to recognize
     * opaque-URL / spider-renamed Blu-ray &amp; DVD {@code .iso} streams without downloading the file.
     */
    static boolean probeIsIsoStream(String rawUrlOrPath, Map<String, String> headers) {
        if (rawUrlOrPath == null || rawUrlOrPath.trim().isEmpty()) return false;
        String trimmed = rawUrlOrPath.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            HttpRangeIsoReader reader = null;
            Runnable cancelHook = null;
            try {
                final HttpRangeIsoReader r = new HttpRangeIsoReader(trimmed, headers);
                reader = r;
                cancelHook = r::close;
                RequestScope.onCancel(cancelHook);
                HttpURLConnection conn =
                        r.openRangeConnection("bytes=32768-32775", 3500, 4500, null);
                byte[] sec16 = new byte[0];
                try {
                    int status = conn.getResponseCode();
                    if (status == 206 || status == 200) {
                        if (isIsoContentDisposition(conn.getHeaderField("Content-Disposition"))) {
                            return true;
                        }
                        String ct = conn.getHeaderField("Content-Type");
                        if (ct != null) {
                            String ctLower = ct.toLowerCase(Locale.ROOT);
                            if (ctLower.contains("iso9660") || ctLower.contains("x-iso")) {
                                return true;
                            }
                        }
                        if (status == 206) {
                            long[] cr =
                                    HttpRangeIsoReader.parseContentRangeDetail(
                                            conn.getHeaderField("Content-Range"));
                            if (cr == null || cr[0] != 32768L) {
                                return false;
                            }
                        }
                        try (InputStream in = conn.getInputStream()) {
                            if (status == 200) {
                                HttpRangeIsoReader.skipFully(in, 32768L);
                            }
                            byte[] buf = new byte[8];
                            int got = 0;
                            while (got < buf.length) {
                                int n = in.read(buf, got, buf.length - got);
                                if (n < 0) break;
                                got += n;
                            }
                            sec16 = got == buf.length ? buf : Arrays.copyOf(buf, got);
                        }
                    } else {
                        return false;
                    }
                } finally {
                    r.detachConn(conn, null);
                }
                if (hasIsoMagicAtSector16(sec16)) return true;
                if (sec16.length >= 6 && allZeroBytes(sec16, 6)) {
                    byte[] avdp = r.readAt(256L * SECTOR_SIZE, 32, 3500, 4500, 1);
                    return hasValidUdfAvdp(avdp, 256L);
                }
                return false;
            } catch (Throwable ignored) {
                return false;
            } finally {
                if (cancelHook != null) RequestScope.offCancel(cancelHook);
                if (reader != null) reader.close();
            }
        }
        LocalFileIsoReader local = null;
        try {
            File f = resolveLocalFile(trimmed);
            if (f == null || !f.isFile() || f.length() < 32776L) return false;
            local = new LocalFileIsoReader(f);
            byte[] sec16 = local.readAt(16L * SECTOR_SIZE, 8);
            if (hasIsoMagicAtSector16(sec16)) return true;
            if (sec16.length >= 6 && allZeroBytes(sec16, 6) && f.length() >= 257L * SECTOR_SIZE) {
                byte[] avdp = local.readAt(256L * SECTOR_SIZE, 32);
                return hasValidUdfAvdp(avdp, 256L);
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (local != null) local.close();
        }
    }

    static File resolveLocalFile(String target) {
        if (target == null || target.trim().isEmpty()) return null;
        String trimmed = target.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file:")) {
            int q = trimmed.indexOf('?');
            int hash = trimmed.indexOf('#');
            int cut = (q >= 0 && hash >= 0) ? Math.min(q, hash) : Math.max(q, hash);
            String noQuery = cut >= 0 ? trimmed.substring(0, cut) : trimmed;
            if (noQuery.toLowerCase(Locale.ROOT).startsWith("file://")) {
                try {
                    URI uri = URI.create(noQuery);
                    if (uri.getPath() != null && !uri.getPath().isEmpty()) {
                        return new File(uri);
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
            String rest = noQuery.substring(5);
            if (rest.toLowerCase(Locale.ROOT).startsWith("//localhost/")) {
                rest = rest.substring("//localhost".length());
            } else if (rest.startsWith("///")) {
                rest = rest.substring(2);
            } else if (rest.startsWith("//")) {
                rest = rest.substring(2);
            }
            String decoded = decodePercentUtf8(rest);
            if (decoded.length() >= 3
                    && decoded.charAt(0) == '/'
                    && Character.isLetter(decoded.charAt(1))
                    && decoded.charAt(2) == ':'
                    && File.separatorChar == '\\') {
                decoded = decoded.substring(1);
            }
            return new File(decoded);
        }
        int q = trimmed.indexOf('?');
        int hash = trimmed.indexOf('#');
        int cut = (q >= 0 && hash >= 0) ? Math.min(q, hash) : Math.max(q, hash);
        String clean = cut >= 0 ? trimmed.substring(0, cut) : trimmed;
        File direct = new File(clean);
        if (direct.isFile() || clean.indexOf('%') < 0) {
            return direct;
        }
        File decodedFile = new File(decodePercentUtf8(clean));
        return decodedFile.isFile() ? decodedFile : direct;
    }

    private static String decodePercentUtf8(String input) {
        if (input == null || input.indexOf('%') < 0) return input == null ? "" : input;
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < input.length()) {
                int hi = Character.digit(input.charAt(i + 1), 16);
                int lo = Character.digit(input.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            out.write(utf8, 0, utf8.length);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static boolean isIsoTarget(String rawUrlOrPath, Cms.Episode ep) {
        if (ep != null && ep.media != null && ep.media.optBoolean("_isoHint", false)) {
            return true;
        }
        if (rawUrlOrPath == null || rawUrlOrPath.trim().isEmpty()) return false;
        String trimmed = rawUrlOrPath.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("file://")) {
            try {
                URI uri = URI.create(ProxyAddress.normalizeMediaHttpUrl(trimmed));
                String rawPath = uri.getRawPath();
                String path =
                        rawPath != null && !rawPath.isEmpty()
                                ? decodePercentUtf8(rawPath)
                                : uri.getPath();
                String lowerPath = path == null ? "" : path.toLowerCase(Locale.ROOT);
                if (lowerPath.endsWith(".iso")) {
                    return true;
                }
                int lastSlash = lowerPath.lastIndexOf('/');
                String lastSegment =
                        lastSlash >= 0 ? lowerPath.substring(lastSlash + 1) : lowerPath;
                if (EXPLICIT_NON_ISO_EXT_PATTERN.matcher(lastSegment).find()) {
                    return false;
                }
                String rawQuery = uri.getRawQuery();
                if (rawQuery != null && !rawQuery.isEmpty()) {
                    String decodedQuery = decodePercentUtf8Multi(rawQuery, 2);
                    if (ISO_QUERY_TOKEN_PATTERN.matcher(decodedQuery).find()) {
                        return true;
                    }
                }
                // Cloud-drive CDN URLs (Quark/UC/115/Ali/Baidu) and spider local proxies
                // (/proxy?do=quark&..., /cloud/<id>) frequently use opaque token paths without a
                // .iso suffix; fall back to episode name detection safely because open() fast-paths
                // non-ISO containers on the first 2 KiB probe.
                if (ep != null
                        && (hasIsoEpisodeName(ep.name)
                                || (ep.media != null
                                        && hasIsoEpisodeName(
                                                ep.media.optString("_episodeName", ""))))) {
                    return true;
                }
                return false;
            } catch (IllegalArgumentException ignored) {
                int q = lower.indexOf('?');
                String clean = q >= 0 ? lower.substring(0, q) : lower;
                if (decodePercentUtf8(clean).toLowerCase(Locale.ROOT).endsWith(".iso")) {
                    return true;
                }
                if (q >= 0) {
                    String decodedQuery = decodePercentUtf8Multi(trimmed.substring(q + 1), 2);
                    if (ISO_QUERY_TOKEN_PATTERN.matcher(decodedQuery).find()) {
                        return true;
                    }
                }
                int lastSlash = clean.lastIndexOf('/');
                String lastSegment = lastSlash >= 0 ? clean.substring(lastSlash + 1) : clean;
                return ep != null
                        && !EXPLICIT_NON_ISO_EXT_PATTERN.matcher(lastSegment).find()
                        && (hasIsoEpisodeName(ep.name)
                                || (ep.media != null
                                        && hasIsoEpisodeName(
                                                ep.media.optString("_episodeName", ""))));
            }
        }
        String cleanPath = decodePercentUtf8(trimmed.split("[?#]", 2)[0]).toLowerCase(Locale.ROOT);
        return cleanPath.endsWith(".iso");
    }

    private static final Pattern NON_ISO_RELEASE_TAG_PATTERN =
            Pattern.compile(
                    "(?i)(?:^|[^a-z0-9])(?:remux|bdrip|brrip|web[-_.]?dl|webrip|hdtv)(?![a-z0-9])");
    private static final Pattern BLURAY_DISC_HINT_PATTERN =
            Pattern.compile("(?i)(?:蓝光原盘|uhd原盘|4k原盘|原盘|(?:^|[^a-z0-9])bdmv(?![a-z0-9]))");

    static boolean hasIsoEpisodeName(String episodeName) {
        if (episodeName == null || episodeName.trim().isEmpty()) return false;
        String clean = episodeName.trim();
        if (clean.toLowerCase(Locale.ROOT).endsWith(".iso")) {
            return true;
        }
        if (EXPLICIT_NON_ISO_VIDEO_EXT_PATTERN.matcher(clean).find()) {
            return false;
        }
        if (ISO_EPISODE_TOKEN_PATTERN.matcher(clean).find()) {
            return true;
        }
        return !NON_ISO_RELEASE_TAG_PATTERN.matcher(clean).find()
                && BLURAY_DISC_HINT_PATTERN.matcher(clean).find();
    }

    private static volatile BlurayIsoProxy sharedInstance;

    static synchronized BlurayIsoProxy shared() throws IOException {
        if (sharedInstance == null || sharedInstance.closed) {
            sharedInstance = new BlurayIsoProxy();
        }
        return sharedInstance;
    }

    static void releaseLeaseIfActive(String leaseId) {
        if (leaseId == null || leaseId.trim().isEmpty()) return;
        BlurayIsoProxy inst = sharedInstance;
        if (inst == null || inst.closed) return;
        inst.releaseLease(leaseId.trim());
    }

    static boolean isPlayableContainerMagic(byte[] header, int len) {
        if (header == null || len < 4) return false;
        int b0 = header[0] & 0xFF;
        int b1 = header[1] & 0xFF;
        int b2 = header[2] & 0xFF;
        int b3 = header[3] & 0xFF;
        // Matroska / MKV / WebM (EBML)
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return true;
        // MP4 / MOV / M4V ISO Base Media boxes (ftyp / moov / mdat / wide / free)
        if (len >= 8) {
            int f0 = header[4] & 0xFF;
            int f1 = header[5] & 0xFF;
            int f2 = header[6] & 0xFF;
            int f3 = header[7] & 0xFF;
            if ((f0 == 'f' && f1 == 't' && f2 == 'y' && f3 == 'p')
                    || (f0 == 'm' && f1 == 'o' && f2 == 'o' && f3 == 'v')
                    || (f0 == 'm' && f1 == 'd' && f2 == 'a' && f3 == 't')
                    || (f0 == 'w' && f1 == 'i' && f2 == 'd' && f3 == 'e')
                    || (f0 == 'f' && f1 == 'r' && f2 == 'e' && f3 == 'e')) {
                return true;
            }
        }
        // AVI / RIFF
        if (b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F') return true;
        // FLV
        if (b0 == 'F' && b1 == 'L' && b2 == 'V') return true;
        // Ogg
        if (b0 == 'O' && b1 == 'g' && b2 == 'g' && b3 == 'S') return true;
        // ASF / WMV
        if (b0 == 0x30 && b1 == 0x26 && b2 == 0xB2 && b3 == 0x75) return true;
        // MPEG-PS / elementary stream pack header
        if (b0 == 0x00 && b1 == 0x00 && b2 == 0x01 && (b3 == 0xBA || b3 == 0xB3)) return true;
        // MPEG-TS (188-byte packet sync 0x47) or BDAV M2TS (192-byte packet sync at +4 and +196)
        if (b0 == 0x47 && (len < 189 || (header[188] & 0xFF) == 0x47)) return true;
        if (len >= 197 && (header[4] & 0xFF) == 0x47 && (header[196] & 0xFF) == 0x47) {
            return true;
        }
        return false;
    }

    static boolean isBlurayProxyUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        try {
            URI uri = URI.create(url.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
            if (!ProxyAddress.isLoopbackHost(uri.getHost())) return false;
            String path = uri.getPath();
            return path != null && path.startsWith("/bluray/");
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean hasActiveLease(String leaseId) {
        if (leaseId == null || leaseId.trim().isEmpty()) return false;
        BlurayIsoProxy inst = sharedInstance;
        if (inst == null || inst.closed) return false;
        Lease l = inst.leases.get(leaseId.trim());
        return l != null && !l.revoked.get();
    }

    private static Lease resolveActiveLeaseFromProxyUrl(String proxyUrl) {
        if (!isBlurayProxyUrl(proxyUrl)) return null;
        BlurayIsoProxy inst = sharedInstance;
        if (inst == null || inst.closed) return null;
        try {
            URI uri = URI.create(proxyUrl.trim());
            String path = uri.getPath();
            if (path == null) return null;
            String[] segs = path.split("/");
            if (segs.length < 5 || !"bluray".equals(segs[1])) return null;
            Lease lease = inst.leases.get(segs[2]);
            if (lease == null || lease.revoked.get()) return null;
            if (!MessageDigest.isEqual(
                    lease.token.getBytes(StandardCharsets.UTF_8),
                    segs[3].getBytes(StandardCharsets.UTF_8))) {
                return null;
            }
            return lease;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Map<Integer, String> resolveLeasePidLanguages(String proxyUrl) {
        Lease lease = resolveActiveLeaseFromProxyUrl(proxyUrl);
        if (lease == null || lease.resolution == null || lease.resolution.pidLanguages == null) {
            return Collections.emptyMap();
        }
        return lease.resolution.pidLanguages;
    }

    static int resolveLeasePrimaryVideoCodingType(String proxyUrl) {
        Lease lease = resolveActiveLeaseFromProxyUrl(proxyUrl);
        if (lease == null || lease.resolution == null) return 0;
        return lease.resolution.primaryVideoCodingType;
    }

    static boolean resolveLeaseHasDolbyVision(String proxyUrl) {
        Lease lease = resolveActiveLeaseFromProxyUrl(proxyUrl);
        return lease != null && lease.resolution != null && lease.resolution.hasDolbyVision;
    }

    static boolean probeM2tsHasDolbyVision(byte[] buf, int len) {
        if (buf == null || len < 192) return false;
        int limit = Math.min(len, buf.length);
        for (int off = 0; off + 192 <= limit; off += 192) {
            if ((buf[off + 4] & 0xFF) != 0x47) break;
            int pid = ((buf[off + 5] & 0x1F) << 8) | (buf[off + 6] & 0xFF);
            if (pid == 0x1015) return true;
        }
        for (int i = 0; i + 4 <= limit; i++) {
            if (buf[i] == 'D' && buf[i + 1] == 'O' && buf[i + 2] == 'V' && buf[i + 3] == 'I') {
                return true;
            }
        }
        return false;
    }

    private static boolean probeFirstSegmentDolbyVision(
            BlockCachedReader cached, List<VirtualSegment> segments, String fileExt) {
        if (cached == null
                || segments == null
                || segments.isEmpty()
                || !".m2ts".equalsIgnoreCase(fileExt)) {
            return false;
        }
        try {
            IsoFileEntry first = segments.get(0).file;
            if (first == null) return false;
            if (first.inlineData != null && first.inlineData.length >= 192) {
                return probeM2tsHasDolbyVision(first.inlineData, first.inlineData.length);
            }
            if (first.extents != null && !first.extents.isEmpty()) {
                IsoExtent ext = first.extents.get(0);
                int readLen = (int) Math.min(96 * 1024L, ext.length);
                if (readLen >= 192) {
                    byte[] sample = cached.readBytes(ext.isoOffset, readLen);
                    return probeM2tsHasDolbyVision(sample, sample.length);
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static void releaseInactiveLeases(MainActivity a) {
        releaseInactiveLeases(a, "");
    }

    static void releaseInactiveLeases(MainActivity a, String extraKeepLeaseId) {
        BlurayIsoProxy inst = sharedInstance;
        if (inst == null || inst.closed) return;
        Set<String> keep = new HashSet<>();
        if (extraKeepLeaseId != null && !extraKeepLeaseId.trim().isEmpty()) {
            keep.add(extraKeepLeaseId.trim());
        }
        if (a != null) {
            collectLeaseId(keep, a.activeEpisode);
            if (a.playbackControls != null) {
                collectLeaseId(keep, a.playbackControls.resolved);
            }
        }
        inst.releaseExcept(keep);
    }

    private static void collectLeaseId(Set<String> out, Cms.Episode ep) {
        if (ep == null || ep.media == null) return;
        String id = ep.media.optString("_blurayLeaseId", "").trim();
        if (!id.isEmpty()) out.add(id);
    }

    private final ServerSocket server;
    private final Map<String, Lease> leases = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor connectionPool =
            new ThreadPoolExecutor(
                    0,
                    MAX_CONCURRENT_REQUESTS * 2,
                    30,
                    TimeUnit.SECONDS,
                    new SynchronousQueue<Runnable>(),
                    r -> {
                        Thread t = new Thread(r, "marco-bluray-iso-conn");
                        t.setDaemon(true);
                        return t;
                    });
    private volatile boolean closed;

    BlurayIsoProxy() throws IOException {
        ServerSocket bound = new ServerSocket();
        try {
            bound.setReuseAddress(true);
            bound.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
        } catch (Throwable bindErr) {
            try {
                bound.close();
            } catch (Throwable ignored) {
            }
            if (bindErr instanceof IOException) throw (IOException) bindErr;
            if (bindErr instanceof RuntimeException) throw (RuntimeException) bindErr;
            throw new IOException("BlurayIsoProxy bind failed", bindErr);
        }
        this.server = bound;
        Thread accept =
                new Thread(
                        () -> {
                            while (!closed) {
                                Socket sock = null;
                                try {
                                    sock = server.accept();
                                    final Socket accepted = sock;
                                    connectionPool.execute(() -> serve(accepted));
                                    sock = null;
                                } catch (Throwable e) {
                                    if (sock != null) {
                                        try {
                                            sock.close();
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    if (!closed) {
                                        try {
                                            Thread.sleep(20L);
                                        } catch (InterruptedException ie) {
                                            Thread.currentThread().interrupt();
                                            break;
                                        }
                                    }
                                }
                            }
                        },
                        "marco-bluray-iso-accept");
        accept.setDaemon(true);
        accept.start();
    }

    int getPort() {
        return server.getLocalPort();
    }

    String leaseUrl(Lease lease) {
        return "http://127.0.0.1:" + getPort() + lease.streamPath;
    }

    /**
     * Attempts to mount an {@code .iso} URL or file and register a virtual HTTP 206 streaming
     * lease.
     *
     * <p>Returns {@code null} when the target is a disguised playable container (MKV/MP4/TS/M2TS
     * renamed to {@code .iso}) or is not a recognizable UDF 2.50 / ISO-9660 volume, allowing the
     * caller to fall back seamlessly to direct streaming. Throws {@link BlurayIsoException} when a
     * valid UDF/ISO-9660 filesystem was mounted but contains no playable video stream.
     */
    Lease open(String target, Map<String, String> headers) throws IOException {
        return open(target, headers, null);
    }

    Lease open(String target, Map<String, String> headers, CancelCheck cancelled)
            throws IOException {
        if (cancelled != null && cancelled.isCancelled()) {
            throw new IOException("ISO 挂载已取消");
        }
        final IsoRangeReader reader = createReader(target, headers);
        Runnable cancelHook = reader::close;
        RequestScope.onCancel(cancelHook);
        try {
            return openWithReader(reader, DEFAULT_MOUNT_TIMEOUT_MS, cancelled);
        } finally {
            RequestScope.offCancel(cancelHook);
        }
    }

    Lease openWithReader(IsoRangeReader reader, long mountTimeoutMs) throws IOException {
        return openWithReader(reader, mountTimeoutMs, null);
    }

    private static long effectiveReadableLength(IsoFileEntry f) {
        if (f == null || f.size <= 0L) return 0L;
        if (f.inlineData != null) {
            return Math.min(f.size, (long) f.inlineData.length);
        }
        long covered = 0L;
        for (IsoExtent ext : f.extents) {
            if (ext.length <= 0L) continue;
            if (ext.length > Long.MAX_VALUE - covered) {
                covered = Long.MAX_VALUE;
                break;
            }
            covered += ext.length;
        }
        return Math.min(f.size, covered);
    }

    private void evictExcessLeasesIfNeeded() {
        while (leases.size() >= MAX_ACTIVE_LEASES) {
            Lease oldest = null;
            for (Lease cand : leases.values()) {
                if (oldest == null || cand.createdAtMs < oldest.createdAtMs) {
                    oldest = cand;
                }
            }
            if (oldest == null) break;
            Lease removed = leases.remove(oldest.id);
            if (removed != null) removed.revoke();
        }
    }

    Lease openWithReader(IsoRangeReader reader, long mountTimeoutMs, CancelCheck cancelled)
            throws IOException {
        boolean handedOff = false;
        BlockCachedReader cached =
                new BlockCachedReader(reader, mountTimeoutMs, MOUNT_BLOCK_SIZE, cancelled);
        try {
            byte[] head = cached.readBytes(0L, SECTOR_SIZE);
            if (head.length == 0) return null;
            // Fast-path disguised MKV/MP4/TS/M2TS/AVI/FLV files renamed to .iso
            if (isPlayableContainerMagic(head, Math.min(head.length, 256))) {
                AppLog.i(
                        "BlurayIsoProxy",
                        "Disguised container detected at byte 0; bypassing ISO mount");
                return null;
            }
            IsoFilesystem fs = IsoFilesystem.tryMountUdf(cached);
            PlaylistResolution resolution = fs != null ? resolvePlayableEntries(fs) : null;
            if (resolution == null || resolution.files.isEmpty() || resolution.totalBytes <= 0L) {
                IsoFilesystem iso9660 = IsoFilesystem.tryMountIso9660(cached);
                if (iso9660 != null) {
                    PlaylistResolution isoRes = resolvePlayableEntries(iso9660);
                    if (isoRes != null && !isoRes.files.isEmpty() && isoRes.totalBytes > 0L) {
                        fs = iso9660;
                        resolution = isoRes;
                    } else if (fs == null) {
                        fs = iso9660;
                    }
                }
            }
            if (fs == null) {
                return null;
            }
            if (resolution == null || resolution.files.isEmpty() || resolution.totalBytes <= 0L) {
                throw new BlurayIsoException(
                        "iso_no_playable_video", "当前光盘镜像(.iso)中未找到可播放视频，请切换其他线路");
            }
            List<VirtualSegment> segments = new ArrayList<>(resolution.files.size());
            long cursor = 0L;
            for (IsoFileEntry f : resolution.files) {
                long segLen = effectiveReadableLength(f);
                if (segLen <= 0L) continue;
                if (segLen > Long.MAX_VALUE - cursor) {
                    throw new BlurayIsoException("iso_invalid_size", "当前光盘镜像(.iso)元数据异常，请切换其他线路");
                }
                segments.add(new VirtualSegment(cursor, cursor + segLen - 1L, f));
                cursor += segLen;
            }
            if (segments.isEmpty() || cursor <= 0L) {
                throw new BlurayIsoException(
                        "iso_no_playable_video", "当前光盘镜像(.iso)中未找到可播放视频，请切换其他线路");
            }
            boolean detectedDv =
                    resolution.hasDolbyVision
                            || probeFirstSegmentDolbyVision(cached, segments, resolution.fileExt);
            if (cursor != resolution.totalBytes || detectedDv != resolution.hasDolbyVision) {
                resolution =
                        new PlaylistResolution(
                                resolution.playlistName,
                                resolution.files,
                                cursor,
                                resolution.fileExt,
                                resolution.contentType,
                                resolution.durationSeconds,
                                resolution.pidLanguages,
                                resolution.primaryVideoCodingType,
                                detectedDv);
            }
            if ((cancelled != null && cancelled.isCancelled())
                    || Thread.currentThread().isInterrupted()) {
                throw new IOException("ISO 挂载已取消");
            }
            evictExcessLeasesIfNeeded();
            String id = UUID.randomUUID().toString().replace("-", "");
            String token = UUID.randomUUID().toString().replace("-", "");
            Lease lease = new Lease(id, token, reader, segments, resolution);
            leases.put(id, lease);
            handedOff = true;
            AppLog.i(
                    "BlurayIsoProxy",
                    "Mounted "
                            + (fs.isUdf ? "UDF" : "ISO9660")
                            + " disc -> "
                            + resolution.playlistName
                            + " ("
                            + resolution.totalBytes
                            + " bytes, "
                            + resolution.files.size()
                            + " clip(s))");
            return lease;
        } finally {
            cached.clearReaderDeadline();
            if (!handedOff) {
                reader.close();
            }
        }
    }

    private static IsoRangeReader createReader(String target, Map<String, String> headers) {
        String trimmed = target.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return new HttpRangeIsoReader(trimmed, headers);
        }
        return new LocalFileIsoReader(resolveLocalFile(trimmed));
    }

    void releaseLease(String leaseId) {
        if (leaseId == null || leaseId.isEmpty()) return;
        Lease removed = leases.remove(leaseId);
        if (removed != null) removed.revoke();
    }

    void releaseExcept(Set<String> keepIds) {
        for (Map.Entry<String, Lease> entry : new ArrayList<>(leases.entrySet())) {
            if (keepIds != null && keepIds.contains(entry.getKey())) continue;
            Lease removed = leases.remove(entry.getKey());
            if (removed != null) removed.revoke();
        }
    }

    private void serve(Socket socket) {
        try (Socket s = socket) {
            if (s.getInetAddress() == null || !s.getInetAddress().isLoopbackAddress()) return;
            try {
                s.setTcpNoDelay(true);
            } catch (Throwable ignored) {
            }
            s.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);

            String reqLine = readHttpLine(in, 4096);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].trim().toUpperCase(Locale.ROOT);
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendSimpleError(out, 405, "Method Not Allowed");
                return;
            }
            String rawTarget = parts[1].trim();
            int q = rawTarget.indexOf('?');
            String path = q >= 0 ? rawTarget.substring(0, q) : rawTarget;

            Map<String, String> reqHeaders = new HashMap<>();
            int headerCount = 0;
            int totalHeaderBytes = reqLine.length();
            for (; ; ) {
                String line = readHttpLine(in, 4096);
                if (line == null || line.isEmpty()) break;
                headerCount++;
                totalHeaderBytes += line.length() + 2;
                if (headerCount > MAX_SERVE_HEADER_COUNT
                        || totalHeaderBytes > MAX_SERVE_HEADER_BYTES) {
                    sendSimpleError(out, 431, "Request Header Fields Too Large");
                    return;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String val = line.substring(colon + 1).trim();
                    if (("host".equals(name)
                                    || "origin".equals(name)
                                    || "sec-fetch-site".equals(name))
                            && reqHeaders.containsKey(name)) {
                        sendSimpleError(out, 400, "Bad Request");
                        return;
                    }
                    reqHeaders.put(name, val);
                }
            }
            String origin = reqHeaders.get("origin");
            if (origin != null && !origin.isEmpty()) {
                sendSimpleError(out, 403, "Forbidden");
                return;
            }
            String secFetchSite = reqHeaders.get("sec-fetch-site");
            if (secFetchSite != null
                    && !secFetchSite.isEmpty()
                    && !"none".equalsIgnoreCase(secFetchSite.trim())
                    && !"same-origin".equalsIgnoreCase(secFetchSite.trim())) {
                sendSimpleError(out, 403, "Forbidden");
                return;
            }
            String host = reqHeaders.get("host");
            if (host != null && !host.isEmpty()) {
                String hostOnly =
                        host.startsWith("[") && host.indexOf(']') > 0
                                ? host.substring(0, host.indexOf(']') + 1)
                                : host.split(":", 2)[0];
                if (!ProxyAddress.isLoopbackHost(hostOnly)) {
                    sendSimpleError(out, 403, "Forbidden");
                    return;
                }
            }

            // Expected path: /bluray/<id>/<token>/stream.<ext>
            String[] segs = path.split("/");
            if (segs.length < 5 || !"bluray".equals(segs[1])) {
                sendSimpleError(out, 404, "Not Found");
                return;
            }
            Lease lease = leases.get(segs[2]);
            if (lease == null
                    || lease.revoked.get()
                    || !MessageDigest.isEqual(
                            lease.token.getBytes(StandardCharsets.UTF_8),
                            segs[3].getBytes(StandardCharsets.UTF_8))
                    || !lease.streamPath.equals(path)) {
                sendSimpleError(out, 410, "Gone");
                return;
            }

            long total = lease.resolution.totalBytes;
            String rawRange = reqHeaders.get("range");
            long[] range = parseByteRange(rawRange, total);
            if (rawRange != null && !rawRange.isEmpty() && range == null) {
                StringBuilder hdr = new StringBuilder();
                hdr.append("HTTP/1.1 416 Range Not Satisfiable\r\n");
                hdr.append("Content-Range: bytes */").append(total).append("\r\n");
                hdr.append("Content-Length: 0\r\n");
                hdr.append("Connection: close\r\n\r\n");
                out.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            }

            boolean isRange = range != null;
            long reqStart = isRange ? range[0] : 0L;
            long reqEnd = isRange ? range[1] : Math.max(0L, total - 1L);
            long contentLen = total == 0L ? 0L : (reqEnd - reqStart + 1L);

            StringBuilder head = new StringBuilder();
            head.append(isRange ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            head.append("Accept-Ranges: bytes\r\n");
            head.append("Content-Type: ").append(lease.resolution.contentType).append("\r\n");
            head.append("Cache-Control: no-store\r\n");
            if (isRange) {
                head.append("Content-Range: bytes ")
                        .append(reqStart)
                        .append('-')
                        .append(reqEnd)
                        .append('/')
                        .append(total)
                        .append("\r\n");
            }
            head.append("Content-Length: ").append(contentLen).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            if ("HEAD".equals(method) || contentLen <= 0L) {
                return;
            }
            streamVirtualRange(lease, reqStart, reqEnd, out);
            out.flush();
        } catch (IOException ignored) {
            // Client disconnect / seek abort
        } catch (Throwable error) {
            AppLog.w("BlurayIsoProxy", "serve failed", error);
        }
    }

    private static void streamVirtualRange(
            Lease lease, long reqStart, long reqEnd, OutputStream out) throws IOException {
        List<VirtualSegment> segments = lease.segments;
        int lo = 0;
        int hi = segments.size() - 1;
        int segIdx = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            VirtualSegment seg = segments.get(mid);
            if (reqStart < seg.virtualStart) {
                hi = mid - 1;
            } else if (reqStart > seg.virtualEnd) {
                lo = mid + 1;
            } else {
                segIdx = mid;
                break;
            }
        }

        long cursor = reqStart;
        while (cursor <= reqEnd && segIdx < segments.size() && !lease.revoked.get()) {
            VirtualSegment seg = segments.get(segIdx);
            if (cursor > seg.virtualEnd) {
                segIdx++;
                continue;
            }
            long segEndWant = Math.min(reqEnd, seg.virtualEnd);
            long inFileOffset = cursor - seg.virtualStart;
            long inFileEnd = segEndWant - seg.virtualStart;

            if (seg.file.inlineData != null) {
                int start = (int) Math.min(seg.file.inlineData.length, inFileOffset);
                int len =
                        (int)
                                Math.min(
                                        seg.file.inlineData.length - start,
                                        inFileEnd - inFileOffset + 1L);
                if (len > 0) {
                    out.write(seg.file.inlineData, start, len);
                    cursor += len;
                }
                segIdx++;
                continue;
            }

            long extBaseInFile = 0L;
            for (IsoExtent ext : seg.file.extents) {
                if (cursor > segEndWant || lease.revoked.get()) break;
                long extEndInFile = extBaseInFile + ext.length - 1L;
                if (inFileOffset <= extEndInFile) {
                    long extReadOffset = ext.isoOffset + (inFileOffset - extBaseInFile);
                    long wantLen = Math.min(extEndInFile, inFileEnd) - inFileOffset + 1L;
                    lease.reader.streamRange(
                            extReadOffset, wantLen, out, lease.revoked, lease.activeConns);
                    inFileOffset += wantLen;
                    cursor += wantLen;
                }
                extBaseInFile += ext.length;
            }
            if (!lease.revoked.get() && cursor <= segEndWant) {
                throw new EOFException(
                        "ISO virtual extent short: cursor="
                                + cursor
                                + " expectedEnd="
                                + segEndWant);
            }
            segIdx++;
        }
    }

    static long[] parseByteRange(String raw, long total) {
        if (raw == null || raw.trim().isEmpty() || total <= 0L) return null;
        String trimmed = raw.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).startsWith("bytes=")) return null;
        String spec = trimmed.substring(6).split(",", 2)[0].trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String left = spec.substring(0, dash).trim();
        String right = spec.substring(dash + 1).trim();
        try {
            if (left.isEmpty()) {
                long suffix = Long.parseLong(right);
                if (suffix <= 0L) return null;
                long start = Math.max(0L, total - suffix);
                return new long[] {start, total - 1L};
            }
            long start = Long.parseLong(left);
            if (start < 0L || start >= total) return null;
            long end = right.isEmpty() ? total - 1L : Long.parseLong(right);
            if (end < start) return null;
            return new long[] {start, Math.min(end, total - 1L)};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String readHttpLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') {
                bos.write(b);
                if (bos.size() > maxLen) throw new IOException("HTTP line too long");
            }
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void sendSimpleError(OutputStream out, int code, String reason)
            throws IOException {
        String resp =
                "HTTP/1.1 "
                        + code
                        + " "
                        + reason
                        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    @Override
    public void close() {
        closed = true;
        for (Lease l : leases.values()) {
            l.revoke();
        }
        leases.clear();
        try {
            server.close();
        } catch (Throwable ignored) {
        }
        connectionPool.shutdownNow();
    }
}
