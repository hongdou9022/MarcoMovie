// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/**
 * Apple TV / tvOS Liquid Glass widescreen Playback Details dashboard for Android TV.
 *
 * <p>Displays live, strictly authentic telemetry grouped into a breathable 2x2 Bento glass card
 * grid (Video Signal, Rendering & Timing, Audio Pipeline, Buffer & System) with 1 Hz live sampling,
 * zero backdrop capture/blur shaders on low-RAM ARM32 devices, and D-pad-first remote navigation.
 */
final class TvPlaybackDetailsDialog extends TvRemoteDialog {
    static final long REFRESH_INTERVAL_MS = 1000L;
    static final String ROOT_TAG = "tv-playback-details-dialog";

    private static final Typeface TF_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface TF_BOLD = Typeface.create("sans-serif-medium", Typeface.BOLD);
    private static final Typeface TF_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);

    private static final int COLOR_TEXT_PRIMARY = 0xfff5f5f7;
    private static final int COLOR_TEXT_SECONDARY = 0xff98a4b6;
    private static final int COLOR_TEXT_LABEL = 0xff8d99ab;
    private static final int COLOR_TEXT_GOOD = 0xff67e6bb;
    private static final int COLOR_TEXT_ACCENT = 0xff7ac0ff;
    private static final int COLOR_TEXT_HDR = 0xffffc86b;
    private static final int COLOR_TEXT_DOLBY = 0xffd8b8ff;
    private static final int COLOR_TEXT_WARN = 0xffffb340;
    private static final int COLOR_TEXT_ALERT = 0xffff6b7a;

    private final MainActivity a;
    private final PlaybackControls controls;
    private final Runnable onClosed;
    private final Runnable onCancelBack;
    private final Runnable onOpenDecoder;
    private final float u;
    private final boolean reducedTrans;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TvScrollView scrollView;
    private TextView enginePillView;
    private TextView mediaSubtitleView;
    private View liveDotView;
    private TextView liveStateView;
    private LinearLayout specBadgeRow;
    private LinearLayout liveMetricRow;
    private final CardViews[] cardViews = new CardViews[4];
    private LinearLayout errorBanner;
    private TextView errorTextView;
    private Button decoderButton;
    private Button closeButton;

    private boolean cancelTriggeredByBack;
    private boolean actionTriggered;
    private boolean stopped;

    // Real 1 Hz sampling state (FPS delta for ExoPlayer + UID RX delta fallback for speed).
    private long lastRenderedFrames = -1L;
    private long lastRenderedSampleMs = -1L;
    private double lastMeasuredFps = -1.0;
    private final TvUidTraffic.Window uid;
    private MoviePlayer sampledPlayer;
    private int sampledSession;
    private TvPlaybackTelemetry.HostContext tickHost;
    private JSONObject tickRaw;
    private long smoothedNetRate = -1L;
    private String lastLayoutSignature = "";

    private final Runnable refreshTick =
            new Runnable() {
                @Override
                public void run() {
                    if (stopped || !isShowing() || a.isFinishing() || a.isDestroyed()) return;
                    triggerSampleAndRender();
                    if (!stopped && isShowing()) {
                        handler.postDelayed(this, REFRESH_INTERVAL_MS);
                    }
                }
            };

    private static final class CardViews {
        final LinearLayout container;
        final TextView subtitleView;
        final LinearLayout rowsHost;
        final List<RowViews> rowPool = new ArrayList<>();

        CardViews(LinearLayout container, TextView subtitleView, LinearLayout rowsHost) {
            this.container = container;
            this.subtitleView = subtitleView;
            this.rowsHost = rowsHost;
        }
    }

    private static final class RowViews {
        final LinearLayout row;
        final TextView label;
        final TextView value;

        RowViews(LinearLayout row, TextView label, TextView value) {
            this.row = row;
            this.label = label;
            this.value = value;
        }
    }

    private TvPlaybackDetailsDialog(
            MainActivity a,
            PlaybackControls controls,
            Runnable onClosed,
            Runnable onCancelBack,
            Runnable onOpenDecoder) {
        super(a);
        this.a = a;
        uid = a.uidTraffic.new Window();
        this.controls = controls;
        this.onClosed = onClosed;
        this.onCancelBack = onCancelBack;
        this.onOpenDecoder = onOpenDecoder;
        this.u = PlayerChrome.modernUnit(a);
        this.reducedTrans =
                a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        buildContent();
    }

    static TvPlaybackDetailsDialog show(
            MainActivity a,
            PlaybackControls controls,
            Runnable onClosed,
            Runnable onCancelBack,
            Runnable onOpenDecoder) {
        TvPlaybackDetailsDialog dialog =
                new TvPlaybackDetailsDialog(a, controls, onClosed, onCancelBack, onOpenDecoder);
        dialog.show();
        return dialog;
    }

    private int px(float units) {
        return Math.max(1, Math.round(units * u));
    }

    private void buildContent() {
        LinearLayout panel = new LinearLayout(a);
        panel.setTag(ROOT_TAG);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        panel.setPadding(px(22), px(18), px(22), px(16));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, u * 22f, TvGlassTier.currentTier(a)));

        // ---- 1. Masthead Header ----
        LinearLayout headerRow = new LinearLayout(a);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setClipChildren(false);
        headerRow.setClipToPadding(false);

        LinearLayout headerLeft = new LinearLayout(a);
        headerLeft.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleLine = new LinearLayout(a);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView heading = makeText("播放详情", 18.0f, COLOR_TEXT_PRIMARY, TF_BOLD);
        heading.setTag("tv-playback-details-title");
        titleLine.addView(heading);

        enginePillView = makeText("", 10.2f, 0xffd6e0f0, TF_MEDIUM);
        enginePillView.setPadding(px(9), px(3), px(9), px(3));
        enginePillView.setBackground(makeRounded(0x1effffff, u * 9f, 0x26ffffff, 1));
        LinearLayout.LayoutParams engLp = new LinearLayout.LayoutParams(-2, -2);
        engLp.leftMargin = px(10);
        titleLine.addView(enginePillView, engLp);

        LinearLayout liveBadge = new LinearLayout(a);
        liveBadge.setOrientation(LinearLayout.HORIZONTAL);
        liveBadge.setGravity(Gravity.CENTER_VERTICAL);
        liveBadge.setPadding(px(8), px(3), px(9), px(3));
        liveBadge.setBackground(makeRounded(0x14ffffff, u * 9f, 0x1cffffff, 1));
        liveDotView = new View(a);
        liveDotView.setBackground(makeRounded(COLOR_TEXT_GOOD, u * 4f, 0, 0));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(px(6), px(6));
        dotLp.rightMargin = px(5);
        liveBadge.addView(liveDotView, dotLp);
        liveStateView = makeText("实时采样", 10.0f, COLOR_TEXT_GOOD, TF_MEDIUM);
        liveBadge.addView(liveStateView);
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(-2, -2);
        liveLp.leftMargin = px(8);
        titleLine.addView(liveBadge, liveLp);

        headerLeft.addView(titleLine);

        mediaSubtitleView = makeText("", 11.2f, COLOR_TEXT_SECONDARY, TF_REGULAR);
        mediaSubtitleView.setSingleLine(true);
        mediaSubtitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = px(4);
        headerLeft.addView(mediaSubtitleView, subLp);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1f);
        leftLp.rightMargin = px(14);
        headerRow.addView(headerLeft, leftLp);

        liveMetricRow = new LinearLayout(a);
        liveMetricRow.setOrientation(LinearLayout.HORIZONTAL);
        liveMetricRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        headerRow.addView(liveMetricRow, new LinearLayout.LayoutParams(-2, -2));

        panel.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

        specBadgeRow = new LinearLayout(a);
        specBadgeRow.setOrientation(LinearLayout.HORIZONTAL);
        specBadgeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-1, -2);
        badgeLp.topMargin = px(9);
        panel.addView(specBadgeRow, badgeLp);

        panel.addView(makeHairline(0x1affffff), makeDividerLp(11, 11));

        // ---- 2. Scrollable 2x2 Bento Glass Card Grid ----
        final int maxScrollH =
                Math.max(px(180), Math.round(Math.max(px(340), a.windowHeight()) * 0.58f));
        FrameLayout scrollCap =
                new FrameLayout(a) {
                    @Override
                    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                        int capped = MeasureSpec.makeMeasureSpec(maxScrollH, MeasureSpec.AT_MOST);
                        super.onMeasure(widthMeasureSpec, capped);
                    }
                };
        scrollView = new TvScrollView(a);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setFillViewport(false);
        scrollView.setFocusable(false);

        LinearLayout gridHost = new LinearLayout(a);
        gridHost.setOrientation(LinearLayout.VERTICAL);
        gridHost.setClipChildren(false);
        gridHost.setClipToPadding(false);

        LinearLayout topRow = makeBentoRow();
        cardViews[TvPlaybackTelemetry.CARD_VIDEO] =
                buildCard(TvPlaybackTelemetry.CARD_VIDEO, "视频信号", COLOR_TEXT_ACCENT);
        cardViews[TvPlaybackTelemetry.CARD_RENDER] =
                buildCard(TvPlaybackTelemetry.CARD_RENDER, "渲染与帧率", COLOR_TEXT_GOOD);
        addCardToRow(topRow, cardViews[TvPlaybackTelemetry.CARD_VIDEO].container, true);
        addCardToRow(topRow, cardViews[TvPlaybackTelemetry.CARD_RENDER].container, false);
        gridHost.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout bottomRow = makeBentoRow();
        cardViews[TvPlaybackTelemetry.CARD_AUDIO] =
                buildCard(TvPlaybackTelemetry.CARD_AUDIO, "音频链路", COLOR_TEXT_DOLBY);
        cardViews[TvPlaybackTelemetry.CARD_SYSTEM] =
                buildCard(TvPlaybackTelemetry.CARD_SYSTEM, "缓冲与系统", COLOR_TEXT_HDR);
        addCardToRow(bottomRow, cardViews[TvPlaybackTelemetry.CARD_AUDIO].container, true);
        addCardToRow(bottomRow, cardViews[TvPlaybackTelemetry.CARD_SYSTEM].container, false);
        LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(-1, -2);
        botLp.topMargin = px(10);
        gridHost.addView(bottomRow, botLp);

        errorBanner = new LinearLayout(a);
        errorBanner.setOrientation(LinearLayout.HORIZONTAL);
        errorBanner.setGravity(Gravity.CENTER_VERTICAL);
        errorBanner.setPadding(px(12), px(8), px(12), px(8));
        errorBanner.setBackground(makeRounded(0x2eff5468, u * 10f, 0x55ff5468, 1));
        errorBanner.setVisibility(View.GONE);
        errorTextView = makeText("", 11.2f, 0xffffb3bc, TF_MEDIUM);
        errorTextView.setMaxLines(2);
        errorTextView.setEllipsize(TextUtils.TruncateAt.END);
        errorBanner.addView(errorTextView, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(-1, -2);
        errLp.topMargin = px(10);
        gridHost.addView(errorBanner, errLp);

        scrollView.addView(gridHost, new ScrollView.LayoutParams(-1, -2));
        scrollCap.addView(scrollView, new FrameLayout.LayoutParams(-1, -2));
        panel.addView(scrollCap, new LinearLayout.LayoutParams(-1, -2));

        // ---- 3. Footer Action Bar ----
        panel.addView(makeHairline(0x16ffffff), makeDividerLp(12, 10));

        LinearLayout footer = new LinearLayout(a);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setClipChildren(false);
        footer.setClipToPadding(false);

        TextView hint =
                makeText("每秒自动采样真实参数 · 方向键可滚动 · 返回键返回", 10.6f, COLOR_TEXT_SECONDARY, TF_REGULAR);
        hint.setSingleLine(true);
        hint.setEllipsize(TextUtils.TruncateAt.END);
        footer.addView(hint, new LinearLayout.LayoutParams(0, -2, 1f));

        if (onOpenDecoder != null) {
            decoderButton = makeActionPill("播放器与解码", "tv-playback-details-decoder");
            decoderButton.setOnClickListener(
                    v -> {
                        actionTriggered = true;
                        dismiss();
                        a.ui.post(onOpenDecoder);
                    });
            LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(-2, px(34));
            decLp.leftMargin = px(10);
            footer.addView(decoderButton, decLp);
        }

        closeButton = makeActionPill("完成", "tv-playback-details-close");
        closeButton.setOnClickListener(
                v -> {
                    actionTriggered = true;
                    dismiss();
                });
        LinearLayout.LayoutParams clsLp = new LinearLayout.LayoutParams(-2, px(34));
        clsLp.leftMargin = px(10);
        footer.addView(closeButton, clsLp);

        if (decoderButton != null) {
            decoderButton.setNextFocusRightId(closeButton.getId());
            decoderButton.setNextFocusLeftId(closeButton.getId());
            closeButton.setNextFocusLeftId(decoderButton.getId());
            closeButton.setNextFocusRightId(decoderButton.getId());
        }

        panel.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout root = new FrameLayout(a);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        setContentView(root);
        setCanceledOnTouchOutside(true);

        setOnCancelListener(d -> cancelTriggeredByBack = true);
        setOnDismissListener(
                d -> {
                    stopSampling();
                    if (onClosed != null) onClosed.run();
                    if (cancelTriggeredByBack && !actionTriggered && onCancelBack != null) {
                        a.ui.post(onCancelBack);
                    }
                });

        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = window.getAttributes();
            int winW = Math.max(px(520), a.windowWidth());
            int winH = Math.max(px(340), a.windowHeight());
            int targetW = Math.min(Math.round(winW * 0.84f), px(800));
            lp.width = Math.max(px(460), targetW);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            lp.dimAmount = reducedTrans ? 0.56f : 0.32f;
            window.setAttributes(lp);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
        triggerSampleAndRender();
        handler.removeCallbacks(refreshTick);
        handler.postDelayed(refreshTick, REFRESH_INTERVAL_MS);
        if (closeButton != null) {
            closeButton.post(
                    () -> {
                        if (!stopped && isShowing()) {
                            closeButton.requestFocus();
                        }
                    });
        }
    }

    @Override
    protected void onStop() {
        stopSampling();
        super.onStop();
    }

    private void stopSampling() {
        stopped = true;
        handler.removeCallbacks(refreshTick);
        uid.reset();
        smoothedNetRate = -1L;
        sampledPlayer = null;
        tickHost = null;
        tickRaw = null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_UP
                    && scrollView != null
                    && scrollView.canScrollVertically(-1)) {
                scrollView.smoothScrollBy(0, -px(96));
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN
                    && scrollView != null
                    && scrollView.canScrollVertically(1)) {
                scrollView.smoothScrollBy(0, px(96));
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void triggerSampleAndRender() {
        if (stopped || a.isFinishing() || a.isDestroyed()) return;
        MoviePlayer player = a.player;
        if (sampledSession != a.playbackSessionId || sampledPlayer != player) {
            uid.reset();
            smoothedNetRate = -1L;
            tickHost = null;
            sampledSession = a.playbackSessionId;
            sampledPlayer = player;
        }

        tickRaw = telemetry(player);
        TvPlaybackTelemetry.HostContext host = collectHostContext(tickRaw);
        // Keep the tile stable until the asynchronous fallback succeeds or reports unavailable.
        if (tickHost != null) host.networkBytesPerSec = tickHost.networkBytesPerSec;
        tickHost = host;
        sampleNetwork(host);
        renderSnapshot(TvPlaybackTelemetry.buildSnapshot(tickRaw, host));
        if (player instanceof MpvPlayer) {
            // Reuse this tick's host measurements. A late MPV refresh must not undo a newer tick.
            player.refreshLiveTelemetryAsync(
                    () -> {
                        if (host == tickHost && currentSample()) {
                            tickRaw = telemetry(player);
                            renderSnapshot(TvPlaybackTelemetry.buildSnapshot(tickRaw, host));
                        }
                    });
        }
    }

    private boolean currentSample() {
        return !stopped
                && isShowing()
                && !a.isFinishing()
                && !a.isDestroyed()
                && sampledSession == a.playbackSessionId
                && sampledPlayer == a.player;
    }

    private static JSONObject telemetry(MoviePlayer player) {
        try {
            return player != null ? player.playbackTelemetry() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void sampleNetwork(TvPlaybackTelemetry.HostContext host) {
        String url = tickRaw != null ? tickRaw.optString("media_url", "") : "";
        host.localMedia =
                url.isEmpty()
                        ? NetworkSpeedMonitor.isLocalPlayback(a)
                        : NetworkSpeedMonitor.isLocalMediaUrl(url);
        if (host.localMedia) {
            uid.reset();
            smoothedNetRate = -1L;
            host.networkBytesPerSec = -1L;
            return;
        }
        long engine = NetworkSpeedMonitor.engineRate(sampledPlayer);
        if (engine >= 0L) {
            uid.sample(null);
            smoothedNetRate = NetworkSpeedMonitor.smoothRate(smoothedNetRate, engine);
            host.networkBytesPerSec = smoothedNetRate;
        } else {
            uid.sample(this::onUidRate);
        }
    }

    private void onUidRate(long rate) {
        if (!currentSample()) return;
        if (rate >= 0L) smoothedNetRate = NetworkSpeedMonitor.smoothRate(smoothedNetRate, rate);
        long display = rate >= 0L ? smoothedNetRate : -1L;
        if (tickHost.networkBytesPerSec == display) return;
        tickHost.networkBytesPerSec = display;
        TvPlaybackTelemetry.Snapshot snap = TvPlaybackTelemetry.buildSnapshot(tickRaw, tickHost);
        renderLiveMetrics(snap.liveMetrics);
        for (TvPlaybackTelemetry.Card card : snap.cards) {
            if (card.id == TvPlaybackTelemetry.CARD_SYSTEM && cardViews[card.id] != null) {
                bindCard(cardViews[card.id], card);
            }
        }
    }

    private TvPlaybackTelemetry.HostContext collectHostContext(JSONObject raw) {
        TvPlaybackTelemetry.HostContext h = new TvPlaybackTelemetry.HostContext();
        h.isLive =
                LiveController.isTvLivePlayback(a)
                        || (controls != null
                                && controls.site != null
                                && "live".equals(controls.site.key));

        if (LiveController.isTvLivePlayback(a)
                && a.liveSession != null
                && a.liveSession.index >= 0
                && a.liveSession.index < a.liveSession.channels.size()) {
            LiveCatalog.Channel ch = a.liveSession.channels.get(a.liveSession.index);
            ChannelVm.TitleSpec spec = ChannelVm.parseTitleSpec(ch.name);
            h.mediaTitle =
                    spec.title != null && !spec.title.isEmpty()
                            ? spec.title
                            : (ch.name != null ? ch.name : "直播频道");
            h.mediaSubtitle = spec.badge != null ? spec.badge : "";
        } else if (controls != null) {
            h.mediaTitle =
                    controls.video != null && controls.video.title != null
                            ? controls.video.title.trim()
                            : "";
            h.mediaSubtitle =
                    controls.resolved != null && controls.resolved.name != null
                            ? controls.resolved.name.trim()
                            : "";
            if (h.mediaTitle.equals(h.mediaSubtitle)) h.mediaSubtitle = "";
        }

        if (controls != null && controls.surface != null) {
            h.surfaceIsSurfaceView = controls.surface.usesSurfaceView();
            h.surfaceOutputName = controls.surface.outputName();
        }
        if (a.prefs != null) {
            h.pictureEffectPreset = a.prefs.getInt(Prefs.PICTURE_EFFECT, 0);
            h.audioEffectPreset = a.prefs.getInt(Prefs.AUDIO_EFFECT, 0);
            h.loudnessBoostDb = a.prefs.getInt(Prefs.LOUDNESS_BOOST, 0);
        }

        // Real Display mode & HDR capabilities (API 23+ / 24+).
        try {
            WindowManager wm = (WindowManager) a.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm != null ? wm.getDefaultDisplay() : null;
            if (display != null) {
                h.displayRefreshHz = display.getRefreshRate();
                if (Build.VERSION.SDK_INT >= 23) {
                    Display.Mode mode = display.getMode();
                    if (mode != null) {
                        h.displayWidth = mode.getPhysicalWidth();
                        h.displayHeight = mode.getPhysicalHeight();
                        if (mode.getRefreshRate() > 1f) {
                            h.displayRefreshHz = mode.getRefreshRate();
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= 24) {
                    Display.HdrCapabilities caps = display.getHdrCapabilities();
                    if (caps != null) {
                        h.displaySupportedHdrTypes = caps.getSupportedHdrTypes();
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // Real measured rendered FPS from ExoPlayer DecoderCounters delta while actively playing.
        long nowMs = SystemClock.elapsedRealtime();
        if (raw != null && !"mpv".equals(raw.optString("engine", ""))) {
            boolean playing = raw.optBoolean("playing", false);
            long curRendered = raw.has("video_rendered") ? raw.optLong("video_rendered", -1L) : -1L;
            if (curRendered >= 0L) {
                double computed =
                        TvPlaybackTelemetry.computeMeasuredFps(
                                lastRenderedFrames,
                                lastRenderedSampleMs,
                                curRendered,
                                nowMs,
                                playing);
                if (computed > 0.5) {
                    lastMeasuredFps = computed;
                } else if (!playing) {
                    lastMeasuredFps = -1.0;
                }
                lastRenderedFrames = curRendered;
                lastRenderedSampleMs = nowMs;
            }
            h.measuredRenderedFps = lastMeasuredFps;
        }

        // Real app process PSS & system available RAM.
        try {
            Debug.MemoryInfo mi = new Debug.MemoryInfo();
            Debug.getMemoryInfo(mi);
            int totalPssKb = mi.getTotalPss();
            if (totalPssKb > 0) {
                h.appPssBytes = totalPssKb * 1024L;
            }
        } catch (Throwable ignored) {
        }
        try {
            Runtime rt = Runtime.getRuntime();
            h.javaHeapUsedBytes = Math.max(0L, rt.totalMemory() - rt.freeMemory());
            h.javaHeapMaxBytes = Math.max(0L, rt.maxMemory());
        } catch (Throwable ignored) {
        }
        try {
            ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo sysMem = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(sysMem);
                h.systemAvailMemBytes = sysMem.availMem;
                h.systemTotalMemBytes = sysMem.totalMem;
            }
        } catch (Throwable ignored) {
        }
        return h;
    }

    private void renderSnapshot(TvPlaybackTelemetry.Snapshot snap) {
        enginePillView.setText(snap.engineBadge);
        enginePillView.setVisibility(snap.engineBadge.isEmpty() ? View.GONE : View.VISIBLE);

        liveStateView.setText(snap.liveStateLabel);
        int dotColor = snap.playing ? COLOR_TEXT_GOOD : COLOR_TEXT_SECONDARY;
        liveDotView.setBackground(makeRounded(dotColor, u * 4f, 0, 0));
        liveStateView.setTextColor(dotColor);

        String subLine = snap.mediaTitle;
        if (!snap.mediaSubtitle.isEmpty()) {
            subLine =
                    subLine.isEmpty() ? snap.mediaSubtitle : (subLine + " · " + snap.mediaSubtitle);
        }
        mediaSubtitleView.setText(subLine);
        mediaSubtitleView.setVisibility(subLine.isEmpty() ? View.GONE : View.VISIBLE);

        // Rebuild spec pills only when badge signature changes to avoid layout churn at 1 Hz.
        StringBuilder badgeSig = new StringBuilder();
        for (TvPlaybackTelemetry.Pill p : snap.specBadges) {
            badgeSig.append(p.value).append(':').append(p.tone).append('|');
        }
        String sig = badgeSig.toString();
        if (!sig.equals(lastLayoutSignature)) {
            lastLayoutSignature = sig;
            specBadgeRow.removeAllViews();
            for (int i = 0; i < snap.specBadges.size(); i++) {
                TvPlaybackTelemetry.Pill p = snap.specBadges.get(i);
                TextView pill = makeSpecBadgeView(p.value, p.tone);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) lp.leftMargin = px(6);
                specBadgeRow.addView(pill, lp);
            }
            specBadgeRow.setVisibility(snap.specBadges.isEmpty() ? View.GONE : View.VISIBLE);
        }

        // Update top-right live KPI highlight tiles.
        renderLiveMetrics(snap.liveMetrics);

        // Update 2x2 Bento glass cards cleanly in place.
        for (TvPlaybackTelemetry.Card card : snap.cards) {
            if (card.id >= 0 && card.id < cardViews.length && cardViews[card.id] != null) {
                bindCard(cardViews[card.id], card);
            }
        }

        if (!snap.errorMessage.isEmpty()) {
            errorTextView.setText("异常记录：" + snap.errorMessage);
            errorBanner.setVisibility(View.VISIBLE);
        } else {
            errorBanner.setVisibility(View.GONE);
        }
    }

    private void renderLiveMetrics(List<TvPlaybackTelemetry.Pill> metrics) {
        if (metrics.isEmpty()) {
            liveMetricRow.setVisibility(View.GONE);
            return;
        }
        liveMetricRow.setVisibility(View.VISIBLE);
        while (liveMetricRow.getChildCount() > metrics.size()) {
            liveMetricRow.removeViewAt(liveMetricRow.getChildCount() - 1);
        }
        for (int i = 0; i < metrics.size(); i++) {
            TvPlaybackTelemetry.Pill m = metrics.get(i);
            LinearLayout tile;
            TextView capTv;
            TextView valTv;
            if (i < liveMetricRow.getChildCount()) {
                tile = (LinearLayout) liveMetricRow.getChildAt(i);
                capTv = (TextView) tile.getChildAt(0);
                valTv = (TextView) tile.getChildAt(1);
            } else {
                tile = new LinearLayout(a);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
                tile.setPadding(px(12), px(7), px(12), px(7));
                tile.setBackground(
                        makeRounded(
                                reducedTrans ? 0xff1e2533 : 0x62101520, u * 12f, 0x24ffffff, 1));
                capTv = makeText("", 9.2f, COLOR_TEXT_LABEL, TF_REGULAR);
                capTv.setSingleLine(true);
                valTv = makeText("", 13.5f, COLOR_TEXT_PRIMARY, TF_BOLD);
                valTv.setSingleLine(true);
                tile.addView(capTv);
                LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(-2, -2);
                vLp.topMargin = px(2);
                tile.addView(valTv, vLp);
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) tLp.leftMargin = px(8);
                liveMetricRow.addView(tile, tLp);
            }
            capTv.setText(m.caption);
            valTv.setText(m.value);
            valTv.setTextColor(colorForTone(m.tone));
        }
    }

    private LinearLayout makeBentoRow() {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setWeightSum(2f);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        return row;
    }

    private void addCardToRow(LinearLayout row, View card, boolean isLeft) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (isLeft) lp.rightMargin = px(5);
        else lp.leftMargin = px(5);
        row.addView(card, lp);
    }

    private CardViews buildCard(int id, String title, int accentDotColor) {
        LinearLayout card = new LinearLayout(a);
        card.setTag("tv-playback-card-" + id);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(14), px(11), px(14), px(11));
        card.setBackground(
                makeRounded(reducedTrans ? 0xff1b212e : 0x5c0c1018, u * 14f, 0x1cffffff, 1));

        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(a);
        dot.setBackground(makeRounded(accentDotColor, u * 3f, 0, 0));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(px(5), px(5));
        dotLp.rightMargin = px(7);
        header.addView(dot, dotLp);

        TextView titleTv = makeText(title, 12.6f, COLOR_TEXT_PRIMARY, TF_BOLD);
        header.addView(titleTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView subTv = makeText("", 10.2f, COLOR_TEXT_LABEL, TF_MEDIUM);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(subTv, new LinearLayout.LayoutParams(-2, -2));

        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        card.addView(makeHairline(0x14ffffff), makeDividerLp(7, 8));

        LinearLayout rowsHost = new LinearLayout(a);
        rowsHost.setOrientation(LinearLayout.VERTICAL);
        card.addView(rowsHost, new LinearLayout.LayoutParams(-1, -2));

        return new CardViews(card, subTv, rowsHost);
    }

    private void bindCard(CardViews views, TvPlaybackTelemetry.Card card) {
        views.subtitleView.setText(card.subtitle);
        views.subtitleView.setVisibility(card.subtitle.isEmpty() ? View.GONE : View.VISIBLE);

        int needed = card.rows.size();
        while (views.rowPool.size() < needed) {
            RowViews rv = createMetricRow(views.rowPool.size() > 0);
            views.rowPool.add(rv);
            views.rowsHost.addView(rv.row);
        }
        for (int i = 0; i < views.rowPool.size(); i++) {
            RowViews rv = views.rowPool.get(i);
            if (i < needed) {
                TvPlaybackTelemetry.Row data = card.rows.get(i);
                rv.row.setVisibility(View.VISIBLE);
                rv.label.setText(data.label);
                rv.value.setText(data.value);
                rv.value.setTextColor(colorForTone(data.tone));
            } else {
                rv.row.setVisibility(View.GONE);
            }
        }
    }

    private RowViews createMetricRow(boolean addTopMargin) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        if (addTopMargin) rowLp.topMargin = px(5.5f);
        row.setLayoutParams(rowLp);

        TextView label = makeText("", 11.2f, COLOR_TEXT_LABEL, TF_REGULAR);
        label.setSingleLine(true);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(px(68), -2);
        labelLp.rightMargin = px(8);
        row.addView(label, labelLp);

        TextView value = makeText("", 11.6f, COLOR_TEXT_PRIMARY, TF_MEDIUM);
        value.setMaxLines(2);
        value.setEllipsize(TextUtils.TruncateAt.END);
        value.setLineSpacing(px(1.5f), 1f);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 1f));

        return new RowViews(row, label, value);
    }

    private TextView makeSpecBadgeView(String label, int tone) {
        TextView tv = makeText(label, 9.8f, colorForTone(tone), TF_BOLD);
        tv.setSingleLine(true);
        tv.setPadding(px(8), px(3), px(8), px(3));
        int fill;
        int stroke;
        switch (tone) {
            case TvPlaybackTelemetry.TONE_HDR:
                fill = 0x2affb340;
                stroke = 0x5effb340;
                break;
            case TvPlaybackTelemetry.TONE_DOLBY:
                fill = 0x2e8f5cff;
                stroke = 0x62bf8cff;
                break;
            case TvPlaybackTelemetry.TONE_GOOD:
                fill = 0x2430d158;
                stroke = 0x5267e6bb;
                break;
            case TvPlaybackTelemetry.TONE_ACCENT:
                fill = 0x240a84ff;
                stroke = 0x527ac0ff;
                break;
            case TvPlaybackTelemetry.TONE_WARN:
                fill = 0x2aff9f0a;
                stroke = 0x5effb340;
                break;
            default:
                fill = 0x1cffffff;
                stroke = 0x2cffffff;
                break;
        }
        tv.setBackground(makeRounded(fill, u * 7f, stroke, 1));
        return tv;
    }

    private Button makeActionPill(String label, String tag) {
        Button btn = new Button(a);
        btn.setId(View.generateViewId());
        btn.setTag(tag);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTypeface(TF_BOLD);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.0f);
        btn.setGravity(Gravity.CENTER);
        btn.setMinWidth(px(74));
        btn.setMinimumWidth(px(74));
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        btn.setPadding(px(16), 0, px(16), 0);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        applyActionPillStyle(btn, false);
        btn.setOnFocusChangeListener((v, focused) -> applyActionPillStyle(btn, focused));
        return btn;
    }

    private void applyActionPillStyle(Button btn, boolean focused) {
        GradientDrawable bg =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        focused
                                ? new int[] {0xfaffffff, 0xeaebf2fc}
                                : new int[] {0x2effffff, 0x1affffff});
        bg.setCornerRadius(u * 17f);
        bg.setStroke(Math.max(1, px(focused ? 1.1f : 0.8f)), focused ? 0xffffffff : 0x3affffff);
        btn.setBackground(bg);
        btn.setTextColor(focused ? 0xff0d0f14 : COLOR_TEXT_PRIMARY);
        float scale = focused && !a.reduced ? 1.03f : 1.0f;
        btn.animate().cancel();
        if (a.reduced || !btn.isAttachedToWindow()) {
            btn.setScaleX(scale);
            btn.setScaleY(scale);
        } else {
            btn.animate().scaleX(scale).scaleY(scale).setDuration(110).start();
        }
    }

    private TextView makeText(String text, float sizeU, int color, Typeface tf) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * sizeU);
        tv.setTypeface(tf);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private View makeHairline(int color) {
        View v = new View(a);
        v.setBackgroundColor(color);
        return v;
    }

    private LinearLayout.LayoutParams makeDividerLp(float topU, float bottomU) {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = px(topU);
        lp.bottomMargin = px(bottomU);
        return lp;
    }

    private GradientDrawable makeRounded(int fill, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0 && strokeColor != 0) {
            d.setStroke(strokePx, strokeColor);
        }
        return d;
    }

    private static int colorForTone(int tone) {
        switch (tone) {
            case TvPlaybackTelemetry.TONE_GOOD:
                return COLOR_TEXT_GOOD;
            case TvPlaybackTelemetry.TONE_ACCENT:
                return COLOR_TEXT_ACCENT;
            case TvPlaybackTelemetry.TONE_HDR:
                return COLOR_TEXT_HDR;
            case TvPlaybackTelemetry.TONE_DOLBY:
                return COLOR_TEXT_DOLBY;
            case TvPlaybackTelemetry.TONE_WARN:
                return COLOR_TEXT_WARN;
            case TvPlaybackTelemetry.TONE_ALERT:
                return COLOR_TEXT_ALERT;
            default:
                return COLOR_TEXT_PRIMARY;
        }
    }
}
