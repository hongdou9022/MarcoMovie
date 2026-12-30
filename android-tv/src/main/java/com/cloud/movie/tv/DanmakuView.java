package com.cloud.movie.tv;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import com.cloud.movie.tv.DanmakuData.Comment;
import com.cloud.movie.tv.DanmuProvider.BlockFilter;
import com.cloud.movie.tv.DanmuProvider.DanmuItem;
import com.cloud.movie.tv.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.tv.DanmuSegmentCache.FramePacingMonitor;
import com.cloud.movie.tv.DanmuSegmentCache.LayoutEngine;
import com.cloud.movie.tv.DanmuSegmentCache.SmoothClock;
import com.cloud.movie.tv.DanmuSegmentCache.TextWidthMeasurer;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Bounded danmu overlay supporting both legacy full-episode {@link DanmakuData} loading and
 * segmented {@link DanmuSegmentCache} playback with collision-free linear kinematics lane
 * allocation and Android TV P90 adaptive row degradation. Zero allocations on {@link #onDraw}.
 */
final class DanmakuView extends View implements AutoCloseable {
    interface Clock {
        int position();

        boolean playing();
    }

    interface Listener {
        void loaded(int count);

        void error(String message);
    }

    interface SegmentEventListener {
        void onSessionReady(boolean segmented, int knownTotalCount);

        void onWindowReady(int windowIndex, int count);

        void onError(String stage, Throwable error, String fallbackMessage);
    }

    private static final Typeface DANMAKU_TYPEFACE = Typeface.create("sans-serif", Typeface.BOLD);
    private static final float MIN_BOTTOM_SAFE_INSET_DP = 44f;

    final Clock clock;
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final ExecutorService loader = createLoaderExecutor();

    private static ExecutorService createLoaderExecutor() {
        java.util.concurrent.ThreadPoolExecutor pool =
                new java.util.concurrent.ThreadPoolExecutor(
                        1,
                        1,
                        15L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, "danmaku-loader");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    final LayoutEngine layoutEngine = new LayoutEngine();
    final FramePacingMonitor tvPacingMonitor = new FramePacingMonitor();
    final SmoothClock smoothClock = new SmoothClock();
    private final ArrayList<DanmuItem> frameItems = new ArrayList<>(128);
    private final TextWidthMeasurer widthMeasurer =
            new TextWidthMeasurer() {
                @Override
                public float measureWidth(String text) {
                    return text == null ? 0f : paint.measureText(text);
                }
            };

    List<Comment> comments = Collections.emptyList();
    List<DanmuItem> legacyItems = Collections.emptyList();
    List<DanmuItem> filteredLegacyItems = Collections.emptyList();
    private DanmuSegmentCache segmentCache;
    private volatile BlockFilter blockFilter = BlockFilter.EMPTY;

    boolean closed, enabled;
    private boolean tracedVisible;
    private long visibleMountWallMs;
    private long nextRenderTraceWallMs;
    boolean tvMode = false;
    boolean showScroll = true;
    boolean showTop = true;
    boolean showBottom = true;
    int request;
    float textSize = 20f;
    float opacity = 0.85f;
    float area = 0.50f;
    float speedMultiplier = 1.0f;
    float playSpeed = 1.0f;
    long timeOffsetMs = 0L;
    int configuredMaxRows = 14;
    TvDanmuViewport viewport;
    float subtitleBottomClearanceDp = MIN_BOTTOM_SAFE_INSET_DP;

    private long lastDrawNanos = 0L;
    private long displayCheckNanos;
    private boolean pausedFramePending;
    private final Runnable pausedFrame =
            () -> {
                pausedFramePending = false;
                if (enabled && !closed && isShown()) invalidate();
            };

    DanmakuView(Context context, Clock clock) {
        super(context);
        this.clock = clock;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        paint.setTypeface(DANMAKU_TYPEFACE);
        paint.setStyle(Paint.Style.FILL);
        strokePaint.setTypeface(DANMAKU_TYPEFACE);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(0xd8000000);
    }

    void enabled(boolean value) {
        enabled = value;
        setVisibility(value ? VISIBLE : GONE);
        // A hidden overlay may miss every paused frame, including at position zero.
        if (!value || (!showScroll && !showTop && !showBottom)) smoothClock.reset();
        if (!value) {
            cancelPausedFrame();
            lastDrawNanos = 0L;
        } else {
            invalidate();
        }
    }

    void setTvMode(boolean isTv) {
        tvMode = isTv;
        if (isTv) {
            configuredMaxRows = Math.max(1, Math.min(12, configuredMaxRows));
            tvPacingMonitor.setCeilingRows(configuredMaxRows);
        }
        layoutEngine.reset();
        invalidate();
    }

    void setPlaySpeed(float speed) {
        playSpeed = Math.max(0.5f, Math.min(2.0f, speed));
        smoothClock.setPlaySpeed(
                playSpeed, clock.position(), clock.playing(), SystemClock.elapsedRealtime());
    }

    void setTimeOffsetMs(long offsetMs) {
        timeOffsetMs = Math.max(-30000L, Math.min(30000L, offsetMs));
        if (segmentCache != null) {
            segmentCache.setTimeOffsetMs(timeOffsetMs);
            segmentCache.onPlaybackTick(clock.position(), clock.playing());
        }
        layoutEngine.reset();
        invalidate();
    }

    void setSubtitleBottomClearanceDp(float clearanceDp) {
        subtitleBottomClearanceDp = Math.max(MIN_BOTTOM_SAFE_INSET_DP, clearanceDp);
        invalidate();
    }

    private void rebuildFilteredLegacyItems() {
        filteredLegacyItems = DanmuSegmentCache.filterItems(legacyItems, blockFilter);
    }

    void setLegacyItems(List<DanmuItem> items) {
        legacyItems = items == null ? Collections.<DanmuItem>emptyList() : items;
        rebuildFilteredLegacyItems();
        layoutEngine.reset();
    }

    List<DanmuItem> getFrameItemsForTest() {
        return frameItems;
    }

    void setBlockFilter(BlockFilter filter) {
        BlockFilter next = filter == null ? BlockFilter.EMPTY : filter;
        boolean changed = !blockFilter.sameRules(next);
        blockFilter = next;
        if (segmentCache != null) {
            segmentCache.setBlockFilter(blockFilter);
        }
        if (changed) {
            rebuildFilteredLegacyItems();
            layoutEngine.onBlockFilterChanged(blockFilter);
        }
        invalidate();
    }

    void applyConfig(DanmuSettingsPanel.DanmuConfig config) {
        if (config == null) return;
        boolean wasHidden = !showScroll && !showTop && !showBottom;
        boolean offsetChanged = timeOffsetMs != config.timeOffsetMs;
        tvMode = config.tvProfile;
        opacity = config.opacity;
        area = config.displayArea;
        textSize = config.fontSizeSp;
        speedMultiplier = config.speedMultiplier;
        timeOffsetMs = config.timeOffsetMs;
        showScroll = config.showScroll;
        showTop = config.showTop;
        showBottom = config.showBottom;
        configuredMaxRows = config.maxRows;
        if (tvMode) {
            tvPacingMonitor.setCeilingRows(configuredMaxRows);
        }
        BlockFilter nextFilter = config.createBlockFilter();
        boolean filterChanged = !blockFilter.sameRules(nextFilter);
        blockFilter = nextFilter;
        if (segmentCache != null) {
            segmentCache.setDisplayTypes(showScroll, showTop, showBottom);
            segmentCache.setTimeOffsetMs(timeOffsetMs);
            segmentCache.setCommentLifetimeMs(
                    LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier));
            segmentCache.setBlockFilter(blockFilter);
            if ((offsetChanged || wasHidden)
                    && config.enabled
                    && TvDanmuPlayback.hasVisibleType(config)) {
                segmentCache.onPlaybackTick(clock.position(), clock.playing());
            }
        }
        if (filterChanged) {
            rebuildFilteredLegacyItems();
        }
        if (offsetChanged || !TvDanmuPlayback.hasVisibleType(config)) {
            layoutEngine.reset();
        } else if (filterChanged) {
            layoutEngine.onBlockFilterChanged(blockFilter);
        }
        enabled(config.enabled);
    }

    void attachSegmentCache(DanmuSegmentCache cache) {
        attachSegmentCache(cache, null);
    }

    void attachSegmentCache(
            final DanmuSegmentCache cache, final SegmentEventListener hostListener) {
        request++; // A late direct download must not detach this new segmented source.
        if (segmentCache != null && segmentCache != cache) {
            segmentCache.setListener(null);
        }
        segmentCache = cache;
        tracedVisible = false;
        visibleMountWallMs = SystemClock.elapsedRealtime();
        nextRenderTraceWallMs = 0L;
        comments = Collections.emptyList();
        legacyItems = Collections.emptyList();
        filteredLegacyItems = Collections.emptyList();
        frameItems.clear();
        layoutEngine.reset();
        if (cache != null) {
            cache.setDisplayTypes(showScroll, showTop, showBottom);
            cache.setTimeOffsetMs(timeOffsetMs);
            cache.setCommentLifetimeMs(
                    LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier));
            cache.setBlockFilter(blockFilter);
            cache.setListener(
                    new DanmuSegmentCache.Listener() {
                        @Override
                        public void onWindowReady(int windowIndex, int count) {
                            if (closed || segmentCache != cache) return;
                            TvDanmuPlayback.trace(
                                    "phase=window window=" + windowIndex + " count=" + count);
                            postInvalidate();
                            if (hostListener != null) {
                                hostListener.onWindowReady(windowIndex, count);
                            }
                        }

                        @Override
                        public void onSessionReady(boolean segmented) {
                            if (closed || segmentCache != cache) return;
                            postInvalidate();
                            if (hostListener != null) {
                                hostListener.onSessionReady(
                                        segmented, cache.getKnownTotalCommentCount());
                            }
                        }

                        @Override
                        public void onError(String message) {
                            if (closed || segmentCache != cache) return;
                            Throwable err = cache.getLastError();
                            DanmuProvider.FailureInfo fi = DanmuProvider.FailureInfo.classify(err);
                            String stage =
                                    cache.getCurrentSession() == null
                                            ? "open_session"
                                            : "fetch_window";
                            AppLog.w(
                                    "DanmakuView",
                                    DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                            stage, fi.httpStatus, "seg", 0),
                                    null);
                            if (hostListener != null) {
                                hostListener.onError(stage, err, message);
                            }
                        }
                    });
            invalidate();
        }
    }

    void onSegmentSourceChanged() {
        frameItems.clear();
        layoutEngine.reset();
        invalidate();
    }

    void detachSegmentCache() {
        if (segmentCache != null) {
            segmentCache.setListener(null);
            segmentCache = null;
        }
        layoutEngine.reset();
    }

    /** Immediately invalidates in-flight loads and wipes all displayed danmu text. */
    void clearAll() {
        cancelPausedFrame();
        smoothClock.reset();
        tracedVisible = false;
        request++;
        detachSegmentCache();
        comments = Collections.emptyList();
        legacyItems = Collections.emptyList();
        filteredLegacyItems = Collections.emptyList();
        frameItems.clear();
        layoutEngine.reset();
        postInvalidate();
    }

    List<String> snapshotActiveTexts() {
        List<String> out = new ArrayList<>();
        ActiveSlot[] slots = layoutEngine.getSlots();
        for (int i = 0; i < slots.length; i++) {
            ActiveSlot s = slots[i];
            if (s != null && s.active && s.text != null && !s.text.isEmpty()) {
                out.add(s.text);
            }
        }
        return out;
    }

    List<String> snapshotLoadedTexts(int max) {
        List<String> out = new ArrayList<>();
        int cap = Math.max(1, max);
        DanmuSegmentCache cache = segmentCache;
        if (cache != null) {
            DanmuProvider.EpisodeSession sess = cache.getCurrentSession();
            if (sess != null && !sess.preloadComments.isEmpty()) {
                for (int i = 0; i < sess.preloadComments.size() && out.size() < cap; i++) {
                    out.add(sess.preloadComments.get(i).text);
                }
                return out;
            }
            for (int i = 0; i < frameItems.size() && out.size() < cap; i++) {
                out.add(frameItems.get(i).text);
            }
            return out;
        }
        for (int i = 0; i < legacyItems.size() && out.size() < cap; i++) {
            out.add(legacyItems.get(i).text);
        }
        return out;
    }

    void onSeekInitiated() {
        smoothClock.reset();
        layoutEngine.reset();
        if (segmentCache != null) {
            segmentCache.onSeekInitiated();
        }
    }

    void onSeekSettled(long targetRawPositionMs) {
        smoothClock.reset();
        layoutEngine.reset();
        tracedVisible = false;
        visibleMountWallMs = SystemClock.elapsedRealtime();
        nextRenderTraceWallMs = 0L;
        TvDanmuPlayback.trace("phase=seek ms=" + targetRawPositionMs);
        if (segmentCache != null) {
            segmentCache.onSeekSettled(targetRawPositionMs);
        }
        invalidate();
    }

    boolean hasSegmentCache() {
        return segmentCache != null;
    }

    int getEffectiveMaxRows() {
        return tvMode ? tvPacingMonitor.getEffectiveMaxRows() : configuredMaxRows;
    }

    static String decodeResponseStream(InputStream rawStream, String encoding) throws IOException {
        return LocalProxy.decodeDanmakuResponseStream(rawStream, encoding);
    }

    static Map<String, String> sanitizeDanmakuHeaders(
            String danmakuUrl, String videoUrl, Map<String, String> videoHeaders) {
        if (videoHeaders == null || videoHeaders.isEmpty()) return Collections.emptyMap();
        boolean sameOrigin = sameHttpOrigin(danmakuUrl, videoUrl);
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : videoHeaders.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if (k == null || v == null || v.isEmpty()) continue;
            String lower = k.toLowerCase(Locale.ROOT);
            if (lower.equals("range")
                    || lower.equals("if-range")
                    || lower.equals("host")
                    || lower.equals("origin")
                    || lower.equals("content-length")
                    || lower.equals("accept-encoding")) {
                continue;
            }
            // Never leak netdisk / video-CDN Cookie, Referer, Authorization, or client UA
            // to a different danmaku server or loopback proxy route.
            if (!sameOrigin
                    && (lower.equals("cookie")
                            || lower.equals("authorization")
                            || lower.equals("referer")
                            || lower.equals("user-agent"))) {
                continue;
            }
            clean.put(k, v);
        }
        return clean;
    }

    private static boolean sameHttpOrigin(String aUrl, String bUrl) {
        if (aUrl == null || bUrl == null || aUrl.isEmpty() || bUrl.isEmpty()) return false;
        try {
            URL u1 = new URL(aUrl);
            URL u2 = new URL(bUrl);
            if (!u1.getProtocol().equalsIgnoreCase(u2.getProtocol())) return false;
            if (!u1.getHost().equalsIgnoreCase(u2.getHost())) return false;
            int p1 = u1.getPort() > 0 ? u1.getPort() : u1.getDefaultPort();
            int p2 = u2.getPort() > 0 ? u2.getPort() : u2.getDefaultPort();
            return p1 == p2;
        } catch (Exception ignored) {
            return false;
        }
    }

    static String encodeDanmakuUrl(String raw) {
        return LocalProxy.encodeDanmakuUrl(raw);
    }

    private static String describeUrlForLog(String url) {
        if (url == null || url.isEmpty()) return "<empty>";
        try {
            URL u = new URL(url);
            String query = u.getQuery();
            String qHint = "";
            if (query != null && !query.isEmpty()) {
                int amp = query.indexOf('&');
                qHint = "?" + (amp > 0 ? query.substring(0, amp) : query);
                if (qHint.length() > 48) qHint = qHint.substring(0, 48);
            }
            return u.getProtocol()
                    + "://"
                    + u.getHost()
                    + (u.getPort() > 0 ? ":" + u.getPort() : "")
                    + u.getPath()
                    + qHint;
        } catch (Exception ignored) {
            return url.length() > 48 ? url.substring(0, 48) : url;
        }
    }

    static String fetchDanmaku(String candidate, Map<String, String> headers) throws Exception {
        String input = candidate == null ? "" : candidate.trim();
        if (input.startsWith("[") || input.startsWith("{")) {
            try {
                org.json.JSONObject wrapper = new org.json.JSONObject().put("danmaku", input);
                input = MediaOptions.extractDanmakuUrl(wrapper);
            } catch (Exception ignored) {
            }
        }
        // Support local XML/JSON danmaku files pushed by CSP plugins (file:// or absolute path).
        if (input.startsWith("file://") || input.startsWith("/")) {
            String filePath =
                    input.startsWith("file://")
                            ? java.net.URLDecoder.decode(input.substring(7), "UTF-8")
                            : input;
            java.io.File file = new java.io.File(filePath);
            if (!file.isFile() || !file.canRead()) {
                throw new IOException("本地弹幕文件不可读: " + file.getName());
            }
            try (InputStream fis = new java.io.FileInputStream(file)) {
                return decodeResponseStream(fis, "");
            }
        }
        String address = LocalProxy.rewrite(input);
        if (!Cms.isHttp(address)) {
            throw new IOException("来源没有提供有效弹幕地址");
        }
        String encodedAddress = encodeDanmakuUrl(address);
        String body = fetchDanmakuOnce(encodedAddress, headers, true);
        if (body == null || body.trim().isEmpty()) {
            // Retry once cleanly with identity encoding and empty headers after brief wait
            // (handles async plugin cache warm-up and servers sensitive to gzip/extra headers).
            try {
                Thread.sleep(650);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            body = fetchDanmakuOnce(encodedAddress, Collections.emptyMap(), false);
        }
        return body == null ? "" : body;
    }

    private static String fetchDanmakuOnce(
            String address, Map<String, String> headers, boolean allowCompressed) throws Exception {
        Map<String, String> reqHeaders =
                ProxyAddress.requestHeaders(
                        address,
                        headers != null ? headers : Collections.<String, String>emptyMap());
        URL currentUrl = new URL(Cms.normalizeHttp(address));
        HttpURLConnection connection = null;
        Map<String, Cms.RedirectCookie> redirectCookies = new LinkedHashMap<>();

        try {
            for (int redirect = 0; redirect < 5; redirect++) {
                if (connection != null) {
                    connection.disconnect();
                }
                boolean isLoopback = LocalProxy.loopbackHost(currentUrl.getHost());
                connection = ProxyAddress.openHttpConnection(currentUrl);
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(25000);
                connection.setRequestProperty("User-Agent", Cms.USER_AGENT);
                connection.setRequestProperty("Accept", "*/*");
                connection.setRequestProperty(
                        "Accept-Encoding", allowCompressed ? "gzip, deflate" : "identity");
                for (Map.Entry<String, String> h : reqHeaders.entrySet()) {
                    String k = h.getKey();
                    if (k == null) continue;
                    if (isLoopback
                            && ("Origin".equalsIgnoreCase(k) || "Host".equalsIgnoreCase(k))) {
                        continue;
                    }
                    connection.setRequestProperty(k, h.getValue());
                }
                TvDanmuPlayback.trace("phase=direct-request redirect=" + redirect);
                int status = connection.getResponseCode();

                // Track Set-Cookie headers
                List<String> setCookies = connection.getHeaderFields().get("Set-Cookie");
                if (setCookies == null) {
                    for (Map.Entry<String, List<String>> entry :
                            connection.getHeaderFields().entrySet()) {
                        if ("set-cookie".equalsIgnoreCase(entry.getKey())) {
                            setCookies = entry.getValue();
                            break;
                        }
                    }
                }
                List<Cms.RedirectCookie> newCookies = Cms.parseSetCookies(setCookies, currentUrl);
                for (Cms.RedirectCookie cookie : newCookies) {
                    redirectCookies.put(
                            cookie.domain
                                    + "|"
                                    + cookie.hostOnly
                                    + "|"
                                    + cookie.path
                                    + "|"
                                    + cookie.name,
                            cookie);
                }

                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = connection.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        throw new IOException("弹幕重定向缺少地址");
                    }
                    URL targetUrl = new URL(currentUrl, encodeDanmakuUrl(loc.trim()));
                    if (!Cms.isHttp(targetUrl.toString())) {
                        throw new IOException("不支持此弹幕重定向协议: " + targetUrl.getProtocol());
                    }
                    if (targetUrl.getUserInfo() != null) {
                        throw new IOException("弹幕重定向不能注入登录凭据");
                    }
                    reqHeaders =
                            Cms.inheritedHeaders(
                                    currentUrl.toString(), targetUrl.toString(), reqHeaders);
                    Cms.mergeRedirectCookies(reqHeaders, redirectCookies.values(), targetUrl);
                    currentUrl = targetUrl;
                    continue;
                }

                if (status == 429) {
                    long retryAfterMs =
                            DandanplayProvider.parseRetryAfterMs(
                                    connection.getHeaderField("Retry-After"));
                    throw new DanmuProvider.HttpStatusException(
                            429, "弹幕请求被限流 (HTTP 429)", retryAfterMs);
                }
                if (status < 200 || status >= 300) {
                    throw new DanmuProvider.HttpStatusException(status, "弹幕服务器返回 HTTP " + status);
                }

                String encoding = connection.getContentEncoding();
                String contentType = connection.getContentType();
                try (InputStream in = connection.getInputStream()) {
                    String text = decodeResponseStream(in, encoding);
                    if (text == null || text.trim().isEmpty()) {
                        AppLog.w(
                                "DanmakuView",
                                "Empty danmaku body from "
                                        + describeUrlForLog(currentUrl.toString())
                                        + " status="
                                        + status
                                        + " ct="
                                        + contentType
                                        + " enc="
                                        + encoding,
                                null);
                    }
                    return text;
                }
            }
            throw new IOException("弹幕重定向次数过多");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static List<DanmuItem> convertLegacyComments(List<Comment> values) {
        if (values == null || values.isEmpty()) return Collections.emptyList();
        List<DanmuItem> items = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Comment c = values.get(i);
            items.add(
                    new DanmuItem(
                            "legacy_" + i + "_" + c.time,
                            c.time,
                            DandanplayProvider.normalizeMode(c.mode),
                            c.color & 0xFFFFFF,
                            c.text));
        }
        return items;
    }

    private void resetDirectTrace() {
        tracedVisible = false;
        visibleMountWallMs = SystemClock.elapsedRealtime();
        nextRenderTraceWallMs = 0L;
    }

    void load(String url, Map<String, String> headers, Listener listener) {
        final int ticket = ++request;
        loader.execute(
                () -> {
                    try {
                        long loading = System.nanoTime();
                        String body = fetchDanmaku(url, headers);
                        long parsing = System.nanoTime();
                        List<Comment> values = DanmakuData.parse(body);
                        BlockFilter filterSnap = blockFilter;
                        List<DanmuItem> converted = convertLegacyComments(values);
                        long parsed = System.nanoTime();
                        TvDanmuPlayback.trace(
                                "phase=direct-load fetchNs="
                                        + (parsing - loading)
                                        + " parseNs="
                                        + (parsed - parsing)
                                        + " parsedRows="
                                        + converted.size()
                                        + " firstWindowRows="
                                        + firstAtOrAfter(converted, 30000L));
                        List<DanmuItem> prefiltered =
                                DanmuSegmentCache.filterItems(converted, filterSnap);
                        post(
                                () -> {
                                    if (!closed && ticket == request) {
                                        detachSegmentCache();
                                        comments = values;
                                        legacyItems = converted;
                                        filteredLegacyItems =
                                                blockFilter.sameRules(filterSnap)
                                                        ? prefiltered
                                                        : DanmuSegmentCache.filterItems(
                                                                converted, blockFilter);
                                        layoutEngine.reset();
                                        resetDirectTrace();
                                        listener.loaded(values.size());
                                        invalidate();
                                    }
                                });
                    } catch (Exception error) {
                        DanmuProvider.FailureInfo fi = DanmuProvider.FailureInfo.classify(error);
                        AppLog.w(
                                "DanmakuView",
                                DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                        "direct_load", fi.httpStatus, "t" + ticket, 0),
                                null);
                        final String errMsg =
                                fi.httpStatus > 0 ? fi.shortReason : "弹幕暂时不可用，可导入本地 XML / JSON 文件。";
                        post(
                                () -> {
                                    if (!closed && ticket == request) {
                                        listener.error(errMsg);
                                    }
                                });
                    }
                });
    }

    void loadText(String text, Listener listener) {
        final int ticket = ++request;
        loader.execute(
                () -> {
                    try {
                        List<Comment> values = DanmakuData.parse(text);
                        BlockFilter filterSnap = blockFilter;
                        List<DanmuItem> converted = convertLegacyComments(values);
                        List<DanmuItem> prefiltered =
                                DanmuSegmentCache.filterItems(converted, filterSnap);
                        post(
                                () -> {
                                    if (!closed && ticket == request) {
                                        detachSegmentCache();
                                        comments = values;
                                        legacyItems = converted;
                                        filteredLegacyItems =
                                                blockFilter.sameRules(filterSnap)
                                                        ? prefiltered
                                                        : DanmuSegmentCache.filterItems(
                                                                converted, blockFilter);
                                        layoutEngine.reset();
                                        resetDirectTrace();
                                        listener.loaded(values.size());
                                        invalidate();
                                    }
                                });
                    } catch (Exception error) {
                        post(
                                () -> {
                                    if (!closed && ticket == request) listener.error("无法识别弹幕文件。");
                                });
                    }
                });
    }

    // The loader already applied block rules. Only count enabled modes here, just
    // as the worker does when it evaluates a built-in source for this interval.
    int directWindowCount(int window) {
        long start = (long) window * DanmuSegmentCache.WINDOW_DURATION_MS;
        int from = firstAtOrAfter(filteredLegacyItems, start);
        int to = firstAtOrAfter(filteredLegacyItems, start + DanmuSegmentCache.WINDOW_DURATION_MS);
        return DanmuSegmentCache.enabledCount(
                filteredLegacyItems, from, to, BlockFilter.EMPTY, showScroll, showTop, showBottom);
    }

    private static int firstAtOrAfter(List<DanmuItem> items, long time) {
        int lo = 0, hi = items.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (items.get(mid).timeMs < time) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    void populateLegacyFrameItems(long effectiveMs) {
        frameItems.clear();
        if (effectiveMs < 0L || filteredLegacyItems.isEmpty()) return;
        long minTimeMs =
                effectiveMs
                        - Math.max(
                                LayoutEngine.PINNED_DURATION_MS,
                                LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier));
        int lo = 0;
        int hi = filteredLegacyItems.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (filteredLegacyItems.get(mid).timeMs < minTimeMs) lo = mid + 1;
            else hi = mid;
        }
        for (int i = lo; i < filteredLegacyItems.size(); i++) {
            DanmuItem item = filteredLegacyItems.get(i);
            if (item.timeMs > effectiveMs) break;
            if (item.timeMs < minTimeMs) continue;
            frameItems.add(item);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!enabled || closed) return;
        if (!showScroll && !showTop && !showBottom) {
            layoutEngine.reset();
            return;
        }

        boolean playing = clock.playing();
        if (playing) cancelPausedFrame();
        if (tvMode && playing) {
            long nowNanos = SystemClock.elapsedRealtimeNanos();
            if (nowNanos >= displayCheckNanos) {
                displayCheckNanos = nowNanos + 3_000_000_000L;
                android.view.Display display = getDisplay();
                if (display != null)
                    tvPacingMonitor.setDisplayRefreshRate(display.getRefreshRate());
            }
            if (lastDrawNanos > 0L) {
                double dtMs = (nowNanos - lastDrawNanos) / 1_000_000.0;
                tvPacingMonitor.recordFrameIntervalMs(dtMs);
            }
            lastDrawNanos = nowNanos;
        } else {
            lastDrawNanos = 0L;
        }

        int position = clock.position();
        long rawNow = smoothClock.sample(position, playing, SystemClock.elapsedRealtime());
        DanmuSegmentCache cache = segmentCache;
        if (cache != null) {
            // Interpolate drawing only. A lookahead frame cannot make a later window current.
            cache.onPlaybackTick(position, playing);
            cache.fillVisibleWindowSnapshot(rawNow, frameItems);
        } else {
            if (legacyItems.isEmpty()) return;
            populateLegacyFrameItems(DanmuSegmentCache.computeEffectiveMs(rawNow, timeOffsetMs));
        }

        long effectiveMs =
                cache != null
                        ? DanmuSegmentCache.computeEffectiveMs(rawNow, cache.getTimeOffsetMs())
                        : DanmuSegmentCache.computeEffectiveMs(rawNow, timeOffsetMs);
        if (effectiveMs < 0L) {
            scheduleFrame(playing);
            return;
        }

        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        float pxSize = textSize * (scaledDensity > 0f ? scaledDensity : density);
        paint.setTextSize(pxSize);
        strokePaint.setTextSize(pxSize);
        strokePaint.setStrokeWidth(LayoutEngine.computeStrokeWidthPx(pxSize, density));

        int alpha = Math.max(0, Math.min(255, Math.round(opacity * 255f)));
        if (alpha == 0 || !isShown()) {
            scheduleFrame(playing);
            return;
        }
        int outlineAlpha = Math.round(alpha * 0.90f) << 24;

        int rowCap = getEffectiveMaxRows();
        int itemCap = tvMode ? tvPacingMonitor.getEffectiveMaxItems() : 120;
        long scrollDurationMs = LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier);
        float bottomSafeInsetPx =
                Math.max(MIN_BOTTOM_SAFE_INSET_DP, subtitleBottomClearanceDp) * density;
        float safeTop = getPaddingTop();
        if (viewport != null) {
            viewport.update(this, bottomSafeInsetPx, density);
            safeTop = viewport.top;
            bottomSafeInsetPx = viewport.bottom;
        }

        layoutEngine.step(
                effectiveMs,
                frameItems,
                viewW,
                viewH,
                pxSize,
                safeTop,
                bottomSafeInsetPx,
                area,
                rowCap,
                itemCap,
                scrollDurationMs,
                showScroll,
                showTop,
                showBottom,
                widthMeasurer);

        ActiveSlot[] slots = layoutEngine.getSlots();
        for (int i = 0; i < slots.length; i++) {
            ActiveSlot slot = slots[i];
            if (!slot.active || slot.text == null) continue;
            strokePaint.setColor(outlineAlpha | LayoutEngine.outlineRgb(slot.rgbColor));
            canvas.drawText(slot.text, slot.x, slot.y, strokePaint);
            paint.setColor(0xff000000 | (slot.rgbColor & 0xffffff));
            paint.setAlpha(alpha);
            canvas.drawText(slot.text, slot.x, slot.y, paint);
            if (!tracedVisible
                    && slot.x < getWidth()
                    && slot.x + slot.widthPx > 0
                    && slot.y > 0
                    && slot.y < getHeight()
                    && alpha > 0) {
                tracedVisible = true;
                TvDanmuPlayback.trace(
                        "phase=visible ms="
                                + effectiveMs
                                + " mountWaitMs="
                                + Math.max(0, SystemClock.elapsedRealtime() - visibleMountWallMs)
                                + " mode="
                                + (cache == null ? "direct" : "segment"));
            }
        }

        if (android.util.Log.isLoggable("CloudTvDanmu", android.util.Log.DEBUG)) {
            long wallMs = SystemClock.elapsedRealtime();
            if (wallMs >= nextRenderTraceWallMs) {
                nextRenderTraceWallMs = wallMs + 5000L;
                TvDanmuPlayback.trace(
                        "phase=render ms="
                                + effectiveMs
                                + " visibleAdmissions="
                                + layoutEngine.getVisibleAdmissions());
            }
        }

        scheduleFrame(playing);
    }

    // An initial buffering draw or a paused seek may be the only invalidation from the host.
    private void scheduleFrame(boolean playing) {
        if (!isShown() || closed || !enabled) return;
        if (playing) {
            postInvalidateOnAnimation();
        } else if (!pausedFramePending) {
            // Extra invalidations (seek, window ready, settings) share the existing deadline.
            pausedFramePending = postDelayed(pausedFrame, 250L);
        }
    }

    private void cancelPausedFrame() {
        if (!pausedFramePending) return;
        removeCallbacks(pausedFrame);
        pausedFramePending = false;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPausedFrame();
        lastDrawNanos = 0L;
        smoothClock.reset();
        super.onDetachedFromWindow();
    }

    @Override
    public void close() {
        closed = true;
        cancelPausedFrame();
        request++;
        lastDrawNanos = 0L;
        smoothClock.reset();
        detachSegmentCache();
        loader.shutdownNow();
        comments = Collections.emptyList();
        legacyItems = Collections.emptyList();
        filteredLegacyItems = Collections.emptyList();
        frameItems.clear();
        layoutEngine.reset();
    }
}
