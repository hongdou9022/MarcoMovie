package com.pilipala.marcomovie;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Layout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** Remote-first, content-width menu. Larger forms use the regular settings dialog. */
final class TvAnchoredChoice {
    static final String TAG_OWNED_POPUP = "tv-anchored-choice";

    interface OnChoice {
        void select(int index);
    }

    static boolean show(
            MainActivity a,
            View anchor,
            String title,
            String[] labels,
            int selected,
            OnChoice onChoice) {
        if (anchor == null
                || !anchor.isShown()
                || !anchor.isAttachedToWindow()
                || labels == null
                || labels.length < 2
                || labels.length > 8
                || selected < 0
                || selected >= labels.length) return false;
        for (String label : labels) {
            if (label == null || label.trim().isEmpty() || label.contains("\n")) return false;
        }

        Rect visible = new Rect();
        anchor.getWindowVisibleDisplayFrame(visible);
        int[] anchorAt = new int[2];
        int[] windowAt = new int[2];
        anchor.getLocationOnScreen(anchorAt);
        anchor.getLocationInWindow(windowAt);
        visible.offset(windowAt[0] - anchorAt[0], windowAt[1] - anchorAt[1]);
        visible.inset(a.dp(12), a.dp(12));
        boolean rtl = anchor.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

        LinearLayout panel = a.vertical();
        // The plugin-window watcher must not recenter, resize or restyle this native menu.
        panel.setTag(TAG_OWNED_POPUP);
        panel.setLayoutDirection(anchor.getLayoutDirection());
        panel.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(8));
        panel.setBackground(
                a.isTvDevice()
                        ? TvGlassTier.createLiquidPanel(a, a.dp(14), TvGlassTier.currentTier(a))
                        : surface(a, 0xff1e2430, 0xff3a4657, 13));
        TextView heading = a.text(title, 14, 0xffc4ccdb);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setPadding(a.dp(9), a.dp(4), a.dp(9), a.dp(9));
        panel.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        final boolean animate =
                !FocusMotion.isReducedMotion(a)
                        && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
        TvScrollView scroll = new TvScrollView(a, animate);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        ChoiceRail list = new ChoiceRail(a, animate);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        TextView[] rows = new TextView[labels.length];
        int naturalWidth = textWidth(heading);
        for (int i = 0; i < labels.length; i++) {
            TextView row = a.text(labels[i] + (i == selected ? "  ✓" : ""), 17, Color.WHITE);
            row.setContentDescription(labels[i]);
            row.setSelected(i == selected);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setTypeface(null, i == selected ? Typeface.BOLD : Typeface.NORMAL);
            row.setPadding(a.dp(12), a.dp(7), a.dp(12), a.dp(7));
            row.setMinHeight(a.dp(40));
            row.setSingleLine(true);
            row.setId(View.generateViewId());
            row.setFocusable(true);
            row.setFocusableInTouchMode(true);
            row.setClickable(true);
            // The navigation lens owns focus; the checkmark alone denotes the saved choice.
            UiCompat.setDefaultFocusHighlightEnabled(row, false);
            rows[i] = row;
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
            naturalWidth = Math.max(naturalWidth, textWidth(row));
        }
        int width = Math.max(a.dp(124), naturalWidth + a.dp(18));
        if (width > Math.min(a.dp(310), visible.width() * 2 / 3)) return false;
        int measureWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int unconstrained = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        panel.measure(measureWidth, unconstrained);
        int minHeight =
                heading.getMeasuredHeight()
                        + panel.getPaddingTop()
                        + panel.getPaddingBottom()
                        + rows[selected].getMeasuredHeight();
        TvChoicePlacement.Bounds bounds =
                TvChoicePlacement.place(
                        visible.left,
                        visible.top,
                        visible.right,
                        visible.bottom,
                        windowAt[0],
                        windowAt[1],
                        windowAt[0] + anchor.getWidth(),
                        windowAt[1] + anchor.getHeight(),
                        width,
                        panel.getMeasuredHeight(),
                        a.dp(5),
                        minHeight,
                        rtl);
        if (bounds == null) return false;
        scroll.getLayoutParams().height =
                bounds.height
                        - heading.getMeasuredHeight()
                        - panel.getPaddingTop()
                        - panel.getPaddingBottom();

        PopupWindow popup = new PopupWindow(panel, bounds.width, bounds.height, true);
        popup.setAnimationStyle(0);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setClippingEnabled(true);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        if (Build.VERSION.SDK_INT >= 21) popup.setElevation(a.dp(10));
        final int originGeneration = a.generation;
        View.OnAttachStateChangeListener originLifetime =
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View view) {}

                    @Override
                    public void onViewDetachedFromWindow(View view) {
                        popup.dismiss();
                    }
                };
        popup.setOnDismissListener(
                () -> {
                    anchor.removeOnAttachStateChangeListener(originLifetime);
                    panel.animate().cancel();
                    anchor.post(
                            () -> {
                                if (a.generation == originGeneration
                                        && anchor.isAttachedToWindow()
                                        && anchor.isShown()
                                        && anchor.hasWindowFocus()) anchor.requestFocus();
                            });
                });
        final boolean[] userMovedFocus = {false};
        for (int i = 0; i < rows.length; i++) {
            final int index = i;
            TextView row = rows[i];
            row.setNextFocusUpId(rows[Math.max(0, i - 1)].getId());
            row.setNextFocusDownId(rows[Math.min(rows.length - 1, i + 1)].getId());
            row.setNextFocusLeftId(row.getId());
            row.setNextFocusRightId(row.getId());
            row.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (focused) list.lens.select(v);
                    });
            row.setOnKeyListener(
                    (v, key, event) -> {
                        if (key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN) {
                            return false;
                        }
                        if (event.getAction() == KeyEvent.ACTION_DOWN) {
                            userMovedFocus[0] = true;
                            int next =
                                    Math.max(
                                            0,
                                            Math.min(
                                                    rows.length - 1,
                                                    index
                                                            + (key == KeyEvent.KEYCODE_DPAD_UP
                                                                    ? -1
                                                                    : 1)));
                            if (next != index) rows[next].requestFocus();
                        }
                        return true;
                    });
            row.setOnClickListener(
                    v -> {
                        popup.dismiss();
                        if (index != selected) onChoice.select(index);
                    });
        }
        if (animate) {
            panel.setPivotX(rtl ? 0f : bounds.width);
            panel.setPivotY(bounds.y + bounds.height <= windowAt[1] ? bounds.height : 0f);
            panel.setScaleX(.97f);
            panel.setScaleY(.94f);
            panel.setAlpha(.72f);
        }
        try {
            popup.showAtLocation(anchor, Gravity.TOP | Gravity.LEFT, bounds.x, bounds.y);
        } catch (WindowManager.BadTokenException gone) {
            return false;
        }
        anchor.addOnAttachStateChangeListener(originLifetime);
        if (animate) panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(145L).start();
        rows[selected].requestFocus();
        scroll.post(
                () -> {
                    if (popup.isShowing()) {
                        // Don't steal focus if rapid remote input moved it before layout.
                        if (!userMovedFocus[0] || !list.hasFocus()) rows[selected].requestFocus();
                        if (rows[selected].isFocused()) {
                            int bottom = rows[selected].getBottom();
                            if (bottom > scroll.getHeight()) {
                                scroll.scrollTo(0, bottom - scroll.getHeight());
                            }
                            list.lens.snapToTarget();
                        }
                    }
                });
        return true;
    }

    /** Paint exactly the TV navigation lens behind the labels in viewport coordinates. */
    private static final class ChoiceRail extends LinearLayout {
        final HomeDock.DockLens lens;

        ChoiceRail(MainActivity a, boolean animate) {
            super(a);
            setOrientation(VERTICAL);
            setClipChildren(false);
            setClipToPadding(false);
            lens = new HomeDock.DockLens(a, this, 11f, animate);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            lens.refresh();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            lens.draw(canvas);
            super.dispatchDraw(canvas);
        }
    }

    private static int textWidth(TextView view) {
        return (int) Math.ceil(Layout.getDesiredWidth(view.getText(), view.getPaint()))
                + view.getPaddingLeft()
                + view.getPaddingRight();
    }

    private static GradientDrawable surface(MainActivity a, int fill, int stroke, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(a.dp(radius));
        bg.setStroke(Math.max(1, a.dp(1)), stroke);
        return bg;
    }

    private TvAnchoredChoice() {}
}
