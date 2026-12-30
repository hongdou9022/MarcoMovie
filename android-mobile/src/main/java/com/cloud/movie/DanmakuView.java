package com.cloud.movie;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import com.cloud.movie.DanmakuData.Comment;
import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuSegmentCache.ActiveSlot;
import com.cloud.movie.DanmuSegmentCache.FramePacingMonitor;
import com.cloud.movie.DanmuSegmentCache.LayoutEngine;
import com.cloud.movie.DanmuSegmentCache.SmoothClock;
import com.cloud.movie.DanmuSegmentCache.TextWidthMeasurer;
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
class DanmakuView extends View implements AutoCloseable {
    interface Clock {
        int position();

        boolean playing();
    }

    interface Listener {
        void loaded(int count);

        void error(String message);
    }

    private static final Typeface DANMAKU_TYPEFACE = Typeface.create("sans-serif", Typeface.BOLD);
    private static final float MIN_BOTTOM_SAFE_INSET_DP = 44f;

    static String resolveFontFamilyName(int fontStyle, int fontWeight) {
        int s = DanmuSettingsPanel.clampFontStyle(fontStyle);
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        switch (s) {
            case DanmuSettingsPanel.FONT_STYLE_SERIF:
                return "serif";
            case DanmuSettingsPanel.FONT_STYLE_CONDENSED:
                return "sans-serif-condensed";
            case DanmuSettingsPanel.FONT_STYLE_MONO:
                return "monospace";
            case DanmuSettingsPanel.FONT_STYLE_ITALIC:
            case DanmuSettingsPanel.FONT_STYLE_SANS:
            default:
                if (w <= 20) return "sans-serif-light";
                if (w >= 85) return "sans-serif-black";
                if (w >= 46 && w <= 64) return "sans-serif-medium";
                return "sans-serif";
        }
    }

    static int resolveTypefaceStyle(int fontStyle, int fontWeight) {
        int s = DanmuSettingsPanel.clampFontStyle(fontStyle);
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        boolean italic = s == DanmuSettingsPanel.FONT_STYLE_ITALIC;
        boolean bold = w >= 65;
        if (bold && italic) return Typeface.BOLD_ITALIC;
        if (bold) return Typeface.BOLD;
        if (italic) return Typeface.ITALIC;
        return Typeface.NORMAL;
    }

    static float resolveTextSkewX(int fontStyle) {
        return DanmuSettingsPanel.clampFontStyle(fontStyle) == DanmuSettingsPanel.FONT_STYLE_ITALIC
                ? -0.22f
                : 0f;
    }

    static float resolveTextScaleX(int fontStyle) {
        return DanmuSettingsPanel.clampFontStyle(fontStyle)
                        == DanmuSettingsPanel.FONT_STYLE_CONDENSED
                ? 0.86f
                : 1.0f;
    }

    static int resolveCssFontWeight(int fontWeight) {
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        return Math.max(100, Math.min(900, 300 + Math.round(w * 6f)));
    }

    static boolean shouldUseFakeBold(int fontWeight) {
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        return w >= 85;
    }

    static float resolveStrokeWidthDp(int fontWeight) {
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        return Math.round((1.0f + (w / 100f) * 1.25f) * 100f) / 100f;
    }

    static Typeface resolveTypeface(int fontStyle, int fontWeight) {
        int s = DanmuSettingsPanel.clampFontStyle(fontStyle);
        int w = DanmuSettingsPanel.clampFontWeight(fontWeight);
        try {
            // Keep base typeface upright for FONT_STYLE_ITALIC and rely on
            // Paint.setTextSkewX(-0.22f)
            // so both CJK and Latin tilt uniformly without double-skewing Latin glyphs.
            int baseStyle = w >= 65 ? Typeface.BOLD : Typeface.NORMAL;
            Typeface base = Typeface.create(resolveFontFamilyName(s, w), baseStyle);
            if (base == null) base = DANMAKU_TYPEFACE;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                try {
                    java.lang.reflect.Method createWeighted =
                            Typeface.class.getMethod(
                                    "create", Typeface.class, int.class, boolean.class);
                    Object weighted =
                            createWeighted.invoke(null, base, resolveCssFontWeight(w), false);
                    if (weighted instanceof Typeface) {
                        return (Typeface) weighted;
                    }
                } catch (Throwable ignored) {
                }
            }
            return base;
        } catch (Throwable ignored) {
            return DANMAKU_TYPEFACE;
        }
    }

    static void applyTypographyToPaint(
            Paint target, Typeface tf, int fontStyle, int fontWeight, boolean isStroke) {
        if (target == null) return;
        target.setTypeface(tf != null ? tf : resolveTypeface(fontStyle, fontWeight));
        boolean fakeBold = !isStroke && shouldUseFakeBold(fontWeight);
        float skewX = resolveTextSkewX(fontStyle);
        float scaleX = resolveTextScaleX(fontStyle);
        try {
            target.setFakeBoldText(fakeBold);
        } catch (Throwable ignored) {
        }
        try {
            target.setTextSkewX(skewX);
        } catch (Throwable ignored) {
        }
        try {
            target.setTextScaleX(scaleX);
        } catch (Throwable ignored) {
        }
    }

    /** Sample again while paused or buffering so playback can resume the animation loop. */
    static final long PAUSED_REDRAW_DELAY_MS = 250L;

    final Clock clock;
    private final DanmuInk ink = new DanmuInk(LayoutEngine.MAX_ACTIVE_SLOTS);
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final ExecutorService loader = Executors.newSingleThreadExecutor();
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
    private long nextLayoutTraceMs;
    private long visibleAdmissions;
    private long visibleTraceStartMs;
    boolean tvMode = false;
    boolean showScroll = true;
    boolean showTop = true;
    boolean showBottom = true;
    int request;
    private DanmuProvider.CancellationToken legacyRequest;

    private void cancelLegacyLoad() {
        request++;
        if (legacyRequest != null) legacyRequest.cancel();
        legacyRequest = null;
    }

    float textSize = DanmuSettingsPanel.DEFAULT_MOBILE_FONT_SIZE;
    float opacity = 0.85f;
    float area = DanmuSettingsPanel.DEFAULT_MOBILE_DISPLAY_AREA;
    float speedMultiplier = DanmuSettingsPanel.DEFAULT_MOBILE_SPEED;
    float playSpeed = 1.0f;
    long timeOffsetMs = 0L;
    int configuredMaxRows = 14;
    int fontStyle = DanmuSettingsPanel.FONT_STYLE_SANS;
    int fontWeight = DanmuSettingsPanel.DEFAULT_FONT_WEIGHT;
    DanmuViewport viewport;
    float subtitleBottomClearanceDp;
    private boolean pipMode = false;

    private long lastDrawNanos = 0L;

    /**
     * Pure-JVM adaptive font scale for Picture-in-Picture windows: returns {@code 1.0f} outside
     * PiP, and proportionally shrinks danmaku text, outline stroke, and safe insets inside compact
     * floating PiP windows so comments remain crisp without crowding the mini video.
     */
    static float computePipFontScale(
            boolean inPip, int viewWidthPx, int viewHeightPx, float density) {
        if (!inPip) return 1.0f;
        float d = density > 0f ? density : 1f;
        if (viewWidthPx <= 0 || viewHeightPx <= 0) return 0.52f;
        float minSideDp = Math.min(viewWidthPx, viewHeightPx) / d;
        float ratio = minSideDp / 290f;
        return Math.max(0.44f, Math.min(0.68f, ratio));
    }

    void setPipMode(boolean inPip) {
        if (this.pipMode == inPip) return;
        this.pipMode = inPip;
        layoutEngine.reset();
        invalidate();
    }

    void setMobileStyle(float areaRatio, int opacityPct, int speedPreset) {
        this.area = Math.max(0.15f, Math.min(1.0f, areaRatio));
        this.opacity = Math.max(0.0f, Math.min(1.0f, opacityPct / 100f));
        this.speedMultiplier = speedPreset == 0 ? 0.78f : (speedPreset == 2 ? 1.32f : 1.0f);
        invalidate();
    }

    DanmakuView(Context context, Clock clock) {
        super(context);
        this.clock = clock;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        paint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(0xd8000000);
        applyTypography();
    }

    private void applyTypography() {
        Typeface tf = resolveTypeface(fontStyle, fontWeight);
        applyTypographyToPaint(paint, tf, fontStyle, fontWeight, false);
        applyTypographyToPaint(strokePaint, tf, fontStyle, fontWeight, true);
    }

    void enabled(boolean value) {
        enabled = value;
        setVisibility(value ? VISIBLE : GONE);
        if (!value) {
            cancelLegacyLoad();
            lastDrawNanos = 0L;
        } else {
            invalidate();
        }
    }

    void setTvMode(boolean isTv) {
        tvMode = isTv;
        if (isTv) {
            configuredMaxRows = Math.max(2, Math.min(8, configuredMaxRows));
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

    static float bottomInsetPx(int viewHeight, float densityScale, float subtitleDp) {
        // Inline video can be just 200dp high. Leave room for burned-in captions
        // without reserving a full-size subtitle overlay that is not mounted.
        float fallback = Math.min(MIN_BOTTOM_SAFE_INSET_DP * densityScale, viewHeight * 0.14f);
        return Math.max(fallback, subtitleDp * densityScale);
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
        resetVisibleTrace();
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

    void applyStyleOnly(DanmuSettingsPanel.DanmuConfig config) {
        if (config == null) return;
        boolean offsetChanged = timeOffsetMs != config.timeOffsetMs;
        boolean typesChanged =
                showScroll != config.showScroll
                        || showTop != config.showTop
                        || showBottom != config.showBottom;
        boolean typographyChanged =
                fontStyle != config.fontStyle
                        || fontWeight != config.fontWeight
                        || Math.abs(textSize - config.fontSizeSp) > 0.01f;
        tvMode = config.tvProfile;
        ink.configure(config.colors);
        opacity = config.opacity;
        area = config.displayArea;
        textSize = config.fontSizeSp;
        fontStyle = config.fontStyle;
        fontWeight = config.fontWeight;
        speedMultiplier = config.speedMultiplier;
        timeOffsetMs = config.timeOffsetMs;
        showScroll = config.showScroll;
        showTop = config.showTop;
        showBottom = config.showBottom;
        if (!showScroll && !showTop && !showBottom) {
            smoothClock.reset();
            if (legacyRequest != null) cancelLegacyLoad();
        }
        configuredMaxRows = config.maxRows;
        applyTypography();
        if (tvMode) {
            tvPacingMonitor.setCeilingRows(configuredMaxRows);
        }
        BlockFilter nextFilter = config.createBlockFilter();
        boolean filterChanged = !blockFilter.sameRules(nextFilter);
        blockFilter = nextFilter;
        if (segmentCache != null) {
            segmentCache.setVisibleTypes(showScroll, showTop, showBottom);
            segmentCache.setTimeOffsetMs(timeOffsetMs);
            segmentCache.setCommentLifetimeMs(
                    LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier));
            segmentCache.setBlockFilter(blockFilter);
            if (config.enabled && (offsetChanged || typesChanged || filterChanged)) {
                segmentCache.onPlaybackTick(clock.position(), clock.playing());
            }
        }
        if (filterChanged) {
            rebuildFilteredLegacyItems();
        }
        if (offsetChanged || typographyChanged || typesChanged) {
            layoutEngine.reset();
        } else if (filterChanged) {
            layoutEngine.onBlockFilterChanged(blockFilter);
        }
        invalidate();
    }

    void applyConfig(DanmuSettingsPanel.DanmuConfig config) {
        if (config == null) return;
        applyStyleOnly(config);
        enabled(config.enabled);
    }

    void attachSegmentCache(DanmuSegmentCache cache) {
        attachSegmentCache(cache, null);
    }

    void attachSegmentCache(DanmuSegmentCache cache, Runnable firstFailure) {
        if (cache != null) cancelLegacyLoad();
        resetVisibleTrace();
        if (segmentCache != null && segmentCache != cache) {
            segmentCache.setListener(null);
        }
        segmentCache = cache;
        layoutEngine.reset();
        if (cache != null) {
            cache.setVisibleTypes(showScroll, showTop, showBottom);
            cache.setTimeOffsetMs(timeOffsetMs);
            cache.setCommentLifetimeMs(
                    LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier));
            cache.setBlockFilter(blockFilter);
            cache.setListener(
                    new DanmuSegmentCache.Listener() {
                        private final java.util.concurrent.atomic.AtomicBoolean pending =
                                new java.util.concurrent.atomic.AtomicBoolean(firstFailure != null);

                        @Override
                        public void onWindowReady(int windowIndex, int count) {
                            pending.set(false);
                            if (!closed) postInvalidate();
                        }

                        @Override
                        public void onSessionReady(boolean segmented) {
                            if (!closed) postInvalidate();
                        }

                        @Override
                        public void onError(String message) {
                            AppLog.w("DanmakuView", "Segmented danmu error: " + message, null);
                            if (pending.getAndSet(false))
                                post(
                                        () -> {
                                            if (!closed && segmentCache == cache)
                                                firstFailure.run();
                                        });
                        }
                    });
            invalidate();
        }
    }

    void detachSegmentCache() {
        if (segmentCache != null) {
            segmentCache.setListener(null);
            segmentCache = null;
        }
        layoutEngine.reset();
    }

    boolean playingWindow(DanmuSegmentCache expected, int window) {
        return !closed
                && enabled
                && segmentCache == expected
                && clock.playing()
                && window == MobileDanmuPlayback.windowAt(clock.position(), timeOffsetMs);
    }

    void switchedTrack() {
        layoutEngine.reset();
        resetVisibleTrace();
        invalidate();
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
        resetVisibleTrace();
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
        return fetchDanmaku(candidate, headers, new DanmuProvider.CancellationToken());
    }

    private static String fetchDanmaku(
            String candidate, Map<String, String> headers, DanmuProvider.CancellationToken token)
            throws Exception {
        token.throwIfCancelled();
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
        String body = fetchDanmakuOnce(encodedAddress, headers, true, token);
        token.throwIfCancelled();
        if (body == null || body.trim().isEmpty()) {
            // Retry once cleanly with identity encoding and empty headers after brief wait
            // (handles async plugin cache warm-up and servers sensitive to gzip/extra headers).
            try {
                Thread.sleep(650);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            token.throwIfCancelled();
            body = fetchDanmakuOnce(encodedAddress, Collections.emptyMap(), false, token);
        }
        return body == null ? "" : body;
    }

    private static String fetchDanmakuOnce(
            String address,
            Map<String, String> headers,
            boolean allowCompressed,
            DanmuProvider.CancellationToken token)
            throws Exception {
        Map<String, String> reqHeaders =
                ProxyAddress.requestHeaders(
                        address,
                        headers != null ? headers : Collections.<String, String>emptyMap());
        URL currentUrl = new URL(Cms.normalizeHttp(address));
        HttpURLConnection connection = null;
        Runnable disconnect = null;
        Map<String, Cms.RedirectCookie> redirectCookies = new LinkedHashMap<>();

        try {
            for (int redirect = 0; redirect < 5; redirect++) {
                token.throwIfCancelled();
                if (connection != null) {
                    token.removeCancelHook(disconnect);
                    connection.disconnect();
                }
                boolean isLoopback = LocalProxy.loopbackHost(currentUrl.getHost());
                connection = ProxyAddress.openHttpConnection(currentUrl);
                disconnect = connection::disconnect;
                token.onCancel(disconnect);
                token.throwIfCancelled();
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
                token.throwIfCancelled();
                MobileDanmuPlayback.trace("phase=direct-request redirect=" + redirect);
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

                if (status < 200 || status >= 300) {
                    throw new IOException(
                            "弹幕服务器返回 HTTP "
                                    + status
                                    + " ("
                                    + describeUrlForLog(currentUrl.toString())
                                    + ")");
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
            token.removeCancelHook(disconnect);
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

    void load(String url, Map<String, String> headers, Listener listener) {
        cancelLegacyLoad();
        final int ticket = request;
        final DanmuProvider.CancellationToken token = new DanmuProvider.CancellationToken();
        legacyRequest = token;
        loader.execute(
                () -> {
                    try {
                        long loading = System.nanoTime();
                        String body = fetchDanmaku(url, headers, token);
                        token.throwIfCancelled();
                        long parsing = System.nanoTime();
                        List<Comment> values = DanmakuData.parse(body);
                        BlockFilter filterSnap = blockFilter;
                        List<DanmuItem> converted = convertLegacyComments(values);
                        long parsed = System.nanoTime();
                        MobileDanmuPlayback.trace(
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
                                        resetVisibleTrace();
                                        listener.loaded(values.size());
                                        invalidate();
                                    }
                                });
                    } catch (Exception error) {
                        if (token.isCancelled()) return;
                        AppLog.w("DanmakuView", "Failed to load danmaku", null);
                        post(
                                () -> {
                                    if (!closed && ticket == request) {
                                        listener.error("弹幕暂时不可用，可导入本地 XML / JSON 文件。");
                                    }
                                });
                    }
                });
    }

    void loadText(String text, Listener listener) {
        cancelLegacyLoad();
        final int ticket = request;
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
                                        resetVisibleTrace();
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

    private void resetVisibleTrace() {
        tracedVisible = false;
        visibleAdmissions = 0L;
        visibleTraceStartMs = SystemClock.elapsedRealtime();
        nextLayoutTraceMs = 0L;
    }

    // The loader already applied block rules. Only count enabled modes here, just
    // as the worker does when it evaluates a built-in source for this interval.
    int directWindowCount(int position) {
        long start =
                (long) MobileDanmuPlayback.windowAt(position, timeOffsetMs)
                        * DanmuSegmentCache.WINDOW_DURATION_MS;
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
        int lo = firstAtOrAfter(filteredLegacyItems, minTimeMs);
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
        if (!enabled || closed || getVisibility() != VISIBLE || !isAttachedToWindow()) return;
        if (!showScroll && !showTop && !showBottom) return;

        boolean playing = clock.playing();
        if (tvMode && playing) {
            long nowNanos = SystemClock.elapsedRealtimeNanos();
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
            // Smooth interpolation may enter w+1 before the player's clock.
            // Only the actual playhead may authorise replacing the current track.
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
            scheduleNextFrame(playing);
            return;
        }

        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) {
            scheduleNextFrame(playing, 120L);
            return;
        }

        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density;
        float pxSize;
        try {
            pxSize =
                    android.util.TypedValue.applyDimension(
                            android.util.TypedValue.COMPLEX_UNIT_SP, textSize, dm);
        } catch (Throwable ignored) {
            pxSize = textSize * (dm.scaledDensity > 0f ? dm.scaledDensity : Math.max(1f, density));
        }
        if (pxSize <= 0f) {
            pxSize = textSize * Math.max(1f, density);
        }
        float pipScale = computePipFontScale(pipMode, viewW, viewH, density);
        float effectivePxSize = pipMode ? Math.max(8f * density, pxSize * pipScale) : pxSize;
        paint.setTextSize(effectivePxSize);
        strokePaint.setTextSize(effectivePxSize);
        strokePaint.setStrokeWidth(
                Math.max(
                        1.0f,
                        Math.min(
                                effectivePxSize * 0.15f,
                                resolveStrokeWidthDp(fontWeight) * density * pipScale)));

        int alpha = Math.max(0, Math.min(255, Math.round(opacity * 255f)));
        int strokeAlpha = Math.round(alpha * 0.90f) << 24;

        int baseRowCap = tvMode ? tvPacingMonitor.getEffectiveMaxRows() : configuredMaxRows;
        int rowCap =
                pipMode
                        ? Math.max(2, Math.min(baseRowCap, Math.round(baseRowCap * pipScale)))
                        : baseRowCap;
        int itemCap = tvMode ? tvPacingMonitor.getEffectiveMaxItems() : (pipMode ? 36 : 120);
        long scrollDurationMs = LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier);
        float bottomSafeInsetPx =
                bottomInsetPx(viewH, density * pipScale, subtitleBottomClearanceDp);
        float topInsetPx = getPaddingTop();
        if (viewport != null) {
            viewport.measure(this, bottomSafeInsetPx, density * pipScale);
            topInsetPx = viewport.top;
            bottomSafeInsetPx = viewport.bottom;
        }

        layoutEngine.step(
                effectiveMs,
                frameItems,
                viewW,
                viewH,
                effectivePxSize,
                topInsetPx,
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
        int activeDrawn = 0;
        for (int i = 0; i < slots.length; i++) {
            ActiveSlot slot = slots[i];
            if (!slot.active || slot.text == null) continue;
            activeDrawn++;
            strokePaint.setColor(strokeAlpha | ink.outline(slot.rgbColor, slot.colorOrdinal));
            canvas.drawText(slot.text, slot.x, slot.y, strokePaint);
            if (slot.x < viewW
                    && slot.x + slot.widthPx > 0
                    && slot.y > 0
                    && slot.y <= viewH
                    && alpha > 0
                    && isShown()) {
                if (!slot.visibleReported) {
                    slot.visibleReported = true;
                    visibleAdmissions++;
                }
                if (!tracedVisible) {
                    tracedVisible = true;
                    MobileDanmuPlayback.trace(
                            "phase=visible ms="
                                    + effectiveMs
                                    + " mountWaitMs="
                                    + (SystemClock.elapsedRealtime() - visibleTraceStartMs)
                                    + " mode="
                                    + (cache == null ? "direct" : "segment"));
                }
            }
            ink.draw(
                    canvas,
                    paint,
                    i,
                    slot.colorOrdinal,
                    slot.text,
                    slot.x,
                    slot.y,
                    slot.widthPx,
                    slot.rgbColor,
                    alpha);
        }

        long traceNow = SystemClock.elapsedRealtime();
        if (traceNow >= nextLayoutTraceMs) {
            nextLayoutTraceMs = traceNow + 1000L;
            if (android.util.Log.isLoggable("CloudDanmu", android.util.Log.DEBUG)) {
                MobileDanmuPlayback.trace(
                        "phase=layout mode="
                                + (cache == null ? "direct" : "segment")
                                + " ms="
                                + effectiveMs
                                + " size="
                                + viewW
                                + "x"
                                + viewH
                                + " font="
                                + textSize
                                + "/"
                                + effectivePxSize
                                + " area="
                                + area
                                + " cap="
                                + rowCap
                                + " inset="
                                + bottomSafeInsetPx
                                + " rows="
                                + LayoutEngine.computeMaxRows(
                                        viewH,
                                        topInsetPx,
                                        bottomSafeInsetPx,
                                        area,
                                        effectivePxSize,
                                        rowCap)
                                + " scroll="
                                + scrollDurationMs
                                + " candidates="
                                + frameItems.size()
                                + " active="
                                + activeDrawn
                                + " visibleAdmissions="
                                + visibleAdmissions);
            }
        }
        long delayMs = 0;
        if (playing && activeDrawn == 0 && frameItems.isEmpty()) {
            // Preserve idle throttling without sleeping through a known first comment.
            long next =
                    cache == null
                            ? DanmuSegmentCache.nextCommentTimeMs(filteredLegacyItems, effectiveMs)
                            : cache.nextWakeTimeMs(effectiveMs);
            delayMs = Math.min(120L, (long) ((next - effectiveMs) / playSpeed));
        }
        scheduleNextFrame(playing, delayMs);
    }

    /**
     * One scheduling path for both draw exits. An attached, visible, enabled overlay requests the
     * next animation frame while playing active items, throttles when idle to avoid 120Hz VSync
     * spin on Android 14-17, and uses a delayed redraw while paused or buffering so playback
     * automatically resumes animation after seeks, stalls, or negative time offsets.
     */
    private void scheduleNextFrame(boolean playing) {
        scheduleNextFrame(playing, 0L);
    }

    private void scheduleNextFrame(boolean playing, long delayMs) {
        if (!enabled || closed || getVisibility() != VISIBLE || !isAttachedToWindow()) return;
        if (playing) {
            if (delayMs > 16L) {
                postInvalidateDelayed(delayMs);
            } else {
                postInvalidateOnAnimation();
            }
        } else {
            postInvalidateDelayed(PAUSED_REDRAW_DELAY_MS);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (enabled && !closed && getVisibility() == VISIBLE) {
            invalidate();
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) {
            smoothClock.reset();
            lastDrawNanos = 0L;
        } else if (enabled && !closed && isAttachedToWindow()) {
            invalidate();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        lastDrawNanos = 0L;
        smoothClock.reset();
        super.onDetachedFromWindow();
    }

    @Override
    public void close() {
        closed = true;
        cancelLegacyLoad();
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
