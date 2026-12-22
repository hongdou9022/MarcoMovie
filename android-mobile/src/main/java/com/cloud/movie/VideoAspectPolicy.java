package com.cloud.movie;

/**
 * Pure-JVM aspect-ratio and video-scaling policy shared by fullscreen playback ({@link
 * PlaybackControls}) and inline detail playback ({@link MobileInlinePlayer}).
 *
 * <p>Guarantees:
 *
 * <ul>
 *   <li>{@link VideoOutput} layout dimensions NEVER exceed the bounded stage ({@code stageW x
 *       stageH}), eliminating {@code SurfaceView} negative-coordinate clamping and foldable
 *       tabletop bleed during center-crop ({@link #MODE_CROP}).
 *   <li>{@link MpvPlayer} drives aspect ratio natively via {@code keepaspect}, {@code
 *       video-aspect-override}, and {@code panscan} inside the full bounded stage so stretch,
 *       16:9, 4:3, and center-crop never suffer MPV double-letterboxing.
 *   <li>Media3 / SystemPlayer use native {@code VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING} on
 *       {@code SurfaceView} and centered {@code Matrix} scaling on {@code TextureView} for
 *       center-crop.
 * </ul>
 */
final class VideoAspectPolicy {
    static final int MODE_FIT = 0;
    static final int MODE_FILL_STRETCH = 1;
    static final int MODE_16_9 = 2;
    static final int MODE_4_3 = 3;
    static final int MODE_CROP = 4;

    private VideoAspectPolicy() {}

    static final class MpvProps {
        final String keepAspect;
        final String videoAspectOverride;
        final double panscan;

        MpvProps(String keepAspect, String videoAspectOverride, double panscan) {
            this.keepAspect = keepAspect;
            this.videoAspectOverride = videoAspectOverride;
            this.panscan = panscan;
        }
    }

    static final class LayoutPlan {
        final int viewWidth;
        final int viewHeight;
        final boolean useNativeCropScaling;
        final float textureScaleX;
        final float textureScaleY;
        final int playerAspectMode;

        LayoutPlan(
                int viewWidth,
                int viewHeight,
                boolean useNativeCropScaling,
                float textureScaleX,
                float textureScaleY,
                int playerAspectMode) {
            this.viewWidth = viewWidth;
            this.viewHeight = viewHeight;
            this.useNativeCropScaling = useNativeCropScaling;
            this.textureScaleX = textureScaleX;
            this.textureScaleY = textureScaleY;
            this.playerAspectMode = playerAspectMode;
        }
    }

    static int clampMode(int rawMode) {
        if (rawMode < MODE_FIT || rawMode > MODE_CROP) return MODE_FIT;
        return rawMode;
    }

    static MpvProps mpvPropsForMode(int rawMode) {
        int mode = clampMode(rawMode);
        switch (mode) {
            case MODE_FILL_STRETCH:
                return new MpvProps("no", "-1", 0.0d);
            case MODE_16_9:
                return new MpvProps("yes", "16:9", 0.0d);
            case MODE_4_3:
                return new MpvProps("yes", "4:3", 0.0d);
            case MODE_CROP:
                return new MpvProps("yes", "-1", 1.0d);
            case MODE_FIT:
            default:
                return new MpvProps("yes", "-1", 0.0d);
        }
    }

    static int[] effectiveDisplaySize(
            int width, int height, float pixelWidthHeightRatio, int unappliedRotationDegrees) {
        if (width <= 0 || height <= 0) return new int[] {0, 0};
        float par =
                pixelWidthHeightRatio > 0f && !Float.isNaN(pixelWidthHeightRatio)
                        ? pixelWidthHeightRatio
                        : 1f;
        int scaledW = Math.max(1, Math.round(width * par));
        int scaledH = height;
        int rot = ((unappliedRotationDegrees % 360) + 360) % 360;
        if (rot == 90 || rot == 270) {
            return new int[] {scaledH, scaledW};
        }
        return new int[] {scaledW, scaledH};
    }

    static LayoutPlan compute(
            int stageW,
            int stageH,
            int videoW,
            int videoH,
            int rawMode,
            boolean isMpv,
            boolean usesSurfaceView) {
        if (stageW <= 0 || stageH <= 0) return null;
        int mode = clampMode(rawMode);
        if (isMpv) {
            return new LayoutPlan(stageW, stageH, false, 1f, 1f, mode);
        }
        float stageRatio = (float) stageW / (float) stageH;
        if (mode == MODE_FILL_STRETCH) {
            return new LayoutPlan(stageW, stageH, false, 1f, 1f, MODE_FIT);
        }
        if (mode == MODE_16_9 || mode == MODE_4_3) {
            float targetRatio = mode == MODE_16_9 ? (16f / 9f) : (4f / 3f);
            int w = stageW;
            int h = stageH;
            if (stageRatio > targetRatio) {
                w = Math.max(1, Math.min(stageW, Math.round(stageH * targetRatio)));
            } else {
                h = Math.max(1, Math.min(stageH, Math.round(stageW / targetRatio)));
            }
            return new LayoutPlan(w, h, false, 1f, 1f, MODE_FIT);
        }
        if (mode == MODE_CROP) {
            if (usesSurfaceView) {
                return new LayoutPlan(stageW, stageH, true, 1f, 1f, MODE_CROP);
            }
            float sx = 1f;
            float sy = 1f;
            if (videoW > 0 && videoH > 0) {
                float videoRatio = (float) videoW / (float) videoH;
                if (videoRatio > 0f) {
                    if (stageRatio > videoRatio) {
                        sy = Math.max(1f, stageRatio / videoRatio);
                    } else {
                        sx = Math.max(1f, videoRatio / stageRatio);
                    }
                }
            }
            return new LayoutPlan(stageW, stageH, false, sx, sy, MODE_FIT);
        }
        // MODE_FIT
        if (videoW <= 0 || videoH <= 0) {
            return new LayoutPlan(stageW, stageH, false, 1f, 1f, MODE_FIT);
        }
        float videoRatio = (float) videoW / (float) videoH;
        int w = stageW;
        int h = stageH;
        if (stageRatio > videoRatio) {
            w = Math.max(1, Math.min(stageW, Math.round(stageH * videoRatio)));
        } else {
            h = Math.max(1, Math.min(stageH, Math.round(stageW / videoRatio)));
        }
        return new LayoutPlan(w, h, false, 1f, 1f, MODE_FIT);
    }
}
