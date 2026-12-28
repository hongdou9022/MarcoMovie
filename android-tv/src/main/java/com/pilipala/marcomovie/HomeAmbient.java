package com.pilipala.marcomovie;

import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

/**
 * Dynamic, luminous ambient aurora field for TV and Home backdrops.
 *
 * <p>Supports vivid poster-driven adaptive glow ({@link Prefs#BG_MODE_ADAPTIVE}) and user-selected
 * Apple TV living-room soft gradient themes / custom dual-tone hues ({@link
 * Prefs#BG_MODE_GRADIENT}). Three overlapping soft radial light pools breathe and drift smoothly
 * across the screen and morph colors in place as focus moves across covers.
 */
final class HomeAmbient extends View {
    static final int PRESET_CUSTOM = 6;

    static final String[] PRESET_NAMES = {"极光青翠", "暮色流光", "深海晨雾", "暖金影院", "星云紫夜", "冰川银雾"};
    static final String[] PRESET_SUBTITLES = {
        "翡翠湖光与晴空柔雾", "鸢尾紫霞与玫瑰晚风", "冰川海湾与蔚蓝天际", "胡桃木暖灯与胶片琥珀", "深空星尘与极夜紫罗兰", "通透银灰与克制微光"
    };
    static final int[] PRESET_LEFT = {
        0xff0ea88d, 0xff7c4dff, 0xff1685d8, 0xffc87d20, 0xff813cf0, 0xff4f7396
    };
    static final int[] PRESET_RIGHT = {
        0xff2474d6, 0xffd13d82, 0xff0fa6b5, 0xffb83b42, 0xff1b85cf, 0xff35689c
    };

    private static final float ORB_UNIT = 100f;
    static final float MORPH_SECONDS = 0.45f;
    private static final int TV_CACHE_W = 320;
    private static final int TV_CACHE_H = 180;

    /** Toggle preserving the original synchronous TV texture fallback path for A/B rollback. */
    static volatile boolean asyncTvTextureEnabled = true;

    private static final java.util.concurrent.ThreadPoolExecutor TV_FIELD_POOL =
            createTvFieldPool();

    private static java.util.concurrent.ThreadPoolExecutor createTvFieldPool() {
        java.util.concurrent.ThreadPoolExecutor pool =
                new java.util.concurrent.ThreadPoolExecutor(
                        1,
                        1,
                        20L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t =
                                    new Thread(
                                            () -> {
                                                try {
                                                    android.os.Process.setThreadPriority(
                                                            android.os.Process
                                                                    .THREAD_PRIORITY_BACKGROUND);
                                                } catch (Throwable ignored) {
                                                }
                                                r.run();
                                            },
                                            "tv-ambient-field");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Pure-JVM coordinator for bounded single-in-flight + single-latest-pending async rendering. */
    static final class AsyncRenderGate {
        int latestSerial;
        boolean inFlight;
        int inFlightSerial;
        int inFlightFirst;
        int inFlightSecond;
        float inFlightStrength;
        boolean hasPending;
        int pendingSerial;
        int pendingFirst;
        int pendingSecond;
        float pendingStrength;

        synchronized int request(int first, int second, float rawStrength) {
            int serial = ++latestSerial;
            if (inFlight) {
                hasPending = true;
                pendingSerial = serial;
                pendingFirst = first;
                pendingSecond = second;
                pendingStrength = rawStrength;
                return -serial; // coalesced into latest pending slot
            }
            inFlight = true;
            inFlightSerial = serial;
            inFlightFirst = first;
            inFlightSecond = second;
            inFlightStrength = rawStrength;
            hasPending = false;
            return serial;
        }

        synchronized boolean isCurrent(int serial) {
            return serial == latestSerial;
        }

        synchronized boolean isTargetScheduled(int first, int second, float rawStrength) {
            if (hasPending) {
                return pendingSerial == latestSerial
                        && pendingFirst == first
                        && pendingSecond == second
                        && Math.abs(pendingStrength - rawStrength) < 0.0005f;
            }
            if (inFlight) {
                return inFlightSerial == latestSerial
                        && inFlightFirst == first
                        && inFlightSecond == second
                        && Math.abs(inFlightStrength - rawStrength) < 0.0005f;
            }
            return false;
        }

        synchronized int[] finishAndTakePending() {
            if (hasPending) {
                hasPending = false;
                inFlight = true;
                inFlightSerial = pendingSerial;
                inFlightFirst = pendingFirst;
                inFlightSecond = pendingSecond;
                inFlightStrength = pendingStrength;
                return new int[] {
                    pendingSerial,
                    pendingFirst,
                    pendingSecond,
                    Float.floatToRawIntBits(pendingStrength)
                };
            }
            inFlight = false;
            inFlightSerial = 0;
            return null;
        }

        synchronized void cancelAll() {
            latestSerial++;
            hasPending = false;
        }
    }

    /**
     * Pure-JVM tracker distinguishing requested target colors/strength from the texture actually
     * committed into {@code cachedCurrBitmap}, so a cancelled async render never leaves stale
     * colors stuck on screen.
     */
    static final class TvTextureSyncState {
        boolean hasCommitted;
        int committedLeft;
        int committedRight;
        float committedStrength;

        boolean matchesCommitted(int targetLeft, int targetRight, float targetStrength) {
            return hasCommitted
                    && committedLeft == targetLeft
                    && committedRight == targetRight
                    && Math.abs(committedStrength - targetStrength) < 0.0005f;
        }

        boolean needsRender(
                int targetLeft, int targetRight, float targetStrength, boolean dirtyFlag) {
            return dirtyFlag || !matchesCommitted(targetLeft, targetRight, targetStrength);
        }

        boolean shouldSkipTransition(
                int currentTargetLeft,
                int currentTargetRight,
                int nextLeft,
                int nextRight,
                float targetStrength,
                boolean dirtyFlag,
                AsyncRenderGate gate) {
            if (currentTargetLeft != nextLeft || currentTargetRight != nextRight) return false;
            if (!needsRender(nextLeft, nextRight, targetStrength, dirtyFlag)) return true;
            return gate != null && gate.isTargetScheduled(nextLeft, nextRight, targetStrength);
        }

        void markCommitted(int first, int second, float rawStrength) {
            hasCommitted = true;
            committedLeft = first;
            committedRight = second;
            committedStrength = rawStrength;
        }

        void invalidateCommitted() {
            hasCommitted = false;
        }
    }

    /**
     * Shared phase-locked frame pacer for full-screen TV backdrop animations (Hero artwork
     * crossfade + {@link HomeAmbient} color morph) on API &lt;= 28 hardware. Guarantees that two
     * independently started 30fps transitions coalesce onto the same VSYNC cadence rather than
     * interleaving 16.7ms apart into 60fps GPU queue stalls.
     */
    static final class TvBackdropFramePacer {
        static final long DEFAULT_MIN_INTERVAL_MS = 30L;
        static final long DEFAULT_COALESCE_WINDOW_MS = 6L;

        private final long minIntervalMs;
        private final long coalesceWindowMs;
        private long lastGrantedMs = Long.MIN_VALUE;

        TvBackdropFramePacer() {
            this(DEFAULT_MIN_INTERVAL_MS, DEFAULT_COALESCE_WINDOW_MS);
        }

        TvBackdropFramePacer(long minIntervalMs, long coalesceWindowMs) {
            this.minIntervalMs = Math.max(0L, minIntervalMs);
            this.coalesceWindowMs = Math.max(0L, coalesceWindowMs);
        }

        boolean canCoalesce(long nowMs) {
            if (lastGrantedMs == Long.MIN_VALUE) return false;
            long elapsed = nowMs - lastGrantedMs;
            return elapsed >= 0L && elapsed <= coalesceWindowMs;
        }

        boolean tryAcquire(long nowMs, boolean forceTerminal) {
            if (forceTerminal) {
                lastGrantedMs = nowMs;
                return true;
            }
            if (lastGrantedMs == Long.MIN_VALUE) {
                lastGrantedMs = nowMs;
                return true;
            }
            long elapsed = nowMs - lastGrantedMs;
            if (elapsed < 0L) {
                lastGrantedMs = nowMs;
                return true;
            }
            if (elapsed <= coalesceWindowMs) {
                return true;
            }
            if (elapsed >= minIntervalMs) {
                lastGrantedMs = nowMs;
                return true;
            }
            return false;
        }

        /**
         * Acquires a fresh paced frame slot without the 6ms same-VSYNC coalesce window. Async
         * {@code post()} callbacks (such as off-thread ambient field completion) run outside a
         * Choreographer traversal; coalescing within 6ms after Hero's {@code draw()} would
         * otherwise schedule a back-to-back 16.7ms frame while RenderThread is still uploading the
         * Hero backdrop texture.
         */
        boolean tryAcquireFresh(long nowMs) {
            if (lastGrantedMs == Long.MIN_VALUE) {
                lastGrantedMs = nowMs;
                return true;
            }
            long elapsed = nowMs - lastGrantedMs;
            if (elapsed < 0L || elapsed >= minIntervalMs) {
                lastGrantedMs = nowMs;
                return true;
            }
            return false;
        }

        void recordSubmission(long nowMs) {
            lastGrantedMs = nowMs;
        }

        void reset() {
            lastGrantedMs = Long.MIN_VALUE;
        }
    }

    final AsyncRenderGate tvRenderGate = new AsyncRenderGate();
    final TvTextureSyncState tvTextureState = new TvTextureSyncState();
    final TvBackdropFramePacer backdropFramePacer = new TvBackdropFramePacer();
    private final java.util.concurrent.atomic.AtomicInteger tvSampleSerial =
            new java.util.concurrent.atomic.AtomicInteger();
    private int tvTerminalWaitTicks = 0;
    private boolean stageNeedsFinalInvalidate = false;

    static boolean shouldDeferTerminalAmbientDraw(
            TvBackdropFramePacer pacer, long nowMs, int waitedTicks) {
        if (pacer == null || waitedTicks >= 2) return false;
        return !pacer.tryAcquire(nowMs, false);
    }

    boolean isMorphing() {
        return morphProgress < 1f || tvTerminalWaitTicks > 0;
    }

    final MainActivity a;
    final LruCache<String, int[]> colors = new LruCache<>(64);

    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb1Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb2Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orb3Paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cacheDrawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint cacheCrossfadePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dstRect = new RectF();
    private Bitmap cachedPrevBitmap;
    private Bitmap cachedCurrBitmap;
    private Bitmap cachedScratchA;
    private Bitmap cachedScratchB;
    private boolean cachedBitmapDirty = true;

    ImageView wanted;
    Runnable pending;

    // Target colors (public-package fields retained for compatibility)
    int left = 0xff1c6ea8, right = 0xff6e3da8;
    int applied;
    volatile float strength = 1f;
    volatile boolean adaptivePosterMode = true;
    int appearanceRevision;

    // Live morph & dynamic aurora state
    private int startLeft = left, startRight = right, startMid = deriveTertiary(left, right);
    private int targetMid = deriveTertiary(left, right);
    private int curLeft = left, curRight = right, curMid = targetMid;
    float morphProgress = 1f;
    private float phase = 0f;
    private float frameAccum = 0f;
    private boolean shadersDirty = true;
    private int lastBaseW = -1, lastBaseH = -1;
    boolean loopRunning;
    private boolean stagePaused, navigationPaused, hasDeferredColors;
    private int deferredLeft, deferredRight;
    private float scrollReveal = 1f;

    static float computeScrollReveal(int scrollY, int heroHeightPx) {
        if (heroHeightPx <= 0) return 1f;
        float start = heroHeightPx * 0.12f;
        float end = heroHeightPx * 0.82f;
        if (scrollY <= start) return 0.68f;
        if (scrollY >= end) return 1f;
        float t = (scrollY - start) / (end - start);
        float smooth = t * t * (3f - 2f * t);
        return 0.68f + 0.32f * smooth;
    }

    void followHeroColors(int first, int second) {
        wanted = null;
        tvSampleSerial.incrementAndGet();
        if (pending != null) {
            removeCallbacks(pending);
            pending = null;
        }
        if (!adaptivePosterMode) return;
        transition(first, second);
    }

    void clearDeferredColors() {
        hasDeferredColors = false;
    }

    void setScrollReveal(float reveal) {
        float clamped = Math.max(0f, Math.min(1f, reveal));
        if (Math.abs(clamped - scrollReveal) < 0.004f) return;
        scrollReveal = clamped;
        setAlpha(clamped);
    }

    private final MotionLoop.Step driftStep = this::advanceDrift;

    private boolean advanceDrift(float dt) {
        if (!shouldAnimate()) {
            if (a.reduced || strength <= 0.01f) {
                tvTerminalWaitTicks = 0;
                if (morphProgress >= 1f) {
                    cachedPrevBitmap = null;
                }
            }
            loopRunning = false;
            return false;
        }
        boolean tv = a.isTvDevice();
        boolean morphing = morphProgress < 1f;
        if (morphing) {
            morphProgress = Math.min(1f, morphProgress + dt / MORPH_SECONDS);
            float eased = cubicEaseOut(morphProgress);
            curLeft = mix(startLeft, left, eased);
            curRight = mix(startRight, right, eased);
            curMid = mix(startMid, targetMid, eased);
            if (!tv) {
                shadersDirty = true;
                if (morphProgress >= 1f && a.root != null) {
                    com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root);
                }
            } else if (morphProgress >= 1f && android.os.Build.VERSION.SDK_INT > 28) {
                cachedPrevBitmap = null;
            }
        }
        if (tv) {
            if (android.os.Build.VERSION.SDK_INT <= 28 && morphProgress < 1f) {
                tvTerminalWaitTicks = 0;
                frameAccum += dt;
                long nowMs = android.os.SystemClock.uptimeMillis();
                if ((frameAccum >= 0.032f || backdropFramePacer.canCoalesce(nowMs))
                        && backdropFramePacer.tryAcquire(nowMs, false)) {
                    frameAccum = 0f;
                    invalidate();
                }
                return true;
            }
            if (android.os.Build.VERSION.SDK_INT <= 28 && morphProgress >= 1f) {
                long nowMs = android.os.SystemClock.uptimeMillis();
                if (shouldDeferTerminalAmbientDraw(
                        backdropFramePacer, nowMs, tvTerminalWaitTicks)) {
                    tvTerminalWaitTicks++;
                    return true;
                }
                tvTerminalWaitTicks = 0;
                cachedPrevBitmap = null;
                backdropFramePacer.recordSubmission(nowMs);
            }
            frameAccum = 0f;
            invalidate();
            if (morphProgress >= 1f) {
                tvTerminalWaitTicks = 0;
                cachedPrevBitmap = null;
                loopRunning = false;
                return false;
            }
            return true;
        }
        phase += dt;
        if (phase > 6283.185f) phase -= 6283.185f;
        frameAccum += dt;
        float interval = morphing ? 0.016f : 0.032f;
        if (morphing || frameAccum >= interval) {
            frameAccum = 0f;
            invalidate();
        }
        return true;
    }

    HomeAmbient(MainActivity host) {
        super(host);
        a = host;
        setTag("home-ambient");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        applyFromPrefs(false);
    }

    static int effectiveBgMode(MainActivity host) {
        if (host == null || host.prefs == null) return Prefs.BG_MODE_ADAPTIVE;
        return Prefs.resolveTvBgMode(
                host.prefs.contains(Prefs.TV_BG_MODE),
                host.prefs.getInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_ADAPTIVE),
                host.prefs.getBoolean(Prefs.WALLPAPER_ENABLED, false),
                host.prefs.getBoolean(Prefs.HOME_AMBIENT, true));
    }

    /** Returns true when switching to {@code bgMode} should auto-close detail poster artwork. */
    static boolean shouldDisableDetailArtworkForBgMode(int bgMode) {
        return Prefs.clampBgMode(bgMode) == Prefs.BG_MODE_WALLPAPER;
    }

    /**
     * Writes unified TV background mode preferences; automatically turns off {@link
     * Prefs#TV_DETAIL_ARTWORK} whenever custom image wallpaper mode is activated so the custom
     * wallpaper displays cleanly across Home, Detail, Search, History, and Settings pages.
     */
    static void applyWallpaperModePrefs(android.content.SharedPreferences.Editor ed, int bgMode) {
        if (ed == null) return;
        int clamped = Prefs.clampBgMode(bgMode);
        boolean isWallpaper = clamped == Prefs.BG_MODE_WALLPAPER;
        ed.putInt(Prefs.TV_BG_MODE, clamped)
                .putBoolean(Prefs.WALLPAPER_ENABLED, isWallpaper)
                .putBoolean(
                        Prefs.HOME_AMBIENT,
                        clamped == Prefs.BG_MODE_ADAPTIVE || clamped == Prefs.BG_MODE_GRADIENT);
        if (shouldDisableDetailArtworkForBgMode(clamped)) {
            ed.putBoolean(Prefs.TV_DETAIL_ARTWORK, false);
        }
    }

    static boolean isTvWallpaperActive(MainActivity host) {
        if (host == null || !host.isTvDevice()) return false;
        if (effectiveBgMode(host) != Prefs.BG_MODE_WALLPAPER) return false;
        java.io.File f = new java.io.File(host.getFilesDir(), "wallpaper.jpg");
        return f.isFile() && f.length() > 0L;
    }

    static boolean shouldUseWallpaperOnDetail(
            boolean wallpaperActive, boolean detailArtworkEnabled) {
        return wallpaperActive && !detailArtworkEnabled;
    }

    static int[] activeGradientColors(MainActivity host) {
        if (host == null || host.prefs == null) {
            return new int[] {PRESET_LEFT[0], PRESET_RIGHT[0]};
        }
        int preset = Prefs.clampGlowPreset(host.prefs.getInt(Prefs.TV_GLOW_PRESET, 0));
        if (preset == PRESET_CUSTOM) {
            int l =
                    0xff000000
                            | Prefs.clampRgb24(
                                    host.prefs.getInt(
                                            Prefs.TV_GLOW_COLOR_LEFT, PRESET_LEFT[0] & 0xFFFFFF));
            int r =
                    0xff000000
                            | Prefs.clampRgb24(
                                    host.prefs.getInt(
                                            Prefs.TV_GLOW_COLOR_RIGHT, PRESET_RIGHT[0] & 0xFFFFFF));
            return new int[] {l, r};
        }
        int idx = Math.max(0, Math.min(PRESET_LEFT.length - 1, preset));
        return new int[] {PRESET_LEFT[idx], PRESET_RIGHT[idx]};
    }

    static String activeBackgroundSummary(MainActivity host) {
        int mode = effectiveBgMode(host);
        if (mode == Prefs.BG_MODE_WALLPAPER) return "自定义图片壁纸";
        if (mode == Prefs.BG_MODE_DARK) return "纯深色影院";
        if (mode == Prefs.BG_MODE_GRADIENT) {
            int preset =
                    host == null || host.prefs == null
                            ? 0
                            : Prefs.clampGlowPreset(host.prefs.getInt(Prefs.TV_GLOW_PRESET, 0));
            return preset == PRESET_CUSTOM
                    ? "动态柔光渐变 · 自定义双色"
                    : "动态柔光渐变 · " + PRESET_NAMES[Math.min(PRESET_NAMES.length - 1, preset)];
        }
        return "封面色调动态自适应柔光";
    }

    void applyFromPrefs(boolean animate) {
        int mode = effectiveBgMode(a);
        strength =
                a.isTvDevice()
                        ? Prefs.tvAmbientStrength(a.prefs.getInt(Prefs.TV_AMBIENT_PERCENT, 75))
                        : 1f;
        adaptivePosterMode = (mode == Prefs.BG_MODE_ADAPTIVE);
        if (mode == Prefs.BG_MODE_WALLPAPER || mode == Prefs.BG_MODE_DARK) {
            tvTerminalWaitTicks = 0;
            stageNeedsFinalInvalidate = false;
            cachedPrevBitmap = null;
            setVisibility(View.GONE);
            syncMotionLoop();
            return;
        }
        setVisibility(View.VISIBLE);
        if (mode == Prefs.BG_MODE_GRADIENT) {
            int[] pair = activeGradientColors(a);
            int c0 = softenAccentForGlow(pair[0]);
            int c1 = harmonizeSecondary(c0, softenAccentForGlow(pair[1]));
            if (animate) {
                transition(c0, c1);
            } else {
                snapColors(c0, c1);
            }
        } else {
            shadersDirty = true;
            cachedBitmapDirty = true;
            invalidate();
            if (wanted != null) posterReady(wanted);
        }
        syncMotionLoop();
        if (!a.isTvDevice() && a.root != null) {
            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root);
        }
    }

    void previewCustomColors(int leftColor, int rightColor) {
        adaptivePosterMode = false;
        setVisibility(View.VISIBLE);
        int c0 = softenAccentForGlow(leftColor);
        int c1 = harmonizeSecondary(c0, softenAccentForGlow(rightColor));
        transition(c0, c1);
        syncMotionLoop();
    }

    static int softenAccentForGlow(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.max(0.38f, Math.min(0.92f, hsv[1] * 1.12f));
        hsv[2] = Math.max(0.52f, Math.min(0.84f, hsv[2] * 1.15f));
        return Color.HSVToColor(hsv);
    }

    static int harmonizeSecondary(int primary, int secondary) {
        float[] h1 = new float[3];
        float[] h2 = new float[3];
        Color.colorToHSV(primary, h1);
        Color.colorToHSV(secondary, h2);
        float diff = Math.abs(h1[0] - h2[0]);
        if (diff > 180f) diff = 360f - diff;
        if (diff < 26f) {
            h2[0] = (h1[0] + 36f) % 360f;
            h2[1] = Math.max(0.46f, Math.min(0.92f, h2[1]));
            h2[2] = Math.max(0.54f, Math.min(0.82f, h1[2] * 0.94f));
            return Color.HSVToColor(h2);
        }
        return secondary;
    }

    static int deriveTertiary(int primary, int secondary) {
        int blended = mix(primary, secondary, 0.5f);
        float[] hsv = new float[3];
        Color.colorToHSV(blended, hsv);
        hsv[0] = (hsv[0] + 332f) % 360f;
        hsv[1] = Math.max(0.48f, Math.min(0.94f, hsv[1] * 1.08f));
        hsv[2] = Math.max(0.56f, Math.min(0.86f, hsv[2] * 1.04f));
        return Color.HSVToColor(hsv);
    }

    static long tvPosterFollowDelayMs(
            boolean colorCached, boolean afterSettle, boolean reducedMotion) {
        if (reducedMotion || afterSettle || colorCached) return 0L;
        return 24L;
    }

    static String resolvePosterColorCacheKey(Object tag, int bitmapIdentityHash) {
        if (tag instanceof String) {
            String trimmed = ((String) tag).trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return "bmp:" + bitmapIdentityHash;
    }

    void follow(ImageView image) {
        hasDeferredColors = false;
        if (wanted == image) return;
        wanted = image;
        if (adaptivePosterMode) posterReady(image, false);
    }

    void posterReady(ImageView image) {
        posterReady(image, false);
    }

    private void posterReady(final ImageView image, final boolean afterSettle) {
        if (navigationPaused || !adaptivePosterMode || image != wanted) return;
        if (pending != null) {
            removeCallbacks(pending);
            pending = null;
        }
        Bitmap instantBitmap = null;
        if (isAttachedToWindow() && image.getDrawable() instanceof BitmapDrawable) {
            Bitmap candidate = ((BitmapDrawable) image.getDrawable()).getBitmap();
            if (candidate != null && !candidate.isRecycled()) {
                instantBitmap = candidate;
            }
        }
        boolean colorCached = false;
        if (instantBitmap != null) {
            String instantKey =
                    resolvePosterColorCacheKey(
                            image.getTag(), System.identityHashCode(instantBitmap));
            colorCached = colors.get(instantKey) != null;
        }
        long delayMs =
                a.isTvDevice()
                        ? tvPosterFollowDelayMs(colorCached, afterSettle, a.reduced)
                        : (a.reduced || colorCached ? 0L : 40L);
        Runnable task =
                () -> {
                    pending = null;
                    if (navigationPaused
                            || stagePaused
                            || !adaptivePosterMode
                            || image != wanted
                            || !isAttachedToWindow()
                            || !(image.getDrawable() instanceof BitmapDrawable)) return;
                    final Bitmap bitmap = ((BitmapDrawable) image.getDrawable()).getBitmap();
                    if (bitmap == null || bitmap.isRecycled()) return;
                    final String key =
                            resolvePosterColorCacheKey(
                                    image.getTag(), System.identityHashCode(bitmap));
                    int[] cached = colors.get(key);
                    if (cached != null) {
                        transition(cached[0], cached[1]);
                        return;
                    }
                    if (a.reduced) {
                        int c0 = sample(bitmap, 0);
                        int c1 = harmonizeSecondary(c0, sample(bitmap, 1));
                        int[] target = new int[] {c0, c1};
                        colors.put(key, target);
                        transition(c0, c1);
                        return;
                    }
                    final int revision = appearanceRevision;
                    final int sampleToken = tvSampleSerial.incrementAndGet();
                    java.util.concurrent.Executor samplePool =
                            a.isTvDevice() ? TV_FIELD_POOL : a.artwork;
                    samplePool.execute(
                            () -> {
                                try {
                                    if (tvSampleSerial.get() != sampleToken || bitmap.isRecycled())
                                        return;
                                    final int c0 = sample(bitmap, 0);
                                    final int c1 = harmonizeSecondary(c0, sample(bitmap, 1));
                                    final int[] target = new int[] {c0, c1};
                                    colors.put(key, target);
                                    post(
                                            () -> {
                                                if (adaptivePosterMode
                                                        && tvSampleSerial.get() == sampleToken
                                                        && !navigationPaused
                                                        && !stagePaused
                                                        && image == wanted
                                                        && isAttachedToWindow()
                                                        && revision == appearanceRevision) {
                                                    transition(c0, c1);
                                                }
                                            });
                                } catch (Throwable ignored) {
                                }
                            });
                };
        if (delayMs <= 0L) {
            task.run();
        } else {
            pending = task;
            postDelayed(pending, delayMs);
        }
    }

    static int sample(Bitmap bitmap, int side) {
        double red = 0, green = 0, blue = 0, weight = 0;
        double paleRed = 0, paleGreen = 0, paleBlue = 0, paleWeight = 0;
        float[] hsv = new float[3];
        int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        for (int y = 0; y < 20; y++) {
            for (int x = 0; x < 12; x++) {
                int px = Math.min(bw - 1, (x * 2 + 1 + side * 24) * bw / 48);
                int py = Math.min(bh - 1, (y * 2 + 1) * bh / 40);
                int c = bitmap.getPixel(px, py);
                Color.colorToHSV(c, hsv);
                if (Color.alpha(c) < 128 || hsv[2] < 0.08f || hsv[2] > 0.96f) continue;
                if (hsv[1] < 0.14f && hsv[2] > 0.78f) {
                    double pw = 0.04;
                    paleRed += Color.red(c) * pw;
                    paleGreen += Color.green(c) * pw;
                    paleBlue += Color.blue(c) * pw;
                    paleWeight += pw;
                    continue;
                }
                double satBoost = hsv[1] * hsv[1] * 3.8;
                double midBright = Math.max(0.28, 1.0 - Math.abs(hsv[2] - 0.50) * 0.72);
                double w = (hsv[1] < 0.18f && hsv[2] > 0.72f ? 0.02 : 0.05) + satBoost * midBright;
                red += Color.red(c) * w;
                green += Color.green(c) * w;
                blue += Color.blue(c) * w;
                weight += w;
            }
        }
        if (weight == 0) {
            if (paleWeight > 0) {
                red = paleRed;
                green = paleGreen;
                blue = paleBlue;
                weight = paleWeight;
            } else {
                return side == 0 ? 0xff1f76b8 : 0xff7042b8;
            }
        }
        Color.colorToHSV(
                Color.rgb(
                        Math.min(255, (int) (red / weight)),
                        Math.min(255, (int) (green / weight)),
                        Math.min(255, (int) (blue / weight))),
                hsv);
        hsv[1] = Math.max(0.42f, Math.min(0.92f, hsv[1] * 1.28f));
        float maxV = hsv[1] < 0.48f ? 0.50f : 0.62f;
        hsv[2] = Math.max(0.38f, Math.min(maxV, 0.38f + hsv[2] * 0.28f));
        return Color.HSVToColor(hsv);
    }

    /**
     * Samples the dominant ambient color along the lower melting band (52%..96% height) of a
     * widescreen hero still so the full-screen {@link HomeAmbient} canvas seamlessly continues the
     * feathered bottom edge with unified hue continuity. Falls back cleanly to {@link
     * #sample(Bitmap, int)} if the lower band contains no usable chromatic pixels.
     */
    static int sampleHeroBottomEdge(Bitmap bitmap, int side) {
        int half = side == 0 ? 0 : 1;
        if (bitmap == null || bitmap.isRecycled()) {
            return half == 0 ? 0xff1f76b8 : 0xff7042b8;
        }
        int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        if (bw <= 0 || bh <= 0) {
            return half == 0 ? 0xff1f76b8 : 0xff7042b8;
        }
        try {
            double red = 0, green = 0, blue = 0, weight = 0;
            double paleRed = 0, paleGreen = 0, paleBlue = 0, paleWeight = 0;
            float[] hsv = new float[3];
            int yStart = Math.max(0, Math.min(bh - 1, Math.round(bh * 0.52f)));
            int yEnd = Math.max(yStart, Math.min(bh - 1, Math.round(bh * 0.96f)));
            int bandH = Math.max(1, yEnd - yStart);
            for (int y = 0; y < 12; y++) {
                int py = Math.min(bh - 1, yStart + (y * 2 + 1) * bandH / 24);
                for (int x = 0; x < 12; x++) {
                    int px = Math.min(bw - 1, (x * 2 + 1 + half * 24) * bw / 48);
                    int c = bitmap.getPixel(px, py);
                    Color.colorToHSV(c, hsv);
                    if (Color.alpha(c) < 128 || hsv[2] < 0.08f || hsv[2] > 0.96f) continue;
                    if (hsv[1] < 0.14f && hsv[2] > 0.78f) {
                        double pw = 0.04;
                        paleRed += Color.red(c) * pw;
                        paleGreen += Color.green(c) * pw;
                        paleBlue += Color.blue(c) * pw;
                        paleWeight += pw;
                        continue;
                    }
                    double satBoost = hsv[1] * hsv[1] * 3.8;
                    double midBright = Math.max(0.28, 1.0 - Math.abs(hsv[2] - 0.50) * 0.72);
                    double w =
                            (hsv[1] < 0.18f && hsv[2] > 0.72f ? 0.02 : 0.05) + satBoost * midBright;
                    red += Color.red(c) * w;
                    green += Color.green(c) * w;
                    blue += Color.blue(c) * w;
                    weight += w;
                }
            }
            if (weight == 0) {
                if (paleWeight > 0) {
                    red = paleRed;
                    green = paleGreen;
                    blue = paleBlue;
                    weight = paleWeight;
                } else {
                    return sample(bitmap, half);
                }
            }
            Color.colorToHSV(
                    Color.rgb(
                            Math.min(255, (int) (red / weight)),
                            Math.min(255, (int) (green / weight)),
                            Math.min(255, (int) (blue / weight))),
                    hsv);
            hsv[1] = Math.max(0.42f, Math.min(0.92f, hsv[1] * 1.28f));
            float maxV = hsv[1] < 0.48f ? 0.50f : 0.62f;
            hsv[2] = Math.max(0.38f, Math.min(maxV, 0.38f + hsv[2] * 0.28f));
            return Color.HSVToColor(hsv);
        } catch (Throwable ignored) {
            return half == 0 ? 0xff1f76b8 : 0xff7042b8;
        }
    }

    static int mix(int from, int to, float f) {
        float t = Math.max(0f, Math.min(1f, f));
        return Color.rgb(
                Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t),
                Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t),
                Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t));
    }

    private static float cubicEaseOut(float t) {
        float inv = 1f - Math.max(0f, Math.min(1f, t));
        return 1f - inv * inv * inv;
    }

    /** Called by the host when its persisted TV appearance setting changes. */
    void setStrength(float value) {
        float next = Math.max(0f, Math.min(1f, value));
        if (strength == next) return;
        strength = next;
        if (strength <= 0.01f) {
            tvTerminalWaitTicks = 0;
            cachedPrevBitmap = null;
        }
        appearanceRevision++;
        shadersDirty = true;
        cachedBitmapDirty = true;
        invalidate();
        syncMotionLoop();
        if (!a.isTvDevice() && a.root != null) {
            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root);
        }
        if (adaptivePosterMode && wanted != null) posterReady(wanted);
    }

    private void snapColors(int first, int second) {
        left = first;
        right = second;
        targetMid = deriveTertiary(first, second);
        startLeft = curLeft = left;
        startRight = curRight = right;
        startMid = curMid = targetMid;
        morphProgress = 1f;
        tvTerminalWaitTicks = 0;
        stageNeedsFinalInvalidate = false;
        shadersDirty = true;
        cachedBitmapDirty = true;
        cachedPrevBitmap = null;
        invalidate();
    }

    void transition(int first, int second) {
        if (navigationPaused || stagePaused) {
            deferredLeft = first;
            deferredRight = second;
            hasDeferredColors = true;
            return;
        }
        if (a.isTvDevice()) {
            if (tvTextureState.shouldSkipTransition(
                    left,
                    right,
                    first,
                    second,
                    strength,
                    cachedBitmapDirty,
                    asyncTvTextureEnabled && !a.reduced ? tvRenderGate : null)) {
                if (a.reduced && (morphProgress < 1f || tvTerminalWaitTicks > 0)) {
                    snapColors(first, second);
                    syncMotionLoop();
                }
                return;
            }
        } else if (left == first && right == second) {
            if (a.reduced && (morphProgress < 1f || tvTerminalWaitTicks > 0)) {
                snapColors(first, second);
                syncMotionLoop();
            }
            return;
        }
        applied++;
        startLeft = curLeft;
        startRight = curRight;
        startMid = curMid;
        left = first;
        right = second;
        targetMid = deriveTertiary(first, second);
        if (a.reduced) {
            tvRenderGate.cancelAll();
            snapColors(first, second);
            syncMotionLoop();
            if (!a.isTvDevice() && a.root != null) {
                com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root);
            }
            return;
        }
        if (a.isTvDevice()) {
            boolean hasCurrent = cachedCurrBitmap != null && !cachedCurrBitmap.isRecycled();
            if (asyncTvTextureEnabled && hasCurrent && isAttachedToWindow() && !stagePaused) {
                enqueueAsyncTvFieldRender(left, right, strength);
                return;
            }
            tvRenderGate.cancelAll();
            cachedPrevBitmap = cachedCurrBitmap;
            cachedCurrBitmap = renderCachedField(left, right);
        }
        tvTerminalWaitTicks = 0;
        stageNeedsFinalInvalidate = false;
        morphProgress = 0f;
        syncMotionLoop();
        invalidate();
    }

    private void enqueueAsyncTvFieldRender(
            final int first, final int second, final float rawStrength) {
        int token = tvRenderGate.request(first, second, rawStrength);
        if (token < 0) return; // coalesced into single pending slot
        dispatchAsyncTvFieldRender(token, first, second, rawStrength);
    }

    private void dispatchAsyncTvFieldRender(
            final int serial, final int first, final int second, final float rawStrength) {
        try {
            TV_FIELD_POOL.execute(
                    () -> {
                        Bitmap rendered = null;
                        try {
                            if (tvRenderGate.isCurrent(serial) && !a.isFinishing()) {
                                Bitmap exclusive =
                                        Bitmap.createBitmap(
                                                TV_CACHE_W, TV_CACHE_H, Bitmap.Config.ARGB_8888);
                                renderFieldIntoBitmap(exclusive, first, second, rawStrength);
                                rendered = exclusive;
                            }
                        } catch (Throwable ignored) {
                            if (rendered != null && !rendered.isRecycled()) rendered.recycle();
                            rendered = null;
                        }
                        final Bitmap ready = rendered;
                        final int[] nextPending = tvRenderGate.finishAndTakePending();
                        if (nextPending != null) {
                            dispatchAsyncTvFieldRender(
                                    nextPending[0],
                                    nextPending[1],
                                    nextPending[2],
                                    Float.intBitsToFloat(nextPending[3]));
                        }
                        a.ui.post(
                                () -> {
                                    if (ready == null || ready.isRecycled()) return;
                                    if (!tvRenderGate.isCurrent(serial)
                                            || !isAttachedToWindow()
                                            || a.isFinishing()
                                            || a.reduced
                                            || navigationPaused
                                            || stagePaused
                                            || getVisibility() != View.VISIBLE) {
                                        ready.recycle();
                                        return;
                                    }
                                    cachedPrevBitmap = cachedCurrBitmap;
                                    cachedCurrBitmap = ready;
                                    tvTextureState.markCommitted(first, second, rawStrength);
                                    cachedBitmapDirty = false;
                                    tvTerminalWaitTicks = 0;
                                    stageNeedsFinalInvalidate = false;
                                    morphProgress = 0f;
                                    syncMotionLoop();
                                    if (android.os.Build.VERSION.SDK_INT > 28
                                            || backdropFramePacer.tryAcquireFresh(
                                                    android.os.SystemClock.uptimeMillis())) {
                                        invalidate();
                                    }
                                });
                    });
        } catch (Throwable rejected) {
            tvRenderGate.finishAndTakePending();
        }
    }

    void trimMemory(int level) {
        tvRenderGate.cancelAll();
        if (morphProgress < 1f || tvTerminalWaitTicks > 0) {
            morphProgress = 1f;
            tvTerminalWaitTicks = 0;
            curLeft = left;
            curRight = right;
            curMid = targetMid;
            if (stagePaused) {
                stageNeedsFinalInvalidate = true;
            }
        }
        cachedPrevBitmap = null;
        if (stagePaused && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            cachedCurrBitmap = null;
            cachedBitmapDirty = true;
            tvTextureState.invalidateCommitted();
        }
        syncMotionLoop();
    }

    private Bitmap acquireTvScratchBitmap() {
        if (cachedScratchA == null || cachedScratchA.isRecycled()) {
            cachedScratchA = Bitmap.createBitmap(TV_CACHE_W, TV_CACHE_H, Bitmap.Config.ARGB_8888);
            return cachedScratchA;
        }
        if (cachedCurrBitmap == cachedScratchA) {
            if (cachedScratchB == null || cachedScratchB.isRecycled()) {
                cachedScratchB =
                        Bitmap.createBitmap(TV_CACHE_W, TV_CACHE_H, Bitmap.Config.ARGB_8888);
            }
            return cachedScratchB;
        }
        return cachedScratchA;
    }

    private Bitmap renderCachedField(int first, int second) {
        Bitmap b;
        try {
            b = acquireTvScratchBitmap();
        } catch (Throwable ignored) {
            tvTextureState.invalidateCommitted();
            return null;
        }
        float targetStrength = strength;
        renderFieldIntoBitmap(b, first, second, targetStrength);
        tvTextureState.markCommitted(first, second, targetStrength);
        cachedBitmapDirty = false;
        return b;
    }

    private static float effectiveStrengthFor(float rawStrength) {
        if (rawStrength <= 0.005f) return 0f;
        return Math.min(1f, (float) Math.pow(rawStrength, 0.72));
    }

    private static void renderFieldIntoBitmap(Bitmap b, int first, int second, float rawStrength) {
        float eff = effectiveStrengthFor(rawStrength);
        int mid = deriveTertiary(first, second);
        b.eraseColor(0xff0b0e16);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(
                new LinearGradient(
                        0,
                        0,
                        TV_CACHE_W,
                        TV_CACHE_H,
                        mix(0xff0d111a, first, eff * 0.56f),
                        mix(0xff080b12, second, eff * 0.44f),
                        Shader.TileMode.CLAMP));
        c.drawRect(0, 0, TV_CACHE_W, TV_CACHE_H, p);
        if (rawStrength > 0.005f) {
            p.setShader(makeOrbShader(first, eff, 242, 152, 54));
            drawOrb(
                    c,
                    TV_CACHE_W * 0.24f,
                    TV_CACHE_H * 0.22f,
                    TV_CACHE_W * 0.68f,
                    TV_CACHE_H * 0.86f,
                    p);
            p.setShader(makeOrbShader(second, eff, 234, 144, 50));
            drawOrb(
                    c,
                    TV_CACHE_W * 0.78f,
                    TV_CACHE_H * 0.46f,
                    TV_CACHE_W * 0.66f,
                    TV_CACHE_H * 0.84f,
                    p);
            p.setShader(makeOrbShader(mid, eff, 200, 110, 34));
            drawOrb(
                    c,
                    TV_CACHE_W * 0.46f,
                    TV_CACHE_H * 0.84f,
                    TV_CACHE_W * 0.60f,
                    TV_CACHE_H * 0.74f,
                    p);
        }
        // Bake subtle cinema depth vignette directly into the cached TV texture so we avoid
        // stacking a separate 1080p homeGradient() overdraw layer on Android TV.
        p.setShader(
                new LinearGradient(
                        0,
                        0,
                        0,
                        TV_CACHE_H,
                        new int[] {0x28090c14, 0x0c090c14, 0x48090c14},
                        new float[] {0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP));
        c.drawRect(0, 0, TV_CACHE_W, TV_CACHE_H, p);
    }

    private float effectiveStrength() {
        if (strength <= 0.005f) return 0f;
        return Math.min(1f, (float) Math.pow(strength, 0.72));
    }

    private void rebuildShaders(int w, int h) {
        float eff = effectiveStrength();
        int baseTop = mix(0xff0d111a, curLeft, eff * 0.56f);
        int baseBottom = mix(0xff080b12, curRight, eff * 0.44f);
        basePaint.setShader(
                new LinearGradient(0, 0, w, h, baseTop, baseBottom, Shader.TileMode.CLAMP));

        orb1Paint.setShader(makeOrbShader(curLeft, eff, 242, 152, 54));
        orb2Paint.setShader(makeOrbShader(curRight, eff, 234, 144, 50));
        orb3Paint.setShader(makeOrbShader(curMid, eff, 200, 110, 34));

        lastBaseW = w;
        lastBaseH = h;
        shadersDirty = false;
    }

    private static RadialGradient makeOrbShader(
            int color, float eff, int coreAlpha, int midAlpha, int outerAlpha) {
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        return new RadialGradient(
                0f,
                0f,
                ORB_UNIT,
                new int[] {
                    Color.argb(Math.min(255, Math.round(coreAlpha * eff)), r, g, b),
                    Color.argb(Math.min(255, Math.round(midAlpha * eff)), r, g, b),
                    Color.argb(Math.min(255, Math.round(outerAlpha * eff)), r, g, b),
                    0x00000000
                },
                new float[] {0f, 0.38f, 0.72f, 1f},
                Shader.TileMode.CLAMP);
    }

    /** Static snapshot helper for callers/tests requesting a rendered field preview. */
    Bitmap field(int first, int second) {
        int w = 240, h = 135;
        float eff = effectiveStrength();
        int mid = deriveTertiary(first, second);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(
                new LinearGradient(
                        0,
                        0,
                        w,
                        h,
                        mix(0xff0d111a, first, eff * 0.56f),
                        mix(0xff080b12, second, eff * 0.44f),
                        Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);

        p.setShader(makeOrbShader(first, eff, 242, 152, 54));
        drawOrb(c, w * 0.24f, h * 0.22f, w * 0.68f, h * 0.84f, p);
        p.setShader(makeOrbShader(second, eff, 234, 144, 50));
        drawOrb(c, w * 0.78f, h * 0.46f, w * 0.66f, h * 0.82f, p);
        p.setShader(makeOrbShader(mid, eff, 200, 110, 34));
        drawOrb(c, w * 0.46f, h * 0.84f, w * 0.60f, h * 0.74f, p);
        return b;
    }

    private static void drawOrb(Canvas c, float cx, float cy, float rx, float ry, Paint paint) {
        c.save();
        c.translate(cx, cy);
        c.scale(rx / ORB_UNIT, ry / ORB_UNIT);
        c.drawRect(-ORB_UNIT, -ORB_UNIT, ORB_UNIT, ORB_UNIT, paint);
        c.restore();
    }

    private boolean shouldAnimate() {
        if (navigationPaused
                || stagePaused
                || !isAttachedToWindow()
                || getVisibility() != View.VISIBLE
                || getWindowVisibility() != View.VISIBLE
                || a.reduced
                || strength <= 0.01f) {
            return false;
        }
        // On Android TV, only animate during active color transitions or while a deferred
        // terminal draw is waiting for the next aligned VSYNC; stay completely idle otherwise.
        if (a.isTvDevice()) {
            return morphProgress < 1f || tvTerminalWaitTicks > 0;
        }
        return true;
    }

    void setNavigationPaused(boolean paused) {
        if (navigationPaused == paused) return;
        navigationPaused = paused;
        if (paused) {
            tvSampleSerial.incrementAndGet();
            tvRenderGate.cancelAll();
            if (pending != null) removeCallbacks(pending);
            pending = null;
            // The TV renderer now draws a single existing texture instead of compositing two.
            if (morphProgress < 1f || tvTerminalWaitTicks > 0 || cachedPrevBitmap != null) {
                morphProgress = 1f;
                tvTerminalWaitTicks = 0;
                stageNeedsFinalInvalidate = false;
                curLeft = left;
                curRight = right;
                curMid = targetMid;
                cachedPrevBitmap = null;
                invalidate();
            }
        } else if (!stagePaused && isAttachedToWindow()) {
            boolean deferred = hasDeferredColors;
            hasDeferredColors = false;
            if (wanted != null) posterReady(wanted, true);
            else if (deferred) transition(deferredLeft, deferredRight);
            else syncTvTextureIfStale();
        }
        syncMotionLoop();
    }

    /**
     * Pauses/resumes ambient animation when Home is occluded behind a retained fullscreen TV stage
     * sibling without toggling {@code View.INVISIBLE} (avoiding full-tree Drawable invalidation).
     */
    void setStagePaused(boolean paused) {
        if (stagePaused == paused) return;
        stagePaused = paused;
        if (paused) {
            tvSampleSerial.incrementAndGet();
            tvRenderGate.cancelAll();
            if (pending != null) {
                removeCallbacks(pending);
                pending = null;
            }
            if (morphProgress < 1f || tvTerminalWaitTicks > 0 || cachedPrevBitmap != null) {
                morphProgress = 1f;
                tvTerminalWaitTicks = 0;
                curLeft = left;
                curRight = right;
                curMid = targetMid;
                cachedPrevBitmap = null;
                stageNeedsFinalInvalidate = true;
            }
        } else if (!navigationPaused && isAttachedToWindow()) {
            boolean deferred = hasDeferredColors;
            hasDeferredColors = false;
            boolean needFinalDraw = stageNeedsFinalInvalidate;
            stageNeedsFinalInvalidate = false;
            if (wanted != null) posterReady(wanted);
            else if (deferred) transition(deferredLeft, deferredRight);
            else syncTvTextureIfStale();
            if (needFinalDraw && morphProgress >= 1f && tvTerminalWaitTicks == 0) {
                invalidate();
            }
        }
        syncMotionLoop();
    }

    private void syncTvTextureIfStale() {
        if (!a.isTvDevice()
                || navigationPaused
                || stagePaused
                || !isAttachedToWindow()
                || getVisibility() != View.VISIBLE) {
            return;
        }
        if (!tvTextureState.needsRender(left, right, strength, cachedBitmapDirty)) return;
        if (a.reduced) {
            tvRenderGate.cancelAll();
            tvTerminalWaitTicks = 0;
            stageNeedsFinalInvalidate = false;
            cachedBitmapDirty = true;
            cachedPrevBitmap = null;
            invalidate();
            return;
        }
        boolean hasCurrent = cachedCurrBitmap != null && !cachedCurrBitmap.isRecycled();
        if (asyncTvTextureEnabled && hasCurrent) {
            if (!tvRenderGate.isTargetScheduled(left, right, strength)) {
                enqueueAsyncTvFieldRender(left, right, strength);
            }
            return;
        }
        tvRenderGate.cancelAll();
        cachedPrevBitmap = cachedCurrBitmap;
        cachedCurrBitmap = renderCachedField(left, right);
        tvTerminalWaitTicks = 0;
        stageNeedsFinalInvalidate = false;
        morphProgress = 0f;
        syncMotionLoop();
        invalidate();
    }

    private void syncMotionLoop() {
        if (shouldAnimate()) {
            if (!loopRunning) {
                loopRunning = true;
                frameAccum = 0f;
                MotionLoop.add(driftStep);
            }
        } else if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(driftStep);
        }
    }

    @Override
    public boolean isOpaque() {
        if (a != null
                && a.isTvDevice()
                && getVisibility() == View.VISIBLE
                && getAlpha() >= 0.999f
                && cachedCurrBitmap != null
                && !cachedCurrBitmap.isRecycled()) {
            return true;
        }
        return super.isOpaque();
    }

    @Override
    public boolean hasOverlappingRendering() {
        if (a != null && a.isTvDevice()) {
            return morphProgress < 1f && cachedPrevBitmap != null && !cachedPrevBitmap.isRecycled();
        }
        return super.hasOverlappingRendering();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (a.isTvDevice()) {
            if (cachedCurrBitmap == null || cachedCurrBitmap.isRecycled()) {
                tvTextureState.invalidateCommitted();
                cachedCurrBitmap = renderCachedField(left, right);
            } else if (tvTextureState.needsRender(left, right, strength, cachedBitmapDirty)) {
                if (!navigationPaused && !stagePaused) {
                    if (asyncTvTextureEnabled && isAttachedToWindow() && !a.reduced) {
                        if (!tvRenderGate.isTargetScheduled(left, right, strength)) {
                            enqueueAsyncTvFieldRender(left, right, strength);
                        }
                    } else {
                        cachedCurrBitmap = renderCachedField(left, right);
                    }
                }
            }
            if (cachedCurrBitmap == null || cachedCurrBitmap.isRecycled()) {
                c.drawColor(0xff0b0e16);
                return;
            }
            dstRect.set(0, 0, w, h);
            if (morphProgress < 1f && cachedPrevBitmap != null && !cachedPrevBitmap.isRecycled()) {
                if (android.os.Build.VERSION.SDK_INT <= 28) {
                    backdropFramePacer.recordSubmission(android.os.SystemClock.uptimeMillis());
                }
                c.drawBitmap(cachedPrevBitmap, null, dstRect, cacheDrawPaint);
                cacheCrossfadePaint.setAlpha(
                        Math.max(0, Math.min(255, Math.round(cubicEaseOut(morphProgress) * 255f))));
                c.drawBitmap(cachedCurrBitmap, null, dstRect, cacheCrossfadePaint);
            } else {
                if (tvTerminalWaitTicks > 0) {
                    tvTerminalWaitTicks = 0;
                    cachedPrevBitmap = null;
                    if (android.os.Build.VERSION.SDK_INT <= 28) {
                        backdropFramePacer.recordSubmission(android.os.SystemClock.uptimeMillis());
                    }
                }
                c.drawBitmap(cachedCurrBitmap, null, dstRect, cacheDrawPaint);
            }
            return;
        }
        if (shadersDirty || w != lastBaseW || h != lastBaseH) {
            rebuildShaders(w, h);
        }
        c.drawRect(0, 0, w, h, basePaint);
        if (strength <= 0.005f) return;

        float t = a.reduced ? 0f : phase;

        // Orb 1: Dominant upper-left ↔ top-center luminous pool
        float cx1 = w * (0.24f + 0.16f * (float) Math.sin(t * 0.52));
        float cy1 = h * (0.22f + 0.15f * (float) Math.cos(t * 0.41));
        float rx1 = w * (0.68f + 0.09f * (float) Math.sin(t * 0.63));
        float ry1 = h * (0.86f + 0.10f * (float) Math.cos(t * 0.47));
        drawOrb(c, cx1, cy1, rx1, ry1, orb1Paint);

        // Orb 2: Vivid secondary right ↔ lower-right pool
        float cx2 = w * (0.78f + 0.15f * (float) Math.cos(t * 0.46 + 1.3));
        float cy2 = h * (0.46f + 0.18f * (float) Math.sin(t * 0.37 + 0.7));
        float rx2 = w * (0.66f + 0.10f * (float) Math.cos(t * 0.54));
        float ry2 = h * (0.84f + 0.11f * (float) Math.sin(t * 0.42 + 0.4));
        drawOrb(c, cx2, cy2, rx2, ry2, orb2Paint);

        // Orb 3: Harmonic flowing lower highlight
        float cx3 = w * (0.46f + 0.22f * (float) Math.sin(t * 0.34 + 2.4));
        float cy3 = h * (0.84f + 0.13f * (float) Math.cos(t * 0.49 + 1.1));
        float rx3 = w * (0.60f + 0.09f * (float) Math.sin(t * 0.44 + 0.5));
        float ry3 = h * (0.74f + 0.10f * (float) Math.cos(t * 0.38));
        drawOrb(c, cx3, cy3, rx3, ry3, orb3Paint);
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        syncMotionLoop();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncMotionLoop();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncMotionLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        tvSampleSerial.incrementAndGet();
        tvRenderGate.cancelAll();
        if (pending != null) removeCallbacks(pending);
        pending = null;
        if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(driftStep);
        }
        tvTerminalWaitTicks = 0;
        stageNeedsFinalInvalidate = false;
        cachedPrevBitmap = null;
        cachedCurrBitmap = null;
        cachedBitmapDirty = true;
        tvTextureState.invalidateCommitted();
        backdropFramePacer.reset();
        wanted = null;
        super.onDetachedFromWindow();
    }
}
