package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;

/** Custom anchored controls; no platform alert/list chrome. */
final class PlayerBubble {
    private static final Typeface TV_MEDIUM_TYPEFACE =
            Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface TV_REGULAR_TYPEFACE =
            Typeface.create("sans-serif", Typeface.NORMAL);
    private static final java.util.WeakHashMap<Dialog, LiveController> LIVE_CONTROLLERS =
            new java.util.WeakHashMap<>();

    interface IntAction {
        void accept(int index);
    }

    static final class Row {
        final String key;
        final String label;
        final boolean header;
        final boolean checked;
        final int actionIndex;
        final boolean dismissOnClick;

        private Row(
                String key,
                String label,
                boolean header,
                boolean checked,
                int actionIndex,
                boolean dismissOnClick) {
            this.label = label == null ? "" : label;
            this.header = header;
            this.checked = checked;
            this.actionIndex = actionIndex;
            this.dismissOnClick = dismissOnClick;
            String k = key == null ? "" : key.trim();
            this.key = k.isEmpty() ? ((header ? "H:" : "I:") + this.label) : k;
        }

        static Row header(String title) {
            return new Row("H:" + (title == null ? "" : title), title, true, false, -1, false);
        }

        static Row item(int actionIndex, String label, boolean checked) {
            return new Row("", label, false, checked, actionIndex, true);
        }

        static Row itemWithKey(
                int actionIndex,
                String key,
                String label,
                boolean checked,
                boolean dismissOnClick) {
            return new Row(key, label, false, checked, actionIndex, dismissOnClick);
        }
    }

    /**
     * Updates an already-showing {@link PlayerBubble} dialog in place without dismissing or
     * recreating its window, preserving TV remote focus and scroll position.
     */
    static boolean updateStructured(
            Dialog dialog,
            String title,
            String statusBanner,
            java.util.List<Row> rows,
            IntAction action) {
        if (dialog == null || !dialog.isShowing() || rows == null) return false;
        LiveController controller = LIVE_CONTROLLERS.get(dialog);
        if (controller == null) return false;
        return controller.update(title, statusBanner, rows, action);
    }

    static Dialog show(
            MainActivity a,
            View anchor,
            String title,
            String[] labels,
            int selected,
            IntAction action,
            Runnable closed) {
        return show(a, anchor, title, labels, selected, action, closed, "");
    }

    static Dialog show(
            MainActivity a,
            View anchor,
            String title,
            String[] labels,
            int selected,
            IntAction action,
            Runnable closed,
            String message) {
        return show(a, anchor, title, labels, selected, action, closed, message, null);
    }

    static Dialog show(
            MainActivity a,
            View anchor,
            String title,
            String[] labels,
            int selected,
            IntAction action,
            Runnable closed,
            String message,
            Runnable onCancelBack) {
        java.util.List<Row> rows = new java.util.ArrayList<>(labels.length);
        for (int i = 0; i < labels.length; i++) {
            String raw = labels[i] == null ? "" : labels[i];
            boolean checked = (i == selected) || raw.startsWith("✓");
            rows.add(Row.item(i, raw, checked));
        }
        return showStructured(
                a, anchor, title, "", rows, selected, action, closed, message, false, onCancelBack);
    }

    static Dialog showStructured(
            MainActivity a,
            View anchor,
            String title,
            String statusBanner,
            java.util.List<Row> rows,
            int initialFocusActionIndex,
            IntAction action,
            Runnable closed,
            String message,
            boolean forceShowHeading,
            Runnable onCancelBack) {
        boolean modernTv = a.isTvDevice();
        boolean reducedTrans =
                a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        String anchorTag =
                anchor != null && anchor.getTag() instanceof String ? (String) anchor.getTag() : "";
        if (modernTv && title != null && title.startsWith("字幕")) {
            anchorTag = "subtitles";
        } else if (modernTv && title != null && title.startsWith("弹幕")) {
            anchorTag = "danmaku";
        } else if (modernTv && title != null && title.startsWith("线路")) {
            anchorTag = "lines";
        }
        final String iconContext = anchorTag;
        String safeBanner = statusBanner == null ? "" : statusBanner.trim();
        String safeMessage = message == null ? "" : message;
        int actionRowCount = 0;
        int headerCount = 0;
        boolean hasLongLabel = !safeBanner.isEmpty();
        for (Row r : rows) {
            if (r.header) {
                headerCount++;
            } else {
                actionRowCount++;
                if (r.label.length() > 14) hasLongLabel = true;
            }
        }

        Dialog dialog =
                new TvRemoteDialog(a) {
                    @Override
                    protected boolean shouldFrostWindow() {
                        return false;
                    }
                };
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout shell = a.vertical();
        shell.setTag("player-bubble");
        shell.setClipChildren(false);
        shell.setClipToPadding(false);
        float u = modernTv ? PlayerChrome.modernUnit(a) : 1f;
        LinearLayout panel = a.vertical();
        if (modernTv) {
            int pPad = PlayerChrome.vp(a, 10);
            panel.setPadding(pPad, pPad, pPad, pPad);
        } else {
            panel.setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(12));
        }
        if (modernTv) {
            panel.setBackground(
                    TvGlassTier.createLiquidPanel(a, u * 22f, TvGlassTier.currentTier(a)));
        } else {
            android.graphics.drawable.GradientDrawable glass =
                    new android.graphics.drawable.GradientDrawable();
            glass.setColor(0xfa29292e);
            glass.setCornerRadius(a.dp(26));
            glass.setStroke(a.dp(1), 0x38ffffff);
            panel.setBackground(glass);
        }
        // Avoid expensive GPU ambient/spot shadow pass on Android 9 TV Dialog panels.
        if (!modernTv) {
            UiCompat.setElevation(panel, a.dp(8));
        }
        panel.setClipChildren(false);
        panel.setClipToPadding(false);

        boolean showHeading =
                forceShowHeading
                        || !modernTv
                        || actionRowCount <= 1
                        || !safeMessage.isEmpty()
                        || !safeBanner.isEmpty()
                        || headerCount > 0;
        boolean showHint = a.isTvDevice() && (!modernTv || hasLongLabel);
        TextView heading = null;
        if (showHeading) {
            heading = a.text(title == null ? "" : title, modernTv ? 14 : 18, MainActivity.WHITE);
            heading.setTag("player-bubble-title");
            heading.setMaxLines(2);
            heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (modernTv) {
                heading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u * 13.5f);
                heading.setPadding(
                        PlayerChrome.vp(a, 10),
                        PlayerChrome.vp(a, 3),
                        PlayerChrome.vp(a, 10),
                        PlayerChrome.vp(a, safeBanner.isEmpty() ? 7 : 4));
            } else {
                heading.setPadding(a.dp(10), 0, a.dp(10), a.dp(safeBanner.isEmpty() ? 10 : 6));
            }
            heading.setTypeface(null, Typeface.BOLD);
            heading.setVisibility(title != null && !title.isEmpty() ? View.VISIBLE : View.GONE);
            panel.addView(heading);
        }

        TextView bannerView = a.text(safeBanner, modernTv ? 12 : 13, 0xffe4ecfb);
        bannerView.setTag("player-bubble-status");
        bannerView.setFocusable(false);
        bannerView.setClickable(false);
        bannerView.setMaxLines(2);
        bannerView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (modernTv) {
            bannerView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u * 11.4f);
            bannerView.setPadding(
                    PlayerChrome.vp(a, 10),
                    PlayerChrome.vp(a, 6),
                    PlayerChrome.vp(a, 10),
                    PlayerChrome.vp(a, 6));
        } else {
            bannerView.setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6));
        }
        android.graphics.drawable.GradientDrawable bannerBg =
                new android.graphics.drawable.GradientDrawable();
        bannerBg.setColor(modernTv ? 0x22ffffff : 0x1effffff);
        bannerBg.setCornerRadius(modernTv ? u * 12f : a.dp(12));
        if (modernTv) {
            bannerBg.setStroke(Math.max(1, a.dp(0.8f)), 0x3cffffff);
        }
        bannerView.setBackground(bannerBg);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        int bm = modernTv ? PlayerChrome.vp(a, 4) : a.dp(6);
        bLp.setMargins(bm, 0, bm, modernTv ? PlayerChrome.vp(a, 6) : a.dp(8));
        bannerView.setVisibility(safeBanner.isEmpty() ? View.GONE : View.VISIBLE);
        panel.addView(bannerView, bLp);

        ScrollView scroll = new TvScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        LinearLayout items = a.vertical();
        items.setClipChildren(false);
        items.setClipToPadding(false);
        items.setPadding(
                modernTv ? PlayerChrome.vp(a, 2) : a.dp(6),
                modernTv ? PlayerChrome.vp(a, 1) : a.dp(4),
                modernTv ? PlayerChrome.vp(a, 2) : a.dp(6),
                modernTv ? PlayerChrome.vp(a, 1) : a.dp(4));
        scroll.addView(items);

        int[] origin = new int[2];
        if (anchor != null) {
            anchor.getLocationInWindow(origin);
        } else {
            origin[0] = a.root.getWidth() / 2;
            origin[1] = a.root.getHeight() - a.dp(90);
        }
        int anchorTop = origin[1];
        if (modernTv && a.playerChrome != null && a.playerChrome.dock != null) {
            int[] dockLoc = new int[2];
            a.playerChrome.dock.getLocationInWindow(dockLoc);
            if (dockLoc[1] > PlayerChrome.vp(a, 120)) {
                anchorTop = Math.min(origin[1], dockLoc[1]);
            }
        }
        FrameLayout viewport =
                new FrameLayout(a) {
                    @Override
                    protected void dispatchDraw(Canvas canvas) {
                        int save = canvas.save();
                        canvas.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(canvas);
                        canvas.restoreToCount(save);
                    }
                };
        viewport.setTag("scroll-viewport-clip");
        viewport.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        panel.addView(viewport, new LinearLayout.LayoutParams(-1, 0));
        int leadingStaticCount = 0;
        if (!safeMessage.isEmpty()) {
            TextView description = a.text(safeMessage, 13, 0xffdddddf);
            if (modernTv) {
                description.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u * 11.5f);
            }
            description.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(14));
            description.setLineSpacing(a.dp(4), 1);
            description.setFocusable(true);
            items.addView(description);
            leadingStaticCount = 1;
        }
        final String defaultHint = "上下选择 · 返回关闭";
        TextView hint = a.text(defaultHint, 11, MainActivity.MUTED);
        hint.setSingleLine(false);
        hint.setMaxLines(2);
        hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (showHint) {
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(a.dp(8), a.dp(10), a.dp(8), 0);
            panel.addView(hint);
        }
        shell.addView(panel);

        boolean useModernRows = modernTv && actionRowCount > 1;
        int baseTvWidth = (hasLongLabel || headerCount > 0) ? 318 : 236;
        int rootWidth = a.root.getWidth() > 0 ? a.root.getWidth() : a.windowWidth();
        int rootHeight = a.root.getHeight() > 0 ? a.root.getHeight() : a.windowHeight();
        int safe = a.dp(modernTv ? 32 : 16);
        int width =
                TvPlayerWindowBounds.extent(
                        rootWidth, modernTv ? PlayerChrome.vp(a, baseTvWidth) : a.dp(320), safe);
        int anchorWidth = anchor != null ? anchor.getWidth() : 0;
        int x =
                TvPlayerWindowBounds.position(
                        rootWidth, width, origin[0] + anchorWidth / 2 - width / 2, safe);
        float tip = origin[0] + anchorWidth / 2f - x;
        if (!modernTv) {
            View arrow =
                    new View(a) {
                        final Paint p = new Paint(3);

                        protected void onDraw(Canvas c) {
                            p.setColor(0xfa29292e);
                            Path path = new Path();
                            path.moveTo(tip - a.dp(10), 0);
                            path.lineTo(tip + a.dp(10), 0);
                            path.lineTo(tip, a.dp(9));
                            path.close();
                            c.drawPath(path, p);
                        }
                    };
            shell.addView(arrow, new LinearLayout.LayoutParams(-1, a.dp(9)));
        }

        final boolean[] pickedOption = {false};
        LiveController controller =
                new LiveController(
                        a,
                        dialog,
                        shell,
                        heading,
                        bannerView,
                        viewport,
                        scroll,
                        items,
                        hint,
                        modernTv,
                        useModernRows,
                        showHeading,
                        showHint,
                        !safeMessage.isEmpty(),
                        leadingStaticCount,
                        iconContext,
                        defaultHint,
                        width,
                        x,
                        origin[1],
                        anchorTop,
                        rootHeight,
                        safe,
                        u,
                        pickedOption,
                        action);
        controller.reconcileRows(rows);
        View focusTarget = controller.findInitialFocusView(initialFocusActionIndex);

        final TvDialogFocusCoordinator.Token focusToken =
                TvDialogFocusCoordinator.captureAndRegister(a, dialog, anchor, null);
        dialog.setContentView(shell);
        LIVE_CONTROLLERS.put(dialog, controller);
        dialog.setOnDismissListener(
                d -> {
                    LIVE_CONTROLLERS.remove(dialog);
                    closed.run();
                    if (!pickedOption[0] && onCancelBack != null) {
                        TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, true);
                        onCancelBack.run();
                        return;
                    }
                    boolean deferToSubDialog =
                            pickedOption[0]
                                    && a.playbackControls != null
                                    && a.playbackControls.dialogOpen;
                    TvDialogFocusCoordinator.onDismiss(
                            a, dialog, focusToken, deferToSubDialog || !a.isTvDevice());
                });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setGravity(Gravity.TOP | Gravity.LEFT);
            if (a.isTvDevice()) {
                window.setWindowAnimations(0);
                TvGlassTier.frostWindow(a, window, u * 22f, false);
            }
            controller.applyWindowLayout(window, rows, !safeBanner.isEmpty(), true);
        }
        // Pre-hide shell before dialog.show() when animated so Frame 1 never flickers at alpha=1.
        if (!a.reduced) {
            shell.setAlpha(0f);
            shell.setScaleX(a.isTvDevice() ? .94f : .85f);
            shell.setScaleY(a.isTvDevice() ? .94f : .75f);
        }
        dialog.show();
        if (a.isTvDevice() && focusTarget != null) {
            TvDialogFocusCoordinator.ensureDialogInitialFocus(dialog, focusTarget);
            focusTarget.post(
                    () -> {
                        if (dialog.isShowing() && focusTarget.hasFocus()) {
                            android.graphics.Rect rect =
                                    new android.graphics.Rect(
                                            0, 0, focusTarget.getWidth(), focusTarget.getHeight());
                            focusTarget.requestRectangleOnScreen(rect, true);
                        }
                    });
        }
        if (!a.reduced && a.isTvDevice()) {
            shell.post(
                    () -> {
                        if (!dialog.isShowing()) return;
                        shell.setPivotX(Math.max(0f, Math.min(shell.getWidth(), tip)));
                        shell.setPivotY(shell.getHeight());
                        shell.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .alpha(1f)
                                .setDuration(145)
                                .setInterpolator(FocusMotion.tvSpringCurve())
                                .withEndAction(panel::invalidate)
                                .start();
                    });
        } else if (!a.reduced && !a.isTvDevice()) {
            shell.post(
                    () -> {
                        if (!dialog.isShowing()) return;
                        shell.setPivotX(tip);
                        shell.setPivotY(shell.getHeight());
                        shell.animate()
                                .scaleX(1)
                                .scaleY(1)
                                .alpha(1)
                                .setDuration(180)
                                .setInterpolator(
                                        new android.view.animation.DecelerateInterpolator())
                                .start();
                    });
        }
        return dialog;
    }

    private static final class RowHolder {
        final String key;
        final boolean header;
        final View view;
        int actionIndex;
        boolean dismissOnClick;
        boolean checked;
        String displayLabel;
        RowIconDrawable rowIcon;
        android.graphics.drawable.GradientDrawable itemBg;
        int idleBg;

        RowHolder(String key, boolean header, View view) {
            this.key = key;
            this.header = header;
            this.view = view;
        }
    }

    private static final class LiveController {
        final MainActivity a;
        final Dialog dialog;
        final LinearLayout shell;
        final TextView heading;
        final TextView bannerView;
        final FrameLayout viewport;
        final ScrollView scroll;
        final LinearLayout items;
        final TextView hint;
        final boolean modernTv;
        final boolean useModernRows;
        final boolean showHeading;
        final boolean showHint;
        final boolean hasMessage;
        final int leadingStaticCount;
        final String iconContext;
        final String defaultHint;
        final int width;
        final int windowX;
        final int originY;
        final int anchorTop;
        final int rootHeight;
        final int safe;
        final float u;
        final int rowH;
        final int modernCornerDp;
        final int padL;
        final int padR;
        final boolean[] pickedOption;
        IntAction currentAction;
        int currentViewportHeight = -1;
        int currentWindowHeight = -1;
        final java.util.Map<String, RowHolder> rowHolders = new java.util.LinkedHashMap<>();

        LiveController(
                MainActivity a,
                Dialog dialog,
                LinearLayout shell,
                TextView heading,
                TextView bannerView,
                FrameLayout viewport,
                ScrollView scroll,
                LinearLayout items,
                TextView hint,
                boolean modernTv,
                boolean useModernRows,
                boolean showHeading,
                boolean showHint,
                boolean hasMessage,
                int leadingStaticCount,
                String iconContext,
                String defaultHint,
                int width,
                int windowX,
                int originY,
                int anchorTop,
                int rootHeight,
                int safe,
                float u,
                boolean[] pickedOption,
                IntAction initialAction) {
            this.a = a;
            this.dialog = dialog;
            this.shell = shell;
            this.heading = heading;
            this.bannerView = bannerView;
            this.viewport = viewport;
            this.scroll = scroll;
            this.items = items;
            this.hint = hint;
            this.modernTv = modernTv;
            this.useModernRows = useModernRows;
            this.showHeading = showHeading;
            this.showHint = showHint;
            this.hasMessage = hasMessage;
            this.leadingStaticCount = leadingStaticCount;
            this.iconContext = iconContext;
            this.defaultHint = defaultHint;
            this.width = width;
            this.windowX = windowX;
            this.originY = originY;
            this.anchorTop = anchorTop;
            this.rootHeight = rootHeight;
            this.safe = safe;
            this.u = u;
            this.rowH = modernTv ? PlayerChrome.vp(a, 32) : a.dp(40);
            this.modernCornerDp =
                    Math.max(
                            12,
                            Math.round(
                                    (rowH * .5f) / a.getResources().getDisplayMetrics().density));
            this.padL = modernTv ? PlayerChrome.vp(a, 10) : a.dp(12);
            this.padR = modernTv ? PlayerChrome.vp(a, 12) : a.dp(12);
            this.pickedOption = pickedOption;
            this.currentAction = initialAction;
        }

        boolean update(
                String title, String statusBanner, java.util.List<Row> rows, IntAction action) {
            if (!dialog.isShowing()) return false;
            this.currentAction = action;
            String safeBanner = statusBanner == null ? "" : statusBanner.trim();
            if (heading != null) {
                String safeTitle = title == null ? "" : title;
                if (!safeTitle.equals(heading.getText().toString())) {
                    heading.setText(safeTitle);
                }
                int headVis = safeTitle.isEmpty() ? View.GONE : View.VISIBLE;
                if (heading.getVisibility() != headVis) {
                    heading.setVisibility(headVis);
                }
                if (modernTv) {
                    int bottomPad = PlayerChrome.vp(a, safeBanner.isEmpty() ? 7 : 4);
                    if (heading.getPaddingBottom() != bottomPad) {
                        heading.setPadding(
                                PlayerChrome.vp(a, 10),
                                PlayerChrome.vp(a, 3),
                                PlayerChrome.vp(a, 10),
                                bottomPad);
                    }
                } else {
                    int bottomPad = a.dp(safeBanner.isEmpty() ? 10 : 6);
                    if (heading.getPaddingBottom() != bottomPad) {
                        heading.setPadding(a.dp(10), 0, a.dp(10), bottomPad);
                    }
                }
            }
            if (bannerView != null) {
                if (!safeBanner.equals(bannerView.getText().toString())) {
                    bannerView.setText(safeBanner);
                }
                int bannerVis = safeBanner.isEmpty() ? View.GONE : View.VISIBLE;
                if (bannerView.getVisibility() != bannerVis) {
                    bannerView.setVisibility(bannerVis);
                }
            }

            final int prevScrollY = scroll.getScrollY();
            final View prevFocused = dialog.getCurrentFocus();
            String focusedKey = null;
            if (prevFocused != null) {
                for (RowHolder h : rowHolders.values()) {
                    if (h.view == prevFocused) {
                        focusedKey = h.key;
                        break;
                    }
                }
            }

            reconcileRows(rows);
            Window window = dialog.getWindow();
            if (window != null) {
                applyWindowLayout(window, rows, !safeBanner.isEmpty(), false);
            }

            final View restoreFocus =
                    focusedKey != null && rowHolders.containsKey(focusedKey)
                            ? rowHolders.get(focusedKey).view
                            : null;
            if (restoreFocus != null && !restoreFocus.hasFocus()) {
                restoreFocus.requestFocus();
            }
            if (scroll.getScrollY() != prevScrollY) {
                scroll.scrollTo(0, prevScrollY);
            }
            scroll.post(
                    () -> {
                        if (!dialog.isShowing()) return;
                        if (restoreFocus != null
                                && dialog.getCurrentFocus() == null
                                && restoreFocus.isAttachedToWindow()) {
                            restoreFocus.requestFocus();
                        }
                        if (prevScrollY > 0 && Math.abs(scroll.getScrollY() - prevScrollY) > 2) {
                            scroll.scrollTo(0, prevScrollY);
                        }
                    });
            return true;
        }

        void reconcileRows(java.util.List<Row> rows) {
            java.util.Map<String, RowHolder> nextHolders = new java.util.LinkedHashMap<>();
            java.util.List<RowHolder> ordered = new java.util.ArrayList<>(rows.size());
            java.util.Set<String> usedKeys = new java.util.HashSet<>();

            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                String key = r.key;
                if (!usedKeys.add(key)) {
                    int dup = 2;
                    while (!usedKeys.add(key + "#" + dup)) dup++;
                    key = key + "#" + dup;
                }
                RowHolder existing = rowHolders.get(key);
                RowHolder holder;
                if (existing != null && existing.header == r.header) {
                    holder = existing;
                    updateHolder(holder, r, i);
                } else {
                    holder = createHolder(key, r, i);
                }
                nextHolders.put(key, holder);
                ordered.add(holder);
            }

            // Remove only views that are no longer in the list.
            for (RowHolder old : rowHolders.values()) {
                if (!nextHolders.containsKey(old.key)) {
                    items.removeView(old.view);
                }
            }

            // Patch child order in place without touching views already at their slot.
            for (int pos = 0; pos < ordered.size(); pos++) {
                RowHolder h = ordered.get(pos);
                int targetChildIdx = leadingStaticCount + pos;
                if (targetChildIdx < items.getChildCount()
                        && items.getChildAt(targetChildIdx) == h.view) {
                    continue;
                }
                if (h.view.getParent() == items) {
                    items.removeView(h.view);
                }
                int insertAt = Math.min(targetChildIdx, items.getChildCount());
                items.addView(h.view, insertAt, layoutParamsFor(h.header));
            }

            rowHolders.clear();
            rowHolders.putAll(nextHolders);
        }

        View findInitialFocusView(int initialFocusActionIndex) {
            View firstFocusable = null;
            for (RowHolder h : rowHolders.values()) {
                if (h.header) continue;
                if (firstFocusable == null) firstFocusable = h.view;
                if (h.actionIndex == initialFocusActionIndex) return h.view;
            }
            return firstFocusable;
        }

        private LinearLayout.LayoutParams layoutParamsFor(boolean header) {
            if (header) return new LinearLayout.LayoutParams(-1, -2);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, rowH);
            int mH = modernTv ? PlayerChrome.vp(a, 1.5f) : a.dp(2);
            int mV = modernTv ? PlayerChrome.vp(a, 1f) : a.dp(2);
            lp.setMargins(mH, mV, mH, mV);
            return lp;
        }

        private RowHolder createHolder(String key, Row r, int rowIndex) {
            if (r.header) {
                TextView sectionHead = a.text(r.label, modernTv ? 11f : 12f, 0x99d6dff0);
                sectionHead.setTag("player-section-header:" + r.label);
                sectionHead.setFocusable(false);
                sectionHead.setClickable(false);
                sectionHead.setSingleLine(true);
                sectionHead.setEllipsize(android.text.TextUtils.TruncateAt.END);
                sectionHead.setTypeface(null, Typeface.BOLD);
                applyHeaderPadding(sectionHead, rowIndex);
                RowHolder holder = new RowHolder(key, true, sectionHead);
                holder.displayLabel = r.label;
                return holder;
            }
            String rawLabel = r.label;
            boolean isChecked = r.checked || (useModernRows && rawLabel.startsWith("✓"));
            String displayLabel = formatDisplayLabel(rawLabel, isChecked);
            final RowHolder[] holderRef = new RowHolder[1];
            final Button item =
                    a.button(
                            displayLabel,
                            "player-option:" + r.actionIndex,
                            () -> {
                                RowHolder h = holderRef[0];
                                if (h == null) return;
                                if (h.dismissOnClick) {
                                    pickedOption[0] = true;
                                    dialog.dismiss();
                                }
                                IntAction act = currentAction;
                                if (act != null) act.accept(h.actionIndex);
                            });
            final RowHolder created = new RowHolder(key, false, item);
            created.actionIndex = r.actionIndex;
            created.dismissOnClick = r.dismissOnClick;
            created.checked = isChecked;
            created.displayLabel = displayLabel;
            holderRef[0] = created;
            if (modernTv) {
                item.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u * 12.0f);
            } else {
                item.setTextSize(14f);
            }
            item.setSingleLine();
            item.setEllipsize(android.text.TextUtils.TruncateAt.END);
            item.setMinHeight(0);
            item.setMinimumHeight(0);
            final RowIconDrawable rowIcon =
                    useModernRows ? new RowIconDrawable(a, iconContext, isChecked) : null;
            created.rowIcon = rowIcon;
            if (useModernRows) {
                int iconSz = PlayerChrome.vp(a, 15);
                rowIcon.setBounds(0, 0, iconSz, iconSz);
                item.setCompoundDrawables(rowIcon, null, null, null);
                item.setCompoundDrawablePadding(PlayerChrome.vp(a, 8));
                item.setPadding(padL, 0, padR, 0);
                item.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
                item.setTypeface(isChecked ? TV_MEDIUM_TYPEFACE : TV_REGULAR_TYPEFACE);
            } else {
                item.setPadding(padL, 0, padR, 0);
                item.setGravity(Gravity.CENTER);
            }
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                item.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
                item.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
            }
            final int cornerDp = modernTv ? modernCornerDp : 16;
            created.idleBg = isChecked ? (modernTv ? 0x28ffffff : 0x30ffffff) : 0x00ffffff;
            created.itemBg = a.bg(created.idleBg, cornerDp);
            if (modernTv && isChecked) {
                created.itemBg.setStroke(Math.max(1, a.dp(0.85f)), 0x52ffffff);
            }
            item.setBackground(created.itemBg);
            item.setOnFocusChangeListener(
                    (v, f) -> {
                        item.setSelected(f);
                        item.setEllipsize(
                                f
                                        ? android.text.TextUtils.TruncateAt.MARQUEE
                                        : android.text.TextUtils.TruncateAt.END);
                        if (showHint) {
                            String lbl = created.displayLabel == null ? "" : created.displayLabel;
                            if (f && lbl.length() > 14) {
                                hint.setText(lbl);
                                hint.setTextColor(0xffdddddf);
                            } else if (f) {
                                hint.setText(defaultHint);
                                hint.setTextColor(MainActivity.MUTED);
                            }
                        }
                        if (created.rowIcon != null) {
                            created.rowIcon.setFocusedState(f);
                        }
                        if (modernTv) {
                            created.itemBg.setColor(f ? 0xfcffffff : created.idleBg);
                            if (f) {
                                created.itemBg.setStroke(Math.max(1, a.dp(1.0f)), 0xffffffff);
                            } else if (created.checked) {
                                created.itemBg.setStroke(Math.max(1, a.dp(0.85f)), 0x4cffffff);
                            } else {
                                created.itemBg.setStroke(0, 0);
                            }
                            item.setTextColor(f ? 0xff10151e : MainActivity.WHITE);
                            float targetScale = f ? (a.reduced ? 1.0f : 1.018f) : 1.0f;
                            item.animate().cancel();
                            if (a.reduced || !item.isAttachedToWindow()) {
                                item.setScaleX(targetScale);
                                item.setScaleY(targetScale);
                            } else {
                                item.animate()
                                        .scaleX(targetScale)
                                        .scaleY(targetScale)
                                        .setDuration(120)
                                        .setInterpolator(FocusMotion.tvSpringCurve())
                                        .start();
                            }
                        } else {
                            FocusMotion.style(
                                    a,
                                    item,
                                    f,
                                    created.idleBg,
                                    MainActivity.WHITE,
                                    cornerDp,
                                    MainActivity.WHITE,
                                    MainActivity.DARK,
                                    false,
                                    1.015f);
                        }
                        if (useModernRows) {
                            item.setPadding(padL, 0, padR, 0);
                        }
                    });
            return created;
        }

        private void updateHolder(RowHolder holder, Row r, int rowIndex) {
            if (holder.header) {
                TextView tv = (TextView) holder.view;
                if (!r.label.equals(holder.displayLabel)) {
                    holder.displayLabel = r.label;
                    tv.setText(r.label);
                    tv.setTag("player-section-header:" + r.label);
                }
                applyHeaderPadding(tv, rowIndex);
                return;
            }
            Button item = (Button) holder.view;
            holder.actionIndex = r.actionIndex;
            holder.dismissOnClick = r.dismissOnClick;
            String expectedTag = "player-option:" + r.actionIndex;
            if (!expectedTag.equals(item.getTag())) {
                item.setTag(expectedTag);
            }
            boolean isChecked = r.checked || (useModernRows && r.label.startsWith("✓"));
            String displayLabel = formatDisplayLabel(r.label, isChecked);
            if (!displayLabel.equals(holder.displayLabel)) {
                holder.displayLabel = displayLabel;
                item.setText(displayLabel);
                if (showHint && item.hasFocus()) {
                    if (displayLabel.length() > 14) {
                        hint.setText(displayLabel);
                        hint.setTextColor(0xffdddddf);
                    } else {
                        hint.setText(defaultHint);
                        hint.setTextColor(MainActivity.MUTED);
                    }
                }
            }
            if (isChecked != holder.checked) {
                holder.checked = isChecked;
                holder.idleBg = isChecked ? (modernTv ? 0x28ffffff : 0x30ffffff) : 0x00ffffff;
                if (holder.rowIcon != null) {
                    holder.rowIcon.setCheckedState(isChecked);
                }
                if (useModernRows) {
                    item.setTypeface(isChecked ? TV_MEDIUM_TYPEFACE : TV_REGULAR_TYPEFACE);
                }
                if (!item.hasFocus() && holder.itemBg != null) {
                    holder.itemBg.setColor(holder.idleBg);
                    if (modernTv) {
                        holder.itemBg.setStroke(
                                isChecked ? Math.max(1, a.dp(0.85f)) : 0,
                                isChecked ? 0x52ffffff : 0);
                    }
                }
            }
        }

        private void applyHeaderPadding(TextView sectionHead, int rowIndex) {
            if (modernTv) {
                sectionHead.setPadding(
                        PlayerChrome.vp(a, 10),
                        PlayerChrome.vp(a, rowIndex == 0 ? 3 : 7),
                        PlayerChrome.vp(a, 10),
                        PlayerChrome.vp(a, 3));
            } else {
                sectionHead.setPadding(a.dp(12), a.dp(rowIndex == 0 ? 4 : 8), a.dp(12), a.dp(4));
            }
        }

        private String formatDisplayLabel(String rawLabel, boolean isChecked) {
            return useModernRows
                    ? rawLabel.replaceFirst("^✓\\s*", "")
                    : ((isChecked && !rawLabel.startsWith("✓") ? "✓  " : "") + rawLabel);
        }

        void applyWindowLayout(
                Window window, java.util.List<Row> rows, boolean hasBanner, boolean initial) {
            int actionRowCount = 0;
            int headerCount = 0;
            for (Row r : rows) {
                if (r.header) headerCount++;
                else actionRowCount++;
            }
            int maxHeight;
            if (modernTv) {
                int overhead =
                        PlayerChrome.vp(a, 20)
                                + (showHeading ? PlayerChrome.vp(a, 30) : 0)
                                + (hasBanner ? PlayerChrome.vp(a, 44) : 0)
                                + (showHint ? PlayerChrome.vp(a, 24) : 0);
                int byAnchor = anchorTop - PlayerChrome.vp(a, 22) - overhead;
                int byScreen = (int) (a.root.getHeight() * .66f) - overhead;
                maxHeight =
                        Math.max(
                                PlayerChrome.vp(a, 76),
                                Math.min(PlayerChrome.vp(a, 344), Math.min(byScreen, byAnchor)));
            } else if (a.isTvDevice()) {
                maxHeight = Math.min(a.dp(256), Math.max(a.dp(100), originY - a.dp(140)));
            } else {
                maxHeight = Math.min(a.dp(260), Math.max(a.dp(120), originY - a.dp(88)));
            }
            int rowStride = modernTv ? PlayerChrome.vp(a, 34) : a.dp(44);
            int headerStride = modernTv ? PlayerChrome.vp(a, 24) : a.dp(30);
            int desiredListHeight =
                    actionRowCount * rowStride
                            + headerCount * headerStride
                            + (hasMessage ? 6 * rowStride : 0)
                            + (modernTv ? PlayerChrome.vp(a, 6) : a.dp(6));

            int widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
            int verticalGap = a.dp(modernTv ? 10 : 8);
            int heightBudget =
                    TvPlayerWindowBounds.maxHeightAboveAnchor(
                            rootHeight, anchorTop, verticalGap, safe, PlayerChrome.vp(a, 184));

            int targetViewportH;
            int measuredH;
            if (modernTv) {
                int chrome;
                if (initial) {
                    viewport.getLayoutParams().height = 0;
                    shell.measure(
                            widthSpec,
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    chrome = shell.getMeasuredHeight();
                } else {
                    chrome = measureChromeHeight(width);
                }
                int bodyBudget = Math.max(1, Math.min(maxHeight, heightBudget - chrome));
                targetViewportH = Math.min(Math.max(1, desiredListHeight), bodyBudget);
                if (!initial) {
                    measuredH = Math.max(1, Math.min(heightBudget, chrome + targetViewportH));
                    if (targetViewportH == currentViewportHeight
                            && measuredH == currentWindowHeight) {
                        return;
                    }
                } else {
                    measuredH = 0;
                }
            } else {
                targetViewportH = Math.min(Math.max(1, desiredListHeight), maxHeight);
                measuredH = 0;
            }
            viewport.getLayoutParams().height = targetViewportH;
            if (measuredH == 0) {
                shell.measure(
                        widthSpec,
                        View.MeasureSpec.makeMeasureSpec(heightBudget, View.MeasureSpec.AT_MOST));
                measuredH = Math.max(1, shell.getMeasuredHeight());
                if (!initial
                        && targetViewportH == currentViewportHeight
                        && measuredH == currentWindowHeight) {
                    return;
                }
            }
            currentViewportHeight = targetViewportH;
            currentWindowHeight = measuredH;
            viewport.requestLayout();

            window.setLayout(width, measuredH);
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.x = windowX;
            attrs.y =
                    TvPlayerWindowBounds.position(
                            rootHeight, measuredH, anchorTop - measuredH - verticalGap, safe);
            if (initial) {
                if (a.isTvDevice()) {
                    // Use window flags directly instead of setSystemUiVisibility on the Dialog
                    // decor view so opening the bubble never triggers a full system-bar insets
                    // relayout on the underlying player Activity window.
                    attrs.flags |=
                            WindowManager.LayoutParams.FLAG_FULLSCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
                } else if (!a.isPortrait()) {
                    window.getDecorView().setSystemUiVisibility(5894);
                }
            }
            window.setAttributes(attrs);
        }

        private int measureChromeHeight(int totalWidth) {
            ViewGroup parent =
                    viewport.getParent() instanceof ViewGroup
                            ? (ViewGroup) viewport.getParent()
                            : null;
            int padV = parent != null ? parent.getPaddingTop() + parent.getPaddingBottom() : 0;
            int padH = parent != null ? parent.getPaddingLeft() + parent.getPaddingRight() : 0;
            int innerW = Math.max(1, totalWidth - padH);
            int total = padV;
            total += measureChildWithMargins(heading, innerW);
            total += measureChildWithMargins(bannerView, innerW);
            if (showHint) {
                total += measureChildWithMargins(hint, innerW);
            }
            return total;
        }

        private static int measureChildWithMargins(View v, int parentInnerWidth) {
            if (v == null || v.getVisibility() == View.GONE) return 0;
            int hMargin = 0;
            int vMargin = 0;
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                hMargin = mlp.leftMargin + mlp.rightMargin;
                vMargin = mlp.topMargin + mlp.bottomMargin;
            }
            int wSpec =
                    View.MeasureSpec.makeMeasureSpec(
                            Math.max(1, parentInnerWidth - hMargin), View.MeasureSpec.EXACTLY);
            int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            v.measure(wSpec, hSpec);
            return v.getMeasuredHeight() + vMargin;
        }
    }

    private static final class RowIconDrawable extends android.graphics.drawable.Drawable {
        final MainActivity a;
        final String context;
        boolean checked;
        boolean focused;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF box = new RectF();
        final Path path = new Path();

        RowIconDrawable(MainActivity a, String context, boolean checked) {
            this.a = a;
            this.context = context == null ? "" : context;
            this.checked = checked;
        }

        void setCheckedState(boolean value) {
            if (checked != value) {
                checked = value;
                invalidateSelf();
            }
        }

        void setFocusedState(boolean value) {
            if (focused != value) {
                focused = value;
                invalidateSelf();
            }
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float w = b.width(), h = b.height();
            p.reset();
            p.setAntiAlias(true);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);

            if (checked) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(focused ? 0xff14161b : 0xf0ffffff);
                c.drawCircle(cx, cy, Math.min(w, h) * .46f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, w * .105f));
                p.setColor(focused ? MainActivity.WHITE : 0xff16181f);
                path.reset();
                path.moveTo(cx - w * .19f, cy + h * .01f);
                path.lineTo(cx - w * .04f, cy + h * .16f);
                path.lineTo(cx + w * .21f, cy - h * .13f);
                c.drawPath(path, p);
                return;
            }

            int fg = focused ? 0xff14161b : 0xebeff3f9;
            int cut = focused ? MainActivity.WHITE : 0xff1b1e26;
            p.setColor(fg);
            float sw = Math.max(1.4f, w * .095f);

            switch (context) {
                case "danmaku":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        box.set(cx - w * .38f, cy - h * .30f, cx + w * .38f, cy + h * .24f);
                        c.drawRoundRect(box, w * .14f, w * .14f, p);
                        c.drawLine(cx - w * .22f, cy - h * .09f, cx + w * .22f, cy - h * .09f, p);
                        c.drawLine(cx - w * .22f, cy + h * .07f, cx + w * .08f, cy + h * .07f, p);
                        break;
                    }
                case "tracks":
                case "subtitles":
                    {
                        float bw = w * .44f, bh = h * .34f;
                        box.set(cx - bw, cy - bh, cx + bw, cy + bh);
                        p.setStyle(Paint.Style.FILL);
                        c.drawRoundRect(box, w * .12f, w * .12f, p);
                        p.setStyle(Paint.Style.STROKE);
                        p.setColor(cut);
                        p.setStrokeWidth(Math.max(1.2f, w * .085f));
                        float y1 = cy + h * .04f, y2 = cy + h * .18f;
                        c.drawLine(cx - w * .28f, y1, cx + w * .28f, y1, p);
                        c.drawLine(cx - w * .28f, y2, cx + w * .08f, y2, p);
                        break;
                    }
                case "audio-tracks":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        float dx = w * .22f;
                        c.drawLine(cx - dx, cy - h * .16f, cx - dx, cy + h * .16f, p);
                        c.drawLine(cx, cy - h * .32f, cx, cy + h * .32f, p);
                        c.drawLine(cx + dx, cy - h * .20f, cx + dx, cy + h * .20f, p);
                        break;
                    }
                case "lines":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        float y1 = cy - h * .16f, y2 = cy + h * .16f;
                        c.drawLine(cx - w * .34f, y1, cx + w * .34f, y1, p);
                        c.drawLine(cx - w * .34f, y2, cx + w * .34f, y2, p);
                        p.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx - w * .12f, y1, w * .12f, p);
                        c.drawCircle(cx + w * .14f, y2, w * .12f, p);
                        break;
                    }
                case "speed":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        float r = w * .36f;
                        box.set(cx - r, cy - r + h * .06f, cx + r, cy + r + h * .06f);
                        c.drawArc(box, 195f, 150f, false, p);
                        c.drawLine(cx, cy + h * .10f, cx + w * .18f, cy - h * .12f, p);
                        break;
                    }
                case "episodes":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        c.drawLine(cx - w * .30f, cy - h * .20f, cx + w * .30f, cy - h * .20f, p);
                        c.drawLine(cx - w * .30f, cy, cx + w * .30f, cy, p);
                        c.drawLine(cx - w * .30f, cy + h * .20f, cx + w * .12f, cy + h * .20f, p);
                        break;
                    }
                case "skip-intro-tool":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        path.reset();
                        path.moveTo(cx - w * .13f, cy - h * .28f);
                        path.lineTo(cx - w * .33f, cy - h * .28f);
                        path.lineTo(cx - w * .33f, cy + h * .28f);
                        path.lineTo(cx - w * .13f, cy + h * .28f);
                        c.drawPath(path, p);
                        c.drawLine(cx - w * .10f, cy, cx + w * .33f, cy, p);
                        path.reset();
                        path.moveTo(cx + w * .14f, cy - h * .18f);
                        path.lineTo(cx + w * .33f, cy);
                        path.lineTo(cx + w * .14f, cy + h * .18f);
                        c.drawPath(path, p);
                        break;
                    }
                case "skip-outro-tool":
                    {
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(sw);
                        path.reset();
                        path.moveTo(cx + w * .13f, cy - h * .28f);
                        path.lineTo(cx + w * .33f, cy - h * .28f);
                        path.lineTo(cx + w * .33f, cy + h * .28f);
                        path.lineTo(cx + w * .13f, cy + h * .28f);
                        c.drawPath(path, p);
                        c.drawLine(cx + w * .10f, cy, cx - w * .33f, cy, p);
                        path.reset();
                        path.moveTo(cx - w * .14f, cy - h * .18f);
                        path.lineTo(cx - w * .33f, cy);
                        path.lineTo(cx - w * .14f, cy + h * .18f);
                        c.drawPath(path, p);
                        break;
                    }
                default:
                    {
                        p.setStyle(Paint.Style.FILL);
                        p.setColor(focused ? 0x9914161b : 0x66eef2f8);
                        c.drawCircle(cx, cy, w * .13f, p);
                        break;
                    }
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
}
