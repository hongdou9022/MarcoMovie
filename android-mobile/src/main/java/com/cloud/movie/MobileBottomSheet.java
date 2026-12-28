package com.cloud.movie;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsSeekBar;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Unified mobile bottom sheet (and landscape cinema side-sheet) foundation.
 *
 * <p>Guarantees four invariants:
 * <ol>
 *   <li>Every window, backdrop, and sheet container is tagged with {@link #DRAWER_TAG}
 *       ({@code "mobile-drawer"}) so {@link PluginDialogStyler} NEVER misclassifies or hijacks
 *       app-owned mobile sheets.</li>
 *   <li>Sheets always hug {@code WRAP_CONTENT} height capped cleanly at {@code 76%} of window
 *       height ({@link #computeMaxSheetHeightPx(int)}), eliminating full-screen empty blank space
 *       while letting tall sheets scroll smoothly above the navigation bar inset.</li>
 *   <li>All enter/exit transitions use {@link MotionTokens} curves and honor {@link
 *       MobileMotion#isReduced(Context)} (opacity-only {@code 150ms} when reduced).</li>
 *   <li>Interactive finger-tracking drag-to-dismiss with {@link MobileMotion#rubberBand} overpull
 *       resistance and interruptible {@link MotionSpring} spring-back.</li>
 * </ol>
 */
final class MobileBottomSheet {
    static final String DRAWER_TAG = "mobile-drawer";
    private static final java.util.Set<SheetDialog> ACTIVE_SHEETS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<SheetDialog, Boolean>());

    private MobileBottomSheet() {}

    static boolean hasActiveDialog(MainActivity a) {
        if (a == null) return false;
        synchronized (ACTIVE_SHEETS) {
            for (SheetDialog d : ACTIVE_SHEETS) {
                if (d != null && d.a == a && d.isShowing() && !d.dismissing) {
                    return true;
                }
            }
        }
        return false;
    }

    static void dismissAllActive(MainActivity a) {
        if (a == null) return;
        java.util.List<SheetDialog> doomed = new java.util.ArrayList<>();
        synchronized (ACTIVE_SHEETS) {
            for (SheetDialog d : ACTIVE_SHEETS) {
                if (d != null && d.a == a) doomed.add(d);
            }
        }
        for (SheetDialog d : doomed) {
            d.superDismissQuietly();
        }
    }

    private static void hideDialogSoftInput(Dialog dialog) {
        if (dialog == null) return;
        try {
            Window w = dialog.getWindow();
            if (w == null) return;
            View decor = w.getDecorView();
            if (decor == null) return;
            View focus = w.getCurrentFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            dialog.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                android.os.IBinder token =
                        focus != null && focus.getWindowToken() != null
                                ? focus.getWindowToken()
                                : decor.getWindowToken();
                if (token != null) {
                    imm.hideSoftInputFromWindow(token, 0);
                }
            }
            if (focus != null) {
                focus.clearFocus();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Lightweight handle allowing callers to update sheet header state or trigger animated exit. */
    static final class SheetHandle {
        final Dialog dialog;
        private final TextView subtitleView;
        private final TextView actionBtn;
        private final Runnable animatedDismiss;

        SheetHandle(
                Dialog dialog,
                TextView subtitleView,
                TextView actionBtn,
                Runnable animatedDismiss) {
            this.dialog = dialog;
            this.subtitleView = subtitleView;
            this.actionBtn = actionBtn;
            this.animatedDismiss = animatedDismiss;
        }

        void setOnUserDismissInitiated(Runnable onUserDismissInitiated) {
            if (dialog instanceof SheetDialog) {
                ((SheetDialog) dialog).setOnUserDismissInitiated(onUserDismissInitiated);
            }
        }

        Dialog dialog() {
            return dialog;
        }

        // Android keeps isShowing() true during the exit animation.
        boolean isActive() {
            return dialog != null
                    && dialog.isShowing()
                    && (!(dialog instanceof SheetDialog) || !((SheetDialog) dialog).dismissing);
        }

        void setSubtitle(String subtitle) {
            if (subtitleView == null) return;
            String text = subtitle == null ? "" : subtitle;
            boolean show = !text.isEmpty();
            if (show) {
                if (subtitleView.getVisibility() != View.VISIBLE) {
                    subtitleView.setText(text);
                    MobileMotion.crossfadeVisibility(
                            subtitleView, true, 0f, 1f, MotionTokens.DURATION_MICRO_MS, false);
                } else {
                    MobileMotion.crossfadeText(subtitleView, text);
                }
            } else {
                MobileMotion.crossfadeVisibility(
                        subtitleView, false, 0f, 1f, MotionTokens.DURATION_MICRO_MS, false);
            }
        }

        void setAction(String label, boolean visible) {
            if (actionBtn == null) return;
            if (label != null) {
                actionBtn.setText(label);
            }
            boolean shouldShow =
                    visible && actionBtn.getText() != null && actionBtn.getText().length() > 0;
            MobileMotion.crossfadeVisibility(
                    actionBtn, shouldShow, 0f, 0.85f, MotionTokens.DURATION_MICRO_MS, false);
        }

        void setActionVisible(boolean visible) {
            setAction(null, visible);
        }

        void dismiss() {
            if (animatedDismiss != null) {
                animatedDismiss.run();
            } else if (dialog != null) {
                dialog.dismiss();
            }
        }
    }

    /** Pure-JVM sheet max-height policy (76% of window height). */
    static int computeMaxSheetHeightPx(int windowHeightPx) {
        if (windowHeightPx <= 0) return 0;
        return Math.round(windowHeightPx * 0.76f);
    }

    /** Pure-JVM safe sheet max-height bounding ratio cap against top/bottom system bars. */
    static int computeSafeSheetMaxHeightPx(int windowHeightPx, int topInsetPx, int bottomInsetPx) {
        if (windowHeightPx <= 0) return 0;
        int ratioCap = computeMaxSheetHeightPx(windowHeightPx);
        int safeBudget =
                Math.max(
                        120,
                        windowHeightPx - Math.max(0, topInsetPx) - Math.max(0, bottomInsetPx) - 12);
        return Math.min(ratioCap, safeBudget);
    }

    /** Pure-JVM remaining scroll-body budget after subtracting non-scroll chrome heights. */
    static int computeRemainingScrollHeightPx(
            int maxSheetHeightPx, int chromeHeightPx, int minScrollBodyPx) {
        if (maxSheetHeightPx <= 0) return Math.max(0, minScrollBodyPx);
        return Math.max(minScrollBodyPx, maxSheetHeightPx - Math.max(0, chromeHeightPx));
    }

    // The header and body share the height left after insets, padding and margins.
    static int headerHeightLimit(int available, int target) {
        return Math.min(available, Math.max(target, available - target));
    }

    static int boundedWidth(int available, int margin, int cap) {
        int safe = Math.max(0, available);
        return Math.min(cap, safe - Math.min(safe / 4, Math.max(0, margin)));
    }

    /**
     * Uses a centered floating rounded card capped at 520dp on landscape screens AND on portrait
     * large foldables / tablets (&ge; 560dp wide) so dialogs never stretch 700–850dp edge-to-edge.
     */
    static boolean shouldUseCenteredSheetCard(int widthPx, int heightPx, float density) {
        if (widthPx <= 0 || heightPx <= 0) return false;
        if (widthPx > heightPx) return true;
        float safeDensity = density > 0f ? density : 1f;
        return (widthPx / safeDensity) >= 560f;
    }

    private static boolean isActivityGone(MainActivity a) {
        return a == null || a.isFinishing() || (Build.VERSION.SDK_INT >= 17 && a.isDestroyed());
    }

    static Dialog show(MainActivity a, String title, View content) {
        return show(a, title, null, null, null, content, true);
    }

    static SheetHandle showCustom(
            MainActivity a, String title, View content, final Runnable onDismiss) {
        SheetHandle handle = showHandle(a, title, null, null, null, content, true);
        if (handle.dialog != null && onDismiss != null) {
            handle.dialog.setOnDismissListener(d -> onDismiss.run());
        }
        return handle;
    }

    static Dialog show(
            MainActivity a,
            String title,
            String subtitle,
            String actionLabel,
            Runnable onAction,
            View content,
            boolean allowScroll) {
        return showHandle(a, title, subtitle, actionLabel, onAction, content, allowScroll).dialog;
    }

    static SheetHandle showHandle(
            MainActivity a,
            String title,
            String subtitle,
            String actionLabel,
            Runnable onAction,
            View content,
            boolean allowScroll) {
        if (isActivityGone(a)) {
            return new SheetHandle(null, null, null, null);
        }
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SheetDialog dlg = new SheetDialog(a, false);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        configureSheetWindow(a, dlg, false);

        // Outer root holds full-screen dimming scrim (child 0) + inset-padded sheet host (child 1)
        // so animating the scrim alpha NEVER turns the opaque sheet card semi-transparent or forces
        // an offscreen saveLayer across the entire window during drag/dismiss.
        final FrameLayout backdrop = new FrameLayout(a);
        backdrop.setTag(DRAWER_TAG);
        backdrop.setBackgroundColor(Color.TRANSPARENT);

        final View scrim = new View(a);
        scrim.setTag(DRAWER_TAG);
        scrim.setBackgroundColor(p.scrimBackdrop);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> dlg.dismissByUser());
        backdrop.addView(
                scrim,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final BottomHost sheetHost = new BottomHost(a, true);
        sheetHost.setTag(DRAWER_TAG);
        sheetHost.setBackgroundColor(Color.TRANSPARENT);
        sheetHost.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheetHost.setOnClickListener(v -> dlg.dismissByUser());
        backdrop.addView(
                sheetHost,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final MaxHeightLinearLayout sheet = new MaxHeightLinearLayout(a, 0, a.dp(100));
        sheet.setTag(DRAWER_TAG);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        sheet.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(16));
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(p.bgSheet);
        sheet.setBackground(sheetBg);
        UiCompat.setElevation(sheet, a.dp(16));

        // Centered drag handle
        View handle = new View(a);
        handle.setBackground(a.bg(p.handleColor, 999));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = a.dp(12);
        sheet.addView(handle, handleLp);
        sheetHost.dragHandle = handle;

        // Header bar
        boolean hasTitle = title != null && !title.isEmpty();
        boolean hasSub = subtitle != null && !subtitle.isEmpty();
        boolean hasAction = actionLabel != null && !actionLabel.isEmpty();
        TextView subtitleView = null;
        TextView actionBtn = null;
        if (hasTitle || hasSub || hasAction || onAction != null) {
            LinearLayout header =
                    new LinearLayout(a) {
                        @Override
                        protected void onMeasure(int w, int h) {
                            // Preserve space for the close affordance and title even with long
                            // actions.
                            if (getChildCount() == 3
                                    && MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED) {
                                TextView action = (TextView) getChildAt(1);
                                int cap = Math.max(1, (MeasureSpec.getSize(w) - a.dp(54)) / 2);
                                if (action.getMaxWidth() != cap) action.setMaxWidth(cap);
                            }
                            if (MeasureSpec.getMode(h) == MeasureSpec.AT_MOST) {
                                int limit = headerHeightLimit(MeasureSpec.getSize(h), a.dp(48));
                                h = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
                            }
                            super.onMeasure(w, h);
                        }
                    };
            header.setBaselineAligned(false);
            header.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout titleCol = a.vertical();
            if (hasTitle) {
                TextView titleView = a.text(title, 17f, p.textPrimary);
                titleView.setTypeface(null, Typeface.BOLD);
                titleView.setMaxLines(2);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                titleCol.addView(titleView);
            }
            subtitleView = a.text(hasSub ? subtitle : "", 12.5f, p.textSecondary);
            subtitleView.setPadding(0, a.dp(3), 0, 0);
            subtitleView.setMaxLines(2);
            subtitleView.setEllipsize(TextUtils.TruncateAt.END);
            subtitleView.setVisibility(hasSub ? View.VISIBLE : View.GONE);
            titleCol.addView(subtitleView);
            // A long subtitle must remain reachable when a large font and IME
            // leave only one line above the form. The close/action buttons stay put.
            ScrollView captions = new ScrollView(a);
            captions.setFocusable(false);
            captions.addView(titleCol, new ScrollView.LayoutParams(-1, -2));
            header.addView(captions, new LinearLayout.LayoutParams(0, -2, 1f));

            if (hasAction || onAction != null) {
                actionBtn =
                        a.text(
                                hasAction ? actionLabel : "",
                                14f,
                                MobileTheme.readableText(p.accent, p.bgSheet));
                actionBtn.setMinimumHeight(a.dp(48));
                actionBtn.setMinWidth(a.dp(48));
                actionBtn.setTypeface(null, Typeface.BOLD);
                actionBtn.setGravity(Gravity.CENTER);
                actionBtn.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
                actionBtn.setMaxLines(2);
                actionBtn.setEllipsize(TextUtils.TruncateAt.END);
                actionBtn.setVisibility(hasAction ? View.VISIBLE : View.GONE);
                MobileMotion.bindPress(actionBtn, 0.92f);
                actionBtn.setOnClickListener(
                        v -> {
                            if (onAction != null) onAction.run();
                        });
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
                alp.rightMargin = a.dp(6);
                header.addView(actionBtn, alp);
            }

            FrameLayout closeBtn =
                    buildCloseButton(a, p.bgSubtle, p.textSecondary, dlg::dismissByUser);
            header.addView(closeBtn, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));

            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.bottomMargin = a.dp(14);
            sheet.addView(header, hlp);
            sheetHost.header = header;
        }

        attachSheetContent(a, sheet, content, allowScroll);
        sheet.bindInteractiveDismiss(a, scrim, false, dlg::dismissByUser);
        dlg.attachSheetViews(scrim, sheet);

        FrameLayout.LayoutParams sheetLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sheetHost.addView(sheet, sheetLp);
        bindImeInsets(sheetHost);

        dlg.setContentView(
                backdrop,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.show();
        finalizeSheetWindow(dlg, false);
        if (Build.VERSION.SDK_INT >= 20) {
            sheetHost.requestApplyInsets();
        }
        animateSheetIn(a, dlg, scrim, sheet, false);
        return new SheetHandle(dlg, subtitleView, actionBtn, dlg::dismissProgrammatically);
    }

    /** Keep the same row for the compact picker and recycled, multiline website lists. */
    static LinearLayout pickerRow(
            MainActivity a, MobileTheme.Palette p, String text, boolean active, boolean wrap) {
        LinearLayout optRow = a.row();
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        optRow.setSelected(active);
        optRow.setMinimumHeight(a.dp(50));
        optRow.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        if (active) {
            optRow.setBackground(a.bg(p.pillSelectedFill, 12));
            MobileMotion.bindPress(optRow, 0.985f);
        } else {
            MobileSectionGroup.bindPressHighlight(optRow, p.bgPressed);
        }

        TextView label = a.text(text, 15f, p.textPrimary);
        label.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        label.setSingleLine(false);
        if (!wrap) {
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
        }
        optRow.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

        if (active) {
            MobileIcons.IconView check = MobileIcons.create(a, MobileIcons.IC_CHECK, 18f, p.accent);
            check.setStrokeWidthUnits(2.3f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
            clp.leftMargin = a.dp(12);
            optRow.addView(check, clp);
        }
        return optRow;
    }

    /** Clean borderless Inset Grouped picker sheet with accent selection + vector checkmark. */
    static Dialog showPicker(
            MainActivity a,
            String title,
            String subtitle,
            String[] options,
            int selectedIndex,
            PlayerBubble.IntAction onSelect) {
        return showPicker(a, title, subtitle, null, null, options, selectedIndex, onSelect);
    }

    static Dialog showPicker(
            MainActivity a,
            String title,
            String subtitle,
            String actionLabel,
            Runnable onAction,
            String[] options,
            int selectedIndex,
            PlayerBubble.IntAction onSelect) {
        if (isActivityGone(a)) return null;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SheetHandle[] holder = new SheetHandle[1];

        LinearLayout list = a.vertical();
        list.setPadding(0, a.dp(2), 0, a.dp(4));

        if (options != null) {
            int hairlinePx = MobileTheme.hairlinePx(a);
            for (int i = 0; i < options.length; i++) {
                final int idx = i;
                final boolean active = idx == selectedIndex;

                LinearLayout optRow = pickerRow(a, p, options[i], active, false);
                optRow.setOnClickListener(
                        v -> {
                            if (holder[0] == null || !holder[0].isActive()) return;
                            holder[0].dismiss();
                            if (onSelect != null) onSelect.accept(idx);
                        });
                list.addView(optRow, new LinearLayout.LayoutParams(-1, -2));

                boolean nextIsActive = (i + 1) == selectedIndex;
                if (i + 1 < options.length && !active && !nextIsActive) {
                    View divider = new View(a);
                    divider.setBackgroundColor(p.hairline);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, hairlinePx);
                    dlp.leftMargin = a.dp(14);
                    dlp.rightMargin = a.dp(14);
                    list.addView(divider, dlp);
                }
            }
        }

        holder[0] =
                showHandle(
                        a,
                        title,
                        subtitle,
                        actionLabel,
                        onAction == null
                                ? null
                                : () -> {
                                    if (holder[0] == null || !holder[0].isActive()) return;
                                    holder[0].dismiss();
                                    onAction.run();
                                },
                        list,
                        true);
        return holder[0].dialog;
    }

    static void styleAction(MainActivity a, TextView button, int fill) {
        button.setTypeface(null, Typeface.BOLD);
        if (fill != 0)
            button.setTextColor(MobileTheme.readableText(button.getCurrentTextColor(), fill));
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(a.dp(48));
        button.setPadding(a.dp(16), a.dp(13), a.dp(16), a.dp(13));
        button.setBackground(fill == 0 ? MobileTheme.subtleBg(a, 14) : a.bg(fill, 14));
        MobileMotion.bindPress(button, 0.96f);
    }

    /**
     * Unified confirmation sheet for destructive or irreversible user actions. Spatially separates
     * the high-contrast primary confirmation button above a neutral full-width cancel button.
     */
    static Dialog showConfirm(
            MainActivity a,
            String title,
            String message,
            String confirmLabel,
            boolean destructive,
            Runnable onConfirm) {
        if (isActivityGone(a)) return null;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SheetHandle[] holder = new SheetHandle[1];

        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(4));

        int tint = destructive ? p.danger : p.accent;
        FrameLayout badge = new FrameLayout(a);
        badge.setBackground(a.bg(MobileTheme.withAlpha(tint, p.isDark ? 0x2E : 0x1C), 14));
        MobileIcons.IconView glyph =
                MobileIcons.create(
                        a, destructive ? MobileIcons.IC_WARNING : MobileIcons.IC_INFO, 24f, tint);
        glyph.setStrokeWidthUnits(2.0f);
        badge.addView(glyph, new FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER));
        box.addView(badge, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));

        if (title != null && !title.trim().isEmpty()) {
            TextView titleView = a.text(title.trim(), 17.5f, p.textPrimary);
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
            tlp.topMargin = a.dp(14);
            box.addView(titleView, tlp);
        }

        if (message != null && !message.trim().isEmpty()) {
            TextView msgView = a.text(message.trim(), 13.5f, p.textSecondary);
            msgView.setGravity(Gravity.CENTER);
            msgView.setLineSpacing(a.dp(3f), 1f);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = a.dp(6);
            box.addView(msgView, mlp);
        }

        a.gap(box, 20);

        String primaryText =
                (confirmLabel != null && !confirmLabel.trim().isEmpty())
                        ? confirmLabel.trim()
                        : "确认";
        TextView confirmBtn = a.text(primaryText, 15f, destructive ? 0xFFFFFFFF : p.accentOnFill);
        styleAction(a, confirmBtn, tint);
        TextView cancelBtn = a.text("取消", 15f, p.textPrimary);
        styleAction(a, cancelBtn, 0);

        final boolean[] actionConsumed = {false};
        confirmBtn.setOnClickListener(
                createSingleShotConfirmListener(
                        actionConsumed,
                        confirmBtn,
                        cancelBtn,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                        },
                        onConfirm));
        cancelBtn.setOnClickListener(
                createSingleShotConfirmListener(
                        actionConsumed,
                        cancelBtn,
                        confirmBtn,
                        () -> {
                            if (holder[0] != null) holder[0].dismiss();
                        },
                        null));

        box.addView(confirmBtn, new LinearLayout.LayoutParams(-1, -2));
        a.gap(box, 10);
        box.addView(cancelBtn, new LinearLayout.LayoutParams(-1, -2));

        // A long warning must leave both actions reachable above the IME in split screen.
        holder[0] = showHandle(a, null, null, null, null, box, true);
        holder[0].setOnUserDismissInitiated(() -> actionConsumed[0] = true);
        return holder[0].dialog;
    }

    /**
     * Single-shot click listener for confirmation sheets: disables both buttons immediately upon
     * first activation so rapid double-taps during dismiss animation never trigger duplicate
     * callbacks (e.g., duplicate empty-history diagnostic uploads).
     */
    static View.OnClickListener createSingleShotConfirmListener(
            final boolean[] consumed,
            final View primaryBtn,
            final View secondaryBtn,
            final Runnable dismissAction,
            final Runnable onAction) {
        return v -> {
            if (consumed != null) {
                if (consumed[0]) return;
                consumed[0] = true;
            }
            if (primaryBtn != null) {
                primaryBtn.setEnabled(false);
                primaryBtn.setClickable(false);
                primaryBtn.setAlpha(0.55f);
            }
            if (secondaryBtn != null) {
                secondaryBtn.setEnabled(false);
                secondaryBtn.setClickable(false);
            }
            if (dismissAction != null) dismissAction.run();
            if (onAction != null) onAction.run();
        };
    }

    /**
     * Dark cinema translucent frosted sheet for full-screen / inline player overlays. Slides from
     * the right ({@code 320dp} side drawer) in landscape when {@code preferSideInLandscape} is
     * true, or from the bottom in portrait.
     */
    static Dialog showPlayerSheet(
            MainActivity a, String title, View content, boolean preferSideInLandscape) {
        return showPlayerHandle(a, title, content, preferSideInLandscape, null).dialog;
    }

    static Dialog showPlayerSheet(
            MainActivity a,
            String title,
            View content,
            boolean preferSideInLandscape,
            Runnable onBack) {
        return showPlayerHandle(a, title, content, preferSideInLandscape, onBack).dialog;
    }

    static SheetHandle showPlayerHandle(
            MainActivity a, String title, View content, boolean preferSideInLandscape) {
        return showPlayerHandle(a, title, content, preferSideInLandscape, null);
    }

    static SheetHandle showPlayerHandle(
            MainActivity a,
            String title,
            View content,
            boolean preferSideInLandscape,
            final Runnable onBack) {
        return showPlayerHandle(a, title, content, preferSideInLandscape, onBack, true);
    }

    static SheetHandle showPlayerHandle(
            MainActivity a,
            String title,
            View content,
            boolean preferSideInLandscape,
            Runnable onBack,
            boolean allowScroll) {
        if (isActivityGone(a)) {
            return new SheetHandle(null, null, null, null);
        }
        final boolean sideMode = !a.isPortrait() && preferSideInLandscape;
        final SheetDialog dlg = new SheetDialog(a, sideMode);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        configureSheetWindow(a, dlg, true);

        final FrameLayout backdrop = new FrameLayout(a);
        backdrop.setTag(DRAWER_TAG);
        backdrop.setBackgroundColor(Color.TRANSPARENT);

        final View scrim = new View(a);
        scrim.setTag(DRAWER_TAG);
        scrim.setBackgroundColor(0x66000000);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> dlg.dismissByUser());
        backdrop.addView(
                scrim,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final FrameLayout sheetHost = sideMode ? new FrameLayout(a) : new BottomHost(a, false);
        sheetHost.setTag(DRAWER_TAG);
        sheetHost.setBackgroundColor(Color.TRANSPARENT);
        sheetHost.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheetHost.setOnClickListener(v -> dlg.dismissByUser());
        backdrop.addView(
                sheetHost,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int winW = a.windowWidth();
        int winH = a.windowHeight();
        int navInset = a.navigationBarHeight();
        boolean solid = a.isReducedTransparency();

        final MaxHeightLinearLayout sheet =
                new MaxHeightLinearLayout(
                        a,
                        sideMode
                                ? winH
                                : computeSafeSheetMaxHeightPx(winH, a.statusBarHeight(), navInset),
                        a.dp(100));
        sheet.setTag(DRAWER_TAG);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        sheet.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(solid ? 0xF5141720 : 0xE0141720);
        float r = a.dp(22);
        if (sideMode) {
            sheetBg.setCornerRadii(new float[] {r, r, 0f, 0f, 0f, 0f, r, r});
            sheet.setPadding(a.dp(18), a.dp(18), a.dp(18), a.dp(18));
        } else {
            sheetBg.setCornerRadii(new float[] {r, r, r, r, 0f, 0f, 0f, 0f});
            sheet.setPadding(a.dp(18), a.dp(10), a.dp(18), navInset + a.dp(16));
        }
        sheetBg.setStroke(MobileTheme.hairlinePx(a), 0x22FFFFFF);
        sheet.setBackground(sheetBg);
        UiCompat.setElevation(sheet, a.dp(16));

        if (!sideMode) {
            View handle = new View(a);
            handle.setBackground(a.bg(0x3DFFFFFF, 999));
            LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(4));
            handleLp.gravity = Gravity.CENTER_HORIZONTAL;
            handleLp.bottomMargin = a.dp(12);
            sheet.addView(handle, handleLp);
        }

        if (title != null && !title.isEmpty()) {
            LinearLayout header = a.row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            if (onBack != null) {
                FrameLayout backBtn = new FrameLayout(a);
                backBtn.setTag("mobile-sheet-back-btn");
                backBtn.setContentDescription("返回上一级");
                backBtn.setBackground(MobileIcons.insetDisc(a, a.bg(0x22FFFFFF, 999), 30));
                backBtn.addView(
                        MobileIcons.create(a, MobileIcons.IC_BACK, 16f, 0xFFF3F5F9),
                        new FrameLayout.LayoutParams(a.dp(16), a.dp(16), Gravity.CENTER));
                MobileMotion.bindPress(backBtn, 0.90f);
                backBtn.setOnClickListener(
                        v -> {
                            dlg.dismiss();
                            onBack.run();
                        });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(a.dp(48), a.dp(48));
                blp.rightMargin = a.dp(2);
                header.addView(backBtn, blp);
            }
            TextView titleView = a.text(title, 16.5f, 0xFFF3F5F9);
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

            FrameLayout closeBtn = buildCloseButton(a, 0x22FFFFFF, 0xFFD1D5DB, dlg::dismissByUser);
            header.addView(closeBtn, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));

            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.bottomMargin = a.dp(12);
            sheet.addView(header, hlp);
        }

        attachSheetContent(a, sheet, content, allowScroll);
        sheet.bindInteractiveDismiss(a, scrim, sideMode, dlg::dismissByUser);
        dlg.attachSheetViews(scrim, sheet);

        FrameLayout.LayoutParams sheetLp;
        if (sideMode) {
            int sideW = Math.min(a.dp(320), Math.max(a.dp(260), Math.round(winW * 0.48f)));
            sheetLp =
                    new FrameLayout.LayoutParams(
                            sideW,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.RIGHT | Gravity.FILL_VERTICAL);
        } else {
            sheetLp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        }
        sheetHost.addView(sheet, sheetLp);
        if (!sideMode) {
            bindImeInsets((BottomHost) sheetHost);
        }

        dlg.setContentView(
                backdrop,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.show();
        finalizeSheetWindow(dlg, sideMode);
        if (!sideMode && Build.VERSION.SDK_INT >= 20) {
            sheetHost.requestApplyInsets();
        }
        animateSheetIn(a, dlg, scrim, sheet, sideMode);
        return new SheetHandle(dlg, null, null, dlg::dismissAnimated);
    }

    private static void configureSheetWindow(MainActivity a, Dialog dlg, boolean playerMode) {
        Window w = dlg.getWindow();
        if (w == null) return;
        w.setWindowAnimations(0);
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (playerMode) {
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        } else {
            // Keep the sheet truly edge-to-edge without expensive cross-window blur-behind so the
            // system status bar stays responsive, tear-free, and zero-lag on Android 12-16.
            if (Build.VERSION.SDK_INT >= 21) {
                w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.clearFlags(
                        WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
        }
        View decor = w.getDecorView();
        if (decor != null) {
            decor.setTag(DRAWER_TAG);
            if (!playerMode && Build.VERSION.SDK_INT >= 21 && Build.VERSION.SDK_INT < 30) {
                int vis =
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                if (!MobileTheme.of(a).isDark) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    }
                    if (Build.VERSION.SDK_INT >= 26) {
                        vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                decor.setSystemUiVisibility(vis);
            }
            if (!playerMode && Build.VERSION.SDK_INT >= 30) {
                try {
                    android.view.WindowInsetsController ctrl = w.getInsetsController();
                    if (ctrl != null) {
                        int mask =
                                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                        | android.view.WindowInsetsController
                                                .APPEARANCE_LIGHT_NAVIGATION_BARS;
                        boolean lightBars = !MobileTheme.of(a).isDark;
                        ctrl.setSystemBarsAppearance(lightBars ? mask : 0, mask);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void finalizeSheetWindow(Dialog dlg, boolean sideMode) {
        Window w = dlg.getWindow();
        if (w == null) return;
        w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        w.setGravity(
                sideMode
                        ? (Gravity.RIGHT | Gravity.FILL_VERTICAL)
                        : (Gravity.BOTTOM | Gravity.FILL_HORIZONTAL));
        View decor = w.getDecorView();
        if (decor != null) {
            decor.setTag(DRAWER_TAG);
            decor.setPadding(0, 0, 0, 0);
        }
    }

    // The legacy system inset already covers the IME and navigation bar together.
    static int legacyImeBottom(int systemBottom, int stableBottom) {
        return systemBottom > Math.max(0, stableBottom) ? systemBottom : 0;
    }

    static int bottomMargin(boolean card, int nav, int ime, int gap) {
        return card && ime == 0 ? nav + gap : 0;
    }

    static int bottomPadding(boolean card, int nav, int ime, int gap) {
        return gap + (!card && ime == 0 ? nav : 0);
    }

    /** Re-evaluate all four edges in the current window. A split may only change width. */
    private static final class BottomHost extends FrameLayout {
        private final MainActivity activity;
        private final boolean adaptive;
        private int nav;
        private int ime;
        private Boolean rounded;
        private View dragHandle;
        private View header;

        BottomHost(MainActivity a, boolean adaptive) {
            super(a);
            this.activity = a;
            this.adaptive = adaptive;
            nav = a.navigationBarHeight();
        }

        void applyInsets(int imeBottom, int navBottom) {
            int nextIme = imeBottom > 0 ? Math.max(imeBottom, navBottom) : 0;
            if (ime == nextIme && nav == navBottom) return;
            ime = nextIme;
            nav = navBottom;
            setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), ime);
            requestLayout();
        }

        @Override
        protected void onMeasure(int w, int h) {
            if (getChildCount() > 0
                    && MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED
                    && MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) {
                MaxHeightLinearLayout sheet = (MaxHeightLinearLayout) getChildAt(0);
                int width = MeasureSpec.getSize(w);
                int height = MeasureSpec.getSize(h);
                int usable = width - getPaddingLeft() - getPaddingRight();
                boolean card =
                        adaptive
                                && shouldUseCenteredSheetCard(
                                        width, height, getResources().getDisplayMetrics().density);
                // A 120dp strip above the keyboard otherwise leaves only a few pixels
                // for the scroll body after the grabber, header, padding and outer gap.
                int top = getPaddingTop();
                int safeHeight = computeSafeSheetMaxHeightPx(height, top, nav);
                int room = ime > 0 ? height - ime - top : safeHeight - (card ? 0 : nav);
                boolean compact = adaptive && room < activity.dp(180);
                int gap = activity.dp(compact ? 4 : 16);
                int topPad = activity.dp(compact ? 4 : 10);
                if (dragHandle != null) dragHandle.setVisibility(compact ? GONE : VISIBLE);
                if (header != null) {
                    ((LinearLayout.LayoutParams) header.getLayoutParams()).bottomMargin =
                            activity.dp(compact ? 4 : 14);
                }
                LayoutParams lp = (LayoutParams) sheet.getLayoutParams();
                lp.width =
                        card
                                ? boundedWidth(usable, activity.dp(48), activity.dp(520))
                                : LayoutParams.MATCH_PARENT;
                lp.bottomMargin = bottomMargin(card, nav, ime, gap);
                int pad = bottomPadding(card, nav, ime, gap);
                if (sheet.getPaddingBottom() != pad || sheet.getPaddingTop() != topPad) {
                    sheet.setPadding(sheet.getPaddingLeft(), topPad, sheet.getPaddingRight(), pad);
                }
                if (adaptive && (rounded == null || rounded != card)) {
                    rounded = card;
                    float r = activity.dp(24);
                    float lower = card ? r : 0f;
                    ((GradientDrawable) sheet.getBackground())
                            .setCornerRadii(new float[] {r, r, r, r, lower, lower, lower, lower});
                }
                int cap = ime > 0 ? Math.max(1, height - ime - top - gap) : safeHeight;
                sheet.setMaxHeightPx(cap);
            }
            super.onMeasure(w, h);
        }
    }

    private static void bindImeInsets(final BottomHost backdrop) {
        if (Build.VERSION.SDK_INT < 21) return;
        backdrop.setOnApplyWindowInsetsListener(
                (v, insets) -> {
                    int left = insets.getSystemWindowInsetLeft();
                    int right = insets.getSystemWindowInsetRight();
                    int top = insets.getSystemWindowInsetTop();
                    if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                        left = Math.max(left, insets.getDisplayCutout().getSafeInsetLeft());
                        right = Math.max(right, insets.getDisplayCutout().getSafeInsetRight());
                        top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
                    }
                    backdrop.setPadding(left, top, right, backdrop.getPaddingBottom());
                    if (Build.VERSION.SDK_INT >= 30) {
                        int imeB = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                        int navB =
                                insets.getInsets(android.view.WindowInsets.Type.navigationBars())
                                        .bottom;
                        backdrop.applyInsets(imeB, navB);
                    } else {
                        int sysB = insets.getSystemWindowInsetBottom();
                        int stableB = insets.getStableInsetBottom();
                        backdrop.applyInsets(
                                legacyImeBottom(sysB, stableB), Math.min(sysB, stableB));
                    }
                    return insets;
                });

        if (Build.VERSION.SDK_INT >= 30) {
            backdrop.setWindowInsetsAnimationCallback(
                    new android.view.WindowInsetsAnimation.Callback(
                            android.view.WindowInsetsAnimation.Callback
                                    .DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                        @Override
                        public android.view.WindowInsets onProgress(
                                android.view.WindowInsets insets,
                                java.util.List<android.view.WindowInsetsAnimation> running) {
                            int imeB =
                                    insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                            int navB =
                                    insets.getInsets(
                                                    android.view.WindowInsets.Type.navigationBars())
                                            .bottom;
                            backdrop.applyInsets(imeB, navB);
                            return insets;
                        }
                    });
        }
    }

    private static void attachSheetContent(
            MainActivity a, MaxHeightLinearLayout sheet, View content, boolean allowScroll) {
        if (content == null) return;
        if (content.getParent() instanceof ViewGroup) {
            ((ViewGroup) content.getParent()).removeView(content);
        }
        if (allowScroll) {
            MaxHeightScrollView scroll = new MaxHeightScrollView(a);
            scroll.setFillViewport(true);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            scroll.addView(
                    content,
                    new ScrollView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
            sheet.setScrollBody(scroll);
            sheet.addView(
                    scroll,
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            sheet.addView(
                    content,
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static FrameLayout buildCloseButton(
            MainActivity a, int circleColor, int iconColor, Runnable onClick) {
        FrameLayout btn = new FrameLayout(a);
        btn.setContentDescription("关闭");
        btn.setBackground(MobileIcons.insetDisc(a, a.bg(circleColor, 999), 32));
        MobileIcons.IconView closeIcon =
                MobileIcons.create(a, MobileIcons.IC_CLOSE, 14f, iconColor);
        closeIcon.setStrokeWidthUnits(2.2f);
        btn.addView(closeIcon, new FrameLayout.LayoutParams(a.dp(14), a.dp(14), Gravity.CENTER));
        MobileMotion.bindPress(btn, 0.90f);
        btn.setOnClickListener(
                v -> {
                    if (onClick != null) onClick.run();
                });
        return btn;
    }

    private static void animateSheetIn(
            MainActivity a, SheetDialog dlg, View backdrop, View sheet, boolean fromRight) {
        if (MobileMotion.isReduced(a)) {
            backdrop.setAlpha(0f);
            sheet.setAlpha(0f);
            backdrop.animate()
                    .alpha(1f)
                    .setDuration(MotionTokens.REDUCE_MOTION_TRANSITION_DURATION_MS)
                    .setInterpolator(MotionTokens.createLinearInterpolator())
                    .start();
            sheet.animate()
                    .alpha(1f)
                    .setDuration(MotionTokens.REDUCE_MOTION_TRANSITION_DURATION_MS)
                    .setInterpolator(MotionTokens.createLinearInterpolator())
                    .start();
            return;
        }
        backdrop.setAlpha(0f);
        backdrop.animate()
                .alpha(1f)
                .setDuration(MotionTokens.DURATION_FAST_MS)
                .setInterpolator(MotionTokens.createDecelerateInterpolator())
                .start();
        final float fallbackOffset = fromRight ? a.dp(240) : a.dp(260);
        if (fromRight) {
            sheet.setTranslationX(fallbackOffset);
        } else {
            sheet.setTranslationY(fallbackOffset);
        }
        final android.view.ViewTreeObserver.OnPreDrawListener preDraw =
                new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        if (sheet.getViewTreeObserver().isAlive()) {
                            sheet.getViewTreeObserver().removeOnPreDrawListener(this);
                        }
                        if (dlg != null) {
                            dlg.clearEnterPreDrawListener(this);
                            if (dlg.dismissing || !dlg.isShowing()) return true;
                        }
                        if (isActivityGone(a) || !UiCompat.isAttached(sheet)) return true;
                        if (fromRight) {
                            float dx = Math.max(a.dp(140), sheet.getWidth());
                            sheet.setTranslationX(dx);
                            sheet.animate()
                                    .translationX(0f)
                                    .setDuration(MotionTokens.DURATION_STANDARD_MS)
                                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                                    .start();
                        } else {
                            int bottomMargin =
                                    sheet.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                                            ? ((ViewGroup.MarginLayoutParams)
                                                            sheet.getLayoutParams())
                                                    .bottomMargin
                                            : 0;
                            float dy =
                                    sheet.getHeight() > 0
                                            ? Math.max(a.dp(140), sheet.getHeight() + bottomMargin)
                                            : fallbackOffset;
                            sheet.setTranslationY(dy);
                            sheet.animate()
                                    .translationY(0f)
                                    .setDuration(MotionTokens.DURATION_STANDARD_MS)
                                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                                    .start();
                        }
                        return true;
                    }
                };
        if (dlg != null) {
            dlg.setEnterPreDrawListener(preDraw);
        }
        sheet.getViewTreeObserver().addOnPreDrawListener(preDraw);
    }

    /** Custom Dialog with idempotent animated exit across backdrop tap, close, Back, and programmatic dismiss. */
    private static final class SheetDialog extends Dialog {
        private final MainActivity a;
        private final boolean sideMode;
        private View backdrop;
        private MaxHeightLinearLayout sheet;
        private android.view.ViewTreeObserver.OnPreDrawListener enterPreDrawListener;
        private boolean dismissing;
        private Runnable onUserDismissInitiated;
        private boolean userDismissFired;

        SheetDialog(MainActivity a, boolean sideMode) {
            super(a, android.R.style.Theme_Translucent_NoTitleBar);
            this.a = a;
            this.sideMode = sideMode;
        }

        void setEnterPreDrawListener(android.view.ViewTreeObserver.OnPreDrawListener listener) {
            this.enterPreDrawListener = listener;
        }

        void clearEnterPreDrawListener(android.view.ViewTreeObserver.OnPreDrawListener listener) {
            if (this.enterPreDrawListener == listener) {
                this.enterPreDrawListener = null;
            }
        }

        private void detachEnterPreDrawListener() {
            android.view.ViewTreeObserver.OnPreDrawListener listener = this.enterPreDrawListener;
            this.enterPreDrawListener = null;
            if (listener != null && sheet != null) {
                try {
                    if (sheet.getViewTreeObserver().isAlive()) {
                        sheet.getViewTreeObserver().removeOnPreDrawListener(listener);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void show() {
            synchronized (ACTIVE_SHEETS) {
                ACTIVE_SHEETS.add(this);
            }
            super.show();
            a.syncAutoPip();
        }

        @Override
        protected void onStop() {
            detachEnterPreDrawListener();
            synchronized (ACTIVE_SHEETS) {
                ACTIVE_SHEETS.remove(this);
            }
            super.onStop();
            a.syncAutoPip();
        }

        void setOnUserDismissInitiated(Runnable hook) {
            this.onUserDismissInitiated = hook;
        }

        void attachSheetViews(View backdrop, MaxHeightLinearLayout sheet) {
            this.backdrop = backdrop;
            this.sheet = sheet;
        }

        private void fireUserDismissOnce() {
            if (userDismissFired) return;
            userDismissFired = true;
            Runnable hook = onUserDismissInitiated;
            if (hook != null) {
                try {
                    hook.run();
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void onBackPressed() {
            dismissByUser();
        }

        @Override
        public void cancel() {
            dismissByUser();
        }

        @Override
        public void dismiss() {
            if (dismissing) {
                return;
            }
            dismissAnimated();
        }

        void dismissByUser() {
            dismissAnimated(true);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            return dismissing || super.dispatchTouchEvent(event);
        }

        void dismissProgrammatically() {
            dismissAnimated();
        }

        void dismissAnimated() {
            dismissAnimated(false);
        }

        private void dismissAnimated(boolean byUser) {
            if (dismissing) return;
            dismissing = true;
            if (byUser) fireUserDismissOnce();
            detachEnterPreDrawListener();
            hideDialogSoftInput(this);
            if (sheet != null) {
                sheet.stopSpringBack();
            }
            if (!isShowing()
                    || isActivityGone(a)
                    || backdrop == null
                    || sheet == null
                    || !UiCompat.isAttached(sheet)) {
                superDismissQuietly();
                return;
            }
            backdrop.animate().cancel();
            sheet.animate().cancel();
            final android.animation.AnimatorListenerAdapter finishListener =
                    new android.animation.AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(android.animation.Animator animation) {
                            if (backdrop != null) {
                                backdrop.setAlpha(0f);
                            }
                            if (sheet != null) {
                                sheet.animate().setListener(null);
                                sheet.setVisibility(View.INVISIBLE);
                            }
                            superDismissQuietly();
                        }

                        @Override
                        public void onAnimationCancel(android.animation.Animator animation) {
                            if (backdrop != null) {
                                backdrop.setAlpha(0f);
                            }
                            if (sheet != null) {
                                sheet.animate().setListener(null);
                                sheet.setVisibility(View.INVISIBLE);
                            }
                            superDismissQuietly();
                        }
                    };
            if (MobileMotion.isReduced(a)) {
                backdrop.animate()
                        .alpha(0f)
                        .setDuration(MotionTokens.REDUCE_MOTION_TRANSITION_DURATION_MS)
                        .setInterpolator(MotionTokens.createLinearInterpolator())
                        .start();
                sheet.animate()
                        .alpha(0f)
                        .setDuration(MotionTokens.REDUCE_MOTION_TRANSITION_DURATION_MS)
                        .setInterpolator(MotionTokens.createLinearInterpolator())
                        .setListener(finishListener)
                        .start();
                return;
            }
            int dur = MotionTokens.DURATION_FAST_MS;
            backdrop.animate()
                    .alpha(0f)
                    .setDuration(dur)
                    .setInterpolator(MotionTokens.createAccelerateInterpolator())
                    .start();
            if (sideMode) {
                float targetX = Math.max(a.dp(140), sheet.getWidth());
                sheet.animate()
                        .translationX(targetX)
                        .setDuration(dur)
                        .setInterpolator(MotionTokens.createAccelerateInterpolator())
                        .setListener(finishListener)
                        .start();
            } else {
                int bottomMargin =
                        sheet.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                                ? ((ViewGroup.MarginLayoutParams) sheet.getLayoutParams())
                                        .bottomMargin
                                : 0;
                float targetY = Math.max(a.dp(160), sheet.getHeight() + bottomMargin);
                sheet.animate()
                        .translationY(targetY)
                        .setDuration(dur)
                        .setInterpolator(MotionTokens.createAccelerateInterpolator())
                        .setListener(finishListener)
                        .start();
            }
        }

        private void superDismissQuietly() {
            dismissing = true;
            detachEnterPreDrawListener();
            hideDialogSoftInput(this);
            synchronized (ACTIVE_SHEETS) {
                ACTIVE_SHEETS.remove(this);
            }
            try {
                if (sheet != null) {
                    sheet.animate().setListener(null);
                    sheet.stopSpringBack();
                }
                super.dismiss();
            } catch (Throwable ignored) {
            }
            a.syncAutoPip();
        }
    }

    /**
     * Vertical sheet container that caps total height to {@code maxHeightPx}, dynamically bounds
     * any child {@link MaxHeightScrollView}, and provides interruptible finger-tracking drag to
     * dismiss with {@link MobileMotion#rubberBand} overpull and {@link MotionSpring} settle.
     */
    static final class MaxHeightLinearLayout extends LinearLayout {
        private int maxHeightPx;
        private final int minScrollBodyPx;
        private MaxHeightScrollView scrollBody;

        private MainActivity host;
        private View backdrop;
        private boolean sideMode;
        private Runnable onDismissRequest;
        private int touchSlop;
        private boolean tracking;
        private View touchedScrollBody;
        private float downRawX;
        private float downRawY;
        private float startTranslation;
        private VelocityTracker velocityTracker;
        private MotionLoop.Step springBackStep;

        MaxHeightLinearLayout(Context context, int maxHeightPx, int minScrollBodyPx) {
            super(context);
            this.maxHeightPx = maxHeightPx;
            this.minScrollBodyPx = minScrollBodyPx;
            this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        void setMaxHeightPx(int maxHeightPx) {
            if (this.maxHeightPx != maxHeightPx) {
                this.maxHeightPx = maxHeightPx;
                requestLayout();
            }
        }

        void setScrollBody(MaxHeightScrollView body) {
            this.scrollBody = body;
        }

        void bindInteractiveDismiss(
                MainActivity host, View backdrop, boolean sideMode, Runnable onDismissRequest) {
            this.host = host;
            this.backdrop = backdrop;
            this.sideMode = sideMode;
            this.onDismissRequest = onDismissRequest;
        }

        void stopSpringBack() {
            if (springBackStep != null) {
                MotionLoop.remove(springBackStep);
                springBackStep = null;
            }
        }

        private void recycleVelocity() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopSpringBack();
            recycleVelocity();
            super.onDetachedFromWindow();
        }

        // Some panels supply their own scroll view below a fixed header.
        private View scrollBodyAt(View view, float x, float y) {
            if (view instanceof android.widget.AbsListView) return view;
            if (!(view instanceof ViewGroup)) return null;
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE) continue;
                float cx = x + group.getScrollX() - child.getX();
                float cy = y + group.getScrollY() - child.getY();
                if (cx >= 0 && cy >= 0 && cx < child.getWidth() && cy < child.getHeight()) {
                    View nested = scrollBodyAt(child, cx, cy);
                    if (nested != null) return nested;
                }
            }
            return view instanceof ScrollView ? (ScrollView) view : null;
        }

        private boolean hasScrollableHorizontalChild(View v, float localX, float localY) {
            if (v == null || v.getVisibility() != View.VISIBLE) return false;
            if (v instanceof MobileSectionGroup.SegmentedTrackView || v instanceof AbsSeekBar) {
                return true;
            }
            if (v instanceof HorizontalScrollView) {
                return v.canScrollHorizontally(-1) || v.canScrollHorizontally(1);
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View c = vg.getChildAt(i);
                    float cx = localX - c.getLeft() + vg.getScrollX();
                    float cy = localY - c.getTop() + vg.getScrollY();
                    if (cx >= 0f
                            && cx <= c.getWidth()
                            && cy >= 0f
                            && cy <= c.getHeight()
                            && hasScrollableHorizontalChild(c, cx, cy)) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (host == null || onDismissRequest == null) {
                return super.onInterceptTouchEvent(ev);
            }
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                tracking = false;
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                touchedScrollBody = scrollBodyAt(this, ev.getX(), ev.getY());
                startTranslation = sideMode ? getTranslationX() : getTranslationY();
                recycleVelocity();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                // Catching sheet mid-spring immediately interrupts the spring!
                if (springBackStep != null && Math.abs(startTranslation) > 1f) {
                    stopSpringBack();
                    tracking = true;
                    return true;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dx = ev.getRawX() - downRawX;
                float dy = ev.getRawY() - downRawY;
                if (sideMode) {
                    if (dx > touchSlop
                            && Math.abs(dx) > Math.abs(dy) * 1.25f
                            && !hasScrollableHorizontalChild(this, ev.getX(), ev.getY())) {
                        tracking = true;
                        downRawX = ev.getRawX();
                        startTranslation = getTranslationX();
                        return true;
                    }
                } else {
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.25f) {
                        if (touchedScrollBody == null
                                || (dy > 0f && !touchedScrollBody.canScrollVertically(-1))) {
                            tracking = true;
                            downRawY = ev.getRawY();
                            startTranslation = getTranslationY();
                            return true;
                        }
                    }
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                tracking = false;
                recycleVelocity();
            }
            return super.onInterceptTouchEvent(ev);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (host == null || onDismissRequest == null) {
                return super.onTouchEvent(ev);
            }
            int action = ev.getActionMasked();
            if (velocityTracker != null) {
                velocityTracker.addMovement(ev);
            }
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                startTranslation = sideMode ? getTranslationX() : getTranslationY();
                if (springBackStep != null) {
                    stopSpringBack();
                    tracking = true;
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float delta = sideMode ? (ev.getRawX() - downRawX) : (ev.getRawY() - downRawY);
                if (!tracking) {
                    float other = sideMode ? (ev.getRawY() - downRawY) : (ev.getRawX() - downRawX);
                    if (Math.abs(delta) > touchSlop && Math.abs(delta) > Math.abs(other) * 1.2f) {
                        tracking = true;
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        startTranslation = sideMode ? getTranslationX() : getTranslationY();
                        delta = 0f;
                    } else {
                        return true;
                    }
                }
                float raw = startTranslation + delta;
                float extent = sideMode ? host.dp(36) : host.dp(48);
                float applied = raw >= 0f ? raw : -MobileMotion.rubberBand(-raw, extent);
                if (sideMode) {
                    setTranslationX(applied);
                } else {
                    setTranslationY(applied);
                }
                updateBackdropAlphaForOffset(applied);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float vel = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    vel =
                            sideMode
                                    ? velocityTracker.getXVelocity()
                                    : velocityTracker.getYVelocity();
                }
                recycleVelocity();
                boolean wasTracking = tracking;
                tracking = false;
                if (!wasTracking) {
                    return true;
                }
                float currentOffset = sideMode ? getTranslationX() : getTranslationY();
                float size =
                        sideMode
                                ? Math.max(host.dp(180), getWidth())
                                : Math.max(host.dp(140), getHeight());
                float flingThreshold = host.dp(900);
                if (action == MotionEvent.ACTION_UP
                        && MobileMotion.shouldDismissSheetOnRelease(
                                currentOffset, vel, size, 0.30f, flingThreshold)) {
                    onDismissRequest.run();
                } else {
                    springBackToRest(currentOffset, vel);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }

        private void updateBackdropAlphaForOffset(float offsetPx) {
            if (backdrop == null) return;
            float denom = sideMode ? Math.max(1f, getWidth()) : Math.max(1f, getHeight());
            float progress = Math.max(0f, Math.min(1f, offsetPx / denom));
            backdrop.setAlpha(1f - progress * 0.72f);
        }

        private void springBackToRest(float startOffset, float initialVelocity) {
            stopSpringBack();
            if (MobileMotion.isReduced(host) || Math.abs(startOffset) < 0.5f) {
                if (sideMode) setTranslationX(0f);
                else setTranslationY(0f);
                if (backdrop != null) backdrop.setAlpha(1f);
                return;
            }
            final MotionSpring spring =
                    new MotionSpring(
                            startOffset,
                            MotionTokens.SPRING_PLAYER_TRANSITION.motionSpringFrequency,
                            0.5f);
            spring.velocity = Math.max(-4000f, Math.min(4000f, initialVelocity));
            spring.target(0f);
            springBackStep =
                    dt -> {
                        if (!UiCompat.isAttached(this)) {
                            springBackStep = null;
                            return false;
                        }
                        boolean moving = spring.step(dt);
                        if (sideMode) setTranslationX(spring.value);
                        else setTranslationY(spring.value);
                        updateBackdropAlphaForOffset(spring.value);
                        if (!moving) {
                            if (sideMode) setTranslationX(0f);
                            else setTranslationY(0f);
                            if (backdrop != null) backdrop.setAlpha(1f);
                            springBackStep = null;
                        }
                        return moving;
                    };
            MotionLoop.add(springBackStep);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int effectiveMax = maxHeightPx;
            int hMode = MeasureSpec.getMode(heightMeasureSpec);
            int hSize = MeasureSpec.getSize(heightMeasureSpec);
            if (effectiveMax > 0) {
                int bound =
                        hMode == MeasureSpec.UNSPECIFIED
                                ? effectiveMax
                                : Math.min(hSize, effectiveMax);
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(bound, MeasureSpec.AT_MOST);
                effectiveMax = bound;
            } else if (hMode != MeasureSpec.UNSPECIFIED) {
                effectiveMax = hSize;
            }

            if (scrollBody != null && effectiveMax > 0) {
                int chromeH = getPaddingTop() + getPaddingBottom();
                int childHSpec = MeasureSpec.makeMeasureSpec(effectiveMax, MeasureSpec.AT_MOST);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (child == scrollBody || child.getVisibility() == View.GONE) continue;
                    // Respect child LayoutParams (e.g. 4dp drag handle) instead of passing
                    // AT_MOST(effectiveMax) raw to View.onMeasure which returns effectiveMax!
                    measureChildWithMargins(child, widthMeasureSpec, 0, childHSpec, 0);
                    chromeH += child.getMeasuredHeight();
                    if (child.getLayoutParams() instanceof MarginLayoutParams) {
                        MarginLayoutParams mlp = (MarginLayoutParams) child.getLayoutParams();
                        chromeH += mlp.topMargin + mlp.bottomMargin;
                    }
                }
                int remaining =
                        computeRemainingScrollHeightPx(effectiveMax, chromeH, minScrollBodyPx);
                scrollBody.setMaxHeightPx(remaining);
            }

            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    static final class MaxHeightScrollView extends ScrollView {
        private int maxHeightPx;

        MaxHeightScrollView(Context context) {
            super(context);
        }

        void setMaxHeightPx(int px) {
            this.maxHeightPx = px;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxHeightPx > 0) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int bound =
                        mode == MeasureSpec.UNSPECIFIED ? maxHeightPx : Math.min(size, maxHeightPx);
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(bound, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }
}
