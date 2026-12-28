package com.pilipala.marcomovie;

import java.util.Locale;

/**
 * Pure, UI-free math and formatting for Android Mobile's continuous {@code 0.5x–5.0x} playback
 * speed slider and notch haptics, matching iOS {@code PlayerSpeedGestureMath}.
 */
public final class PlayerSpeedSliderMath {
    public static final float MIN_SPEED = 0.50f;
    public static final float MAX_SPEED = 5.00f;
    public static final float DEFAULT_SPEED = 1.00f;
    public static final float DEFAULT_LONG_PRESS_BOOST_SPEED = 2.00f;
    public static final float STEP_SIZE = 0.05f;
    public static final float BUTTON_STEP_SIZE = 0.10f;
    public static final int SLIDER_MAX_PROGRESS = 90; // (5.00 - 0.50) / 0.05 = 90

    public static final float[] NOTCH_SPEEDS = {0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f, 5.0f};

    public static final float[] RULER_SCALE_VALUES = {0.5f, 1.0f, 2.0f, 3.0f, 4.0f, 5.0f};

    public static final String[] RULER_SCALE_LABELS = {"0.5×", "1×", "2×", "3×", "4×", "5×"};

    private PlayerSpeedSliderMath() {}

    /** Clamps and quantizes any raw playback speed to {@code [0.50, 5.00]} in {@code 0.05x} steps. */
    public static float clampAndQuantize(float raw) {
        if (Float.isNaN(raw) || Float.isInfinite(raw) || raw <= 0f) {
            return DEFAULT_SPEED;
        }
        float clamped = Math.max(MIN_SPEED, Math.min(MAX_SPEED, raw));
        int steps = Math.round(clamped * 20f);
        float quantized = steps / 20f;
        return Math.max(MIN_SPEED, Math.min(MAX_SPEED, quantized));
    }

    /** Maps a speed in {@code [0.50, 5.00]} to {@link android.widget.SeekBar} progress {@code [0..90]}. */
    public static int speedToProgress(float speed) {
        float q = clampAndQuantize(speed);
        int p = Math.round((q - MIN_SPEED) / STEP_SIZE);
        return Math.max(0, Math.min(SLIDER_MAX_PROGRESS, p));
    }

    /** Maps {@link android.widget.SeekBar} progress {@code [0..90]} to quantized speed in {@code [0.50, 5.00]}. */
    public static float progressToSpeed(int progress) {
        int clampedProgress = Math.max(0, Math.min(SLIDER_MAX_PROGRESS, progress));
        return clampAndQuantize(MIN_SPEED + clampedProgress * STEP_SIZE);
    }

    /** Steps current speed by {@code delta} (e.g. {@code ±0.10f}), quantized and clamped to {@code [0.50, 5.00]}. */
    public static float stepByDelta(float currentSpeed, float delta) {
        float base = clampAndQuantize(currentSpeed);
        if (Float.isNaN(delta)) {
            return base;
        }
        if (Float.isInfinite(delta)) {
            return delta > 0f ? MAX_SPEED : MIN_SPEED;
        }
        return clampAndQuantize(Math.max(MIN_SPEED, Math.min(MAX_SPEED, base + delta)));
    }

    /** Normalized {@code [0.0, 1.0]} progress across {@code [0.50, 5.00]}. */
    public static float normalizedProgress(float speed) {
        float q = clampAndQuantize(speed);
        return Math.max(0f, Math.min(1f, (q - MIN_SPEED) / (MAX_SPEED - MIN_SPEED)));
    }

    /**
     * Returns the matching major notch speed from {@link #NOTCH_SPEEDS} if {@code speed} sits on a
     * notch, or {@code -1f} otherwise.
     */
    public static float matchingNotch(float speed) {
        float q = clampAndQuantize(speed);
        for (float notch : NOTCH_SPEEDS) {
            if (Math.abs(notch - q) < 0.011f) {
                return notch;
            }
        }
        return -1f;
    }

    /** Formats speed cleanly ({@code 1.0×}, {@code 1.25×}, {@code 2.0×}, {@code 3.35×}, {@code 5.0×}). */
    public static String formatSpeed(float speed) {
        float q = clampAndQuantize(speed);
        int hundredths = Math.round(q * 100f);
        if (hundredths % 10 == 0) {
            return String.format(Locale.US, "%.1f×", hundredths / 100.0);
        }
        return String.format(Locale.US, "%.2f×", hundredths / 100.0);
    }
}
