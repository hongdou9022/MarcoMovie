// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A first-run cinema welcome and five-page guide. Only the guide can leave for Home. */
final class TvCompactSetup extends FrameLayout {
    interface Actions {
        void onNavigate(int direction, boolean manual);

        void onEnterHome();
    }

    private static final int INK = 0xfff5f6fa;
    private static final int MUTED = 0xffb6bdcb;
    private static final int ACCENT = 0xffe5c6b2;
    private static final int FOCUS_INK = 0xff111824;
    private final boolean zh;
    private final boolean reducedMotion;
    private final boolean reduceTransparency;
    // A 368dp-wide CTA at 1.018x grows by at most 3.32dp on either side.
    private static final float EXIT_FOCUS_SCALE = 1.018f;
    private static final int EXIT_FOCUS_GUTTER_DP = 6;
    private final float scale;
    private final Actions actions;
    private final ScrollView scroll;
    private final FrameLayout artwork;
    private final ImageView[] scenes = new ImageView[2];
    private final LinearLayout stack;
    private final TvSetupGuide.WelcomeKeys welcomeKeys = new TvSetupGuide.WelcomeKeys();
    private final TextView indicator;
    private final TextView title;
    private final TextView subtitle;
    private final Button exit;
    private final LinearLayout actionsColumn;
    private final FrameLayout pinnedExitHost;
    private final TextView navHint;
    private final LinearLayout rail;
    private final TvGuideDemoView wideDemo;
    private final TvGuideDemoView compactDemo;
    private final TextView[] stepLabels = new TextView[3];
    private final View[] segments = new View[TvSetupGuide.COUNT];
    private final Runnable advance = this::advanceIfIdle;
    private final Runnable initialFocus = this::focusInitialAction;
    private int step;
    private int activeScene;
    private long armedKeyDown = -1;
    private boolean hasPage;
    private boolean tookControl;
    private boolean gaveInitialFocus;
    private boolean welcomeShowing;
    private boolean welcomePainted;
    private WelcomeStage welcomeStage;
    private ValueAnimator welcomeBreath;
    private boolean requestGuideAfterDraw;
    private final Runnable enterAfterFirstDraw = this::enterFirstGuide;
    private Runnable markWelcome;

    TvCompactSetup(
            Context context,
            boolean zh,
            float scale,
            boolean reducedMotion,
            boolean reduceTransparency,
            Actions actions) {
        super(context);
        this.zh = zh;
        this.scale = scale;
        this.reducedMotion = reducedMotion;
        this.reduceTransparency = reduceTransparency;
        this.actions = actions;
        setTag("tv-setup-carousel");
        setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        reduceTransparency
                                ? new int[] {0xff101115, 0xff101115}
                                : new int[] {0xff101115, 0xff131115, 0xff171314}));

        artwork = new FrameLayout(context);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        artwork.setVisibility(GONE);
        addView(artwork, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        for (int i = 0; i < scenes.length; i++) {
            ImageView frame = new ImageView(context);
            frame.setScaleType(ImageView.ScaleType.CENTER_CROP);
            frame.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            frame.setAlpha(0f);
            artwork.addView(
                    frame, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            scenes[i] = frame;
        }

        wideDemo = new TvGuideDemoView(context, zh);
        wideDemo.setVisibility(GONE);
        addView(
                wideDemo,
                new LayoutParams(dp(400), dp(302), Gravity.RIGHT | Gravity.CENTER_VERTICAL));

        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        scroll.setClipToPadding(true);
        scroll.setPadding(dp(28), dp(23), dp(28), dp(23));
        scroll.setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // A fill-viewport stage centers its wrap-content child, but grows on a large-font TV.
        FrameLayout viewport = new FrameLayout(context);
        scroll.addView(
                viewport,
                new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        stack =
                new LinearLayout(context) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        int limit =
                                MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED
                                        ? dp(430)
                                        : Math.min(MeasureSpec.getSize(w), dp(430));
                        super.onMeasure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY), h);
                    }
                };
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setGravity(Gravity.START);
        viewport.addView(
                stack,
                new LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Use the product's supplied dark-background combination mark, not a system font.
        ImageView brand = new ImageView(context);
        brand.setImageResource(R.drawable.tv_setup_brand_lockup);
        brand.setScaleType(ImageView.ScaleType.FIT_START);
        brand.setContentDescription("MarcoMovie");
        brand.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        LinearLayout.LayoutParams brandSize =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(47));
        stack.addView(brand, brandSize);
        indicator = label(12, ACCENT, true);
        indicator.setLetterSpacing(.08f);
        indicator.setTag("tv-setup-indicator");
        stack.addView(indicator, match(16));

        title = label(39, INK, true);
        title.setTag("tv-setup-title");
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        stack.addView(title, match(12));
        subtitle = label(16, MUTED, false);
        subtitle.setLineSpacing(dp(3), 1f);
        stack.addView(subtitle, match(9));

        for (int i = 0; i < stepLabels.length; i++) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView number = label(12, ACCENT, true);
            number.setText("0" + (i + 1));
            number.setMinWidth(dp(28));
            number.setPadding(0, 0, dp(6), 0);
            row.addView(
                    number,
                    new LinearLayout.LayoutParams(
                            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            TextView stepLabel = label(14, INK, false);
            stepLabel.setTag("tv-setup-instruction-" + i);
            row.addView(stepLabel, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            stepLabels[i] = stepLabel;
            stack.addView(row, match(i == 0 ? 13 : 6));
        }
        compactDemo = new TvGuideDemoView(context, zh);
        compactDemo.setVisibility(GONE);
        LinearLayout.LayoutParams demoSize =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(211));
        demoSize.topMargin = dp(6);
        stack.addView(compactDemo, demoSize);

        actionsColumn =
                new LinearLayout(context) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        int limit =
                                MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED
                                        ? dp(368)
                                        : Math.min(MeasureSpec.getSize(w), dp(368));
                        super.onMeasure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY), h);
                    }
                };
        actionsColumn.setOrientation(LinearLayout.VERTICAL);
        // Reserve real layout space for the focus transform instead of disabling scroll clipping:
        // the wide layout clips at its left safe-area edge, and compact mode has a pinned footer.
        int focusGutter = dp(EXIT_FOCUS_GUTTER_DP);
        actionsColumn.setPadding(focusGutter, focusGutter, focusGutter, focusGutter);
        actionsColumn.setClipToPadding(false);
        stack.addView(actionsColumn, match(19));
        exit = action(context, true);
        exit.setTag("tv-setup-skip");
        exit.setOnClickListener(
                v -> {
                    takeControl();
                    actions.onEnterHome();
                });
        actionsColumn.addView(exit, match(0));

        rail = new LinearLayout(context);
        rail.setOrientation(LinearLayout.HORIZONTAL);
        rail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < segments.length; i++) {
            View segment = new View(context);
            segment.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            segments[i] = segment;
            LinearLayout.LayoutParams part = new LinearLayout.LayoutParams(0, dp(3), 1f);
            if (i > 0) part.leftMargin = dp(5);
            rail.addView(segment, part);
        }
        LinearLayout.LayoutParams railSize = new LinearLayout.LayoutParams(dp(108), dp(3));
        railSize.topMargin = dp(20);
        stack.addView(rail, railSize);
        navHint = label(12, MUTED, false);
        navHint.setText(zh ? "左右换页 · 确认进入首页" : "Left or right to browse · OK to go Home");
        stack.addView(navHint, match(9));

        pinnedExitHost = new FrameLayout(context);
        pinnedExitHost.setVisibility(GONE);
        pinnedExitHost.setBackgroundColor(0xff101115);
        pinnedExitHost.setPadding(dp(34), dp(8), dp(34), dp(17));
        // The pinned action can grow after the first measure when a large label wraps.
        pinnedExitHost.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (v.getVisibility() != VISIBLE) return;
                    int bottom = Math.max(dp(87), b - t);
                    if (bottom != scroll.getPaddingBottom()) {
                        scroll.setPadding(
                                scroll.getPaddingLeft(),
                                scroll.getPaddingTop(),
                                scroll.getPaddingRight(),
                                bottom);
                    }
                });
        addView(
                pinnedExitHost,
                new LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        int id = exit.getId();
        exit.setNextFocusUpId(id);
        exit.setNextFocusDownId(id);
        exit.setNextFocusLeftId(id);
        exit.setNextFocusRightId(id);
        exit.setOnKeyListener(
                (v, key, e) -> {
                    if (key != KeyEvent.KEYCODE_DPAD_CENTER
                            && key != KeyEvent.KEYCODE_ENTER
                            && key != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
                    if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                        armedKeyDown = e.getDownTime();
                    } else if (e.getAction() == KeyEvent.ACTION_UP) {
                        boolean fire =
                                armedKeyDown == e.getDownTime() && !e.isCanceled() && v.hasFocus();
                        armedKeyDown = -1;
                        if (fire) v.performClick();
                    }
                    return true;
                });
    }

    void takeControl() {
        tookControl = true;
        removeCallbacks(advance);
    }

    void showFirstWelcome(Runnable afterFirstDraw) {
        welcomeShowing = true;
        welcomePainted = false;
        requestGuideAfterDraw = false;
        markWelcome = afterFirstDraw;
        removeCallbacks(advance);
        exit.clearFocus();
        scroll.setVisibility(GONE);
        artwork.setVisibility(GONE);
        wideDemo.setVisibility(GONE);
        pinnedExitHost.setVisibility(GONE);
        welcomeStage = new WelcomeStage();
        addView(
                welcomeStage,
                new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    boolean interceptWelcomeKey(KeyEvent event) {
        if (event == null) return false;
        TvSetupGuide.WelcomeKeys.Decision decision =
                welcomeKeys.dispatch(
                        welcomeShowing && !requestGuideAfterDraw,
                        event.getKeyCode(),
                        event.getAction(),
                        event.getRepeatCount(),
                        event.getDeviceId(),
                        event.getDownTime());
        if (decision == TvSetupGuide.WelcomeKeys.Decision.OPEN_GUIDE) return enterFirstGuide();
        return decision == TvSetupGuide.WelcomeKeys.Decision.CONSUME
                || (welcomeShowing
                        && requestGuideAfterDraw
                        && TvSetupGuide.WelcomeKeys.isAppKey(event.getKeyCode()));
    }

    boolean enterFirstGuide() {
        if (!welcomeShowing) return false;
        // A key arriving just before the first frame should still work, but record "seen"
        // only during a draw in a focused, visible window.
        if (!welcomePainted) {
            requestGuideAfterDraw = true;
            invalidate();
            return true;
        }
        showStep(0, true);
        return true;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (welcomeShowing
                && !welcomePainted
                && isShown()
                && hasWindowFocus()
                && getWidth() > 0
                && getHeight() > 0) {
            welcomePainted = true;
            Runnable seen = markWelcome;
            markWelcome = null;
            if (seen != null) seen.run();
            if (requestGuideAfterDraw) post(enterAfterFirstDraw);
            else updateWelcomeBreath();
        }
    }

    void showStep(int position, boolean animate) {
        boolean leavingWelcome = welcomeShowing;
        welcomeShowing = false;
        markWelcome = null;
        if (leavingWelcome) {
            removeCallbacks(enterAfterFirstDraw);
            requestGuideAfterDraw = false;
            updateWelcomeBreath();
            removeView(welcomeStage);
            welcomeStage = null;
            scroll.setVisibility(VISIBLE);
            configureViewport(getWidth(), getHeight());
            // Only now can the guide's single action enter the focus tree.
            focusInitialAction();
            if (!gaveInitialFocus) post(initialFocus);
        }
        if (step != position && pinnedExitHost.getVisibility() == VISIBLE) scroll.scrollTo(0, 0);
        step = position;
        TvSetupGuide.Page page = TvSetupGuide.page(step);
        armedKeyDown = -1;
        indicator.setText("0" + (step + 1) + " / 0" + segments.length + "   " + page.eyebrow(zh));
        title.setText(page.title(zh));
        subtitle.setText(page.summary(zh));
        for (int i = 0; i < stepLabels.length; i++) {
            stepLabels[i].setText(page.stepText(zh, i));
        }
        boolean last = position == TvSetupGuide.COUNT - 1;
        exit.setText(last ? (zh ? "进入首页" : "Go to Home") : (zh ? "跳过，进入首页" : "Skip to Home"));
        boolean showMotion = !motionOff() && !accessibilityActive();
        wideDemo.setPage(page, showMotion);
        compactDemo.setPage(page, showMotion);
        for (int i = 0; i < segments.length; i++) {
            segments[i].setBackground(
                    new ContinuousChrome(
                            dp(2),
                            0f,
                            i == step ? ACCENT : 0xff58545a,
                            i == step ? ACCENT : 0xff58545a));
        }

        // Keep the only focused control attached; page changes cannot invent focus targets.
        changeScene(animate);
        if (animate && !motionOff() && !accessibilityActive()) {
            for (View copy : new View[] {indicator, title, subtitle}) {
                copy.animate().cancel();
                copy.setAlpha(.58f);
                copy.setTranslationX(dp(8));
                copy.animate().alpha(1f).translationX(0f).setDuration(225L).start();
            }
        }
        reschedule();
    }

    private void changeScene(boolean animate) {
        if (reduceTransparency) return;
        boolean fade = hasPage && animate && !motionOff() && !accessibilityActive();
        ImageView previous = scenes[activeScene];
        if (hasPage) activeScene = 1 - activeScene;
        ImageView next = scenes[activeScene];
        previous.animate().cancel();
        next.animate().cancel();
        next.bringToFront();
        next.setImageResource(
                step == 1 || step == 3
                        ? R.drawable.tv_setup_cinema_source
                        : R.drawable.tv_setup_cinema_welcome);
        next.setPivotX(artwork.getWidth() * .84f);
        next.setPivotY(artwork.getHeight() * .46f);
        next.setScaleX(sceneScale());
        next.setScaleY(sceneScale());
        int shade = new int[] {0xffffffff, 0xffe6e8ff, 0xffffe3d0, 0xfff4d5bd, 0xffe9d6f4}[step];
        next.setColorFilter(shade, android.graphics.PorterDuff.Mode.MULTIPLY);
        if (fade) {
            // Previous scene persists under the incoming scene, preventing a black flash.
            previous.setAlpha(1f);
            next.setAlpha(0f);
            next.animate().alpha(1f).setDuration(420L).start();
        } else {
            previous.setAlpha(0f);
            next.setAlpha(1f);
        }
        hasPage = true;
    }

    private float sceneScale() {
        return new float[] {1f, 1.053f, 1.10f, 1.16f, 1.07f}[step];
    }

    /** A full-screen scene, not a sixth guide page. No actionable descendants. */
    private final class WelcomeStage extends FrameLayout {
        private final ImageView lockup;
        private final TextView prompt;

        WelcomeStage() {
            super(TvCompactSetup.this.getContext());
            setTag("tv-setup-welcome");
            setBackgroundColor(0xff101115);
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            if (!reduceTransparency) {
                ImageView light = new ImageView(getContext());
                light.setImageResource(R.drawable.tv_setup_cinema_welcome);
                light.setScaleType(ImageView.ScaleType.CENTER_CROP);
                light.setAlpha(.46f);
                light.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                addView(
                        light,
                        new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
            lockup = new ImageView(getContext());
            lockup.setImageResource(R.drawable.tv_setup_brand_lockup);
            lockup.setScaleType(ImageView.ScaleType.FIT_CENTER);
            lockup.setContentDescription("MarcoMovie");
            lockup.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            addView(lockup, new LayoutParams(0, 0, Gravity.CENTER));
            prompt = label(16f, 0xffaeaca8, false);
            prompt.setTag("tv-setup-welcome-prompt");
            prompt.setGravity(Gravity.CENTER);
            prompt.setText(zh ? "按任意键进入首次引导" : "Press any button to start the guide");
            addView(
                    prompt,
                    new LayoutParams(
                            LayoutParams.MATCH_PARENT,
                            LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int h = MeasureSpec.getSize(hSpec);
            LayoutParams word = (LayoutParams) lockup.getLayoutParams();
            word.width = Math.min(dp(720), Math.round(w * .67f));
            word.height = Math.round(h * .31f);
            LayoutParams text = (LayoutParams) prompt.getLayoutParams();
            text.leftMargin = text.rightMargin = Math.round(w * .12f);
            text.bottomMargin = Math.min(Math.max(dp(26), Math.round(h * .095f)), h / 4);
            super.onMeasure(wSpec, hSpec);
        }
    }

    private void updateWelcomeBreath() {
        boolean enabled =
                welcomeStage != null
                        && welcomeShowing
                        && welcomePainted
                        && UiCompat.isAttached(this)
                        && isShown()
                        && hasWindowFocus()
                        && getWindowVisibility() == VISIBLE
                        && !motionOff()
                        && !accessibilityActive();
        if (!enabled) {
            if (welcomeBreath != null) {
                welcomeBreath.cancel();
                welcomeBreath = null;
            }
            if (welcomeStage != null) welcomeStage.prompt.setAlpha(1f);
            return;
        }
        if (welcomeBreath != null) return;
        welcomeBreath = ValueAnimator.ofFloat(1f, .82f);
        welcomeBreath.setDuration(2_250L);
        welcomeBreath.setRepeatCount(ValueAnimator.INFINITE);
        welcomeBreath.setRepeatMode(ValueAnimator.REVERSE);
        welcomeBreath.setInterpolator(new AccelerateDecelerateInterpolator());
        welcomeBreath.addUpdateListener(
                animation -> {
                    if (welcomeStage != null)
                        welcomeStage.prompt.setAlpha((float) animation.getAnimatedValue());
                });
        welcomeBreath.start();
    }

    private void focusInitialAction() {
        if (!welcomeShowing && !gaveInitialFocus && UiCompat.isAttached(this)) {
            gaveInitialFocus = exit.requestFocus();
        }
    }

    private boolean accessibilityActive() {
        AccessibilityManager manager =
                (AccessibilityManager) getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        return manager != null && manager.isEnabled();
    }

    private boolean motionOff() {
        return reducedMotion
                || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled());
    }

    private boolean canAdvance() {
        return TvSetupGuide.canAdvance(
                step,
                tookControl,
                motionOff(),
                accessibilityActive(),
                !welcomeShowing
                        && UiCompat.isAttached(this)
                        && isShown()
                        && hasWindowFocus()
                        && getWindowVisibility() == VISIBLE);
    }

    private void reschedule() {
        removeCallbacks(advance);
        if (canAdvance()) postDelayed(advance, TvSetupGuide.IDLE_ADVANCE_MS);
    }

    private void advanceIfIdle() {
        if (canAdvance()) actions.onNavigate(1, false);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (welcomeShowing) return super.dispatchKeyEvent(event);
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) takeControl();
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                actions.onNavigate(key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1, true);
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                int direction = key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
                if (scroll.canScrollVertically(direction)) {
                    if (motionOff() || accessibilityActive())
                        scroll.scrollBy(0, dp(80) * direction);
                    else scroll.smoothScrollBy(0, dp(80) * direction);
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (!welcomeShowing && event.getActionMasked() == MotionEvent.ACTION_DOWN) takeControl();
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(initialFocus);
        reschedule();
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && welcomeShowing && !welcomePainted) invalidate();
        updateWelcomeBreath();
        reschedule();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        // A paused Activity must not tick behind its window.
        if (advance != null) {
            if (visibility == VISIBLE) reschedule();
            else removeCallbacks(advance);
        }
        updateWelcomeBreath();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        configureViewport(w, h);
        for (ImageView scene : scenes) {
            scene.setPivotX(w * .84f);
            scene.setPivotY(h * .46f);
        }
    }

    private void configureViewport(int w, int h) {
        if (welcomeShowing) return;
        // Do not let artwork compete with text on short, narrow or large-text screens.
        boolean showScene =
                !reduceTransparency
                        && w >= dp(760)
                        && h >= dp(390)
                        && w * 10 >= h * 14
                        && scale <= 1.3f
                        && getResources().getConfiguration().fontScale <= 1.3f;
        artwork.setVisibility(showScene ? VISIBLE : GONE);
        boolean landscape =
                w >= dp(760)
                        && h >= dp(390)
                        && w * 10 >= h * 14
                        && getResources().getConfiguration().fontScale <= 1.3f;
        wideDemo.setVisibility(landscape ? VISIBLE : GONE);
        compactDemo.setVisibility(!landscape ? VISIBLE : GONE);
        reflowExit(landscape);
        // The pinned host may have been hidden by the exclusive welcome stage.
        pinnedExitHost.setVisibility(landscape ? GONE : VISIBLE);
        navHint.setText(
                landscape
                        ? (zh ? "左右换页 · 确认进入首页" : "Left or right to browse · OK to go Home")
                        : (zh ? "左右换页 · 上下滚动" : "Left or right to browse · Up or down to scroll"));
        if (landscape) {
            // The artwork and the demonstration don't allocate left-column space.
            LayoutParams stage = (LayoutParams) wideDemo.getLayoutParams();
            int demoW = Math.round(w * .445f), demoH = Math.min(dp(324), Math.round(h * .64f));
            int margin = Math.round(w * .04f);
            if (stage.width != demoW || stage.height != demoH || stage.rightMargin != margin) {
                stage.width = demoW;
                stage.height = demoH;
                stage.rightMargin = margin;
                wideDemo.setLayoutParams(stage);
            }
        }
        int start = landscape ? Math.max(dp(42), Math.round(w * .078f)) : dp(34);
        int end = landscape ? Math.max(dp(30), Math.round(w * .53f)) : dp(34);
        int top = dp(28);
        int bottom = landscape ? top : Math.max(dp(87), pinnedExitHost.getHeight());
        if (scroll.getPaddingLeft() != start
                || scroll.getPaddingRight() != end
                || scroll.getPaddingTop() != top
                || scroll.getPaddingBottom() != bottom) {
            scroll.setPadding(start, top, end, bottom);
        }
    }

    private void reflowExit(boolean landscape) {
        boolean pinned = actionsColumn.getParent() == pinnedExitHost;
        if (pinned == !landscape) return;
        boolean restore = exit.isFocused();
        if (landscape) {
            pinnedExitHost.removeView(actionsColumn);
            pinnedExitHost.setVisibility(GONE);
            stack.addView(actionsColumn, stack.getChildCount() - 2, match(19));
            navHint.setText(zh ? "左右换页 · 确认进入首页" : "Left or right to browse · OK to go Home");
        } else {
            stack.removeView(actionsColumn);
            pinnedExitHost.setVisibility(VISIBLE);
            pinnedExitHost.addView(
                    actionsColumn,
                    new LayoutParams(
                            LayoutParams.MATCH_PARENT,
                            LayoutParams.WRAP_CONTENT,
                            Gravity.CENTER_HORIZONTAL));
            navHint.setText(zh ? "左右换页 · 上下滚动" : "Left or right to browse · Up or down to scroll");
        }
        // Resizing preserves the single action's focus; ordinary paging never reparents it.
        if (restore)
            post(
                    () -> {
                        if (UiCompat.isAttached(this)) exit.requestFocus();
                    });
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(advance);
        removeCallbacks(initialFocus);
        removeCallbacks(enterAfterFirstDraw);
        if (welcomeBreath != null) {
            welcomeBreath.cancel();
            welcomeBreath = null;
        }
        for (ImageView frame : scenes) frame.animate().cancel();
        for (View copy : new View[] {indicator, title, subtitle}) copy.animate().cancel();
        super.onDetachedFromWindow();
    }

    private TextView label(float sp, int color, boolean bold) {
        TextView text = new TextView(getContext());
        text.setTextSize(sp * scale);
        text.setTextColor(color);
        text.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        text.setGravity(Gravity.START);
        text.setIncludeFontPadding(true);
        return text;
    }

    private Button action(Context c, boolean emphasized) {
        Button button = new Button(c);
        button.setId(UiCompat.generateViewId());
        button.setAllCaps(false);
        button.setTextSize(16 * scale);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(50));
        button.setPadding(dp(20), dp(10), dp(20), dp(10));
        button.setMaxLines(Integer.MAX_VALUE);
        button.setSingleLine(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setStateListAnimator(null);
        UiCompat.setDefaultFocusHighlightEnabled(button, false);
        button.setOnFocusChangeListener(
                (v, focused) -> {
                    if (!focused) armedKeyDown = -1;
                    style(button, emphasized, focused);
                    if (!motionOff()) {
                        float lift = focused ? EXIT_FOCUS_SCALE : 1f;
                        button.animate().scaleX(lift).scaleY(lift).setDuration(135).start();
                    }
                });
        style(button, emphasized, false);
        return button;
    }

    private void style(Button button, boolean emphasized, boolean focused) {
        int fill = focused ? 0xfff2f1ef : (emphasized ? 0xff24252c : 0xff101116);
        int border = focused ? 0xfffaf9f8 : 0xff3b3e49;
        // A continuous iOS-style corner contour, shared by the fill and inset focus border.
        // Android's GradientDrawable radius uses a circular arc and breaks the tangent visually.
        button.setBackgroundTintList(null);
        button.setBackground(new ContinuousChrome(dp(21), dp(focused ? 2 : 1), fill, border));
        button.setTextColor(focused ? FOCUS_INK : INK);
    }

    static final class ContinuousChrome extends Drawable {
        private static final int STEPS = 32;
        private static final double EXPONENT = 2d / 3.6d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path fillPath = new Path();
        private final Path strokePath = new Path();
        private final float radius;
        private final float stroke;
        private final int fill;
        private final int border;
        private int alpha = 255;

        ContinuousChrome(float radius, float stroke, int fill, int border) {
            this.radius = radius;
            this.stroke = stroke;
            this.fill = fill;
            this.border = border;
        }

        @Override
        protected void onBoundsChange(Rect b) {
            build(fillPath, b.left, b.top, b.right, b.bottom, radius);
            float inside = stroke / 2f;
            build(
                    strokePath,
                    b.left + inside,
                    b.top + inside,
                    b.right - inside,
                    b.bottom - inside,
                    radius - inside);
        }

        static void build(Path path, float l, float t, float r, float b, float radius) {
            path.reset();
            float v = Math.min(Math.max(0f, radius), Math.min(r - l, b - t) * .5f);
            if (v <= 0f || r <= l || b <= t) return;
            path.moveTo(l + v, t);
            path.lineTo(r - v, t);
            corner(path, r - v, t + v, v, -Math.PI / 2);
            path.lineTo(r, b - v);
            corner(path, r - v, b - v, v, 0);
            path.lineTo(l + v, b);
            corner(path, l + v, b - v, v, Math.PI / 2);
            path.lineTo(l, t + v);
            corner(path, l + v, t + v, v, Math.PI);
            path.close();
        }

        private static void corner(Path path, float cx, float cy, float r, double start) {
            for (int i = 1; i <= STEPS; i++) {
                double theta = start + i * (Math.PI / 2d) / STEPS;
                path.lineTo(cx + r * near(Math.cos(theta)), cy + r * near(Math.sin(theta)));
            }
        }

        private static float near(double z) {
            if (Math.abs(z) < 1.e-8) return 0f;
            return (float) Math.copySign(Math.pow(Math.abs(z), EXPONENT), z);
        }

        @Override
        public void draw(Canvas canvas) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            p.setAlpha(alpha);
            canvas.drawPath(fillPath, p);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(border);
            p.setAlpha(alpha);
            p.setStrokeWidth(stroke);
            canvas.drawPath(strokePath, p);
        }

        @Override
        public void getOutline(Outline outline) {
            if (!fillPath.isEmpty()) outline.setConvexPath(fillPath);
        }

        @Override
        public void setAlpha(int value) {
            alpha = value;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter f) {
            p.setColorFilter(f);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private LinearLayout.LayoutParams match(int margin) {
        LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(margin);
        return p;
    }

    private int dp(float n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }
}
