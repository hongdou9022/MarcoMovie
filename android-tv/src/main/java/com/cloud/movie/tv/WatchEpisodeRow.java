package com.cloud.movie.tv;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/** Each column is an episode (or a placeholder). Source actions cannot occupy a sixth cell. */
final class WatchEpisodeRow extends LinearLayout {
    private final int columns;

    WatchEpisodeRow(Context context, int columns) {
        super(context);
        this.columns = columns;
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
    }

    @Override
    public void addView(View child, int index, ViewGroup.LayoutParams params) {
        if (getChildCount() >= columns) return;
        super.addView(child, index, params);
    }
}
