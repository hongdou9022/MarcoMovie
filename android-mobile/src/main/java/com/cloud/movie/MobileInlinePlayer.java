package com.cloud.movie;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Portrait inline {@code 16:9} mini-player mounted at the top of {@link MobileDetailScreen} when
 * {@link Prefs#DETAIL_TAP_MODE} is {@code 0} ("详情页内嵌小窗起播"). Shares the unified engine
 * selection, fallback ladder, proxy/cache, IntroDB v4 skip evaluator, and 15s history checkpointing
 * with {@link PlaybackController}, enforces single active playback lifecycle across backgrounding /
 * lock-screen / Home return, and seamlessly hands off to landscape fullscreen with matching vector
 * cinema chrome.
 */
final class MobileInlinePlayer {
    static final long CHECKPOINT_INTERVAL_MS = 15_000L;
    static final java.util.concurrent.atomic.AtomicInteger INSTANCE_CREATION_COUNT =
            new java.util.concurrent.atomic.AtomicInteger(0);
    static final java.util.concurrent.atomic.AtomicInteger ENGINE_CREATION_COUNT =
            new java.util.concurrent.atomic.AtomicInteger(0);

    static int getInstanceCreationCount() {
        return INSTANCE_CREATION_COUNT.get();
    }

    static int getEngineCreationCount() {
        return ENGINE_CREATION_COUNT.get();
    }

    static void resetDiagnosticsForQa() {
        INSTANCE_CREATION_COUNT.set(0);
        ENGINE_CREATION_COUNT.set(0);
    }

    static final class ProgressCheckpointPolicy {
        private long lastWriteAtMs;
        private int lastSavedPosMs = -1;
        private String lastEpisodeKey = "";

        boolean shouldWrite(long nowMs, int posMs, int durMs, String episodeKey, boolean force) {
            if (durMs <= 0) return false;
            String ep = episodeKey == null ? "" : episodeKey;
            boolean episodeChanged = !ep.equals(lastEpisodeKey);
            if (force) {
                if (!episodeChanged
                        && lastSavedPosMs >= 0
                        && Math.abs(posMs - lastSavedPosMs) < 500) {
                    return false;
                }
                lastWriteAtMs = nowMs;
                lastSavedPosMs = posMs;
                lastEpisodeKey = ep;
                return true;
            }
            if (posMs < 1000 && lastSavedPosMs < 0) return false;
            if (episodeChanged
                    || lastWriteAtMs == 0L
                    || nowMs - lastWriteAtMs >= CHECKPOINT_INTERVAL_MS) {
                lastWriteAtMs = nowMs;
                lastSavedPosMs = posMs;
                lastEpisodeKey = ep;
                return true;
            }
            return false;
        }

        void reset() {
            lastWriteAtMs = 0L;
            lastSavedPosMs = -1;
            lastEpisodeKey = "";
        }
    }

    private final MainActivity a;
    private FrameLayout hostSlot;
    private final View sizeHost;
    private final View.OnLayoutChangeListener sizeListener;
    private final Runnable onClosed;
    private final FrameLayout container;
    private final FrameLayout videoArea;
    private final FrameLayout.LayoutParams slotLp;
    private final FrameLayout.LayoutParams vLp;
    private boolean hasExplicitPostureBounds;
    private VideoOutput surfaceView;
    private final MobileInlineDanmu danmu;
    private final SubtitleOverlayView subtitleView;
    private final TextView titleLabel;
    private final LinearLayout loadingCard;
    private final TextView statusLabel;
    private final LinearLayout retryBtn;
    private final TextView retryLbl;
    private boolean retryFromSource;
    private String ucSharePage = "";
    private boolean renewedDriveStream;
    private long lastDriveRenewAtMs;
    private int driveRenewCount;
    private static final int MAX_DRIVE_RENEWS_PER_EPISODE = 4;
    private static final long DRIVE_RENEW_COOLDOWN_MS = 25_000L;
    private boolean startPaused;
    private boolean userPaused;
    private boolean completed;
    private boolean restarting;
    private boolean playbackErrored;
    private boolean isoProbeInFlight;
    private boolean inSystemPip;
    private final java.util.List<View> pipHiddenViews = new java.util.ArrayList<>();
    private final java.util.List<Integer> pipHiddenVisibilities = new java.util.ArrayList<>();
    private boolean pendingExpandFullscreen;
    private boolean pendingExpandShortDrama;
    private final FrameLayout centerPlayBtn;
    private final FrameLayout playPauseBtn;
    private final MobileIcons.IconView playPauseIcon;
    private final FrameLayout nextEpBtn;
    private final MobileIcons.IconView volumeIcon;
    private final TextView elapsedLabel;
    private final TextView totalLabel;
    private final SeekBar seekBar;

    // Idle chrome belongs to the video, not the metadata, subtitles, comments or retry card.
    private View[] chrome;
    private FrameLayout lockShield;
    private boolean chromeShown = true, chromeLocked, chromePlaying, touchingVideo;
    private final Runnable fadeChrome =
            () -> {
                if (mayHideChrome()) showChrome(false, true);
            };

    private boolean centerPlayShown;
    private boolean loadingCardShown;
    private boolean showingBuffering;
    private long bufferingSince;
    private boolean nextEpShown;

    private Cms.Site site;
    private Cms.Video video;
    private Cms.Line activeLine;
    private Cms.Episode rawEpisode;
    private Cms.Episode resolvedEpisode;
    private WatchHistory.Entry matchedSavedBookmark;
    private String resumeAnchor;
    private int resumeFloor;
    private String activeTmdbKey = "";
    private String activeDoubanId = "";
    private String activeMediaYear = "";
    private int tmdbId;
    private boolean isTv = true;
    private int seasonNum = 1;
    private int epNum = 1;
    private MoviePlayer player;
    private PlaybackController.EnginePlan activeEnginePlan;
    private Surface renderSurface;
    private int surfaceWidth;
    private int surfaceHeight;
    private int inlineVideoWidth;
    private int inlineVideoHeight;
    private boolean prepared;
    private boolean userSeeking;
    private boolean closed;
    private boolean closingWithTransition;
    private boolean pausedForBackground;
    private boolean inlineMuted;
    private int lastKnownPosMs;
    private int lastKnownDurMs;
    private int loadSerial;
    private final MobilePlayerPreparation preparation = new MobilePlayerPreparation();
    private long episodeToken;
    private long lastManualSwitchMs;
    private Runnable pendingSwitch;
    private final IntroSkipEvaluator skipEvaluator = new IntroSkipEvaluator();
    private final ProgressCheckpointPolicy checkpointPolicy = new ProgressCheckpointPolicy();

    private final Runnable ticker =
            new Runnable() {
                @Override
                public void run() {
                    if (closed || player == null || !prepared || completed) return;
                    try {
                        if (a.foreground && !userPaused && !pausedForBackground && !userSeeking)
                            MobileVodRecovery.resume(player);
                        a.syncAutoPip();
                        int pos = player.getCurrentPosition();
                        updateBufferingStatus(player.isBuffering());
                        int dur = player.getDuration();
                        if (restarting) {
                            // Ignore the old end frame until the loop's seek actually takes effect.
                            if (!player.isPlaying() || (dur > 0 && pos >= dur)) {
                                a.ui.postDelayed(this, 250);
                                return;
                            }
                            restarting = false;
                        }
                        danmu.syncSpeed(player);
                        if (site != null && video != null && rawEpisode != null) {
                            MobileLineJournal.observe(
                                    a, player, site.key, video.id, activeLine, rawEpisode.name, 1);
                            ViewingLibrary.observeFrame(
                                    a, site.key, video.id, rawEpisode.name, player, false);
                        }
                        if (pos > 0) lastKnownPosMs = pos;
                        if (dur > 0) lastKnownDurMs = dur;
                        if (renewedDriveStream
                                && driveRenewCount < MAX_DRIVE_RENEWS_PER_EPISODE
                                && lastDriveRenewAtMs > 0L
                                && (android.os.SystemClock.elapsedRealtime() - lastDriveRenewAtMs)
                                        >= DRIVE_RENEW_COOLDOWN_MS) {
                            renewedDriveStream = false;
                        }
                        if (!userSeeking && dur > 0) {
                            seekBar.setMax(dur);
                            seekBar.setProgress(pos);
                            updateInlineTimeLabels(pos, dur);
                        }
                        int pw = player.getVideoWidth();
                        int ph = player.getVideoHeight();
                        ViewGroup.LayoutParams svLp =
                                surfaceView != null ? surfaceView.getLayoutParams() : null;
                        boolean sizeChanged =
                                pw > 0
                                        && ph > 0
                                        && (pw != inlineVideoWidth || ph != inlineVideoHeight);
                        boolean boundsDrifted =
                                surfaceView != null
                                        && svLp != null
                                        && svLp.width > 0
                                        && svLp.height > 0
                                        && surfaceView.getWidth() > 0
                                        && surfaceView.getHeight() > 0
                                        && (Math.abs(surfaceView.getWidth() - svLp.width) > 2
                                                || Math.abs(surfaceView.getHeight() - svLp.height)
                                                        > 2);
                        if (sizeChanged || boundsDrifted) {
                            if (pw > 0 && ph > 0) {
                                inlineVideoWidth = pw;
                                inlineVideoHeight = ph;
                            }
                            applyInlineAspect();
                        }
                        int repeatMode = a.prefs.getInt(Prefs.REPEAT_MODE, 0);
                        boolean autoNext = a.prefs.getBoolean(Prefs.AUTO_NEXT, true);
                        IntroSkipEvaluator.Decision decision =
                                skipEvaluator.evaluate(
                                        pos,
                                        dur,
                                        repeatMode != 1 && hasNextEpisode(),
                                        autoNext || repeatMode == 2);
                        if (decision.action == IntroSkipEvaluator.ACTION_SEEK
                                && decision.targetMs >= 0L) {
                            player.seekTo((int) decision.targetMs);
                            danmu.seekSettled(decision.targetMs);
                            if (!decision.toastMessage.isEmpty()) {
                                a.toast(decision.toastMessage);
                            }
                        } else if (decision.action == IntroSkipEvaluator.ACTION_NEXT_EPISODE) {
                            if (!decision.toastMessage.isEmpty()) {
                                a.toast(decision.toastMessage);
                            }
                            if (stepNextEpisode(false)) {
                                return;
                            }
                        }
                        saveHistoryProgress(pos, dur, false);
                    } catch (Exception ignored) {
                    }
                    a.ui.postDelayed(this, 1000);
                }
            };

    private final boolean watchMode;
    private TextView formatLabel;
    private final LinearLayout topBar, bottomBar, shortDramaBtn, statusRow;
    private final FrameLayout collapseBtn, miniWinBtn, extBtn, castBtn, volBtn;
    private FrameLayout lock;
    private final TextView sdLabel;
    private final MobileIcons.IconView sdIcon;
    private boolean compact, hideNext;

    MobileInlinePlayer(MainActivity activity, FrameLayout hostSlot, Runnable onClosed) {
        watchMode = activity.current != null && activity.current.directWatch;
        INSTANCE_CREATION_COUNT.incrementAndGet();
        this.a = activity;
        this.hostSlot = hostSlot;
        this.onClosed = onClosed;

        final MobileTheme.Palette palette = MobileTheme.of(activity);
        int topInset = activity.statusBarHeight();
        int stageH = stageHeight(activity.windowWidth(), activity.windowHeight(), topInset);
        container = new FrameLayout(activity);
        container.setBackgroundColor(Color.BLACK);
        slotLp = new FrameLayout.LayoutParams(-1, stageH);
        hostSlot.removeAllViews();
        hostSlot.addView(container, slotLp);
        hostSlot.setVisibility(View.VISIBLE);

        videoArea =
                new FrameLayout(activity) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        if (!inSystemPip)
                            fitControls(
                                    MeasureSpec.getSize(widthSpec),
                                    MeasureSpec.getSize(heightSpec));
                        super.onMeasure(widthSpec, heightSpec);
                    }

                    @Override
                    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
                        int action = event.getActionMasked();
                        if (action == android.view.MotionEvent.ACTION_DOWN) {
                            touchingVideo = true;
                            a.ui.removeCallbacks(fadeChrome);
                        }
                        boolean handled = super.dispatchTouchEvent(event);
                        if (action == android.view.MotionEvent.ACTION_UP
                                || action == android.view.MotionEvent.ACTION_CANCEL
                                || !handled) {
                            touchingVideo = false;
                            scheduleChrome();
                        }
                        return handled;
                    }
                };
        vLp = new FrameLayout.LayoutParams(-1, Math.max(0, stageH - topInset), Gravity.BOTTOM);
        container.addView(videoArea, vLp);
        videoArea.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (closed) return;
                    if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                        v.post(this::applyInlineAspect);
                    }
                });
        sizeHost = activity.root;
        sizeListener =
                (view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                    if (closed || (r - l == oldR - oldL && b - t == oldB - oldT)) {
                        return;
                    }
                    if (inSystemPip) {
                        videoArea.post(this::applyInlineAspect);
                        return;
                    }
                    if (hasExplicitPostureBounds) return;
                    int inset = activity.statusBarHeight();
                    int height = stageHeight(r - l, b - t, inset);
                    if (slotLp.height == height && vLp.height == height - inset) return;
                    setBounds(-1, height, inset);
                };
        if (sizeHost != null) sizeHost.addOnLayoutChangeListener(sizeListener);

        boolean initialCompatible =
                PlaybackController.shouldUseCompatibleVideoOutput(
                        activity.prefs.getInt(
                                Prefs.VIDEO_OUTPUT, VideoOutput.defaultMode(activity)),
                        activity.prefs.getInt(Prefs.DECODER_MODE, 0) == 2,
                        MpvPlayer.isAvailable()
                                && activity.prefs.getInt(Prefs.PLAYER_ENGINE, 0)
                                        == PlaybackController.ENGINE_MPV);
        surfaceView = new VideoOutput(activity, initialCompatible);
        videoArea.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        danmu = new MobileInlineDanmu(activity, this, this::toggleInlineDanmu);
        videoArea.addView(danmu.layer, new FrameLayout.LayoutParams(-1, -1));

        subtitleView = new SubtitleOverlayView(activity);
        subtitleView.setUserDefaultStyle();
        subtitleView.setPadding(activity.dp(14), 0, activity.dp(14), activity.dp(4));
        applyInlineSubtitleStyle();
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM);
        subLp.bottomMargin = activity.dp(44);
        videoArea.addView(subtitleView, subLp);

        // Soft top & bottom gradient scrims aligned with fullscreen PlayerChrome
        View topScrim = new View(activity);
        topScrim.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0xB8000000, 0x3C000000, 0x00000000}));
        videoArea.addView(topScrim, new FrameLayout.LayoutParams(-1, activity.dp(64), Gravity.TOP));

        View bottomScrim = new View(activity);
        bottomScrim.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.BOTTOM_TOP,
                        new int[] {0xCC000000, 0x4A000000, 0x00000000}));
        videoArea.addView(
                bottomScrim, new FrameLayout.LayoutParams(-1, activity.dp(68), Gravity.BOTTOM));

        // Top bar: [IC_CHEVRON_DOWN] Title [IC_CAST] [IC_VOLUME] [IC_CLOSE]
        topBar = activity.row();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBaselineAligned(false);

        collapseBtn =
                buildInlineIconButton(
                        activity,
                        watchMode ? MobileIcons.IC_BACK : MobileIcons.IC_CHEVRON_DOWN,
                        17f,
                        watchMode ? "返回" : "收起小窗",
                        0x33000000,
                        watchMode ? activity::onBackPressed : this::closeWithTransition);
        topBar.addView(
                collapseBtn, new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)));

        titleLabel = activity.text("", 13f, Color.WHITE);
        titleLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleLabel.setSingleLine(true);
        titleLabel.setEllipsize(TextUtils.TruncateAt.END);
        titleLabel.setShadowLayer(activity.dp(3), 0, activity.dp(1), 0xAA000000);
        titleLabel.setPadding(activity.dp(8), 0, activity.dp(8), 0);
        topBar.addView(titleLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        miniWinBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_PIP,
                        15.5f,
                        "悬浮小窗",
                        0x33000000,
                        () -> {
                            if (!shrinkToFloatingMiniPlayer()) {
                                a.toast("视频画面就绪后即可切换悬浮小窗");
                            }
                        });
        miniWinBtn.setTag("inline-mini-window");
        LinearLayout.LayoutParams miniLp =
                new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32));
        miniLp.rightMargin = activity.dp(6);
        topBar.addView(miniWinBtn, miniLp);

        extBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_EXTERNAL,
                        15f,
                        "外部播放",
                        0x33000000,
                        () -> {
                            Cms.Episode target =
                                    resolvedEpisode != null ? resolvedEpisode : rawEpisode;
                            PlaybackController.launchExternalPlayer(a, video, target);
                        });
        LinearLayout.LayoutParams extLp =
                new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32));
        extLp.rightMargin = activity.dp(6);
        if (!watchMode) topBar.addView(extBtn, extLp);

        castBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_CAST,
                        16f,
                        "投屏",
                        0x33000000,
                        this::castActiveEpisode);
        castBtn.setTag("inline-cast");
        LinearLayout.LayoutParams castLp =
                new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32));
        castLp.rightMargin = activity.dp(6);
        if (activity.privateMode || activity.isCast()) {
            castBtn.setVisibility(View.GONE);
        }
        topBar.addView(castBtn, castLp);

        volBtn = new FrameLayout(activity);
        volBtn.setContentDescription("切换静音");
        volBtn.setBackground(activity.bg(0x33000000, 999));
        volumeIcon = MobileIcons.create(activity, MobileIcons.IC_VOLUME, 16f, Color.WHITE);
        volumeIcon.setStrokeWidthUnits(2.0f);
        volBtn.addView(
                volumeIcon,
                new FrameLayout.LayoutParams(activity.dp(16), activity.dp(16), Gravity.CENTER));
        MobileMotion.bindPress(volBtn, 0.92f);
        volBtn.setOnClickListener(v -> toggleInlineMute());
        LinearLayout.LayoutParams volLp =
                new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32));
        volLp.rightMargin = activity.dp(6);
        if (!watchMode) topBar.addView(volBtn, volLp);

        FrameLayout closeBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_CLOSE,
                        15f,
                        "关闭小窗",
                        0x33000000,
                        this::closeWithTransition);
        if (watchMode) {
            FrameLayout more =
                    buildInlineIconButton(
                            activity,
                            MobileIcons.IC_PLAYER_SETTINGS,
                            18f,
                            "播放设置",
                            0x33000000,
                            () -> {
                                View target = a.root.findViewWithTag("watch-options");
                                if (target != null) target.performClick();
                            });
            topBar.addView(more, new LinearLayout.LayoutParams(activity.dp(36), activity.dp(36)));
        } else
            topBar.addView(
                    closeBtn, new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)));

        videoArea.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // Show a card only when the user can act on a playback failure.
        loadingCard = activity.vertical();
        loadingCard.setGravity(Gravity.CENTER_HORIZONTAL);
        loadingCard.setPadding(activity.dp(14), activity.dp(9), activity.dp(16), activity.dp(9));
        GradientDrawable loadBg =
                activity.bg(activity.isReducedTransparency() ? 0xEE141720 : 0xCC141720, 18);
        loadBg.setStroke(MobileTheme.hairlinePx(activity), 0x2EFFFFFF);
        loadingCard.setBackground(loadBg);

        statusRow = activity.row();
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusLabel = activity.text("", 12f, 0xFFF3F5F9);
        statusLabel.setSingleLine(false);
        statusLabel.setMaxLines(2);
        statusLabel.setEllipsize(TextUtils.TruncateAt.END);
        statusLabel.setMaxWidth(activity.dp(240));
        statusRow.addView(statusLabel, new LinearLayout.LayoutParams(-2, -2));
        loadingCard.addView(statusRow, new LinearLayout.LayoutParams(-2, -2));

        retryBtn = activity.row();
        retryBtn.setTag("inline-retry-pill");
        retryBtn.setGravity(Gravity.CENTER_VERTICAL);
        retryBtn.setPadding(activity.dp(12), activity.dp(5), activity.dp(12), activity.dp(5));
        retryBtn.setBackground(activity.bg(palette.accent, 999));
        MobileIcons.IconView retryIc =
                MobileIcons.create(activity, MobileIcons.IC_REFRESH, 13f, palette.accentOnFill);
        retryIc.setStrokeWidthUnits(2.1f);
        LinearLayout.LayoutParams ricLp =
                new LinearLayout.LayoutParams(activity.dp(13), activity.dp(13));
        ricLp.rightMargin = activity.dp(5);
        retryBtn.addView(retryIc, ricLp);
        retryLbl = activity.text("点击重试", 11.5f, palette.accentOnFill);
        retryLbl.setTypeface(null, Typeface.BOLD);
        retryLbl.setIncludeFontPadding(false);
        retryLbl.setSingleLine(true);
        retryLbl.setEllipsize(TextUtils.TruncateAt.END);
        retryBtn.addView(retryLbl, new LinearLayout.LayoutParams(-2, -2));
        MobileMotion.bindPress(retryBtn, 0.92f);
        retryBtn.setOnClickListener(v -> retryInlineLoad());
        retryBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-2, -2);
        rLp.topMargin = activity.dp(8);
        loadingCard.addView(retryBtn, rLp);

        loadingCard.setVisibility(View.GONE);
        videoArea.addView(loadingCard, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // Center frosted Play button (shown when prepared & paused)
        centerPlayBtn = new FrameLayout(activity);
        centerPlayBtn.setContentDescription("继续播放");
        GradientDrawable cpBg =
                activity.bg(activity.isReducedTransparency() ? 0xDC141720 : 0x94141720, 999);
        cpBg.setStroke(MobileTheme.hairlinePx(activity), 0x36FFFFFF);
        centerPlayBtn.setBackground(cpBg);
        MobileIcons.IconView centerPlayIcon =
                MobileIcons.create(activity, MobileIcons.IC_PLAY, 22f, Color.WHITE);
        centerPlayIcon.setStrokeWidthUnits(2.1f);
        FrameLayout.LayoutParams cpiLp =
                new FrameLayout.LayoutParams(activity.dp(22), activity.dp(22), Gravity.CENTER);
        cpiLp.leftMargin = activity.dp(1.5f);
        centerPlayBtn.addView(centerPlayIcon, cpiLp);
        MobileMotion.bindPress(centerPlayBtn, 0.92f);
        centerPlayBtn.setOnClickListener(v -> togglePlayPause());
        centerPlayBtn.setVisibility(View.GONE);
        videoArea.addView(
                centerPlayBtn,
                new FrameLayout.LayoutParams(activity.dp(48), activity.dp(48), Gravity.CENTER));

        // Bottom unified vector transport bar: [Play/Pause] [NextEp] [elapsed] [SeekBar] [total]
        // [Danmu] [Short drama] [Fullscreen]
        bottomBar = activity.row();
        bottomBar.setBaselineAligned(false);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);

        playPauseBtn = new FrameLayout(activity);
        playPauseBtn.setContentDescription("播放或暂停");
        playPauseIcon = MobileIcons.create(activity, MobileIcons.IC_PAUSE, 17f, Color.WHITE);
        playPauseIcon.setStrokeWidthUnits(2.1f);
        playPauseBtn.addView(
                playPauseIcon,
                new FrameLayout.LayoutParams(activity.dp(17), activity.dp(17), Gravity.CENTER));
        MobileMotion.bindPress(playPauseBtn, 0.92f);
        playPauseBtn.setOnClickListener(v -> togglePlayPause());
        bottomBar.addView(
                playPauseBtn, new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)));

        nextEpBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_NEXT_EP,
                        16f,
                        "下一集",
                        0x00000000,
                        () -> stepNextEpisode(true));
        nextEpBtn.setVisibility(View.GONE);
        bottomBar.addView(
                nextEpBtn, new LinearLayout.LayoutParams(activity.dp(30), activity.dp(30)));

        elapsedLabel = activity.text("00:00", 10.5f, 0xFFF3F5F9);
        elapsedLabel.setFontFeatureSettings("tnum");
        elapsedLabel.setIncludeFontPadding(false);
        elapsedLabel.setSingleLine(true);
        elapsedLabel.setPadding(activity.dp(4), 0, activity.dp(6), 0);
        bottomBar.addView(elapsedLabel, new LinearLayout.LayoutParams(-2, -2));

        seekBar = new SeekBar(activity);
        if (Build.VERSION.SDK_INT >= 29) {
            seekBar.setMinHeight(0);
        }
        seekBar.setMinimumHeight(0);
        styleInlineSeekBar(activity, seekBar, palette.accent);
        seekBar.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar b, int progress, boolean fromUser) {
                        if (fromUser && player != null && prepared) {
                            updateInlineTimeLabels(progress, player.getDuration());
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar b) {
                        userSeeking = true;
                        MobileVodRecovery.suspend(player);
                        danmu.seekStarted();
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar b) {
                        userSeeking = false;
                        if (player != null && prepared) {
                            int target = b.getProgress();
                            MobileVodRecovery.userSeek(a, player);
                            if (!a.privateMode
                                    && !a.switchingPrivacy
                                    && site != null
                                    && video != null
                                    && activeLine != null
                                    && rawEpisode != null
                                    && activeLine.episodes != null) {
                                WatchHistory.Entry entry = new WatchHistory.Entry();
                                entry.site = site.key;
                                entry.id = video.id;
                                entry.episode = rawEpisode.name;
                                entry.index = resolveEpisodeIndex(activeLine, rawEpisode);
                                resumeFloor = 0;
                                ViewingLibrary.userSeek(a, entry, target);
                            }
                            MoviePlayer seekingPlayer = player;
                            long seekingEpisode = episodeToken;
                            player.seekToFast(target);
                            danmu.seekSettled(target);
                            a.ui.postDelayed(
                                    () -> {
                                        if (closed
                                                || !prepared
                                                || player != seekingPlayer
                                                || episodeToken != seekingEpisode
                                                || a.privateMode
                                                || a.switchingPrivacy) return;
                                        int position = seekingPlayer.getCurrentPosition();
                                        int duration = seekingPlayer.getDuration();
                                        if (duration > 0
                                                && Math.abs((long) position - target) <= 3000) {
                                            saveHistoryProgress(
                                                    Math.max(0, position), duration, true);
                                        }
                                    },
                                    300);
                        }
                    }
                });
        bottomBar.addView(seekBar, new LinearLayout.LayoutParams(0, activity.dp(26), 1f));

        totalLabel = activity.text("--:--", 10.5f, 0xB8F3F5F9);
        totalLabel.setFontFeatureSettings("tnum");
        totalLabel.setIncludeFontPadding(false);
        totalLabel.setSingleLine(true);
        totalLabel.setPadding(activity.dp(6), 0, activity.dp(4), 0);
        bottomBar.addView(totalLabel, new LinearLayout.LayoutParams(-2, -2));
        if (watchMode) {
            formatLabel = activity.text("", 11, Color.WHITE);
            formatLabel.setTypeface(Typeface.DEFAULT_BOLD);
            formatLabel.setGravity(Gravity.CENTER);
            formatLabel.setContentDescription("视频分辨率");
            formatLabel.setSingleLine(true);
            bottomBar.addView(formatLabel, new LinearLayout.LayoutParams(-2, activity.dp(32)));
        }

        int toggles =
                activity.mobilePrefs()
                        .getInt(Prefs.MOBILE_HUD_TOGGLES, MobilePlayerHudButtons.TOGGLE_ALL);
        if (MobilePlayerHudButtons.isToggleEnabled(
                toggles, MobilePlayerHudButtons.TOGGLE_LEFT_DANMAKU)) {
            bottomBar.addView(
                    danmu.toggle, new LinearLayout.LayoutParams(activity.dp(30), activity.dp(30)));
        }

        shortDramaBtn = activity.row();
        shortDramaBtn.setTag("inline-short-drama");
        shortDramaBtn.setContentDescription("短剧模式");
        shortDramaBtn.setGravity(Gravity.CENTER_VERTICAL);
        shortDramaBtn.setPadding(activity.dp(8), 0, activity.dp(8), 0);
        GradientDrawable sdBg = activity.bg(0x2EFFFFFF, 999);
        sdBg.setStroke(MobileTheme.hairlinePx(activity), 0x48FFFFFF);
        shortDramaBtn.setBackground(sdBg);
        sdIcon = MobileIcons.create(activity, MobileIcons.IC_SHORT_DRAMA, 13.5f, Color.WHITE);
        sdIcon.setStrokeWidthUnits(1.9f);
        LinearLayout.LayoutParams sdiLp =
                new LinearLayout.LayoutParams(activity.dp(13.5f), activity.dp(13.5f));
        sdiLp.rightMargin = activity.dp(3.5f);
        shortDramaBtn.addView(sdIcon, sdiLp);
        sdLabel = activity.text("短剧", 11f, Color.WHITE);
        sdLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        sdLabel.setIncludeFontPadding(false);
        sdLabel.setSingleLine(true);
        shortDramaBtn.addView(sdLabel, new LinearLayout.LayoutParams(-2, -2));
        MobileMotion.bindPress(shortDramaBtn, 0.92f);
        shortDramaBtn.setOnClickListener(v -> expandToShortDramaMode());
        LinearLayout.LayoutParams sdBtnLp = new LinearLayout.LayoutParams(-2, activity.dp(26));
        sdBtnLp.rightMargin = activity.dp(4);
        if (!watchMode) bottomBar.addView(shortDramaBtn, sdBtnLp);

        FrameLayout expandBtn =
                buildInlineIconButton(
                        activity,
                        MobileIcons.IC_FULLSCREEN,
                        17f,
                        "横屏全屏",
                        0x00000000,
                        this::expandToFullscreen);
        bottomBar.addView(
                expandBtn, new LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)));

        videoArea.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        danmu.viewport = new DanmuViewport(topBar, bottomBar, null, subtitleView);

        chrome = new View[] {topScrim, bottomScrim, topBar, bottomBar};
        if (MobilePlayerHudButtons.isToggleEnabled(
                toggles, MobilePlayerHudButtons.TOGGLE_LEFT_LOCK)) {
            FrameLayout shield = lockShield = new FrameLayout(activity);
            shield.setClickable(true);
            shield.setVisibility(View.GONE);
            videoArea.addView(shield, new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams lockParams =
                    new FrameLayout.LayoutParams(
                            activity.dp(44),
                            activity.dp(44),
                            Gravity.LEFT | Gravity.CENTER_VERTICAL);
            lockParams.leftMargin = activity.dp(8);
            lock =
                    buildInlineIconButton(
                            activity,
                            MobileIcons.IC_UNLOCK,
                            18f,
                            "锁定屏幕",
                            0x99000000,
                            () -> {
                                chromeLocked = true;
                                showChrome(false, false);
                                shield.setVisibility(View.VISIBLE);
                                shield.bringToFront();
                            });
            videoArea.addView(lock, lockParams);
            chrome = new View[] {topScrim, bottomScrim, topBar, bottomBar, lock};
            FrameLayout unlock =
                    buildInlineIconButton(
                            activity,
                            MobileIcons.IC_LOCK,
                            18f,
                            "解锁播放器",
                            0xDD151820,
                            () -> {
                                shield.setVisibility(View.GONE);
                                chromeLocked = false;
                                showChrome(true, true);
                            });
            shield.addView(unlock, new FrameLayout.LayoutParams(lockParams));
        }

        videoArea.setOnClickListener(
                v -> {
                    if (closed || chromeLocked || inSystemPip) return;
                    if (!chromeShown || (chromePlaying && !loadingCardShown))
                        showChrome(!chromeShown, true);
                    else togglePlayPause();
                });

        bindSurfaceListener(surfaceView);
    }

    // Measure the actual video viewport. The Activity may still report the old orientation
    // during a handoff, or be wider than the pane that owns the player.
    private void fitControls(int width, int height) {
        boolean shortVideo = height < a.dp(144);
        boolean single = height < a.dp(44) + a.dp(36);
        boolean tight = width < a.dp(280);
        int pad = single ? a.dp(2) : shortVideo || tight ? a.dp(4) : a.dp(10);
        int lockWidth = lock != null && shortVideo ? a.dp(44) : 0;
        if (!watchMode && tight && !single) pad = 0;
        int split = single ? 2 * pad + a.dp(32) + lockWidth + a.dp(watchMode ? 36 : 32) : 0;
        if (compact != shortVideo) {
            compact = shortVideo;
            snapInlineVisibility(centerPlayBtn, centerPlayShown && !compact);
        }

        // Keep the lock out of the back and transport hit boxes. In the shortest slots
        // the two bars share a row, with the seek track taking all remaining width.
        if (lock != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) lock.getLayoutParams();
            lp.gravity =
                    Gravity.LEFT | (shortVideo && !single ? Gravity.TOP : Gravity.CENTER_VERTICAL);
            lp.leftMargin = shortVideo ? pad + a.dp(32) : a.dp(8);
            ((LinearLayout.LayoutParams) collapseBtn.getLayoutParams()).rightMargin = lockWidth;
        }
        FrameLayout.LayoutParams top = (FrameLayout.LayoutParams) topBar.getLayoutParams();
        FrameLayout.LayoutParams bottom = (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
        top.gravity = Gravity.LEFT | (single ? Gravity.CENTER_VERTICAL : Gravity.TOP);
        top.width = single ? split : -1;
        top.height = shortVideo ? a.dp(44) : -2;
        bottom.gravity = Gravity.LEFT | (single ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM);
        bottom.leftMargin = split;
        bottom.height = shortVideo ? a.dp(36) : -2;
        topBar.setPadding(pad, shortVideo ? 0 : a.dp(8), pad, shortVideo ? 0 : a.dp(6));
        int edge = single ? a.dp(2) : a.dp(8);
        bottomBar.setPadding(edge, shortVideo ? 0 : a.dp(4), edge, shortVideo ? 0 : a.dp(6));

        boolean status = shortVideo && loadingCard.getVisibility() == View.VISIBLE;
        int toolWidth = watchMode ? a.dp(156) : tight ? 6 * a.dp(32) : a.dp(216);
        boolean tools = !single && !status && width - lockWidth >= toolWidth;
        if (!watchMode) {
            int gap = tight ? 0 : a.dp(6);
            ((LinearLayout.LayoutParams) miniWinBtn.getLayoutParams()).rightMargin = gap;
            ((LinearLayout.LayoutParams) extBtn.getLayoutParams()).rightMargin = gap;
            ((LinearLayout.LayoutParams) castBtn.getLayoutParams()).rightMargin = gap;
            ((LinearLayout.LayoutParams) volBtn.getLayoutParams()).rightMargin = gap;
        }
        miniWinBtn.setVisibility(tools ? View.VISIBLE : View.GONE);
        castBtn.setVisibility(tools && !a.privateMode && !a.isCast() ? View.VISIBLE : View.GONE);
        extBtn.setVisibility(tools ? View.VISIBLE : View.GONE);
        volBtn.setVisibility(tools ? View.VISIBLE : View.GONE);
        titleLabel.setVisibility(single ? View.GONE : status ? View.INVISIBLE : View.VISIBLE);
        int available = width - split;
        float scale = a.getResources().getConfiguration().fontScale;
        boolean hide = single || width < a.dp(watchMode ? 470 : 270);
        if (hideNext != hide) {
            hideNext = hide;
            snapInlineVisibility(nextEpBtn, nextEpShown && !hideNext);
        }
        danmu.toggle.setVisibility(
                available >= a.dp(180) && !(single && status) ? View.VISIBLE : View.GONE);
        shortDramaBtn.setVisibility(single ? View.GONE : View.VISIBLE);
        sdLabel.setVisibility(width < a.dp(410) ? View.GONE : View.VISIBLE);
        ((LinearLayout.LayoutParams) sdIcon.getLayoutParams()).rightMargin =
                width < a.dp(410) ? 0 : a.dp(3.5f);
        elapsedLabel.setVisibility(
                !single && width >= a.dp((watchMode ? 190 : 260) + 60 * scale)
                        ? View.VISIBLE
                        : View.GONE);
        totalLabel.setVisibility(
                !single && width >= a.dp(340 + 110 * Math.max(0f, scale - 1f))
                        ? View.VISIBLE
                        : View.GONE);
        if (formatLabel != null)
            formatLabel.setVisibility(!single && width >= a.dp(355) ? View.VISIBLE : View.GONE);

        // Leave back, settings and fullscreen available during a retry. Use the title
        // lane, or the transport lane in a single row, instead of covering the buttons.
        int transport = single && status ? View.GONE : View.VISIBLE;
        playPauseBtn.setVisibility(transport);
        seekBar.setVisibility(transport);
        if (loadingCard.getVisibility() == View.VISIBLE) {
            int left = single ? split : shortVideo ? pad + a.dp(32) + lockWidth : a.dp(54);
            int right = single ? edge + a.dp(32) : shortVideo ? pad + a.dp(watchMode ? 36 : 32) : 0;
            fitStatus(width, height, left, right, shortVideo && !single);
        }
    }

    private void fitStatus(int width, int height, int left, int right, boolean inTitle) {
        boolean row =
                height < a.dp(156 + 48 * a.getResources().getConfiguration().fontScale)
                        || width < a.dp(384);
        FrameLayout.LayoutParams card = (FrameLayout.LayoutParams) loadingCard.getLayoutParams();
        card.gravity =
                row
                        ? Gravity.LEFT | (inTitle ? Gravity.TOP : Gravity.CENTER_VERTICAL)
                        : Gravity.CENTER;
        card.width = row ? -1 : -2;
        card.height = row ? a.dp(44) : -2;
        card.leftMargin = row ? left : 0;
        card.rightMargin = row ? right : 0;
        loadingCard.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        loadingCard.setGravity(Gravity.CENTER);
        loadingCard.setPadding(
                a.dp(row ? 2 : 14), a.dp(row ? 0 : 9), a.dp(row ? 2 : 16), a.dp(row ? 0 : 9));
        LinearLayout.LayoutParams text = (LinearLayout.LayoutParams) statusRow.getLayoutParams();
        text.width = row ? 0 : -2;
        text.weight = row ? 1 : 0;
        ((LinearLayout.LayoutParams) retryBtn.getLayoutParams()).topMargin = row ? 0 : a.dp(8);
        int lines = row ? 1 : 2;
        if (statusLabel.getMaxLines() != lines) statusLabel.setMaxLines(lines);
        int maxWidth = row ? Math.max(a.dp(24), width - left - right - a.dp(48)) : a.dp(240);
        if (retryLbl.getMaxWidth() != maxWidth) retryLbl.setMaxWidth(maxWidth);
    }

    private void bindSurfaceListener(VideoOutput output) {
        if (output == null) return;
        output.listen(
                new VideoOutput.Listener() {
                    @Override
                    public void available(Surface value) {
                        if (surfaceView != output) return;
                        renderSurface = value;
                        if (output.getWidth() > 0 && output.getHeight() > 0) {
                            surfaceWidth = output.getWidth();
                            surfaceHeight = output.getHeight();
                        }
                        if (player != null) {
                            if (surfaceWidth > 0 && surfaceHeight > 0) {
                                player.setSurfaceSize(surfaceWidth, surfaceHeight);
                            }
                            player.setSurface(value);
                            applyInlineAspect();
                            updateInlineHdr(player, player.isHdrVideo());
                        } else if (!closed
                                && !playbackErrored
                                && !completed
                                && resolvedEpisode != null) {
                            startResolvedStream();
                        }
                    }

                    @Override
                    public void resized(int width, int height) {
                        if (surfaceView != output) return;
                        surfaceWidth = width;
                        surfaceHeight = height;
                        if (player != null) player.setSurfaceSize(width, height);
                    }

                    @Override
                    public void framePresented() {
                        if (surfaceView == output && player != null) {
                            player.onSurfaceFramePresented();
                        }
                    }

                    @Override
                    public void visibilityChanged(boolean visible) {
                        if (surfaceView == output && player != null) {
                            player.onSurfaceVisibilityChanged(visible);
                        }
                    }

                    @Override
                    public void destroyed() {
                        if (surfaceView != output) return;
                        renderSurface = null;
                        if (player != null) {
                            player.setSurface(null);
                            if (!allowBackgroundAudio()) {
                                pausedForBackground = true;
                                pause();
                            }
                        }
                    }
                });
    }

    VideoOutput.RetainedSurface preserveTextureForReparent() {
        if (closed || !VideoOutput.canTransferTexture(player) || surfaceView == null) return null;
        return surfaceView.detachTextureForHandoff();
    }

    void restoreTextureAfterReparent(VideoOutput.RetainedSurface retained) {
        if (retained == null) return;
        if (closed || player == null) {
            retained.releaseIfUnconsumed();
            return;
        }
        if (retained.isReadyForAdoption()) {
            VideoOutput adopted = new VideoOutput(a, true, retained);
            if (retained.isConsumed()) {
                replaceSurfaceOutput(adopted, true);
                if (surfaceView != null) {
                    surfaceView.setHdrContent(player.isHdrVideo());
                }
            } else {
                try {
                    player.setSurface(null);
                } catch (Throwable ignored) {
                }
                retained.releaseIfUnconsumed();
                replaceSurfaceOutput(adopted, false);
            }
        } else {
            try {
                player.setSurface(null);
            } catch (Throwable ignored) {
            }
            retained.releaseIfUnconsumed();
        }
    }

    static boolean shouldSwitchInlineToSurfaceView(
            int sdkInt,
            boolean isMpv,
            boolean isSystemPlayer,
            boolean miniMode,
            boolean inSystemPip,
            boolean currentlyUsesSurfaceView,
            int videoOutputPref,
            boolean softwareDecodeActive) {
        if (sdkInt < 24) return false;
        if (sdkInt < 26 && isSystemPlayer) return false;
        if (isMpv || miniMode || inSystemPip || currentlyUsesSurfaceView) return false;
        return !PlaybackController.shouldUseCompatibleVideoOutput(
                videoOutputPref, softwareDecodeActive, false);
    }

    private void replaceSurfaceOutput(VideoOutput replacement, boolean preserveAttachedSurface) {
        if (replacement == null || videoArea == null) return;
        VideoOutput old = surfaceView;
        if (old != null) {
            if (!preserveAttachedSurface && player != null) {
                try {
                    player.setSurface(null);
                } catch (Throwable ignored) {
                }
            }
            old.listen(null);
            if (old.getParent() == videoArea) {
                videoArea.removeView(old);
            }
            if (!preserveAttachedSurface) {
                old.release();
            }
        }
        renderSurface = null;
        surfaceView = replacement;
        videoArea.addView(replacement, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        bindSurfaceListener(replacement);
        applyInlineAspect();
    }

    /**
     * Pure-JVM aspect plan for the inline mini-player that preserves the previous bounded aspect
     * box across episode switches until the new episode's decoder reports real dimensions,
     * preventing portrait short dramas from flashing or getting stuck stretched to full 16:9 width
     * when {@code onPrepared} runs ahead of {@code onVideoSizeChanged}.
     */
    static VideoAspectPolicy.LayoutPlan resolveInlineAspectPlan(
            int stageW,
            int stageH,
            int videoW,
            int videoH,
            int rawMode,
            boolean isMpv,
            boolean usesSurfaceView,
            int currentViewW,
            int currentViewH) {
        int mode = VideoAspectPolicy.clampMode(rawMode);
        if (!isMpv
                && mode == VideoAspectPolicy.MODE_FIT
                && (videoW <= 0 || videoH <= 0)
                && stageW > 0
                && stageH > 0
                && currentViewW > 0
                && currentViewH > 0
                && currentViewW <= stageW
                && currentViewH <= stageH) {
            return new VideoAspectPolicy.LayoutPlan(
                    currentViewW, currentViewH, false, 1f, 1f, VideoAspectPolicy.MODE_FIT);
        }
        return VideoAspectPolicy.compute(
                stageW, stageH, videoW, videoH, mode, isMpv, usesSurfaceView);
    }

    private void applyInlineAspect() {
        if (closed || surfaceView == null || videoArea == null) return;
        int stageW = videoArea.getWidth();
        int stageH = videoArea.getHeight();
        if (inSystemPip && a.root != null && a.root.getWidth() > 0 && a.root.getHeight() > 0) {
            stageW = stageW > 0 ? Math.min(stageW, a.root.getWidth()) : a.root.getWidth();
            stageH = stageH > 0 ? Math.min(stageH, a.root.getHeight()) : a.root.getHeight();
        }
        int vw =
                inlineVideoWidth > 0
                        ? inlineVideoWidth
                        : (player != null ? player.getVideoWidth() : 0);
        int vh =
                inlineVideoHeight > 0
                        ? inlineVideoHeight
                        : (player != null ? player.getVideoHeight() : 0);
        if (vw > 0 && vh > 0) {
            inlineVideoWidth = vw;
            inlineVideoHeight = vh;
        }
        int mode = VideoAspectPolicy.clampMode(a.prefs.getInt(Prefs.ASPECT, 0));
        boolean isMpv = player instanceof MpvPlayer;
        if (stageW <= 0 || stageH <= 0) {
            if (isMpv && player != null) {
                player.setAspectMode(mode);
            }
            return;
        }
        ViewGroup.LayoutParams curLp = surfaceView.getLayoutParams();
        int curW =
                curLp != null && curLp.width > 0
                        ? curLp.width
                        : (surfaceView.getWidth() > 0 ? surfaceView.getWidth() : 0);
        int curH =
                curLp != null && curLp.height > 0
                        ? curLp.height
                        : (surfaceView.getHeight() > 0 ? surfaceView.getHeight() : 0);
        VideoAspectPolicy.LayoutPlan plan =
                resolveInlineAspectPlan(
                        stageW,
                        stageH,
                        vw,
                        vh,
                        mode,
                        isMpv,
                        surfaceView.usesSurfaceView(),
                        curW,
                        curH);
        if (plan == null) return;
        if (player != null) {
            player.setAspectMode(plan.playerAspectMode);
            if (isMpv) {
                surfaceWidth = plan.viewWidth;
                surfaceHeight = plan.viewHeight;
                player.setSurfaceSize(plan.viewWidth, plan.viewHeight);
            }
        }
        surfaceView.setCropScale(plan.textureScaleX, plan.textureScaleY);
        boolean lpMismatch =
                !(curLp instanceof FrameLayout.LayoutParams)
                        || curLp.width != plan.viewWidth
                        || curLp.height != plan.viewHeight
                        || ((FrameLayout.LayoutParams) curLp).gravity != Gravity.CENTER;
        boolean measuredMismatch =
                surfaceView.getWidth() > 0
                        && surfaceView.getHeight() > 0
                        && (surfaceView.getWidth() != plan.viewWidth
                                || surfaceView.getHeight() != plan.viewHeight);
        if (lpMismatch || measuredMismatch) {
            surfaceView.setLayoutParams(
                    new FrameLayout.LayoutParams(plan.viewWidth, plan.viewHeight, Gravity.CENTER));
            if (videoArea.isInLayout() || surfaceView.isInLayout()) {
                videoArea.post(
                        () -> {
                            if (closed || surfaceView == null || videoArea == null) return;
                            surfaceView.requestLayout();
                            videoArea.requestLayout();
                        });
            }
        }
        if (subtitleView != null) {
            int vpLeft = (stageW - plan.viewWidth) / 2;
            int vpTop = (stageH - plan.viewHeight) / 2;
            subtitleView.setVideoViewport(vpLeft, vpTop, plan.viewWidth, plan.viewHeight);
        }
    }

    private static FrameLayout buildInlineIconButton(
            MainActivity activity,
            int icon,
            float sizeDp,
            String desc,
            int circleBg,
            Runnable onClick) {
        FrameLayout btn = new FrameLayout(activity);
        btn.setContentDescription(desc);
        if (circleBg != 0) {
            btn.setBackground(activity.bg(circleBg, 999));
        }
        MobileIcons.IconView iv = MobileIcons.create(activity, icon, sizeDp, Color.WHITE);
        iv.setStrokeWidthUnits(2.0f);
        int px = activity.dp(sizeDp);
        btn.addView(iv, new FrameLayout.LayoutParams(px, px, Gravity.CENTER));
        MobileMotion.bindPress(btn, 0.92f);
        btn.setOnClickListener(
                v -> {
                    if (onClick != null) onClick.run();
                });
        return btn;
    }

    private static void styleInlineSeekBar(MainActivity activity, SeekBar bar, int accent) {
        final int barH = Math.max(2, activity.dp(2.6f));
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(0x3DFFFFFF);
        trackBg.setCornerRadius(barH * 0.5f);
        GradientDrawable secBg = new GradientDrawable();
        secBg.setColor(0x64FFFFFF);
        secBg.setCornerRadius(barH * 0.5f);
        GradientDrawable progBg = new GradientDrawable();
        progBg.setColor(accent);
        progBg.setCornerRadius(barH * 0.5f);
        Drawable[] layers =
                new Drawable[] {
                    trackBg,
                    new ClipDrawable(secBg, Gravity.LEFT, ClipDrawable.HORIZONTAL),
                    new ClipDrawable(progBg, Gravity.LEFT, ClipDrawable.HORIZONTAL)
                };
        LayerDrawable ld =
                new LayerDrawable(layers) {
                    @Override
                    protected void onBoundsChange(Rect bounds) {
                        int cy = bounds.centerY();
                        int top = cy - barH / 2;
                        int bottom = top + barH;
                        for (int i = 0; i < getNumberOfLayers(); i++) {
                            getDrawable(i).setBounds(bounds.left, top, bounds.right, bottom);
                        }
                    }
                };
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.secondaryProgress);
        ld.setId(2, android.R.id.progress);
        bar.setProgressDrawable(ld);

        int thumbSize = activity.dp(11);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setSize(thumbSize, thumbSize);
        thumb.setColor(Color.WHITE);
        thumb.setStroke(activity.dp(1.5f), MobileTheme.withAlpha(accent, 0x66));
        bar.setThumb(thumb);
        bar.setThumbOffset(0);
        if (Build.VERSION.SDK_INT >= 21) {
            bar.setSplitTrack(false);
        }
        int padH = activity.dp(5);
        bar.setPadding(padH, 0, padH, 0);
    }

    private void updateInlineTimeLabels(int posMs, int durMs) {
        if (formatLabel != null) {
            int h = player == null || !prepared ? 0 : player.getVideoHeight();
            String format = h > 0 ? WatchSpecs.resolution(player.getVideoWidth(), h) : "";
            if (!format.contentEquals(formatLabel.getText())) formatLabel.setText(format);
        }
        if (elapsedLabel != null) {
            elapsedLabel.setText(PlaybackController.formatTime(Math.max(0, posMs)));
        }
        if (totalLabel != null) {
            totalLabel.setText(durMs > 0 ? PlaybackController.formatTime(durMs) : "--:--");
        }
    }

    private static void snapInlineVisibility(View view, boolean show) {
        view.animate().withEndAction(null).cancel();
        view.setAlpha(1f);
        view.setTranslationY(0f);
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void setCenterPlayVisible(boolean show) {
        if (centerPlayBtn == null) return;
        if (compact || inSystemPip) {
            centerPlayShown = show;
            snapInlineVisibility(centerPlayBtn, false);
            return;
        }
        if (centerPlayShown == show
                && centerPlayBtn.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            return;
        }
        centerPlayShown = show;
        if (UiCompat.isAttached(centerPlayBtn)) {
            MobileMotion.crossfadeVisibility(
                    centerPlayBtn, show, 0f, 0.92f, MotionTokens.DURATION_FAST_MS, true);
        } else {
            snapInlineVisibility(centerPlayBtn, show);
        }
    }

    private void setLoadingCardVisible(boolean show) {
        if (loadingCard == null) return;
        if (inSystemPip) {
            loadingCardShown = show;
            snapInlineVisibility(loadingCard, false);
            return;
        }
        if (loadingCardShown == show
                && loadingCard.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            return;
        }
        loadingCardShown = show;
        if (UiCompat.isAttached(loadingCard)) {
            MobileMotion.crossfadeVisibility(
                    loadingCard, show, 0f, 0.96f, MotionTokens.DURATION_FAST_MS, true);
        } else {
            snapInlineVisibility(loadingCard, show);
        }
    }

    private void setNextEpVisible(boolean show) {
        if (nextEpBtn == null) return;
        if (hideNext || inSystemPip) {
            nextEpShown = show;
            snapInlineVisibility(nextEpBtn, false);
            return;
        }
        if (nextEpShown == show && nextEpBtn.getVisibility() == (show ? View.VISIBLE : View.GONE)) {
            return;
        }
        nextEpShown = show;
        if (UiCompat.isAttached(nextEpBtn)) {
            MobileMotion.crossfadeVisibility(
                    nextEpBtn, show, 0f, 0.92f, MotionTokens.DURATION_FAST_MS, true);
        } else {
            snapInlineVisibility(nextEpBtn, show);
        }
    }

    private void retryInlineLoad() {
        if (closed) return;
        if (!ucSharePage.isEmpty()) {
            PlaybackController.openUcSharePage(a, ucSharePage);
            return;
        }
        if (retryFromSource || (resolvedEpisode != null && !streamDrive().isEmpty())) {
            if (site != null && video != null && activeLine != null && rawEpisode != null) {
                startEpisode(site, video, activeLine, rawEpisode, tmdbId, isTv, seasonNum, epNum);
                return;
            }
        }
        if (resolvedEpisode != null) {
            startResolvedStream();
        } else if (site != null && video != null && activeLine != null && rawEpisode != null) {
            a.clearPlaybackLoading();
            showInlineLoading("正在重新解析…");
            a.resolvePlayer(site, video, activeLine, rawEpisode);
        }
    }

    private boolean isBaiduDriveStream(Cms.Episode ep) {
        return ep != null
                && ep.url != null
                && activeLine != null
                && site != null
                && "csp_WoGGGuard".equalsIgnoreCase(site.api)
                && (FtyBaiduStream.matches(activeLine.name, ep.url)
                        || ep.url.startsWith("http://127.0.0.1:")
                                && ep.url.contains("do=" + FtyBaiduStream.ACTION + "&"));
    }

    String activeBlurayLeaseId() {
        return resolvedEpisode != null && resolvedEpisode.media != null
                ? resolvedEpisode.media.optString("_blurayLeaseId", "").trim()
                : "";
    }

    String activeCloudLeaseId() {
        return resolvedEpisode != null && resolvedEpisode.media != null
                ? resolvedEpisode.media.optString("_cloudLeaseId", "").trim()
                : "";
    }

    private String streamDrive() {
        String dk = activeLine == null ? "" : NetdiskStore.detectLineDriveKey(activeLine);
        if (!dk.isEmpty()) return dk;
        String rawUrl =
                resolvedEpisode != null && resolvedEpisode.url != null
                        ? resolvedEpisode.url
                        : (rawEpisode != null && rawEpisode.url != null ? rawEpisode.url : "");
        return NetdiskStore.detectDriveKeyFromLineName(rawUrl);
    }

    void offerUcSharePage(String page) {
        ucSharePage = page;
        retryLbl.setText("查看 UC 官方分享");
    }

    boolean isActiveForPip() {
        return !closed
                && !userPaused
                && !pausedForBackground
                && !completed
                && !playbackErrored
                && resolvedEpisode != null
                && PlaybackController.canHandoffLivePlayer(player, prepared);
    }

    android.util.Rational resolvePipAspectRatio() {
        int vw = inlineVideoWidth;
        int vh = inlineVideoHeight;
        if ((vw <= 0 || vh <= 0) && player != null && prepared) {
            try {
                vw = player.getVideoWidth();
                vh = player.getVideoHeight();
            } catch (Throwable ignored) {
            }
        }
        if (vw > 0 && vh > 0) {
            float r = vw / (float) vh;
            if (r >= 0.43f && r <= 2.38f) {
                return new android.util.Rational(vw, vh);
            }
            int clampedW = Math.round(Math.max(0.43f, Math.min(2.38f, r)) * 1000f);
            return new android.util.Rational(clampedW, 1000);
        }
        return new android.util.Rational(16, 9);
    }

    Rect getVideoScreenRect() {
        View target = surfaceView != null ? surfaceView : videoArea;
        if (closed || target == null || target.getWidth() <= 0 || target.getHeight() <= 0) {
            return null;
        }
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + target.getWidth(), loc[1] + target.getHeight());
    }

    void setSystemPipMode(boolean inPip) {
        if (closed || this.inSystemPip == inPip) return;
        this.inSystemPip = inPip;
        danmu.setPip(inPip);
        if (inPip) {
            a.ui.removeCallbacks(fadeChrome);
            for (View v : chrome) v.animate().withEndAction(null).cancel();
            pipHiddenViews.clear();
            pipHiddenVisibilities.clear();
            container.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            videoArea.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            if (surfaceView != null) {
                surfaceView.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            }
            if (subtitleView != null
                    && subtitleView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams sLp =
                        (FrameLayout.LayoutParams) subtitleView.getLayoutParams();
                sLp.bottomMargin = a.dp(6);
                subtitleView.setLayoutParams(sLp);
            }
            for (int i = 0; i < videoArea.getChildCount(); i++) {
                View child = videoArea.getChildAt(i);
                if (child != surfaceView
                        && child != danmu.layer
                        && child != subtitleView
                        && child.getVisibility() != View.GONE) {
                    pipHiddenViews.add(child);
                    pipHiddenVisibilities.add(child.getVisibility());
                    child.setVisibility(View.GONE);
                }
            }
            videoArea.post(this::applyInlineAspect);
        } else {
            container.setLayoutParams(slotLp);
            videoArea.setLayoutParams(vLp);
            if (subtitleView != null
                    && subtitleView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams sLp =
                        (FrameLayout.LayoutParams) subtitleView.getLayoutParams();
                sLp.bottomMargin = a.dp(44);
                subtitleView.setLayoutParams(sLp);
            }
            for (int i = 0; i < pipHiddenViews.size(); i++) {
                View child = pipHiddenViews.get(i);
                int vis = pipHiddenVisibilities.get(i);
                if (child != null) child.setVisibility(vis);
            }
            pipHiddenViews.clear();
            pipHiddenVisibilities.clear();
            if (loadingCard != null) {
                snapInlineVisibility(loadingCard, loadingCardShown);
            }
            if (nextEpBtn != null) {
                snapInlineVisibility(nextEpBtn, nextEpShown && !hideNext);
            }
            boolean nowPlaying = false;
            try {
                nowPlaying =
                        player != null
                                && prepared
                                && (player.isPlaying()
                                        || (!userPaused
                                                && !pausedForBackground
                                                && !completed
                                                && !playbackErrored));
            } catch (Throwable ignored) {
            }
            syncPlayPauseVisual(nowPlaying);
            videoArea.post(this::applyInlineAspect);
        }
    }

    void expandForPip() {
        if (isActiveForPip()) setSystemPipMode(true);
    }

    private boolean mayHideChrome() {
        return !closed
                && prepared
                && chromePlaying
                && !loadingCardShown
                && !playbackErrored
                && !userSeeking
                && !touchingVideo
                && !chromeLocked
                && !inSystemPip;
    }

    private void scheduleChrome() {
        a.ui.removeCallbacks(fadeChrome);
        if (chromeShown && mayHideChrome()) a.ui.postDelayed(fadeChrome, 3200L);
    }

    private void showChrome(boolean show, boolean animate) {
        a.ui.removeCallbacks(fadeChrome);
        if (closed || inSystemPip || chrome == null || (show && chromeLocked)) return;
        chromeShown = show;
        for (View v : chrome) {
            v.animate().withEndAction(null).cancel();
            if (!animate || !UiCompat.isAttached(v)) {
                v.setAlpha(1f);
                v.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
                continue;
            }
            if (show) {
                if (v.getVisibility() != View.VISIBLE) v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(150).start();
            } else {
                v.animate()
                        .alpha(0f)
                        .setDuration(220)
                        .withEndAction(
                                () -> {
                                    if (!chromeShown && !inSystemPip)
                                        v.setVisibility(View.INVISIBLE);
                                })
                        .start();
            }
        }
        if (show) scheduleChrome();
    }

    private void syncPlayPauseVisual(boolean playing) {
        if (!playing) updateBufferingStatus(false);
        chromePlaying = playing;
        showChrome(true, false);
        if (a != null && a.inlinePlayer == this) a.syncAutoPip();
        if (playPauseIcon != null) {
            playPauseIcon.setIcon(playing ? MobileIcons.IC_PAUSE : MobileIcons.IC_PLAY);
        }
        boolean showCenter = prepared && !playing && !loadingCardShown;
        setCenterPlayVisible(showCenter);
    }

    // The player can be prepared but waiting for a seek or a later segment.
    // Use the existing one-second ticker and keep the user's play intent intact.
    private void updateBufferingStatus(boolean waiting) {
        if (!waiting
                || closed
                || !prepared
                || player == null
                || !a.foreground
                || inSystemPip
                || userPaused
                || pausedForBackground
                || userSeeking
                || playbackErrored) {
            bufferingSince = 0;
            if (showingBuffering) {
                showingBuffering = false;
                setLoadingCardVisible(false);
                scheduleChrome();
            }
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (bufferingSince == 0) bufferingSince = now;
        if (!loadingCardShown && now - bufferingSince >= 1000L) {
            showingBuffering = true;
            statusLabel.setText("正在缓冲…");
            retryBtn.setVisibility(View.GONE);
            loadingCard.setClickable(false);
            setLoadingCardVisible(true);
        }
    }

    private void showInlineLoading(String message) {
        showingBuffering = false;
        bufferingSince = 0;
        chromePlaying = false;
        showChrome(true, false);
        ucSharePage = "";
        if (statusLabel != null) {
            statusLabel.setText(message == null ? "" : message);
        }
        if (retryBtn != null) {
            retryBtn.setVisibility(View.GONE);
        }
        if (loadingCard != null) {
            loadingCard.setClickable(false);
        }
        setLoadingCardVisible(true);
        setCenterPlayVisible(false);
    }

    private void showInlineFailure(String message) {
        showingBuffering = false;
        bufferingSince = 0;
        chromePlaying = false;
        chromeLocked = false;
        if (lockShield != null) lockShield.setVisibility(View.GONE);
        showChrome(true, false);
        danmu.cancel(site, video, rawEpisode);
        playbackErrored = true;
        ucSharePage = "";
        pendingExpandFullscreen = false;
        pendingExpandShortDrama = false;
        retryLbl.setText("点击重试");
        if (statusLabel != null) {
            statusLabel.setText(message);
        }
        if (retryBtn != null) {
            retryBtn.setVisibility(View.VISIBLE);
        }
        if (loadingCard != null) {
            loadingCard.setClickable(true);
        }
        setLoadingCardVisible(true);
        setCenterPlayVisible(false);
    }

    private void hideInlineStatus() {
        showingBuffering = false;
        bufferingSince = 0;
        ucSharePage = "";
        if (retryBtn != null) {
            retryBtn.setVisibility(View.GONE);
        }
        if (loadingCard != null) {
            loadingCard.setClickable(false);
        }
        setLoadingCardVisible(false);
    }

    void watchReplayOrToggle() {
        if (closed || a.inlinePlayer != this) return;
        if (playbackErrored) retryInlineLoad();
        else togglePlayPause();
    }

    void watchSpeed(float speed) {
        if (closed || a.inlinePlayer != this) return;
        a.prefs.edit().putFloat(Prefs.PLAY_SPEED, speed).apply();
        if (player != null && prepared) {
            player.setSpeed(speed);
            danmu.syncSpeed(player);
        }
    }

    void watchDanmu() {
        toggleInlineDanmu();
    }

    void watchMute() {
        if (!closed && a.inlinePlayer == this) toggleInlineMute();
    }

    void watchShortDrama() {
        if (!closed && a.inlinePlayer == this) expandToShortDramaMode();
    }

    void watchExternal() {
        if (!closed && a.inlinePlayer == this)
            PlaybackController.launchExternalPlayer(
                    a, video, resolvedEpisode == null ? rawEpisode : resolvedEpisode);
    }

    private void toggleInlineDanmu() {
        if (closed || a.inlinePlayer != this) return;
        boolean enabled = danmu.togglePreference(rawEpisode);
        if (watchMode) MobileDetailScreen.watchDanmuState(a, enabled);
        if (!enabled) {
            danmu.cancel(site, video, rawEpisode);
        } else if (prepared && player != null) {
            attachInlineDanmu(player.getCurrentPosition());
        } else if (!playbackErrored) {
            a.mobileDanmu.warm(site, video, activeLine, rawEpisode, Math.max(0, a.resumeAt));
        }
    }

    private void attachInlineDanmu(int position) {
        if (closed || !prepared || player == null || a.inlinePlayer != this) return;
        danmu.attach(
                player,
                site,
                video,
                activeLine,
                rawEpisode,
                resolvedEpisode,
                Math.max(0, position));
    }

    private void toggleInlineMute() {
        try {
            AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                am.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
                inlineMuted = am.isStreamMute(AudioManager.STREAM_MUSIC);
                if (volumeIcon != null) {
                    volumeIcon.setTint(inlineMuted ? 0x70FFFFFF : Color.WHITE);
                }
                a.toast(inlineMuted ? "已静音" : "已恢复声音");
            }
        } catch (Throwable ignored) {
        }
    }

    /** Pure policy check used across background/lock-screen/surface-destroy transitions. */
    static boolean shouldContinuePlaybackInBackground(
            boolean foreground, boolean inPip, boolean backgroundPlayPref) {
        return foreground || inPip || backgroundPlayPref;
    }

    private boolean allowBackgroundAudio() {
        boolean inPip = android.os.Build.VERSION.SDK_INT >= 24 && a.isInPictureInPictureMode();
        boolean bgPref = a.mobilePrefs().getBoolean(Prefs.BACKGROUND_PLAY, false);
        return shouldContinuePlaybackInBackground(a.foreground, inPip, bgPref);
    }

    static int resolveEpisodeIndex(Cms.Line line, Cms.Episode episode) {
        if (line == null || line.episodes == null || episode == null) return -1;
        int direct = line.episodes.indexOf(episode);
        if (direct >= 0) return direct;

        String name = episode.name == null ? "" : episode.name.trim();
        String url = episode.url == null ? "" : episode.url.trim();
        // A refreshed line may reuse a URL for multiple episodes or change signed URLs.
        // -1 means no match and -2 means more than one match. Never pick the first tie.
        int byName = -1, byUrl = -1, both = -1;
        for (int i = 0; i < line.episodes.size(); i++) {
            Cms.Episode item = line.episodes.get(i);
            if (item == null) continue;
            boolean sameName =
                    !name.isEmpty() && item.name != null && name.equals(item.name.trim());
            boolean sameUrl = !url.isEmpty() && item.url != null && url.equals(item.url.trim());
            if (sameName) byName = byName == -1 ? i : -2;
            if (sameUrl) byUrl = byUrl == -1 ? i : -2;
            if (sameName && sameUrl) both = both == -1 ? i : -2;
        }
        if (both >= 0) return both;
        if (byUrl >= 0 && byName == -1) return byUrl;
        if (byName >= 0 && byUrl == -1) return byName;
        return -1;
    }

    static int resolveNextEpisodeIndex(
            int currentIdx, int episodeCount, boolean autoNext, int repeatMode) {
        if (currentIdx < 0 || currentIdx >= episodeCount || repeatMode == 1) return -1;
        if (!autoNext && repeatMode != 2) return -1;
        if (currentIdx + 1 < episodeCount) return currentIdx + 1;
        return repeatMode == 2 ? 0 : -1;
    }

    private boolean hasNextEpisode() {
        int idx = resolveEpisodeIndex(activeLine, rawEpisode);
        return idx >= 0
                && activeLine.episodes.size() > 1
                && (idx + 1 < activeLine.episodes.size()
                        || a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 2);
    }

    void onActivityStop(boolean keepBgPlay) {
        flushHistoryProgress();
        if (!keepBgPlay) {
            pausedForBackground = true;
            userPaused = true;
            if (player != null) {
                MobileVodRecovery.suspend(player);
                // Always revoke playback intent even while buffering (when isPlaying() is false)
                // so completing the buffer in the background can never start audio output.
                try {
                    player.pause();
                } catch (Exception ignored) {
                }
                syncPlayPauseVisual(false);
            }
            if (a != null && a.ui != null) {
                a.ui.removeCallbacks(ticker);
            }
        } else if (player != null) {
            player.onSurfaceVisibilityChanged(false);
        }
    }

    void onActivityStart() {
        pausedForBackground = false;
        if (!closed && player != null) {
            player.onSurfaceVisibilityChanged(true);
        }
        if (!closed && player != null && prepared && player.isPlaying()) {
            syncPlayPauseVisual(true);
            a.ui.removeCallbacks(ticker);
            a.ui.post(ticker);
        }
    }

    boolean isClosed() {
        return closed;
    }

    String activeSiteKey() {
        return site != null && site.key != null ? site.key : "";
    }

    /**
     * Reparents and resizes this live inline player container into a posture-updated host slot
     * without destroying the active {@link MoviePlayer} engine or incrementing creation counters.
     */
    void rebindHostSlot(FrameLayout newSlot, int targetWidthPx, int targetHeightPx) {
        rebindHostSlot(newSlot, targetWidthPx, targetHeightPx, a.statusBarHeight());
    }

    void rebindHostSlot(
            FrameLayout newSlot, int targetWidthPx, int targetHeightPx, int topInsetPx) {
        if (closed || newSlot == null) return;
        FrameLayout prevSlot = this.hostSlot;
        if (prevSlot != null && prevSlot != newSlot) {
            prevSlot.setVisibility(View.GONE);
        }
        if (container.getParent() != newSlot) {
            if (container.getParent() instanceof ViewGroup) {
                ((ViewGroup) container.getParent()).removeView(container);
            }
            newSlot.removeAllViews();
            newSlot.addView(container, slotLp);
        }
        this.hostSlot = newSlot;
        newSlot.setVisibility(View.VISIBLE);
        hasExplicitPostureBounds = targetHeightPx > 0;
        int inset = Math.max(0, topInsetPx);
        if (!hasExplicitPostureBounds) {
            int w = targetWidthPx > 0 ? targetWidthPx : a.windowWidth();
            targetHeightPx = stageHeight(w, a.windowHeight(), inset);
        }
        setBounds(
                hasExplicitPostureBounds && targetWidthPx > 0 ? targetWidthPx : -1,
                targetHeightPx,
                inset);
        videoArea.post(this::applyInlineAspect);
    }

    private void setBounds(int width, int height, int inset) {
        slotLp.width = width;
        slotLp.height = height;
        vLp.height = Math.max(0, height - inset);
        if (!inSystemPip) {
            container.setLayoutParams(slotLp);
            videoArea.setLayoutParams(vLp);
        }
    }

    Runnable compactWindowAction() {
        return miniWinBtn.getVisibility() == View.GONE ? miniWinBtn::performClick : null;
    }

    void castActiveEpisode() {
        if (closed) return;
        CloudTvMobilePanel.cast(
                a, site, video, activeLine, rawEpisode, captureResumePosition(), this::castDlna);
    }

    private void castDlna() {
        if (closed) return;
        if (a.privateMode) {
            a.toast("隐私空间已隔离局域网投屏");
            return;
        }
        String mountedBlurayUrl = BlurayIsoProxy.activeLeaseUrlById(activeBlurayLeaseId());
        String resUrl =
                !mountedBlurayUrl.isEmpty()
                        ? mountedBlurayUrl
                        : (resolvedEpisode != null && resolvedEpisode.url != null
                                ? resolvedEpisode.url.trim()
                                : "");
        String rawUrl = rawEpisode != null && rawEpisode.url != null ? rawEpisode.url.trim() : "";
        if (mountedBlurayUrl.isEmpty()
                && BlurayIsoProxy.isIsoTarget(
                        resUrl.isEmpty() ? rawUrl : resUrl,
                        resolvedEpisode != null ? resolvedEpisode : rawEpisode)) {
            a.toast("正在挂载蓝光原盘，请稍候再投屏");
            return;
        }
        if (resUrl.isEmpty()
                && (resolvedEpisode == null || !Cms.isHttp(rawUrl))
                && !Cms.isMedia(rawUrl)
                && !LanCastMediaRelay.isLocalFileUrl(rawUrl)) {
            a.toast("正在解析播放地址，请稍候再投屏");
            return;
        }
        Map<String, String> mediaHeaders;
        String declaredMime;
        if (!mountedBlurayUrl.isEmpty()) {
            mediaHeaders = Collections.emptyMap();
            declaredMime = "";
        } else {
            mediaHeaders =
                    Cms.inheritedHeaders(
                            site != null ? site.api : "",
                            resUrl.isEmpty() ? rawUrl : resUrl,
                            site != null && site.headers != null
                                    ? site.headers
                                    : Collections.emptyMap());
            if (resolvedEpisode != null && resolvedEpisode.headers != null) {
                Cms.mergeHeaders(mediaHeaders, resolvedEpisode.headers);
            }
            declaredMime =
                    resolvedEpisode != null && resolvedEpisode.media != null
                            ? MediaOptions.mime(resolvedEpisode.media)
                            : "";
        }
        String displayTitle =
                video != null && video.title != null && !video.title.trim().isEmpty()
                        ? video.title.trim()
                        : "Marco Movie";
        if (rawEpisode != null && rawEpisode.name != null && !rawEpisode.name.trim().isEmpty()) {
            EpisodeNameCleaner.CleanedEpisode cleaned =
                    EpisodeNameCleaner.clean(rawEpisode.name, displayTitle, epNum);
            if (!displayTitle.contains(cleaned.shortLabel)) {
                displayTitle = displayTitle + " · " + cleaned.shortLabel;
            }
        }
        DlnaCastClient.CastSourceSpec spec =
                new DlnaCastClient.CastSourceSpec(
                        resUrl, rawUrl, mediaHeaders, declaredMime, displayTitle);
        DlnaCastClient.showCastDevicePicker(a, spec, this::pause);
    }

    void startEpisode(
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            int tmdbId,
            boolean isTv,
            int seasonNum,
            int epNum) {
        MediaOptions.carryLineState(null, ep);
        startEpisode(s, v, line, ep, tmdbId, isTv, seasonNum, epNum, null, false);
    }

    void startEpisode(
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            int tmdbId,
            boolean isTv,
            int seasonNum,
            int epNum,
            Cms.Episode resolved,
            boolean paused) {
        // Keep the first selection immediate. Only collapse a burst of new episode
        // choices in this same inline view. Retries, handoffs and auto-next bypass it.
        boolean manualSwitch =
                resolved == null
                        && !paused
                        && !completed
                        && !playbackErrored
                        && rawEpisode != null
                        && rawEpisode != ep
                        && site == s
                        && video == v
                        && activeLine == line
                        && s != null
                        && !"live".equals(s.key)
                        && !"download".equals(s.key);
        long now = android.os.SystemClock.elapsedRealtime();
        boolean burst = manualSwitch && lastManualSwitchMs != 0 && now - lastManualSwitchMs < 1000L;
        lastManualSwitchMs = manualSwitch ? now : 0;
        MobileOriginCredits.remember(a, s, v);
        // Persist the outgoing episode's latest position before tearing down its player.
        flushHistoryProgress();
        if (rawEpisode != ep || activeLine != line || site != s || video != v) {
            danmu.cancel(site, video, rawEpisode);
        }
        // Cancel any in-flight parse from a previously tapped episode so switches feel instant.
        PlaybackController.cancelPlaybackResolution(a);
        a.stopWeb();
        // Ensure strict single active playback session before mounting inline player.
        MobileFloatingMiniPlayer.closeIfActive(a, true);
        if (a.player != null) {
            a.inlinePlayer = null;
            a.releasePlayer();
        }
        releaseInternalPlayer();
        this.lastKnownPosMs = 0;
        this.lastKnownDurMs = 0;
        this.site = s;
        this.video = v;
        this.activeLine = line;
        this.rawEpisode = ep;
        this.resolvedEpisode = null;
        retryFromSource = false;
        renewedDriveStream = false;
        lastDriveRenewAtMs = 0L;
        driveRenewCount = 0;
        startPaused = paused;
        userPaused = paused;
        completed = false;
        playbackErrored = false;
        isoProbeInFlight = false;
        pendingExpandFullscreen = false;
        pendingExpandShortDrama = false;
        this.tmdbId = tmdbId;
        this.isTv = isTv;
        this.seasonNum = Math.max(1, seasonNum);
        this.epNum = Math.max(1, epNum);
        this.pausedForBackground = false;
        final long epTok = ++episodeToken;
        int manualIntro = PlaybackControls.getVideoIntro(a, s, v);
        int manualOutro = PlaybackControls.getVideoOutro(a, s, v);
        skipEvaluator.resetForEpisode(epTok, manualIntro, manualOutro);

        a.activeLine = line;
        a.activeEpisode = ep;
        MobileDetailScreen.syncActiveEpisodeHighlight(a, line, ep);
        CrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                PlaybackController.lookupSavedBookmarkResult(a, s, v, line, ep);
        WatchHistory.Entry saved = savedMatch != null ? savedMatch.bookmark : null;
        this.matchedSavedBookmark = saved != null ? WatchHistory.cloneEntry(saved) : null;
        this.activeTmdbKey = CrossSourceHistoryMerger.resolveTmdbKey(a, s, v, tmdbId, isTv);
        if (this.activeTmdbKey.isEmpty()) {
            this.activeTmdbKey = MobileDetailScreen.activeTmdbKeyForVideo(s, v);
        }
        this.activeDoubanId =
                CrossSourceHistoryMerger.resolveDoubanId(
                        a, s, v, MobileDetailScreen.activeDoubanIdForVideo(s, v));
        this.activeMediaYear = MobileDetailScreen.activeMediaYearForVideo(s, v);
        if (this.activeMediaYear.isEmpty() && v != null) {
            this.activeMediaYear = WatchHistory.sanitizeMediaYear(v.year);
        }
        int episodeIndex = resolveEpisodeIndex(line, ep);
        if (a.resumeAt == 0 && a.prefs.getBoolean("cloudtv.resume", true) && episodeIndex >= 0) {
            int position = ViewingLibrary.resume(a, s.key, v.id, ep.name, episodeIndex);
            if (position > 0) a.resumeAt = position;
        }
        if (a.resumeAt == 0 && savedMatch != null && savedMatch.resumePositionMs > 0) {
            a.resumeAt = savedMatch.resumePositionMs;
            if (savedMatch.fromCrossSource && savedMatch.resumePositionMs >= 5000) {
                a.toast(
                        "已同步跨源进度 · 从 "
                                + PlaybackController.formatTime(savedMatch.resumePositionMs)
                                + " 继续");
            }
        }
        if (a.historyRecovery != null && a.historyRecovery.owns(s.key, v))
            a.historyRecovery.tag(ep);
        resumeFloor =
                ep != null && ep.media != null && s.key != null && s.key.startsWith("ct@")
                        ? MobileTransferClock.resumeFloor(
                                a.resumeAt, ep.media.optInt("_al14TransferAnchorMs", -1))
                        : 0;
        resumeAnchor =
                episodeIndex < 0
                        ? null
                        : ViewingLibrary.mobileResumeAnchor(
                                a,
                                s.key,
                                v.id,
                                ep.name,
                                episodeIndex,
                                Math.max(a.resumeAt, resumeFloor));
        a.inlinePlayer = this;
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        int inlineEngPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        if (surfaceView != null
                && surfaceView.usesSurfaceView()
                && MpvPlayer.isAvailable()
                && (inlineEngPref == PlaybackController.ENGINE_MEDIA3
                        || inlineEngPref == PlaybackController.ENGINE_MPV)
                && (BlurayIsoProxy.isIsoTarget(ep != null ? ep.url : "", ep)
                        || (!PlaybackController.deviceSupportsNativeDolbyVision(a)
                                && PlaybackController.isLikelyDolbyVisionMedia(
                                        ep != null ? ep.url : "",
                                        ep != null ? ep.name : "",
                                        line != null ? line.name : "",
                                        v != null ? v.title : "",
                                        v != null ? v.remarks : "")))) {
            replaceSurfaceOutput(new VideoOutput(a, true), false);
        }

        EpisodeNameCleaner.CleanedEpisode cleaned =
                EpisodeNameCleaner.clean(ep.name, v.title, this.epNum);
        titleLabel.setText(watchMode ? cleaned.shortLabel : v.title + " · " + cleaned.shortLabel);
        setNextEpVisible(hasNextEpisode());
        updateInlineTimeLabels(0, 0);
        if (resolved == null) {
            showInlineLoading("正在解析播放地址…");
        } else {
            hideInlineStatus();
        }

        boolean offlineOrLive = s == null || "live".equals(s.key) || "download".equals(s.key);
        if (!offlineOrLive
                && tmdbId > 0
                && (manualIntro <= 0 || manualOutro <= 0)
                && a.mobilePrefs().getBoolean(Prefs.THEINTRODB_AUTO_SKIP, true)) {
            TmdbService.lookupIntroDbAsync(
                    a,
                    tmdbId,
                    isTv,
                    this.seasonNum,
                    this.epNum,
                    ts -> {
                        if (!closed && ts != null) {
                            skipEvaluator.applyCommunityTimestamps(epTok, ts);
                        }
                    });
        }

        if (resolved != null) {
            playResolved(s, v, resolved);
        } else if (!burst) {
            PlaybackController.resolveWithinRequest(a, s, v, line, ep);
        } else {
            final int page = a.generation, serial = a.playbackResolveSerial;
            final long account = CloudTvSession.get(a).generation();
            pendingSwitch =
                    () -> {
                        pendingSwitch = null;
                        if (closed
                                || episodeToken != epTok
                                || a.inlinePlayer != this
                                || a.generation != page
                                || a.playbackResolveSerial != serial
                                || a.activeEpisode != ep
                                || a.activeLine != line
                                || account != CloudTvSession.get(a).generation()
                                || a.isFinishing()
                                || a.isDestroyed()) return;
                        PlaybackController.resolveWithinRequest(a, s, v, line, ep);
                    };
            a.ui.postDelayed(pendingSwitch, 800L);
        }
    }

    /**
     * Adopts an already-prepared live {@link MoviePlayer} handed off from landscape fullscreen so
     * returning to the portrait inline mini-player never releases the engine, re-buffers, or stalls
     * audio/video playback.
     */
    void adoptLivePlayer(
            MoviePlayer livePlayer,
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            Cms.Episode resolved,
            int tmdbId,
            boolean isTv,
            int seasonNum,
            int epNum,
            boolean paused,
            PlaybackController.EnginePlan plan) {
        adoptLivePlayer(
                livePlayer,
                s,
                v,
                line,
                ep,
                resolved,
                tmdbId,
                isTv,
                seasonNum,
                epNum,
                paused,
                plan,
                null);
    }

    void adoptLivePlayer(
            MoviePlayer livePlayer,
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            Cms.Episode resolved,
            int tmdbId,
            boolean isTv,
            int seasonNum,
            int epNum,
            boolean paused,
            PlaybackController.EnginePlan plan,
            VideoOutput.RetainedSurface retainedSurface) {
        if (livePlayer == null) {
            if (retainedSurface != null) retainedSurface.releaseIfUnconsumed();
            startEpisode(s, v, line, ep, tmdbId, isTv, seasonNum, epNum, resolved, paused);
            return;
        }
        flushHistoryProgress();
        a.clearPlaybackLoading();
        a.stopWeb();
        if (rawEpisode != ep || activeLine != line || site != s || video != v) {
            danmu.cancel(site, video, rawEpisode);
        }
        releaseInternalPlayer(true);

        this.site = s;
        this.video = v;
        this.activeLine = line;
        this.rawEpisode = ep;
        this.resolvedEpisode = resolved;
        this.playbackErrored = false;
        this.completed = false;
        this.renewedDriveStream = false;
        this.lastDriveRenewAtMs = 0L;
        this.driveRenewCount = 0;
        this.startPaused = false;
        this.userPaused = paused;
        this.completed = false;
        this.playbackErrored = false;
        this.isoProbeInFlight = false;
        this.pendingExpandFullscreen = false;
        this.pendingExpandShortDrama = false;
        this.tmdbId = tmdbId;
        this.isTv = isTv;
        this.seasonNum = Math.max(1, seasonNum);
        this.epNum = Math.max(1, epNum);
        this.pausedForBackground = false;
        final long epTok = ++episodeToken;
        int manualIntro = PlaybackControls.getVideoIntro(a, s, v);
        int manualOutro = PlaybackControls.getVideoOutro(a, s, v);
        skipEvaluator.resetForEpisode(epTok, manualIntro, manualOutro);

        a.activeLine = line;
        a.activeEpisode = ep;
        MobileDetailScreen.syncActiveEpisodeHighlight(a, line, ep);
        WatchHistory.Entry saved = PlaybackController.lookupSavedBookmark(a, s, v, line, ep);
        this.matchedSavedBookmark = saved != null ? WatchHistory.cloneEntry(saved) : null;
        this.activeTmdbKey = CrossSourceHistoryMerger.resolveTmdbKey(a, s, v, tmdbId, isTv);
        if (this.activeTmdbKey.isEmpty()) {
            this.activeTmdbKey = MobileDetailScreen.activeTmdbKeyForVideo(s, v);
        }
        this.activeDoubanId =
                CrossSourceHistoryMerger.resolveDoubanId(
                        a, s, v, MobileDetailScreen.activeDoubanIdForVideo(s, v));
        this.activeMediaYear = MobileDetailScreen.activeMediaYearForVideo(s, v);
        if (this.activeMediaYear.isEmpty() && v != null) {
            this.activeMediaYear = WatchHistory.sanitizeMediaYear(v.year);
        }
        a.resumeAt = 0;
        resumeAnchor = null;
        resumeFloor = 0;
        a.inlinePlayer = this;
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        EpisodeNameCleaner.CleanedEpisode cleaned =
                EpisodeNameCleaner.clean(
                        ep != null ? ep.name : "", v != null ? v.title : "", this.epNum);
        titleLabel.setText(
                watchMode
                        ? cleaned.shortLabel
                        : (v != null ? v.title : "") + " · " + cleaned.shortLabel);
        setNextEpVisible(hasNextEpisode());
        hideInlineStatus();

        final int serial = ++loadSerial;
        this.player = livePlayer;
        this.prepared = true;
        this.activeEnginePlan =
                plan != null
                        ? plan
                        : new PlaybackController.EnginePlan(
                                livePlayer instanceof MpvPlayer
                                        ? PlaybackController.ENGINE_MPV
                                        : (livePlayer instanceof SystemPlayer
                                                ? PlaybackController.ENGINE_SYSTEM
                                                : PlaybackController.ENGINE_MEDIA3),
                                false,
                                0,
                                false,
                                livePlayer.activeEngineShortLabel(),
                                "");
        String effUrl = resolved != null && resolved.url != null ? resolved.url : "";
        inlineVideoWidth = livePlayer.getVideoWidth();
        inlineVideoHeight = livePlayer.getVideoHeight();
        bindInlineRuntimeListeners(
                livePlayer, resolved, this.activeEnginePlan, effUrl, serial, true);

        int pos = Math.max(0, livePlayer.getCurrentPosition());
        int dur = Math.max(0, livePlayer.getDuration());
        attachInlineDanmu(pos);
        this.lastKnownPosMs = pos;
        this.lastKnownDurMs = dur;
        if (dur > 0) {
            seekBar.setMax(dur);
            seekBar.setProgress(Math.min(pos, dur));
        }
        updateInlineTimeLabels(pos, dur);

        if (livePlayer instanceof MpvPlayer) {
            ((MpvPlayer) livePlayer).armSurfaceReattachOnResize();
        }
        if (retainedSurface != null && retainedSurface.isReadyForAdoption()) {
            VideoOutput adopted = new VideoOutput(a, true, retainedSurface);
            if (retainedSurface.isConsumed()) {
                replaceSurfaceOutput(adopted, true);
            } else {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
                retainedSurface.releaseIfUnconsumed();
                replaceSurfaceOutput(adopted, false);
            }
        } else {
            if (retainedSurface != null) {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
                retainedSurface.releaseIfUnconsumed();
            }
            if (livePlayer instanceof MpvPlayer
                    && surfaceView != null
                    && surfaceView.usesSurfaceView()) {
                replaceSurfaceOutput(new VideoOutput(a, true), false);
            } else if (surfaceView != null
                    && shouldSwitchInlineToSurfaceView(
                            android.os.Build.VERSION.SDK_INT,
                            livePlayer instanceof MpvPlayer,
                            livePlayer instanceof SystemPlayer,
                            a.miniMode,
                            inSystemPip,
                            surfaceView.usesSurfaceView(),
                            a.prefs.getInt(Prefs.VIDEO_OUTPUT, VideoOutput.defaultMode(a)),
                            this.activeEnginePlan.softwareFallback
                                    || a.prefs.getInt(Prefs.DECODER_MODE, 0) == 2)) {
                replaceSurfaceOutput(new VideoOutput(a, false), false);
            }
            if (renderSurface != null && renderSurface.isValid()) {
                int liveW =
                        surfaceView != null && surfaceView.getWidth() > 0
                                ? surfaceView.getWidth()
                                : surfaceWidth;
                int liveH =
                        surfaceView != null && surfaceView.getHeight() > 0
                                ? surfaceView.getHeight()
                                : surfaceHeight;
                if (liveW > 0 && liveH > 0) {
                    surfaceWidth = liveW;
                    surfaceHeight = liveH;
                    livePlayer.setSurfaceSize(liveW, liveH);
                }
                livePlayer.setSurface(renderSurface);
            }
        }
        applyInlineAspect();

        updateInlineHdr(livePlayer, livePlayer.isHdrVideo());
        boolean shouldPlay = !paused && allowBackgroundAudio();
        if (shouldPlay) {
            if (!livePlayer.isPlaying()) {
                try {
                    livePlayer.start();
                } catch (Exception ignored) {
                }
            }
            syncPlayPauseVisual(true);
            a.ui.removeCallbacks(ticker);
            a.ui.post(ticker);
        } else {
            try {
                livePlayer.pause();
            } catch (Exception ignored) {
            }
            syncPlayPauseVisual(false);
        }

        boolean offlineOrLive = s == null || "live".equals(s.key) || "download".equals(s.key);
        if (!offlineOrLive
                && tmdbId > 0
                && (manualIntro <= 0 || manualOutro <= 0)
                && a.mobilePrefs().getBoolean(Prefs.THEINTRODB_AUTO_SKIP, true)) {
            TmdbService.lookupIntroDbAsync(
                    a,
                    tmdbId,
                    isTv,
                    this.seasonNum,
                    this.epNum,
                    ts -> {
                        if (!closed && ts != null) {
                            skipEvaluator.applyCommunityTimestamps(epTok, ts);
                        }
                    });
        }
    }

    boolean acceptsResolved(Cms.Site s, Cms.Video v) {
        return !closed
                && hostSlot != null
                && (hostSlot.isAttachedToWindow() || container.getParent() == hostSlot)
                && site != null
                && video != null
                && Objects.equals(site.key, s.key)
                && Objects.equals(video.id, v.id);
    }

    void playResolved(Cms.Site s, Cms.Video v, Cms.Episode resolved) {
        if (a.activeEpisode != null && rawEpisode != a.activeEpisode) {
            danmu.cancel(site, video, rawEpisode);
        }
        if (a != null && a.activeLine != null) {
            this.activeLine = a.activeLine;
        }
        if (a != null && a.activeEpisode != null) {
            this.rawEpisode = a.activeEpisode;
        }
        this.resolvedEpisode = resolved;
        this.playbackErrored = false;
        this.completed = false;
        if (this.resolvedEpisode != null) {
            if (this.resolvedEpisode.media == null) {
                this.resolvedEpisode.media = new JSONObject();
            }
            if (this.resolvedEpisode.media.optString("danmaku", "").trim().isEmpty()) {
                String pushed = CspEngine.consumeRecentPluginDanmaku(30000L);
                if (!pushed.isEmpty()) {
                    attachPluginDanmaku(pushed);
                }
            }
        }
        if (pendingExpandFullscreen) {
            boolean sd = pendingExpandShortDrama;
            pendingExpandFullscreen = false;
            pendingExpandShortDrama = false;
            expandToFullscreenInternal(sd);
            return;
        }
        showInlineLoading("正在加载视频…");
        if (renderSurface != null && renderSurface.isValid()) {
            startResolvedStream();
        }
    }

    void attachPluginDanmaku(String rawUrl) {
        if (closed || rawUrl == null || rawUrl.trim().isEmpty()) return;
        Cms.Episode target = resolvedEpisode;
        if (target == null) return;
        if (target.media == null) target.media = new JSONObject();
        try {
            String rewritten = LocalProxy.rewrite(rawUrl.trim());
            if (rewritten == null || rewritten.isEmpty()) return;
            JSONArray list = target.media.optJSONArray("danmakuList");
            if (list == null) list = new JSONArray();
            if (rewritten.equals(target.media.optString("danmaku"))
                    && rewritten.equals(list.optString(0, ""))) return;
            target.media.put("danmaku", rewritten);
            // The URL chain is tried in list order. A newly promoted URL must also move to the
            // front.
            JSONArray next = new JSONArray();
            next.put(rewritten);
            for (int i = 0; i < list.length(); i++) {
                if (!rewritten.equals(list.optString(i, ""))) next.put(list.opt(i));
            }
            target.media.put("danmakuList", next);
            if (prepared && player != null && !a.mobileDanmu.bound(site, video, rawEpisode)) {
                if (danmu.playingAutomatic(site, video, rawEpisode)) {
                    MobileDanmuPlayback.trace("phase=late-direct kept=segment");
                    return;
                }
                MobileDanmuPlayback.trace("phase=late-direct");
                attachInlineDanmu(player.getCurrentPosition());
            }
        } catch (Exception ignored) {
        }
    }

    void showAccountWaiting() {
        if (!closed) showInlineFailure("等待哔哩哔哩账号授权，可点击重试");
    }

    void showResolveFailure(String message) {
        if (closed || statusLabel == null) return;
        pendingExpandFullscreen = false;
        pendingExpandShortDrama = false;
        String text = message == null || message.trim().isEmpty() ? "解析失败，请切换线路或片源" : message;
        if (!text.startsWith("解析失败")) text = "解析失败：" + text;
        showInlineFailure(text);
    }

    void stopHistoryStartup() {
        if (!prepared) releaseInternalPlayer();
    }

    private void startResolvedStream() {
        releaseInternalPlayer();
        inlineVideoWidth = 0;
        inlineVideoHeight = 0;
        final Cms.Episode ep = resolvedEpisode;
        if (ep == null || closed) return;
        this.completed = false;
        this.playbackErrored = false;
        this.isoProbeInFlight = false;
        if (ep.media == null) {
            ep.media = new JSONObject();
        }
        final int serial = ++loadSerial;
        final int ticket = a.generation;
        final int engPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        final Cms.Site siteSnap = this.site;
        final Cms.Video videoSnap = this.video;
        final Cms.Line lineSnap = this.activeLine;
        final String lineNameSnap = lineSnap != null && lineSnap.name != null ? lineSnap.name : "";
        final String lineRawNameSnap = lineSnap != null ? lineSnap.rawName() : "";
        showInlineLoading("正在加载视频…");

        preparation.submit(
                a.worker,
                () -> {
                    try {
                        final Map<String, String> headers =
                                Cms.inheritedHeaders(
                                        siteSnap != null ? siteSnap.api : "",
                                        ep.url,
                                        siteSnap != null && siteSnap.headers != null
                                                ? siteSnap.headers
                                                : java.util.Collections.<String, String>emptyMap());
                        Cms.mergeHeaders(headers, ep.headers);
                        final String effective =
                                PlaybackController.preparePlayUrl(a, siteSnap, ep, headers);
                        PlaybackController.annotateLocalHlsMpvCompatibility(effective, ep.media);
                        PlaybackController.annotateDashMpvCompatibility(
                                ep.url, effective, ep.media);
                        PlaybackController.annotateBlurayIsoPreflight(ep.url, effective, ep);
                        PlaybackController.annotateDolbyVisionPreflight(
                                effective,
                                ep.name,
                                lineNameSnap,
                                videoSnap != null ? videoSnap.title : "",
                                videoSnap != null ? videoSnap.remarks : "",
                                ep.media,
                                PlaybackController.deviceSupportsNativeDolbyVision(a));
                        final PlaybackController.EnginePlan effectivePlan =
                                PlaybackController.planEngine(
                                        engPref, ep.media, MpvPlayer.isAvailable());
                        PlaybackController.commitPreparedLaunchOnMain(
                                a.ui::post,
                                () ->
                                        !closed
                                                && !a.isFinishing()
                                                && !a.isDestroyed()
                                                && a.inlinePlayer == MobileInlinePlayer.this
                                                && a.player == null
                                                && ticket == a.generation
                                                && serial == loadSerial,
                                () -> {
                                    if (renderSurface == null || !renderSurface.isValid()) {
                                        return null;
                                    }
                                    try {
                                        if (ep.name != null && !ep.name.isEmpty()) {
                                            ep.media.put("_episodeName", ep.name);
                                        }
                                        if (!lineNameSnap.isEmpty()) {
                                            ep.media.put("_lineName", lineNameSnap);
                                        }
                                        if (!lineRawNameSnap.isEmpty()) {
                                            ep.media.put("_lineRawName", lineRawNameSnap);
                                        }
                                        if (siteSnap != null) {
                                            if (siteSnap.key != null && !siteSnap.key.isEmpty()) {
                                                ep.media.put("_siteKey", siteSnap.key);
                                            }
                                            if (siteSnap.name != null && !siteSnap.name.isEmpty()) {
                                                ep.media.put("_siteName", siteSnap.name);
                                            }
                                            if (siteSnap.api != null
                                                    && siteSnap.api.startsWith("csp_")) {
                                                ep.media.put("_siteApi", siteSnap.api);
                                            }
                                        }
                                        if (videoSnap != null
                                                && videoSnap.title != null
                                                && !videoSnap.title.isEmpty()) {
                                            ep.media.put("_videoTitle", videoSnap.title);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    MoviePlayer[] out = new MoviePlayer[1];
                                    final PlaybackController.EnginePlan actualPlan =
                                            PlaybackController.createPlayerWithPlan(
                                                    a, ep, effectivePlan, out);
                                    ENGINE_CREATION_COUNT.incrementAndGet();
                                    final MoviePlayer mp = out[0];
                                    try {
                                        if (engPref == PlaybackController.ENGINE_MPV
                                                && actualPlan.engine
                                                        == PlaybackController.ENGINE_MEDIA3) {
                                            ep.media.put(
                                                    PlaybackController
                                                            .MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV,
                                                    true);
                                        } else {
                                            ep.media.remove(
                                                    PlaybackController
                                                            .MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    try {
                                        mp.configureDefaultAudio();
                                        mp.setDataSource(a, Uri.parse(effective), headers);
                                        mp.setOptions(ep.media);
                                    } catch (Throwable setupErr) {
                                        try {
                                            PlaybackEngineCleanup.release(mp);
                                        } catch (Exception ignored) {
                                        }
                                        throw setupErr;
                                    }
                                    try {
                                        player = mp;
                                        activeEnginePlan = actualPlan;
                                        if (!actualPlan.fallbackReason.isEmpty()) {
                                            AppLog.i(
                                                    "MobileInlinePlayer",
                                                    "Engine fallback ("
                                                            + actualPlan.engineLabel
                                                            + "): "
                                                            + actualPlan.fallbackReason);
                                            if (effectivePlan.engine != actualPlan.engine
                                                    && a.foreground)
                                                a.toast(actualPlan.fallbackReason);
                                        }
                                        if (mp instanceof MpvPlayer
                                                && surfaceView != null
                                                && surfaceView.usesSurfaceView()) {
                                            replaceSurfaceOutput(new VideoOutput(a, true), false);
                                        } else if (surfaceView != null
                                                && shouldSwitchInlineToSurfaceView(
                                                        android.os.Build.VERSION.SDK_INT,
                                                        mp instanceof MpvPlayer,
                                                        mp instanceof SystemPlayer,
                                                        a.miniMode,
                                                        inSystemPip,
                                                        surfaceView.usesSurfaceView(),
                                                        a.prefs.getInt(
                                                                Prefs.VIDEO_OUTPUT,
                                                                VideoOutput.defaultMode(a)),
                                                        actualPlan.softwareFallback
                                                                || a.prefs.getInt(
                                                                                Prefs.DECODER_MODE,
                                                                                0)
                                                                        == 2)) {
                                            replaceSurfaceOutput(new VideoOutput(a, false), false);
                                        }
                                        if (renderSurface != null && renderSurface.isValid()) {
                                            int liveW =
                                                    surfaceView != null
                                                                    && surfaceView.getWidth() > 0
                                                            ? surfaceView.getWidth()
                                                            : surfaceWidth;
                                            int liveH =
                                                    surfaceView != null
                                                                    && surfaceView.getHeight() > 0
                                                            ? surfaceView.getHeight()
                                                            : surfaceHeight;
                                            if (liveW > 0 && liveH > 0) {
                                                surfaceWidth = liveW;
                                                surfaceHeight = liveH;
                                                mp.setSurfaceSize(liveW, liveH);
                                            }
                                            mp.setSurface(renderSurface);
                                        }
                                        applyInlineAspect();
                                        mp.setOnPreparedListener(
                                                p -> {
                                                    if (closed
                                                            || a.isFinishing()
                                                            || serial != loadSerial
                                                            || player != mp) {
                                                        return;
                                                    }
                                                    preparation.clear(a.ui);
                                                    if (a.historyRecovery != null
                                                            && !CatalogScreen
                                                                    .acceptHistoryPreparation(
                                                                            a,
                                                                            site,
                                                                            video,
                                                                            p.getDuration(),
                                                                            android.os.SystemClock
                                                                                    .elapsedRealtime())) {
                                                        releaseInternalPlayer();
                                                        return;
                                                    }
                                                    prepared = true;
                                                    CatalogScreen.historyStartupPrepared(a, site);
                                                    MobileDanmuPlayback.trace(
                                                            "phase=video-prepared");
                                                    if (!MobileTransferClock.acceptsTransfer(
                                                            ep, p.getDuration())) {
                                                        a.resumeAt = 0;
                                                        resumeFloor = 0;
                                                        resumeAnchor = null;
                                                        a.toast("版本时长不一致，未沿用播放时间");
                                                    }
                                                    updateInlineHdr(p, p.isHdrVideo());
                                                    hideInlineStatus();
                                                    applyInlineAspect();
                                                    applyInlineSubtitleStyle();
                                                    applyInlineRememberedSubtitleIfNeeded(mp, ep);
                                                    try {
                                                        String adNotice =
                                                                HlsStreamProxy
                                                                        .consumeAdStripNoticeForLocalUrl(
                                                                                effective);
                                                        if (!adNotice.isEmpty()) {
                                                            a.toast(adNotice);
                                                        }
                                                    } catch (Throwable ignored) {
                                                    }
                                                    float spd =
                                                            a.prefs.getFloat(Prefs.PLAY_SPEED, 1f);
                                                    if (Math.abs(spd - 1f) > 0.02f) p.setSpeed(spd);
                                                    int danmuStart =
                                                            a.resumeAt > 0
                                                                    ? a.resumeAt
                                                                    : p.getCurrentPosition();
                                                    if (a.resumeAt > 0) {
                                                        skipEvaluator.suppressManualIntro();
                                                        if (!p.atHlsResume(a.resumeAt))
                                                            p.seekTo(a.resumeAt);
                                                        a.resumeAt = 0;
                                                    } else if (a.resumeAt < 0) {
                                                        skipEvaluator.suppressManualIntro();
                                                        a.resumeAt = 0;
                                                    }
                                                    boolean play =
                                                            !startPaused
                                                                    && allowBackgroundAudio()
                                                                    && !pausedForBackground;
                                                    startPaused = false;
                                                    if (play) {
                                                        userPaused = false;
                                                        p.start();
                                                        MobileVodRecovery.resume(p);
                                                        syncPlayPauseVisual(true);
                                                        a.ui.removeCallbacks(ticker);
                                                        a.ui.post(ticker);
                                                    } else {
                                                        userPaused = true;
                                                        p.pause();
                                                        syncPlayPauseVisual(false);
                                                    }
                                                    attachInlineDanmu(danmuStart);
                                                });
                                        bindInlineRuntimeListeners(
                                                mp, ep, actualPlan, effective, serial);
                                        mp.setHlsResumeHint(a.resumeAt);
                                        mp.prepareAsync();
                                    } catch (Throwable prepErr) {
                                        if (player == mp) {
                                            player = null;
                                            activeEnginePlan = null;
                                            prepared = false;
                                        }
                                        try {
                                            PlaybackEngineCleanup.release(mp);
                                        } catch (Throwable ignored) {
                                        }
                                        a.ui.removeCallbacks(ticker);
                                        if (a.inlinePlayer == MobileInlinePlayer.this) {
                                            VideoOutput.setWindowHdrMode(a, false);
                                            a.syncAutoPip();
                                        }
                                        throw prepErr;
                                    }
                                    boolean baiduReader = isBaiduDriveStream(ep);
                                    boolean isoStream =
                                            BlurayIsoProxy.isIsoTarget(ep.url, ep)
                                                    || effective.contains("/bluray/");
                                    long prepareTimeoutMs =
                                            PlaybackController.resolveVodPrepareTimeoutMs(
                                                    streamDrive(), baiduReader, isoStream);
                                    if (prepareTimeoutMs > 0L
                                            && !prepared
                                            && !closed
                                            && serial == loadSerial
                                            && player == mp) {
                                        preparation.watch(
                                                a.ui,
                                                () -> {
                                                    if (closed
                                                            || prepared
                                                            || isoProbeInFlight
                                                            || serial != loadSerial
                                                            || player != mp) {
                                                        return;
                                                    }
                                                    releaseInternalPlayer();
                                                    if (tryAdvanceInlineQuality(site, ep)) {
                                                        showInlineLoading("当前画质加载超时，正在切换备用画质…");
                                                        startResolvedStream();
                                                        return;
                                                    }
                                                    showInlineFailure("网盘线路加载超时，点击重试或切换线路");
                                                },
                                                prepareTimeoutMs);
                                    }
                                    return mp;
                                },
                                e -> showInlineFailure("播放失败：" + a.message(e)));
                    } catch (Throwable e) {
                        a.ui.post(
                                () -> {
                                    if (closed || serial != loadSerial) return;
                                    showInlineFailure("播放失败：" + a.message(e));
                                });
                    }
                });
    }

    private void updateInlineHdr(MoviePlayer source, boolean hdr) {
        if (closed || player != source || surfaceView == null || a.inlinePlayer != this) return;
        surfaceView.setHdrContent(hdr);
        VideoOutput.setWindowHdrMode(
                a, hdr && surfaceView.usesSurfaceView() && source.outputsHdrSurface());
    }

    private boolean inlineSubtitlePrefApplied;

    private void applyInlineSubtitleStyle() {
        if (subtitleView == null || a == null || a.prefs == null) return;
        int stylePreset = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
        int weight = Prefs.clampSubtitleWeight(a.prefs.getInt(Prefs.SUBTITLE_WEIGHT, 50));
        int fullSize = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
        int inlineSize = Math.max(46, Math.min(68, Math.round(fullSize * 1.15f)));
        subtitleView.applyStylePreset(stylePreset, weight);
        subtitleView.setSubtitleSizeValue(inlineSize);
        subtitleView.setSubtitleBottomDp(4);
        if (player != null) {
            player.applySubtitleStyle(inlineSize, 4, stylePreset, weight, 0);
        }
    }

    private void applyInlineRememberedSubtitleIfNeeded(MoviePlayer mp, Cms.Episode ep) {
        if (inlineSubtitlePrefApplied
                || closed
                || mp == null
                || player != mp
                || !prepared
                || site == null
                || "live".equals(site.key)) {
            return;
        }
        String videoKey = VideoSkipStore.videoKeyFrom(video, rawEpisode != null ? rawEpisode : ep);
        SubtitlePreferenceStore.Selection saved = null;
        if (!videoKey.isEmpty()) {
            if (a.privateMode) {
                saved = SubtitlePreferenceStore.getPrivate(site.key, videoKey);
            } else if (a.prefs != null) {
                saved =
                        SubtitlePreferenceStore.read(
                                a.prefs.getString(Prefs.VIDEO_SUBTITLE_RECORDS, "[]"),
                                site.key,
                                videoKey);
            }
        }
        if (saved != null && saved.disabled) {
            inlineSubtitlePrefApplied = true;
            mp.selectTrack(3, -2);
            return;
        }
        if (ep != null && ep.media != null) {
            org.json.JSONArray subs = ep.media.optJSONArray("subtitles");
            if (subs != null) {
                for (int i = 0; i < subs.length(); i++) {
                    org.json.JSONObject sub = subs.optJSONObject(i);
                    if (sub == null || sub.optString("url").trim().isEmpty()) continue;
                    String id = sub.optString("id", "").trim();
                    if (id.startsWith("marco_ext_sub_")) {
                        inlineSubtitlePrefApplied = true;
                        return;
                    }
                }
            }
        }
        java.util.List<String> labels = mp.trackLabels(3);
        if (labels == null || labels.isEmpty()) {
            return;
        }
        if (saved != null) {
            int matched = SubtitlePreferenceStore.matchTrackIndex(saved, labels);
            if (matched >= 0) {
                inlineSubtitlePrefApplied = true;
                String current = labels.get(matched);
                if (current == null || !current.trim().startsWith("✓")) {
                    mp.selectTrack(3, matched);
                }
            }
            return;
        }
        inlineSubtitlePrefApplied = true;
        int autoSub = SubtitlePreferenceStore.pickBestSubtitleTrack(labels);
        if (autoSub >= 0) {
            mp.selectTrack(3, autoSub);
        }
    }

    private void bindInlineRuntimeListeners(
            final MoviePlayer mp,
            final Cms.Episode ep,
            final PlaybackController.EnginePlan actualPlan,
            final String effective,
            final int serial) {
        bindInlineRuntimeListeners(mp, ep, actualPlan, effective, serial, false);
    }

    private void bindInlineRuntimeListeners(
            final MoviePlayer mp,
            final Cms.Episode ep,
            final PlaybackController.EnginePlan actualPlan,
            final String effective,
            final int serial,
            final boolean preserveExistingSubtitleTrack) {
        inlineSubtitlePrefApplied = preserveExistingSubtitleTrack;
        final Cms.Site siteSnap = site;
        final Cms.Video videoSnap = video;
        final Cms.Line lineSnap = activeLine;
        MoviePlayer.OnBufferingListener buffering =
                buf -> {
                    if (closed || player != mp || serial != loadSerial) return;
                    updateBufferingStatus(buf);
                    MobileVodRecovery.event(
                            a,
                            mp,
                            siteSnap,
                            buf,
                            () ->
                                    !closed
                                            && serial == loadSerial
                                            && player == mp
                                            && a.inlinePlayer == this
                                            && a.foreground
                                            && prepared
                                            && !userPaused
                                            && !pausedForBackground
                                            && !userSeeking,
                            () -> {
                                if (!MobileVodRecovery.budget(
                                                ep, android.os.SystemClock.elapsedRealtime(), false)
                                        || videoSnap == null
                                        || videoSnap.lines == null
                                        || lineSnap == null) return;
                                java.util.Set<String> tried =
                                        PlaybackLineSelection.tried(ep, lineSnap);
                                MobileLineJournal.observe(
                                        a, mp, siteSnap.key, videoSnap.id, lineSnap, ep.name, 2);
                                for (Cms.Line alt :
                                        MobileLineJournal.ranked(
                                                a,
                                                siteSnap,
                                                videoSnap,
                                                lineSnap,
                                                rawEpisode,
                                                videoSnap.lines)) {
                                    if (alt == lineSnap
                                            || tried.contains(PlaybackLineSelection.lineKey(alt)))
                                        continue;
                                    Cms.Episode target =
                                            PlaybackLineSelection.sibling(
                                                    alt, lineSnap, rawEpisode);
                                    if (target == null
                                            || !PlaybackController.canAutoHopToLine(
                                                    a, siteSnap, alt, target)) continue;
                                    PlaybackLineSelection.markHop(ep, lineSnap, target);
                                    MobileVodRecovery.mark(target);
                                    int pos =
                                            MobileTransferClock.confirmed(
                                                    ep,
                                                    target,
                                                    mp.getCurrentPosition(),
                                                    mp.getDuration());
                                    a.toast("线路持续卡顿，切换至 " + alt.name);
                                    a.resumeAt = pos;
                                    startEpisode(
                                            siteSnap, videoSnap, alt, target, tmdbId, isTv,
                                            seasonNum, epNum, null, false);
                                    return;
                                }
                            });
                };
        mp.setOnBufferingListener(buffering);
        if (mp.isBuffering()) buffering.onBufferingChanged(true);
        applyInlineSubtitleStyle();
        mp.bindSubtitles(subtitleView, null);
        mp.setOnTextTracksChangedListener(
                () -> {
                    if (!closed && serial == loadSerial && player == mp) {
                        applyInlineRememberedSubtitleIfNeeded(mp, ep);
                    }
                });
        mp.setOnHdrChangedListener(
                hdr -> {
                    if (serial == loadSerial) updateInlineHdr(mp, hdr);
                });
        mp.setOnVideoSizeChangedListener(
                (p, w, h) -> {
                    if (closed || serial != loadSerial || player != mp) {
                        return;
                    }
                    if (w > 0 && h > 0) {
                        inlineVideoWidth = w;
                        inlineVideoHeight = h;
                    }
                    applyInlineAspect();
                    if (a.inlinePlayer == this) a.syncAutoPip();
                });
        mp.setOnCompletionListener(
                p -> {
                    if (closed || serial != loadSerial || player != mp) {
                        return;
                    }
                    handleInlineCompletion(mp);
                });
        final boolean[] renewing = {false};
        mp.setOnErrorListener(
                (p, what, extra) -> {
                    if (closed
                            || serial != loadSerial
                            || player != mp
                            || isoProbeInFlight
                            || renewing[0]) {
                        return true;
                    }
                    String libraryHold = MobileVodRecovery.holdMessage(a, site, p, what);
                    if (libraryHold != null) {
                        showInlineFailure(libraryHold);
                        return true;
                    }
                    AppLog.w(
                            "MobileInlinePlayer",
                            "Inline error what="
                                    + what
                                    + " extra="
                                    + extra
                                    + " engine="
                                    + actualPlan.engineLabel,
                            null);
                    final boolean rejected =
                            site != null
                                    && site.key != null
                                    && site.key.startsWith("ct@")
                                    && !site.isNetdiskSite()
                                    && streamDrive().isEmpty()
                                    && PlaybackFailure.rejectedAtStart(
                                            what, p.libraryHttpStatus(), prepared);
                    final boolean unavailable =
                            MobileVodRecovery.missingStream(site, p) || rejected;
                    // A manual retry must re-enter the original resolver, never replay a rejected
                    // result.
                    retryFromSource = rejected;
                    final Runnable continueInlineError =
                            () -> {
                                if (closed || serial != loadSerial || player != mp) {
                                    return;
                                }
                                if (isBaiduDriveStream(ep) && what >= 2000 && what < 3000) {
                                    releaseInternalPlayer();
                                    showInlineFailure("百度线路未返回可播放的数据，点击重试或切换线路");
                                    return;
                                }
                                if (!streamDrive().isEmpty()
                                        && isNetdiskRecoverableError(actualPlan.engine, what)) {
                                    int position = captureResumePosition();
                                    if (position > 0) a.resumeAt = position;
                                    releaseInternalPlayer();
                                    boolean autoSwitchDrive =
                                            a.mobilePrefs()
                                                    .getBoolean(Prefs.AUTO_SWITCH_KERNEL, true);
                                    int recovery =
                                            decideNetdiskStreamRecovery(
                                                    site,
                                                    ep,
                                                    actualPlan.engine,
                                                    autoSwitchDrive,
                                                    MpvPlayer.isAvailable(),
                                                    PlaybackController.wasLoopbackCacheOrHlsUrl(
                                                            effective),
                                                    p.isUnsupportedDolbyVisionProfile5(),
                                                    renewedDriveStream);
                                    if (recovery == NETDISK_RECOVERY_RENEW) {
                                        renewedDriveStream = true;
                                        lastDriveRenewAtMs =
                                                android.os.SystemClock.elapsedRealtime();
                                        driveRenewCount++;
                                        String dk = streamDrive();
                                        Cms.Config siteCfg =
                                                PlaybackController.playbackConfig(a, site);
                                        String scope =
                                                site != null
                                                        ? NetdiskCookieSync.siteScope(siteCfg, site)
                                                        : "";
                                        boolean needsCookieSync =
                                                !a.privateMode
                                                        && !dk.isEmpty()
                                                        && !MobileWebsiteDriveAccess.managed(a, dk)
                                                        && NetdiskStore.isLoggedIn(a, dk)
                                                        && !NetdiskCookieSync
                                                                .authorizedSiteAccounts(a, scope)
                                                                .containsKey(dk);
                                        if (needsCookieSync) {
                                            final int syncSerial = loadSerial;
                                            showInlineLoading("正在同步网盘 Cookie 并重新获取播放地址…");
                                            NetdiskCookieSync.syncAllSourcesAsync(
                                                    a,
                                                    siteCfg,
                                                    false,
                                                    true,
                                                    rep -> {
                                                        if (closed
                                                                || syncSerial != loadSerial
                                                                || a.isFinishing()
                                                                || a.isDestroyed()
                                                                || a.inlinePlayer != this) {
                                                            return;
                                                        }
                                                        a.resolvePlayer(
                                                                site,
                                                                video,
                                                                activeLine,
                                                                rawEpisode);
                                                    });
                                        } else {
                                            showInlineLoading("正在重新获取网盘播放地址…");
                                            a.resolvePlayer(site, video, activeLine, rawEpisode);
                                        }
                                    } else if (recovery == NETDISK_RECOVERY_RETRY_STREAM) {
                                        startResolvedStream();
                                    } else {
                                        showInlineFailure("网盘读取中断，点击重试或切换线路");
                                    }
                                    return;
                                }
                                boolean autoSwitch =
                                        a.mobilePrefs().getBoolean(Prefs.AUTO_SWITCH_KERNEL, true);
                                JSONObject media = ep != null ? ep.media : null;
                                if (!autoSwitch
                                        && actualPlan.engine == PlaybackController.ENGINE_MPV
                                        && what == MpvPlayer.ERROR_WHAT_FD_LEAK
                                        && media != null
                                        && !media.optBoolean(
                                                PlaybackController.MEDIA_KEY_MPV_FD_RETRY)) {
                                    try {
                                        media.put(PlaybackController.MEDIA_KEY_MPV_FD_RETRY, true);
                                    } catch (Exception ignored) {
                                    }
                                    int resumePos = captureResumePosition();
                                    if (resumePos > 0) {
                                        a.resumeAt = resumePos;
                                    }
                                    startResolvedStream();
                                    showInlineLoading("检测到播放器渲染句柄异常，正在自动恢复 MPV…");
                                    return;
                                }
                                if (!autoSwitch
                                        && actualPlan.engine == PlaybackController.ENGINE_MPV
                                        && what == -2
                                        && media != null
                                        && !media.optBoolean(
                                                PlaybackController.MEDIA_KEY_MPV_FREEZE_RETRY)) {
                                    try {
                                        if (mp instanceof MpvPlayer) {
                                            media.put(
                                                    PlaybackController
                                                            .MEDIA_KEY_MPV_FREEZE_FROM_HWDEC,
                                                    ((MpvPlayer) mp).currentHwdecForFreezeRetry());
                                        }
                                        media.put(
                                                PlaybackController.MEDIA_KEY_MPV_FREEZE_RETRY,
                                                true);
                                    } catch (Exception ignored) {
                                    }
                                    int resumePos = captureResumePosition();
                                    if (resumePos > 0) {
                                        a.resumeAt = resumePos;
                                    }
                                    startResolvedStream();
                                    showInlineLoading("检测到画面卡住，正在恢复 MPV 解码管线…");
                                    return;
                                }
                                boolean proxyFailureCandidate =
                                        what != MpvPlayer.ERROR_WHAT_VIDEO_FREEZE
                                                && what != MpvPlayer.ERROR_WHAT_FD_LEAK
                                                && PlaybackController.wasLoopbackCacheOrHlsUrl(
                                                        effective);
                                String reason =
                                        unavailable
                                                ? null
                                                : PlaybackController.advanceFallbackPlan(
                                                        media,
                                                        actualPlan.engine,
                                                        actualPlan.softwareFallback,
                                                        autoSwitch,
                                                        MpvPlayer.isAvailable(),
                                                        proxyFailureCandidate,
                                                        p.isUnsupportedDolbyVisionProfile5());
                                if (reason != null) {
                                    int resumePos = captureResumePosition();
                                    if (resumePos > 0) {
                                        a.resumeAt = resumePos;
                                    }
                                    startResolvedStream();
                                    return;
                                }
                                if (site != null && video != null && rawEpisode != null) {
                                    MobileLineJournal.observe(
                                            a,
                                            mp,
                                            site.key,
                                            video.id,
                                            activeLine,
                                            rawEpisode.name,
                                            0);
                                }
                                if (autoSwitch
                                        && MobileVodRecovery.allowLineChange(a, site)
                                        && video != null
                                        && video.lines != null
                                        && video.lines.size() > 1
                                        && activeLine != null
                                        && rawEpisode != null) {
                                    int curLineIdx = video.lines.indexOf(activeLine);
                                    int hopCount =
                                            rawEpisode.media != null
                                                    ? rawEpisode.media.optInt("_lineHopCount", 0)
                                                    : 0;
                                    if (curLineIdx >= 0
                                            && hopCount < Math.min(3, video.lines.size() - 1)) {
                                        Cms.Line nextLine = null;
                                        Cms.Episode nextEp = null;
                                        java.util.Set<String> triedLines =
                                                PlaybackLineSelection.tried(rawEpisode, activeLine);
                                        for (Cms.Line candLine :
                                                MobileLineJournal.ranked(
                                                        a,
                                                        site,
                                                        video,
                                                        activeLine,
                                                        rawEpisode,
                                                        video.lines)) {
                                            if (candLine == null
                                                    || candLine == activeLine
                                                    || triedLines.contains(
                                                            PlaybackLineSelection.lineKey(
                                                                    candLine))) continue;
                                            Cms.Episode candEp =
                                                    PlaybackController.findMatchingEpisode(
                                                            candLine, activeLine, rawEpisode);
                                            if (candEp != null
                                                    && PlaybackController.canAutoHopToLine(
                                                            a, site, candLine, candEp)) {
                                                nextLine = candLine;
                                                nextEp = candEp;
                                                break;
                                            }
                                        }
                                        if (nextEp != null
                                                && nextLine != null
                                                && nextLine != activeLine) {
                                            if (nextEp.media == null) {
                                                nextEp.media = new JSONObject();
                                            }
                                            PlaybackLineSelection.markHop(
                                                    rawEpisode, activeLine, nextEp);
                                            MobileVodRecovery.mark(nextEp);
                                            int position = captureResumePosition();
                                            if (!prepared
                                                    && a.resumeAt > 0
                                                    && (a.historyRecovery != null
                                                            || a.historyFallbackBookmark != null)) {
                                                position = a.resumeAt;
                                            } else if (unavailable && !prepared) {
                                                position =
                                                        PlaybackController.onMissingStream(
                                                                a, site, video, nextLine, nextEp,
                                                                position);
                                            }
                                            a.resumeAt =
                                                    MobileTransferClock.confirmed(
                                                            rawEpisode,
                                                            nextEp,
                                                            position,
                                                            mp.getDuration());
                                            a.toast("当前线路异常，已自动切换至 " + nextLine.name);
                                            startEpisode(
                                                    site, video, nextLine, nextEp, tmdbId, isTv,
                                                    seasonNum, epNum, null, false);
                                            return;
                                        }
                                    }
                                }
                                if (!prepared
                                        && PlaybackController.tryHistoryCrossSourceFailover(
                                                a,
                                                site,
                                                a.resumeAt,
                                                PlaybackFailure.startReason(
                                                        what, p.libraryHttpStatus()))) {
                                    releaseInternalPlayer();
                                    return;
                                }
                                flushHistoryProgress();
                                playbackErrored = true;
                                String hint;
                                if (rejected) {
                                    hint =
                                            PlaybackFailure.startReason(what, p.libraryHttpStatus())
                                                    + "，请重试或切换线路";
                                } else if (PlaybackFailure.mediaResponseError(what)) {
                                    hint = PlaybackFailure.message(what, p.libraryHttpStatus());
                                } else {
                                    hint =
                                            "播放失败（"
                                                    + actualPlan.engineLabel
                                                    + (autoSwitch
                                                            ? "），可点右上角外部播放或右下角全屏重试"
                                                            : "，已关闭自动切核），请手动切换内核或线路");
                                }
                                releaseInternalPlayer();
                                showInlineFailure(hint);
                            };

                    if (rejected
                            && MobileCmsRenewal.start(
                                    a,
                                    site,
                                    video,
                                    ep,
                                    what,
                                    p.libraryHttpStatus(),
                                    prepared,
                                    () ->
                                            !closed
                                                    && !prepared
                                                    && serial == loadSerial
                                                    && player == mp
                                                    && a.inlinePlayer == this,
                                    continueInlineError)) {
                        renewing[0] = true;
                        return true;
                    }
                    if (!unavailable
                            && PlaybackController.shouldProbeIsoOnPlaybackError(
                                    site != null && "live".equals(site.key),
                                    actualPlan.engine == PlaybackController.ENGINE_MPV,
                                    what,
                                    prepared,
                                    ep)) {
                        isoProbeInFlight = true;
                        try {
                            if (ep.media == null) ep.media = new JSONObject();
                            ep.media.put(PlaybackController.MEDIA_KEY_ISO_PROBE_ATTEMPTED, true);
                        } catch (Exception ignored) {
                        }
                        String normProbeUrl = ep.url;
                        if (Cms.isHttp(ep.url)) {
                            try {
                                normProbeUrl =
                                        ProxyAddress.normalizeMediaHttpUrl(
                                                Cms.normalizeHttp(ep.url));
                            } catch (Exception ignored) {
                                normProbeUrl = ProxyAddress.normalizeMediaHttpUrl(ep.url);
                            }
                        }
                        final String probeTarget = normProbeUrl;
                        final Map<String, String> probeHeaders =
                                site != null
                                        ? Cms.inheritedHeaders(site.api, ep.url, site.headers)
                                        : new java.util.LinkedHashMap<>();
                        Cms.mergeHeaders(probeHeaders, ep.headers);
                        final int resumePos = captureResumePosition();
                        showInlineLoading("正在识别媒体格式…");
                        PlaybackController.PLAYER_RESOLVE.execute(
                                () -> {
                                    boolean detectedIso =
                                            BlurayIsoProxy.probeIsIsoStream(
                                                    probeTarget, probeHeaders);
                                    a.ui.post(
                                            () -> {
                                                if (closed
                                                        || serial != loadSerial
                                                        || player != mp) {
                                                    return;
                                                }
                                                isoProbeInFlight = false;
                                                if (detectedIso) {
                                                    try {
                                                        ep.media.put("_isoHint", true);
                                                        ep.media.remove(
                                                                PlaybackController
                                                                        .MEDIA_KEY_DIRECT_URL_FALLBACK);
                                                        PlaybackController
                                                                .clearTransientFallbackFlags(
                                                                        ep.media);
                                                    } catch (Exception ignored) {
                                                    }
                                                    if (resumePos > 0) a.resumeAt = resumePos;
                                                    showInlineLoading("检测到蓝光/DVD 原盘镜像，正在挂载正片流…");
                                                    startResolvedStream();
                                                } else {
                                                    hideInlineStatus();
                                                    continueInlineError.run();
                                                }
                                            });
                                });
                        return true;
                    }
                    continueInlineError.run();
                    return true;
                });
    }

    private void handleInlineCompletion(MoviePlayer mp) {
        if (!prepared || completed || restarting || closingWithTransition || playbackErrored)
            return;
        int duration = mp.getDuration();
        if (site != null
                && video != null
                && rawEpisode != null
                && duration > 0
                && mp.getCurrentPosition() >= duration - 1500) {
            ViewingLibrary.observeFrame(a, site.key, video.id, rawEpisode.name, mp, true);
        }
        boolean canPlay = !userPaused && !pausedForBackground;
        // startEpisode already checkpoints the outgoing episode before cancelling its danmu.
        if (canPlay && stepNextEpisode(false)) return;
        flushHistoryProgress();
        completed = true;
        a.ui.removeCallbacks(ticker);
        int repeatMode = a.prefs.getInt(Prefs.REPEAT_MODE, 0);
        boolean repeatCurrent =
                repeatMode == 1
                        || (repeatMode == 2
                                && resolveEpisodeIndex(activeLine, rawEpisode) == 0
                                && activeLine.episodes.size() == 1);
        if (canPlay && repeatCurrent) {
            int intro = Math.max(0, PlaybackControls.getVideoIntro(a, site, video));
            int target = intro * 1000L < duration - 1000L ? intro * 1000 : 0;
            try {
                mp.seekTo(target);
                danmu.seekSettled(target);
                mp.start();
                restarting = true;
                completed = false;
                lastKnownPosMs = target;
                a.resumeAt = resumeFloor = 0;
                resumeAnchor = null;
                syncPlayPauseVisual(true);
                a.ui.post(ticker);
                return;
            } catch (Exception ignored) {
                // Keep the replay button available if this engine cannot restart in place.
            }
        }
        userPaused = true;
        syncPlayPauseVisual(false);
    }

    private boolean stepNextEpisode(boolean manual) {
        int idx = resolveEpisodeIndex(activeLine, rawEpisode);
        if (idx < 0) return false;
        int repeatMode = a.prefs.getInt(Prefs.REPEAT_MODE, 0);
        int nextIdx =
                resolveNextEpisodeIndex(
                        idx,
                        activeLine.episodes.size(),
                        manual || a.prefs.getBoolean(Prefs.AUTO_NEXT, true),
                        manual && repeatMode == 1 ? 0 : repeatMode);
        if (nextIdx < 0 || nextIdx == idx) return false;
        Cms.Episode next = activeLine.episodes.get(nextIdx);
        if (next == null || next == rawEpisode) return false;
        // Preserve any season numbering offset when a list wraps back to its first episode.
        int nextNumber = nextIdx == 0 ? Math.max(1, epNum - idx) : epNum + 1;
        a.resumeAt = 0;
        lastManualSwitchMs = 0;
        startEpisode(site, video, activeLine, next, tmdbId, isTv, seasonNum, nextNumber);
        lastManualSwitchMs = 0;
        return true;
    }

    private void togglePlayPause() {
        if (player == null || !prepared) return;
        if (player.isPlaying() || (!userPaused && !completed && !pausedForBackground)) {
            userPaused = true;
            MobileVodRecovery.suspend(player);
            player.pause();
            syncPlayPauseVisual(false);
            flushHistoryProgress();
        } else {
            if (completed) {
                completed = false;
                try {
                    player.seekTo(0);
                    danmu.seekSettled(0);
                } catch (Exception ignored) {
                }
            }
            userPaused = false;
            pausedForBackground = false;
            player.start();
            MobileVodRecovery.resume(player);
            syncPlayPauseVisual(true);
            a.ui.removeCallbacks(ticker);
            a.ui.post(ticker);
        }
    }

    void pause() {
        if (player != null) {
            userPaused = true;
            MobileVodRecovery.suspend(player);
            try {
                player.pause();
            } catch (Exception ignored) {
            }
            syncPlayPauseVisual(false);
            flushHistoryProgress();
        }
    }

    int captureResumePosition() {
        int pos = 0;
        if (player != null && prepared) {
            try {
                pos = Math.max(0, player.getCurrentPosition());
            } catch (Exception ignored) {
            }
        }
        return PlaybackController.resolveFallbackResumePosition(
                pos, lastKnownPosMs, a != null ? a.resumeAt : 0);
    }

    void updateCanonicalIdentity(String tmdbKey, String doubanId, String mediaYear) {
        String ct = WatchHistory.sanitizeTmdbKey(tmdbKey);
        if (!ct.isEmpty()) this.activeTmdbKey = ct;
        String cd = WatchHistory.sanitizeDoubanId(doubanId);
        if (!cd.isEmpty()) this.activeDoubanId = cd;
        String cy = WatchHistory.sanitizeMediaYear(mediaYear);
        if (!cy.isEmpty()) this.activeMediaYear = cy;
    }

    WatchHistory.Entry snapshotCurrentBookmark() {
        if (site == null
                || "live".equals(site.key)
                || "download".equals(site.key)
                || video == null
                || activeLine == null
                || rawEpisode == null) {
            return null;
        }
        int pos = captureResumePosition();
        int dur = lastKnownDurMs;
        if (player != null && prepared) {
            try {
                int liveDur = Math.max(0, player.getDuration());
                if (liveDur > 0) dur = liveDur;
            } catch (Exception ignored) {
            }
        }
        if (pos <= 0 && matchedSavedBookmark != null && matchedSavedBookmark.position > 0) {
            pos = matchedSavedBookmark.position;
        }
        if (dur <= 0 && matchedSavedBookmark != null && matchedSavedBookmark.duration > 0) {
            dur = matchedSavedBookmark.duration;
        }
        return WatchHistory.buildPlaybackEntry(
                site.key,
                video.id,
                video.title,
                video.poster,
                activeLine.rawName(),
                activeLine.lineId(),
                NetdiskStore.detectLineDriveKey(activeLine),
                rawEpisode.name,
                rawEpisode.url != null ? rawEpisode.url : "",
                resolveEpisodeIndex(activeLine, rawEpisode),
                pos,
                dur,
                System.currentTimeMillis(),
                matchedSavedBookmark,
                activeTmdbKey,
                activeDoubanId,
                activeMediaYear);
    }

    void flushHistoryProgress() {
        if (completed || restarting || (player == null && lastKnownPosMs <= 0)) return;
        try {
            int pos = 0;
            int dur = 0;
            if (player != null && prepared) {
                pos = Math.max(0, player.getCurrentPosition());
                dur = Math.max(0, player.getDuration());
            }
            if (pos <= 0) pos = lastKnownPosMs;
            if (dur <= 0) dur = lastKnownDurMs;
            if (dur > 0) {
                saveHistoryProgress(pos, dur, true);
            }
        } catch (Exception ignored) {
        }
    }

    private void expandToShortDramaMode() {
        expandToFullscreenInternal(true);
    }

    private void expandToFullscreen() {
        expandToFullscreenInternal(false);
    }

    private PlaybackController.LivePlayerHandoff detachForFullscreenHandoff(
            Cms.Site s, Cms.Video v, Cms.Line l, Cms.Episode raw, Cms.Episode res) {
        if (!PlaybackController.canHandoffLivePlayer(player, prepared) || res == null) {
            return null;
        }
        MoviePlayer live = player;
        boolean wasPlaying = false;
        int vw = 0;
        int vh = 0;
        boolean hdr = false;
        try {
            wasPlaying =
                    live.isPlaying()
                            || (!userPaused
                                    && !pausedForBackground
                                    && !completed
                                    && !playbackErrored);
            vw = live.getVideoWidth();
            vh = live.getVideoHeight();
            hdr = live.isHdrVideo();
        } catch (Exception ignored) {
        }
        VideoOutput.RetainedSurface retained =
                (VideoOutput.canTransferTexture(live) && surfaceView != null)
                        ? surfaceView.detachTextureForHandoff()
                        : null;
        boolean compatibleOutput =
                retained != null
                        || (surfaceView != null && !surfaceView.usesSurfaceView())
                        || live instanceof MpvPlayer;
        String leaseId = res.media != null ? res.media.optString("_cloudLeaseId", "") : "";
        PlaybackController.EnginePlan plan = activeEnginePlan;

        flushHistoryProgress();
        PlaybackController.detachAllPlayerListeners(live);
        if (retained == null) {
            try {
                live.setSurface(null);
            } catch (Exception ignored) {
            }
        }
        // Clear ownership BEFORE detach() so detach() tears down inline UI without releasing live.
        this.player = null;
        this.prepared = false;
        this.activeEnginePlan = null;
        detach(true);
        return new PlaybackController.LivePlayerHandoff(
                live,
                s,
                v,
                l,
                raw,
                res,
                plan,
                wasPlaying,
                vw,
                vh,
                hdr,
                compatibleOutput,
                leaseId,
                retained);
    }

    boolean shrinkToFloatingMiniPlayer() {
        if (closed || !PlaybackController.canHandoffLivePlayer(player, prepared)) {
            return false;
        }
        Cms.Site s = site;
        Cms.Video v = video;
        Cms.Line l = activeLine;
        Cms.Episode raw = rawEpisode;
        Cms.Episode res = resolvedEpisode;
        if (res != null) {
            if (res.media == null) res.media = new JSONObject();
            try {
                if (tmdbId > 0) {
                    res.media.put("_tmdbId", tmdbId);
                    res.media.put("_isTv", isTv);
                    res.media.put("_seasonNum", seasonNum);
                    res.media.put("_epNum", epNum);
                }
            } catch (Exception ignored) {
            }
        }
        PlaybackController.LivePlayerHandoff handoff =
                detachForFullscreenHandoff(s, v, l, raw, res);
        if (handoff == null) return false;
        boolean mounted = MobileFloatingMiniPlayer.show(a, handoff) != null;
        if (onClosed != null) {
            onClosed.run();
        }
        return mounted;
    }

    private void expandToFullscreenInternal(boolean shortDrama) {
        Cms.Site s = site;
        Cms.Video v = video;
        Cms.Line l = activeLine;
        Cms.Episode raw = rawEpisode;
        Cms.Episode res = resolvedEpisode;
        int pos = captureResumePosition();
        if (res != null) {
            if (res.media == null) res.media = new JSONObject();
            try {
                if (tmdbId > 0) {
                    res.media.put("_tmdbId", tmdbId);
                    res.media.put("_isTv", isTv);
                    res.media.put("_seasonNum", seasonNum);
                    res.media.put("_epNum", epNum);
                }
            } catch (Exception ignored) {
            }
        }
        PlaybackController.setShortDramaMode(a, shortDrama);
        PlaybackController.LivePlayerHandoff handoff =
                detachForFullscreenHandoff(s, v, l, raw, res);
        if (handoff != null) {
            if (onClosed != null) onClosed.run();
            a.activeLine = l;
            a.activeEpisode = raw;
            a.resumeAt = 0;
            PlaybackController.LivePlayerHandoff staleHandoff = a.pendingLiveHandoff;
            a.pendingLiveHandoff = handoff;
            if (staleHandoff != null && staleHandoff != handoff) {
                PlaybackController.cleanupOrphanedLiveHandoff(
                        a,
                        staleHandoff,
                        handoff.cloudLeaseId,
                        PlaybackController.extractEpisodeBlurayLeaseId(handoff.resolvedEpisode));
            }
            PlaybackController.openPlayer(a, s, v, res);
            return;
        }
        if (res != null) {
            flushHistoryProgress();
            detach(false, true);
            if (onClosed != null) onClosed.run();
            a.activeLine = l;
            a.activeEpisode = raw;
            a.resumeAt = pos;
            PlaybackController.openPlayer(a, s, v, res);
            return;
        }
        if (s != null && v != null && l != null && raw != null) {
            pendingExpandFullscreen = true;
            pendingExpandShortDrama = shortDrama;
            showInlineLoading("正在解析并进入全屏…");
            if (a.playbackLoading == null) {
                a.resolvePlayer(s, v, l, raw);
            }
        }
    }

    private void saveHistoryProgress(int pos, int dur, boolean force) {
        if (completed || restarting || a.privateMode || a.switchingPrivacy) {
            return;
        }
        if (site == null
                || "live".equals(site.key)
                || "download".equals(site.key)
                || video == null
                || activeLine == null
                || rawEpisode == null
                || dur <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        String lineKey = activeLine.rawName();
        String lineId = activeLine.lineId();
        String epUrl = rawEpisode.url != null ? rawEpisode.url : "";
        String epKey =
                site.key
                        + "\n"
                        + video.id
                        + "\n"
                        + (lineId.isEmpty() ? lineKey : lineId)
                        + "\n"
                        + rawEpisode.name
                        + "\n"
                        + epUrl;
        if (pos >= resumeFloor) resumeFloor = 0;
        pos = Math.max(pos, resumeFloor);
        if (!checkpointPolicy.shouldWrite(now, pos, dur, epKey, force)) {
            return;
        }
        WatchHistory.Entry entry =
                WatchHistory.buildPlaybackEntry(
                        site.key,
                        video.id,
                        video.title,
                        video.poster,
                        lineKey,
                        lineId,
                        NetdiskStore.detectLineDriveKey(activeLine),
                        rawEpisode.name,
                        epUrl,
                        resolveEpisodeIndex(activeLine, rawEpisode),
                        pos,
                        dur,
                        now,
                        matchedSavedBookmark,
                        activeTmdbKey,
                        activeDoubanId,
                        activeMediaYear);
        entry.resumeAnchor = resumeAnchor;
        WatchHistory.enqueueUpsert(a.historyPersistence(), entry, force);
        MobileDynamicPill.markPlaybackReturned();
        CloudSyncDialog.scheduleAutoPush(a, force);
    }

    static final int NETDISK_RECOVERY_FAIL = 0;
    static final int NETDISK_RECOVERY_RETRY_STREAM = 1;
    static final int NETDISK_RECOVERY_RENEW = 2;

    static boolean tryAdvanceInlineQuality(Cms.Site site, Cms.Episode ep) {
        if (ep == null || ep.media == null) return false;
        org.json.JSONArray qualities = ep.media.optJSONArray("qualities");
        int qIdx = ep.media.optInt("_qualityIdx", 0);
        if (qualities == null || qIdx + 1 >= qualities.length()) return false;
        for (int nextIdx = qIdx + 1; nextIdx < qualities.length(); nextIdx++) {
            JSONObject nextQ = qualities.optJSONObject(nextIdx);
            String nextUrl = nextQ != null ? nextQ.optString("url", "").trim() : "";
            if (nextUrl.isEmpty() || LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) continue;
            if (!MediaOptions.looksLikePlayableUrl(nextUrl)) continue;
            try {
                ep.media.put("_qualityIdx", nextIdx);
                PlaybackController.clearTransientFallbackFlags(ep.media);
                ep.media.remove(PlaybackController.MEDIA_KEY_DIRECT_URL_FALLBACK);
                ep.media.remove(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH);
                ep.media.remove(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS);
            } catch (Exception ignored) {
            }
            PlaybackController.applyCandidateHeaders(site, ep, nextQ);
            ep.url = LocalProxy.rewrite(nextUrl);
            return true;
        }
        return false;
    }

    static boolean isNetdiskRecoverableError(int activeEngine, int what) {
        if (what >= 2000 && what < 3000) return true;
        return activeEngine == PlaybackController.ENGINE_MPV && what == -1;
    }

    static int decideNetdiskStreamRecovery(
            Cms.Site site,
            Cms.Episode ep,
            int activeEngine,
            boolean autoSwitchKernel,
            boolean mpvAvailable,
            boolean wasLoopbackCacheOrHls,
            boolean unsupportedDv5,
            boolean alreadyRenewedDriveStream) {
        JSONObject media = ep != null ? ep.media : null;
        if (autoSwitchKernel
                && wasLoopbackCacheOrHls
                && media != null
                && !media.optBoolean(PlaybackController.MEDIA_KEY_DIRECT_URL_FALLBACK)) {
            try {
                media.put(PlaybackController.MEDIA_KEY_DIRECT_URL_FALLBACK, true);
                PlaybackController.clearTransientFallbackFlags(media);
            } catch (Exception ignored) {
            }
            return NETDISK_RECOVERY_RETRY_STREAM;
        }
        if (tryAdvanceInlineQuality(site, ep)) {
            return NETDISK_RECOVERY_RETRY_STREAM;
        }
        if (!alreadyRenewedDriveStream) {
            return NETDISK_RECOVERY_RENEW;
        }
        if (autoSwitchKernel
                && media != null
                && (activeEngine == PlaybackController.ENGINE_MEDIA3
                        || activeEngine == PlaybackController.ENGINE_IJK)) {
            JSONObject drmObj = media.optJSONObject("drm");
            String drmScheme =
                    drmObj == null
                            ? media.optString("drmScheme", "")
                            : drmObj.optString("scheme", drmObj.optString("type", ""));
            if (mpvAvailable
                    && drmScheme.isEmpty()
                    && !media.optBoolean("_mpvFallback")
                    && !media.optBoolean(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK)
                    && !media.optBoolean(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                    && !media.optBoolean(PlaybackController.MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
                try {
                    media.put(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK, true);
                    if (unsupportedDv5) {
                        media.put(PlaybackController.MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
                    }
                } catch (Exception ignored) {
                }
                return NETDISK_RECOVERY_RETRY_STREAM;
            }
            if (!unsupportedDv5 && !media.optBoolean("_systemFallback")) {
                try {
                    media.put("_systemFallback", true);
                } catch (Exception ignored) {
                }
                return NETDISK_RECOVERY_RETRY_STREAM;
            }
        }
        // When MPV was the initial kernel (not already a fallback from Media3/IJK), allow one
        // fallback to Media3 before failing with "网盘读取中断".
        if (autoSwitchKernel
                && media != null
                && activeEngine == PlaybackController.ENGINE_MPV
                && !unsupportedDv5
                && !media.optBoolean(PlaybackController.MEDIA_KEY_TRY_MPV_FALLBACK)
                && !media.optBoolean("_mpvFallback")
                && !media.optBoolean("_mpvToMedia3Fallback")) {
            try {
                media.put("_mpvFallback", true);
                media.put("_mpvToMedia3Fallback", true);
            } catch (Exception ignored) {
            }
            return NETDISK_RECOVERY_RETRY_STREAM;
        }
        return NETDISK_RECOVERY_FAIL;
    }

    private void releaseInternalPlayer() {
        releaseInternalPlayer(false);
    }

    private void releaseInternalPlayer(boolean preserveLeasesForHandoff) {
        restarting = false;
        preparation.clear(a.ui);
        if (pendingSwitch != null) {
            a.ui.removeCallbacks(pendingSwitch);
            pendingSwitch = null;
        }
        updateBufferingStatus(false);
        chromePlaying = false;
        a.ui.removeCallbacks(fadeChrome);
        danmu.release();
        isoProbeInFlight = false;
        loadSerial++;
        if (a.inlinePlayer == this) VideoOutput.setWindowHdrMode(a, false);
        a.ui.removeCallbacks(ticker);
        prepared = false;
        a.syncAutoPip();
        activeEnginePlan = null;
        checkpointPolicy.reset();
        if (subtitleView != null) {
            subtitleView.setCues(Collections.emptyList());
        }
        if (player != null) {
            MoviePlayer outgoing = player;
            player = null;
            try {
                PlaybackEngineCleanup.release(outgoing);
            } catch (Exception ignored) {
            }
        }
        if (!preserveLeasesForHandoff) {
            String keepId = resolvedEpisode != null && !closed ? activeBlurayLeaseId() : "";
            BlurayIsoProxy.releaseInactiveLeases(a, keepId);
        }
    }

    private int stageHeight(int width, int height, int topInset) {
        return MobileWatchPage.inlineHeight(
                a, width, height, topInset, a.navigationBarHeight(), watchMode);
    }

    void closeWithTransition() {
        if (closed || closingWithTransition) return;
        if (MobileMotion.isReduced(a) || container == null || !container.isAttachedToWindow()) {
            closeAndNotify();
            return;
        }
        closingWithTransition = true;
        if (player != null) {
            MobileVodRecovery.suspend(player);
            try {
                if (player.isPlaying()) {
                    player.pause();
                }
            } catch (Throwable ignored) {
            }
        }
        container.animate().cancel();
        container
                .animate()
                .alpha(0f)
                .translationY(-a.dp(18))
                .scaleX(0.965f)
                .scaleY(0.965f)
                .setDuration(180L)
                .setInterpolator(MotionTokens.createAccelerateInterpolator())
                .withEndAction(
                        () -> {
                            if (container != null) {
                                container.setAlpha(1f);
                                container.setTranslationY(0f);
                                container.setScaleX(1f);
                                container.setScaleY(1f);
                            }
                            closingWithTransition = false;
                            if (!closed) {
                                closeAndNotify();
                            }
                        })
                .start();
    }

    void closeAndNotify() {
        MobileDynamicPill.markPlaybackReturned();
        detach(false);
        if (onClosed != null) {
            onClosed.run();
        }
    }

    void detach() {
        detach(false);
    }

    private void detach(boolean preserveLeasesForHandoff) {
        detach(preserveLeasesForHandoff, preserveLeasesForHandoff);
    }

    private void detach(boolean preserveLeasesForHandoff, boolean keepDanmuPreload) {
        flushHistoryProgress();
        closed = true;
        if (!keepDanmuPreload) danmu.cancel(site, video, rawEpisode);
        closingWithTransition = false;
        if (container != null) {
            container.animate().cancel();
        }
        pendingExpandFullscreen = false;
        pendingExpandShortDrama = false;
        if (a.playbackLoading != null) {
            a.clearPlaybackLoading();
        }
        if (sizeHost != null) sizeHost.removeOnLayoutChangeListener(sizeListener);
        episodeToken++;
        releaseInternalPlayer(preserveLeasesForHandoff);
        if (a.inlinePlayer == this) {
            a.inlinePlayer = null;
        }
        if (!preserveLeasesForHandoff) {
            BlurayIsoProxy.releaseInactiveLeases(a);
        }
        if (a.player == null && !MobileFloatingMiniPlayer.isPlaying(a)) {
            a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        // A live player / source lease can outlive this layer. Its old output cannot.
        if (surfaceView != null) {
            surfaceView.discard();
            surfaceView = null;
            renderSurface = null;
        }
        if (container != null && container.getParent() instanceof ViewGroup) {
            ((ViewGroup) container.getParent()).removeView(container);
        }
        if (hostSlot != null) {
            hostSlot.setVisibility(View.GONE);
        }
    }
}
