package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Numeric tuning chip shared by the guide and playback overlays. */
final class TvLiveNumberInput extends LinearLayout {
    interface Tune {
        void select(LiveSession session, int index);
    }

    interface VisibilityListener {
        void changed(boolean visible);
    }

    private static final long TIMEOUT_MS = 1500;
    private final MainActivity a;
    private final Tune tune;
    private final TextView digits;
    private final TextView resolved;
    private final TvLiveInputPolicy.Digits entry = new TvLiveInputPolicy.Digits();
    private final Runnable commit = this::commit;
    private final Runnable hide = this::clear;
    private LiveSession session;
    private LiveCatalog.Channel candidate;
    private VisibilityListener onVisibility;

    TvLiveNumberInput(MainActivity a, Tune tune) {
        super(a);
        this.a = a;
        this.tune = tune;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(12));
        setBackground(
                new TvLiveLiquidGlass(a, a.dp(20), TvLiveStyle.reducedTransparency(a), false));
        UiCompat.setElevation(this, a.dp(10));
        setTag("live-number");
        setVisibility(GONE);
        digits = a.text("", TvLiveStyle.T_DISPLAY, TvLiveStyle.TEXT);
        digits.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        digits.setGravity(Gravity.CENTER);
        TvLiveStyle.videoShadow(a, digits);
        addView(digits, new LayoutParams(-1, -2));
        resolved = a.text("", TvLiveStyle.T_SUB, 0xe8ffffff);
        resolved.setGravity(Gravity.CENTER);
        resolved.setSingleLine(true);
        resolved.setEllipsize(android.text.TextUtils.TruncateAt.END);
        resolved.setMaxWidth(a.dp(252));
        TvLiveStyle.videoShadow(a, resolved);
        setMinimumWidth(a.dp(156));
        addView(resolved, new LayoutParams(-1, -2));
    }

    FrameLayout.LayoutParams overlayParams() {
        FrameLayout.LayoutParams size =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        size.setMargins(0, a.dp(68), a.dp(32), 0);
        return size;
    }

    void setOnInputVisibility(VisibilityListener callback) {
        onVisibility = callback;
    }

    private void setInputVisible(boolean visible) {
        int visibility = visible ? VISIBLE : GONE;
        if (getVisibility() == visibility) return;
        setVisibility(visibility);
        if (onVisibility != null) onVisibility.changed(visible);
    }

    static int digitForKey(int key) {
        if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) return key - KeyEvent.KEYCODE_0;
        if (key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9) {
            return key - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    boolean handle(LiveSession target, KeyEvent event) {
        if (session != null && session != target) clear();
        if (target == null || target.channels.isEmpty()) return false;
        int key = event.getKeyCode();
        boolean navigate =
                key == KeyEvent.KEYCODE_MENU
                        || key == KeyEvent.KEYCODE_GUIDE
                        || key == KeyEvent.KEYCODE_INFO
                        || key == KeyEvent.KEYCODE_CHANNEL_UP
                        || key == KeyEvent.KEYCODE_CHANNEL_DOWN
                        || key == KeyEvent.KEYCODE_DPAD_LEFT
                        || key == KeyEvent.KEYCODE_DPAD_RIGHT
                        || key == KeyEvent.KEYCODE_DPAD_UP
                        || key == KeyEvent.KEYCODE_DPAD_DOWN;
        if (navigate && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (session != null) clear();
            return false;
        }
        int digit = digitForKey(key);
        if (digit >= 0) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                session = target;
                entry.append(digit, target.channels.size());
                int index = entry.index(target.channels.size());
                candidate = index < 0 ? null : target.channels.get(index);
                setInputVisible(true);
                digits.setText(entry.value());
                digits.setTextColor(TvLiveStyle.TEXT);
                String candidateName =
                        index < 0
                                ? "无此频道"
                                : TvLiveHudPolicy.display(
                                        ChannelVm.parseTitleSpec(target.channels.get(index).name)
                                                .title,
                                        "频道 " + entry.value());
                resolved.setText(candidateName);
                resolved.setTextColor(TvLiveStyle.MUTED);
                a.ui.removeCallbacks(hide);
                a.ui.removeCallbacks(commit);
                a.ui.postDelayed(commit, TIMEOUT_MS);
            }
            return true;
        }
        boolean confirm =
                key == KeyEvent.KEYCODE_DPAD_CENTER
                        || key == KeyEvent.KEYCODE_ENTER
                        || key == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (session == null || (!confirm && key != KeyEvent.KEYCODE_BACK)) return false;
        // A held Back or OK must own the pending timer before it can auto-tune.
        if (event.getAction() == KeyEvent.ACTION_DOWN) a.ui.removeCallbacks(commit);
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (confirm && !event.isCanceled()) commit();
            else clear();
        }
        return true;
    }

    private void commit() {
        if (session == null || entry.value().isEmpty()) return;
        LiveSession target = session;
        int index = entry.index(target.channels.size());
        if (index >= 0 && target.channels.get(index) == candidate) {
            clear();
            tune.select(target, index);
            return;
        }
        a.ui.removeCallbacks(commit);
        entry.clear();
        session = null;
        candidate = null;
        resolved.setText("无此频道");
        digits.setTextColor(TvLiveStyle.FAV);
        resolved.setTextColor(TvLiveStyle.FAV);
        FocusMotion.nudgeBoundary(a, this, KeyEvent.KEYCODE_DPAD_RIGHT);
        a.ui.postDelayed(hide, 650L);
    }

    void clear() {
        a.ui.removeCallbacks(commit);
        a.ui.removeCallbacks(hide);
        entry.clear();
        session = null;
        candidate = null;
        setInputVisible(false);
        setTranslationX(0f);
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) clear();
    }

    @Override
    protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }
}
