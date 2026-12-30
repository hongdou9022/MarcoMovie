// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Apple TV / tvOS Control Center inspired floating Liquid Glass player settings sheet for Android
 * TV.
 *
 * <p>Replaces the legacy narrow vertical text bubble in {@link PlaybackControls#more(int)} with a
 * right-docked translucent glass sheet featuring an interactive segmented category bar, spacious
 * focus-lifting control rows, inline animated capsule toggle switches, and zero GPU shadow-layer
 * blur artifacts.
 */
final class TvPlayerMoreSheet {
    static final class Section {
        final String id;
        final String title;
        final List<Item> items;

        Section(String id, String title, List<Item> items) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.items =
                    items == null
                            ? Collections.<Item>emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    static final class Item {
        final int actionIndex;
        String title;
        String subtitle;
        private TextView boundTitle, boundSubtitle;
        String valueText;
        final boolean isToggle;
        boolean checked;
        final boolean destructive;
        final boolean keepOpenOnClick;
        final boolean disabled;
        final String disabledBadge;
        final Runnable onClick;

        private Item(
                int actionIndex,
                String title,
                String subtitle,
                String valueText,
                boolean isToggle,
                boolean checked,
                boolean destructive,
                boolean keepOpenOnClick,
                boolean disabled,
                String disabledBadge,
                Runnable onClick) {
            this.actionIndex = actionIndex;
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.valueText = valueText == null ? "" : valueText;
            this.isToggle = isToggle;
            this.checked = checked;
            this.destructive = destructive;
            this.keepOpenOnClick = keepOpenOnClick;
            this.disabled = disabled;
            this.disabledBadge = disabledBadge == null ? "" : disabledBadge;
            this.onClick = onClick;
        }

        static Item nav(
                int actionIndex,
                String title,
                String subtitle,
                String valueText,
                Runnable onClick) {
            return new Item(
                    actionIndex,
                    title,
                    subtitle,
                    valueText,
                    false,
                    false,
                    false,
                    false,
                    false,
                    "",
                    onClick);
        }

        static Item action(int actionIndex, String title, String subtitle, Runnable onClick) {
            return new Item(
                    actionIndex,
                    title,
                    subtitle,
                    "",
                    false,
                    false,
                    false,
                    false,
                    false,
                    "",
                    onClick);
        }

        // The action closes the sheet itself once its state has loaded. Keep the same
        // focusable row during the read, including across tab changes.
        static Item pendingAction(int index, String title, String subtitle, Runnable onClick) {
            return new Item(
                    index, title, subtitle, "", false, false, false, true, false, "", onClick);
        }

        void updateLabels(String text, String detail) {
            title = text;
            subtitle = detail;
            if (boundTitle != null) boundTitle.setText(text);
            if (boundSubtitle != null) boundSubtitle.setText(detail);
        }

        static Item toggle(
                int actionIndex, String title, String subtitle, boolean checked, Runnable onClick) {
            return new Item(
                    actionIndex,
                    title,
                    subtitle,
                    "",
                    true,
                    checked,
                    false,
                    true,
                    false,
                    "",
                    onClick);
        }

        static Item disabledToggle(
                int actionIndex, String title, String disabledReason, String disabledBadge) {
            return new Item(
                    actionIndex,
                    title,
                    disabledReason,
                    "",
                    true,
                    false,
                    false,
                    true,
                    true,
                    disabledBadge,
                    null);
        }

        static Item destructive(int actionIndex, String title, String subtitle, Runnable onClick) {
            return new Item(
                    actionIndex,
                    title,
                    subtitle,
                    "",
                    false,
                    false,
                    true,
                    false,
                    false,
                    "",
                    onClick);
        }
    }

    private TvPlayerMoreSheet() {}

    /**
     * Pure-JVM helper resolving an {@code initialFocusActionIndex} back to its exact {@code
     * {sectionIndex, itemIndex}} inside the segmented sheet so returning from submenus lands
     * D-pad focus on the exact control the viewer just left. Skips disabled/greyed-out items.
     */
    static int[] findInitialTabAndItem(List<Section> sections, int targetActionIndex) {
        if (sections == null || sections.isEmpty()) return new int[] {0, 0};
        if (targetActionIndex >= 0) {
            for (int s = 0; s < sections.size(); s++) {
                List<Item> items = sections.get(s).items;
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i).actionIndex == targetActionIndex) {
                        if (!items.get(i).disabled) return new int[] {s, i};
                        int firstEnabled = firstEnabledItemIndex(items);
                        if (firstEnabled >= 0) return new int[] {s, firstEnabled};
                    }
                }
            }
        }
        for (int s = 0; s < sections.size(); s++) {
            int firstEnabled = firstEnabledItemIndex(sections.get(s).items);
            if (firstEnabled >= 0) return new int[] {s, firstEnabled};
        }
        return new int[] {0, 0};
    }

    private static int firstEnabledItemIndex(List<Item> items) {
        if (items == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).disabled) return i;
        }
        return -1;
    }

    static TvRemoteDialog show(
            final MainActivity a,
            final String title,
            final String subtitle,
            final List<Section> sections,
            final int initialFocusActionIndex,
            final Runnable onDismiss) {
        return show(a, title, subtitle, sections, initialFocusActionIndex, onDismiss, onDismiss);
    }

    static TvRemoteDialog show(
            final MainActivity a,
            final String title,
            final String subtitle,
            final List<Section> sections,
            final int initialFocusActionIndex,
            final Runnable onClosed,
            final Runnable onCancelBack) {
        if (a == null || a.isFinishing() || sections == null || sections.isEmpty()) return null;

        final TvRemoteDialog dialog =
                new TvRemoteDialog(a) {
                    @Override
                    protected void onStop() {
                        super.onStop();
                        // The decor is gone. Clear ownership now, before the queued dismiss
                        // message and before an action opens a replacement sheet.
                        if (onClosed != null) onClosed.run();
                    }
                };
        if (a.playbackObserver != null) a.playbackObserver.created(dialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final int[] initialLoc = findInitialTabAndItem(sections, initialFocusActionIndex);
        final int[] activeTabRef = {initialLoc[0]};
        final boolean[] dismissingForAction = {false};

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setTag("tv-player-more-sheet");
        panel.setPadding(a.dp(22), a.dp(20), a.dp(22), a.dp(16));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(26), TvGlassTier.currentTier(a)));
        panel.setClipToOutline(true);

        // Header
        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleBox = new LinearLayout(a);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(a);
        titleTv.setText(title == null || title.isEmpty() ? "播放设置" : title);
        titleTv.setTextColor(0xFFF5F7FA);
        titleTv.setTextSize(20f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleTv.setIncludeFontPadding(false);
        titleBox.addView(titleTv);

        if (subtitle != null && !subtitle.trim().isEmpty()) {
            TextView subTv = new TextView(a);
            subTv.setText(subtitle.trim());
            subTv.setTextColor(0x9ED0DAE8);
            subTv.setTextSize(12f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, a.dp(3), 0, 0);
            subTv.setIncludeFontPadding(false);
            titleBox.addView(subTv);
        }
        header.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badgeHint = new TextView(a);
        badgeHint.setText("左右切栏 · 返回退出");
        badgeHint.setTextColor(0xA6D0DAE8);
        badgeHint.setTextSize(10.5f);
        badgeHint.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
        badgeHint.setIncludeFontPadding(false);
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x18FFFFFF);
        hintBg.setCornerRadius(a.dp(12));
        hintBg.setStroke(Math.max(1, a.dp(0.75f)), 0x22FFFFFF);
        badgeHint.setBackground(hintBg);
        header.addView(badgeHint, new LinearLayout.LayoutParams(-2, -2));

        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Apple TV segmented category rail
        LinearLayout tabRail = new LinearLayout(a);
        tabRail.setOrientation(LinearLayout.HORIZONTAL);
        tabRail.setGravity(Gravity.CENTER_VERTICAL);
        tabRail.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        tabRail.setClipChildren(false);
        tabRail.setClipToPadding(false);
        GradientDrawable railBg = new GradientDrawable();
        railBg.setColor(0x1AFFFFFF);
        railBg.setCornerRadius(a.dp(15));
        railBg.setStroke(Math.max(1, a.dp(0.8f)), 0x22FFFFFF);
        tabRail.setBackground(railBg);
        LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(-1, -2);
        railLp.topMargin = a.dp(14);
        panel.addView(tabRail, railLp);

        // Scrollable control card container
        final ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        final LinearLayout listContainer = new LinearLayout(a);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(8));
        listContainer.setClipChildren(false);
        listContainer.setClipToPadding(false);
        scroll.addView(listContainer, new ViewGroup.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        scrollLp.topMargin = a.dp(4);
        panel.addView(scroll, scrollLp);

        final List<TextView> tabViews = new ArrayList<>(sections.size());
        final List<GradientDrawable> tabBgs = new ArrayList<>(sections.size());
        final Runnable[] refreshTabVisualsRef = {null};
        final boolean[] renderingSection = {false};
        final SectionRenderer[] renderSectionRef = new SectionRenderer[1];

        refreshTabVisualsRef[0] =
                () -> {
                    for (int t = 0; t < tabViews.size(); t++) {
                        TextView tv = tabViews.get(t);
                        GradientDrawable bg = tabBgs.get(t);
                        boolean focused = tv.isFocused();
                        boolean active = t == activeTabRef[0];
                        if (focused) {
                            bg.setColor(0xFFF5F5F7);
                            tv.setTextColor(0xFF0D0F14);
                        } else if (active) {
                            bg.setColor(0x34FFFFFF);
                            tv.setTextColor(0xFFFFFFFF);
                        } else {
                            bg.setColor(Color.TRANSPARENT);
                            tv.setTextColor(0xA6D0DAE8);
                        }
                    }
                };

        renderSectionRef[0] =
                (tabIdx, focusRowIdx) -> {
                    if (renderingSection[0]) return;
                    renderingSection[0] = true;
                    try {
                        int safeTab = Math.max(0, Math.min(sections.size() - 1, tabIdx));
                        activeTabRef[0] = safeTab;
                        // Move focus off listContainer BEFORE removeAllViews() so Android's
                        // synchronous clearFocus()->rootViewRequestFocus() never bounces focus to
                        // Tab 0 and re-entrantly renders Tab 0 beneath the target section.
                        if (safeTab < tabViews.size() && listContainer.hasFocus()) {
                            tabViews.get(safeTab).requestFocus();
                        }
                        refreshTabVisualsRef[0].run();
                        listContainer.removeAllViews();
                        Section sec = sections.get(safeTab);
                        final List<View> rowViews = new ArrayList<>(sec.items.size());
                        final int firstFocusableIdx = firstEnabledItemIndex(sec.items);

                        for (int i = 0; i < sec.items.size(); i++) {
                            final int rowIdx = i;
                            final Item item = sec.items.get(i);
                            final View row =
                                    buildControlRow(
                                            a,
                                            dialog,
                                            item,
                                            dismissingForAction,
                                            () -> {
                                                if (safeTab < tabViews.size()) {
                                                    tabViews.get(safeTab).requestFocus();
                                                    return true;
                                                }
                                                return false;
                                            },
                                            dir -> {
                                                int nextTab = safeTab + dir;
                                                if (nextTab >= 0 && nextTab < sections.size()) {
                                                    renderSectionRef[0].render(nextTab, 0);
                                                    return true;
                                                }
                                                return false;
                                            },
                                            rowIdx == firstFocusableIdx);
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                            if (i > 0) rlp.topMargin = a.dp(8);
                            listContainer.addView(row, rlp);
                            rowViews.add(row);
                        }
                        scroll.scrollTo(0, 0);
                        if (focusRowIdx >= 0 && focusRowIdx < rowViews.size()) {
                            View target = rowViews.get(focusRowIdx);
                            if (!target.isFocusable()
                                    && firstFocusableIdx >= 0
                                    && firstFocusableIdx < rowViews.size()) {
                                target = rowViews.get(firstFocusableIdx);
                            }
                            if (target.isFocusable()) {
                                final View focusTarget = target;
                                focusTarget.post(focusTarget::requestFocus);
                            } else if (safeTab < tabViews.size()) {
                                final View fallbackTab = tabViews.get(safeTab);
                                fallbackTab.post(fallbackTab::requestFocus);
                            }
                        }
                    } finally {
                        renderingSection[0] = false;
                        refreshTabVisualsRef[0].run();
                    }
                };

        for (int t = 0; t < sections.size(); t++) {
            final int tabIdx = t;
            Section sec = sections.get(t);
            final TextView tab = new TextView(a);
            tab.setText(sec.title);
            tab.setTag("tv-more-tab:" + sec.id);
            tab.setGravity(Gravity.CENTER);
            tab.setTextSize(13f);
            tab.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tab.setSingleLine(true);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setIncludeFontPadding(false);
            tab.setPadding(a.dp(8), a.dp(9), a.dp(8), a.dp(9));
            tab.setFocusable(true);
            tab.setFocusableInTouchMode(true);
            tab.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(tab, false);

            final GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(a.dp(11));
            tab.setBackground(bg);

            tab.setOnFocusChangeListener(
                    (v, hasFocus) -> {
                        if (renderingSection[0]) return;
                        if (hasFocus && activeTabRef[0] != tabIdx) {
                            renderSectionRef[0].render(tabIdx, -1);
                        } else {
                            refreshTabVisualsRef[0].run();
                        }
                    });
            tab.setOnClickListener(v -> renderSectionRef[0].render(tabIdx, 0));
            tab.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            for (int c = 0; c < listContainer.getChildCount(); c++) {
                                View child = listContainer.getChildAt(c);
                                if (child.isFocusable()) {
                                    child.requestFocus();
                                    return true;
                                }
                            }
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && tabIdx > 0) {
                            tabViews.get(tabIdx - 1).requestFocus();
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                && tabIdx + 1 < tabViews.size()) {
                            tabViews.get(tabIdx + 1).requestFocus();
                            return true;
                        }
                        return false;
                    });
            tabViews.add(tab);
            tabBgs.add(bg);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (t > 0) tlp.leftMargin = a.dp(4);
            tabRail.addView(tab, tlp);
        }

        // Initial render + focus restoration
        renderSectionRef[0].render(initialLoc[0], initialLoc[1]);

        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnKeyListener(
                (d, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_BACK
                            && event.getAction() == KeyEvent.ACTION_UP) {
                        d.dismiss();
                        return true;
                    }
                    return false;
                });
        dialog.setOnDismissListener(
                d -> {
                    if (!dismissingForAction[0]
                            && onCancelBack != null
                            && onCancelBack != onClosed) {
                        onCancelBack.run();
                    }
                });

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = win.getAttributes();
            int screenW = a.getResources().getDisplayMetrics().widthPixels;
            int screenH = a.getResources().getDisplayMetrics().heightPixels;
            lp.width = Math.min(a.dp(610), Math.round(screenW * 0.57f));
            lp.height = Math.min(a.dp(560), Math.round(screenH * 0.84f));
            lp.dimAmount = 0.28f;
            lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            lp.x = a.dp(24);
            win.setAttributes(lp);
        }

        if (a.playbackObserver != null) a.playbackObserver.beforeShow(dialog, panel);
        dialog.show();
        if (a.playbackObserver != null) a.playbackObserver.shown(dialog);
        return dialog;
    }

    private interface SectionRenderer {
        void render(int tabIdx, int focusRowIdx);
    }

    private interface BooleanSupplierInt {
        boolean run(int arg);
    }

    private interface BooleanSupplierVoid {
        boolean run();
    }

    private static View buildControlRow(
            final MainActivity a,
            final TvRemoteDialog dialog,
            final Item item,
            final boolean[] dismissingForAction,
            final BooleanSupplierVoid focusActiveTab,
            final BooleanSupplierInt stepTab,
            final boolean isFirstRow) {
        final LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setTag("tv-more-item:" + item.actionIndex);
        row.setPadding(a.dp(16), a.dp(12), a.dp(15), a.dp(12));
        UiCompat.setDefaultFocusHighlightEnabled(row, false);

        if (item.disabled) {
            row.setAlpha(0.48f);
            row.setEnabled(false);
            row.setFocusable(false);
            row.setFocusableInTouchMode(false);
            row.setClickable(false);
            GradientDrawable disabledBg = new GradientDrawable();
            disabledBg.setCornerRadius(a.dp(15));
            disabledBg.setColor(0x0EFFFFFF);
            disabledBg.setStroke(Math.max(1, a.dp(0.8f)), 0x16FFFFFF);
            row.setBackground(disabledBg);

            LinearLayout textCol = new LinearLayout(a);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView titleTv = new TextView(a);
            titleTv.setText(item.title);
            titleTv.setTextColor(0x8ACBD5E1);
            titleTv.setTextSize(14.5f);
            titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            titleTv.setIncludeFontPadding(false);
            textCol.addView(titleTv);
            if (!item.subtitle.isEmpty()) {
                TextView subTv = new TextView(a);
                subTv.setText(item.subtitle);
                subTv.setTextColor(0x7894A3B8);
                subTv.setTextSize(11f);
                subTv.setMaxLines(2);
                subTv.setEllipsize(TextUtils.TruncateAt.END);
                subTv.setPadding(0, a.dp(3), 0, 0);
                subTv.setIncludeFontPadding(false);
                textCol.addView(subTv);
            }
            row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

            if (!item.disabledBadge.isEmpty()) {
                TextView badgeTv = new TextView(a);
                badgeTv.setText(item.disabledBadge);
                badgeTv.setTextColor(0x99CBD5E1);
                badgeTv.setTextSize(10.5f);
                badgeTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                badgeTv.setPadding(a.dp(8), a.dp(3), a.dp(8), a.dp(3));
                badgeTv.setIncludeFontPadding(false);
                GradientDrawable bBg = new GradientDrawable();
                bBg.setCornerRadius(a.dp(9));
                bBg.setColor(0x1EFFFFFF);
                badgeTv.setBackground(bBg);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
                bLp.leftMargin = a.dp(8);
                row.addView(badgeTv, bLp);
            }

            if (item.isToggle) {
                FrameLayout switchBox = new FrameLayout(a);
                int trackW = a.dp(44);
                int trackH = a.dp(24);
                int thumbSz = a.dp(18);
                int pad = a.dp(3);
                GradientDrawable offTrack = new GradientDrawable();
                offTrack.setCornerRadius(trackH * 0.5f);
                offTrack.setColor(0x28FFFFFF);
                switchBox.setBackground(offTrack);
                View offThumb = new View(a);
                GradientDrawable thumbBg = new GradientDrawable();
                thumbBg.setShape(GradientDrawable.OVAL);
                thumbBg.setColor(0x99FFFFFF);
                offThumb.setBackground(thumbBg);
                FrameLayout.LayoutParams thumbLp =
                        new FrameLayout.LayoutParams(
                                thumbSz, thumbSz, Gravity.CENTER_VERTICAL | Gravity.START);
                thumbLp.leftMargin = pad;
                switchBox.addView(offThumb, thumbLp);
                LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(trackW, trackH);
                swLp.leftMargin = a.dp(10);
                row.addView(switchBox, swLp);
            }
            return row;
        }

        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);

        final int idleFill = item.destructive ? 0x24EF4444 : 0x16FFFFFF;
        final int idleStroke = item.destructive ? 0x44F87171 : 0x1EFFFFFF;
        final int idleTitleCol = item.destructive ? 0xFFFFB4B4 : 0xFFF5F7FA;
        final int idleSubCol = item.destructive ? 0xCCF8A5A5 : 0x99CBD5E1;

        final GradientDrawable rowBg = new GradientDrawable();
        rowBg.setCornerRadius(a.dp(15));
        rowBg.setColor(idleFill);
        rowBg.setStroke(Math.max(1, a.dp(0.85f)), idleStroke);
        row.setBackground(rowBg);

        LinearLayout textCol = new LinearLayout(a);
        textCol.setOrientation(LinearLayout.VERTICAL);

        final TextView titleTv = new TextView(a);
        titleTv.setText(item.title);
        if (item.keepOpenOnClick && !item.isToggle) item.boundTitle = titleTv;
        titleTv.setTextColor(idleTitleCol);
        titleTv.setTextSize(14.5f);
        titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleTv.setIncludeFontPadding(false);
        textCol.addView(titleTv);

        final TextView subTv;
        if (!item.subtitle.isEmpty()) {
            subTv = new TextView(a);
            subTv.setText(item.subtitle);
            if (item.keepOpenOnClick && !item.isToggle) item.boundSubtitle = subTv;
            subTv.setTextColor(idleSubCol);
            subTv.setTextSize(11.5f);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            subTv.setPadding(0, a.dp(3), 0, 0);
            subTv.setIncludeFontPadding(false);
            textCol.addView(subTv);
        } else {
            subTv = null;
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

        // Right accessory: Apple TV capsule toggle switch OR value pill + chevron
        final TextView valuePillTv;
        final GradientDrawable valuePillBg;
        final TextView chevronTv;
        final GradientDrawable switchTrackBg;
        final View switchThumb;

        if (item.isToggle) {
            valuePillTv = null;
            valuePillBg = null;
            chevronTv = null;

            FrameLayout switchBox = new FrameLayout(a);
            int trackW = a.dp(44);
            int trackH = a.dp(24);
            int thumbSz = a.dp(18);
            int pad = a.dp(3);
            switchTrackBg = new GradientDrawable();
            switchTrackBg.setCornerRadius(trackH * 0.5f);
            switchTrackBg.setColor(item.checked ? 0xFF34C759 : 0x38FFFFFF);
            switchBox.setBackground(switchTrackBg);

            switchThumb = new View(a);
            GradientDrawable thumbBg = new GradientDrawable();
            thumbBg.setShape(GradientDrawable.OVAL);
            thumbBg.setColor(0xFFFFFFFF);
            switchThumb.setBackground(thumbBg);
            FrameLayout.LayoutParams thumbLp =
                    new FrameLayout.LayoutParams(
                            thumbSz, thumbSz, Gravity.CENTER_VERTICAL | Gravity.START);
            thumbLp.leftMargin = item.checked ? (trackW - thumbSz - pad) : pad;
            switchBox.addView(switchThumb, thumbLp);

            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(trackW, trackH);
            swLp.leftMargin = a.dp(12);
            row.addView(switchBox, swLp);
        } else {
            switchTrackBg = null;
            switchThumb = null;
            if (!item.valueText.isEmpty()) {
                valuePillTv = new TextView(a);
                valuePillTv.setText(item.valueText);
                valuePillTv.setTextColor(0xDCE2E8F0);
                valuePillTv.setTextSize(11.5f);
                valuePillTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                valuePillTv.setSingleLine(true);
                valuePillTv.setMaxWidth(a.dp(165));
                valuePillTv.setEllipsize(TextUtils.TruncateAt.END);
                valuePillTv.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                valuePillTv.setIncludeFontPadding(false);
                valuePillBg = new GradientDrawable();
                valuePillBg.setCornerRadius(a.dp(10));
                valuePillBg.setColor(0x20FFFFFF);
                valuePillTv.setBackground(valuePillBg);
                LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(-2, -2);
                vpLp.leftMargin = a.dp(10);
                row.addView(valuePillTv, vpLp);
            } else {
                valuePillTv = null;
                valuePillBg = null;
            }
            chevronTv = new TextView(a);
            chevronTv.setText("›");
            chevronTv.setTextColor(item.destructive ? 0xCCFCA5A5 : 0x88CBD5E1);
            chevronTv.setTextSize(18f);
            chevronTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            chevronTv.setIncludeFontPadding(false);
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(-2, -2);
            chLp.leftMargin = a.dp(8);
            row.addView(chevronTv, chLp);
        }

        final int focusFill = item.destructive ? 0xFFFF453A : 0xFFF4F6FA;
        final int focusTitleCol = item.destructive ? 0xFFFFFFFF : 0xFF0D0F14;
        final int focusSubCol = item.destructive ? 0xE6FFE4E6 : 0xCC475569;
        final int strokePx = Math.max(1, a.dp(0.85f));
        final FocusMotion.SpringHandle spring =
                FocusMotion.bindCustomSpring(
                        a,
                        row,
                        1.022f,
                        p -> {
                            rowBg.setColor(FocusMotion.lerpColor(idleFill, focusFill, p));
                            rowBg.setStroke(
                                    strokePx,
                                    FocusMotion.lerpColor(idleStroke, Color.TRANSPARENT, p));
                            titleTv.setTextColor(
                                    FocusMotion.lerpColor(idleTitleCol, focusTitleCol, p));
                            if (subTv != null) {
                                subTv.setTextColor(
                                        FocusMotion.lerpColor(idleSubCol, focusSubCol, p));
                            }
                            if (valuePillTv != null && valuePillBg != null) {
                                valuePillBg.setColor(
                                        FocusMotion.lerpColor(0x20FFFFFF, 0x1A0F172A, p));
                                valuePillTv.setTextColor(
                                        FocusMotion.lerpColor(0xDCE2E8F0, 0xFF1E293B, p));
                            }
                            if (chevronTv != null) {
                                chevronTv.setTextColor(
                                        FocusMotion.lerpColor(
                                                item.destructive ? 0xCCFCA5A5 : 0x88CBD5E1,
                                                item.destructive ? 0xFFFFFFFF : 0xFF334155,
                                                p));
                            }
                            if (switchTrackBg != null && !item.checked) {
                                switchTrackBg.setColor(
                                        FocusMotion.lerpColor(0x38FFFFFF, 0x3A0F172A, p));
                            }
                        });
        row.setOnFocusChangeListener((v, hasFocus) -> spring.setFocused(hasFocus));

        row.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (isFirstRow && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        return focusActiveTab.run();
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        return stepTab.run(-1);
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        return stepTab.run(1);
                    }
                    return false;
                });

        row.setOnClickListener(
                v -> {
                    if (item.isToggle && item.keepOpenOnClick) {
                        item.checked = !item.checked;
                        if (switchTrackBg != null && switchThumb != null) {
                            int trackW = a.dp(44);
                            int thumbSz = a.dp(18);
                            int pad = a.dp(3);
                            switchTrackBg.setColor(
                                    item.checked
                                            ? 0xFF34C759
                                            : (row.isFocused() ? 0x3A0F172A : 0x38FFFFFF));
                            FrameLayout.LayoutParams lp =
                                    (FrameLayout.LayoutParams) switchThumb.getLayoutParams();
                            lp.leftMargin = item.checked ? (trackW - thumbSz - pad) : pad;
                            switchThumb.setLayoutParams(lp);
                        }
                    }
                    if (!item.keepOpenOnClick) {
                        dismissingForAction[0] = true;
                        dialog.dismiss();
                    }
                    if (item.onClick != null) item.onClick.run();
                });

        return row;
    }
}
