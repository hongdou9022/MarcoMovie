package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextClock;
import android.widget.TextView;
import java.util.List;

/** Playback surface while a listing is resolving. No artwork or separate history entry. */
final class TvWatchStage extends TvDetailHost.SourceView {
    private final MainActivity a;
    private final String title;
    private final TvDetailHost.Valid valid;
    private final Runnable cancel;
    private TextView source, status, detail;
    private ProgressBar busy;
    private Button selectButton;
    private boolean failed;
    Runnable retry, search, select;

    TvWatchStage(MainActivity a, String title, TvDetailHost.Valid valid, Runnable cancel) {
        this.a = a;
        this.title = title;
        this.valid = valid;
        this.cancel = cancel;
    }

    void attach(long started, boolean playable) {
        MainActivity.Screen owner = a.current;
        owner.watchStage = this;
        FrameLayout stage = new FrameLayout(a);
        stage.setBackgroundColor(0xff07090c);
        stage.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {}

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (owner.watchStage == TvWatchStage.this) owner.watchStage = null;
                        cancel.run();
                    }
                });
        LinearLayout head = a.vertical();
        head.setPadding(a.dp(42), a.dp(28), a.dp(140), 0);
        TextView name = a.text(title, 25, 0xffffffff);
        name.setTypeface(null, Typeface.BOLD);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(name);
        source = a.text("", 15, 0xffbfc2c9);
        source.setSingleLine(true);
        source.setPadding(0, a.dp(4), 0, 0);
        head.addView(source);
        stage.addView(head, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        TextClock time = new TextClock(a);
        time.setFormat12Hour("HH:mm");
        time.setFormat24Hour("HH:mm");
        time.setTextSize(19);
        time.setTextColor(0xffefefef);
        time.setPadding(0, a.dp(31), a.dp(42), 0);
        stage.addView(time, new FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT | Gravity.TOP));

        LinearLayout center = a.vertical();
        center.setGravity(Gravity.CENTER);
        busy = new ProgressBar(a);
        busy.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xfff2f4ff));
        center.addView(busy, new LinearLayout.LayoutParams(a.dp(36), a.dp(36)));
        status = a.text("正在准备播放…", 18, 0xffffffff);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, a.dp(14), 0, 0);
        center.addView(status);
        detail = a.text("", 14, 0xffa6aab4);
        detail.setGravity(Gravity.CENTER);
        detail.setPadding(0, a.dp(6), 0, a.dp(16));
        center.addView(detail);
        LinearLayout actions = new LinearLayout(a);
        actions.setGravity(Gravity.CENTER);
        selectButton = a.button("选集", "watch-select", () -> run(select));
        selectButton.setVisibility(View.GONE);
        actions.addView(selectButton);
        Button reload = a.button("重试", "watch-retry", () -> run(retry));
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-2, -2);
        spacing.setMargins(a.dp(12), 0, a.dp(12), 0);
        actions.addView(reload, spacing);
        actions.addView(a.button("切换线路", "watch-search", () -> run(search)));
        center.addView(actions, new LinearLayout.LayoutParams(-2, -2));
        stage.addView(center, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        a.root.removeAllViews();
        a.root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        TvEpisodeFirstPaint.attach(stage, started, playable);
        reload.post(
                () -> {
                    if (valid.get() && selectButton.getVisibility() != View.VISIBLE)
                        reload.requestFocus();
                });
    }

    private void run(Runnable task) {
        if (task != null && valid.get()) task.run();
    }

    void offerEpisodes() {
        selectButton.setVisibility(View.VISIBLE);
        selectButton.requestFocus();
    }

    void showSource(String site, String episode) {
        String label = site == null ? "" : site;
        source.setText(episode == null || episode.isEmpty() ? label : label + "   ·   " + episode);
    }

    @Override
    int getActiveInlineLineIndex() {
        return 0;
    }

    @Override
    void setPreSearchStatus(String message) {
        if (!failed) detail.setText(message);
    }

    @Override
    void setLoadingStatus(String message) {
        if (!failed) status.setText(message);
    }

    @Override
    void setSourceLoading(String message) {
        failed = false;
        busy.setVisibility(View.VISIBLE);
        status.setText(message);
    }

    @Override
    void setSourceFailure(String message) {
        failed = true;
        busy.setVisibility(View.INVISIBLE);
        status.setText(message);
        detail.setText("");
    }

    @Override
    void updateSourceCandidates(List<TvDetailHost.SourceCandidate> candidates) {
        if (!failed && candidates != null && !candidates.isEmpty()) {
            detail.setText("已找到 " + candidates.size() + " 个候选片源");
        }
    }

    @Override
    void bindResolvedVideo(
            Cms.Site site,
            Cms.Video video,
            WatchHistory.Entry bookmark,
            boolean favorite,
            String playLabel,
            String episodes,
            String file,
            String history) {
        showSource(site == null ? "" : site.name, "");
    }
}
