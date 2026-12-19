package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** The in-player shortcut sheet. Line labels and checked indexes come from the playback episode. */
final class TvLiveQuickPanel {
    private final MainActivity a;
    private final PlaybackControls owner;
    private final LiveSession session;
    private final int index;
    private final LiveCatalog.Channel channel;
    private final TvLiveModal modal;
    private final LinearLayout panel;
    private final LinearLayout items;
    private View highlightedLine;
    private View restoreFocus;
    private final String restoreTag;

    private TvLiveQuickPanel(MainActivity a, String restoreTag) {
        this.restoreTag = restoreTag;
        this.a = a;
        owner = a.playbackControls;
        session = a.liveSession;
        index = session.index;
        channel = session.channels.get(index);
        modal = new TvLiveModal(a, session, true, true);
        panel = a.vertical();
        panel.setTag("live-quick-panel");
        panel.setPadding(a.dp(24), a.dp(32), a.dp(32), a.dp(24));
        panel.setBackground(TvLiveStyle.panel(a, 0));
        TextView title = text("线路与设置", TvLiveStyle.T_H1, TvLiveStyle.TEXT);
        title.setTypeface(null, Typeface.BOLD);
        panel.addView(title, new LinearLayout.LayoutParams(-1, a.dp(38)));
        ChannelVm.TitleSpec channelSpec = ChannelVm.parseTitleSpec(channel.name);
        String subtitleText = TvLiveHudPolicy.display(channelSpec.title, "当前频道");
        if (!channelSpec.badge.isEmpty()) {
            subtitleText = subtitleText + " · " + channelSpec.badge;
        }
        panel.addView(
                text(subtitleText, TvLiveStyle.T_SUB, TvLiveStyle.MUTED),
                new LinearLayout.LayoutParams(-1, a.dp(26)));

        TvScrollView scroll = new TvScrollView(a);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        items = a.vertical();
        items.setPadding(0, a.dp(4), 0, a.dp(8));
        scroll.addView(items, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    static void show(MainActivity a) {
        if (!LiveController.isTvLivePlayback(a)
                || a.playbackControls.dialogOpen
                || a.liveSession.index < 0
                || a.liveSession.index >= a.liveSession.channels.size()) return;
        new TvLiveQuickPanel(a, "").show();
    }

    private boolean current() {
        return a.liveSession == session
                && a.playbackControls == owner
                && !a.isFinishing()
                && !a.isDestroyed()
                && session.index == index
                && index < session.channels.size()
                && session.channels.get(index) == channel
                && LiveController.isTvLivePlayback(a);
    }

    private Runnable reopen(String tag) {
        return () -> {
            if (current() && !owner.dialogOpen && !TvLiveChannelDrawer.isShowing()) {
                new TvLiveQuickPanel(a, tag).show();
            }
        };
    }

    private void show() {
        buildLines();
        addHeading("播放设置");
        View epg =
                action(
                        "节目单",
                        LiveEpgService.supportsCatchup(channel) ? "支持回看" : "",
                        TvLiveGlyphs.Icon.HISTORY,
                        TvLiveStyle.TEXT,
                        "live-quick-epg",
                        () ->
                                modal.finish(
                                        () -> {
                                            if (current())
                                                TvLiveEpgDialog.show(
                                                        a,
                                                        session,
                                                        channel,
                                                        true,
                                                        reopen("live-quick-epg"));
                                        }));
        String[] aspects = {"适应画面", "铺满屏幕", "16:9", "4:3", "裁切填充"};
        String[] decoders = {"自动", "硬件", "软件"};
        action(
                "画面比例",
                prefLabel(Prefs.ASPECT, aspects),
                TvLiveGlyphs.Icon.CHEVRON_RIGHT,
                TvLiveStyle.TEXT,
                "live-quick-aspect",
                () -> modal.finish(() -> owner.aspect(reopen("live-quick-aspect"))));
        action(
                "解码",
                prefLabel(Prefs.DECODER_MODE, decoders),
                TvLiveGlyphs.Icon.CHEVRON_RIGHT,
                TvLiveStyle.TEXT,
                "live-quick-decoder",
                () -> modal.finish(() -> owner.decoder(reopen("live-quick-decoder"))));
        boolean showTopClock =
                a.prefs == null || a.prefs.getBoolean(Prefs.TV_LIVE_TOP_RIGHT_CLOCK, true);
        action(
                "右上角时钟",
                showTopClock ? "已开启" : "已关闭",
                TvLiveGlyphs.Icon.HISTORY,
                TvLiveStyle.TEXT,
                "live-quick-clock",
                () -> {
                    if (!current()) return;
                    boolean next =
                            !(a.prefs == null
                                    || a.prefs.getBoolean(Prefs.TV_LIVE_TOP_RIGHT_CLOCK, true));
                    if (a.prefs != null) {
                        a.prefs.edit().putBoolean(Prefs.TV_LIVE_TOP_RIGHT_CLOCK, next).apply();
                    }
                    if (a.liveOsd != null) {
                        a.liveOsd.syncPersistentClock();
                        a.liveOsd.status(next ? "已开启右上角时钟" : "已关闭右上角时钟");
                    }
                    modal.finish(reopen("live-quick-clock"));
                });
        boolean favorite = LiveSession.isFavorite(LivePreferences.loadFavorites(a), channel);
        action(
                favorite ? "取消收藏" : "收藏此频道",
                "",
                favorite ? TvLiveGlyphs.Icon.STAR : TvLiveGlyphs.Icon.STAR_OUTLINE,
                TvLiveStyle.TEXT,
                "live-quick-favorite",
                () ->
                        modal.finish(
                                () -> {
                                    if (!current()) return;
                                    boolean added = LivePreferences.toggleFavorite(a, channel);
                                    LivePreferences.refreshSession(a, session);
                                    if (session.index >= 0
                                            && session.index < session.channels.size()) {
                                        TvV17LiveScreen.rememberLiveChannel(
                                                session.source,
                                                session,
                                                session.channels.get(session.index));
                                    }
                                    if (a.liveOsd != null) {
                                        a.liveOsd.refreshActiveGroup();
                                        a.liveOsd.status(added ? "已收藏" : "已取消收藏");
                                    }
                                }));
        action(
                "播放详情",
                "信号与解码参数",
                TvLiveGlyphs.Icon.SIGNAL,
                TvLiveStyle.TEXT,
                "live-quick-details",
                () -> modal.finish(() -> owner.showPlaybackDetails(reopen("live-quick-details"))));
        action(
                "更多播放设置",
                "",
                TvLiveGlyphs.Icon.CHEVRON_RIGHT,
                TvLiveStyle.TEXT,
                "live-quick-more",
                () -> modal.finish(() -> owner.moreLiveSettings(0, reopen("live-quick-more"))));
        int width = Math.min(a.dp(360), a.windowWidth());
        modal.present(
                panel,
                width,
                WindowManager.LayoutParams.MATCH_PARENT,
                restoreFocus != null
                        ? restoreFocus
                        : highlightedLine != null ? highlightedLine : epg);
    }

    private void buildLines() {
        JSONArray choices = LiveController.liveQualityChoices(owner);
        int selected = LiveController.liveQualityIndex(owner, choices.length());
        int unconfiguredMulticast =
                owner != null && owner.resolved != null
                        ? owner.resolved.media.optInt("_liveUnconfiguredMulticastCount", 0)
                        : 0;
        Map<String, LiveQualityPolicy.Metrics> metrics =
                LiveQualityPolicy.parseMetrics(a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""));
        if (choices.length() == 0) {
            addHeading(unconfiguredMulticast > 0 ? "组播线路需先配置 udpxy 网关" : "暂无可切换线路");
            return;
        }
        int directCount = 0;
        int webCount = 0;
        for (int i = 0; i < choices.length(); i++) {
            JSONObject c = choices.optJSONObject(i);
            if (c == null) continue;
            if (c.optBoolean("webCompatible", false)) webCount++;
            else directCount++;
        }
        long now = System.currentTimeMillis();
        if (directCount > 0) {
            addHeading(
                    directCount == 1 && webCount == 0
                            ? "当前线路 · 共 1 条"
                            : "切换线路 · 共 " + choices.length() + " 条");
            for (int index = 0; index < choices.length(); index++) {
                JSONObject choice = choices.optJSONObject(index);
                if (choice == null || choice.optBoolean("webCompatible", false)) continue;
                addLineRow(index, choice, selected, metrics, now);
            }
        }
        if (webCount > 0) {
            addHeading(
                    directCount > 0
                            ? "兼容网页线路 · " + webCount + " 条（手选切换）"
                            : "兼容网页线路 · " + webCount + " 条");
            for (int index = 0; index < choices.length(); index++) {
                JSONObject choice = choices.optJSONObject(index);
                if (choice == null || !choice.optBoolean("webCompatible", false)) continue;
                addLineRow(index, choice, selected, metrics, now);
            }
        }
        if (unconfiguredMulticast > 0) {
            action(
                    "另有 " + unconfiguredMulticast + " 条组播线路",
                    "需配置 udpxy 网关",
                    TvLiveGlyphs.Icon.SIGNAL,
                    TvLiveStyle.MUTED,
                    "live-quick-multicast-hint",
                    () -> modal.finish(() -> SourceController.showUdpxyDialog(a)));
        }
    }

    private void addLineRow(
            int index,
            JSONObject choice,
            int selected,
            Map<String, LiveQualityPolicy.Metrics> metrics,
            long now) {
        String label = TvLiveHudPolicy.display(choice.optString("name", ""), "线路 " + (index + 1));
        String url = choice.optString("url", "");
        LiveQualityPolicy.Metrics observed = metrics.get(LiveQualityPolicy.metricKey(url));
        boolean failed = observed != null && observed.failAt > observed.okAt;
        String details = "";
        if (failed) {
            long minutes = Math.max(0L, (now - observed.failAt) / 60000L);
            details =
                    minutes == 0
                            ? "刚刚失败"
                            : minutes < 60 ? minutes + " 分钟前失败" : minutes / 60 + " 小时前失败";
        } else if (observed != null && observed.firstFrameMs > 0) {
            details = String.format(Locale.ROOT, "首帧 %.1fs", observed.firstFrameMs / 1000f);
        }
        boolean active = index == selected;
        final int qualityIdx = index;
        View row =
                action(
                        label,
                        details,
                        active ? TvLiveGlyphs.Icon.CHECK : TvLiveGlyphs.Icon.SIGNAL,
                        failed ? TvLiveStyle.MUTED : TvLiveStyle.TEXT,
                        "live-quick-line-" + index,
                        () ->
                                modal.finish(
                                        () -> {
                                            if (!current() || url.isEmpty()) return;
                                            JSONArray latest =
                                                    LiveController.liveQualityChoices(owner);
                                            JSONObject candidate = latest.optJSONObject(qualityIdx);
                                            if (candidate == null
                                                    || !url.equals(
                                                            candidate.optString("url", ""))) {
                                                return;
                                            }
                                            if (qualityIdx
                                                    == LiveController.liveQualityIndex(
                                                            owner, latest.length())) {
                                                return;
                                            }
                                            LiveController.tuneLive(a, this.index, qualityIdx);
                                        }));
        row.setSelected(active);
        if (active) {
            row.setContentDescription(label + "，当前线路" + (details.isEmpty() ? "" : "，" + details));
            TvLiveStyle.styleControl(a, row, false, TvLiveStyle.ROW_SELECTED);
            highlightedLine = row;
        }
    }

    private String prefLabel(String key, String[] labels) {
        int value = Math.max(0, Math.min(labels.length - 1, a.prefs.getInt(key, 0)));
        return labels[value];
    }

    private void addHeading(String label) {
        TextView heading = text(label, TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
        heading.setPadding(a.dp(8), 0, 0, 0);
        items.addView(heading, new LinearLayout.LayoutParams(-1, a.dp(32)));
    }

    private View action(
            String title,
            String details,
            TvLiveGlyphs.Icon icon,
            int tone,
            String tag,
            Runnable action) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), 0, a.dp(12), 0);
        row.setId(View.generateViewId());
        row.setTag(tag);
        if (restoreTag.equals(tag)) restoreFocus = row;
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(row, false);
        FocusMotion.prepare(a, row);

        TvLiveGlyphs mark = new TvLiveGlyphs(a, icon, tone);
        row.addView(mark, new LinearLayout.LayoutParams(a.dp(18), a.dp(18)));
        TextView label = text(title, TvLiveStyle.T_BODY, tone);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, -1, 1f);
        labelParams.leftMargin = a.dp(12);
        row.addView(label, labelParams);
        TextView detail = text(details, TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
        if (!details.isEmpty()) {
            detail.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            detail.setMaxWidth(a.dp(110));
            LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-2, -1);
            detailParams.leftMargin = a.dp(8);
            row.addView(detail, detailParams);
        }
        FocusMotion.observeEmphasisMidpoint(
                row,
                focused -> {
                    mark.setTone(focused ? TvLiveStyle.FOCUS_TEXT : tone);
                    label.setTextColor(focused ? TvLiveStyle.FOCUS_TEXT : tone);
                    detail.setTextColor(focused ? TvLiveStyle.FOCUS_TEXT : TvLiveStyle.MUTED);
                });
        row.setOnFocusChangeListener(
                (view, focused) ->
                        TvLiveStyle.styleControl(
                                a, row, focused, TvLiveStyle.rowBackground(row.isSelected())));
        TvLiveStyle.styleControl(a, row, false, TvLiveStyle.ROW);
        row.setOnClickListener(
                view -> {
                    if (current()) action.run();
                });
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, a.dp(52));
        rowParams.bottomMargin = a.dp(4);
        items.addView(row, rowParams);
        return row;
    }

    private TextView text(String value, float sp, int color) {
        TextView result = a.text(value, sp, color);
        result.setSingleLine(true);
        result.setEllipsize(TextUtils.TruncateAt.END);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }
}
