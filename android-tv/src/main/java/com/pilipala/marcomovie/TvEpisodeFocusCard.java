package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Apple TV Liquid Glass 2-column horizontal episode card with left 16:9 edge-to-edge still + E01
 * badge + watch progress bar, and right 3-tier metadata stack (heading & watch status, genuine
 * selectable cinema spec badges + real file size + duration, and 2-line synopsis).
 */
final class TvEpisodeFocusCard extends LinearLayout {
    static final float SUMMARY_SP = 12.5f;
    private static final int IMAGE_WAIT_MS = 6000;
    private static final long FAILURE_COOLDOWN_MS = 60_000L;
    private static final ThreadPoolExecutor LOOKUPS = pool("tv-episode-metadata", 4, 24);
    private static final ThreadPoolExecutor FRAMES = pool("tv-episode-still", 1, 8);
    private static final WeakHashMap<View, Viewport> VIEWPORTS = new WeakHashMap<>();

    private static final Pattern EXPLICIT_SIZE_TOKEN =
            Pattern.compile(
                    "(?i)(?<![a-z0-9.])(\\d+(?:\\.\\d+)?)\\s*(TB|TiB|GB|GiB|MB|MiB)(?![a-z0-9])");
    private static final Pattern EXPLICIT_SPEED_AFTER = Pattern.compile("(?i)^\\s*(?:bps|/s)");
    private static final Pattern DECIMAL_G_SIZE_TOKEN =
            Pattern.compile(
                    "(?i)(?:^|[\\s_.\\-\\[\\]【】()（），,·|/:：])(\\d+\\.\\d+)\\s*G(?=$|[\\s_.\\-\\[\\]【】()（），,·|/:：])");
    // Require uppercase 'M' for bare short-unit megabytes so runtime tags like "90m" / "120m"
    // never collide with file size parsing; allow case-insensitive T/G with strict context guards.
    private static final Pattern SHORT_UNIT_SIZE_TOKEN =
            Pattern.compile(
                    "(^|[\\s_.\\-\\[\\]【】()（），,·|/:：])(\\d+(?:\\.\\d+)?)\\s*([TtGgM])(?=$|[\\s_.\\-\\[\\]【】()（），,·|/:：])");
    private static final Pattern TELECOM_G_CONTEXT =
            Pattern.compile("(极速|专线|网络|流畅|高速|兼容|线路|高清|超清|信号|流量|宽带|战区)");
    private static final Pattern NON_SIZE_M_CONTEXT = Pattern.compile("(?i)(bps|/s|赛跑|米|宽带|宽频)");
    private static final Pattern TEXT_RESOLUTION_TOKEN =
            Pattern.compile(
                    "(?i)(?<![a-z0-9])(?<!dts[._ -])(4K|2160P|UHD|2K|1440P|1080P|FHD|720P|HD|480P|蓝光原盘|蓝光|原盘|REMUX|超清|高清|标清)(?![a-z0-9])");
    private static final Pattern MINUTES_TOKEN =
            Pattern.compile("([1-9][0-9]{0,2})\\s*(?:分钟|分|min|m\\b)");

    private static ThreadPoolExecutor pool(String name, int workers, int pending) {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        workers,
                        workers,
                        25,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(pending),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * A single viewport observer per window. Only the settled, visible tiles start image/metadata
     * work.
     */
    private static final class Viewport
            implements ViewTreeObserver.OnScrollChangedListener,
                    ViewTreeObserver.OnGlobalLayoutListener,
                    Runnable {
        final View root;
        final LinkedHashSet<TvEpisodeFocusCard> cards = new LinkedHashSet<>();
        boolean scheduled, firstLayout = true;

        Viewport(View root) {
            this.root = root;
            root.getViewTreeObserver().addOnScrollChangedListener(this);
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
        }

        void schedule() {
            if (!scheduled) {
                scheduled = true;
                if (firstLayout) root.postOnAnimation(this);
                else root.postDelayed(this, 110);
            }
        }

        @Override
        public void onGlobalLayout() {
            schedule();
        }

        @Override
        public void onScrollChanged() {
            schedule();
        }

        @Override
        public void run() {
            scheduled = false;
            firstLayout = false;
            for (TvEpisodeFocusCard card : cards) card.updateVisibility();
        }

        void remove(TvEpisodeFocusCard card) {
            cards.remove(card);
            if (!cards.isEmpty()) return;
            root.removeCallbacks(this);
            ViewTreeObserver observer = root.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnScrollChangedListener(this);
                observer.removeOnGlobalLayoutListener(this);
            }
            VIEWPORTS.remove(root);
        }
    }

    private final MainActivity host;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final FrameLayout media;
    private final ImageView art;
    private final TextView placeholder, thumbBadge, number, status, title, summary;
    private final MediaBadgeView.BadgeFlowLayout specRow;
    private final FrameLayout progressTrack;
    private final View progressFill;
    private final Object stillOwner = new Object();
    private final Set<String> failedImages = new LinkedHashSet<>();
    private final Rect visibleBounds = new Rect();
    private final int[] screenPosition = new int[2];
    private final Cms.Site site;
    private final Cms.Video video;
    private final Cms.Line line;
    private Future<?> lookup, frameTask;
    private TvEpisodeStillFrame frameJob;
    private WeakReference<Bitmap> lastStill;
    private Runnable imageTimeout;
    private Viewport viewport;
    private Cms.Episode episode;
    private TvSeriesScraper.ScrapedEpisode scraped;
    private String label = "", statusLabel = "", requestedImage = "", lastImageUrl = "";
    private float watchProgressRatio = 0f;
    private TvEpisodeMetadata info;
    private int epoch, ticket;
    private Bitmap still;
    private boolean loadingArtwork, warmFirstRow, lookedUp, frameUnavailable;
    private long retryFailuresAfter, retryMetadataAt;
    private int metadataAttempts;
    private boolean retryMetadataPosted, frameReadFailed;
    private long sourceFrameAfter;
    private final Runnable retryMetadata =
            () -> {
                retryMetadataPosted = false;
                if (current(epoch)) {
                    lookedUp = false;
                    startLookup();
                }
            };
    private boolean waitingForLookupSlot, waitingForFrameSlot;
    private final Runnable retryLookup =
            () -> {
                waitingForLookupSlot = false;
                startLookup();
            };
    private final Runnable retryFrame =
            () -> {
                waitingForFrameSlot = false;
                bindStill(epoch);
            };

    TvEpisodeFocusCard(MainActivity host, Cms.Site site, Cms.Video video, Cms.Line line) {
        super(host);
        this.host = host;
        this.site = site;
        this.video = video;
        this.line = line;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
        setClipChildren(false);
        setClipToPadding(false);
        setFocusable(true);
        setFocusableInTouchMode(host.isTvDevice());
        UiCompat.setDefaultFocusHighlightEnabled(this, false);
        setClickable(true);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View source, android.view.accessibility.AccessibilityNodeInfo node) {
                        super.onInitializeAccessibilityNodeInfo(source, node);
                        node.setClassName(android.widget.Button.class.getName());
                    }
                });
        int padH = host.dp(10);
        int padV = host.dp(10);
        setPadding(padH, padV, host.dp(14), padV);
        setMinimumHeight(host.dp(118));

        // Left: 16:9 edge-to-edge still thumbnail + bottom scrim + E01 pill + progress bar
        final int thumbW = host.dp(156);
        final int thumbH = Math.max(host.dp(88), Math.round(thumbW * 9f / 16f));
        media = new FrameLayout(host);
        GradientDrawable matte =
                new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR, new int[] {0xff151c2b, 0xff0d121d});
        matte.setCornerRadius(host.dp(10));
        media.setBackground(matte);
        media.setClipToOutline(true);
        addView(media, new LayoutParams(thumbW, thumbH));

        art = new ImageView(host);
        art.setTag("episode-preview-art");
        art.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        media.addView(art, new FrameLayout.LayoutParams(-1, -1));

        placeholder = host.text("暂无画面", 11f, 0x80b4c0d2);
        placeholder.setTag("episode-card-no-art");
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setTypeface(null, Typeface.BOLD);
        media.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

        View bottomScrim = new View(host);
        bottomScrim.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x00000000, 0x99080c14}));
        FrameLayout.LayoutParams scrimLp =
                new FrameLayout.LayoutParams(-1, host.dp(34), Gravity.BOTTOM);
        media.addView(bottomScrim, scrimLp);

        thumbBadge = host.text("", 10.5f, 0xfff5f5f7);
        thumbBadge.setTag("episode-card-thumb-tag");
        thumbBadge.setTypeface(null, Typeface.BOLD);
        thumbBadge.setIncludeFontPadding(false);
        thumbBadge.setSingleLine(true);
        thumbBadge.setPadding(host.dp(7), host.dp(3), host.dp(7), host.dp(3));
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setColor(0xc40b0f18);
        thumbBg.setCornerRadius(host.dp(6));
        thumbBg.setStroke(Math.max(1, host.dp(0.8f)), 0x33ffffff);
        thumbBadge.setBackground(thumbBg);
        FrameLayout.LayoutParams tbLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        tbLp.leftMargin = host.dp(7);
        tbLp.bottomMargin = host.dp(7);
        media.addView(thumbBadge, tbLp);

        progressTrack = new FrameLayout(host);
        progressTrack.setTag("episode-card-progress");
        progressTrack.setBackgroundColor(0x45ffffff);
        progressTrack.setVisibility(GONE);
        progressFill = new View(host);
        progressFill.setBackgroundColor(0xff0a84ff);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(0, -1));
        FrameLayout.LayoutParams trackLp =
                new FrameLayout.LayoutParams(-1, Math.max(2, host.dp(3)), Gravity.BOTTOM);
        media.addView(progressTrack, trackLp);

        // Right: 3-tier vertical info column
        LinearLayout body = host.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        LayoutParams bodyLp = new LayoutParams(0, -2, 1f);
        bodyLp.leftMargin = host.dp(14);
        addView(body, bodyLp);

        // Tier 1: Heading row (Episode Number · Official Title + Watch Status pill)
        LinearLayout headerRow = new LinearLayout(host);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(headerRow, new LayoutParams(-1, -2));

        number = field("episode-card-number", 14.5f, 0xfff5f5f7, 1);
        number.setTypeface(null, Typeface.BOLD);
        headerRow.addView(number, new LayoutParams(-2, -2));

        title = field("episode-preview-title", 13.5f, 0xd8dce4f2, 1);
        title.setTypeface(null, Typeface.BOLD);
        LayoutParams titleLp = new LayoutParams(0, -2, 1f);
        titleLp.leftMargin = host.dp(6);
        headerRow.addView(title, titleLp);

        status = field("episode-card-status", 10.5f, 0xff7cc4ff, 1);
        status.setTypeface(null, Typeface.BOLD);
        status.setPadding(host.dp(8), host.dp(2.5f), host.dp(8), host.dp(2.5f));
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(0x2e0a84ff);
        statusBg.setCornerRadius(host.dp(999));
        statusBg.setStroke(Math.max(1, host.dp(0.8f)), 0x703898ff);
        status.setBackground(statusBg);
        LayoutParams statusLp = new LayoutParams(-2, -2);
        statusLp.leftMargin = host.dp(8);
        headerRow.addView(status, statusLp);

        // Tier 2: Genuine resolution/clarity + real file size + cinema spec badges + duration
        specRow = new MediaBadgeView.BadgeFlowLayout(host, host.dp(5), false);
        specRow.setTag("episode-card-specs");
        specRow.setClipChildren(false);
        specRow.setClipToPadding(false);
        LayoutParams specLp = new LayoutParams(-1, -2);
        specLp.topMargin = host.dp(6);
        body.addView(specRow, specLp);

        // Tier 3: Clean 2-line synopsis
        summary = field("episode-preview-summary", SUMMARY_SP, 0xb8cdd6e5, 2);
        summary.setMinLines(2);
        summary.setLineSpacing(host.dp(2), 1.08f);
        LayoutParams summaryLp = new LayoutParams(-1, -2);
        summaryLp.topMargin = host.dp(5);
        body.addView(summary, summaryLp);

        applyStyle(false);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (status != null && width != oldWidth) status.setMaxWidth(width / 3);
        syncProgressBarWidth();
    }

    private TextView field(String tag, float sp, int color, int lines) {
        TextView view = host.text("", sp, color);
        view.setTag(tag);
        view.setIncludeFontPadding(false);
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    void bindEpisode(
            Cms.Episode next,
            TvSeriesScraper.ScrapedEpisode nextScraped,
            String numberLabel,
            String watchStatus) {
        dropResources();
        episode = next;
        scraped = nextScraped;
        label =
                numberLabel == null || numberLabel.trim().isEmpty()
                        ? next == null || next.name == null ? "" : next.name.trim()
                        : numberLabel.trim();
        statusLabel = watchStatus == null ? "" : watchStatus.trim();
        watchProgressRatio = 0f;
        info = TvEpisodeMetadata.fromSource(next);
        ticket = host.generation;
        lookedUp = false;
        failedImages.clear();
        lastStill = null;
        lastImageUrl = "";
        retryFailuresAfter = 0;
        retryMetadataAt = 0;
        sourceFrameAfter = 0;
        metadataAttempts = 0;
        frameReadFailed = false;
        frameUnavailable = false;
        status.setText(statusLabel);
        status.setVisibility(statusLabel.isEmpty() ? GONE : VISIBLE);
        syncProgressBarWidth();
        presentText();
        rebuildSpecRow();
        applyStyle(hasFocus());
        if (viewport != null) viewport.schedule();
    }

    void setWatchProgress(float ratio) {
        watchProgressRatio = Float.isNaN(ratio) ? 0f : Math.max(0f, Math.min(1f, ratio));
        syncProgressBarWidth();
    }

    private void syncProgressBarWidth() {
        if (progressTrack == null || progressFill == null) return;
        if (watchProgressRatio <= 0.01f) {
            progressTrack.setVisibility(GONE);
            return;
        }
        progressTrack.setVisibility(VISIBLE);
        int trackW = media != null ? media.getWidth() : 0;
        if (trackW <= 0) trackW = host.dp(156);
        int fillW = Math.max(host.dp(4), Math.round(trackW * watchProgressRatio));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) progressFill.getLayoutParams();
        if (lp == null || lp.width != fillW) {
            progressFill.setLayoutParams(new FrameLayout.LayoutParams(fillW, -1));
        }
    }

    Cms.Episode focusedEpisode() {
        return hasFocus() ? episode : null;
    }

    Cms.Episode boundEpisode() {
        return episode;
    }

    boolean hasEpisodeOverview() {
        return info != null && !info.overview.isEmpty();
    }

    private void rebuildSpecRow() {
        specRow.removeAllViews();
        if (episode == null) {
            specRow.setVisibility(GONE);
            return;
        }
        List<String> specs = extractEpisodeSpecLabels(line, episode, video, scraped);
        String sizeLabel = extractFileSizeLabel(episode, scraped);
        float badgeUnit = Math.max(0.58f, PlayerChrome.modernUnit(host) * 0.64f);
        int added = 0;

        // 1. Always show primary resolution/clarity badge first so it is never pushed off-card
        int firstSpecShown = 0;
        if (!specs.isEmpty()) {
            String primary = specs.get(0);
            if (primary != null && !primary.trim().isEmpty()) {
                TvSpecBadgeView badge = new TvSpecBadgeView(host, primary.trim(), badgeUnit);
                badge.setTag("episode-card-resolution");
                specRow.addView(badge, new android.view.ViewGroup.LayoutParams(-2, -2));
                added++;
                firstSpecShown = 1;
            }
        }

        // 2. Show real file size immediately next to resolution/clarity
        if (!sizeLabel.isEmpty()) {
            TextView sizePill = host.text(sizeLabel, 10.5f, 0xffdbeafe);
            sizePill.setTag("episode-card-size");
            sizePill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            sizePill.setSingleLine(true);
            sizePill.setIncludeFontPadding(false);
            sizePill.setPadding(host.dp(7), host.dp(2.5f), host.dp(7), host.dp(2.5f));
            GradientDrawable sizeBg = new GradientDrawable();
            sizeBg.setColor(0x2e1e3a5f);
            sizeBg.setCornerRadius(host.dp(6));
            sizeBg.setStroke(Math.max(1, host.dp(0.8f)), 0x5260a5fa);
            sizePill.setBackground(sizeBg);
            specRow.addView(sizePill, new android.view.ViewGroup.LayoutParams(-2, -2));
            added++;
        }

        // 3. Remaining cinema spec badges (HDR / DV / Audio / FPS, up to 2 additional)
        int extraSpecs = 0;
        for (int i = firstSpecShown; i < specs.size() && extraSpecs < 2; i++) {
            String specLabel = specs.get(i);
            if (specLabel == null || specLabel.trim().isEmpty()) continue;
            TvSpecBadgeView badge = new TvSpecBadgeView(host, specLabel.trim(), badgeUnit);
            specRow.addView(badge, new android.view.ViewGroup.LayoutParams(-2, -2));
            added++;
            extraSpecs++;
        }

        // 4. Episode duration if available
        String duration = extractDurationLabel(episode, info);
        if (!duration.isEmpty()) {
            TextView durTv = host.text(duration, 11f, 0x9cd0daeb);
            durTv.setTag("episode-card-duration");
            durTv.setSingleLine(true);
            durTv.setIncludeFontPadding(false);
            durTv.setEllipsize(TextUtils.TruncateAt.END);
            durTv.setPadding(host.dp(2), host.dp(2), host.dp(2), host.dp(2));
            specRow.addView(durTv, new android.view.ViewGroup.LayoutParams(-2, -2));
            added++;
        }

        specRow.setVisibility(added > 0 ? VISIBLE : GONE);
    }

    private void applyStyle(boolean focus) {
        FocusMotion.unclipAncestors(this);
        boolean reduceTransparency =
                host.prefs != null && host.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        boolean watched = !statusLabel.isEmpty() || watchProgressRatio > 0.01f;
        GradientDrawable panel = new GradientDrawable();
        panel.setCornerRadius(host.dp(14));
        if (focus) {
            panel.setColor(reduceTransparency ? 0xf2222b3d : 0xd8232d42);
            panel.setStroke(Math.max(2, host.dp(2.2f)), 0xfff5f5f7);
            float scale = host.reduced ? 1f : 1.018f;
            animate().scaleX(scale).scaleY(scale).setDuration(host.reduced ? 0 : 130).start();
        } else if (watched) {
            panel.setColor(reduceTransparency ? 0xe6182336 : 0x4212243f);
            panel.setStroke(Math.max(1, host.dp(1.2f)), 0x783898ff);
            animate().scaleX(1f).scaleY(1f).setDuration(host.reduced ? 0 : 130).start();
        } else {
            panel.setColor(reduceTransparency ? 0xe6161b26 : 0x26161d2c);
            panel.setStroke(Math.max(1, host.dp(1)), 0x26ffffff);
            animate().scaleX(1f).scaleY(1f).setDuration(host.reduced ? 0 : 130).start();
        }
        setBackground(panel);
    }

    /** Extracts genuine file size in bytes from structured metadata or explicit filename tokens. */
    static long extractFileSizeBytes(Cms.Episode ep) {
        return extractFileSizeBytes(ep, null);
    }

    static long extractFileSizeBytes(Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (ep != null) {
            if (ep.details != null) {
                long fromDetails = extractBytesFromJson(ep.details);
                if (fromDetails >= 1024L * 1024L) return fromDetails;
            }
            if (ep.media != null) {
                long fromMedia = extractBytesFromJson(ep.media);
                if (fromMedia >= 1024L * 1024L) return fromMedia;
            }
            long fromName = parseFileSizeTokenBytes(ep.name);
            if (fromName >= 1024L * 1024L) return fromName;
        }
        if (scraped != null) {
            long fromRaw = parseFileSizeTokenBytes(scraped.rawName);
            if (fromRaw >= 1024L * 1024L) return fromRaw;
            long fromSpec = parseFileSizeTokenBytes(scraped.specSummary);
            if (fromSpec >= 1024L * 1024L) return fromSpec;
        }
        return 0L;
    }

    private static long extractBytesFromJson(JSONObject obj) {
        if (obj == null) return 0L;
        String[] keys = {"sizeBytes", "size_bytes", "fileSize", "file_size", "Size", "size"};
        for (String key : keys) {
            if (!obj.has(key)) continue;
            Object raw = obj.opt(key);
            if (raw instanceof Number) {
                long v = ((Number) raw).longValue();
                if (v >= 1024L * 1024L) return v;
            } else if (raw instanceof String) {
                String s = ((String) raw).trim();
                if (s.matches("^\\d{7,15}$")) {
                    try {
                        long v = Long.parseLong(s);
                        if (v >= 1024L * 1024L) return v;
                    } catch (NumberFormatException ignored) {
                    }
                }
                long parsed = parseFileSizeTokenBytes(s);
                if (parsed >= 1024L * 1024L) return parsed;
            }
        }
        JSONArray sources = obj.optJSONArray("MediaSources");
        if (sources != null && sources.length() > 0) {
            JSONObject first = sources.optJSONObject(0);
            if (first != null) {
                long v = first.optLong("Size", 0L);
                if (v >= 1024L * 1024L) return v;
            }
        }
        return 0L;
    }

    static long parseFileSizeTokenBytes(String text) {
        if (text == null || text.trim().isEmpty()) return 0L;
        Matcher m = EXPLICIT_SIZE_TOKEN.matcher(text);
        while (m.find()) {
            try {
                int endIdx = m.end();
                String after =
                        endIdx < text.length()
                                ? text.substring(endIdx, Math.min(text.length(), endIdx + 6))
                                : "";
                if (EXPLICIT_SPEED_AFTER.matcher(after).find()) continue;
                double val = Double.parseDouble(m.group(1));
                String unit = m.group(2).toUpperCase(Locale.ROOT);
                if (unit.startsWith("TB") || unit.startsWith("TI")) {
                    if (val >= 0.01 && val <= 20.0) {
                        return Math.round(val * 1024.0 * 1024.0 * 1024.0 * 1024.0);
                    }
                } else if (unit.startsWith("GB") || unit.startsWith("GI")) {
                    if (val >= 0.05 && val <= 500.0) {
                        return Math.round(val * 1024.0 * 1024.0 * 1024.0);
                    }
                } else if (unit.startsWith("MB") || unit.startsWith("MI")) {
                    if (val >= 10.0 && val <= 99999.0) {
                        return Math.round(val * 1024.0 * 1024.0);
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher gm = DECIMAL_G_SIZE_TOKEN.matcher(text);
        while (gm.find()) {
            try {
                double val = Double.parseDouble(gm.group(1));
                if (val >= 0.10 && val <= 500.0) {
                    return Math.round(val * 1024.0 * 1024.0 * 1024.0);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        Matcher sm = SHORT_UNIT_SIZE_TOKEN.matcher(text);
        while (sm.find()) {
            try {
                String lead = sm.group(1);
                String numStr = sm.group(2);
                String rawUnit = sm.group(3);
                String unit = rawUnit.toUpperCase(Locale.ROOT);
                double val = Double.parseDouble(numStr);
                boolean hasDecimal = numStr.indexOf('.') >= 0;
                boolean bracketed =
                        "[".equals(lead)
                                || "【".equals(lead)
                                || "(".equals(lead)
                                || "（".equals(lead);
                int ctxStart = Math.max(0, sm.start() - 4);
                int ctxEnd = Math.min(text.length(), sm.end() + 8);
                String around = text.substring(ctxStart, ctxEnd);
                if ("T".equals(unit)) {
                    if ((hasDecimal || bracketed) && val >= 0.05 && val <= 20.0) {
                        return Math.round(val * 1024.0 * 1024.0 * 1024.0 * 1024.0);
                    }
                } else if ("G".equals(unit)) {
                    // Reject bare 3G/4G/5G telecom labels AND bracketed telecom phrases like
                    // "[5G]极速线路" / "【4G】高清".
                    if (!hasDecimal && (val == 3.0 || val == 4.0 || val == 5.0)) {
                        if (!bracketed || TELECOM_G_CONTEXT.matcher(around).find()) {
                            continue;
                        }
                    }
                    if (val >= 0.10 && val <= 500.0) {
                        return Math.round(val * 1024.0 * 1024.0 * 1024.0);
                    }
                } else if ("M".equals(rawUnit)) {
                    if (NON_SIZE_M_CONTEXT.matcher(around).find()) continue;
                    if (val >= 50.0 && val <= 99999.0) {
                        return Math.round(val * 1024.0 * 1024.0);
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    static String formatFileSizeBytes(long bytes) {
        if (bytes < 1024L * 1024L) return "";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1024.0) return String.format(Locale.US, "%.2f TB", gb / 1024.0);
        if (gb >= 100.0) return String.format(Locale.US, "%.1f GB", gb);
        if (gb >= 0.95) return String.format(Locale.US, "%.2f GB", gb);
        long mb = Math.round(bytes / (1024.0 * 1024.0));
        return mb > 0 ? (mb + " MB") : "";
    }

    /** Returns formatted genuine file size (e.g. "4.82 GB"), or "" when absent (never fabricated). */
    static String extractFileSizeLabel(Cms.Episode ep) {
        return formatFileSizeBytes(extractFileSizeBytes(ep, null));
    }

    static String extractFileSizeLabel(Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        return formatFileSizeBytes(extractFileSizeBytes(ep, scraped));
    }

    /** Returns genuine average/sample file size for a line (e.g. "均 4.60 GB"), or "" if unknown. */
    static String extractAverageLineFileSizeLabel(Cms.Line line) {
        if (line == null || line.episodes == null || line.episodes.isEmpty()) return "";
        long sum = 0L;
        int count = 0;
        int limit = Math.min(12, line.episodes.size());
        for (int i = 0; i < limit; i++) {
            long sz = extractFileSizeBytes(line.episodes.get(i));
            if (sz >= 1024L * 1024L) {
                sum += sz;
                count++;
            }
        }
        if (count == 0) return "";
        String formatted = formatFileSizeBytes(sum / count);
        if (formatted.isEmpty()) return "";
        return line.episodes.size() == 1 ? formatted : ("均 " + formatted);
    }

    /** Extracts up to 3 genuine video/HDR/codec/audio spec badge labels for a single episode. */
    static List<String> extractEpisodeSpecLabels(Cms.Line line, Cms.Episode ep) {
        return extractEpisodeSpecLabels(line, ep, null, null);
    }

    /**
     * Extracts up to 3 genuine episode spec badges with resolution / clarity strictly prioritized
     * first so the horizontal card always surfaces resolution (e.g. {@code 4K}, {@code 2160P},
     * {@code 1080P}, {@code 720P}, {@code 蓝光原盘}, {@code REMUX}, {@code 超清}) alongside file
     * size.
     */
    static List<String> extractEpisodeSpecLabels(
            Cms.Line line,
            Cms.Episode ep,
            Cms.Video video,
            TvSeriesScraper.ScrapedEpisode scraped) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        // Pass 1: Prioritize explicit resolution / clarity from structured fields or episode/line
        // text
        String resolution = extractResolutionLabelFromJson(ep != null ? ep.details : null);
        if (resolution.isEmpty()) {
            resolution = extractResolutionLabelFromJson(ep != null ? ep.media : null);
        }
        if (resolution.isEmpty() && ep != null) {
            resolution = extractResolutionLabelFromText(ep.name, false);
        }
        if (resolution.isEmpty() && scraped != null) {
            resolution = extractResolutionLabelFromText(scraped.specSummary, false);
            if (resolution.isEmpty()) {
                resolution = extractResolutionLabelFromText(scraped.rawName, false);
            }
        }
        if (resolution.isEmpty() && line != null) {
            resolution = extractResolutionLabelFromText(line.name, false);
        }
        if (resolution.isEmpty() && ep != null) {
            resolution = extractResolutionLabelFromText(ep.url, true);
        }
        if (resolution.isEmpty() && video != null) {
            resolution = extractResolutionLabelFromText(video.remarks, false);
        }
        if (!resolution.isEmpty()) {
            addUniqueSpec(out, seen, resolution);
        }
        boolean hasResolution = !resolution.isEmpty();
        boolean resIsBluray =
                "蓝光原盘".equals(resolution) || "蓝光".equals(resolution) || "原盘".equals(resolution);
        boolean resIsRemux = "REMUX".equalsIgnoreCase(resolution);

        // Pass 2: Structured dynamic range & standard MediaBadges (HDR / DV / Audio / FPS / etc.)
        if (ep != null && ep.details != null) {
            String range = ep.details.optString("dynamicRange", ep.details.optString("hdr", ""));
            if (!range.trim().isEmpty()) {
                for (MediaBadges.Badge b : MediaBadges.extractBadges(range)) {
                    if (b != null && (!hasResolution || !"resolution".equals(b.group))) {
                        addUniqueSpec(out, seen, b.label);
                    }
                }
            }
        }
        String lineName = line != null ? line.name : null;
        String epName = ep != null ? ep.name : null;
        String epUrl = ep != null ? ep.url : null;
        String scrapedSpec = scraped != null ? scraped.specSummary : null;
        String videoRemarks = video != null ? video.remarks : null;
        List<MediaBadges.Badge> badges =
                MediaBadges.extractBadgesFromSources(epName, scrapedSpec, lineName, epUrl);
        if (!hasResolution
                && badges.isEmpty()
                && videoRemarks != null
                && !videoRemarks.trim().isEmpty()) {
            badges = MediaBadges.extractBadgesFromSources(videoRemarks);
        }
        for (MediaBadges.Badge b : badges) {
            if (b == null || b.label == null || b.label.trim().isEmpty()) continue;
            if (hasResolution && "resolution".equals(b.group)) continue;
            if (resIsBluray && "src_bluray".equals(b.id)) continue;
            if (resIsRemux && "src_remux".equals(b.id)) continue;
            addUniqueSpec(out, seen, b.label.trim());
            if (out.size() >= 3) break;
        }
        return out;
    }

    private static String extractResolutionLabelFromJson(JSONObject obj) {
        if (obj == null) return "";
        int w = Math.max(obj.optInt("width", 0), obj.optInt("Width", 0));
        int h = Math.max(obj.optInt("height", 0), obj.optInt("Height", 0));
        if (w >= 3600 || h >= 2000) return "4K";
        if (w >= 2400 || h >= 1350) return "2K";
        if (w >= 1800 || h >= 1000) return "1080P";
        if (w >= 1200 || h >= 700) return "720P";
        String res = obj.optString("resolution", obj.optString("quality", "")).trim();
        return res.isEmpty() ? "" : extractResolutionLabelFromText(res, false);
    }

    static String extractResolutionLabelFromText(String text) {
        return extractResolutionLabelFromText(text, false);
    }

    static String extractResolutionLabelFromText(String text, boolean fromUrl) {
        if (text == null || text.trim().isEmpty()) return "";
        Matcher m = TEXT_RESOLUTION_TOKEN.matcher(text);
        String bestLabel = "";
        int bestRank = Integer.MAX_VALUE;
        while (m.find()) {
            String rawTok = m.group(1).trim();
            String tok = rawTok.toUpperCase(Locale.ROOT);
            if (fromUrl && "HD".equals(tok)) continue;
            String normalized;
            int rank;
            if ("2160P".equals(tok) || "UHD".equals(tok) || "4K".equals(tok)) {
                normalized = "4K";
                rank = 1;
            } else if ("1440P".equals(tok) || "2K".equals(tok)) {
                normalized = "2K";
                rank = 2;
            } else if ("1080P".equals(tok) || "FHD".equals(tok)) {
                normalized = "1080P";
                rank = 3;
            } else if ("720P".equals(tok)) {
                normalized = "720P";
                rank = 4;
            } else if ("480P".equals(tok)) {
                normalized = "480P";
                rank = 5;
            } else if ("蓝光原盘".equals(rawTok)) {
                normalized = "蓝光原盘";
                rank = 6;
            } else if ("REMUX".equals(tok)) {
                normalized = "REMUX";
                rank = 7;
            } else if ("原盘".equals(rawTok)) {
                normalized = "原盘";
                rank = 8;
            } else if ("蓝光".equals(rawTok)) {
                normalized = "蓝光";
                rank = 9;
            } else if ("超清".equals(rawTok)) {
                normalized = "超清";
                rank = 10;
            } else if ("HD".equals(tok) || "高清".equals(rawTok)) {
                normalized = "高清";
                rank = 11;
            } else {
                normalized = rawTok;
                rank = 12;
            }
            if (rank < bestRank) {
                bestRank = rank;
                bestLabel = normalized;
                if (bestRank == 1) break;
            }
        }
        return bestLabel;
    }

    private static void addUniqueSpec(List<String> out, Set<String> seen, String label) {
        if (out.size() >= 3 || label == null || label.trim().isEmpty()) return;
        String key = label.trim().toUpperCase(Locale.ROOT);
        if (seen.add(key)) out.add(label.trim());
    }

    static String extractDurationLabel(Cms.Episode ep, TvEpisodeMetadata meta) {
        if (ep != null && ep.details != null) {
            int runtimeMin = ep.details.optInt("runtime", ep.details.optInt("duration_min", 0));
            if (runtimeMin > 0 && runtimeMin <= 600) {
                return runtimeMin + " 分钟";
            }
            long ticks = ep.details.optLong("RunTimeTicks", 0L);
            if (ticks > 0L) {
                long mins = Math.round(ticks / 600_000_000.0);
                if (mins > 0 && mins <= 600) return mins + " 分钟";
            }
        }
        if (meta != null && meta.broadcastFacts != null && !meta.broadcastFacts.isEmpty()) {
            Matcher m = MINUTES_TOKEN.matcher(meta.broadcastFacts);
            if (m.find()) {
                return m.group(1) + " 分钟";
            }
        }
        return "";
    }

    static String compactEpisodeBadge(
            String displayNumber, Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (scraped != null && scraped.episodeNumber > 0) {
            if (scraped.isSpecial) {
                return "SP" + scraped.episodeNumber;
            }
            return String.format(Locale.US, "E%02d", scraped.episodeNumber);
        }
        if (ep != null && ep.details != null) {
            int num = ep.details.optInt("episode_number", -1);
            int season = ep.details.optInt("season_number", -1);
            if (num > 0 && num <= 9999) {
                return season == 0 ? ("SP" + num) : String.format(Locale.US, "E%02d", num);
            }
        }
        if (displayNumber != null && !displayNumber.trim().isEmpty()) {
            int[] parsed = bareNumber(displayNumber);
            if (parsed != null && parsed[1] > 0) {
                return String.format(Locale.US, "E%02d", parsed[1]);
            }
            String clean = displayNumber.trim();
            return clean.length() > 7 ? clean.substring(0, 7) : clean;
        }
        return "";
    }

    static boolean inWarmRow(int displayOffset, int columns) {
        return displayOffset >= 0 && displayOffset < Math.min(4, columns);
    }

    void warmFirstRowArtwork() {
        warmFirstRow = true;
    }

    private boolean onScreen() {
        return getLocalVisibleRect(visibleBounds) && !visibleBounds.isEmpty();
    }

    private boolean inArtworkRange() {
        if (!isAttachedToWindow()
                || getWindowVisibility() != VISIBLE
                || !hasWindowFocus()
                || !isShown()
                || getWidth() <= 0
                || getHeight() <= 0) return false;
        if (onScreen()) return true;
        if (!warmFirstRow || host.privateMode || host.switchingPrivacy) return false;
        getLocationOnScreen(screenPosition);
        getWindowVisibleDisplayFrame(visibleBounds);
        return !visibleBounds.isEmpty() && screenPosition[1] >= visibleBounds.bottom;
    }

    private void updateVisibility() {
        if (episode == null || ticket != host.generation || !inArtworkRange()) {
            if (loadingArtwork) dropResources();
            return;
        }
        if (!loadingArtwork
                && retryFailuresAfter != 0
                && SystemClock.uptimeMillis() >= retryFailuresAfter) {
            failedImages.clear();
            frameReadFailed = false;
            frameUnavailable = false;
            retryFailuresAfter = 0;
        }
        loadingArtwork = true;
        if (frameJob != null && !onScreen()) cancelFrame();
        bindStill(epoch);
        startLookup();
        scheduleMetadataRetry();
        updateArtHint();
    }

    private void scheduleMetadataRetry() {
        if (!lookedUp
                || info == null
                || !info.temporarilyUnavailable
                || metadataAttempts != 1
                || retryMetadataPosted) return;
        retryMetadataPosted = true;
        clock.postAtTime(retryMetadata, retryMetadataAt);
    }

    private boolean current(int id) {
        return id == epoch
                && loadingArtwork
                && episode != null
                && ticket == host.generation
                && inArtworkRange();
    }

    private void startLookup() {
        if (!current(epoch) || lookedUp || lookup != null || waitingForLookupSlot) return;
        if (!info.overview.isEmpty()) {
            if (!info.stillUrl.isEmpty()) {
                lookedUp = true;
                return;
            }
            if (still != null || !requestedImage.isEmpty()) return;
        }
        final int id = epoch;
        final Cms.Episode selected = episode;
        final TvSeriesScraper.ScrapedEpisode identity = scraped;
        try {
            lookup =
                    LOOKUPS.submit(
                            () -> {
                                TvEpisodeMetadata resolved =
                                        TvEpisodeMetadata.resolve(
                                                host, site, video, selected, identity);
                                clock.post(
                                        () -> {
                                            if (id != epoch) return;
                                            lookup = null;
                                            if (!current(id)) return;
                                            lookedUp = true;
                                            boolean publicAllowed =
                                                    TvEpisodeMetadata.externalAllowed(
                                                            host.privateMode,
                                                            host.switchingPrivacy,
                                                            host.prefs.getBoolean(
                                                                    Prefs.TV_EPISODE_METADATA,
                                                                    true),
                                                            site);
                                            if (publicAllowed) info = resolved.withFallback(info);
                                            else if (site != null
                                                    && site.api != null
                                                    && site.api.startsWith(
                                                            com.pilipala.emby.EmbyLibrary.PREFIX))
                                                info = resolved;
                                            else info = TvEpisodeMetadata.fromSource(selected);
                                            if (frameJob != null
                                                    && !nextStillUrl(info, failedImages).isEmpty())
                                                cancelFrame();
                                            if (!host.privateMode
                                                    && !host.switchingPrivacy
                                                    && android.util.Log.isLoggable(
                                                            "MarcoDetailPerf",
                                                            android.util.Log.DEBUG))
                                                android.util.Log.d(
                                                        "MarcoDetailPerf",
                                                        "episode_meta kind="
                                                                + mediaKind(selected)
                                                                + " facts="
                                                                + !info.broadcastFacts.isEmpty()
                                                                + " overview="
                                                                + !info.overview.isEmpty()
                                                                + " still="
                                                                + !info.stillUrl.isEmpty()
                                                                + " temporary="
                                                                + info.temporarilyUnavailable);
                                            if (resolved.temporarilyUnavailable)
                                                retryMetadataAt =
                                                        SystemClock.uptimeMillis() + 50000L;
                                            scheduleMetadataRetry();
                                            presentText();
                                            rebuildSpecRow();
                                            bindStill(id);
                                            updateArtHint();
                                        });
                            });
            metadataAttempts++;
            presentText();
        } catch (RejectedExecutionException full) {
            waitingForLookupSlot = true;
            clock.postDelayed(retryLookup, 350);
        }
    }

    static String mediaKind(Cms.Episode item) {
        if (item == null || item.url == null) return "none";
        try {
            java.net.URI uri = java.net.URI.create(item.url);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                return "indirect";
            String path = uri.getPath().toLowerCase(java.util.Locale.ROOT);
            if (path.endsWith(".m3u8")) return "hls";
            if (path.endsWith(".mp4") || path.endsWith(".m4v")) return "file";
            return "web";
        } catch (RuntimeException invalid) {
            return "indirect";
        }
    }

    private void presentText() {
        String displayNumber = numberLabel(label, episode, scraped);
        String official = info.title;
        if (official.isEmpty() && scraped != null) official = scraped.episodeTitle;
        if (official.isEmpty() && !label.equals(displayNumber)) official = label;
        official = distinctTitle(displayNumber, official);
        boolean distinct = !official.isEmpty();

        String badge = compactEpisodeBadge(displayNumber, episode, scraped);
        thumbBadge.setText(badge);
        thumbBadge.setVisibility(badge.isEmpty() ? GONE : VISIBLE);

        number.setText(displayNumber);
        LayoutParams numLp = (LayoutParams) number.getLayoutParams();
        if (distinct) {
            if (numLp.weight != 0f || numLp.width != LayoutParams.WRAP_CONTENT) {
                number.setLayoutParams(new LayoutParams(-2, -2));
            }
            title.setText("· " + official);
            title.setVisibility(VISIBLE);
        } else {
            if (numLp.weight != 1f || numLp.width != 0) {
                number.setLayoutParams(new LayoutParams(0, -2, 1f));
            }
            title.setText("");
            title.setVisibility(GONE);
        }

        String plot = synopsisText(info, !lookedUp, metadataAttempts);
        if (!TextUtils.equals(summary.getText(), plot)) summary.setText(plot);
        List<String> specs = extractEpisodeSpecLabels(line, episode, video, scraped);
        String sizeLabel = extractFileSizeLabel(episode, scraped);
        StringBuilder desc = new StringBuilder(episodeHeading(displayNumber, official));
        if (!specs.isEmpty()) desc.append("，").append(specs.get(0));
        if (!sizeLabel.isEmpty()) desc.append("，").append(sizeLabel);
        if (!statusLabel.isEmpty()) desc.append("，").append(statusLabel);
        desc.append("，").append(summary.getText());
        setContentDescription(desc.toString());
    }

    static String synopsisText(TvEpisodeMetadata info, boolean loading, int attempts) {
        if (!info.overview.isEmpty()) return info.overview;
        if (!loading && !info.broadcastFacts.isEmpty()) {
            String facts = info.broadcastFacts.replace(" · ", "\n");
            return facts
                    + (facts.contains("\n") ? " · " : "\n")
                    + (info.temporarilyUnavailable ? "简介暂不可用" : "暂无小结");
        }
        if (loading) return attempts > 1 ? "正在重试分集资料…" : "正在加载分集资料…";
        if (info.temporarilyUnavailable) return attempts < 2 ? "分集资料暂未加载，稍后重试" : "分集资料暂不可用，可重新进入重试";
        return "暂无本集小结";
    }

    private void updateArtHint() {
        if (still != null || episode == null) return;
        if (lookedUp
                && !frameUnavailable
                && !onScreen()
                && info.overview.isEmpty()
                && nextStillUrl(info, failedImages).isEmpty()
                && TvEpisodeStillFrame.sourceFor(site, episode, info.clipUrl, host.privateMode)
                        == null) frameUnavailable = true;
        String text;
        if (!requestedImage.isEmpty() || frameJob != null || !lookedUp) text = "加载画面…";
        else if (frameReadFailed || !failedImages.isEmpty()) text = "画面不可用";
        else text = "暂无剧照";
        if (!TextUtils.equals(placeholder.getText(), text)) placeholder.setText(text);
    }

    static boolean collapseMissingArt(
            boolean resolved,
            TvEpisodeMetadata metadata,
            boolean frameSourcesFinished,
            boolean imageRequestInFlight) {
        return resolved
                && metadata != null
                && metadata.overview.isEmpty()
                && frameSourcesFinished
                && !imageRequestInFlight;
    }

    static String numberLabel(
            String label, Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (scraped != null
                && !scraped.episodeTitle.isEmpty()
                && label.equals(scraped.cleanDisplayLabel + " · " + scraped.episodeTitle)) {
            return scraped.cleanDisplayLabel;
        }
        if (ep != null && ep.details != null && (scraped == null || scraped.episodeNumber <= 0)) {
            int episode = ep.details.optInt("episode_number", -1);
            int season = ep.details.optInt("season_number", -1);
            if (episode > 0 && episode <= 9999 && season >= -1 && season <= 999) {
                if (season == 0) return "特别篇 " + episode;
                return (season > 1 ? "第" + season + "季 · " : "") + "第" + episode + "集";
            }
        }
        return label;
    }

    private static final String ORDINAL = "([0-9]{1,4}|[零〇一二两三四五六七八九十百千]{1,7})";
    private static final java.util.regex.Pattern NUMBER_ONLY =
            java.util.regex.Pattern.compile(
                    "(?i)^(?:(?:第"
                            + ORDINAL
                            + "季|s([0-9]{1,3}))[·:：.-]?)?"
                            + "(?:第"
                            + ORDINAL
                            + "[集话話]|(?:episode|ep|e)?([0-9]{1,4}))$");

    private static int ordinal(String raw) {
        if (raw == null) return -1;
        if (raw.charAt(0) >= '0' && raw.charAt(0) <= '9') return Integer.parseInt(raw);
        return TvSeriesScraper.parseChineseNumeral(raw);
    }

    /** Match only a whole ordinal. A real title containing an episode number is retained. */
    private static int[] bareNumber(String text) {
        java.util.regex.Matcher found = NUMBER_ONLY.matcher(text.replaceAll("[\\s　]+", ""));
        if (!found.matches()) return null;
        int season = ordinal(found.group(1) != null ? found.group(1) : found.group(2));
        int episode = ordinal(found.group(3) != null ? found.group(3) : found.group(4));
        return episode > 0 ? new int[] {season, episode} : null;
    }

    static String distinctTitle(String label, String official) {
        String extra = official == null ? "" : official.trim();
        if (extra.isEmpty() || label.equals(extra)) return "";
        int[] number = bareNumber(label), other = bareNumber(extra);
        if (number != null && other != null) {
            boolean same = number[1] == other[1] && (other[0] == -1 || number[0] == other[0]);
            return same ? "" : extra;
        }
        return label.contains(extra) ? "" : extra;
    }

    static String episodeHeading(String label, String officialTitle) {
        String name = label == null ? "" : label.trim();
        String extra = distinctTitle(name, officialTitle);
        return name.isEmpty() ? extra : extra.isEmpty() ? name : name + " · " + extra;
    }

    /** Select a single picture. Extra URLs are fallback candidates only when a request fails. */
    static String nextStillUrl(TvEpisodeMetadata info, Set<String> failed) {
        String primary = info.stillUrl;
        if (!primary.isEmpty() && !failed.contains(primary)) return primary;
        Set<String> alternatives = new LinkedHashSet<>();
        for (String frame : info.frameUrls) {
            if (frame == null
                    || frame.isEmpty()
                    || frame.equals(primary)
                    || !alternatives.add(frame)) continue;
            if (!failed.contains(frame)) return frame;
            if (alternatives.size() == 2) break;
        }
        return "";
    }

    private void bindStill(int id) {
        if (!current(id) || still != null || !requestedImage.isEmpty() || frameJob != null) return;
        Bitmap cached = lastStill == null ? null : lastStill.get();
        if (cached == null) cached = TvWatchedEpisodeStill.get(host, site, video, line, episode);
        if (cached != null && !cached.isRecycled()) {
            showBitmap(cached);
            return;
        }
        String request =
                !lastImageUrl.isEmpty() && !failedImages.contains(lastImageUrl)
                        ? lastImageUrl
                        : nextStillUrl(info, failedImages);
        if (!request.isEmpty()) {
            requestedImage = request;
            imageTimeout = () -> imageResult(id, request, null);
            clock.postDelayed(imageTimeout, IMAGE_WAIT_MS);
            TvEpisodeFirstPaint.requested(this);
            ImageLoader.loadPosterBitmap(
                    host,
                    request,
                    360,
                    202,
                    ticket,
                    0,
                    stillOwner,
                    new ImageLoader.BitmapFallbackCallback() {
                        @Override
                        public void onBitmap(Bitmap bitmap) {
                            imageResult(id, request, bitmap);
                        }

                        @Override
                        public void onUnavailable() {
                            imageResult(id, request, null);
                        }
                    });
        } else if (!frameUnavailable && !waitingForFrameSlot && onScreen()) {
            long now = SystemClock.uptimeMillis();
            if (sourceFrameAfter == 0) sourceFrameAfter = now + 1200;
            if (!lookedUp && now < sourceFrameAfter) {
                waitingForFrameSlot = true;
                clock.postAtTime(retryFrame, sourceFrameAfter);
            } else requestFrame(id);
        }
    }

    private void imageResult(int id, String request, Bitmap bitmap) {
        if (id != epoch || !request.equals(requestedImage)) return;
        clock.removeCallbacks(imageTimeout);
        imageTimeout = null;
        requestedImage = "";
        if (!current(id)) return;
        if (bitmap != null && !bitmap.isRecycled()) {
            lastImageUrl = request;
            showBitmap(bitmap);
        } else {
            failedImages.add(request);
            retryFailuresAfter = SystemClock.uptimeMillis() + FAILURE_COOLDOWN_MS;
            ImageLoader.unbindBitmapTarget(host, stillOwner);
            bindStill(id);
            startLookup();
            updateArtHint();
        }
    }

    private void requestFrame(int id) {
        final TvEpisodeStillFrame job =
                TvEpisodeStillFrame.forEpisode(host, site, episode, info.clipUrl);
        if (job == null) {
            frameUnavailable = true;
            updateArtHint();
            return;
        }
        frameJob = job;
        try {
            frameTask =
                    FRAMES.submit(
                            () -> {
                                final Bitmap frame = job.read();
                                clock.post(
                                        () -> {
                                            if (id != epoch || job != frameJob) return;
                                            frameTask = null;
                                            frameJob = null;
                                            if (!current(id) || !onScreen()) return;
                                            if (frame == null || frame.isRecycled()) {
                                                frameUnavailable = true;
                                                frameReadFailed = true;
                                                updateArtHint();
                                                retryFailuresAfter =
                                                        SystemClock.uptimeMillis()
                                                                + FAILURE_COOLDOWN_MS;
                                            } else {
                                                lastImageUrl = "";
                                                showBitmap(frame);
                                            }
                                        });
                            });
            TvEpisodeFirstPaint.requested(this);
        } catch (RejectedExecutionException full) {
            job.cancel();
            frameJob = null;
            waitingForFrameSlot = true;
            clock.postDelayed(retryFrame, 350);
        }
    }

    private void showBitmap(Bitmap image) {
        still = image;
        if (image == null) art.setImageDrawable(null);
        else {
            lastStill = new WeakReference<>(image);
            art.setImageBitmap(image);
        }
        placeholder.setVisibility(image == null ? VISIBLE : GONE);
    }

    private void dropResources() {
        ++epoch;
        loadingArtwork = false;
        clock.removeCallbacksAndMessages(null);
        retryMetadataPosted = false;
        waitingForLookupSlot = false;
        waitingForFrameSlot = false;
        imageTimeout = null;
        requestedImage = "";
        if (lookup != null) {
            metadataAttempts = Math.max(0, metadataAttempts - 1);
            lookup.cancel(true);
            if (lookup instanceof Runnable) LOOKUPS.remove((Runnable) lookup);
            lookup = null;
        }
        cancelFrame();
        ImageLoader.unbindBitmapTarget(host, stillOwner);
        showBitmap(null);
    }

    private void cancelFrame() {
        if (frameJob != null) {
            frameJob.cancel();
            frameJob = null;
        }
        if (frameTask != null) {
            frameTask.cancel(true);
            if (frameTask instanceof Runnable) FRAMES.remove((Runnable) frameTask);
            frameTask = null;
        }
    }

    @Override
    protected void onFocusChanged(boolean focus, int direction, Rect previous) {
        super.onFocusChanged(focus, direction, previous);
        if (host != null && art != null) applyStyle(focus);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        View root = getRootView();
        viewport = VIEWPORTS.get(root);
        if (viewport == null) {
            viewport = new Viewport(root);
            VIEWPORTS.put(root, viewport);
        }
        viewport.cards.add(this);
        viewport.schedule();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (viewport != null) {
            viewport.remove(this);
            viewport = null;
        }
        dropResources();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (viewport == null) return;
        if (focus) viewport.schedule();
        else if (loadingArtwork) dropResources();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (viewport == null) return;
        if (visibility == VISIBLE) viewport.schedule();
        else if (loadingArtwork) dropResources();
    }
}
