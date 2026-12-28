package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Presentation only: callers own image loading, identity, actions and focus restoration. */
final class TvV17PosterCard {
    static final float FOCUS_SCALE = 1.064f;
    static final int DEFAULT_HOME_TITLE_SIZE_SP = 13;
    static final int MIN_HOME_TITLE_SIZE_SP = 11;
    static final int MAX_HOME_TITLE_SIZE_SP = 17;
    static final int HOME_TITLE_WEIGHT_NORMAL = 0;
    static final int HOME_TITLE_WEIGHT_MEDIUM = 1;
    static final int HOME_TITLE_WEIGHT_BOLD = 2;

    static int clampHomeTitleSizeSp(int sp) {
        if (sp < MIN_HOME_TITLE_SIZE_SP) return MIN_HOME_TITLE_SIZE_SP;
        if (sp > MAX_HOME_TITLE_SIZE_SP) return MAX_HOME_TITLE_SIZE_SP;
        return sp;
    }

    static int clampHomeTitleWeight(int weight) {
        if (weight <= HOME_TITLE_WEIGHT_NORMAL) return HOME_TITLE_WEIGHT_NORMAL;
        if (weight >= HOME_TITLE_WEIGHT_BOLD) return HOME_TITLE_WEIGHT_BOLD;
        return HOME_TITLE_WEIGHT_MEDIUM;
    }

    static int computeHomeCardTitleHeightDp(int sizeSp) {
        int clamped = clampHomeTitleSizeSp(sizeSp);
        return Math.max(26, Math.round(clamped * 1.55f) + 7);
    }

    /**
     * Applies the user's configured Home poster/episode card title font size and weight, returning
     * the matching title row height in pixels so larger sizes never clip CJK glyphs.
     */
    static int applyHomeCardTitleStyle(MainActivity a, TextView titleView) {
        int sizeSp =
                clampHomeTitleSizeSp(
                        a != null && a.prefs != null
                                ? a.prefs.getInt(
                                        Prefs.TV_HOME_CARD_TITLE_SIZE_SP,
                                        DEFAULT_HOME_TITLE_SIZE_SP)
                                : DEFAULT_HOME_TITLE_SIZE_SP);
        int weight =
                clampHomeTitleWeight(
                        a != null && a.prefs != null
                                ? a.prefs.getInt(
                                        Prefs.TV_HOME_CARD_TITLE_WEIGHT, HOME_TITLE_WEIGHT_NORMAL)
                                : HOME_TITLE_WEIGHT_NORMAL);
        if (titleView != null) {
            titleView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp);
            if (weight == HOME_TITLE_WEIGHT_NORMAL) {
                titleView.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
                titleView.getPaint().setFakeBoldText(false);
            } else if (weight == HOME_TITLE_WEIGHT_MEDIUM) {
                if (Build.VERSION.SDK_INT >= 28) {
                    titleView.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
                    titleView.getPaint().setFakeBoldText(false);
                } else {
                    titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                    titleView.getPaint().setFakeBoldText(false);
                }
            } else {
                if (Build.VERSION.SDK_INT >= 28) {
                    titleView.setTypeface(Typeface.create(Typeface.DEFAULT, 700, false));
                } else {
                    titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                }
                titleView.getPaint().setFakeBoldText(true);
            }
        }
        int heightDp = computeHomeCardTitleHeightDp(sizeSp);
        return a != null ? a.dp(heightDp) : heightDp;
    }

    private static final int IDLE_TITLE_COLOR = 0xff949fb0;
    private static final int FOCUSED_TITLE_COLOR = 0xfff5f5f7;
    private static final int TAG_POSTER_VIEW = 0x5f505354; // "PST"
    private static final int TAG_DOUBAN_BADGE = 0x5f444242; // "DBB"
    private static final int TAG_RIM_DRAWABLE = 0x5f52494d; // "RIM"
    private static final int TAG_OUTLINE_INSTALLED = 0x5f4f5554; // "OUT"
    private static final int TAG_LIFT_CTRL = 0x5f4c4654; // "LFT"
    private static final int TAG_PLACEHOLDER_BG = 0x5f504247; // "PBG"

    static int focusInsetPx(int artSize, int minimum) {
        return Math.max(minimum, (int) Math.ceil(artSize * (FOCUS_SCALE - 1f) * 0.5f) + 1);
    }

    static int focusedArtPixels(int restingPixels) {
        return (int) Math.ceil(restingPixels * (double) FOCUS_SCALE);
    }

    /** Keep the lifted bitmap inside the card's own compositing bounds while pressed. */
    static void padHomePoster(MainActivity a, View card, int artWidth, int artHeight) {
        int minimum = a.dp(4);
        int horizontal = focusInsetPx(artWidth, minimum);
        card.setPadding(horizontal, focusInsetPx(artHeight, minimum), horizontal, minimum);
    }

    static View resolveArtworkSurface(View card) {
        if (card == null) return null;
        if (card instanceof ViewGroup && ((ViewGroup) card).getChildCount() > 0) {
            return ((ViewGroup) card).getChildAt(0);
        }
        return card;
    }

    /** Tight 1:1 edge highlight that blooms cleanly with lift progress without detached boxes. */
    private static final class PosterRimDrawable extends Drawable {
        private final Paint idlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint contrastPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF idleRect = new RectF();
        private final RectF focusRect = new RectF();
        private final float radiusPx;
        private final float idleStrokePx;
        private final float focusStrokePx;
        private float focusProgress;

        PosterRimDrawable(float radiusPx, float idleStrokePx, float focusStrokePx) {
            this.radiusPx = radiusPx;
            this.idleStrokePx = Math.max(1f, idleStrokePx);
            this.focusStrokePx = Math.max(2f, focusStrokePx);

            idlePaint.setStyle(Paint.Style.STROKE);
            idlePaint.setStrokeWidth(this.idleStrokePx);
            idlePaint.setColor(0x12ffffff);

            focusPaint.setStyle(Paint.Style.STROKE);
            focusPaint.setStrokeWidth(this.focusStrokePx);
            focusPaint.setColor(TvV17Theme.FOCUS);
            contrastPaint.setStyle(Paint.Style.STROKE);
            contrastPaint.setStrokeWidth(this.focusStrokePx * 2f);
            contrastPaint.setColor(Color.BLACK);
        }

        void setFocusProgress(float p) {
            float clamped = Math.max(0f, Math.min(1f, p));
            if (Math.abs(clamped - focusProgress) < 0.002f) return;
            focusProgress = clamped;
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            float hIdle = idleStrokePx * 0.5f;
            idleRect.set(
                    bounds.left + hIdle,
                    bounds.top + hIdle,
                    bounds.right - hIdle,
                    bounds.bottom - hIdle);
            float hFocus = focusStrokePx * 0.5f;
            focusRect.set(
                    bounds.left + hFocus,
                    bounds.top + hFocus,
                    bounds.right - hFocus,
                    bounds.bottom - hFocus);
        }

        @Override
        public void draw(Canvas canvas) {
            float maxR = Math.min(idleRect.width(), idleRect.height()) * 0.5f;
            float idleR = Math.max(0f, Math.min(radiusPx - idleStrokePx * 0.5f, maxR));
            if (focusProgress < 0.995f) {
                idlePaint.setAlpha(Math.round(0x12 * (1f - focusProgress * 0.7f)));
                canvas.drawRoundRect(idleRect, idleR, idleR, idlePaint);
            }
            if (focusProgress > 0.005f) {
                float focusR = Math.max(0f, Math.min(radiusPx - focusStrokePx * 0.5f, maxR));
                contrastPaint.setAlpha(Math.round(182f * focusProgress));
                canvas.drawRoundRect(focusRect, focusR, focusR, contrastPaint);
                focusPaint.setAlpha(Math.round(246f * focusProgress));
                canvas.drawRoundRect(focusRect, focusR, focusR, focusPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class PosterLiftController {
        final View card;
        final View artSurface;
        final TextView title;
        final TextView badge;
        final PosterRimDrawable rim;
        final int cornerDp;
        final MotionSpring progress = new MotionSpring(0f, 17.5f, 0.002f);
        boolean reducedMotion;
        float maxTyPx;
        float liftedTzPx;
        MotionLoop.Step step;

        PosterLiftController(
                View card,
                View artSurface,
                TextView title,
                TextView badge,
                PosterRimDrawable rim,
                int cornerDp,
                float maxTyPx,
                float liftedTzPx) {
            this.card = card;
            this.artSurface = artSurface;
            this.title = title;
            this.badge = badge;
            this.rim = rim;
            this.cornerDp = cornerDp;
            this.maxTyPx = maxTyPx;
            this.liftedTzPx = liftedTzPx;
        }

        void update(
                boolean focused, boolean reduced, boolean immediate, float maxTy, float liftedTz) {
            this.maxTyPx = maxTy;
            this.liftedTzPx = liftedTz;
            reducedMotion = reduced;
            float targetP = focused ? 1f : 0f;
            if (immediate || reduced || !artSurface.isAttachedToWindow()) {
                stop();
                progress.snap(targetP);
                apply(targetP);
                return;
            }
            progress.target(targetP);
            if (!progress.step(0f)) {
                stop();
                apply(progress.value);
                return;
            }
            apply(progress.value);
            if (step == null) {
                step =
                        dt -> {
                            if (!card.isAttachedToWindow() || !artSurface.isAttachedToWindow()) {
                                step = null;
                                return false;
                            }
                            boolean moving = progress.step(dt);
                            apply(progress.value);
                            if (!moving) step = null;
                            return moving;
                        };
                MotionLoop.add(step);
            }
        }

        void apply(float p) {
            float clamped = Math.max(0f, Math.min(1f, p));
            float lift = reducedMotion ? 0f : clamped;
            float scale = 1f + (FOCUS_SCALE - 1f) * lift;
            if (Math.abs(artSurface.getScaleX() - scale) > 0.0005f) {
                artSurface.setScaleX(scale);
            }
            if (Math.abs(artSurface.getScaleY() - scale) > 0.0005f) {
                artSurface.setScaleY(scale);
            }
            if (Build.VERSION.SDK_INT >= 21) {
                float tz = liftedTzPx * lift;
                if (Math.abs(card.getTranslationZ() - tz) > 0.05f) {
                    card.setTranslationZ(tz);
                }
            }
            if (rim != null) {
                rim.setFocusProgress(clamped);
            }
            if (title != null) {
                int textColor =
                        FocusMotion.lerpColor(IDLE_TITLE_COLOR, FOCUSED_TITLE_COLOR, clamped);
                if (title.getCurrentTextColor() != textColor) {
                    title.setTextColor(textColor);
                }
            }
            if (badge != null && badge.getVisibility() == View.VISIBLE) {
                float badgeAlpha = 0.82f + 0.18f * clamped;
                if (Math.abs(badge.getAlpha() - badgeAlpha) > 0.005f) {
                    badge.setAlpha(badgeAlpha);
                }
            }
            if (card instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) card;
                float ty = maxTyPx * lift;
                for (int i = 1, n = vg.getChildCount(); i < n; i++) {
                    View child = vg.getChildAt(i);
                    if (child != null && Math.abs(child.getTranslationY() - ty) > 0.05f) {
                        child.setTranslationY(ty);
                    }
                }
            }
        }

        void stop() {
            if (step != null) {
                MotionLoop.remove(step);
                step = null;
            }
        }
    }

    static void bindArtworkContainer(View wrap, ImageView art) {
        if (wrap == null || art == null) return;
        wrap.setTag(TAG_POSTER_VIEW, art);
        Drawable wrapBg = wrap.getBackground();
        if (wrapBg != null && wrap.getTag(TAG_PLACEHOLDER_BG) == null) {
            wrap.setTag(TAG_PLACEHOLDER_BG, wrapBg);
        }
    }

    static void artwork(MainActivity a, ImageView art) {
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Drawable bg =
                TvV17Surface.rounded(TvV17Theme.CARD_PLACEHOLDER, a.dp(12), Color.TRANSPARENT, 0);
        art.setBackground(bg);
        art.setTag(TAG_PLACEHOLDER_BG, bg);
        art.setClipToOutline(true);
    }

    /**
     * Returns true when {@code bitmap} is an opaque poster (RGB_565 or no alpha channel) that
     * completely covers a {@code CENTER_CROP} artwork slot, allowing the rounded placeholder
     * background underneath to be temporarily hidden to cut Mali GPU fragment overdraw.
     */
    static boolean isOpaqueCoverBitmap(android.graphics.Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        return bitmap.getConfig() == android.graphics.Bitmap.Config.RGB_565 || !bitmap.hasAlpha();
    }

    static boolean shouldClearPlaceholderBackground(
            boolean opaqueBitmap, ImageView.ScaleType scaleType) {
        return opaqueBitmap && scaleType == ImageView.ScaleType.CENTER_CROP;
    }

    /** Hides redundant rounded-rect placeholder overdraw once an opaque poster bitmap is bound. */
    static void onPosterBitmapBound(ImageView art, android.graphics.Bitmap bitmap) {
        if (art == null
                || !shouldClearPlaceholderBackground(
                        isOpaqueCoverBitmap(bitmap), art.getScaleType())) {
            return;
        }
        Drawable artBg = art.getBackground();
        if (artBg != null) {
            if (art.getTag(TAG_PLACEHOLDER_BG) == null) art.setTag(TAG_PLACEHOLDER_BG, artBg);
            art.setBackground(null);
        }
        android.view.ViewParent parent = art.getParent();
        if (parent instanceof View) {
            View wrap = (View) parent;
            if (wrap.getTag(TAG_POSTER_VIEW) == art) {
                Drawable wrapBg = wrap.getBackground();
                if (wrapBg != null) {
                    if (wrap.getTag(TAG_PLACEHOLDER_BG) == null) {
                        wrap.setTag(TAG_PLACEHOLDER_BG, wrapBg);
                    }
                    wrap.setBackground(null);
                }
            }
        }
    }

    /** Restores the stashed placeholder background when a poster slot is cleared or unbound. */
    static void onPosterBitmapCleared(ImageView art) {
        if (art == null) return;
        android.view.ViewParent parent = art.getParent();
        if (parent instanceof View) {
            View wrap = (View) parent;
            if (wrap.getTag(TAG_POSTER_VIEW) == art) {
                Object saved = wrap.getTag(TAG_PLACEHOLDER_BG);
                if (saved instanceof Drawable && wrap.getBackground() == null) {
                    wrap.setBackground((Drawable) saved);
                    return;
                }
            }
        }
        Object savedArt = art.getTag(TAG_PLACEHOLDER_BG);
        if (savedArt instanceof Drawable && art.getBackground() == null) {
            art.setBackground((Drawable) savedArt);
        }
    }

    /**
     * Single-pill rating badge that opts out of offscreen {@code saveLayerAlpha} FBO passes when
     * dimmed to {@code 0.82f} on unfocused cards, preserving identical visual fade on Mali GPUs.
     */
    static final class NonOverlappingBadgeTextView extends TextView {
        NonOverlappingBadgeTextView(android.content.Context context) {
            super(context);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }
    }

    /** Creates a consistent, sleek top-right Douban rating badge pill over poster artwork. */
    static TextView createDoubanBadge(MainActivity a) {
        TextView badge = new NonOverlappingBadgeTextView(a);
        badge.setText("");
        badge.setTextColor(0xfffbbf24);
        badge.setTextSize(10.5f);
        badge.setFontFeatureSettings("kern");
        badge.setTag("card-douban-score");
        badge.setTypeface(null, Typeface.BOLD);
        badge.setSingleLine(true);
        badge.setIncludeFontPadding(false);
        badge.setPadding(a.dp(6), a.dp(2.5f), a.dp(6), a.dp(2.5f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xd010141c);
        bg.setCornerRadius(a.dp(6));
        bg.setStroke(Math.max(1, a.dp(0.8f)), 0x44fbbf24);
        badge.setBackground(bg);
        badge.setVisibility(View.GONE);
        return badge;
    }

    static void attachDoubanBadge(MainActivity a, FrameLayout container, Cms.Video video) {
        attachDoubanBadge(a, container, video, 0);
    }

    static void attachDoubanBadge(
            MainActivity a, FrameLayout container, Cms.Video video, int scopeToken) {
        if (a == null || container == null || video == null) return;
        TextView badge = createDoubanBadge(a);
        FrameLayout.LayoutParams lp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        lp.topMargin = a.dp(6);
        lp.rightMargin = a.dp(6);
        container.addView(badge, lp);
        container.setTag(TAG_DOUBAN_BADGE, badge);
        DoubanScoreRepository.bindBadge(a, badge, video, scopeToken);
    }

    static FrameLayout wrapArtworkWithDoubanBadge(
            MainActivity a, ImageView art, Cms.Video video, boolean showBadge) {
        return wrapArtworkWithDoubanBadge(a, art, video, showBadge, 0);
    }

    static FrameLayout wrapArtworkWithDoubanBadge(
            MainActivity a, ImageView art, Cms.Video video, boolean showBadge, int scopeToken) {
        FrameLayout wrap = new FrameLayout(a);
        wrap.setClipChildren(true);
        wrap.addView(art, new FrameLayout.LayoutParams(-1, -1));
        wrap.setTag(TAG_POSTER_VIEW, art);
        if (showBadge && video != null) {
            attachDoubanBadge(a, wrap, video, scopeToken);
        }
        return wrap;
    }

    /** Finds the underlying poster ImageView even when wrapped inside a badge FrameLayout. */
    static ImageView findPosterView(View root) {
        if (root == null) return null;
        if (root instanceof ImageView) return (ImageView) root;
        Object tagged = root.getTag(TAG_POSTER_VIEW);
        if (tagged instanceof ImageView) return (ImageView) tagged;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = findPosterView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Finds the Douban rating badge TextView attached to a poster card, if present. */
    static TextView findDoubanBadge(View root) {
        if (root == null) return null;
        if (root instanceof TextView && "card-douban-score".equals(root.getTag())) {
            return (TextView) root;
        }
        Object tagged = root.getTag(TAG_DOUBAN_BADGE);
        if (tagged instanceof TextView) return (TextView) tagged;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findDoubanBadge(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Unbinds both the nested poster {@link ImageView} and any Douban rating badge inside a card so
     * late image or rating callbacks cannot backfill offscreen cards or leak views. Preserves
     * {@code card.getTag()} focus identity and the badge's {@code "card-douban-score"} tag.
     */
    static void unbindCard(View card) {
        if (card == null) return;
        Object ctrl = card.getTag(TAG_LIFT_CTRL);
        if (ctrl instanceof PosterLiftController) {
            ((PosterLiftController) ctrl).stop();
        }
        ImageView poster = findPosterView(card);
        if (poster != null) {
            ImageLoader.unbind(poster);
        }
        TextView badge = findDoubanBadge(card);
        if (badge != null) {
            DoubanScoreRepository.unbindBadge(badge);
        }
    }

    static boolean shouldSnapPosterLift(int sdkInt, boolean reducedMotion, boolean rapidKeyBurst) {
        return reducedMotion || (sdkInt <= 28 && rapidKeyBurst);
    }

    static void focus(MainActivity a, View card, TextView title, boolean focused) {
        focus(a, card, title, focused, 12);
    }

    static void focus(MainActivity a, View card, TextView title, boolean focused, int cornerDp) {
        if (card == null || a == null) return;
        Object existingCtrl = card.getTag(TAG_LIFT_CTRL);
        if (existingCtrl instanceof PosterLiftController) {
            PosterLiftController ctrl = (PosterLiftController) existingCtrl;
            if (ctrl.cornerDp == cornerDp && (title == null || ctrl.title == title)) {
                boolean rapidKeyBurst =
                        a.current != null
                                && a.current.home
                                && a.current.retainedHome != null
                                && a.current.retainedHome.isRapidKeyNavigating();
                boolean immediate =
                        shouldSnapPosterLift(Build.VERSION.SDK_INT, a.reduced, rapidKeyBurst);
                ctrl.update(focused, a.reduced, immediate, ctrl.maxTyPx, ctrl.liftedTzPx);
                return;
            }
        }
        if (existingCtrl == null) {
            card.animate().cancel();
            if (card.getScaleX() != 1f) card.setScaleX(1f);
            if (card.getScaleY() != 1f) card.setScaleY(1f);
            if (card.getBackground() != null) card.setBackground(null);
            if (card instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) card;
                if (vg.getClipChildren()) vg.setClipChildren(false);
                if (vg.getClipToPadding()) vg.setClipToPadding(false);
            }
        }
        if (card.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) card.getParent();
            if (parent.getClipChildren() || parent.getClipToPadding()) {
                String cls = parent.getClass().getName();
                if (!cls.contains("RecyclerView")) {
                    if (parent.getClipChildren()) parent.setClipChildren(false);
                    if (parent.getClipToPadding()) parent.setClipToPadding(false);
                }
            }
        }

        View artSurface = resolveArtworkSurface(card);

        final int radiusPx = Math.max(1, a.dp(cornerDp));
        FocusMotion.State fmState = FocusMotion.state(card);
        fmState.gain = FOCUS_SCALE;
        fmState.radiusPx = radiusPx;

        if (Build.VERSION.SDK_INT >= 21) {
            if (card != artSurface && card.getOutlineProvider() != null) {
                card.setOutlineProvider(null);
            }
            if (artSurface.getTag(TAG_OUTLINE_INSTALLED) == null) {
                artSurface.setTag(TAG_OUTLINE_INSTALLED, Boolean.TRUE);
                artSurface.setClipToOutline(true);
                // Deduplicate rounded-rect outline clip when artwork is wrapped in a FrameLayout
                // so Mali/HWUI runs 1 rounded clip per poster card instead of 2 identical clips.
                if (artSurface instanceof ViewGroup) {
                    ImageView innerArt = findPosterView(artSurface);
                    if (innerArt != null && innerArt != artSurface) {
                        Drawable placeholder = innerArt.getBackground();
                        if (placeholder == null
                                && innerArt.getTag(TAG_PLACEHOLDER_BG) instanceof Drawable) {
                            placeholder = (Drawable) innerArt.getTag(TAG_PLACEHOLDER_BG);
                        }
                        if (placeholder != null && artSurface.getTag(TAG_PLACEHOLDER_BG) == null) {
                            artSurface.setTag(TAG_PLACEHOLDER_BG, placeholder);
                        }
                        boolean alreadyOpaque = false;
                        Drawable curDrawable = innerArt.getDrawable();
                        if (curDrawable instanceof android.graphics.drawable.BitmapDrawable) {
                            alreadyOpaque =
                                    shouldClearPlaceholderBackground(
                                            isOpaqueCoverBitmap(
                                                    ((android.graphics.drawable.BitmapDrawable)
                                                                    curDrawable)
                                                            .getBitmap()),
                                            innerArt.getScaleType());
                        }
                        if (!alreadyOpaque
                                && artSurface.getBackground() == null
                                && placeholder != null) {
                            artSurface.setBackground(placeholder);
                        } else if (alreadyOpaque && artSurface.getBackground() != null) {
                            artSurface.setBackground(null);
                        }
                        if (innerArt.getBackground() != null) innerArt.setBackground(null);
                        if (innerArt.getClipToOutline()) innerArt.setClipToOutline(false);
                    }
                }
                artSurface.setOutlineProvider(
                        new ViewOutlineProvider() {
                            @Override
                            public void getOutline(View view, Outline outline) {
                                int w = Math.max(1, view.getWidth());
                                int h = Math.max(1, view.getHeight());
                                outline.setRoundRect(0, 0, w, h, radiusPx);
                                outline.setAlpha(0f);
                            }
                        });
                if (Build.VERSION.SDK_INT >= 28) {
                    artSurface.setOutlineAmbientShadowColor(Color.TRANSPARENT);
                    artSurface.setOutlineSpotShadowColor(Color.TRANSPARENT);
                }
            }
        }

        PosterRimDrawable rim = null;
        if (Build.VERSION.SDK_INT >= 23) {
            Object existingRim = artSurface.getTag(TAG_RIM_DRAWABLE);
            if (existingRim instanceof PosterRimDrawable) {
                rim = (PosterRimDrawable) existingRim;
            } else {
                rim = new PosterRimDrawable(radiusPx, a.dp(0.8f), a.dp(1.9f));
                artSurface.setTag(TAG_RIM_DRAWABLE, rim);
                artSurface.setForeground(rim);
            }
        }

        boolean reduced = FocusMotion.isReducedMotion(a);
        TextView badge = findDoubanBadge(card);
        float maxTy = a.dp(4.5f);
        float liftedTz = a.dp(4);
        PosterLiftController ctrl =
                (existingCtrl instanceof PosterLiftController
                                && ((PosterLiftController) existingCtrl).artSurface == artSurface
                                && ((PosterLiftController) existingCtrl).rim == rim
                                && ((PosterLiftController) existingCtrl).cornerDp == cornerDp)
                        ? (PosterLiftController) existingCtrl
                        : new PosterLiftController(
                                card, artSurface, title, badge, rim, cornerDp, maxTy, liftedTz);
        if (ctrl != existingCtrl) {
            if (existingCtrl instanceof PosterLiftController) {
                ((PosterLiftController) existingCtrl).stop();
            }
            card.setTag(TAG_LIFT_CTRL, ctrl);
        }
        boolean rapidKeyBurst =
                a.current != null
                        && a.current.home
                        && a.current.retainedHome != null
                        && a.current.retainedHome.isRapidKeyNavigating();
        boolean immediate = shouldSnapPosterLift(Build.VERSION.SDK_INT, reduced, rapidKeyBurst);
        ctrl.update(focused, reduced, immediate, maxTy, liftedTz);
    }
}
