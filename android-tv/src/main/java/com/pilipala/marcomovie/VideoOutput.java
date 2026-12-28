package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.FrameLayout;

/** SurfaceView preserves the decoder's HDR output; TextureView remains an explicit fallback. */
final class VideoOutput extends FrameLayout
        implements com.pilipala.glass.GlassworkSurface.FrameSource {
    interface Listener {
        void available(Surface surface);

        default void resized(int width, int height) {}

        void destroyed();
    }

    private Listener listener;
    private Surface current;
    private final TextureView texture;
    private SurfaceView surfaceView;
    private final boolean tvDevice;
    private volatile boolean hdrContent;
    private volatile boolean externalNativeRenderer;
    private Bitmap glassFrame;
    private boolean framePending, advancing;
    private long frameAt;
    private int frameGeneration;
    private final java.util.ArrayList<Runnable> frameWaiters = new java.util.ArrayList<>();
    private final Paint glassPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    static boolean detectTvContext(Context context) {
        if (context instanceof MainActivity) {
            return ((MainActivity) context).isTvDevice();
        }
        if (context == null) return false;
        try {
            UiModeManager ui = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
                return true;
            }
            return context.getPackageManager() != null
                    && context.getPackageManager().hasSystemFeature("android.software.leanback");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static final class DisplayModeSpec {
        final int modeId;
        final int width;
        final int height;
        final float refreshHz;

        DisplayModeSpec(int modeId, int width, int height, float refreshHz) {
            this.modeId = modeId;
            this.width = width;
            this.height = height;
            this.refreshHz = refreshHz;
        }
    }

    static final class DisplayResolutionProbe {
        final int activeWidth;
        final int activeHeight;
        final float activeRefreshHz;
        final int physicalWidth;
        final int physicalHeight;
        final int maxSupportedWidth;
        final int maxSupportedHeight;

        DisplayResolutionProbe(
                int activeWidth,
                int activeHeight,
                float activeRefreshHz,
                int physicalWidth,
                int physicalHeight,
                int maxSupportedWidth,
                int maxSupportedHeight) {
            this.activeWidth = activeWidth;
            this.activeHeight = activeHeight;
            this.activeRefreshHz = activeRefreshHz;
            this.physicalWidth = physicalWidth;
            this.physicalHeight = physicalHeight;
            this.maxSupportedWidth = maxSupportedWidth;
            this.maxSupportedHeight = maxSupportedHeight;
        }
    }

    private static final Object DISPLAY_MODE_LOCK = new Object();
    private static volatile java.lang.ref.WeakReference<Activity> appliedDisplayModeActivity;
    private static volatile int appliedPreferredDisplayModeId;
    private static volatile int recentlyClearedDisplayModeId;
    private static volatile long recentlyClearedDisplayModeAtMs;

    static Display primaryDisplay(Context context) {
        if (context == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= 17) {
                android.hardware.display.DisplayManager dm =
                        (android.hardware.display.DisplayManager)
                                context.getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) {
                    Display primary = dm.getDisplay(Display.DEFAULT_DISPLAY);
                    if (primary != null) return primary;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            return wm != null ? wm.getDefaultDisplay() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Parses vendor/system physical display size properties (e.g. {@code "3840x2160"}) used by
     * Android TV devices whose UI compositor runs at 1080p over a native 4K hardware video plane.
     */
    static int[] parseDisplaySizeProperty(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        int sep = trimmed.indexOf('x');
        if (sep < 0) sep = trimmed.indexOf('X');
        if (sep < 0) sep = trimmed.indexOf('×');
        if (sep <= 0 || sep >= trimmed.length() - 1) return null;
        try {
            int w = Integer.parseInt(trimmed.substring(0, sep).trim());
            int h = Integer.parseInt(trimmed.substring(sep + 1).trim());
            if (w >= 640 && h >= 360 && w <= 15360 && h <= 8640) {
                return new int[] {w, h};
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    private static String readSystemProperty(String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = sp.getMethod("get", String.class);
            Object val = get.invoke(null, key);
            return val instanceof String ? ((String) val).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int[] probeVendorPhysicalDisplaySize(Context context) {
        // Mirror Media3 Util.getCurrentDisplayModeSize: API 28+ TVs expose vendor.display-size;
        // pre-API 28 TVs populate sys.display-size (avoid persist.* properties that can stay stale
        // after HDMI sink changes).
        String[] props =
                Build.VERSION.SDK_INT >= 28
                        ? new String[] {"vendor.display-size", "sys.display-size"}
                        : new String[] {"sys.display-size", "vendor.display-size"};
        for (String prop : props) {
            int[] parsed = parseDisplaySizeProperty(readSystemProperty(prop));
            if (parsed != null) return parsed;
        }
        if (context != null) {
            try {
                if ("Sony".equalsIgnoreCase(Build.MANUFACTURER)
                        && Build.MODEL != null
                        && Build.MODEL.startsWith("BRAVIA")
                        && context.getPackageManager() != null
                        && context.getPackageManager()
                                .hasSystemFeature("com.sony.dtv.hardware.panel.qfhd")) {
                    return new int[] {3840, 2160};
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static DisplayResolutionProbe probeDisplayResolution(Context context) {
        Display display = primaryDisplay(context);
        int activeW = 0;
        int activeH = 0;
        float activeHz = 0f;
        int maxW = 0;
        int maxH = 0;
        if (display != null) {
            try {
                float r = display.getRefreshRate();
                if (Float.isFinite(r) && r > 1f) activeHz = r;
            } catch (Throwable ignored) {
            }
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    Display.Mode mode = display.getMode();
                    if (mode != null) {
                        activeW = mode.getPhysicalWidth();
                        activeH = mode.getPhysicalHeight();
                        float mr = mode.getRefreshRate();
                        if (Float.isFinite(mr) && mr > 1f) {
                            activeHz = mr;
                        }
                    }
                    Display.Mode[] supported = display.getSupportedModes();
                    if (supported != null) {
                        for (Display.Mode m : supported) {
                            if (m == null) continue;
                            int mw = m.getPhysicalWidth();
                            int mh = m.getPhysicalHeight();
                            if (mw <= 0 || mh <= 0) continue;
                            if (Math.max(mw, mh) > Math.max(maxW, maxH)
                                    || (Math.max(mw, mh) == Math.max(maxW, maxH)
                                            && (long) mw * mh > (long) maxW * maxH)) {
                                maxW = mw;
                                maxH = mh;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if ((activeW <= 0 || activeH <= 0) && Build.VERSION.SDK_INT >= 17) {
                try {
                    android.graphics.Point pt = new android.graphics.Point();
                    display.getRealSize(pt);
                    activeW = pt.x;
                    activeH = pt.y;
                } catch (Throwable ignored) {
                }
            }
        }
        int physW = activeW;
        int physH = activeH;
        // Only apply vendor/system physical panel override on single-resolution UI TVs (where
        // getSupportedModes() does not expose a higher switchable HDMI mode).
        if (detectTvContext(context)
                && Math.max(maxW, maxH) <= Math.max(activeW, activeH)
                && (display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY)) {
            int[] vendorSize = probeVendorPhysicalDisplaySize(context);
            if (vendorSize != null
                    && Math.max(vendorSize[0], vendorSize[1]) > Math.max(physW, physH)) {
                physW = vendorSize[0];
                physH = vendorSize[1];
            }
        }
        return new DisplayResolutionProbe(activeW, activeH, activeHz, physW, physH, maxW, maxH);
    }

    /**
     * Selects a higher-resolution {@link Display.Mode} id (e.g. {@code 3840x2160@60Hz}) when a TV
     * or Android TV box sits in a 1080p UI mode while exposing native 4K modes in {@code
     * Display.getSupportedModes()} and playing >1080p video.
     *
     * <p>Returns {@code 0} (no switch) when the active mode already meets the video resolution,
     * when the video is <= 1080p, when no higher-resolution mode exists (single-mode 1080p-UI TV),
     * or when the only higher-res mode would drop a >= 50Hz display below 50Hz for unknown or
     * high-FPS video.
     */
    static int selectPreferredDisplayModeId(
            DisplayModeSpec current,
            DisplayModeSpec[] supported,
            int videoWidth,
            int videoHeight,
            float videoFps) {
        if (current == null
                || supported == null
                || supported.length <= 1
                || videoWidth <= 0
                || videoHeight <= 0
                || current.width <= 0
                || current.height <= 0) {
            return 0;
        }
        int videoLong = Math.max(videoWidth, videoHeight);
        if (videoLong < 2400) return 0;
        int currentLong = Math.max(current.width, current.height);
        int targetLong = videoLong >= 7200 ? 7680 : (videoLong >= 3600 ? 3840 : 2560);
        if (currentLong >= targetLong) return 0;

        float safeCurrentHz =
                (Float.isFinite(current.refreshHz) && current.refreshHz > 1f)
                        ? current.refreshHz
                        : 0f;
        float safeVideoFps = (Float.isFinite(videoFps) && videoFps > 0.5f) ? videoFps : 0f;

        boolean hasHighHzUpgrade = false;
        for (DisplayModeSpec m : supported) {
            if (m == null
                    || m.modeId <= 0
                    || m.width <= 0
                    || m.height <= 0
                    || !Float.isFinite(m.refreshHz)
                    || m.refreshHz <= 1f) {
                continue;
            }
            if (Math.max(m.width, m.height) > currentLong && m.refreshHz >= 49.5f) {
                hasHighHzUpgrade = true;
                break;
            }
        }

        DisplayModeSpec best = null;
        boolean bestMeetsTarget = false;
        int bestLong = 0;
        float bestHzDiff = Float.MAX_VALUE;
        long bestArea = 0L;

        for (DisplayModeSpec m : supported) {
            if (m == null
                    || m.modeId <= 0
                    || m.width <= 0
                    || m.height <= 0
                    || !Float.isFinite(m.refreshHz)
                    || m.refreshHz <= 1f) {
                continue;
            }
            int candLong = Math.max(m.width, m.height);
            if (candLong <= currentLong) continue;
            if (hasHighHzUpgrade && m.refreshHz < 49.5f) continue;
            if (!hasHighHzUpgrade && m.refreshHz < 49.5f) {
                if (safeCurrentHz >= 49.5f && safeVideoFps <= 0.5f) continue;
                if (safeVideoFps > 0.5f && safeVideoFps > m.refreshHz + 0.6f) continue;
            }
            boolean meetsTarget = candLong >= targetLong;
            float hzDiff = safeCurrentHz > 1f ? Math.abs(m.refreshHz - safeCurrentHz) : 0f;
            long area = (long) m.width * (long) m.height;

            boolean better;
            if (best == null) {
                better = true;
            } else if (meetsTarget != bestMeetsTarget) {
                better = meetsTarget;
            } else if (meetsTarget && candLong != bestLong) {
                // Among modes meeting target resolution, prefer closest to target (4K over 8K).
                better = candLong < bestLong;
            } else if (!meetsTarget && candLong != bestLong) {
                // Below target, prefer highest available resolution.
                better = candLong > bestLong;
            } else if (Math.abs(hzDiff - bestHzDiff) > 0.05f) {
                // Keep refresh rate closest to current mode (e.g. 60Hz -> 60Hz before 59.94Hz).
                better = hzDiff < bestHzDiff;
            } else if (Math.abs(m.refreshHz - best.refreshHz) > 0.05f) {
                better = m.refreshHz > best.refreshHz;
            } else {
                better = area > bestArea;
            }
            if (better) {
                best = m;
                bestMeetsTarget = meetsTarget;
                bestLong = candLong;
                bestHzDiff = hzDiff;
                bestArea = area;
            }
        }
        return best != null && best.modeId != current.modeId ? best.modeId : 0;
    }

    static boolean shouldClearLowHzModeForVideo(
            int appliedModeId, float activeRefreshHz, float videoFps) {
        return appliedModeId != 0
                && Float.isFinite(activeRefreshHz)
                && activeRefreshHz > 1f
                && activeRefreshHz < 49.5f
                && Float.isFinite(videoFps)
                && videoFps > activeRefreshHz + 0.6f;
    }

    static void applyPreferredDisplayModeForVideo(
            Activity activity, int videoWidth, int videoHeight, float videoFps) {
        if (activity == null || Build.VERSION.SDK_INT < 23 || !detectTvContext(activity)) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper())
                    .post(
                            () ->
                                    applyPreferredDisplayModeForVideo(
                                            activity, videoWidth, videoHeight, videoFps));
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            Display display = primaryDisplay(activity);
            if (display == null) return;
            Display.Mode cur = display.getMode();
            Display.Mode[] rawModes = display.getSupportedModes();
            if (cur == null || rawModes == null || rawModes.length <= 1) return;
            DisplayModeSpec curSpec =
                    new DisplayModeSpec(
                            cur.getModeId(),
                            cur.getPhysicalWidth(),
                            cur.getPhysicalHeight(),
                            cur.getRefreshRate());
            DisplayModeSpec[] specs = new DisplayModeSpec[rawModes.length];
            boolean hasLowerMode = false;
            int curLong = Math.max(curSpec.width, curSpec.height);
            for (int i = 0; i < rawModes.length; i++) {
                Display.Mode m = rawModes[i];
                if (m != null) {
                    int mw = m.getPhysicalWidth();
                    int mh = m.getPhysicalHeight();
                    if (mw > 0 && mh > 0 && Math.max(mw, mh) < curLong) {
                        hasLowerMode = true;
                    }
                    specs[i] = new DisplayModeSpec(m.getModeId(), mw, mh, m.getRefreshRate());
                }
            }
            if (shouldClearLowHzModeForVideo(
                    appliedPreferredDisplayModeId, curSpec.refreshHz, videoFps)) {
                clearPreferredDisplayMode(activity);
                return;
            }
            int desiredModeId =
                    selectPreferredDisplayModeId(curSpec, specs, videoWidth, videoHeight, videoFps);
            if (desiredModeId == 0) {
                int videoLong = Math.max(videoWidth, videoHeight);
                if (videoLong < 2400) {
                    clearPreferredDisplayMode(activity);
                    return;
                }
                WindowManager.LayoutParams curAttrs = window.getAttributes();
                boolean recentlyCleared =
                        recentlyClearedDisplayModeId == curSpec.modeId
                                && android.os.SystemClock.elapsedRealtime()
                                                - recentlyClearedDisplayModeAtMs
                                        <= 3000L;
                boolean safeCurHz =
                        Float.isFinite(curSpec.refreshHz)
                                && (curSpec.refreshHz >= 49.5f
                                        || (Float.isFinite(videoFps)
                                                && videoFps > 0.5f
                                                && videoFps <= curSpec.refreshHz + 0.6f));
                if (recentlyCleared
                        && curAttrs != null
                        && curAttrs.preferredDisplayModeId == 0
                        && hasLowerMode
                        && curSpec.modeId > 0
                        && curLong >= 2400
                        && safeCurHz) {
                    desiredModeId = curSpec.modeId;
                } else {
                    return;
                }
            }
            synchronized (DISPLAY_MODE_LOCK) {
                Activity prevAct =
                        appliedDisplayModeActivity != null
                                ? appliedDisplayModeActivity.get()
                                : null;
                WindowManager.LayoutParams attrs = window.getAttributes();
                if (prevAct == activity
                        && appliedPreferredDisplayModeId == desiredModeId
                        && attrs != null
                        && attrs.preferredDisplayModeId == desiredModeId) {
                    return;
                }
                if (attrs != null && attrs.preferredDisplayModeId != desiredModeId) {
                    attrs.preferredDisplayModeId = desiredModeId;
                    window.setAttributes(attrs);
                }
                appliedDisplayModeActivity = new java.lang.ref.WeakReference<>(activity);
                appliedPreferredDisplayModeId = desiredModeId;
            }
        } catch (Throwable ignored) {
        }
    }

    static void clearPreferredDisplayMode(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 23) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> clearPreferredDisplayMode(activity));
            return;
        }
        synchronized (DISPLAY_MODE_LOCK) {
            Activity prevAct =
                    appliedDisplayModeActivity != null ? appliedDisplayModeActivity.get() : null;
            if (prevAct != activity || appliedPreferredDisplayModeId == 0) return;
            try {
                Window window = activity.getWindow();
                if (window != null) {
                    WindowManager.LayoutParams attrs = window.getAttributes();
                    if (attrs != null && attrs.preferredDisplayModeId != 0) {
                        attrs.preferredDisplayModeId = 0;
                        window.setAttributes(attrs);
                    }
                }
                recentlyClearedDisplayModeId = appliedPreferredDisplayModeId;
                recentlyClearedDisplayModeAtMs = android.os.SystemClock.elapsedRealtime();
                appliedPreferredDisplayModeId = 0;
                appliedDisplayModeActivity = null;
            } catch (Throwable ignored) {
            }
        }
    }

    static boolean displaySupportsHdr(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            Display display = primaryDisplay(context);
            if (display == null) return false;
            Display.HdrCapabilities caps = display.getHdrCapabilities();
            if (caps == null) return false;
            int[] types = caps.getSupportedHdrTypes();
            return types != null && types.length > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean displaySupportsWideColorGamut(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 26) return false;
        try {
            Display display = primaryDisplay(context);
            return display != null && display.isWideColorGamut();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Pure-JVM policy for Activity window {@code COLOR_MODE_HDR}. On Android TV, {@link
     * SurfaceView} passes HDR10 / HLG / DV dataspace directly through HWC video planes; switching
     * the RGBA UI Activity window to {@code COLOR_MODE_HDR} on TV panels that only expose {@code
     * ColorMode::NATIVE} (e.g., Amlogic Android 9 MiTV) triggers mixed GPU composition and visible
     * HDR/SDR color flashing whenever HUD overlays invalidate.
     */
    static boolean shouldRequestWindowHdrColorMode(
            int sdkInt,
            boolean tvDevice,
            boolean hdrSurfaceActive,
            boolean displaySupportsHdr,
            boolean displayWideColorGamut) {
        if (sdkInt < 26 || !hdrSurfaceActive || !displaySupportsHdr) return false;
        if (tvDevice) return false;
        return displayWideColorGamut;
    }

    static void setWindowHdrMode(Activity activity, boolean enableHdr) {
        if (activity == null || Build.VERSION.SDK_INT < 26) return;
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            boolean wantHdr =
                    shouldRequestWindowHdrColorMode(
                            Build.VERSION.SDK_INT,
                            detectTvContext(activity),
                            enableHdr,
                            displaySupportsHdr(activity),
                            displaySupportsWideColorGamut(activity));
            int desired =
                    wantHdr
                            ? 2 /* ActivityInfo.COLOR_MODE_HDR */
                            : 0 /* ActivityInfo.COLOR_MODE_DEFAULT */;
            WindowManager.LayoutParams attrs = window.getAttributes();
            if (attrs != null && attrs.getColorMode() != desired) {
                window.setColorMode(desired);
            }
        } catch (Throwable ignored) {
        }
    }

    static boolean shouldUseTextureView(int sdkInt, boolean tvDevice, boolean compatible) {
        // API 23 TVs can feed MediaCodec directly into a SurfaceView. Forcing a TextureView
        // here sends 4K Main10 frames through GPU composition even in fidelity mode.
        return compatible || (!tvDevice && sdkInt < 24);
    }

    VideoOutput(Context context, boolean compatible) {
        super(context);
        this.tvDevice = detectTvContext(context);
        setTag("video-output");
        setFocusable(false);
        if (shouldUseTextureView(Build.VERSION.SDK_INT, tvDevice, compatible)) {
            texture = new TextureView(context);
            addView(texture, new LayoutParams(-1, -1));
            texture.setSurfaceTextureListener(
                    new TextureView.SurfaceTextureListener() {
                        public void onSurfaceTextureAvailable(SurfaceTexture value, int w, int h) {
                            ready(new Surface(value));
                            if (listener != null && w > 0 && h > 0) listener.resized(w, h);
                        }

                        public void onSurfaceTextureSizeChanged(
                                SurfaceTexture value, int w, int h) {
                            if (listener != null) listener.resized(w, h);
                        }

                        public boolean onSurfaceTextureDestroyed(SurfaceTexture value) {
                            gone();
                            return true;
                        }

                        public void onSurfaceTextureUpdated(SurfaceTexture value) {}
                    });
        } else {
            texture = null;
            SurfaceView surface = new SurfaceView(context);
            surfaceView = surface;
            addView(surface, new LayoutParams(-1, -1));
            surface.getHolder()
                    .addCallback(
                            new SurfaceHolder.Callback() {
                                public void surfaceCreated(SurfaceHolder holder) {
                                    ready(holder.getSurface());
                                }

                                public void surfaceChanged(
                                        SurfaceHolder holder, int format, int w, int h) {
                                    if (listener != null) listener.resized(w, h);
                                }

                                public void surfaceDestroyed(SurfaceHolder holder) {
                                    gone();
                                }
                            });
        }
    }

    void listen(Listener value) {
        listener = value;
        if (current != null && current.isValid()) listener.available(current);
    }

    private void ready(Surface value) {
        current = value;
        if (listener != null) listener.available(value);
    }

    private void gone() {
        frameGeneration++;
        glassFrame = null;
        framePending = false;
        finishGlassFrame();
        Surface old = current;
        current = null;
        if (listener != null) listener.destroyed();
        if (texture != null && old != null) old.release();
    }

    boolean supportsPicture() {
        return texture != null;
    }

    boolean usesSurfaceView() {
        return surfaceView != null;
    }

    Surface currentSurface() {
        Surface s = current;
        return (s != null && s.isValid()) ? s : null;
    }

    void setHdrContent(boolean hdr) {
        if (this.hdrContent == hdr) return;
        this.hdrContent = hdr;
        if (hdr && surfaceView != null) {
            glassFrame = null;
        }
    }

    String outputName() {
        return texture == null ? "SurfaceView · 保真输出" : "TextureView · 兼容输出";
    }

    void picture(int preset) {
        if (texture != null) PlaybackEffects.picture(texture, preset);
    }

    void setExternalNativeRenderer(boolean enabled) {
        if (externalNativeRenderer == enabled) return;
        externalNativeRenderer = enabled;
        if (enabled && surfaceView != null) {
            frameGeneration++;
            framePending = false;
            glassFrame = null;
            finishGlassFrame();
        }
    }

    static boolean shouldSkipSurfacePixelCopy(
            boolean hasSurfaceView,
            boolean tvDevice,
            boolean hdrContent,
            boolean externalNativeRenderer) {
        return hasSurfaceView && (tvDevice || hdrContent || externalNativeRenderer);
    }

    void setFrameAdvancing(boolean value) {
        if (advancing == value) return;
        advancing = value;
        if (!shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(this);
        }
    }

    public boolean glassFrameAdvancing() {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            return false;
        }
        return advancing && current != null;
    }

    /** All visible controls share one bounded readback per 100 ms. */
    public void prepareGlassFrame(Runnable ready) {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            glassFrame = null;
            ready.run();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (current == null
                || !current.isValid()
                || getWidth() <= 0
                || getHeight() <= 0
                || (frameAt > 0 && now - frameAt < 100)) {
            ready.run();
            return;
        }
        frameWaiters.add(ready);
        if (framePending) return;
        framePending = true;
        final int token = frameGeneration;
        double scale =
                Math.min(
                        1,
                        Math.min(
                                320.0 / Math.max(getWidth(), getHeight()),
                                Math.sqrt(57600.0 / ((double) getWidth() * getHeight()))));
        final Bitmap frame =
                Bitmap.createBitmap(
                        Math.max(1, (int) (getWidth() * scale)),
                        Math.max(1, (int) (getHeight() * scale)),
                        Bitmap.Config.ARGB_8888);
        if (texture != null) {
            try {
                glassFrame = texture.getBitmap(frame);
                frameAt = now;
            } catch (RuntimeException unavailable) {
                frame.recycle();
                glassFrame = null;
            }
            frameAt = now;
            framePending = false;
            finishGlassFrame();
        } else if (Build.VERSION.SDK_INT >= 24 && surfaceView != null) {
            try {
                PixelCopy.request(
                        surfaceView,
                        frame,
                        result -> {
                            if (token != frameGeneration) {
                                frame.recycle();
                                return;
                            }
                            glassFrame = result == PixelCopy.SUCCESS ? frame : null;
                            if (glassFrame == null) frame.recycle();
                            frameAt = android.os.SystemClock.uptimeMillis();
                            framePending = false;
                            finishGlassFrame();
                        },
                        new Handler(Looper.getMainLooper()));
            } catch (RuntimeException unavailable) {
                frame.recycle();
                glassFrame = null;
                frameAt = now;
                framePending = false;
                finishGlassFrame();
            }
        } else {
            frame.recycle();
            framePending = false;
            finishGlassFrame();
        }
    }

    interface EpisodePicture {
        void accept(Bitmap bitmap);
    }

    static boolean shouldSkipEpisodePictureCapture(
            boolean hasSurfaceView,
            boolean tvDevice,
            boolean hdrContent,
            boolean externalNativeRenderer) {
        return shouldSkipSurfacePixelCopy(
                hasSurfaceView, tvDevice, hdrContent, externalNativeRenderer);
    }

    /** One reduced SDR output image from this video surface; never copies the window or overlays. */
    void readEpisodePicture(int width, int height, EpisodePicture callback) {
        if (shouldSkipEpisodePictureCapture(
                        surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)
                || externalNativeRenderer
                || hdrContent
                || current == null
                || !current.isValid()
                || width <= 0
                || height <= 0
                || !isShown()
                || !hasWindowFocus()
                || (texture == null && (surfaceView == null || Build.VERSION.SDK_INT < 24))) {
            callback.accept(null);
            return;
        }
        double scale = Math.min(1, Math.min(240.0 / width, 135.0 / height));
        final Bitmap bitmap =
                Bitmap.createBitmap(
                        Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)),
                        Bitmap.Config.ARGB_8888);
        final int token = frameGeneration;
        try {
            if (texture != null) {
                Bitmap result = texture.getBitmap(bitmap);
                if (result != bitmap) bitmap.recycle();
                callback.accept(result);
            } else {
                PixelCopy.request(
                        surfaceView,
                        bitmap,
                        result -> {
                            if (result == PixelCopy.SUCCESS && token == frameGeneration)
                                callback.accept(bitmap);
                            else {
                                bitmap.recycle();
                                callback.accept(null);
                            }
                        },
                        new Handler(Looper.getMainLooper()));
            }
        } catch (RuntimeException unavailable) {
            if (!bitmap.isRecycled()) bitmap.recycle();
            callback.accept(null);
        }
    }

    /** Bounded tiny SDR snapshot exclusively for transient Live OSD Liquid Glass refraction. */
    void captureLiveGlassFrame(int maxW, int maxH, EpisodePicture callback) {
        if (callback == null) return;
        int w = getWidth();
        int h = getHeight();
        if (shouldSkipSurfacePixelCopy(
                        surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)
                || externalNativeRenderer
                || hdrContent
                || current == null
                || !current.isValid()
                || w <= 0
                || h <= 0
                || maxW <= 0
                || maxH <= 0
                || !isShown()
                || !hasWindowFocus()
                || (texture == null && (surfaceView == null || Build.VERSION.SDK_INT < 24))) {
            callback.accept(null);
            return;
        }
        double scale = Math.min(1.0, Math.min((double) maxW / w, (double) maxH / h));
        int bw = Math.max(16, (int) Math.round(w * scale));
        int bh = Math.max(9, (int) Math.round(h * scale));
        final Bitmap bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        final int token = frameGeneration;
        try {
            if (texture != null) {
                Bitmap result = texture.getBitmap(bitmap);
                if (result != bitmap && !bitmap.isRecycled()) bitmap.recycle();
                callback.accept(result);
            } else {
                PixelCopy.request(
                        surfaceView,
                        bitmap,
                        result -> {
                            if (result == PixelCopy.SUCCESS && token == frameGeneration) {
                                callback.accept(bitmap);
                            } else {
                                if (!bitmap.isRecycled()) bitmap.recycle();
                                callback.accept(null);
                            }
                        },
                        new Handler(Looper.getMainLooper()));
            }
        } catch (RuntimeException unavailable) {
            if (!bitmap.isRecycled()) bitmap.recycle();
            callback.accept(null);
        }
    }

    private void finishGlassFrame() {
        java.util.ArrayList<Runnable> callbacks = new java.util.ArrayList<>(frameWaiters);
        frameWaiters.clear();
        for (Runnable callback : callbacks) callback.run();
    }

    @Override
    public void draw(Canvas canvas) {
        if (com.pilipala.glass.GlassworkSurface.isCapturingBackdrop()
                || TvIosFrostedGlassDrawable.isCapturingBackdrop()) {
            if (glassFrame != null && !glassFrame.isRecycled())
                canvas.drawBitmap(
                        glassFrame, null, new Rect(0, 0, getWidth(), getHeight()), glassPaint);
            else canvas.drawColor(com.pilipala.glass.GlassworkMaterial.DARK_TINT);
            return;
        }
        super.draw(canvas);
    }
}
