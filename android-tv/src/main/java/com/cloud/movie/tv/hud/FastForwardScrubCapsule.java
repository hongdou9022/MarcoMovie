package com.cloud.movie.tv.hud;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * Frameless, compact Android TV seek preview cue consuming {@code SeekGesture} state
 * (player-hud-spec.md §3.2).
 *
 * <p>Preserves {@code SeekGesture} and {@code InteractionProbe} assertions while presenting clean,
 * unobtrusive shadow-backed floating text without a surrounding card box or border.
 */
public final class FastForwardScrubCapsule extends LinearLayout {
    public static final float CUE_TEXT_SIZE_SP = 15f;
    public static final float DETAIL_TEXT_SIZE_SP = 11.5f;

    private final TextView timeLine;
    private final TextView detailLine;
    private boolean reducedTransparency;
    private String lastTimeText = "";
    private String lastDetailText = "";

    public FastForwardScrubCapsule(Context context) {
        super(context);
        setTag("player-tv-scrub-capsule");
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        setPadding(dp(8), dp(4), dp(8), dp(4));
        applySurface();

        timeLine = new TextView(context);
        timeLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, CUE_TEXT_SIZE_SP);
        timeLine.setTextColor(0xfff5f5f7);
        timeLine.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        timeLine.setFontFeatureSettings("tnum");
        timeLine.setSingleLine(true);
        timeLine.setIncludeFontPadding(false);
        timeLine.setShadowLayer(dp(4), 0f, dp(1.5f), 0xd9000000);
        addView(timeLine, new LayoutParams(-2, -2));

        detailLine = new TextView(context);
        detailLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, DETAIL_TEXT_SIZE_SP);
        detailLine.setTextColor(0xff70d7ff);
        detailLine.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        detailLine.setSingleLine(true);
        detailLine.setIncludeFontPadding(false);
        detailLine.setShadowLayer(dp(3), 0f, dp(1f), 0xd9000000);
        LayoutParams dLp = new LayoutParams(-2, -2);
        dLp.topMargin = dp(2);
        addView(detailLine, dLp);

        if (Build.VERSION.SDK_INT >= 21) {
            setElevation(0f);
        }
        setVisibility(View.GONE);
    }

    private int dp(float v) {
        float d = getResources() != null ? getResources().getDisplayMetrics().density : 1f;
        return Math.max(1, Math.round(v * d));
    }

    private void applySurface() {
        setBackground(null);
    }

    public boolean isFrameless() {
        return getBackground() == null;
    }

    public void setReducedTransparency(boolean reducedTransparency) {
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency;
            applySurface();
        }
    }

    public static String formatClock(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String formatSignedOffset(int deltaMs) {
        String sign = deltaMs >= 0 ? "+" : "-";
        return sign + formatClock(Math.abs(deltaMs));
    }

    public static String formatLightSeekCue(int direction, int targetMs) {
        return (direction >= 0 ? "快进 " : "快退 ") + formatClock(targetMs);
    }

    /** Minimalist light cue used when seeking with modern TV controls collapsed: "快进 12:40". */
    public void showLightCue(int direction, int targetMs) {
        String cue = formatLightSeekCue(direction, targetMs);
        if (!cue.equals(lastTimeText)) {
            lastTimeText = cue;
            timeLine.setText(cue);
        }
        if (detailLine.getVisibility() != View.GONE) {
            detailLine.setVisibility(View.GONE);
        }
        if (getVisibility() != View.VISIBLE) {
            setVisibility(View.VISIBLE);
        }
    }

    public void updatePreview(
            int targetMs,
            int durationMs,
            int deltaMs,
            int direction,
            int speedSecPerSec,
            boolean accelerated) {
        String nextTime = formatClock(targetMs) + " / " + formatClock(durationMs);
        String dir = direction >= 0 ? "快进 " : "快退 ";
        String nextDetail =
                dir
                        + formatSignedOffset(deltaMs)
                        + (speedSecPerSec > 0
                                ? (accelerated ? " · 加速 " : " · ") + speedSecPerSec + " 秒/秒"
                                : " · 松开跳转");
        if (!nextTime.equals(lastTimeText)) {
            lastTimeText = nextTime;
            timeLine.setText(nextTime);
        }
        if (!nextDetail.equals(lastDetailText)) {
            lastDetailText = nextDetail;
            detailLine.setText(nextDetail);
        }
        if (detailLine.getVisibility() != View.VISIBLE) {
            detailLine.setVisibility(View.VISIBLE);
        }
        if (getVisibility() != View.VISIBLE) {
            setVisibility(View.VISIBLE);
        }
    }

    public CharSequence currentCueText() {
        return timeLine.getText();
    }

    public void hide() {
        if (getVisibility() != View.GONE) {
            setVisibility(View.GONE);
        }
    }
}
