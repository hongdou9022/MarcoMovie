package com.cloud.movie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * Scheme 3 Unified Editorial Chrome for Android Mobile, Foldables, and Tablets:
 *
 * <ul>
 *   <li>Single unified frosted action-capsule builder shared across Home, Live, Library, and
 *       Detail so top-right controls and the bottom Dynamic Pill share 100% identical material DNA.
 *   <li>Always-pinned {@link PersistentTopBarView} hosting editorial module tabs ({@code 发现 · 直播
 *       · 我的}) on the left and the active page's unified frosted action capsule on the right —
 *       never hides on scroll while smoothly adapting polarity over the Home Hero billboard.
 *   <li>{@link HorizontalTabSwipeContainer} enabling intuitive left/right swipe switching across
 *       {@code 发现 ↔ 直播 ↔ 我的} everywhere EXCEPT inside the Home immersive Hero billboard,
 *       inner horizontal strips, and Android system edge-back zones.
 * </ul>
 */
final class MobileEditorialChrome {
    static final int[] PRIMARY_SWIPE_TABS = {
        MobileRootShell.TAB_HOME, MobileRootShell.TAB_LIVE, MobileRootShell.TAB_LIBRARY
    };
    private static final String[] PRIMARY_TAB_LABELS = {"发现", "直播", "我的"};

    private MobileEditorialChrome() {}

    /** Pure-JVM lookup of a tab inside the swipeable primary tab strip ({@code -1} if overlay). */
    static int indexOfPrimaryTab(int tab) {
        for (int i = 0; i < PRIMARY_SWIPE_TABS.length; i++) {
            if (PRIMARY_SWIPE_TABS[i] == tab) return i;
        }
        return -1;
    }

    /**
     * Pure-JVM swipe navigation resolver across {@code 发现 (0) ↔ 直播 (1) ↔ 我的 (2)}.
     *
     * @param direction {@code +1} for swipe-left (next tab), {@code -1} for swipe-right (prev tab).
     * @return target tab constant, or {@code -1} if at boundary or on a non-swipeable overlay tab.
     */
    static int resolveSwipeTargetTab(int currentTab, int direction) {
        if (direction == 0) return -1;
        int idx = indexOfPrimaryTab(currentTab);
        if (idx < 0) return -1;
        int next = idx + (direction > 0 ? 1 : -1);
        if (next < 0 || next >= PRIMARY_SWIPE_TABS.length) return -1;
        return PRIMARY_SWIPE_TABS[next];
    }

    /**
     * Pure-JVM commit threshold for horizontal tab swipes (commits on crisp fling {@code >= 680
     * px/s} or deliberate drag {@code >= 22%} of viewport width).
     */
    static boolean shouldCommitTabSwipe(float dragDeltaX, float velocityX, int containerWidthPx) {
        float width = Math.max(1f, containerWidthPx);
        boolean sameDir =
                (dragDeltaX < 0f && velocityX <= 0f) || (dragDeltaX > 0f && velocityX >= 0f);
        if (sameDir && Math.abs(velocityX) >= 680f && Math.abs(dragDeltaX) >= width * 0.08f) {
            return true;
        }
        return Math.abs(dragDeltaX) >= width * 0.22f;
    }

    /** Descriptor for a single segment inside a unified frosted top-right action capsule. */
    static final class TopActionSpec {
        final String rootTag;
        final String labelTag;
        final String contentDesc;
        final int iconId;
        final String label;
        final boolean accentHighlight;
        final Runnable onClick;

        TopActionSpec(
                String rootTag,
                String labelTag,
                String contentDesc,
                int iconId,
                String label,
                boolean accentHighlight,
                Runnable onClick) {
            this.rootTag = rootTag;
            this.labelTag = labelTag;
            this.contentDesc = contentDesc;
            this.iconId = iconId;
            this.label = label == null ? "" : label;
            this.accentHighlight = accentHighlight;
            this.onClick = onClick;
        }
    }

    /** Handle allowing live polarity updates on a fused top-right action capsule without rebuild. */
    static final class UnifiedActionCapsule {
        final LinearLayout root;
        private final List<MobileIcons.IconView> icons = new ArrayList<>();
        private final List<TextView> labels = new ArrayList<>();
        private final List<Boolean> accentFlags = new ArrayList<>();
        private final List<View> dividers = new ArrayList<>();

        UnifiedActionCapsule(LinearLayout root) {
            this.root = root;
        }

        void applyPolarity(MainActivity a, boolean overDarkHero) {
            MobileTheme.Palette p = MobileTheme.of(a);
            root.setBackground(
                    new android.graphics.drawable.InsetDrawable(
                            MobileTheme.unifiedChromeBg(a, overDarkHero, 999f),
                            0,
                            a.dp(6),
                            0,
                            a.dp(6)));
            root.setPadding(a.dp(3), 0, a.dp(3), 0);
            UiCompat.setElevation(root, overDarkHero ? 0f : a.dp(p.isDark ? 4f : 2.5f));
            int baseInk = MobileTheme.unifiedChromeInk(p, overDarkHero);
            int divColor = MobileTheme.unifiedChromeDivider(p, overDarkHero);
            int accentInk =
                    overDarkHero ? 0xFF7DD3FC : MobileTheme.readableText(p.accent, p.bgCanvas);
            for (int i = 0; i < icons.size(); i++) {
                boolean acc = accentFlags.get(i);
                int ink = acc ? accentInk : baseInk;
                if (icons.get(i) != null) icons.get(i).setTint(ink);
                TextView lbl = labels.get(i);
                if (lbl != null) lbl.setTextColor(ink);
            }
            for (View d : dividers) {
                d.setBackgroundColor(divColor);
            }
        }
    }

    /**
     * Builds ONE fused unified frosted action capsule shared across Discover, Live, and Library —
     * identical material, rim stroke, typography, and monochrome discipline as the bottom Dynamic Pill.
     */
    static UnifiedActionCapsule buildUnifiedTopActionCapsule(
            MainActivity a, boolean overDarkHero, List<TopActionSpec> specs) {
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout capsule = a.row();
        capsule.setTag("unified-top-actions");
        capsule.setGravity(Gravity.CENTER_VERTICAL);
        capsule.setPadding(a.dp(3), 0, a.dp(3), 0);

        UnifiedActionCapsule holder = new UnifiedActionCapsule(capsule);
        int baseInk = MobileTheme.unifiedChromeInk(p, overDarkHero);
        int accentInk = overDarkHero ? 0xFF7DD3FC : MobileTheme.readableText(p.accent, p.bgCanvas);
        int divColor = MobileTheme.unifiedChromeDivider(p, overDarkHero);

        if (specs != null) {
            for (int i = 0; i < specs.size(); i++) {
                final TopActionSpec sp = specs.get(i);
                if (i > 0) {
                    View div = new View(a);
                    div.setBackgroundColor(divColor);
                    capsule.addView(
                            div,
                            new LinearLayout.LayoutParams(MobileTheme.hairlinePx(a), a.dp(14)));
                    holder.dividers.add(div);
                }
                LinearLayout seg = a.row();
                seg.setGravity(Gravity.CENTER);
                seg.setFocusable(true);
                boolean hasLabel = !sp.label.isEmpty();
                // Text-only actions already have a 48dp target. Use the spare width for tabs.
                int hPad = hasLabel ? a.dp(sp.iconId == 0 ? 2f : 8.5f) : a.dp(9.5f);
                seg.setPadding(hPad, 0, hPad, 0);
                if (sp.rootTag != null) seg.setTag(sp.rootTag);
                if (sp.contentDesc != null) seg.setContentDescription(sp.contentDesc);

                int ink = sp.accentHighlight ? accentInk : baseInk;
                float iconDp = hasLabel ? 12.5f : 14.5f;
                MobileIcons.IconView ic = null;
                if (sp.iconId != 0) {
                    ic = MobileIcons.create(a, sp.iconId, iconDp, ink);
                    ic.setStrokeWidthUnits(2.0f);
                    LinearLayout.LayoutParams icLp =
                            new LinearLayout.LayoutParams(a.dp(iconDp), a.dp(iconDp));
                    if (hasLabel) icLp.rightMargin = a.dp(3.5f);
                    seg.addView(ic, icLp);
                }
                holder.icons.add(ic);
                holder.accentFlags.add(sp.accentHighlight);

                TextView lbl = null;
                if (hasLabel) {
                    lbl = a.text(sp.label, 11.5f, ink);
                    if (sp.labelTag != null) lbl.setTag(sp.labelTag);
                    lbl.setTypeface(null, Typeface.BOLD);
                    lbl.setSingleLine(true);
                    lbl.setIncludeFontPadding(false);
                    lbl.setEllipsize(TextUtils.TruncateAt.END);
                    seg.addView(lbl, new LinearLayout.LayoutParams(-2, -2));
                }
                holder.labels.add(lbl);

                MobileMotion.bindPress(seg, 0.92f);
                seg.setOnClickListener(
                        v -> {
                            if (sp.onClick != null) sp.onClick.run();
                        });
                seg.setMinimumWidth(a.dp(48));
                capsule.addView(seg, new LinearLayout.LayoutParams(-2, a.dp(48)));
            }
        }
        holder.applyPolarity(a, overDarkHero);
        return holder;
    }

    /**
     * Borderless hidden-trigger Brand Wordmark ({@code brand_horizontal_for_dark} / {@code
     * brand_horizontal_for_light}) aligned on the top-right — visually identical to the original
     * floating Marco Movie editorial logo (zero pill box, zero border, zero arrow), opening the
     * consolidated Source / Multi-Depot / Netdisk &amp; Config sheet on tap.
     */
    static final class BrandHubPill {
        final FrameLayout root;
        final ImageView wordmark;

        BrandHubPill(FrameLayout root, ImageView wordmark) {
            this.root = root;
            this.wordmark = wordmark;
        }

        void applyPolarity(MainActivity a, boolean overDarkHero) {
            MobileTheme.Palette p = MobileTheme.of(a);
            boolean useLightArtwork = overDarkHero || p.isDark;
            wordmark.setImageResource(
                    useLightArtwork
                            ? R.drawable.brand_horizontal_for_dark
                            : R.drawable.brand_horizontal_for_light);
        }
    }

    static BrandHubPill buildBrandHubPill(
            MainActivity a, boolean overDarkHero, Runnable onTap, Runnable onLongPress) {
        FrameLayout trigger =
                new FrameLayout(a) {
                    @Override
                    protected void onMeasure(int w, int h) {
                        // Leave room for the three tabs even when a tablet is in a narrow split.
                        if (MeasureSpec.getMode(w) == MeasureSpec.AT_MOST) {
                            int room = MeasureSpec.getSize(w);
                            int limit =
                                    Math.max(a.dp(48), room - PRIMARY_SWIPE_TABS.length * a.dp(48));
                            w =
                                    MeasureSpec.makeMeasureSpec(
                                            Math.min(room, limit), MeasureSpec.AT_MOST);
                        }
                        super.onMeasure(w, h);
                    }
                };
        trigger.setTag("home-brand-hub-pill");
        trigger.setContentDescription("Marco Movie 源站与配置");
        trigger.setBackground(null);
        UiCompat.setElevation(trigger, 0f);
        trigger.setPadding(a.dp(8), a.dp(4), 0, a.dp(4));

        boolean large = MobileRootShell.isTabletOrFoldable(a);
        ImageView wordmark = new ImageView(a);
        wordmark.setTag("home-brand");
        wordmark.setScaleType(ImageView.ScaleType.FIT_END);
        wordmark.setAdjustViewBounds(true);
        wordmark.setMaxWidth(a.dp(large ? 168 : 138));
        wordmark.setBackground(null);
        UiCompat.setElevation(wordmark, 0f);
        trigger.addView(
                wordmark,
                new FrameLayout.LayoutParams(
                        -2, a.dp(large ? 30 : 26), Gravity.CENTER_VERTICAL | Gravity.RIGHT));

        MobileMotion.bindPress(trigger, 0.96f);
        trigger.setOnClickListener(
                v -> {
                    if (onTap != null) onTap.run();
                });
        if (onLongPress != null) {
            trigger.setOnLongClickListener(
                    v -> {
                        onLongPress.run();
                        return true;
                    });
        }
        BrandHubPill holder = new BrandHubPill(trigger, wordmark);
        holder.applyPolarity(a, overDarkHero);
        return holder;
    }

    /**
     * Always-pinned Editorial Top Bar owning left module switcher ({@code 发现 · 直播 · 我的}) and
     * right unified frosted brand/action capsule — strictly fixed at {@code y = 0} with seamless
     * zero-divider canvas integration at rest and gentle feathered gradient while scrolling.
     */
    static final class PersistentTopBarView extends LinearLayout {
        interface TabSelectListener {
            void onTabSelected(int tab);
        }

        private final MainActivity a;
        private final TabSelectListener listener;
        private final MobilePostureLayout.AdaptiveShellSpec adaptive;
        private final LinearLayout headerRow;
        private final TabStripTrack tabStrip;
        private final TextView[] tabLabels = new TextView[PRIMARY_SWIPE_TABS.length];
        private final FrameLayout rightActionsHost;
        private UnifiedActionCapsule currentCapsule;
        private BrandHubPill currentBrandHub;
        private int activeTab = MobileRootShell.TAB_HOME;
        private boolean overDarkHero = false;
        private boolean contentScrolled = false;
        private int topInsetPx;

        PersistentTopBarView(
                MainActivity activity,
                MobilePostureLayout.AdaptiveShellSpec adaptive,
                TabSelectListener listener) {
            super(activity);
            this.a = activity;
            this.adaptive = adaptive;
            this.listener = listener;
            this.topInsetPx = Math.max(0, activity.statusBarHeight());
            setOrientation(VERTICAL);
            setTag("mobile-persistent-top-bar");
            setClickable(false);

            headerRow = a.row();
            headerRow.setBaselineAligned(false);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            int padH = a.dp(adaptive.horizontalPaddingDp);
            headerRow.setPadding(padH, topInsetPx, padH, a.dp(4));

            tabStrip = new TabStripTrack(a);
            tabStrip.setGravity(Gravity.CENTER_VERTICAL);
            boolean large = adaptive.widthDp >= 600f;
            for (int i = 0; i < PRIMARY_SWIPE_TABS.length; i++) {
                final int tabId = PRIMARY_SWIPE_TABS[i];
                TextView tv = a.text(PRIMARY_TAB_LABELS[i], large ? 16.5f : 15f, Color.WHITE);
                tv.setTag("mobile-nav:" + tabId);
                tv.setMinimumHeight(a.dp(48));
                tv.setIncludeFontPadding(false);
                tv.setSingleLine(true);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(0, a.dp(6), 0, a.dp(8));
                MobileMotion.bindPress(tv, 0.92f);
                tv.setOnClickListener(
                        v -> {
                            if (this.listener != null) this.listener.onTabSelected(tabId);
                        });
                tabLabels[i] = tv;
                tabStrip.addView(tv, new LinearLayout.LayoutParams(-2, -2));
            }
            // Measure the right actions first. The tab strip uses the remaining space
            // and keeps its start alignment even at large font scales in split screen.
            headerRow.addView(tabStrip, new LinearLayout.LayoutParams(0, -2, 1f));

            rightActionsHost = new FrameLayout(a);
            headerRow.addView(rightActionsHost, new LinearLayout.LayoutParams(-2, -2));

            addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

            applyStyle(false, false);
        }

        void updateTopInset(int insetTopPx) {
            int safe = Math.max(0, insetTopPx);
            if (safe == topInsetPx) return;
            topInsetPx = safe;
            int padH = a.dp(adaptive.horizontalPaddingDp);
            headerRow.setPadding(padH, topInsetPx, padH, a.dp(4));
        }

        int getBarHeightPx() {
            int h = getHeight();
            if (h > 0) return Math.max(1, h - a.dp(4));
            return Math.max(a.statusBarHeight(), topInsetPx) + a.dp(adaptive.topBarHeightDp);
        }

        void setActiveTab(int tab, boolean animate) {
            this.activeTab = tab;
            int primaryIdx = indexOfPrimaryTab(tab);
            boolean visible = primaryIdx >= 0;
            setVisibility(visible ? View.VISIBLE : View.GONE);
            if (!visible) return;
            this.contentScrolled = false;
            tabStrip.setActiveIndex(primaryIdx, animate);
            applyStyle(overDarkHero, contentScrolled);
        }

        void setRightActions(List<TopActionSpec> specs) {
            rightActionsHost.removeAllViews();
            currentCapsule = null;
            currentBrandHub = null;
            if (specs == null || specs.isEmpty()) return;
            currentCapsule = buildUnifiedTopActionCapsule(a, overDarkHero, specs);
            rightActionsHost.addView(
                    currentCapsule.root,
                    new FrameLayout.LayoutParams(
                            -2, a.dp(48), Gravity.CENTER_VERTICAL | Gravity.RIGHT));
        }

        void setRightBrandHub(Runnable onTap, Runnable onLongPress) {
            rightActionsHost.removeAllViews();
            currentCapsule = null;
            currentBrandHub = buildBrandHubPill(a, overDarkHero, onTap, onLongPress);
            rightActionsHost.addView(
                    currentBrandHub.root,
                    new FrameLayout.LayoutParams(
                            -2, a.dp(36), Gravity.CENTER_VERTICAL | Gravity.RIGHT));
        }

        void setOverHero(boolean overHero) {
            if (this.overDarkHero == overHero) return;
            this.overDarkHero = overHero;
            applyStyle(overHero, contentScrolled);
        }

        void setScrolled(boolean scrolled) {
            if (this.contentScrolled == scrolled) return;
            this.contentScrolled = scrolled;
            applyStyle(overDarkHero, scrolled);
        }

        void setSwipeIndicatorProgress(float fractionalIndex) {
            tabStrip.setSwipeProgress(fractionalIndex);
        }

        private void applyStyle(boolean overHero, boolean scrolled) {
            MobileTheme.Palette p = MobileTheme.of(a);
            setBackground(MobileTheme.unifiedTopBarBackdropBg(a, overHero, scrolled));

            int activeInk = overHero ? Color.WHITE : p.textPrimary;
            int inactiveInk = overHero ? 0xA8FFFFFF : p.textSecondary;
            int barColor = overHero ? Color.WHITE : p.accent;
            boolean large = adaptive.widthDp >= 600f;
            int activeIdx = indexOfPrimaryTab(activeTab);

            for (int i = 0; i < tabLabels.length; i++) {
                boolean sel = (i == activeIdx);
                TextView tv = tabLabels[i];
                tv.setSelected(sel);
                tv.setTextColor(sel ? activeInk : inactiveInk);
                tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                tv.setTextSize(sel ? (large ? 18.5f : 17.5f) : (large ? 15f : 14f));
                tabStrip.labelSizes[i] = tv.getTextSize();
                tabStrip.labelWidths[i] = tv.getPaint().measureText(PRIMARY_TAB_LABELS[i]);
            }
            tabStrip.setIndicatorColor(barColor);
            if (currentCapsule != null) {
                currentCapsule.applyPolarity(a, overHero);
            }
            if (currentBrandHub != null) {
                currentBrandHub.applyPolarity(a, overHero);
            }
        }
    }

    // Include the spacing in the hit area. Equal cells keep the indicator and
    // adjacent targets stable as the selected label changes weight and size.
    static int tabCellWidth(int available, int target, int spacing, float[] widths) {
        int natural = target;
        for (float width : widths) natural = Math.max(natural, (int) Math.ceil(width) + spacing);
        return Math.min(natural, available / widths.length);
    }

    /** Smooth spring-gliding underline track beneath the persistent Editorial module tabs. */
    private static final class TabStripTrack extends LinearLayout {
        private final MainActivity a;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF barRect = new RectF();
        private final float[] labelSizes = new float[PRIMARY_TAB_LABELS.length];
        private final float[] labelWidths = new float[PRIMARY_TAB_LABELS.length];
        private final MotionSpring centerSpring;
        private MotionLoop.Step step;
        private int activeIdx = 0;
        private boolean laidOut = false;

        TabStripTrack(MainActivity activity) {
            super(activity);
            this.a = activity;
            setOrientation(HORIZONTAL);
            setWillNotDraw(false);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            centerSpring = new MotionSpring(0f, 22f, 0.5f);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int available =
                    MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                            ? Integer.MAX_VALUE
                            : MeasureSpec.getSize(widthSpec);
            int cell = tabCellWidth(available, a.dp(48), a.dp(12), labelWidths);
            int textRoom = Math.max(1, cell - a.dp(4) - 1);
            for (int i = 0; i < getChildCount(); i++) {
                TextView label = (TextView) getChildAt(i);
                label.getLayoutParams().width = cell;
                float size = labelSizes[i] * Math.min(1f, textRoom / Math.max(1f, labelWidths[i]));
                if (size > 0 && Math.abs(label.getTextSize() - size) > 0.1f) {
                    label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size);
                }
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        void setIndicatorColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        void setActiveIndex(int index, boolean animate) {
            this.activeIdx = Math.max(0, Math.min(Math.max(0, getChildCount() - 1), index));
            if (!laidOut) {
                invalidate();
                return;
            }
            updateTarget(animate && !MobileMotion.isReduced(a));
        }

        void setSwipeProgress(float fractionalIndex) {
            int count = getChildCount();
            if (!laidOut || count == 0) return;
            float clamped = Math.max(0f, Math.min(count - 1, fractionalIndex));
            int i0 = (int) Math.floor(clamped);
            int i1 = Math.min(count - 1, i0 + 1);
            float f = clamped - i0;
            View c0 = getChildAt(i0);
            View c1 = getChildAt(i1);
            float x0 = c0.getLeft() + c0.getWidth() * 0.5f;
            float x1 = c1.getLeft() + c1.getWidth() * 0.5f;
            if (step != null) {
                MotionLoop.remove(step);
                step = null;
            }
            centerSpring.snap(x0 + (x1 - x0) * f);
            invalidate();
        }

        private void updateTarget(boolean animate) {
            if (activeIdx < 0 || activeIdx >= getChildCount()) return;
            View child = getChildAt(activeIdx);
            float cx = child.getLeft() + child.getWidth() * 0.5f;
            if (!animate) {
                if (step != null) {
                    MotionLoop.remove(step);
                    step = null;
                }
                centerSpring.snap(cx);
                invalidate();
                return;
            }
            centerSpring.target(cx);
            if (step == null) {
                step =
                        dt -> {
                            if (!UiCompat.isAttached(this)) {
                                step = null;
                                return false;
                            }
                            boolean moving = centerSpring.step(dt);
                            invalidate();
                            if (!moving) step = null;
                            return moving;
                        };
            }
            MotionLoop.add(step);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            boolean first = !laidOut;
            laidOut = true;
            if (first || changed) {
                updateTarget(false);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (!laidOut || getChildCount() == 0) return;
            float halfW = a.dp(9f);
            float barH = a.dp(2.5f);
            float bottom = getHeight() - a.dp(1.5f);
            barRect.set(
                    centerSpring.value - halfW, bottom - barH, centerSpring.value + halfW, bottom);
            canvas.drawRoundRect(barRect, barH * 0.5f, barH * 0.5f, paint);
        }

        @Override
        protected void onDetachedFromWindow() {
            if (step != null) {
                MotionLoop.remove(step);
                step = null;
            }
            super.onDetachedFromWindow();
        }
    }

    /**
     * 120fps persistent 3-page ViewPager host wrapping primary tabs ({@code 发现 ↔ 直播 ↔ 我的}):
     *
     * <ul>
     *   <li>Keeps all 3 primary page {@link FrameLayout} slots alive so swiping NEVER destroys or
     *       rebuilds pages synchronously on the main thread.
     *   <li>Tracks the user's finger 1:1 with both outgoing and adjacent pages sliding side-by-side,
     *       then glides cleanly to rest via {@link MotionLoop}.
     *   <li>Strictly excludes the Home immersive Hero billboard, inner horizontal strips, and
     *       Android system edge-back zones.
     * </ul>
     */
    static final class HorizontalTabSwipeContainer extends FrameLayout {
        interface HeroExclusionCheck {
            boolean isInsideHero(float rawX, float rawY);
        }

        interface PagerCallbacks {
            void ensurePrimaryPageReady(int primaryIdx);

            void onSwipeProgress(float fractionalIdx);

            void onPrimaryPageCommitted(int targetTab, boolean fromSwipe);

            void onSlideSettled(int activeTab);
        }

        private final MainActivity a;
        private final int touchSlop;
        private final int edgeGuardPx;
        private final HeroExclusionCheck heroCheck;
        private final PagerCallbacks callbacks;
        private final FrameLayout[] pageHosts = new FrameLayout[PRIMARY_SWIPE_TABS.length];
        private int currentPrimaryIdx = 0;
        private int neighborPrimaryIdx = -1;
        private int swipeSign =
                0; // +1 = swiping left toward next tab, -1 = swiping right toward prev
        private float downRawX;
        private float downRawY;
        private float dragStartRawX;
        private float currentOffsetPx;
        private boolean blockedForGesture;
        private boolean dragging;
        private VelocityTracker tracker;
        private MotionLoop.Step settleStep;

        HorizontalTabSwipeContainer(
                MainActivity activity, HeroExclusionCheck heroCheck, PagerCallbacks callbacks) {
            super(activity);
            this.a = activity;
            this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
            this.edgeGuardPx = activity.dp(22);
            this.heroCheck = heroCheck;
            this.callbacks = callbacks;
            for (int i = 0; i < pageHosts.length; i++) {
                FrameLayout slot = new FrameLayout(activity);
                slot.setTag("primary-tab-slot:" + PRIMARY_SWIPE_TABS[i]);
                slot.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
                pageHosts[i] = slot;
                addView(slot, new FrameLayout.LayoutParams(-1, -1));
            }
        }

        FrameLayout getPageHost(int primaryIdx) {
            if (primaryIdx < 0 || primaryIdx >= pageHosts.length) return pageHosts[0];
            return pageHosts[primaryIdx];
        }

        private void stopSettleAnim() {
            if (settleStep != null) {
                MotionLoop.remove(settleStep);
                settleStep = null;
            }
        }

        void snapToPrimaryIndex(int targetIdx) {
            int safe = Math.max(0, Math.min(pageHosts.length - 1, targetIdx));
            stopSettleAnim();
            currentPrimaryIdx = safe;
            neighborPrimaryIdx = -1;
            swipeSign = 0;
            currentOffsetPx = 0f;
            for (int i = 0; i < pageHosts.length; i++) {
                View slot = pageHosts[i];
                slot.setTranslationX(0f);
                slot.setAlpha(1f);
                slot.setVisibility(i == safe ? View.VISIBLE : View.GONE);
            }
        }

        void animateToPrimaryIndex(final int targetIdx) {
            final int safe = Math.max(0, Math.min(pageHosts.length - 1, targetIdx));
            if (safe == currentPrimaryIdx) {
                snapToPrimaryIndex(safe);
                if (callbacks != null) callbacks.onSlideSettled(PRIMARY_SWIPE_TABS[safe]);
                return;
            }
            int w = Math.max(1, getWidth());
            if (MobileMotion.isReduced(a) || !UiCompat.isAttached(this) || w <= 1) {
                snapToPrimaryIndex(safe);
                if (callbacks != null) callbacks.onSlideSettled(PRIMARY_SWIPE_TABS[safe]);
                return;
            }
            stopSettleAnim();
            final int fromIdx = currentPrimaryIdx;
            final int dir = safe > fromIdx ? 1 : -1;
            final View outView = pageHosts[fromIdx];
            final View inView = pageHosts[safe];
            for (int i = 0; i < pageHosts.length; i++) {
                if (i != fromIdx && i != safe) {
                    pageHosts[i].setVisibility(View.GONE);
                    pageHosts[i].setTranslationX(0f);
                }
            }
            outView.setVisibility(View.VISIBLE);
            inView.setVisibility(View.VISIBLE);
            outView.setTranslationX(0f);
            inView.setTranslationX(dir * w);
            currentPrimaryIdx = safe;

            final float[] elapsed = {0f};
            final float durationSec = 0.22f;
            settleStep =
                    dt -> {
                        if (!UiCompat.isAttached(this)) {
                            settleStep = null;
                            return false;
                        }
                        elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                        float t = Math.min(1f, elapsed[0] / durationSec);
                        float inv = 1f - t;
                        float ease = 1f - inv * inv * inv;
                        float travel = dir * w * ease;
                        outView.setTranslationX(-travel);
                        inView.setTranslationX(dir * w - travel);
                        if (t >= 1f) {
                            settleStep = null;
                            snapToPrimaryIndex(safe);
                            if (callbacks != null) {
                                callbacks.onSlideSettled(PRIMARY_SWIPE_TABS[safe]);
                            }
                            return false;
                        }
                        return true;
                    };
            MotionLoop.add(settleStep);
        }

        private void recycleTracker() {
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }

        private boolean canDescendantScrollHorizontally(
                View v, int direction, float rawX, float rawY) {
            if (v == null || v.getVisibility() != View.VISIBLE) return false;
            int[] loc = new int[2];
            v.getLocationOnScreen(loc);
            if (rawX < loc[0]
                    || rawX > loc[0] + v.getWidth()
                    || rawY < loc[1]
                    || rawY > loc[1] + v.getHeight()) {
                return false;
            }
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                    if (canDescendantScrollHorizontally(vg.getChildAt(i), direction, rawX, rawY)) {
                        return true;
                    }
                }
            }
            if (v instanceof MobileHomePage.HeroPagerView) {
                return true;
            }
            if (v instanceof HorizontalScrollView) {
                return v.canScrollHorizontally(direction);
            }
            return v != this && v.canScrollHorizontally(direction);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int curPrimary = indexOfPrimaryTab(MobileRootShell.activeTab);
            if (curPrimary < 0) {
                return false;
            }
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                dragging = false;
                recycleTracker();
                int rootW = Math.max(getWidth(), a.windowWidth());
                boolean nearEdge = downRawX < edgeGuardPx || downRawX > (rootW - edgeGuardPx);
                boolean inHero =
                        MobileRootShell.activeTab == MobileRootShell.TAB_HOME
                                && heroCheck != null
                                && heroCheck.isInsideHero(downRawX, downRawY);
                blockedForGesture = nearEdge || inHero;
                if (!blockedForGesture) {
                    tracker = VelocityTracker.obtain();
                    tracker.addMovement(ev);
                }
                return false;
            }
            if (blockedForGesture) return false;

            if (act == MotionEvent.ACTION_MOVE) {
                if (tracker != null) tracker.addMovement(ev);
                float dx = ev.getRawX() - downRawX;
                float dy = ev.getRawY() - downRawY;
                if (Math.abs(dy) > touchSlop * 1.4f && Math.abs(dy) > Math.abs(dx)) {
                    blockedForGesture = true;
                    return false;
                }
                if (Math.abs(dx) > touchSlop * 1.15f && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                    int dir = dx < 0f ? 1 : -1;
                    int nextIdx = curPrimary + dir;
                    if (nextIdx < 0 || nextIdx >= pageHosts.length) {
                        blockedForGesture = true;
                        return false;
                    }
                    if (canDescendantScrollHorizontally(this, dir, downRawX, downRawY)) {
                        blockedForGesture = true;
                        return false;
                    }
                    stopSettleAnim();
                    currentPrimaryIdx = curPrimary;
                    neighborPrimaryIdx = nextIdx;
                    swipeSign = dir;
                    dragStartRawX = ev.getRawX();
                    currentOffsetPx = 0f;
                    if (callbacks != null) {
                        callbacks.ensurePrimaryPageReady(nextIdx);
                    }
                    int w = Math.max(1, getWidth());
                    for (int i = 0; i < pageHosts.length; i++) {
                        if (i == curPrimary) {
                            pageHosts[i].setVisibility(View.VISIBLE);
                            pageHosts[i].setTranslationX(0f);
                        } else if (i == nextIdx) {
                            pageHosts[i].setVisibility(View.VISIBLE);
                            pageHosts[i].setTranslationX(dir * w);
                        } else {
                            pageHosts[i].setVisibility(View.GONE);
                        }
                    }
                    dragging = true;
                    return true;
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                blockedForGesture = false;
                recycleTracker();
            }
            return false;
        }

        private void applyLiveSlide(float offsetPx) {
            int w = Math.max(1, getWidth());
            float clamped;
            if (swipeSign > 0) {
                clamped = Math.max(-w, Math.min(0f, offsetPx));
            } else {
                clamped = Math.max(0f, Math.min(w, offsetPx));
            }
            currentOffsetPx = clamped;
            pageHosts[currentPrimaryIdx].setTranslationX(clamped);
            if (neighborPrimaryIdx >= 0 && neighborPrimaryIdx < pageHosts.length) {
                pageHosts[neighborPrimaryIdx].setTranslationX(clamped + swipeSign * w);
            }
            if (callbacks != null) {
                callbacks.onSwipeProgress(currentPrimaryIdx + (-clamped / w));
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!dragging) return super.onTouchEvent(ev);
            int act = ev.getActionMasked();
            if (tracker == null) tracker = VelocityTracker.obtain();
            tracker.addMovement(ev);

            if (act == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - dragStartRawX;
                // Allow reversing drag direction dynamically across the 0 boundary
                if (swipeSign > 0 && dx > 0f && currentPrimaryIdx > 0) {
                    int prevN = neighborPrimaryIdx;
                    if (prevN >= 0) pageHosts[prevN].setVisibility(View.GONE);
                    swipeSign = -1;
                    neighborPrimaryIdx = currentPrimaryIdx - 1;
                    if (callbacks != null) callbacks.ensurePrimaryPageReady(neighborPrimaryIdx);
                    pageHosts[neighborPrimaryIdx].setVisibility(View.VISIBLE);
                } else if (swipeSign < 0 && dx < 0f && currentPrimaryIdx + 1 < pageHosts.length) {
                    int prevN = neighborPrimaryIdx;
                    if (prevN >= 0) pageHosts[prevN].setVisibility(View.GONE);
                    swipeSign = 1;
                    neighborPrimaryIdx = currentPrimaryIdx + 1;
                    if (callbacks != null) callbacks.ensurePrimaryPageReady(neighborPrimaryIdx);
                    pageHosts[neighborPrimaryIdx].setVisibility(View.VISIBLE);
                }
                applyLiveSlide(dx);
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                float dx = ev.getRawX() - dragStartRawX;
                tracker.computeCurrentVelocity(1000, 7500f);
                float vx = tracker.getXVelocity();
                recycleTracker();
                dragging = false;

                int w = Math.max(1, getWidth());
                final int fromIdx = currentPrimaryIdx;
                final int toIdx = neighborPrimaryIdx;
                final int dir = swipeSign;
                boolean sameSide = (dir > 0 && dx < 0f) || (dir < 0 && dx > 0f);
                final boolean commit =
                        act == MotionEvent.ACTION_UP
                                && sameSide
                                && toIdx >= 0
                                && toIdx < pageHosts.length
                                && shouldCommitTabSwipe(dx, vx, w);
                final float startOff = currentOffsetPx;
                final float endOff = commit ? (-dir * w) : 0f;
                final int finalIdx = commit ? toIdx : fromIdx;

                if (commit) {
                    currentPrimaryIdx = toIdx;
                    if (callbacks != null) {
                        callbacks.onPrimaryPageCommitted(PRIMARY_SWIPE_TABS[toIdx], true);
                    }
                }

                if (MobileMotion.isReduced(a) || !UiCompat.isAttached(this)) {
                    snapToPrimaryIndex(finalIdx);
                    if (callbacks != null) {
                        callbacks.onSwipeProgress(finalIdx);
                        if (commit) callbacks.onSlideSettled(PRIMARY_SWIPE_TABS[finalIdx]);
                    }
                    return true;
                }

                stopSettleAnim();
                final float remainFrac = Math.min(1f, Math.abs(endOff - startOff) / w);
                final float durationSec =
                        Math.max(0.11f, (commit ? 0.22f : 0.17f) * (0.45f + 0.55f * remainFrac));
                final float[] elapsed = {0f};
                settleStep =
                        dt -> {
                            if (!UiCompat.isAttached(this)) {
                                settleStep = null;
                                return false;
                            }
                            elapsed[0] += Math.min(0.032f, Math.max(0.004f, dt));
                            float t = Math.min(1f, elapsed[0] / durationSec);
                            float inv = 1f - t;
                            float ease = 1f - inv * inv * inv;
                            float off = startOff + (endOff - startOff) * ease;
                            pageHosts[fromIdx].setTranslationX(off);
                            if (toIdx >= 0 && toIdx < pageHosts.length) {
                                pageHosts[toIdx].setTranslationX(off + dir * w);
                            }
                            if (callbacks != null) {
                                callbacks.onSwipeProgress(fromIdx + (-off / w));
                            }
                            if (t >= 1f) {
                                settleStep = null;
                                snapToPrimaryIndex(finalIdx);
                                if (callbacks != null) {
                                    callbacks.onSwipeProgress(finalIdx);
                                    if (commit) {
                                        callbacks.onSlideSettled(PRIMARY_SWIPE_TABS[finalIdx]);
                                    }
                                }
                                return false;
                            }
                            return true;
                        };
                MotionLoop.add(settleStep);
                return true;
            }
            return true;
        }

        @Override
        protected void onDetachedFromWindow() {
            stopSettleAnim();
            recycleTracker();
            super.onDetachedFromWindow();
        }
    }
}
