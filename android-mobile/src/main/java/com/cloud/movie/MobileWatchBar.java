package com.cloud.movie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Landscape VOD controls. The player's gesture and media dispatchers stay authoritative. */
final class MobileWatchBar extends LinearLayout {
    private final MainActivity a;
    private final PlaybackControls controls;
    private final int hit, iconSize;
    private final FrameLayout play, next, danmu;
    private final MobileIcons.IconView playIcon, danmuIcon;
    private final TextView source, speed, quality;
    private final boolean steppers, showDanmu;
    private final WatchStreamInfo info = new WatchStreamInfo();
    private String lastLabel;
    private int state = -1;

    MobileWatchBar(PlaybackControls controls, int flags) {
        super(controls.a);
        this.controls = controls;
        a = controls.a;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setTag("mobile-horizontal-deck");
        setMotionEventSplittingEnabled(false);
        boolean narrow = Math.max(a.windowWidth(), a.windowHeight()) < a.dp(670);
        hit = a.dp(narrow ? 42 : 52);
        iconSize = a.dp(narrow ? 20 : 22);
        steppers =
                MobilePlayerHudButtons.isToggleEnabled(
                        flags, MobilePlayerHudButtons.TOGGLE_LEFT_STEPPERS);
        showDanmu =
                MobilePlayerHudButtons.isToggleEnabled(
                        flags, MobilePlayerHudButtons.TOGGLE_LEFT_DANMAKU);
        play =
                icon(
                        MobileIcons.IC_PLAY,
                        "播放",
                        "play-pause",
                        () -> {
                            a.togglePlayback();
                            a.showControls(true);
                        });
        playIcon = (MobileIcons.IconView) play.getChildAt(0);
        next =
                icon(
                        MobileIcons.IC_NEXT_EP,
                        "下一集",
                        "next",
                        () -> {
                            if (!controls.step(1)) a.toast("已经是最后一集");
                        });
        next.setOnLongClickListener(
                v -> {
                    if (!controls.step(-1)) a.toast("已经是第一集");
                    return true;
                });
        danmu =
                icon(
                        MobileIcons.IC_PLAYER_DANMU,
                        "弹幕",
                        "danmu",
                        controls::toggleMobileDanmakuFromDeck);
        danmuIcon = (MobileIcons.IconView) danmu.getChildAt(0);
        danmu.setOnLongClickListener(
                v -> {
                    controls.openDanmuSettingsPanel();
                    return true;
                });
        icon(MobileIcons.IC_SUBTITLE, "字幕", "subtitles", controls::showMobileSubtitleSheet);
        icon(MobileIcons.IC_VOLUME, "音轨", "audio-tracks", () -> controls.tracks(1));
        addView(new View(a), new LayoutParams(0, 1, 1));
        source = label("换源  ›", "lines", controls::chooseLine, 0);
        source.setMaxWidth(a.dp(narrow ? 87 : 182));
        quality = label("画质", "quality", controls::showQualityAndVideoTrackSheet, 0);
        speed = label("1.0×", "speed", controls::speed, 0);
        label("选集", "episodes", controls::chooseEpisodes, MobileIcons.IC_LAYOUT_GRID);
        refresh(true);
    }

    private void button(View view, String key, Runnable task) {
        view.setTag("mobile-deck-" + key);
        view.setOnClickListener(
                v -> {
                    if (a.touchPlayerGesture != null) a.touchPlayerGesture.cancelActiveGesture();
                    controls.menuAnchor = v;
                    task.run();
                });
        MobileMotion.bindPress(view, .92f);
    }

    private FrameLayout icon(int id, String desc, String key, Runnable task) {
        FrameLayout holder = new FrameLayout(a);
        button(holder, key, task);
        holder.setContentDescription(desc);
        holder.addView(
                MobileIcons.create(a, id, id == MobileIcons.IC_PLAYER_DANMU ? 22 : 20, Color.WHITE),
                new FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER));
        addView(holder, new LayoutParams(hit, hit));
        return holder;
    }

    private TextView label(String name, String key, Runnable task, int glyph) {
        LinearLayout host = a.row();
        host.setGravity(Gravity.CENTER);
        button(host, key, task);
        int pad = a.dp(hit < a.dp(48) ? 7 : 12);
        host.setPadding(pad, 0, pad, 0);
        if (glyph != 0) {
            LayoutParams icon = new LayoutParams(a.dp(16), a.dp(16));
            icon.rightMargin = a.dp(4);
            host.addView(MobileIcons.create(a, glyph, 16, Color.WHITE), icon);
        }
        TextView value = a.text(name, hit < a.dp(48) ? 13 : 15, Color.WHITE);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setSingleLine(true);
        value.setEllipsize(TextUtils.TruncateAt.END);
        value.setIncludeFontPadding(false);
        host.addView(value, new LayoutParams(-2, -2));
        addView(host, new LayoutParams(-2, hit));
        return value;
    }

    void refresh(boolean labels) {
        boolean enabled = controls.isDanmakuEnabled();
        int now = (a.playing ? 1 : 0) | (enabled ? 2 : 0);
        if (now != state) {
            state = now;
            playIcon.setIcon(a.playing ? MobileIcons.IC_PAUSE : MobileIcons.IC_PLAY);
            play.setContentDescription(a.playing ? "暂停" : "播放");
            danmuIcon.setTint(enabled ? 0xff65b5ff : Color.WHITE);
            danmu.setContentDescription(enabled ? "关闭弹幕，长按设置" : "开启弹幕，长按设置");
        }
        if (labels) {
            next.setVisibility(
                    steppers && a.activeLine != null && a.activeLine.episodes.size() > 1
                            ? VISIBLE
                            : GONE);
            danmu.setVisibility(showDanmu ? VISIBLE : GONE);
            float rate = a.prefs.getFloat(Prefs.PLAY_SPEED, 1f);
            speed.setText(rate + "×");
            speed.setTextColor(Math.abs(rate - 1f) > .01f ? 0xff65b5ff : Color.WHITE);
        }
        if (info.update(a, controls.site) || lastLabel == null) {
            String label = info.station.isEmpty() ? "换源" : info.station;
            source.setText(label + "  ›");
            source.setContentDescription("切换线路 " + label);
            quality.setText(info.resolution.isEmpty() ? "画质" : info.resolution);
            quality.setContentDescription("画质与视频轨 " + info.resolution);
            lastLabel = info.summary;
            if (a.playerChrome != null) a.playerChrome.setWatchInfo(lastLabel);
        }
    }

    void invalidateTrack() {
        info.invalidate();
    }
}
