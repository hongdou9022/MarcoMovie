package com.cloud.movie;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Each column is an episode (or a placeholder). Source actions cannot occupy a sixth cell. */
final class WatchEpisodeRow extends LinearLayout {
    private final int columns;

    WatchEpisodeRow(Context context, int columns) {
        super(context);
        this.columns = columns;
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
    }

    static void wrapLabel(TextView view, int padding, int height) {
        view.setSingleLine(false);
        view.setMaxLines(3);
        view.setMinimumHeight(height);
        view.setPadding(padding, padding, padding, padding);
    }

    @Override
    public void addView(View child, int index, ViewGroup.LayoutParams params) {
        if (getChildCount() >= columns) return;
        super.addView(child, index, params);
    }
}
