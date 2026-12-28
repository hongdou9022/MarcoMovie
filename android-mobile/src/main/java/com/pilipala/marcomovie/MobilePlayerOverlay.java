package com.pilipala.marcomovie;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Mobile fullscreen player companion overlay:
 * - Idle-only top-right status micro-capsule ({@link Prefs#PLAYER_CORNER_HUD}: real Clock, vector
 *   Battery, real TrafficStats Net Speed, real Resolution — hidden whenever main HUD controls are
 *   expanded to prevent overlap)
 * - 2dp bottom accent {@code MiniProgressBar} shown whenever full controls hide ({@link
 *   Prefs#MINI_PROGRESS_BAR})
 * - Optional {@link Prefs#LETTERBOX_BLUR} cinema ambient glow behind {@link VideoOutput}
 * - Automatic {@link TmdbService#lookupIntroDbAsync} community intro/credits skip in fullscreen.
 */
final class MobilePlayerOverlay {
    static final int REAL_CORNER_HUD_MASK =
            Prefs.HUD_CLOCK
                    | Prefs.HUD_BATTERY
                    | Prefs.HUD_NET_SPEED
                    | Prefs.HUD_RESOLUTION
                    | Prefs.HUD_PROGRESS;

    static final int HUD_CLOCK_COLOR_IDLE = 0xB8E8EEF6;
    static final int HUD_META_COLOR_IDLE = 0xA8DCE5F2;
    static final int HUD_PROGRESS_COLOR_IDLE = 0xA8D4DEEC;
    static final float HUD_CLOCK_SIZE_SP = 17.5f;
    static final float HUD_META_SIZE_SP = 12.2f;

    static final int ANCHOR_TOP_RIGHT = 0;
    static final int ANCHOR_TOP_LEFT = 1;
    static final int ANCHOR_TOP_CENTER = 2;
    static final int ANCHOR_BOTTOM_RIGHT = 3;
    static final int ANCHOR_BOTTOM_LEFT = 4;

    static final int MIN_OFFSET_X_DP = -1000;
    static final int MAX_OFFSET_X_DP = 1000;
    static final int MIN_OFFSET_Y_DP = -1000;
    static final int MAX_OFFSET_Y_DP = 1000;

    static final int WATERMARK_MODE_OFF = 0;
    static final int WATERMARK_MODE_ALWAYS = 1;
    static final int WATERMARK_MODE_FADE = 2;

    static final int WATERMARK_POS_TOP_LEFT = 0;
    static final int WATERMARK_POS_BOTTOM_LEFT = 1;
    static final int WATERMARK_POS_BOTTOM_RIGHT = 2;

    static final int WATERMARK_SCALE_MIN = 50;
    static final int WATERMARK_SCALE_MAX = 180;
    static final int WATERMARK_SCALE_DEFAULT = 100;
    static final long WATERMARK_FADE_DELAY_MS = 5000L;
    static final float WATERMARK_ALPHA_ALWAYS = 0.48f;
    static final float WATERMARK_ALPHA_FADE = 0.56f;

    static final class CornerPlacement {
        final int leftPx;
        final int topPx;

        CornerPlacement(int leftPx, int topPx) {
            this.leftPx = leftPx;
            this.topPx = topPx;
        }
    }

    /**
     * Pure-JVM deterministic slot geometry for the 5 independent playback telemetry fields
     * (Progress, Net Speed, Resolution, Battery, Clock). Each enabled field owns a fixed horizontal
     * box sized to its worst-case formatted sample so value updates never shift sibling positions.
     */
    static final class TelemetrySlotBounds {
        final int totalWidthPx;
        final int progressLeftPx;
        final int progressWidthPx;
        final int netSpeedLeftPx;
        final int netSpeedWidthPx;
        final int resolutionLeftPx;
        final int resolutionWidthPx;
        final int batteryLeftPx;
        final int batteryWidthPx;
        final int clockLeftPx;
        final int clockWidthPx;

        TelemetrySlotBounds(
                int totalWidthPx,
                int progressLeftPx,
                int progressWidthPx,
                int netSpeedLeftPx,
                int netSpeedWidthPx,
                int resolutionLeftPx,
                int resolutionWidthPx,
                int batteryLeftPx,
                int batteryWidthPx,
                int clockLeftPx,
                int clockWidthPx) {
            this.totalWidthPx = totalWidthPx;
            this.progressLeftPx = progressLeftPx;
            this.progressWidthPx = progressWidthPx;
            this.netSpeedLeftPx = netSpeedLeftPx;
            this.netSpeedWidthPx = netSpeedWidthPx;
            this.resolutionLeftPx = resolutionLeftPx;
            this.resolutionWidthPx = resolutionWidthPx;
            this.batteryLeftPx = batteryLeftPx;
            this.batteryWidthPx = batteryWidthPx;
            this.clockLeftPx = clockLeftPx;
            this.clockWidthPx = clockWidthPx;
        }
    }

    static final String SAMPLE_PROGRESS_SHORT = "88:88/88:88";
    static final String SAMPLE_PROGRESS_LONG = "8:88:88/8:88:88";
    static final String SAMPLE_NET_SPEED_MB = "999.9 MB/s";
    static final String SAMPLE_NET_SPEED_KB = "1023 KB/s";
    static final String SAMPLE_RESOLUTION = "1080P";
    static final String SAMPLE_BATTERY = "100%";
    static final String SAMPLE_CLOCK = "23:59";

    private final MainActivity a;
    private final LinearLayout hudCapsule;
    private final TextView hudProgressText;
    private final View hudProgressSep;
    private final TextView hudNetSpeedText;
    private final View hudNetSep;
    private final TextView hudResolutionText;
    private final View hudResSep;
    private final LinearLayout hudBatterySlot;
    private final MobileIcons.IconView hudBatteryIcon;
    private final TextView hudBatteryText;
    private final View hudClockSep;
    private final TextView hudClockText;
    private final MiniProgressView miniBar;
    private final MobileArtisticTitleView watermarkView;
    private Cms.Site activeSite;
    private Cms.Video activeVideo;
    private Cms.Episode activeEpisode;
    private View letterboxGlow;
    private FrameLayout dragOverlayLayer;
    private LinearLayout dragBanner;
    private TextView dragCoordHint;
    private boolean closed;
    private boolean hudCapsuleShown;
    private boolean miniBarShown;
    private boolean watermarkShown;
    private boolean watermarkFadeExpired;
    private boolean lastControlsVisibleForWatermark;
    private boolean adjustingPosition;
    private boolean pipMode;
    private float appliedPipScale = 1.0f;
    private boolean appliedLongProgressSlot;
    private boolean slotWidthsInitialized;
    private String lastHudProgressKey = "";
    private long lastRxBytes = -1;
    private long lastRxTimeMs = 0;
    private String lastSampledNetSpeed = "";
    private long episodeToken = 1L;
    private final IntroSkipEvaluator skipEvaluator = new IntroSkipEvaluator();
    private final SimpleDateFormat clockFmt = new SimpleDateFormat("HH:mm", Locale.US);
    private final Runnable watermarkFadeTask =
            new Runnable() {
                @Override
                public void run() {
                    if (closed || a.isFinishing()) return;
                    watermarkFadeExpired = true;
                    updateWatermarkVisibility(true);
                }
            };
    private final View.OnLayoutChangeListener containerLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!closed) {
                    applyPipAdaptiveScalingNow();
                    updateCapsuleSafeMargins();
                    updateWatermarkLayoutAndMargins();
                }
            };

    void refreshSafeInsets() {
        if (closed) return;
        updateCapsuleSafeMargins();
        updateWatermarkLayoutAndMargins();
    }

    private final View.OnLayoutChangeListener capsuleLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!closed && (r - l != or - ol || b - t != ob - ot)) {
                    updateCapsuleSafeMargins();
                }
            };
    private final View.OnLayoutChangeListener watermarkLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> {
                if (!closed && (r - l != or - ol || b - t != ob - ot)) {
                    updateWatermarkLayoutAndMargins();
                }
            };

    private final Runnable pulse =
            new Runnable() {
                @Override
                public void run() {
                    if (closed || a.isFinishing() || a.playbackLayer == null) return;
                    if (!a.foreground) {
                        // Throttle idle background wakeups to save battery while backgrounded
                        a.ui.postDelayed(this, 2500L);
                        return;
                    }
                    updateHudAndMiniBar();
                    a.ui.postDelayed(this, 1000L);
                }
            };

    /**
     * Pure-JVM visibility rule for the idle top-right micro-capsule: strictly hidden when main
     * controls are visible or the screen is locked, and only shown when at least one real telemetry
     * flag is enabled.
     */
    static boolean shouldShowIdleCornerHud(
            boolean controlsVisible, int cornerMask, boolean locked) {
        if (controlsVisible || locked) return false;
        return (cornerMask & REAL_CORNER_HUD_MASK) != 0;
    }

    static int clampAnchor(int raw) {
        return Math.max(ANCHOR_TOP_RIGHT, Math.min(ANCHOR_BOTTOM_LEFT, raw));
    }

    static int clampOffsetXDp(int raw) {
        return Math.max(MIN_OFFSET_X_DP, Math.min(MAX_OFFSET_X_DP, raw));
    }

    static int clampOffsetYDp(int raw) {
        return Math.max(MIN_OFFSET_Y_DP, Math.min(MAX_OFFSET_Y_DP, raw));
    }

    static boolean hasCustomCornerHudPosition(int anchor, int offsetXDp, int offsetYDp) {
        return clampAnchor(anchor) != ANCHOR_TOP_RIGHT
                || clampOffsetXDp(offsetXDp) != 0
                || clampOffsetYDp(offsetYDp) != 0;
    }

    static boolean shouldShowCornerHud(
            boolean controlsVisible,
            int cornerMask,
            boolean locked,
            boolean customPosition,
            boolean adjustingPosition) {
        return shouldShowCornerHud(
                controlsVisible, cornerMask, locked, customPosition, adjustingPosition, false);
    }

    static boolean shouldShowCornerHud(
            boolean controlsVisible,
            int cornerMask,
            boolean locked,
            boolean customPosition,
            boolean adjustingPosition,
            boolean followControlsHide) {
        if (adjustingPosition) return true;
        if (locked || (cornerMask & REAL_CORNER_HUD_MASK) == 0) return false;
        if (followControlsHide) {
            // When follow-controls-hide is enabled (Issue #243), hiding controls hides ALL status
            // telemetry; while controls are visible, default position renders inside PlayerChrome
            // top bar while custom-dragged position renders via hudCapsule.
            return controlsVisible && customPosition;
        }
        if (customPosition) return true;
        return !controlsVisible;
    }

    static boolean isKeepVisibleAfterHudHide(boolean followControlsHide) {
        return !followControlsHide;
    }

    static int computeFixedSlotWidthPx(int measuredWorstCasePx, int padPx, int minPx) {
        return Math.max(Math.max(1, minPx), Math.max(0, measuredWorstCasePx) + Math.max(0, padPx));
    }

    static TelemetrySlotBounds computeIndependentSlotBounds(
            int cornerMask,
            boolean isLive,
            int progressWidthPx,
            int netSpeedWidthPx,
            int resolutionWidthPx,
            int batteryWidthPx,
            int clockWidthPx,
            int sepSlotWidthPx) {
        boolean showProg = !isLive && (cornerMask & Prefs.HUD_PROGRESS) != 0;
        boolean showNet = (cornerMask & Prefs.HUD_NET_SPEED) != 0;
        boolean showRes = (cornerMask & Prefs.HUD_RESOLUTION) != 0;
        boolean showBat = (cornerMask & Prefs.HUD_BATTERY) != 0;
        boolean showClk = (cornerMask & Prefs.HUD_CLOCK) != 0;
        int sep = Math.max(0, sepSlotWidthPx);
        int cursor = 0;
        int progL = -1, progW = 0;
        int netL = -1, netW = 0;
        int resL = -1, resW = 0;
        int batL = -1, batW = 0;
        int clkL = -1, clkW = 0;

        if (showProg) {
            progL = cursor;
            progW = Math.max(1, progressWidthPx);
            cursor += progW;
            if (showNet || showRes || showBat || showClk) cursor += sep;
        }
        if (showNet) {
            netL = cursor;
            netW = Math.max(1, netSpeedWidthPx);
            cursor += netW;
            if (showRes || showBat || showClk) cursor += sep;
        }
        if (showRes) {
            resL = cursor;
            resW = Math.max(1, resolutionWidthPx);
            cursor += resW;
            if (showBat || showClk) cursor += sep;
        }
        if (showBat) {
            batL = cursor;
            batW = Math.max(1, batteryWidthPx);
            cursor += batW;
            if (showClk) cursor += sep;
        }
        if (showClk) {
            clkL = cursor;
            clkW = Math.max(1, clockWidthPx);
            cursor += clkW;
        }
        return new TelemetrySlotBounds(
                cursor, progL, progW, netL, netW, resL, resW, batL, batW, clkL, clkW);
    }

    static String formatCompactResolution(String rawRes) {
        if (rawRes == null) return "";
        String trimmed = rawRes.trim();
        if (trimmed.isEmpty() || trimmed.contains("未知") || trimmed.contains("读取中")) return "";
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (upper.startsWith("8K") || upper.contains("7680")) return "8K";
        if (upper.startsWith("4K") || upper.contains("3840") || upper.contains("2160")) return "4K";
        if (upper.startsWith("2K") || upper.contains("2560") || upper.contains("1440")) return "2K";
        if (upper.startsWith("1080") || upper.contains("1920")) return "1080P";
        if (upper.startsWith("720") || upper.contains("1280")) return "720P";
        if (upper.contains("480")) return "480P";
        int space = trimmed.indexOf(' ');
        String token = space > 0 ? trimmed.substring(0, space) : trimmed;
        return token.length() > 6 ? token.substring(0, 6) : token;
    }

    static int computeWatermarkTopOffsetForPinnedBadges(
            int watermarkPos, boolean pinnedBadgesVisible, int pinnedBadgesBottomPx, int gapPx) {
        if (clampWatermarkPos(watermarkPos) != WATERMARK_POS_TOP_LEFT
                || !pinnedBadgesVisible
                || pinnedBadgesBottomPx <= 0) {
            return 0;
        }
        return pinnedBadgesBottomPx + Math.max(0, gapPx);
    }

    /**
     * Pure-JVM top safe inset for the fullscreen corner artistic watermark (#316).
     *
     * <p>In landscape fullscreen, the status bar is hidden and display cutouts sit on the left/right
     * edges; inheriting {@code overlay.getPaddingTop()} (which reserves 24dp+ for the HUD top bar)
     * or {@code WindowInsets.Type.systemGestures().top} (24–32dp notification-shade gesture band)
     * pushes the top-left artistic title noticeably down into the picture. Anchor flush against the
     * actual top display cutout in landscape, and the system/cutout top inset in portrait.
     */
    static int resolveWatermarkSafeTopPx(
            boolean isPortrait, int cutoutTopPx, int windowInsetTopPx) {
        int safeCutout = Math.max(0, cutoutTopPx);
        if (!isPortrait) {
            return safeCutout;
        }
        return Math.max(safeCutout, Math.max(0, windowInsetTopPx));
    }

    static void applyFixedTelemetrySlotWidths(
            MainActivity a,
            TextView progressTv,
            TextView netSpeedTv,
            TextView resolutionTv,
            View batterySlot,
            View batteryIcon,
            TextView batteryTv,
            TextView clockTv,
            boolean longDuration) {
        int pad = Math.max(2, a.dp(2.5f));
        if (progressTv != null) {
            Paint p = progressTv.getPaint();
            String sample = longDuration ? SAMPLE_PROGRESS_LONG : SAMPLE_PROGRESS_SHORT;
            int slashExtra = (int) Math.ceil(p.measureText("0") * 0.7f);
            int w =
                    computeFixedSlotWidthPx(
                            (int) Math.ceil(p.measureText(sample)) + slashExtra, pad, a.dp(56));
            applyFixedWidth(progressTv, w);
        }
        if (netSpeedTv != null) {
            Paint p = netSpeedTv.getPaint();
            int rawW =
                    (int)
                            Math.ceil(
                                    Math.max(
                                            p.measureText(SAMPLE_NET_SPEED_MB),
                                            p.measureText(SAMPLE_NET_SPEED_KB)));
            int w = computeFixedSlotWidthPx(rawW, pad, a.dp(56));
            applyFixedWidth(netSpeedTv, w);
        }
        if (resolutionTv != null) {
            Paint p = resolutionTv.getPaint();
            int w =
                    computeFixedSlotWidthPx(
                            (int) Math.ceil(p.measureText(SAMPLE_RESOLUTION)), pad, a.dp(34));
            applyFixedWidth(resolutionTv, w);
        }
        if (batteryTv != null) {
            Paint p = batteryTv.getPaint();
            int txtW =
                    computeFixedSlotWidthPx(
                            (int) Math.ceil(p.measureText(SAMPLE_BATTERY)), pad, a.dp(28));
            applyFixedWidth(batteryTv, txtW);
            if (batterySlot != null) {
                int iconW = 0;
                int iconGap = 0;
                if (batteryIcon != null
                        && batteryIcon.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams ilp =
                            (LinearLayout.LayoutParams) batteryIcon.getLayoutParams();
                    iconW = Math.max(0, ilp.width);
                    iconGap = Math.max(0, ilp.rightMargin);
                }
                applyFixedWidth(batterySlot, iconW + iconGap + txtW);
            }
        }
        if (clockTv != null) {
            Paint p = clockTv.getPaint();
            int colonExtra = (int) Math.ceil(p.measureText(":") * 0.25f);
            int w =
                    computeFixedSlotWidthPx(
                            (int) Math.ceil(p.measureText(SAMPLE_CLOCK)) + colonExtra,
                            pad,
                            a.dp(36));
            applyFixedWidth(clockTv, w);
        }
    }

    private static void applyFixedWidth(View v, int widthPx) {
        if (v == null || v.getLayoutParams() == null) return;
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp.width != widthPx) {
            lp.width = widthPx;
            v.setLayoutParams(lp);
        }
    }

    static int toggleCornerHudMasterMask(int currentMask, int savedMask, boolean enable) {
        if (!enable) return 0;
        int restored = savedMask & REAL_CORNER_HUD_MASK;
        if (restored != 0) return restored;
        int current = currentMask & REAL_CORNER_HUD_MASK;
        if (current != 0) return current;
        return Prefs.HUD_CLOCK | Prefs.HUD_BATTERY | Prefs.HUD_NET_SPEED;
    }

    static int clampWatermarkMode(int raw) {
        return Prefs.clampWatermarkMode(raw);
    }

    static int clampWatermarkPos(int raw) {
        return Prefs.clampWatermarkPos(raw);
    }

    static int clampWatermarkScale(int raw) {
        return Prefs.clampWatermarkScale(raw);
    }

    static String watermarkModeLabel(int mode) {
        switch (clampWatermarkMode(mode)) {
            case WATERMARK_MODE_ALWAYS:
                return "常显";
            case WATERMARK_MODE_FADE:
                return "渐隐";
            case WATERMARK_MODE_OFF:
            default:
                return "不显";
        }
    }

    static String watermarkPosLabel(int pos) {
        switch (clampWatermarkPos(pos)) {
            case WATERMARK_POS_BOTTOM_LEFT:
                return "左下角";
            case WATERMARK_POS_BOTTOM_RIGHT:
                return "右下角";
            case WATERMARK_POS_TOP_LEFT:
            default:
                return "左上角";
        }
    }

    static String describeWatermarkSummary(int mode, int pos, int scalePercent) {
        int m = clampWatermarkMode(mode);
        if (m == WATERMARK_MODE_OFF) return "不显";
        return watermarkModeLabel(m)
                + " · "
                + watermarkPosLabel(pos)
                + " · "
                + clampWatermarkScale(scalePercent)
                + "%";
    }

    static float computePipAdaptiveScale(
            boolean inPip, int containerWidthPx, int containerHeightPx, float density) {
        if (!inPip) return 1.0f;
        float d = density > 0f ? density : 1f;
        if (containerWidthPx <= 0 || containerHeightPx <= 0) return 0.52f;
        float minSideDp = Math.min(containerWidthPx, containerHeightPx) / d;
        float ratio = minSideDp / 280f;
        return Math.max(0.44f, Math.min(0.68f, ratio));
    }

    static int[] computeWatermarkBoxPx(int scalePercent, float density) {
        float d = density > 0f ? density : 1f;
        float ratio = clampWatermarkScale(scalePercent) / 100f;
        int w = Math.max(48, Math.round(144f * ratio * d));
        int h = Math.max(20, Math.round(44f * ratio * d));
        return new int[] {w, h};
    }

    static int[] computeWatermarkBoxPx(int scalePercent, float density, float pipScale) {
        int[] base = computeWatermarkBoxPx(scalePercent, density);
        float s =
                (Float.isNaN(pipScale) || pipScale <= 0f)
                        ? 1.0f
                        : Math.max(0.35f, Math.min(1.0f, pipScale));
        if (Math.abs(s - 1.0f) < 0.005f) return base;
        int w = Math.max(32, Math.round(base[0] * s));
        int h = Math.max(14, Math.round(base[1] * s));
        return new int[] {w, h};
    }

    static CornerPlacement computeWatermarkPlacement(
            int containerW,
            int containerH,
            int viewW,
            int viewH,
            int safeLeft,
            int safeTop,
            int safeRight,
            int safeBottom,
            int pos,
            int padHPx,
            int padVPx,
            int bottomClearancePx) {
        int cW = Math.max(1, containerW);
        int cH = Math.max(1, containerH);
        int w = Math.max(0, Math.min(cW, viewW));
        int h = Math.max(0, Math.min(cH, viewH));
        int sLeft = Math.max(0, safeLeft);
        int sTop = Math.max(0, safeTop);
        int sRight = Math.max(0, safeRight);
        int sBottom = Math.max(0, safeBottom);
        int maxLeft = Math.max(0, cW - w);
        int maxTop = Math.max(0, cH - h);

        int baseLeft;
        int baseTop;
        switch (clampWatermarkPos(pos)) {
            case WATERMARK_POS_BOTTOM_LEFT:
                baseLeft = sLeft + padHPx;
                baseTop = cH - sBottom - padVPx - Math.max(0, bottomClearancePx) - h;
                break;
            case WATERMARK_POS_BOTTOM_RIGHT:
                baseLeft = cW - sRight - padHPx - w;
                baseTop = cH - sBottom - padVPx - Math.max(0, bottomClearancePx) - h;
                break;
            case WATERMARK_POS_TOP_LEFT:
            default:
                baseLeft = sLeft + padHPx;
                baseTop = sTop + padVPx;
                break;
        }
        return new CornerPlacement(
                Math.max(0, Math.min(maxLeft, baseLeft)), Math.max(0, Math.min(maxTop, baseTop)));
    }

    static boolean shouldWatermarkRender(
            int mode,
            boolean miniMode,
            boolean tabletopActive,
            boolean controlsVisible,
            boolean fadeExpired) {
        int m = clampWatermarkMode(mode);
        if (m == WATERMARK_MODE_OFF || miniMode || tabletopActive) return false;
        if (controlsVisible) return false;
        if (m == WATERMARK_MODE_FADE) return !fadeExpired;
        return true;
    }

    static String anchorLabel(int anchor) {
        switch (clampAnchor(anchor)) {
            case ANCHOR_TOP_LEFT:
                return "左上角";
            case ANCHOR_TOP_CENTER:
                return "顶部居中";
            case ANCHOR_BOTTOM_RIGHT:
                return "右下角";
            case ANCHOR_BOTTOM_LEFT:
                return "左下角";
            case ANCHOR_TOP_RIGHT:
            default:
                return "右上角";
        }
    }

    static String describeCornerPosition(int anchor, int offsetXDp, int offsetYDp) {
        int aClamped = clampAnchor(anchor);
        int xClamped = clampOffsetXDp(offsetXDp);
        int yClamped = clampOffsetYDp(offsetYDp);
        if (!hasCustomCornerHudPosition(aClamped, xClamped, yClamped)) {
            return "右上角（默认）";
        }
        StringBuilder sb = new StringBuilder(anchorLabel(aClamped));
        if (xClamped != 0 || yClamped != 0) {
            sb.append(" · X")
                    .append(xClamped >= 0 ? "+" : "")
                    .append(xClamped)
                    .append(" Y")
                    .append(yClamped >= 0 ? "+" : "")
                    .append(yClamped);
        }
        return sb.toString();
    }

    static CornerPlacement computeCornerPlacement(
            int containerW,
            int containerH,
            int capsuleW,
            int capsuleH,
            int safeLeft,
            int safeTop,
            int safeRight,
            int safeBottom,
            int anchor,
            int offsetXPx,
            int offsetYPx,
            int basePadHPx,
            int basePadVPx) {
        int cW = Math.max(1, containerW);
        int cH = Math.max(1, containerH);
        int capW = Math.max(0, Math.min(cW, capsuleW));
        int capH = Math.max(0, Math.min(cH, capsuleH));
        int sLeft = Math.max(0, safeLeft);
        int sTop = Math.max(0, safeTop);
        int sRight = Math.max(0, safeRight);
        int sBottom = Math.max(0, safeBottom);

        int minLeft = 0;
        int maxLeft = Math.max(0, cW - capW);
        int minTop = 0;
        int maxTop = Math.max(0, cH - capH);

        int baseLeft;
        int baseTop;
        int aClamped = clampAnchor(anchor);
        switch (aClamped) {
            case ANCHOR_TOP_LEFT:
                baseLeft = sLeft + basePadHPx;
                baseTop = sTop + basePadVPx;
                break;
            case ANCHOR_TOP_CENTER:
                baseLeft = (cW - capW) / 2;
                baseTop = sTop + basePadVPx;
                break;
            case ANCHOR_BOTTOM_RIGHT:
                baseLeft = cW - sRight - basePadHPx - capW;
                baseTop = cH - sBottom - basePadVPx - capH;
                break;
            case ANCHOR_BOTTOM_LEFT:
                baseLeft = sLeft + basePadHPx;
                baseTop = cH - sBottom - basePadVPx - capH;
                break;
            case ANCHOR_TOP_RIGHT:
            default:
                baseLeft = cW - sRight - basePadHPx - capW;
                baseTop = sTop + basePadVPx;
                break;
        }

        int finalLeft = Math.max(minLeft, Math.min(maxLeft, baseLeft + offsetXPx));
        int finalTop = Math.max(minTop, Math.min(maxTop, baseTop + offsetYPx));
        return new CornerPlacement(finalLeft, finalTop);
    }

    static int[] resolveDraggedAnchorAndOffsets(
            int containerW,
            int containerH,
            int capsuleW,
            int capsuleH,
            int safeLeft,
            int safeTop,
            int safeRight,
            int safeBottom,
            int desiredLeftPx,
            int desiredTopPx,
            int basePadHPx,
            int basePadVPx,
            float density) {
        float d = density > 0f ? density : 1f;
        int cW = Math.max(1, containerW);
        int cH = Math.max(1, containerH);
        int capW = Math.max(0, Math.min(cW, capsuleW));
        int capH = Math.max(0, Math.min(cH, capsuleH));
        int sLeft = Math.max(0, safeLeft);
        int sTop = Math.max(0, safeTop);
        int sRight = Math.max(0, safeRight);
        int sBottom = Math.max(0, safeBottom);
        int minLeft = 0;
        int maxLeft = Math.max(0, cW - capW);
        int minTop = 0;
        int maxTop = Math.max(0, cH - capH);
        int clampedLeft = Math.max(minLeft, Math.min(maxLeft, desiredLeftPx));
        int clampedTop = Math.max(minTop, Math.min(maxTop, desiredTopPx));

        int[] candidates = {
            ANCHOR_TOP_RIGHT,
            ANCHOR_TOP_LEFT,
            ANCHOR_TOP_CENTER,
            ANCHOR_BOTTOM_RIGHT,
            ANCHOR_BOTTOM_LEFT
        };
        int bestAnchor = ANCHOR_TOP_RIGHT;
        long bestDistSq = Long.MAX_VALUE;
        int bestBaseLeft = 0;
        int bestBaseTop = 0;
        for (int cand : candidates) {
            CornerPlacement base =
                    computeCornerPlacement(
                            cW,
                            cH,
                            capW,
                            capH,
                            sLeft,
                            sTop,
                            sRight,
                            sBottom,
                            cand,
                            0,
                            0,
                            basePadHPx,
                            basePadVPx);
            long dx = (long) clampedLeft - base.leftPx;
            long dy = (long) clampedTop - base.topPx;
            long distSq = dx * dx + dy * dy;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestAnchor = cand;
                bestBaseLeft = base.leftPx;
                bestBaseTop = base.topPx;
            }
        }
        int offXDp = clampOffsetXDp(Math.round((clampedLeft - bestBaseLeft) / d));
        int offYDp = clampOffsetYDp(Math.round((clampedTop - bestBaseTop) / d));
        return new int[] {bestAnchor, offXDp, offYDp};
    }

    /**
     * Pure-JVM formatter for real corner status telemetry (real net speed, real resolution, real
     * battery percentage, real clock). Never emits synthetic frame-rate labels or emoji icons.
     */
    static String formatCornerStatusLine(
            int cornerMask,
            String netSpeed,
            String resolution,
            int batteryPercent,
            String clockText) {
        StringBuilder sb = new StringBuilder();
        if ((cornerMask & Prefs.HUD_NET_SPEED) != 0
                && netSpeed != null
                && !netSpeed.trim().isEmpty()) {
            appendPart(sb, netSpeed.trim());
        }
        if ((cornerMask & Prefs.HUD_RESOLUTION) != 0
                && resolution != null
                && !resolution.trim().isEmpty()
                && !resolution.contains("未知")) {
            appendPart(sb, resolution.trim());
        }
        if ((cornerMask & Prefs.HUD_BATTERY) != 0 && batteryPercent >= 0) {
            appendPart(sb, Math.min(100, batteryPercent) + "%");
        }
        if ((cornerMask & Prefs.HUD_CLOCK) != 0
                && clockText != null
                && !clockText.trim().isEmpty()) {
            appendPart(sb, clockText.trim());
        }
        return sb.toString();
    }

    static String formatNetSpeed(long bytesPerSec) {
        long safe = Math.max(0L, bytesPerSec);
        if (safe >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB/s", safe / (1024f * 1024f));
        }
        return (safe / 1024L) + " KB/s";
    }

    MobilePlayerOverlay(MainActivity activity, Cms.Site site, Cms.Video video, Cms.Episode ep) {
        this.a = activity;
        this.activeSite = site;
        this.activeVideo = video;
        this.activeEpisode = ep;
        this.lastControlsVisibleForWatermark = activity.controlsVisible;
        this.pipMode =
                Build.VERSION.SDK_INT >= 24
                        && activity != null
                        && activity.isInPictureInPictureMode();

        // 1. Optional letterbox ambient glow behind VideoOutput
        if (a.mobilePrefs().getBoolean(Prefs.LETTERBOX_BLUR, false) && a.playbackLayer != null) {
            final int tint = SeasonParser.defaultAmbientForTitle(video == null ? "" : video.title);
            letterboxGlow =
                    new View(a) {
                        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

                        @Override
                        protected void onDraw(Canvas c) {
                            int w = getWidth(), h = getHeight();
                            if (w <= 0 || h <= 0) return;
                            int glow = (tint & 0x00ffffff) | 0x66000000;
                            p.setShader(
                                    new RadialGradient(
                                            w * 0.5f,
                                            h * 0.5f,
                                            Math.max(w, h) * 0.65f,
                                            new int[] {glow, 0xff050608},
                                            null,
                                            Shader.TileMode.CLAMP));
                            c.drawRect(0, 0, w, h, p);
                        }
                    };
            a.playbackLayer.addView(letterboxGlow, 0, new FrameLayout.LayoutParams(-1, -1));
        }

        // 2. Frameless TV-matched floating status typography with independent fixed-width
        // spatial slots (Progress | Net Speed | Resolution | Battery | Clock) so changing
        // network speed or any telemetry value never shifts another field's position.
        hudCapsule = a.row();
        hudCapsule.setTag("mobile-corner-hud");
        hudCapsule.setGravity(Gravity.CENTER_VERTICAL);
        hudCapsule.setClickable(false);
        hudCapsule.setFocusable(false);
        hudCapsule.setPadding(0, 0, 0, 0);
        hudCapsule.setBackground(null);

        hudProgressText = makeTelemetryText(HUD_META_SIZE_SP, HUD_PROGRESS_COLOR_IDLE, false);
        hudProgressText.setTag("mobile-hud-slot-progress");
        hudProgressText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        hudProgressText.setVisibility(View.GONE);
        hudCapsule.addView(hudProgressText, new LinearLayout.LayoutParams(-2, -2));

        hudProgressSep = PlayerChrome.createHudHairlineDivider(a, 12f);
        hudProgressSep.setVisibility(View.GONE);
        hudCapsule.addView(hudProgressSep);

        hudNetSpeedText = makeTelemetryText(HUD_META_SIZE_SP, HUD_META_COLOR_IDLE, false);
        hudNetSpeedText.setTag("mobile-hud-slot-netspeed");
        hudNetSpeedText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        hudNetSpeedText.setVisibility(View.GONE);
        hudCapsule.addView(hudNetSpeedText, new LinearLayout.LayoutParams(-2, -2));

        hudNetSep = PlayerChrome.createHudHairlineDivider(a, 12f);
        hudNetSep.setVisibility(View.GONE);
        hudCapsule.addView(hudNetSep);

        hudResolutionText = makeTelemetryText(HUD_META_SIZE_SP, HUD_META_COLOR_IDLE, false);
        hudResolutionText.setTag("mobile-hud-slot-resolution");
        hudResolutionText.setGravity(Gravity.CENTER);
        hudResolutionText.setVisibility(View.GONE);
        hudCapsule.addView(hudResolutionText, new LinearLayout.LayoutParams(-2, -2));

        hudResSep = PlayerChrome.createHudHairlineDivider(a, 12f);
        hudResSep.setVisibility(View.GONE);
        hudCapsule.addView(hudResSep);

        hudBatterySlot = a.row();
        hudBatterySlot.setTag("mobile-hud-slot-battery");
        hudBatterySlot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        hudBatterySlot.setVisibility(View.GONE);

        hudBatteryIcon = MobileIcons.create(a, MobileIcons.IC_BATTERY, 15.5f, HUD_META_COLOR_IDLE);
        hudBatteryIcon.setStrokeWidthUnits(1.5f);
        LinearLayout.LayoutParams batIconLp =
                new LinearLayout.LayoutParams(a.dp(15.5f), a.dp(15.5f));
        batIconLp.rightMargin = a.dp(4);
        hudBatterySlot.addView(hudBatteryIcon, batIconLp);

        hudBatteryText = makeTelemetryText(HUD_META_SIZE_SP, HUD_META_COLOR_IDLE, false);
        hudBatteryText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        hudBatterySlot.addView(hudBatteryText, new LinearLayout.LayoutParams(-2, -2));
        hudCapsule.addView(hudBatterySlot, new LinearLayout.LayoutParams(-2, -2));

        hudClockSep = PlayerChrome.createHudHairlineDivider(a, 12f);
        hudClockSep.setVisibility(View.GONE);
        hudCapsule.addView(hudClockSep);

        hudClockText = makeTelemetryText(HUD_CLOCK_SIZE_SP, HUD_CLOCK_COLOR_IDLE, true);
        hudClockText.setTag("mobile-hud-slot-clock");
        hudClockText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        hudClockText.setVisibility(View.GONE);
        hudCapsule.addView(hudClockText, new LinearLayout.LayoutParams(-2, -2));
        refreshSlotWidthsIfNeeded(false, true);

        hudCapsule.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        hudLp.setMargins(0, a.dp(10), 0, 0);
        if (a.playbackLayer != null) {
            a.playbackLayer.addView(hudCapsule, hudLp);
            a.playbackLayer.addOnLayoutChangeListener(containerLayoutListener);
        }
        hudCapsule.addOnLayoutChangeListener(capsuleLayoutListener);

        // 3. Bottom 2dp Accent Mini Progress Bar (visible when controls hide)
        miniBar = new MiniProgressView(a);
        miniBar.setTag("mobile-mini-progress");
        miniBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams miniLp =
                new FrameLayout.LayoutParams(-1, a.dp(2f), Gravity.BOTTOM);
        if (a.playbackLayer != null) {
            a.playbackLayer.addView(miniBar, miniLp);
        }

        // 3b. Persistent Transparent Artistic Title / ClearLogo Watermark
        watermarkView = new MobileArtisticTitleView(a);
        watermarkView.setTag("mobile-artistic-watermark");
        watermarkView.setClickable(false);
        watermarkView.setFocusable(false);
        watermarkView.setVisibility(View.GONE);
        FrameLayout.LayoutParams wmLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        if (a.playbackLayer != null) {
            a.playbackLayer.addView(watermarkView, wmLp);
        }
        watermarkView.addOnLayoutChangeListener(watermarkLayoutListener);
        bindWatermarkWork();
        applyPipAdaptiveScalingNow();
        applyWatermarkPrefsNow();

        // 4. Community Intro / Credits Skip via TMDB + TheIntroDB v4 (independent of mini-bar)
        onSeamlessEpisodeSwitch(site, video, ep, null, 0);

        a.ui.post(pulse);
    }

    int resolveEffectiveEndMs(int durationMs) {
        return (int) Math.max(0L, skipEvaluator.resolveEffectiveEndMs(durationMs));
    }

    void onSeamlessEpisodeSwitch(
            Cms.Site nextSite,
            Cms.Video nextVideo,
            Cms.Episode nextEp,
            TmdbService.IntroTimestamps prefetchedTs,
            int preSkippedIntroMs) {
        if (closed) return;
        if (nextSite != null) this.activeSite = nextSite;
        if (nextVideo != null) this.activeVideo = nextVideo;
        if (nextEp != null) this.activeEpisode = nextEp;
        int manualIntro = PlaybackControls.getVideoIntro(a, this.activeSite, this.activeVideo);
        int manualOutro = PlaybackControls.getVideoOutro(a, this.activeSite, this.activeVideo);
        final long epTok = ++episodeToken;
        // Fullscreen PlaybackControls already handles manual SKIP_INTRO / SKIP_OUTRO; pass
        // positive sentinel values only when manual skip is configured so community intro/credits
        // never override manual settings, while applying community segments when manual is 0.
        skipEvaluator.resetForEpisode(
                epTok,
                manualIntro > 0 ? Integer.MAX_VALUE / 2000 : 0,
                manualOutro > 0 ? Integer.MAX_VALUE / 2000 : 0);
        if (preSkippedIntroMs > 0) {
            skipEvaluator.markLeadingIntroPreSkipped(preSkippedIntroMs);
        }

        String siteKey =
                this.activeSite == null || this.activeSite.key == null ? "" : this.activeSite.key;
        boolean offlineOrLive = "live".equals(siteKey) || "download".equals(siteKey);
        if (offlineOrLive
                || this.activeVideo == null
                || this.activeEpisode == null
                || (manualIntro > 0 && manualOutro > 0)
                || !a.mobilePrefs().getBoolean(Prefs.THEINTRODB_AUTO_SKIP, true)) {
            return;
        }
        if (prefetchedTs != null) {
            skipEvaluator.applyCommunityTimestamps(epTok, prefetchedTs);
            return;
        }
        Cms.Episode ep = this.activeEpisode;
        Cms.Video video = this.activeVideo;
        int handedTmdbId = ep.media != null ? ep.media.optInt("_tmdbId", 0) : 0;
        if (handedTmdbId > 0) {
            boolean handedIsTv = ep.media.optBoolean("_isTv", true);
            int handedSeason = Math.max(1, ep.media.optInt("_seasonNum", 1));
            int handedEp = Math.max(1, ep.media.optInt("_epNum", 1));
            TmdbService.lookupIntroDbAsync(
                    a,
                    handedTmdbId,
                    handedIsTv,
                    handedSeason,
                    handedEp,
                    ts -> {
                        if (ts != null && !closed) {
                            skipEvaluator.applyCommunityTimestamps(epTok, ts);
                        }
                    });
        } else if (TmdbService.isConfigured(a)) {
            final SeasonParser.SeasonMeta sm = SeasonParser.parseSeasonMeta(video.title);
            int epIdx =
                    PlayerChrome.resolveEpisodeIndexInLine(
                            a.activeLine, video, ep, a.activeEpisode);
            final EpisodeNameCleaner.CleanedEpisode ce =
                    EpisodeNameCleaner.clean(ep.name, video.title, epIdx >= 0 ? (epIdx + 1) : 1);
            TmdbService.enrichDetailAsync(
                    a,
                    video.title,
                    sm.seasonNumber,
                    meta -> {
                        if (meta == null || closed) return;
                        TmdbService.lookupIntroDbAsync(
                                a,
                                meta.tmdbId,
                                meta.isTv,
                                sm.seasonNumber,
                                ce.episodeNumber,
                                ts -> {
                                    if (ts != null && !closed) {
                                        skipEvaluator.applyCommunityTimestamps(epTok, ts);
                                    }
                                });
                    });
        }
    }

    private TextView makeTelemetryText(float sizeSp, int color, boolean tvClockStyle) {
        TextView tv = a.text("", sizeSp, color);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setFontFeatureSettings("tnum");
        if (tvClockStyle) {
            tv.setTypeface(Typeface.create(PlayerChrome.HUD_CLOCK_FONT_FAMILY, Typeface.BOLD));
            if (Build.VERSION.SDK_INT >= 21) {
                tv.setLetterSpacing(0.04f);
            }
            tv.setShadowLayer(a.dp(2.6f), 0, a.dp(1.0f), 0x9A000000);
        } else {
            tv.setTypeface(Typeface.create(PlayerChrome.HUD_PROGRESS_FONT_FAMILY, Typeface.NORMAL));
            if (Build.VERSION.SDK_INT >= 21) {
                tv.setLetterSpacing(0.025f);
            }
            tv.setShadowLayer(a.dp(2.2f), 0, a.dp(0.9f), 0x92000000);
        }
        return tv;
    }

    private void setIdleCapsuleVisible(boolean show) {
        if (hudCapsuleShown == show
                && hudCapsule.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            return;
        }
        hudCapsuleShown = show;
        if (UiCompat.isAttached(hudCapsule)) {
            MobileMotion.crossfadeVisibility(
                    hudCapsule, show, -4f, 0.96f, MotionTokens.DURATION_FAST_MS, true);
        } else {
            hudCapsule.animate().cancel();
            hudCapsule.setAlpha(1f);
            hudCapsule.setTranslationY(0f);
            hudCapsule.setScaleX(1f);
            hudCapsule.setScaleY(1f);
            hudCapsule.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private void setMiniBarVisible(boolean show) {
        if (miniBarShown == show && miniBar.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            return;
        }
        miniBarShown = show;
        if (UiCompat.isAttached(miniBar)) {
            MobileMotion.crossfadeVisibility(
                    miniBar, show, 0f, 1f, MotionTokens.DURATION_FAST_MS, true);
        } else {
            miniBar.animate().cancel();
            miniBar.setAlpha(1f);
            miniBar.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private boolean isSlimBarEnabled() {
        return com.pilipala.marcomovie.hud.PlayerHudPrefs.isUnifiedSlimProgressEnabled(
                a, a.mobilePrefs());
    }

    /** Immediately synchronizes idle capsule, artistic watermark and mini progress bar when HUD visibility toggles. */
    void syncControlsVisibility() {
        if (closed || a.isFinishing()) return;
        int mask = a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD, 7);
        int bat = queryBatteryPercent();
        boolean charging = isBatteryCharging();
        String nowClock = clockFmt.format(new Date());
        if (a.playerChrome != null) {
            a.playerChrome.updateMobileTopStatus(nowClock, bat, charging, lastSampledNetSpeed);
        }
        renderIdleCornerCapsule(mask, lastSampledNetSpeed, bat, charging, nowClock);
        boolean prevControls = lastControlsVisibleForWatermark;
        lastControlsVisibleForWatermark = a.controlsVisible;
        if (prevControls && !a.controlsVisible) {
            // Controls just hid: restart fade window when in 渐隐 mode.
            restartWatermarkFadeTimerIfNeeded();
        }
        updateWatermarkVisibility(true);
        if (a.controlsVisible || a.miniMode) {
            setMiniBarVisible(false);
        } else if (!a.isLive() && a.prepared && a.player != null && isSlimBarEnabled()) {
            int dur = a.player.getDuration();
            if (dur > 0) {
                miniBar.setAccentColor(MobileTheme.of(a).accent);
                miniBar.setFraction(a.player.getCurrentPosition() / (float) dur);
                setMiniBarVisible(true);
            } else {
                setMiniBarVisible(false);
            }
        } else {
            setMiniBarVisible(false);
        }
    }

    void setPipMode(boolean inPip) {
        if (closed) return;
        this.pipMode = inPip;
        appliedPipScale = -1f;
        applyPipAdaptiveScalingNow();
        applyWatermarkPrefsNow();
        updateCapsuleSafeMargins();
        syncControlsVisibility();
    }

    private void applyPipAdaptiveScalingNow() {
        if (closed || a.isFinishing()) return;
        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        int cw = a.playbackLayer != null ? a.playbackLayer.getWidth() : 0;
        int ch = a.playbackLayer != null ? a.playbackLayer.getHeight() : 0;
        float nextScale = computePipAdaptiveScale(pipMode, cw, ch, density);
        if (Math.abs(nextScale - appliedPipScale) < 0.015f) return;
        appliedPipScale = nextScale;

        float clockSp = pipMode ? Math.max(9.5f, HUD_CLOCK_SIZE_SP * nextScale) : HUD_CLOCK_SIZE_SP;
        float metaSp = pipMode ? Math.max(7.5f, HUD_META_SIZE_SP * nextScale) : HUD_META_SIZE_SP;
        hudClockText.setTextSize(clockSp);
        hudProgressText.setTextSize(metaSp);
        hudNetSpeedText.setTextSize(metaSp);
        hudResolutionText.setTextSize(metaSp);
        hudBatteryText.setTextSize(metaSp);

        int batSizePx = a.dp(pipMode ? Math.max(9f, 15.5f * nextScale) : 15.5f);
        if (hudBatteryIcon.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams blp =
                    (LinearLayout.LayoutParams) hudBatteryIcon.getLayoutParams();
            blp.width = batSizePx;
            blp.height = batSizePx;
            blp.rightMargin = a.dp(pipMode ? Math.max(2f, 4f * nextScale) : 4f);
            hudBatteryIcon.setLayoutParams(blp);
        }
        int sepH = a.dp(pipMode ? Math.max(7f, 12f * nextScale) : 12f);
        int sepGap = a.dp(pipMode ? Math.max(3f, 7f * nextScale) : 7f);
        updateDividerScale(hudProgressSep, sepH, sepGap);
        updateDividerScale(hudNetSep, sepH, sepGap);
        updateDividerScale(hudResSep, sepH, sepGap);
        updateDividerScale(hudClockSep, sepH, sepGap);
        refreshSlotWidthsIfNeeded(appliedLongProgressSlot, true);

        int scale =
                clampWatermarkScale(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_SCALE,
                                        WATERMARK_SCALE_DEFAULT));
        int pos =
                clampWatermarkPos(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_POS,
                                        WATERMARK_POS_TOP_LEFT));
        int[] wmBox = computeWatermarkBoxPx(scale, density, nextScale);
        watermarkView.configureWatermarkLayout(
                wmBox[0],
                wmBox[1],
                pos == WATERMARK_POS_BOTTOM_RIGHT,
                pos == WATERMARK_POS_TOP_LEFT,
                (scale / 100f) * nextScale,
                MobileMotion.isReduced(a));
    }

    private static void updateDividerScale(View sep, int heightPx, int marginHPx) {
        if (sep == null || !(sep.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) sep.getLayoutParams();
        lp.height = heightPx;
        lp.leftMargin = marginHPx;
        lp.rightMargin = marginHPx;
        sep.setLayoutParams(lp);
    }

    void applyWatermarkPrefsNow() {
        if (closed || a.isFinishing()) return;
        int mode =
                clampWatermarkMode(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_MODE,
                                        WATERMARK_MODE_ALWAYS));
        int pos =
                clampWatermarkPos(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_POS,
                                        WATERMARK_POS_TOP_LEFT));
        int scale =
                clampWatermarkScale(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_SCALE,
                                        WATERMARK_SCALE_DEFAULT));
        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        float pipScale = appliedPipScale > 0f ? appliedPipScale : 1.0f;
        int[] box = computeWatermarkBoxPx(scale, density, pipScale);
        boolean alignRight = pos == WATERMARK_POS_BOTTOM_RIGHT;
        boolean alignTop = pos == WATERMARK_POS_TOP_LEFT;
        watermarkView.configureWatermarkLayout(
                box[0],
                box[1],
                alignRight,
                alignTop,
                (scale / 100f) * pipScale,
                MobileMotion.isReduced(a));
        a.ui.removeCallbacks(watermarkFadeTask);
        if (mode == WATERMARK_MODE_FADE) {
            watermarkFadeExpired = false;
            a.ui.postDelayed(watermarkFadeTask, WATERMARK_FADE_DELAY_MS);
        } else {
            watermarkFadeExpired = false;
        }
        updateWatermarkLayoutAndMargins();
        updateWatermarkVisibility(false);
    }

    private void restartWatermarkFadeTimerIfNeeded() {
        int mode =
                clampWatermarkMode(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_MODE,
                                        WATERMARK_MODE_ALWAYS));
        a.ui.removeCallbacks(watermarkFadeTask);
        if (mode == WATERMARK_MODE_FADE) {
            watermarkFadeExpired = false;
            a.ui.postDelayed(watermarkFadeTask, WATERMARK_FADE_DELAY_MS);
        }
    }

    private void bindWatermarkWork() {
        String rawTitle =
                activeVideo == null || activeVideo.title == null ? "" : activeVideo.title.trim();
        if (rawTitle.isEmpty()) {
            watermarkView.showFallbackNow("", "");
            return;
        }
        String siteKey = activeSite == null || activeSite.key == null ? "" : activeSite.key;
        boolean isLive = "live".equals(siteKey);
        String genreHint =
                ((activeVideo.genre == null ? "" : activeVideo.genre)
                                + " "
                                + (activeVideo.remarks == null ? "" : activeVideo.remarks))
                        .trim();
        if (isLive) {
            watermarkView.showFallbackNow(rawTitle, genreHint);
            return;
        }
        int handedTmdbId =
                activeEpisode != null && activeEpisode.media != null
                        ? activeEpisode.media.optInt("_tmdbId", 0)
                        : 0;
        String mediaType = "";
        if (handedTmdbId > 0 && activeEpisode != null && activeEpisode.media != null) {
            mediaType = activeEpisode.media.optBoolean("_isTv", true) ? "tv" : "movie";
        } else if (activeVideo.lines != null && !activeVideo.lines.isEmpty()) {
            int maxEps = 0;
            for (Cms.Line l : activeVideo.lines) {
                if (l != null && l.episodes != null) maxEps = Math.max(maxEps, l.episodes.size());
            }
            mediaType = maxEps > 1 ? "tv" : "movie";
        }
        String preferredLang = a.mobilePrefs().getString(Prefs.TMDB_LANGUAGE, "zh-CN");
        int scale =
                clampWatermarkScale(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_SCALE,
                                        WATERMARK_SCALE_DEFAULT));
        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        int[] box = computeWatermarkBoxPx(Math.max(scale, 120), density);
        boolean isQaFixture =
                (activeVideo.poster != null && activeVideo.poster.startsWith("fixture://"))
                        || "qa_fixture".equals(siteKey);
        MobileClearLogoResolver.LogoRequest req =
                new MobileClearLogoResolver.LogoRequest(
                        handedTmdbId,
                        mediaType,
                        rawTitle,
                        "",
                        activeVideo.year == null ? "" : activeVideo.year,
                        preferredLang,
                        activeVideo.area == null ? "" : activeVideo.area,
                        "",
                        a.privateMode || isQaFixture,
                        box[0],
                        box[1]);
        watermarkView.bindWork(a, req, rawTitle, genreHint);
    }

    private void updateWatermarkVisibility(boolean animate) {
        if (closed) return;
        int mode =
                clampWatermarkMode(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_MODE,
                                        WATERMARK_MODE_ALWAYS));
        boolean tabletop = a.foldableTabletop != null && a.foldableTabletop.isTabletopActive();
        String title =
                activeVideo == null || activeVideo.title == null ? "" : activeVideo.title.trim();
        boolean show =
                !title.isEmpty()
                        && shouldWatermarkRender(
                                mode,
                                a.miniMode,
                                tabletop,
                                a.controlsVisible,
                                watermarkFadeExpired);
        float targetAlpha =
                mode == WATERMARK_MODE_FADE ? WATERMARK_ALPHA_FADE : WATERMARK_ALPHA_ALWAYS;
        if (show) {
            updateWatermarkLayoutAndMargins();
        }
        if (watermarkShown == show
                && watermarkView.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            if (show && Math.abs(watermarkView.getAlpha() - targetAlpha) > 0.02f) {
                watermarkView.setAlpha(targetAlpha);
            }
            return;
        }
        watermarkShown = show;
        watermarkView.animate().cancel();
        if (!animate || MobileMotion.isReduced(a) || !UiCompat.isAttached(watermarkView)) {
            watermarkView.setAlpha(show ? targetAlpha : 0f);
            watermarkView.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        if (show) {
            if (watermarkView.getVisibility() != View.VISIBLE) {
                watermarkView.setAlpha(0f);
                watermarkView.setVisibility(View.VISIBLE);
            }
            watermarkView
                    .animate()
                    .alpha(targetAlpha)
                    .setDuration(320L)
                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                    .start();
        } else {
            watermarkView
                    .animate()
                    .alpha(0f)
                    .setDuration(mode == WATERMARK_MODE_FADE && watermarkFadeExpired ? 650L : 220L)
                    .setInterpolator(MotionTokens.createAccelerateInterpolator())
                    .withEndAction(
                            () -> {
                                if (!watermarkShown && !closed) {
                                    watermarkView.setVisibility(View.GONE);
                                }
                            })
                    .start();
        }
    }

    private void updateWatermarkLayoutAndMargins() {
        if (closed || !(watermarkView.getLayoutParams() instanceof FrameLayout.LayoutParams))
            return;
        int safeLeft = 0;
        int safeTop = 0;
        int safeRight = 0;
        int safeBottom = 0;
        if (a.playerChrome != null && a.playerChrome.overlay != null) {
            safeLeft =
                    Math.max(
                            a.playerChrome.overlay.getPaddingLeft(),
                            a.isPortrait()
                                    ? a.playerChrome.windowInsets.left
                                    : Math.min(a.dp(24), a.playerChrome.windowInsets.left));
            safeTop =
                    resolveWatermarkSafeTopPx(
                            a.isPortrait(),
                            a.playerChrome.cutoutTopInset,
                            a.playerChrome.windowInsets.top);
            safeRight =
                    Math.max(
                            a.playerChrome.overlay.getPaddingRight(),
                            a.isPortrait()
                                    ? a.playerChrome.windowInsets.right
                                    : Math.min(a.dp(24), a.playerChrome.windowInsets.right));
            safeBottom =
                    Math.max(
                            a.playerChrome.overlay.getPaddingBottom(),
                            a.playerChrome.windowInsets.bottom);
        }
        int pos =
                clampWatermarkPos(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_POS,
                                        WATERMARK_POS_TOP_LEFT));
        int scale =
                clampWatermarkScale(
                        a.mobilePrefs()
                                .getInt(
                                        Prefs.PLAYER_ARTISTIC_WATERMARK_SCALE,
                                        WATERMARK_SCALE_DEFAULT));
        float pipScale = appliedPipScale > 0f ? appliedPipScale : 1.0f;
        int padHPx = pipMode ? Math.max(a.dp(5), Math.round(a.dp(14) * pipScale)) : a.dp(14);
        int basePadVDp = pos == WATERMARK_POS_TOP_LEFT ? 8 : 12;
        int padVPx =
                pipMode
                        ? Math.max(a.dp(4), Math.round(a.dp(basePadVDp) * pipScale))
                        : a.dp(basePadVDp);
        int bottomClearancePx = isSlimBarEnabled() ? (pipMode ? a.dp(4) : a.dp(8)) : a.dp(2);

        int containerW = a.playbackLayer != null ? a.playbackLayer.getWidth() : 0;
        int containerH = a.playbackLayer != null ? a.playbackLayer.getHeight() : 0;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) watermarkView.getLayoutParams();
        if (containerW <= 0 || containerH <= 0) {
            int fallbackGravity = Gravity.TOP | Gravity.LEFT;
            if (pos == WATERMARK_POS_BOTTOM_LEFT) fallbackGravity = Gravity.BOTTOM | Gravity.LEFT;
            else if (pos == WATERMARK_POS_BOTTOM_RIGHT)
                fallbackGravity = Gravity.BOTTOM | Gravity.RIGHT;
            lp.gravity = fallbackGravity;
            lp.setMargins(
                    safeLeft + padHPx,
                    safeTop + padVPx,
                    safeRight + padHPx,
                    safeBottom + padVPx + bottomClearancePx);
            watermarkView.setLayoutParams(lp);
            return;
        }
        int wmW = watermarkView.getWidth();
        int wmH = watermarkView.getHeight();
        if (wmW <= 0 || wmH <= 0) {
            float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
            int[] maxBox = computeWatermarkBoxPx(scale, density, pipScale);
            watermarkView.measure(
                    View.MeasureSpec.makeMeasureSpec(maxBox[0], View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(maxBox[1], View.MeasureSpec.AT_MOST));
            wmW = Math.max(1, watermarkView.getMeasuredWidth());
            wmH = Math.max(1, watermarkView.getMeasuredHeight());
        }
        CornerPlacement cp =
                computeWatermarkPlacement(
                        containerW,
                        containerH,
                        wmW,
                        wmH,
                        safeLeft,
                        safeTop,
                        safeRight,
                        safeBottom,
                        pos,
                        padHPx,
                        padVPx,
                        bottomClearancePx);
        int wmTopPx = cp.topPx;
        if (pos == WATERMARK_POS_TOP_LEFT
                && a.playerChrome != null
                && a.playerChrome.mobilePinnedBadgeRow != null
                && a.playerChrome.mobilePinnedBadgeRow.getVisibility() == View.VISIBLE) {
            int badgeBottom = a.playerChrome.mobilePinnedBadgeRow.getBottom();
            if (badgeBottom <= 0
                    && a.playerChrome.mobilePinnedBadgeRow.getLayoutParams()
                            instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams blp =
                        (FrameLayout.LayoutParams)
                                a.playerChrome.mobilePinnedBadgeRow.getLayoutParams();
                badgeBottom = blp.topMargin + a.dp(20);
            }
            int minTop = computeWatermarkTopOffsetForPinnedBadges(pos, true, badgeBottom, a.dp(6));
            wmTopPx = Math.max(wmTopPx, Math.min(Math.max(0, containerH - wmH), minTop));
        }
        if (lp.gravity != (Gravity.TOP | Gravity.LEFT)
                || lp.leftMargin != cp.leftPx
                || lp.topMargin != wmTopPx
                || lp.rightMargin != 0
                || lp.bottomMargin != 0) {
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.setMargins(cp.leftPx, wmTopPx, 0, 0);
            watermarkView.setLayoutParams(lp);
        }
    }

    void applyPositionPrefsNow() {
        if (closed || a.isFinishing()) return;
        updateCapsuleSafeMargins();
        syncControlsVisibility();
        if (a.playerChrome != null) {
            a.playerChrome.updateMobileTopStatus(
                    clockFmt.format(new Date()),
                    queryBatteryPercent(),
                    isBatteryCharging(),
                    lastSampledNetSpeed);
        }
    }

    void startPositionDragMode() {
        if (closed || a.isFinishing() || a.playbackLayer == null) return;
        stopPositionDragMode(false);
        adjustingPosition = true;
        if (a.controlsVisible) {
            a.showControls(false);
        }

        final float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        final int accent = MobileTheme.of(a).accent;

        // Subtle accent outline ONLY while dragging to make the frameless HUD target easy to grab
        GradientDrawable dragBg = a.bg(0x4010141C, 12);
        dragBg.setStroke(Math.max(2, a.dp(1.5f)), accent);
        hudCapsule.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
        hudCapsule.setBackground(dragBg);
        UiCompat.setElevation(hudCapsule, a.dp(8));

        dragOverlayLayer = new FrameLayout(a);
        dragOverlayLayer.setTag("mobile-corner-hud-drag-layer");
        dragOverlayLayer.setBackgroundColor(0x33000000);
        dragOverlayLayer.setClickable(true);
        dragOverlayLayer.setFocusable(false);

        dragBanner = a.row();
        dragBanner.setGravity(Gravity.CENTER_VERTICAL);
        dragBanner.setPadding(a.dp(14), a.dp(10), a.dp(10), a.dp(10));
        GradientDrawable bannerBg = a.bg(0xEB151821, 999);
        bannerBg.setStroke(MobileTheme.hairlinePx(a), 0x38FFFFFF);
        dragBanner.setBackground(bannerBg);
        UiCompat.setElevation(dragBanner, a.dp(10));

        dragCoordHint = a.text("拖动上方时间与状态信息调整位置", 12.5f, 0xFFF3F5F9);
        dragCoordHint.setSingleLine(true);
        dragBanner.addView(dragCoordHint, new LinearLayout.LayoutParams(-2, -2));

        TextView resetBtn = a.text("恢复默认", 12f, 0xFFD1D5DB);
        resetBtn.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
        resetBtn.setBackground(a.bg(0x24FFFFFF, 999));
        MobileMotion.bindPress(resetBtn, 0.94f);
        resetBtn.setOnClickListener(
                v -> {
                    a.mobilePrefs()
                            .edit()
                            .putInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, ANCHOR_TOP_RIGHT)
                            .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0)
                            .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0)
                            .apply();
                    applyPositionPrefsNow();
                    updateDragBannerHint();
                });
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(-2, -2);
        rstLp.leftMargin = a.dp(10);
        dragBanner.addView(resetBtn, rstLp);

        TextView doneBtn = a.text("完成", 12.5f, MobileTheme.of(a).accentOnFill);
        doneBtn.setTypeface(null, Typeface.BOLD);
        doneBtn.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        doneBtn.setBackground(a.bg(accent, 999));
        MobileMotion.bindPress(doneBtn, 0.94f);
        doneBtn.setOnClickListener(v -> stopPositionDragMode(true));
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(-2, -2);
        doneLp.leftMargin = a.dp(8);
        dragBanner.addView(doneBtn, doneLp);

        FrameLayout.LayoutParams bannerLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bannerLp.bottomMargin = a.dp(24);
        dragOverlayLayer.addView(dragBanner, bannerLp);

        dragOverlayLayer.setOnClickListener(v -> stopPositionDragMode(true));

        final float[] touchStart = new float[2];
        final int[] startCapsulePos = new int[2];
        hudCapsule.setClickable(true);
        hudCapsule.setOnTouchListener(
                (v, ev) -> {
                    if (!adjustingPosition) return false;
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        touchStart[0] = ev.getRawX();
                        touchStart[1] = ev.getRawY();
                        startCapsulePos[0] = hudCapsule.getLeft();
                        startCapsulePos[1] = hudCapsule.getTop();
                        return true;
                    } else if (action == MotionEvent.ACTION_MOVE
                            || action == MotionEvent.ACTION_UP
                            || action == MotionEvent.ACTION_CANCEL) {
                        int desiredLeft =
                                startCapsulePos[0] + Math.round(ev.getRawX() - touchStart[0]);
                        int desiredTop =
                                startCapsulePos[1] + Math.round(ev.getRawY() - touchStart[1]);
                        int safeLeft = 0;
                        int safeTop = 0;
                        int safeRight = 0;
                        int safeBottom = 0;
                        if (a.playerChrome != null && a.playerChrome.overlay != null) {
                            safeLeft =
                                    Math.max(
                                            a.playerChrome.overlay.getPaddingLeft(),
                                            a.isPortrait()
                                                    ? a.playerChrome.windowInsets.left
                                                    : Math.min(
                                                            a.dp(24),
                                                            a.playerChrome.windowInsets.left));
                            safeTop =
                                    Math.max(
                                            a.playerChrome.overlay.getPaddingTop(),
                                            a.playerChrome.windowInsets.top);
                            safeRight =
                                    Math.max(
                                            a.playerChrome.overlay.getPaddingRight(),
                                            a.isPortrait()
                                                    ? a.playerChrome.windowInsets.right
                                                    : Math.min(
                                                            a.dp(24),
                                                            a.playerChrome.windowInsets.right));
                            safeBottom =
                                    Math.max(
                                            a.playerChrome.overlay.getPaddingBottom(),
                                            a.playerChrome.windowInsets.bottom);
                        }
                        int containerW = a.playbackLayer != null ? a.playbackLayer.getWidth() : 0;
                        int containerH = a.playbackLayer != null ? a.playbackLayer.getHeight() : 0;
                        int capW = Math.max(a.dp(48), hudCapsule.getWidth());
                        int capH = Math.max(a.dp(20), hudCapsule.getHeight());
                        int[] snapped =
                                resolveDraggedAnchorAndOffsets(
                                        containerW,
                                        containerH,
                                        capW,
                                        capH,
                                        safeLeft,
                                        safeTop,
                                        safeRight,
                                        safeBottom,
                                        desiredLeft,
                                        desiredTop,
                                        a.dp(12),
                                        a.dp(10),
                                        density);
                        a.mobilePrefs()
                                .edit()
                                .putInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, snapped[0])
                                .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, snapped[1])
                                .putInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, snapped[2])
                                .apply();
                        applyPositionPrefsNow();
                        updateDragBannerHint();
                        return true;
                    }
                    return false;
                });

        int capsuleIdx = a.playbackLayer.indexOfChild(hudCapsule);
        if (capsuleIdx >= 0) {
            a.playbackLayer.addView(
                    dragOverlayLayer, capsuleIdx, new FrameLayout.LayoutParams(-1, -1));
        } else {
            a.playbackLayer.addView(dragOverlayLayer, new FrameLayout.LayoutParams(-1, -1));
        }
        hudCapsule.bringToFront();
        syncControlsVisibility();
        updateCapsuleSafeMargins();
        updateDragBannerHint();
    }

    private void updateDragBannerHint() {
        if (dragCoordHint == null) return;
        int anchor = clampAnchor(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0));
        int offX = clampOffsetXDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0));
        int offY = clampOffsetYDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0));
        dragCoordHint.setText(describeCornerPosition(anchor, offX, offY));
    }

    private void stopPositionDragMode(boolean showToast) {
        if (!adjustingPosition && dragOverlayLayer == null) return;
        adjustingPosition = false;
        hudCapsule.setOnTouchListener(null);
        hudCapsule.setClickable(false);
        hudCapsule.setPadding(0, 0, 0, 0);
        hudCapsule.setBackground(null);
        UiCompat.setElevation(hudCapsule, 0f);
        removeParent(dragOverlayLayer);
        dragOverlayLayer = null;
        dragBanner = null;
        dragCoordHint = null;
        syncControlsVisibility();
        if (showToast) {
            int anchor = clampAnchor(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0));
            int offX = clampOffsetXDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0));
            int offY = clampOffsetYDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0));
            a.toast("状态栏位置已保存：" + describeCornerPosition(anchor, offX, offY));
        }
    }

    private void refreshSlotWidthsIfNeeded(boolean longDuration, boolean force) {
        if (!force && slotWidthsInitialized && appliedLongProgressSlot == longDuration) return;
        slotWidthsInitialized = true;
        appliedLongProgressSlot = longDuration;
        applyFixedTelemetrySlotWidths(
                a,
                hudProgressText,
                hudNetSpeedText,
                hudResolutionText,
                hudBatterySlot,
                hudBatteryIcon,
                hudBatteryText,
                hudClockText,
                longDuration);
    }

    private String queryCompactResolution() {
        if (a.player == null || !a.prepared) return "";
        try {
            return formatCompactResolution(a.player.videoResolution());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void renderIdleCornerCapsule(
            int mask, String netSpeed, int bat, boolean charging, String nowClock) {
        int anchor = clampAnchor(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0));
        int offX = clampOffsetXDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0));
        int offY = clampOffsetYDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0));
        boolean customPos = hasCustomCornerHudPosition(anchor, offX, offY);
        boolean followControlsHide =
                a.mobilePrefs().getBoolean(Prefs.PLAYER_CORNER_HUD_FOLLOW_CONTROLS, false);
        if (a.miniMode
                || (a.foldableTabletop != null && a.foldableTabletop.isTabletopActive())
                || !shouldShowCornerHud(
                        a.controlsVisible,
                        mask,
                        a.playerLocked,
                        customPos,
                        adjustingPosition,
                        followControlsHide)) {
            setIdleCapsuleVisible(false);
            return;
        }
        applyPipAdaptiveScalingNow();

        boolean showProgress = (mask & Prefs.HUD_PROGRESS) != 0 && !a.isLive();
        boolean longDuration = false;
        String progressElapsed = "--:--";
        String progressTotal = "--:--";
        if (showProgress && a.prepared && a.player != null) {
            try {
                int dur = a.player.getDuration();
                int pos = Math.max(0, a.player.getCurrentPosition());
                if (dur > 0) {
                    longDuration = dur >= 3600_000;
                    progressElapsed = PlaybackController.formatTime(Math.min(pos, dur));
                    progressTotal = PlaybackController.formatTime(dur);
                }
            } catch (Throwable ignored) {
            }
        }
        boolean showNet = (mask & Prefs.HUD_NET_SPEED) != 0;
        String cleanNet = netSpeed == null ? "" : netSpeed.trim();
        String displayNet = cleanNet.isEmpty() ? "0 KB/s" : cleanNet;
        boolean showRes = (mask & Prefs.HUD_RESOLUTION) != 0;
        String compactRes = showRes ? queryCompactResolution() : "";
        String displayRes = compactRes.isEmpty() ? "--" : compactRes;
        boolean showBattery = (mask & Prefs.HUD_BATTERY) != 0 && bat >= 0;
        boolean showClock = (mask & Prefs.HUD_CLOCK) != 0 && !nowClock.isEmpty();

        if (!showProgress && !showNet && !showRes && !showBattery && !showClock) {
            if (!adjustingPosition) {
                setIdleCapsuleVisible(false);
                return;
            }
            showClock = true;
            nowClock = clockFmt.format(new Date());
        }

        refreshSlotWidthsIfNeeded(longDuration, false);

        hudProgressText.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        if (showProgress) {
            String key = progressElapsed + "/" + progressTotal;
            if (!key.equals(lastHudProgressKey)) {
                lastHudProgressKey = key;
                hudProgressText.setText(
                        PlayerChrome.formatMobileHudProgress(progressElapsed, progressTotal));
            }
        }
        hudProgressSep.setVisibility(
                showProgress && (showNet || showRes || showBattery || showClock)
                        ? View.VISIBLE
                        : View.GONE);

        hudNetSpeedText.setVisibility(showNet ? View.VISIBLE : View.GONE);
        if (showNet && !displayNet.contentEquals(hudNetSpeedText.getText())) {
            hudNetSpeedText.setText(displayNet);
        }
        hudNetSep.setVisibility(
                showNet && (showRes || showBattery || showClock) ? View.VISIBLE : View.GONE);

        hudResolutionText.setVisibility(showRes ? View.VISIBLE : View.GONE);
        if (showRes && !displayRes.contentEquals(hudResolutionText.getText())) {
            hudResolutionText.setText(displayRes);
        }
        hudResSep.setVisibility(showRes && (showBattery || showClock) ? View.VISIBLE : View.GONE);

        hudBatterySlot.setVisibility(showBattery ? View.VISIBLE : View.GONE);
        if (showBattery) {
            int clampedBat = Math.min(100, bat);
            hudBatteryIcon.setLevel(clampedBat, charging);
            String batLabel = clampedBat + "%";
            if (!batLabel.contentEquals(hudBatteryText.getText())) {
                hudBatteryText.setText(batLabel);
            }
        }

        hudClockSep.setVisibility(showBattery && showClock ? View.VISIBLE : View.GONE);
        hudClockText.setVisibility(showClock ? View.VISIBLE : View.GONE);
        if (showClock && !nowClock.contentEquals(hudClockText.getText())) {
            hudClockText.setText(PlayerChrome.styledWallTime(nowClock));
        }

        updateCapsuleSafeMargins();
        setIdleCapsuleVisible(true);
    }

    private void updateCapsuleSafeMargins() {
        if (!(hudCapsule.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        int safeLeft = 0;
        int safeTop = 0;
        int safeRight = 0;
        int safeBottom = 0;
        if (a.playerChrome != null && a.playerChrome.overlay != null) {
            safeLeft =
                    Math.max(
                            a.playerChrome.overlay.getPaddingLeft(),
                            a.isPortrait()
                                    ? a.playerChrome.windowInsets.left
                                    : Math.min(a.dp(24), a.playerChrome.windowInsets.left));
            safeTop =
                    Math.max(
                            a.playerChrome.overlay.getPaddingTop(),
                            a.playerChrome.windowInsets.top);
            safeRight =
                    Math.max(
                            a.playerChrome.overlay.getPaddingRight(),
                            a.isPortrait()
                                    ? a.playerChrome.windowInsets.right
                                    : Math.min(a.dp(24), a.playerChrome.windowInsets.right));
            safeBottom =
                    Math.max(
                            a.playerChrome.overlay.getPaddingBottom(),
                            a.playerChrome.windowInsets.bottom);
        }

        int anchor = clampAnchor(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_ANCHOR, 0));
        int offXDp = clampOffsetXDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_X, 0));
        int offYDp = clampOffsetYDp(a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD_OFFSET_Y, 0));
        int offXPx = a.dp(offXDp);
        int offYPx = a.dp(offYDp);
        float pipScale = appliedPipScale > 0f ? appliedPipScale : 1.0f;
        int basePadHPx = pipMode ? Math.max(a.dp(5), Math.round(a.dp(12) * pipScale)) : a.dp(12);
        int basePadVPx = pipMode ? Math.max(a.dp(4), Math.round(a.dp(10) * pipScale)) : a.dp(10);

        int containerW = a.playbackLayer != null ? a.playbackLayer.getWidth() : 0;
        int containerH = a.playbackLayer != null ? a.playbackLayer.getHeight() : 0;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hudCapsule.getLayoutParams();
        if (containerW <= 0 || containerH <= 0) {
            int fallbackGravity = Gravity.TOP | Gravity.RIGHT;
            if (anchor == ANCHOR_TOP_LEFT) fallbackGravity = Gravity.TOP | Gravity.LEFT;
            else if (anchor == ANCHOR_TOP_CENTER)
                fallbackGravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            else if (anchor == ANCHOR_BOTTOM_RIGHT)
                fallbackGravity = Gravity.BOTTOM | Gravity.RIGHT;
            else if (anchor == ANCHOR_BOTTOM_LEFT) fallbackGravity = Gravity.BOTTOM | Gravity.LEFT;
            lp.gravity = fallbackGravity;
            lp.setMargins(
                    Math.max(0, safeLeft + basePadHPx),
                    Math.max(a.dp(10), safeTop + basePadVPx),
                    Math.max(a.dp(14), safeRight + basePadHPx),
                    Math.max(a.dp(10), safeBottom + basePadVPx));
            hudCapsule.setLayoutParams(lp);
            return;
        }

        int capW = hudCapsule.getWidth();
        int capH = hudCapsule.getHeight();
        if (capW <= 0 || capH <= 0) {
            hudCapsule.measure(
                    View.MeasureSpec.makeMeasureSpec(containerW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(containerH, View.MeasureSpec.AT_MOST));
            capW = Math.max(a.dp(48), hudCapsule.getMeasuredWidth());
            capH = Math.max(a.dp(20), hudCapsule.getMeasuredHeight());
        }

        CornerPlacement p =
                computeCornerPlacement(
                        containerW,
                        containerH,
                        capW,
                        capH,
                        safeLeft,
                        safeTop,
                        safeRight,
                        safeBottom,
                        anchor,
                        offXPx,
                        offYPx,
                        basePadHPx,
                        basePadVPx);
        if (lp.gravity != (Gravity.TOP | Gravity.LEFT)
                || lp.leftMargin != p.leftPx
                || lp.topMargin != p.topPx
                || lp.rightMargin != 0
                || lp.bottomMargin != 0) {
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.setMargins(p.leftPx, p.topPx, 0, 0);
            hudCapsule.setLayoutParams(lp);
        }
    }

    private void updateHudAndMiniBar() {
        int mask = a.mobilePrefs().getInt(Prefs.PLAYER_CORNER_HUD, 7);
        String sampledSpeed = sampleNetSpeed();
        if (!sampledSpeed.isEmpty()) {
            lastSampledNetSpeed = sampledSpeed;
        }
        int bat = queryBatteryPercent();
        boolean charging = isBatteryCharging();
        String nowClock = clockFmt.format(new Date());

        if (a.playerChrome != null) {
            a.playerChrome.updateMobileTopStatus(nowClock, bat, charging, sampledSpeed);
        }
        renderIdleCornerCapsule(mask, sampledSpeed, bat, charging, nowClock);
        updateWatermarkVisibility(true);

        int dur = 0;
        int pos = 0;
        if (!a.isLive() && a.prepared && a.player != null) {
            dur = a.player.getDuration();
            pos = a.player.getCurrentPosition();
            // Community intro/credits skip runs regardless of MINI_PROGRESS_BAR visibility, while
            // strictly respecting active scrub/pause/lock/dialog guards, user-cancelled outro skip,
            // and SESSION_SLEEP_TIMER end-of-episode expiry.
            if (a.playbackControls != null
                    && !a.playbackControls.transitioning
                    && !a.playbackControls.isUserSeeking()
                    && a.playbackControls.canRunSkipCountdown()) {
                int curEpIdx =
                        MobileInlinePlayer.resolveEpisodeIndex(a.activeLine, a.activeEpisode);
                boolean autoNext = a.prefs.getBoolean(Prefs.AUTO_NEXT, true);
                int repeatMode = a.prefs.getInt(Prefs.REPEAT_MODE, 0);
                boolean hasNext =
                        !a.playbackControls.outroSkipCancelledForEpisode
                                && a.activeLine != null
                                && a.activeLine.episodes != null
                                && MobileInlinePlayer.resolveNextEpisodeIndex(
                                                curEpIdx,
                                                a.activeLine.episodes.size(),
                                                autoNext,
                                                repeatMode)
                                        >= 0;
                IntroSkipEvaluator.Decision decision =
                        skipEvaluator.evaluate(
                                pos,
                                dur,
                                hasNext
                                        || PlaybackControls.SESSION_SLEEP_TIMER
                                                .isEndOfEpisodeMode(),
                                autoNext
                                        || repeatMode == 2
                                        || PlaybackControls.SESSION_SLEEP_TIMER
                                                .isEndOfEpisodeMode());
                if (decision.action == IntroSkipEvaluator.ACTION_SEEK && decision.targetMs >= 0L) {
                    a.playbackControls.recordUserSeek((int) decision.targetMs);
                    a.player.seekTo((int) decision.targetMs);
                    if (!decision.toastMessage.isEmpty()) a.toast(decision.toastMessage);
                } else if (decision.action == IntroSkipEvaluator.ACTION_NEXT_EPISODE
                        && !a.playbackControls.outroSkipCancelledForEpisode) {
                    if (PlaybackControls.SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
                        a.playbackControls.triggerSleepExpiry();
                        return;
                    }
                    if (hasNext) {
                        if (!decision.toastMessage.isEmpty()) a.toast(decision.toastMessage);
                        a.playbackControls.step(1);
                        return;
                    }
                }
            }
        }

        boolean showMini =
                !a.controlsVisible
                        && !a.miniMode
                        && !(a.foldableTabletop != null && a.foldableTabletop.isTabletopActive())
                        && !a.isLive()
                        && a.prepared
                        && a.player != null
                        && isSlimBarEnabled();
        if (showMini && dur > 0) {
            miniBar.setAccentColor(MobileTheme.of(a).accent);
            miniBar.setFraction(pos / (float) dur);
            setMiniBarVisible(true);
        } else {
            setMiniBarVisible(false);
        }
    }

    private static void appendPart(StringBuilder sb, String item) {
        if (sb.length() > 0) sb.append(" · ");
        sb.append(item);
    }

    private String sampleNetSpeed() {
        long now = SystemClock.elapsedRealtime();
        long rx = TrafficStats.getUidRxBytes(android.os.Process.myUid());
        if (rx == TrafficStats.UNSUPPORTED) rx = TrafficStats.getTotalRxBytes();
        if (rx <= 0) return "";
        String out = "";
        if (lastRxBytes > 0 && now > lastRxTimeMs) {
            long bytesPerSec = ((rx - lastRxBytes) * 1000L) / Math.max(1L, now - lastRxTimeMs);
            out = formatNetSpeed(bytesPerSec);
        }
        lastRxBytes = rx;
        lastRxTimeMs = now;
        return out;
    }

    private int queryBatteryPercent() {
        try {
            BatteryManager bm = (BatteryManager) a.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (cap >= 0 && cap <= 100) return cap;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private boolean isBatteryCharging() {
        try {
            Intent intent =
                    a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (intent != null) {
                int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                return status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    void detach() {
        closed = true;
        stopPositionDragMode(false);
        a.ui.removeCallbacks(pulse);
        a.ui.removeCallbacks(watermarkFadeTask);
        if (a.playbackLayer != null) {
            a.playbackLayer.removeOnLayoutChangeListener(containerLayoutListener);
        }
        hudCapsule.removeOnLayoutChangeListener(capsuleLayoutListener);
        watermarkView.removeOnLayoutChangeListener(watermarkLayoutListener);
        watermarkView.animate().cancel();
        removeParent(hudCapsule);
        removeParent(watermarkView);
        removeParent(miniBar);
        removeParent(letterboxGlow);
    }

    private static void removeParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    private static final class MiniProgressView extends View {
        private final Paint bgPaint = new Paint();
        private final Paint fgPaint = new Paint();
        private float fraction = 0f;

        MiniProgressView(MainActivity a) {
            super(a);
            bgPaint.setColor(0x30ffffff);
            fgPaint.setColor(MobileTheme.of(a).accent);
        }

        void setAccentColor(int color) {
            if (fgPaint.getColor() != color) {
                fgPaint.setColor(color);
                invalidate();
            }
        }

        void setFraction(float f) {
            float c = Math.max(0f, Math.min(1f, f));
            if (Math.abs(c - fraction) > 0.002f) {
                fraction = c;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            canvas.drawRect(0, 0, w, h, bgPaint);
            canvas.drawRect(0, 0, w * fraction, h, fgPaint);
        }
    }
}
