package com.pilipala.marcomovie;

import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Shared app-owned dialog chrome for lists, confirmations, text and forms. */
final class AppDialog extends TvRemoteDialog {
    // Application-scoped View tag IDs (package byte 0x7f >= 0x02). Android's View.setTag(int,
    // Object) rejects framework android.R.id.* (0x01xxxxxx) with IllegalArgumentException on real
    // Android devices.
    static final int TAG_BUTTON_OPT_OUT = 0x7f0e9001;
    static final int TAG_COMPOUND_STYLED = 0x7f0e9002;
    static final int TAG_EDIT_STYLED = 0x7f0e9003;
    static final int TAG_BUTTON_SELECTED = 0x7f0e9004;
    static final int TAG_BUTTON_PRIMARY = 0x7f0e9005;
    final MainActivity a;
    final Map<Integer, Button> actions = new HashMap<>();
    final View anchor;
    final Builder spec;
    TvDialogFocusCoordinator.Token focusToken;

    AppDialog(Builder b) {
        super(b.a);
        a = b.a;
        spec = b;
        anchor = a.getCurrentFocus();
        requestWindowFeature(Window.FEATURE_NO_TITLE);
    }

    @Override
    protected boolean shouldFrostWindow() {
        return !spec.live;
    }

    @Override
    protected float frostedWindowCornerRadiusPx() {
        return a.dp(28);
    }

    Button getButton(int which) {
        return actions.get(which);
    }

    private boolean useLiquidGlassButtons() {
        return !spec.live
                && a.isTvDevice()
                && (a.prefs == null || !a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false));
    }

    private boolean isLiquidStyledButton(View v) {
        return useLiquidGlassButtons()
                && v instanceof Button
                && !(v instanceof CompoundButton)
                && !Boolean.TRUE.equals(v.getTag(TAG_BUTTON_OPT_OUT));
    }

    private GradientDrawable liquidButtonBg(Button button, boolean focused) {
        boolean selected =
                button != null && Boolean.TRUE.equals(button.getTag(TAG_BUTTON_SELECTED));
        boolean primary = button != null && Boolean.TRUE.equals(button.getTag(TAG_BUTTON_PRIMARY));
        return TvGlassTier.createFrostedItemBg(a, a.dp(18), focused, selected, primary);
    }

    private void applyLiquidButtonState(Button button, boolean focused) {
        if (focused) FocusMotion.unclipAncestors(button);
        button.setBackground(liquidButtonBg(button, focused));
        button.setTextColor(focused ? 0xff11151e : MainActivity.WHITE);
        float maxScale = 1.022f;
        int w = button.getWidth();
        if (w >= a.dp(360)) {
            // Keep focus-scale horizontal overflow strictly inside AppDialog's 6dp content padding
            // so wide option pills never clip their rounded left/right borders inside scroll clip.
            maxScale = 1.012f;
        }
        float targetScale = focused ? (a.reduced ? 1.0f : maxScale) : 1.0f;
        button.animate().cancel();
        if (a.reduced || !button.isAttachedToWindow()) {
            button.setScaleX(targetScale);
            button.setScaleY(targetScale);
        } else {
            button.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(125)
                    .setInterpolator(FocusMotion.tvSpringCurve())
                    .start();
        }
    }

    void style(Button button) {
        if (spec.live) {
            UiCompat.setDefaultFocusHighlightEnabled(button, false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setMinimumHeight(a.dp(TvLiveStyle.PILL_HEIGHT));
            button.setGravity(Gravity.CENTER);
            button.setPadding(a.dp(12), 0, a.dp(12), 0);
            FocusMotion.prepare(a, button);
            TvLiveStyle.styleControl(a, button, button.isFocused(), TvLiveStyle.ROW_SELECTED);
            button.setOnFocusChangeListener(
                    (v, focused) ->
                            TvLiveStyle.styleControl(a, v, focused, TvLiveStyle.ROW_SELECTED));
            return;
        }
        if (useLiquidGlassButtons()) {
            UiCompat.setDefaultFocusHighlightEnabled(button, false);
            applyLiquidButtonState(button, button.isFocused());
            button.setOnFocusChangeListener(
                    (v, focused) -> applyLiquidButtonState(button, focused));
            return;
        }
        boolean primary = Boolean.TRUE.equals(button.getTag(TAG_BUTTON_PRIMARY));
        boolean selected = Boolean.TRUE.equals(button.getTag(TAG_BUTTON_SELECTED));
        final int idleColor = primary ? 0xff1b56ad : (selected ? 0xff3b404e : 0xff33333b);
        button.setBackground(a.bg(idleColor, 18));
        button.setOnFocusChangeListener(
                (v, focused) -> {
                    FocusMotion.style(
                            a,
                            button,
                            focused,
                            idleColor,
                            MainActivity.WHITE,
                            18,
                            MainActivity.WHITE,
                            MainActivity.DARK,
                            false,
                            1.015f);
                });
    }

    private void styleCompoundButton(CompoundButton cb) {
        if (!a.isTvDevice()) return;
        UiCompat.setDefaultFocusHighlightEnabled(cb, false);
        cb.setFocusable(true);
        cb.setFocusableInTouchMode(false);
        if (Boolean.TRUE.equals(cb.getTag(TAG_COMPOUND_STYLED))) {
            return;
        }
        cb.setTag(TAG_COMPOUND_STYLED, Boolean.TRUE);
        final View.OnFocusChangeListener prev = cb.getOnFocusChangeListener();
        applyCompoundFocusBg(cb, cb.isFocused());
        cb.setOnFocusChangeListener(
                (v, focused) -> {
                    applyCompoundFocusBg(cb, focused);
                    if (prev != null) prev.onFocusChange(v, focused);
                });
    }

    private void applyCompoundFocusBg(CompoundButton cb, boolean focused) {
        cb.setBackground(
                TvV17Surface.rounded(
                        focused ? 0x34ffffff : 0x16ffffff,
                        a.dp(12),
                        focused ? 0xffffffff : 0x32ffffff,
                        Math.max(1, a.dp(focused ? 1.5f : 1f))));
    }

    private void styleEditTextForTv(EditText edit) {
        if (!a.isTvDevice()) return;
        if (Boolean.TRUE.equals(edit.getTag(TAG_EDIT_STYLED))) return;
        boolean alreadyWrapped =
                edit.getParent() instanceof View
                        && TvQrInputHelper.TAG_WRAPPED_INPUT.equals(
                                ((View) edit.getParent()).getTag());
        edit.setTag(TAG_EDIT_STYLED, Boolean.TRUE);
        if (!alreadyWrapped) {
            TvQrInputHelper.adaptEditTextForTv(a, edit);
        }
    }

    void styleContentSubtree(View view) {
        if (view == null) return;
        if (view instanceof CompoundButton) {
            styleCompoundButton((CompoundButton) view);
            return;
        }
        if (view instanceof EditText) {
            styleEditTextForTv((EditText) view);
            return;
        }
        if (view instanceof Button) {
            if (!Boolean.TRUE.equals(view.getTag(TAG_BUTTON_OPT_OUT))) {
                style((Button) view);
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            if (a.isTvDevice()
                    && !(vg instanceof ScrollView)
                    && !(vg instanceof HorizontalScrollView)
                    && !(vg instanceof AdapterView)
                    && !"scroll-viewport-clip".equals(vg.getTag())
                    && !FocusMotion.hasDirectScrollChild(vg)) {
                vg.setClipChildren(false);
                vg.setClipToPadding(false);
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleContentSubtree(vg.getChildAt(i));
            }
        }
    }

    static int resolveInitialFocusActionCode(
            int requestedButton,
            boolean hasSelectedChoice,
            boolean hasFocusableContent,
            boolean hasPositive,
            boolean hasNegative,
            boolean hasNeutral) {
        if (requestedButton == DialogInterface.BUTTON_POSITIVE && hasPositive)
            return DialogInterface.BUTTON_POSITIVE;
        if (requestedButton == DialogInterface.BUTTON_NEGATIVE && hasNegative)
            return DialogInterface.BUTTON_NEGATIVE;
        if (requestedButton == DialogInterface.BUTTON_NEUTRAL && hasNeutral)
            return DialogInterface.BUTTON_NEUTRAL;
        if (hasSelectedChoice || hasFocusableContent) return 0;
        if (hasPositive) return DialogInterface.BUTTON_POSITIVE;
        if (hasNegative) return DialogInterface.BUTTON_NEGATIVE;
        if (hasNeutral) return DialogInterface.BUTTON_NEUTRAL;
        return 0;
    }

    /**
     * Computes the maximum body height that fits strictly inside the visible window budget without
     * ever exceeding {@code winH - outerMarginY - chromeH}.
     */
    static int computeMaxContentHeight(int winH, int chromeH, int outerMarginY, int minH) {
        int budget = Math.max(0, winH - Math.max(0, outerMarginY));
        return Math.max(0, budget - Math.max(0, chromeH));
    }

    static final class DialogWindowBounds {
        final int width;
        final int maxHeight;
        final int innerWidth;
        final int padH;
        final int outerMarginY;

        DialogWindowBounds(int width, int maxHeight, int innerWidth, int padH, int outerMarginY) {
            this.width = width;
            this.maxHeight = maxHeight;
            this.innerWidth = innerWidth;
            this.padH = padH;
            this.outerMarginY = outerMarginY;
        }
    }

    /**
     * Strictly caps dialog dimensions to the real visible viewport so constrained windows (e.g.
     * 320x200px @ 2x) never request a larger window than available space.
     */
    static DialogWindowBounds computeDialogWindowBounds(
            int visibleW,
            int visibleH,
            int preferredMaxW,
            int defaultMarginH,
            int defaultOuterMarginY,
            int defaultPadH) {
        int safeVisW = Math.max(1, visibleW);
        int safeVisH = Math.max(1, visibleH);
        int marginH = Math.min(Math.max(0, defaultMarginH), Math.max(0, safeVisW / 12));
        int availW = Math.max(1, safeVisW - marginH);
        int width = Math.max(1, Math.min(Math.max(1, preferredMaxW), availW));
        int padH = Math.min(Math.max(0, defaultPadH), Math.max(0, width / 10));
        int innerW = Math.max(1, width - padH * 2);
        int outerMarginY = Math.min(Math.max(0, defaultOuterMarginY), Math.max(0, safeVisH / 10));
        int maxH = Math.max(1, safeVisH - outerMarginY);
        return new DialogWindowBounds(width, maxH, innerW, padH, outerMarginY);
    }

    /** Computes how many action buttons fit cleanly on one footer row without truncating labels. */
    static int computeFooterColumns(
            int innerWidthPx, int maxButtonNeededPx, int gapPx, int buttonCount) {
        int count = Math.max(1, buttonCount);
        int need = Math.max(1, maxButtonNeededPx);
        int gap = Math.max(0, gapPx);
        if (count <= 1) return 1;
        if (count * need + (count - 1) * gap <= innerWidthPx) return count;
        if (count >= 2 && (2 * need + gap) <= innerWidthPx) return 2;
        return 1;
    }

    /**
     * Measure labels at their real font scale. This size is a preferred TV envelope only:
     * viewport bounds always take precedence, and a short prompt must not shrink a custom view.
     */
    private static int preferredShortTvWidth(
            MainActivity a,
            int original,
            TextView title,
            TextView message,
            int widestChoice,
            int choiceCount,
            int actions,
            int slot,
            int gap,
            int horizontalInsets) {
        if (choiceCount > 8 || (choiceCount == 0 && actions == 0)) return original;
        int titleNeed = widestLine(title);
        int messageNeed = widestLine(message);
        if (titleNeed > a.dp(392) || messageNeed > a.dp(680) || widestChoice > a.dp(392)) {
            return original;
        }
        long actionRowNeed = (long) actions * slot + (long) Math.max(0, actions - 1) * gap;
        int maxActionRow =
                actions >= 2 ? Math.max(a.dp(396), original - horizontalInsets) : a.dp(396);
        int rows = (int) Math.min(maxActionRow, actionRowNeed);
        int copy = Math.max(Math.min(messageNeed, a.dp(336)), Math.max(titleNeed, widestChoice));
        int preferred =
                Math.max(
                        a.dp(choiceCount == 0 ? 304 : 320),
                        Math.max(copy, rows) + horizontalInsets);
        int cap = actions >= 2 ? Math.max(a.dp(448), rows + horizontalInsets) : a.dp(448);
        return Math.min(original, Math.min(cap, preferred));
    }

    private static int widestLine(TextView text) {
        if (text == null) return 0;
        String value = text.getText().toString();
        if (value.length() > 180) return Integer.MAX_VALUE;
        int max = 0;
        for (String line : value.split("\n")) {
            max = Math.max(max, (int) Math.ceil(text.getPaint().measureText(line)));
        }
        return max;
    }

    private static boolean hasTextInput(View view) {
        if (view instanceof EditText) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasTextInput(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    /** One scrolling surface for short or keyboard-resized forms; never nest vertical scrolls. */
    private static boolean useOuterScroll(
            boolean tv,
            boolean ownBodyScroll,
            boolean hasTextInput,
            int bodyBudget,
            int minimumBody) {
        return !ownBodyScroll && ((tv && hasTextInput) || bodyBudget < minimumBody);
    }

    @Override
    public void show() {
        final boolean tv = a.isTvDevice();
        final boolean keyboardForm = tv && hasTextInput(spec.view);
        LinearLayout panel = a.vertical();
        panel.setTag("app-dialog");
        panel.setMinimumWidth(0);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        int padH = a.dp(spec.live ? 24 : a.isTvDevice() ? 22 : 20);
        int padTop = a.dp(spec.live ? 24 : 20);
        int padBottom = a.dp(spec.live ? 24 : 16);
        panel.setPadding(padH, padTop, padH, padBottom);
        if (spec.live) {
            panel.setBackground(TvLiveStyle.panel(a, TvLiveStyle.PANEL_RADIUS));
        } else if (a.isTvDevice()) {
            int glassTier = TvGlassTier.currentTier(a);
            panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(28), glassTier));
        } else {
            a.glass(panel, 28);
        }
        int side = spec.live ? 0 : a.dp(6);
        TextView titleView = null;
        if (spec.title != null) {
            titleView = a.text(spec.title, a.isTvDevice() ? 22 : 20, MainActivity.WHITE);
            titleView.setTag("dialog-title");
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setPadding(side, 0, side, 0);
            panel.addView(titleView);
            if (tv && !spec.live) {
                a.gap(panel, 10);
                LinearLayout.LayoutParams hlLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1)));
                hlLp.setMargins(side, 0, side, a.dp(8));
                panel.addView(TvGlassTier.createFrostedHairline(a), hlLp);
            } else {
                a.gap(panel, 12);
            }
        }
        LinearLayout content = a.vertical();
        content.setTag("dialog-content");
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setPadding(side, a.dp(4), side, a.dp(4));
        TextView messageView = null;
        if (spec.message != null) {
            messageView = a.text(spec.message, 15, 0xffd0d0d5);
            messageView.setLineSpacing(a.dp(4), 1);
            messageView.setFocusable(false);
            content.addView(messageView);
            a.gap(content, 10);
        }
        if (spec.view != null) {
            ViewGroup.LayoutParams vlp = spec.view.getLayoutParams();
            if (vlp != null && vlp.width > 0) {
                vlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                spec.view.setLayoutParams(vlp);
            }
            content.addView(spec.view);
        }
        View selected = null;
        int widestChoice = 0;
        List<Button> simpleChoices =
                tv && spec.view == null && spec.labels != null && spec.labels.length <= 8
                        ? new ArrayList<>()
                        : null;
        if (spec.labels != null)
            for (int i = 0; i < spec.labels.length; i++) {
                final int index = i;
                boolean checked = i == spec.selected;
                Button item =
                        a.button(
                                (checked ? "✓  " : "") + spec.labels[i],
                                "dialog-option:" + i,
                                () -> {
                                    dismiss();
                                    if (spec.pick != null) spec.pick.onClick(this, index);
                                });
                if (checked) {
                    item.setTag(TAG_BUTTON_SELECTED, Boolean.TRUE);
                }
                item.setTextSize(15);
                if (simpleChoices != null) {
                    simpleChoices.add(item);
                    int need = widestLine(item);
                    widestChoice =
                            need == Integer.MAX_VALUE
                                    ? Integer.MAX_VALUE
                                    : Math.max(widestChoice, need + a.dp(40));
                }
                boolean wraps = tv || spec.wrapChoices;
                item.setSingleLine(!wraps);
                item.setEllipsize(wraps ? null : android.text.TextUtils.TruncateAt.END);
                if (wraps) item.setMaxLines(Integer.MAX_VALUE);
                if (tv) item.setMinimumHeight(a.dp(44));
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(-1, wraps ? -2 : a.dp(46));
                lp.bottomMargin = a.dp(spec.live ? 8 : 6);
                content.addView(item, lp);
                if (checked || selected == null) selected = item;
            }
        android.graphics.Rect visibleRect = new android.graphics.Rect();
        if (a.getWindow() != null && a.getWindow().getDecorView() != null) {
            a.getWindow().getDecorView().getWindowVisibleDisplayFrame(visibleRect);
        }
        int visibleW =
                visibleRect.width() > 0
                        ? Math.min(a.windowWidth(), visibleRect.width())
                        : a.windowWidth();
        int visibleH =
                visibleRect.height() > 0
                        ? Math.min(a.windowHeight(), visibleRect.height())
                        : a.windowHeight();
        int marginH = a.isTvDevice() ? a.dp(Math.min(72, Math.max(24, visibleW / 14))) : a.dp(32);
        int defaultOuterMarginY = a.dp(a.isTvDevice() ? 48 : 80);
        int maxWidthPx =
                spec.maxWidthDp > 0
                        ? a.dp(spec.maxWidthDp)
                        : a.dp(spec.wide ? 840 : (spec.view == null ? 520 : 660));
        List<Button> orderedActions = new ArrayList<>();
        int maxActionNeedPx = 0;
        for (int code : tv ? new int[] {-2, -3, -1} : new int[] {-3, -2, -1})
            if (spec.buttons.containsKey(code)) {
                String lblText = spec.buttons.get(code);
                Button button =
                        a.button(
                                lblText,
                                "dialog-action:" + code,
                                () -> {
                                    dismiss();
                                    DialogInterface.OnClickListener action =
                                            spec.callbacks.get(code);
                                    if (action != null) action.onClick(this, code);
                                });
                if (button.getId() == View.NO_ID) button.setId(View.generateViewId());
                if (code == DialogInterface.BUTTON_POSITIVE) {
                    button.setTag(TAG_BUTTON_PRIMARY, Boolean.TRUE);
                }
                button.setMinWidth(0);
                button.setMinimumWidth(0);
                button.setTextSize(
                        tv
                                ? (spec.buttons.size() >= 3 ? 14.5f : 15f)
                                : (spec.buttons.size() >= 3 ? 13.5f : 14f));
                button.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                int measuredNeed =
                        Math.round(button.getPaint().measureText(lblText == null ? "" : lblText))
                                + a.dp(28);
                if (measuredNeed > maxActionNeedPx) maxActionNeedPx = measuredNeed;
                actions.put(code, button);
                orderedActions.add(button);
            }
        int tvGap = a.dp(12);
        int tvActionSlot = Math.max(a.dp(108), Math.min(a.dp(176), maxActionNeedPx));
        int originalMaxWidthPx = maxWidthPx;
        if (tv
                && !spec.wide
                && (spec.maxWidthDp <= 0 || spec.live)
                && spec.view == null
                && !spec.readingContent) {
            maxWidthPx =
                    preferredShortTvWidth(
                            a,
                            maxWidthPx,
                            titleView,
                            messageView,
                            widestChoice,
                            spec.labels == null ? 0 : spec.labels.length,
                            orderedActions.size(),
                            tvActionSlot,
                            tvGap,
                            2 * (padH + side));
        }
        DialogWindowBounds bounds =
                computeDialogWindowBounds(
                        visibleW, visibleH, maxWidthPx, marginH, defaultOuterMarginY, padH);
        int width = bounds.width;
        int innerWidth = bounds.innerWidth;
        if (bounds.padH != padH) {
            padH = bounds.padH;
            panel.setPadding(padH, padTop, padH, padBottom);
        }

        if (simpleChoices != null && maxWidthPx < originalMaxWidthPx) {
            // A short action menu must not turn "字幕" into a wall-to-wall button.
            // Use the same comfortably focusable width for every measured simple option.
            int optionWidth =
                    Math.max(1, Math.min(innerWidth - 2 * side, Math.max(a.dp(144), widestChoice)));
            for (Button option : simpleChoices) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) option.getLayoutParams();
                lp.width = optionWidth;
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                option.setLayoutParams(lp);
            }
        }
        final int footerInnerWidth = Math.max(1, innerWidth - 2 * side);
        final int footerCols =
                orderedActions.isEmpty()
                        ? 1
                        : tv
                                ? TvLiveGuideLayout.actionColumns(
                                        footerInnerWidth,
                                        tvActionSlot,
                                        tvGap,
                                        orderedActions.size())
                                : computeFooterColumns(
                                        footerInnerWidth,
                                        maxActionNeedPx,
                                        a.dp(8),
                                        orderedActions.size());
        LinearLayout footer = a.vertical();
        footer.setTag("dialog-footer");
        footer.setPadding(side, a.dp(4), side, a.dp(4));
        footer.setClipChildren(false);
        footer.setClipToPadding(false);
        int tvSlotWidth = Math.max(1, Math.min(tvActionSlot, footerInnerWidth));
        boolean wrapFooterLabels =
                tv
                        ? maxActionNeedPx > tvSlotWidth
                        : footerCols == 1 && maxActionNeedPx > footerInnerWidth;
        int tvLabelHeight = a.dp(44);
        if (tv) {
            for (Button button : orderedActions) {
                button.setMinHeight(a.dp(44));
                button.setMinimumHeight(a.dp(44));
                button.setSingleLine(!wrapFooterLabels);
                button.setEllipsize(null);
                if (wrapFooterLabels) button.setMaxLines(Integer.MAX_VALUE);
                // TextView measurement uses platform font scaling (including Android's nonlinear
                // scaling) and script-specific line heights, not a fixed dp guess.
                button.measure(
                        View.MeasureSpec.makeMeasureSpec(tvSlotWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                tvLabelHeight = Math.max(tvLabelHeight, button.getMeasuredHeight());
            }
        }
        if (!orderedActions.isEmpty()) {
            LinearLayout fRow = null;
            for (int i = 0; i < orderedActions.size(); i++) {
                Button button = orderedActions.get(i);
                if (!tv) {
                    button.setSingleLine(!wrapFooterLabels);
                    button.setMaxLines(wrapFooterLabels ? 2 : 1);
                    button.setEllipsize(
                            wrapFooterLabels ? android.text.TextUtils.TruncateAt.END : null);
                }
                int col = i % footerCols;
                boolean lastInRow = (col == footerCols - 1) || (i == orderedActions.size() - 1);
                if (col == 0) {
                    fRow = a.row();
                    fRow.setGravity(
                            tv
                                    ? Gravity.CENTER
                                    : footerCols >= orderedActions.size()
                                                    && orderedActions.size() <= 2
                                            ? (Gravity.RIGHT | Gravity.CENTER_VERTICAL)
                                            : Gravity.CENTER_VERTICAL);
                    fRow.setClipChildren(false);
                    fRow.setClipToPadding(false);
                    if (tv) {
                        fRow.setPadding(0, a.dp(6), 0, a.dp(6));
                    }
                    footer.addView(fRow, new LinearLayout.LayoutParams(-1, -2));
                }
                if (tv) {
                    // Never strand a third action below a pair: all fit or stack.
                    fRow.setBaselineAligned(false);
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(tvSlotWidth, tvLabelHeight);
                    lp.leftMargin = col == 0 ? 0 : tvGap;
                    lp.topMargin = i >= footerCols ? a.dp(12) : 0;
                    fRow.addView(button, lp);
                } else {
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(0, wrapFooterLabels ? -2 : a.dp(42), 1f);
                    lp.setMargins(
                            col == 0 ? 0 : a.dp(4), a.dp(4), lastInRow ? 0 : a.dp(4), a.dp(4));
                    fRow.addView(button, lp);
                }
            }
        }

        int chromeHeight = padTop + padBottom;
        if (titleView != null) {
            titleView.measure(
                    View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int titleGapH =
                    (tv && !spec.live) ? (a.dp(10) + Math.max(1, a.dp(1)) + a.dp(8)) : a.dp(12);
            chromeHeight += titleView.getMeasuredHeight() + titleGapH;
        }
        if (footer.getChildCount() > 0) {
            footer.measure(
                    View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int footerGapH =
                    (tv && !spec.live) ? (a.dp(8) + Math.max(1, a.dp(1)) + a.dp(6)) : a.dp(14);
            chromeHeight += footer.getMeasuredHeight() + footerGapH;
        }
        int outerMarginY = bounds.outerMarginY;
        int dialogMaxH = bounds.maxHeight;
        final int maxHeight =
                computeMaxContentHeight(
                        visibleH, chromeHeight, outerMarginY, Math.min(a.dp(96), dialogMaxH / 2));
        boolean needOuterScroll =
                useOuterScroll(
                        tv,
                        spec.disableContentScroll,
                        keyboardForm,
                        maxHeight,
                        Math.min(a.dp(80), Math.max(1, dialogMaxH / 2)));
        final int bodyCapH = maxHeight;

        styleContentSubtree(content);

        content.measure(
                View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        boolean contentScrollable = content.getMeasuredHeight() > bodyCapH;
        if (messageView != null && (contentScrollable || orderedActions.isEmpty())) {
            messageView.setFocusable(true);
            messageView.setFocusableInTouchMode(a.isTvDevice());
        }
        if (needOuterScroll) {
            panel.addView(content, new LinearLayout.LayoutParams(-1, -2));
        } else if (spec.disableContentScroll) {
            panel.setClipChildren(false);
            panel.setClipToPadding(false);
            final FrameLayout clip =
                    new FrameLayout(a) {
                        @Override
                        protected void dispatchDraw(Canvas c) {
                            int save = c.save();
                            c.clipRect(0, 0, getWidth(), getHeight());
                            super.dispatchDraw(c);
                            c.restoreToCount(save);
                        }
                    };
            clip.setTag("scroll-viewport-clip");
            clip.setClipChildren(true);
            clip.setClipToPadding(true);
            clip.addView(content, new FrameLayout.LayoutParams(-1, -1));
            panel.addView(
                    clip,
                    new LinearLayout.LayoutParams(
                            -1,
                            Math.min(bodyCapH, Math.max(a.dp(24), content.getMeasuredHeight()))));
        } else {
            TvScrollView scroller = new TvScrollView(a);
            if (contentScrollable
                    && spec.labels == null
                    && (spec.view == null || spec.readingContent)) {
                scroller.readingMode = true;
                if (spec.readingContent && !orderedActions.isEmpty()) {
                    scroller.readingFooter = orderedActions.get(0);
                }
            }
            scroller.setVerticalScrollBarEnabled(false);
            scroller.addView(content, new ScrollView.LayoutParams(-1, -2));
            final FrameLayout clip =
                    new FrameLayout(a) {
                        protected void dispatchDraw(Canvas c) {
                            int save = c.save();
                            c.clipRect(0, 0, getWidth(), getHeight());
                            super.dispatchDraw(c);
                            c.restoreToCount(save);
                        }
                    };
            clip.setTag("scroll-viewport-clip");
            clip.setClipChildren(true);
            clip.setClipToPadding(true);
            clip.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
            panel.addView(
                    clip,
                    new LinearLayout.LayoutParams(
                            -1,
                            Math.min(bodyCapH, Math.max(a.dp(24), content.getMeasuredHeight()))));
            content.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, orr, ob) -> {
                        int desired = Math.min(bodyCapH, Math.max(a.dp(24), b - t));
                        ViewGroup.LayoutParams clp = clip.getLayoutParams();
                        if (clp != null && clp.height != desired) {
                            clp.height = desired;
                            clip.setLayoutParams(clp);
                        }
                    });
        }
        if (footer.getChildCount() > 0) {
            if (tv && !spec.live) {
                LinearLayout.LayoutParams flLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, a.dp(1)));
                flLp.setMargins(side, a.dp(8), side, a.dp(6));
                panel.addView(TvGlassTier.createFrostedHairline(a), flLp);
            } else {
                a.gap(panel, 12);
            }
            panel.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        }
        for (Button button : actions.values()) style(button);
        if (needOuterScroll) {
            TvScrollView outer = new TvScrollView(a);
            outer.setTag("dialog-outer-viewport");
            outer.setVerticalScrollBarEnabled(false);
            if (contentScrollable
                    && spec.labels == null
                    && (spec.view == null || spec.readingContent)) {
                outer.readingMode = true;
                if (spec.readingContent && !orderedActions.isEmpty())
                    outer.readingFooter = orderedActions.get(0);
            }
            outer.addView(panel, new ScrollView.LayoutParams(-1, -2));
            // Constrain the scroll window without demanding a fixed height after the IME opens.
            FrameLayout viewport =
                    new FrameLayout(a) {
                        @Override
                        protected void onMeasure(int widthSpec, int heightSpec) {
                            int mode = View.MeasureSpec.getMode(heightSpec);
                            int available = View.MeasureSpec.getSize(heightSpec);
                            int capped =
                                    mode == View.MeasureSpec.UNSPECIFIED
                                            ? dialogMaxH
                                            : Math.min(available, dialogMaxH);
                            super.onMeasure(
                                    widthSpec,
                                    View.MeasureSpec.makeMeasureSpec(
                                            capped, View.MeasureSpec.AT_MOST));
                        }
                    };
            viewport.addView(outer, new FrameLayout.LayoutParams(-1, -2));
            setContentView(viewport);
        } else {
            setContentView(panel);
        }
        setOnCancelListener(spec.cancel);
        if (a.isTvDevice() && !NetdiskQrBubble.isBubblePopupShowing()) {
            AccountPanel.setTvOverlaySuspended(a, true);
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, this, null, null);
        super.show();
        a.appDialog = this;
        Window w = getWindow();
        w.setBackgroundDrawableResource(android.R.color.transparent);
        w.getDecorView().setMinimumWidth(0);
        if (tv && w.getDecorView() instanceof ViewGroup) {
            View contentRoot = w.getDecorView().findViewById(android.R.id.content);
            if (contentRoot instanceof ViewGroup) {
                ((ViewGroup) contentRoot).setClipChildren(false);
                ((ViewGroup) contentRoot).setClipToPadding(false);
            }
        }
        w.setLayout(width, -2);
        w.setGravity(Gravity.CENTER);
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams attrs = w.getAttributes();
        attrs.dimAmount = a.isTvDevice() ? (spec.live ? .42f : .32f) : .62f;
        w.setAttributes(attrs);
        if (a.isTvDevice()) {
            w.getDecorView().setSystemUiVisibility(5894);
            w.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                            | (keyboardForm
                                    ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                                    : 0));
            ArrayList<View> focusableContent = new ArrayList<>();
            content.addFocusables(focusableContent, View.FOCUS_FORWARD);
            boolean hasFocusableContent = !focusableContent.isEmpty();
            if (!orderedActions.isEmpty()) {
                for (int i = 0; i < orderedActions.size(); i++) {
                    Button cur = orderedActions.get(i);
                    int col = i % footerCols;
                    Button left = col > 0 ? orderedActions.get(i - 1) : cur;
                    Button right =
                            (col + 1 < footerCols && i + 1 < orderedActions.size())
                                    ? orderedActions.get(i + 1)
                                    : cur;
                    cur.setNextFocusLeftId(left.getId());
                    cur.setNextFocusRightId(right.getId());
                    if (i + footerCols < orderedActions.size()) {
                        cur.setNextFocusDownId(orderedActions.get(i + footerCols).getId());
                    } else {
                        cur.setNextFocusDownId(cur.getId());
                    }
                    if (i >= footerCols) {
                        cur.setNextFocusUpId(orderedActions.get(i - footerCols).getId());
                    } else if (!hasFocusableContent) {
                        cur.setNextFocusUpId(cur.getId());
                    }
                }
            }
            int actionCode =
                    resolveInitialFocusActionCode(
                            spec.defaultFocusButton,
                            selected != null,
                            hasFocusableContent,
                            actions.containsKey(DialogInterface.BUTTON_POSITIVE),
                            actions.containsKey(DialogInterface.BUTTON_NEGATIVE),
                            actions.containsKey(DialogInterface.BUTTON_NEUTRAL));
            View first = actionCode != 0 ? actions.get(actionCode) : null;
            if (first == null) first = selected;
            if (first == null && hasFocusableContent) first = focusableContent.get(0);
            if (first == null) first = actions.get(DialogInterface.BUTTON_POSITIVE);
            if (first == null && !orderedActions.isEmpty()) first = orderedActions.get(0);
            if (first != null) {
                first.requestFocus();
                if (isLiquidStyledButton(first)) {
                    applyLiquidButtonState((Button) first, true);
                }
                final View initialTarget = first;
                TvDialogFocusCoordinator.ensureDialogInitialFocus(this, initialTarget);
                initialTarget.post(
                        () -> {
                            if (isShowing() && getCurrentFocus() == null) {
                                initialTarget.requestFocus();
                                if (isLiquidStyledButton(initialTarget)) {
                                    applyLiquidButtonState((Button) initialTarget, true);
                                }
                            }
                        });
            } else {
                TvDialogFocusCoordinator.ensureDialogInitialFocus(this, null);
            }
        } else {
            w.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        if (spec.live) {
            if (!FocusMotion.isReducedMotion(a)) {
                panel.setAlpha(0f);
                panel.animate().alpha(1f).setDuration(TvLiveStyle.DRAWER_ENTER_MS).start();
            }
        } else if (!a.reduced) {
            panel.setAlpha(0.02f);
            panel.setScaleX(a.isTvDevice() ? .975f : .96f);
            panel.setScaleY(a.isTvDevice() ? .975f : .96f);
            panel.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(a.isTvDevice() ? 145L : 160L)
                    .setInterpolator(
                            a.isTvDevice()
                                    ? FocusMotion.tvSpringCurve()
                                    : new android.view.animation.DecelerateInterpolator())
                    .withEndAction(
                            () -> {
                                com.pilipala.glass.GlassworkSurface.forceRecapture(panel);
                                panel.invalidate();
                            })
                    .start();
        } else {
            panel.post(() -> com.pilipala.glass.GlassworkSurface.forceRecapture(panel));
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (a.marcoRemote != null) a.marcoRemote.notifyStateChanged();
    }

    @Override
    public void dismiss() {
        super.dismiss();
        if (a.appDialog == this) a.appDialog = null;
        if (a.isTvDevice()) {
            AccountPanel.setTvOverlaySuspended(a, false);
        }
        TvDialogFocusCoordinator.onDismiss(a, this, focusToken, false);
        if (a.marcoRemote != null) a.marcoRemote.notifyStateChanged();
    }

    static final class Builder {
        final MainActivity a;
        boolean live;
        boolean wrapChoices;
        boolean wide;
        int maxWidthDp;
        boolean disableContentScroll;
        boolean readingContent;
        String title, message;
        String[] labels;
        int selected = -1;
        int defaultFocusButton;
        View view;
        DialogInterface.OnClickListener pick;
        DialogInterface.OnCancelListener cancel;
        final Map<Integer, String> buttons = new HashMap<>();
        final Map<Integer, DialogInterface.OnClickListener> callbacks = new HashMap<>();

        Builder(MainActivity activity) {
            a = activity;
        }

        Builder live() {
            if (a.isTvDevice()) {
                live = true;
                maxWidthDp = 480;
            }
            return this;
        }

        Builder setTitle(String value) {
            title = value;
            return this;
        }

        Builder setMessage(String value) {
            message = value;
            return this;
        }

        Builder setView(View value) {
            view = value;
            readingContent = false;
            return this;
        }

        Builder setReadingView(View value) {
            view = value;
            readingContent = true;
            return this;
        }

        Builder wrapChoices() {
            wrapChoices = true;
            return this;
        }

        Builder setWide(boolean value) {
            wide = value;
            return this;
        }

        Builder setMaxWidthDp(int dp) {
            maxWidthDp = Math.max(0, dp);
            return this;
        }

        Builder setDisableContentScroll(boolean value) {
            disableContentScroll = value;
            return this;
        }

        Builder setItems(String[] values, DialogInterface.OnClickListener action) {
            labels = values;
            pick = action;
            return this;
        }

        Builder setSingleChoiceItems(
                String[] values, int checked, DialogInterface.OnClickListener action) {
            selected = checked;
            return setItems(values, action);
        }

        Builder button(int code, String value, DialogInterface.OnClickListener action) {
            buttons.put(code, value);
            callbacks.put(code, action);
            return this;
        }

        Builder setPositiveButton(String value, DialogInterface.OnClickListener action) {
            return button(-1, value, action);
        }

        Builder setNegativeButton(String value, DialogInterface.OnClickListener action) {
            return button(-2, value, action);
        }

        Builder setNeutralButton(String value, DialogInterface.OnClickListener action) {
            return button(-3, value, action);
        }

        Builder setDefaultFocusButton(int which) {
            defaultFocusButton = which;
            return this;
        }

        Builder setOnCancelListener(DialogInterface.OnCancelListener action) {
            cancel = action;
            return this;
        }

        AppDialog create() {
            return new AppDialog(this);
        }

        AppDialog show() {
            AppDialog dialog = create();
            dialog.show();
            return dialog;
        }
    }
}
