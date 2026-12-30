package com.cloud.movie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import java.util.List;

/**
 * Clean Inset Grouped Section UI kit (iOS / BieCuiLe style) for Android Mobile settings & pages.
 *
 * <p>Uses borderless {@code 16dp} cards ({@link MobileTheme.Palette#bgCard}), {@code 0.5dp}
 * left-inset hairlines ({@link MobileTheme.Palette#hairline}), {@code 28dp} softly tinted rounded
 * icon badges, spring-animated sliding segmented controls, and pure {@link MobileIcons} vector
 * glyphs.
 */
final class MobileSectionGroup {
    private MobileSectionGroup() {}

    static LinearLayout create(
            MainActivity a, String headerTitle, String footerText, View... rows) {
        return create(a, headerTitle, footerText, rows == null ? null : Arrays.asList(rows));
    }

    static LinearLayout create(
            MainActivity a, String headerTitle, String footerText, List<View> rows) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout outer = a.vertical();

        if (headerTitle != null && !headerTitle.trim().isEmpty()) {
            TextView header = a.text(headerTitle.trim(), 12.5f, p.textSecondary);
            header.setTypeface(null, Typeface.BOLD);
            header.setLetterSpacing(0.03f);
            header.setPadding(a.dp(16), 0, a.dp(16), a.dp(9));
            outer.addView(header, new LinearLayout.LayoutParams(-1, -2));
        }

        LinearLayout card = a.vertical();
        card.setBackground(MobileTheme.cardBg(a, 16));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            UiCompat.setClipToOutline(card, true);
        }

        if (rows != null) {
            int hairlinePx = MobileTheme.hairlinePx(a);
            int insetPx = a.dp(52);
            boolean addedAny = false;
            for (View row : rows) {
                if (row == null) continue;
                if (addedAny) {
                    View divider = new View(a);
                    divider.setBackgroundColor(p.hairline);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, hairlinePx);
                    dlp.leftMargin = insetPx;
                    card.addView(divider, dlp);
                }
                if (row.getParent() instanceof ViewGroup) {
                    ((ViewGroup) row.getParent()).removeView(row);
                }
                card.addView(row, new LinearLayout.LayoutParams(-1, -2));
                addedAny = true;
            }
        }

        outer.addView(card, new LinearLayout.LayoutParams(-1, -2));

        if (footerText != null && !footerText.trim().isEmpty()) {
            TextView footer = a.text(footerText.trim(), 12f, p.textSecondary);
            footer.setLineSpacing(a.dp(2.5f), 1f);
            footer.setPadding(a.dp(16), a.dp(8), a.dp(16), 0);
            outer.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        }
        return outer;
    }

    static LinearLayout navRow(
            MainActivity a,
            int icon,
            int badgeTintColor,
            String title,
            String valueText,
            Runnable onClick) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout row = buildBaseRow(a, p, icon, badgeTintColor, title, p.textPrimary);

        if (valueText != null && !valueText.isEmpty()) {
            TextView val = a.text(valueText, 13f, p.textTertiary);
            val.setTag("nav-row-value");
            addAdaptiveValue(a, row, val, a.dp(6));
        }

        MobileIcons.IconView chevron =
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 14f, p.textTertiary);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
        if (valueText == null || valueText.isEmpty()) {
            clp.leftMargin = a.dp(8);
        }
        row.addView(chevron, clp);

        bindPressHighlight(row, p.bgPressed);
        if (onClick != null) {
            row.setOnClickListener(v -> onClick.run());
        }
        return row;
    }

    static boolean stackValue(int width, float title, float value, int gap) {
        return Math.ceil(title) + Math.ceil(value) + gap > width;
    }

    // Measure the actual column, including split-screen and sheet widths. Keep both
    // TextViews in the same click target and retain the value tag for live updates.
    static void addAdaptiveValue(MainActivity a, LinearLayout row, TextView value, int endGap) {
        TextView label = (TextView) row.getChildAt(row.getChildCount() - 1);
        row.removeView(label);
        row.setBaselineAligned(false);
        int gap = a.dp(10);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(-2, -2);
        value.setMaxLines(2);
        value.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout captions =
                new LinearLayout(a) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        boolean stacked =
                                MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED
                                        && stackValue(
                                                MeasureSpec.getSize(w),
                                                label.getPaint()
                                                        .measureText(label.getText().toString()),
                                                value.getPaint()
                                                        .measureText(value.getText().toString()),
                                                gap);
                        setOrientation(stacked ? VERTICAL : HORIZONTAL);
                        titleLp.width = stacked ? LayoutParams.MATCH_PARENT : 0;
                        titleLp.weight = stacked ? 0f : 1f;
                        valueLp.leftMargin = stacked ? 0 : gap;
                        valueLp.topMargin = stacked ? a.dp(3) : 0;
                        super.onMeasure(w, h);
                    }
                };
        captions.setGravity(Gravity.CENTER_VERTICAL);
        captions.addView(label, titleLp);
        captions.addView(value, valueLp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.rightMargin = endGap;
        row.addView(captions, lp);
    }

    /** Two-line label for long account entries; the accessible touch target stays a single row. */
    static LinearLayout subtitleNavRow(
            MainActivity a, int icon, int tint, String title, String subtitle, Runnable action) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout row = navRow(a, icon, tint, title, "", action);
        int at = icon == 0 ? 0 : 1;
        TextView label = (TextView) row.getChildAt(at);
        row.removeView(label);
        label.setSingleLine(false);
        label.setEllipsize(null);
        LinearLayout captions = a.vertical();
        captions.addView(label, new LinearLayout.LayoutParams(-1, -2));
        TextView note = a.text(subtitle, 12.5f, p.textTertiary);
        captions.addView(note);
        row.addView(captions, at, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    static LinearLayout toggleRow(
            MainActivity a,
            int icon,
            int badgeTintColor,
            String title,
            boolean checked,
            UiWidgets.BooleanAction onToggle) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout row = buildBaseRow(a, p, icon, badgeTintColor, title, p.textPrimary);

        final UiWidgets.IosSwitchView sw = new UiWidgets.IosSwitchView(a, checked);
        sw.setTag("ios-switch-view");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(a.dp(48), a.dp(28));
        slp.leftMargin = a.dp(10);
        row.addView(sw, slp);
        sw.describeRow(row, title);

        bindPressHighlight(row, p.bgPressed);
        row.setOnClickListener(
                v -> {
                    boolean next = !sw.isChecked();
                    sw.setChecked(next, !MobileMotion.isReduced(a));
                    if (onToggle != null) onToggle.onToggle(next);
                });
        return row;
    }

    static UiWidgets.IosSwitchView findSwitch(View row) {
        if (row == null) return null;
        View v = row.findViewWithTag("ios-switch-view");
        return v instanceof UiWidgets.IosSwitchView ? (UiWidgets.IosSwitchView) v : null;
    }

    static LinearLayout actionRow(
            MainActivity a,
            int icon,
            int badgeTintColor,
            String title,
            String valueText,
            int titleColor,
            Runnable onClick) {
        MobileTheme.Palette p = MobileTheme.of(a);
        int effectiveTitleColor = titleColor != 0 ? titleColor : p.textPrimary;
        LinearLayout row = buildBaseRow(a, p, icon, badgeTintColor, title, effectiveTitleColor);

        if (valueText != null && !valueText.isEmpty()) {
            TextView val = a.text(valueText, 13f, p.textTertiary);
            val.setTag("nav-row-value");
            addAdaptiveValue(a, row, val, 0);
        }

        bindPressHighlight(row, p.bgPressed);
        if (onClick != null) {
            row.setOnClickListener(v -> onClick.run());
        }
        return row;
    }

    /**
     * Spring-animated sliding pill segmented control ({@code bgSubtle} track + continuous sliding
     * {@code bgCard} thumb driven by {@link MotionSpring} with horizontal touch-drag scrubbing).
     */
    static LinearLayout segmentedControl(
            MainActivity a, String[] labels, int selectedIndex, PlayerBubble.IntAction onSelect) {
        return segmentedControl(a, labels, null, selectedIndex, onSelect);
    }

    static LinearLayout segmentedControl(
            MainActivity a,
            String[] labels,
            String[] cellTags,
            int selectedIndex,
            PlayerBubble.IntAction onSelect) {
        LinearLayout wrapper = a.row();
        wrapper.setGravity(Gravity.CENTER_VERTICAL);
        SegmentedTrackView track =
                new SegmentedTrackView(a, labels, cellTags, selectedIndex, onSelect);
        wrapper.addView(track, new LinearLayout.LayoutParams(-1, -2));
        return wrapper;
    }

    /** Retrieves the individual segment label view inside a control returned by {@link #segmentedControl}. */
    static View getSegmentCell(View segmented, int index) {
        SegmentedTrackView track = findSegmentedTrack(segmented);
        if (track != null) {
            return track.cellAt(index);
        }
        if (segmented instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) segmented;
            if (index >= 0 && index < vg.getChildCount()) {
                return vg.getChildAt(index);
            }
        }
        return null;
    }

    private static SegmentedTrackView findSegmentedTrack(View root) {
        if (root instanceof SegmentedTrackView) return (SegmentedTrackView) root;
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child instanceof SegmentedTrackView) return (SegmentedTrackView) child;
            }
        }
        return null;
    }

    /** Continuous sliding-thumb segmented track with spring settle and horizontal scrub support. */
    static final class SegmentedTrackView extends FrameLayout {
        private final MainActivity a;
        private final MobileTheme.Palette p;
        private final int count;
        private final TextView[] cells;
        private final PlayerBubble.IntAction onSelect;
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF thumbRect = new RectF();
        private final float thumbRadiusPx;
        private final int padPx;
        private final int touchSlop;
        private final MotionSpring thumbSpring;
        private MotionLoop.Step springStep;

        private int selectedIndex;
        private float thumbPos;
        private boolean scrubbing;
        private float downX;
        private float downY;

        SegmentedTrackView(
                MainActivity a,
                String[] labels,
                String[] cellTags,
                int initialIndex,
                PlayerBubble.IntAction onSelect) {
            super(a);
            this.a = a;
            this.p = MobileTheme.of(a);
            this.count = labels == null ? 0 : labels.length;
            this.cells = new TextView[this.count];
            this.onSelect = onSelect;
            this.selectedIndex =
                    this.count == 0 ? 0 : Math.max(0, Math.min(this.count - 1, initialIndex));
            this.thumbPos = this.selectedIndex;
            this.padPx = a.dp(3);
            this.thumbRadiusPx = a.dp(9.5f);
            this.touchSlop = ViewConfiguration.get(a).getScaledTouchSlop();
            this.thumbSpring =
                    new MotionSpring(
                            this.thumbPos,
                            MotionTokens.SPRING_HUD_POPUP.motionSpringFrequency,
                            0.004f);

            setWillNotDraw(false);
            setBackground(MobileTheme.subtleBg(a, 12));
            setPadding(padPx, 0, padPx, 0);
            setMinimumHeight(a.dp(48));

            thumbPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setColor(p.bgCard);
            shadowPaint.setStyle(Paint.Style.FILL);
            shadowPaint.setColor(p.isDark ? 0x26000000 : 0x16000000);

            // The tallest label determines the row height. Each clickable cell fills
            // it, including the area above and below a shorter neighbour.
            LinearLayout row = a.row();
            row.setMinimumHeight(a.dp(48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < count; i++) {
                final int idx = i;
                TextView cell = a.text(labels[i], 13.5f, p.textSecondary);
                cell.setGravity(Gravity.CENTER);
                cell.setMaxLines(2);
                cell.setEllipsize(TextUtils.TruncateAt.END);
                cell.setPadding(a.dp(6), padPx + a.dp(7), a.dp(6), padPx + a.dp(7));
                cell.setClickable(true);
                cell.setFocusable(false);
                if (cellTags != null && i < cellTags.length && cellTags[i] != null) {
                    cell.setTag(cellTags[i]);
                }
                cell.setOnClickListener(v -> selectIndex(idx, true));
                cells[i] = cell;
                row.addView(cell, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
            }
            addView(row, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
            updateLabelStyles(selectedIndex, false);
        }

        View cellAt(int index) {
            return (index >= 0 && index < count) ? cells[index] : null;
        }

        void selectIndex(int next, boolean notify) {
            if (count <= 0) return;
            int clamped = Math.max(0, Math.min(count - 1, next));
            boolean changed = clamped != selectedIndex;
            selectedIndex = clamped;
            animateThumbTo(clamped);
            updateLabelStyles(clamped, changed && MobileMotion.isReduced(a));
            if (changed && notify && onSelect != null) {
                onSelect.accept(clamped);
            }
        }

        private void animateThumbTo(float targetPos) {
            stopSpring();
            if (MobileMotion.isReduced(a)) {
                thumbPos = targetPos;
                thumbSpring.snap(targetPos);
                invalidate();
                return;
            }
            thumbSpring.value = thumbPos;
            thumbSpring.target(targetPos);
            springStep =
                    dt -> {
                        if (!UiCompat.isAttached(this)) {
                            springStep = null;
                            return false;
                        }
                        boolean moving = thumbSpring.step(dt);
                        thumbPos = thumbSpring.value;
                        invalidate();
                        if (!moving) {
                            thumbPos = targetPos;
                            springStep = null;
                            invalidate();
                        }
                        return moving;
                    };
            MotionLoop.add(springStep);
        }

        private void stopSpring() {
            if (springStep != null) {
                MotionLoop.remove(springStep);
                springStep = null;
            }
        }

        private void updateLabelStyles(int activeIdx, boolean fadeInReduced) {
            for (int i = 0; i < count; i++) {
                boolean active = i == activeIdx;
                TextView cell = cells[i];
                cell.setSelected(active);
                cell.setTextColor(active ? p.textPrimary : p.textSecondary);
                cell.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                if (fadeInReduced && active) {
                    cell.animate().cancel();
                    cell.setAlpha(0.55f);
                    cell.animate()
                            .alpha(1f)
                            .setDuration(MotionTokens.REDUCE_MOTION_TRANSITION_DURATION_MS)
                            .setInterpolator(MotionTokens.createLinearInterpolator())
                            .start();
                }
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (count <= 1) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                scrubbing = false;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(ev.getX() - downX);
                float dy = Math.abs(ev.getY() - downY);
                if (dx > touchSlop && dx > dy * 1.2f) {
                    scrubbing = true;
                    stopSpring();
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                scrubbing = false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (count <= 1) return super.onTouchEvent(ev);
            int action = ev.getActionMasked();
            float innerW = Math.max(1f, getWidth() - padPx * 2f);
            float cellW = innerW / count;
            if (action == MotionEvent.ACTION_MOVE) {
                float rawPos = (ev.getX() - padPx - cellW * 0.5f) / cellW;
                if (rawPos < 0f) {
                    thumbPos = -MobileMotion.rubberBand(-rawPos, 0.25f);
                } else if (rawPos > count - 1) {
                    thumbPos = (count - 1) + MobileMotion.rubberBand(rawPos - (count - 1), 0.25f);
                } else {
                    thumbPos = rawPos;
                }
                int hovered = Math.max(0, Math.min(count - 1, Math.round(thumbPos)));
                updateLabelStyles(hovered, false);
                invalidate();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                scrubbing = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (action == MotionEvent.ACTION_CANCEL) {
                    selectIndex(selectedIndex, false);
                } else {
                    int snapped = Math.max(0, Math.min(count - 1, Math.round(thumbPos)));
                    selectIndex(snapped, true);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (count <= 0) return;
            float innerW = getWidth() - padPx * 2f;
            float innerH = getHeight() - padPx * 2f;
            if (innerW <= 0f || innerH <= 0f) return;
            float cellW = innerW / count;
            float left = padPx + thumbPos * cellW;
            float top = padPx;
            float right = left + cellW;
            float bottom = top + innerH;

            // Subtle ambient elevation shadow under thumb
            float shadowDy = a.dp(1f);
            thumbRect.set(left, top + shadowDy, right, bottom + shadowDy);
            canvas.drawRoundRect(thumbRect, thumbRadiusPx, thumbRadiusPx, shadowPaint);

            thumbRect.set(left, top, right, bottom);
            canvas.drawRoundRect(thumbRect, thumbRadiusPx, thumbRadiusPx, thumbPaint);
        }

        @Override
        protected void onDetachedFromWindow() {
            stopSpring();
            super.onDetachedFromWindow();
        }
    }

    static int swatchColumns(int width, int target, int count) {
        int columns = Math.min(count, Math.max(1, width / Math.max(1, target)));
        while (columns > 1 && count % columns != 0) columns--;
        return Math.max(1, columns);
    }

    // Keep the same six views, selection and accessibility order on width-only resizes.
    private static final class SwatchGrid extends ViewGroup {
        private final int target;
        private int columns;

        SwatchGrid(MainActivity a) {
            super(a);
            target = a.dp(48);
            setPadding(0, a.dp(6), 0, a.dp(6));
        }

        @Override
        protected void onMeasure(int w, int h) {
            int count = getChildCount();
            int width = resolveSize(target * count, w);
            if (MeasureSpec.getMode(w) == MeasureSpec.AT_MOST) width = MeasureSpec.getSize(w);
            columns = swatchColumns(width, target, count);
            for (int i = 0; i < count; i++) {
                int col = i % columns;
                int cell = (col + 1) * width / columns - col * width / columns;
                getChildAt(i)
                        .measure(
                                MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
                                MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY));
            }
            int rows = count / columns;
            setMeasuredDimension(
                    width, resolveSize(getPaddingTop() + rows * target + getPaddingBottom(), h));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                int left = (i % columns) * (r - l) / columns;
                int top = getPaddingTop() + (i / columns) * target;
                View slot = getChildAt(i);
                slot.layout(left, top, left + slot.getMeasuredWidth(), top + target);
            }
        }
    }

    static ViewGroup accentSwatchRow(
            MainActivity a, int selectedPreset, PlayerBubble.IntAction onSelect) {
        ViewGroup row = new SwatchGrid(a);
        final int count = MobileTheme.ACCENT_COUNT;
        final int[] current = {selectedPreset >= 0 && selectedPreset < count ? selectedPreset : -1};
        final FrameLayout[] rings = new FrameLayout[count];
        final MobileIcons.IconView[] checks = new MobileIcons.IconView[count];

        for (int i = 0; i < count; i++) {
            final int idx = i;
            final int swatchColor = MobileTheme.ACCENT_COLORS[i];

            FrameLayout slot = new FrameLayout(a);
            slot.setContentDescription(MobileTheme.accentName(i));
            slot.setSelected(i == current[0]);
            slot.setClickable(true);
            slot.setFocusable(false);

            FrameLayout ring = new FrameLayout(a);
            int ringSize = a.dp(36);
            FrameLayout dot = new FrameLayout(a);
            dot.setBackground(a.bg(swatchColor, 999));
            int dotSize = a.dp(26);
            MobileIcons.IconView check =
                    MobileIcons.create(
                            a,
                            MobileIcons.IC_CHECK,
                            13f,
                            MobileTheme.computeAccentOnFill(swatchColor));
            check.setStrokeWidthUnits(2.5f);
            dot.addView(check, new FrameLayout.LayoutParams(a.dp(13), a.dp(13), Gravity.CENTER));
            ring.addView(dot, new FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER));
            slot.addView(ring, new FrameLayout.LayoutParams(ringSize, ringSize, Gravity.CENTER));

            rings[i] = ring;
            checks[i] = check;

            MobileMotion.bindPress(slot, 0.90f);
            slot.setOnClickListener(
                    v -> {
                        if (current[0] == idx) return;
                        if (current[0] >= 0) row.getChildAt(current[0]).setSelected(false);
                        current[0] = idx;
                        slot.setSelected(true);
                        updateSwatchStates(a, rings, checks, current[0], true);
                        if (onSelect != null) onSelect.accept(idx);
                    });

            row.addView(slot);
        }

        updateSwatchStates(a, rings, checks, current[0], false);
        return row;
    }

    private static void updateSwatchStates(
            MainActivity a,
            FrameLayout[] rings,
            MobileIcons.IconView[] checks,
            int selectedIdx,
            boolean animate) {
        int strokePx = Math.max(2, a.dp(2f));
        for (int i = 0; i < rings.length; i++) {
            boolean active = i == selectedIdx;
            if (active) {
                GradientDrawable ringBg = new GradientDrawable();
                ringBg.setColor(Color.TRANSPARENT);
                ringBg.setCornerRadius(a.dp(999));
                ringBg.setStroke(strokePx, MobileTheme.ACCENT_COLORS[i]);
                rings[i].setBackground(ringBg);
                checks[i].setVisibility(View.VISIBLE);
                if (animate) {
                    MobileMotion.popBounce(rings[i]);
                    MobileMotion.popBounce(checks[i]);
                }
            } else {
                rings[i].setBackgroundColor(Color.TRANSPARENT);
                checks[i].setVisibility(View.INVISIBLE);
            }
        }
    }

    /**
     * Borderless {@code bgSubtle} pill search bar with pure vector {@link MobileIcons#IC_SEARCH}
     * icon, subtle accent focus ring, and animated clear button (zero emoji!).
     */
    static LinearLayout searchBar(
            MainActivity a, EditText outInput, String hint, Runnable onClear) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final GradientDrawable barBg = MobileTheme.subtleBg(a, 14);
        MobileIcons.IconView searchIcon =
                MobileIcons.create(a, MobileIcons.IC_SEARCH, 17f, p.textSecondary);
        final LinearLayout bar =
                new LinearLayout(a) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        // In a crowded toolbar reserve the editable field before decoration.
                        boolean tight =
                                MeasureSpec.getMode(w) != MeasureSpec.UNSPECIFIED
                                        && MeasureSpec.getSize(w) < a.dp(160);
                        searchIcon.setVisibility(tight ? GONE : VISIBLE);
                        setPadding(a.dp(tight ? 6 : 12), 0, 0, 0);
                        super.onMeasure(w, h);
                    }
                };
        bar.setBackground(barBg);
        bar.setBaselineAligned(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(a.dp(48));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(a.dp(17), a.dp(17));
        ilp.rightMargin = a.dp(9);
        bar.addView(searchIcon, ilp);

        final EditText input = outInput != null ? outInput : new EditText(a);
        if (input.getParent() instanceof ViewGroup) {
            ((ViewGroup) input.getParent()).removeView(input);
        }
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setHint(hint != null ? hint : "");
        input.setHintTextColor(MobileTheme.readableText(p.textSecondary, p.bgSubtle));
        input.setMinimumHeight(a.dp(48));
        input.setTextColor(p.textPrimary);
        input.setTextSize(14.5f);
        input.setSingleLine(true);
        input.setIncludeFontPadding(false);
        input.setPadding(0, a.dp(8), 0, a.dp(8));
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setOnFocusChangeListener(
                (v, hasFocus) -> {
                    if (hasFocus) {
                        barBg.setStroke(
                                Math.max(1, a.dp(1.2f)),
                                MobileTheme.withAlpha(p.accent, p.isDark ? 0x99 : 0x77));
                        searchIcon.setTint(p.accent);
                    } else {
                        barBg.setStroke(0, Color.TRANSPARENT);
                        searchIcon.setTint(p.textSecondary);
                    }
                    bar.invalidate();
                });
        bar.addView(input, new LinearLayout.LayoutParams(0, -2, 1f));

        final FrameLayout clearBtn = new FrameLayout(a);
        clearBtn.setContentDescription("清空搜索内容");
        FrameLayout clearPlate = new FrameLayout(a);
        clearPlate.setBackground(
                a.bg(MobileTheme.withAlpha(p.textSecondary, p.isDark ? 0x2E : 0x22), 999));
        MobileIcons.IconView closeIcon =
                MobileIcons.create(a, MobileIcons.IC_CLOSE, 11f, p.textSecondary);
        closeIcon.setStrokeWidthUnits(2.3f);
        clearPlate.addView(
                closeIcon, new FrameLayout.LayoutParams(a.dp(11), a.dp(11), Gravity.CENTER));
        clearBtn.addView(
                clearPlate, new FrameLayout.LayoutParams(a.dp(24), a.dp(24), Gravity.CENTER));
        MobileMotion.bindPress(clearBtn, 0.90f);
        boolean initialHasText = input.getText() != null && input.getText().length() > 0;
        clearBtn.setVisibility(initialHasText ? View.VISIBLE : View.GONE);
        clearBtn.setOnClickListener(
                v -> {
                    input.setText("");
                    if (onClear != null) onClear.run();
                });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(48), -1);
        bar.addView(clearBtn, clp);

        input.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        boolean hasText = s != null && s.length() > 0;
                        MobileMotion.crossfadeVisibility(
                                clearBtn,
                                hasText,
                                0f,
                                0.72f,
                                MotionTokens.DURATION_MICRO_MS,
                                false);
                    }

                    @Override
                    public void afterTextChanged(Editable s) {}
                });

        return bar;
    }

    static View bindPressHighlight(View row, final int pressedColor) {
        if (row == null) return null;
        row.setClickable(true);
        MobileMotion.bindPress(row, 0.988f, Color.TRANSPARENT, pressedColor);
        return row;
    }

    private static LinearLayout buildBaseRow(
            MainActivity a,
            MobileTheme.Palette p,
            int icon,
            int badgeTintColor,
            String title,
            int titleColor) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(a.dp(56));
        row.setPadding(a.dp(14), a.dp(13), a.dp(14), a.dp(13));

        if (icon != 0) {
            FrameLayout badge = MobileIcons.badge(a, icon, badgeTintColor, 28, 16);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(a.dp(28), a.dp(28));
            blp.rightMargin = a.dp(10);
            row.addView(badge, blp);
        }

        TextView label = a.text(title != null ? title : "", 15f, titleColor);
        label.setMaxLines(3);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }
}
