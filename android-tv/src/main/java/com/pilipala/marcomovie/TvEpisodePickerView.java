package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Scrollable per-episode card grid with a bounded height in the TV selection dialog. */
final class TvEpisodePickerView extends LinearLayout {
    static final class Grid extends LinearLayout {
        Grid(MainActivity host) {
            super(host);
            setOrientation(VERTICAL);
        }
    }

    final Grid grid;
    private final MainActivity host;

    TvEpisodePickerView(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        setClipChildren(true);
        setClipToPadding(true);
        final FrameLayout viewportClip =
                new FrameLayout(host) {
                    @Override
                    protected void dispatchDraw(Canvas c) {
                        int save = c.save();
                        c.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(c);
                        c.restoreToCount(save);
                    }
                };
        viewportClip.setTag("scroll-viewport-clip");
        viewportClip.setClipChildren(true);
        viewportClip.setClipToPadding(true);
        TvScrollView scroller = new TvScrollView(host);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setOverScrollMode(OVER_SCROLL_NEVER);
        scroller.setVerticalFadingEdgeEnabled(true);
        scroller.setFadingEdgeLength(host.dp(16));
        scroller.setClipChildren(true);
        scroller.setClipToPadding(true);
        grid = new Grid(host);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(host.dp(4), host.dp(6), host.dp(4), host.dp(8));
        scroller.addView(grid, new ScrollView.LayoutParams(-1, -2));
        viewportClip.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        addView(viewportClip, new LayoutParams(-1, 0, 1f));
    }

    /** AppDialog applies its own window bounds and insets before this grid receives a width. */
    void whenGridMeasured(Runnable action) {
        if (grid.getWidth() > 0) {
            action.run();
            return;
        }
        grid.addOnLayoutChangeListener(
                new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(
                            View v,
                            int left,
                            int top,
                            int right,
                            int bottom,
                            int oldLeft,
                            int oldTop,
                            int oldRight,
                            int oldBottom) {
                        if (right <= left) return;
                        v.removeOnLayoutChangeListener(this);
                        v.post(
                                () -> {
                                    if (v.isAttachedToWindow()) action.run();
                                });
                    }
                });
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int wanted = Math.max(host.dp(140), host.windowHeight() - host.dp(180));
        int height = resolveSize(wanted, heightSpec);
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    View firstEpisodeButton(ViewGroup parent) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View item = parent.getChildAt(i);
            Object tag = item.getTag();
            if (item instanceof TvEpisodeFocusCard
                    && tag instanceof String
                    && ((String) tag).startsWith("episode:")) {
                return item;
            }
            if (item instanceof ViewGroup) {
                View found = firstEpisodeButton((ViewGroup) item);
                if (found != null) return found;
            }
        }
        return null;
    }
}
