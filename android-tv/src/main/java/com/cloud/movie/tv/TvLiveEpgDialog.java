package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Date tabs and recycled programme rows for the current live session. */
final class TvLiveEpgDialog {
    private static final String[] DAY_LABELS = {"前天", "昨天", "今天", "明天"};
    private final MainActivity a;
    private final LiveSession session;
    private final LiveCatalog.Channel channel;
    private final boolean catchup;
    private final int catchupDays;
    private final TvLiveModal modal;
    private final LinearLayout panel;
    private final RecyclerView list;
    private final LinearLayoutManager layout;
    private final TextView empty;
    private final TvLivePill retry;
    private final TextView warning;
    private final int today;
    private final HorizontalScrollView dateScroll;
    private final TvLivePill[] tabs;
    private final ProgrammeAdapter adapter = new ProgrammeAdapter();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.ROOT);
    private List<LiveEpgService.Program> programmes = Collections.emptyList();
    private List<LiveEpgService.Program> rows = Collections.emptyList();
    private int day;
    private int pendingFocus = RecyclerView.NO_POSITION;
    private long now;
    private String emptyMessage = "";
    private final java.util.Set<Integer> refusedDays = new java.util.HashSet<>();
    private boolean canRefresh;
    private boolean truncated;
    private boolean guideLoading;
    private final boolean hasGuideSource;
    private final java.util.Set<Integer> diypFetchedDays = new java.util.HashSet<>();
    private final java.util.Set<Integer> diypPendingDays = new java.util.HashSet<>();
    private final java.util.Set<Integer> diypFailedDays = new java.util.HashSet<>();

    private TvLiveEpgDialog(
            MainActivity a, LiveSession session, LiveCatalog.Channel channel, boolean inPlayer) {
        this.a = a;
        this.session = session;
        this.channel = channel;
        hasGuideSource =
                !LiveEpgService.firstEpgUrl(
                                session.catalog, a.prefs.getString(Prefs.LIVE_EPG_URL, ""))
                        .isEmpty();
        catchup = LiveEpgService.supportsCatchup(channel);
        catchupDays = LiveEpgService.catchupDays(channel);
        today = catchup ? Math.max(2, catchupDays) : 2;
        day = today;
        tabs = new TvLivePill[today + 2];
        modal = new TvLiveModal(a, session, inPlayer, false);
        panel = a.vertical();
        panel.setTag("live-epg-dialog");
        panel.setPadding(a.dp(24), a.dp(24), a.dp(24), a.dp(24));
        panel.setBackground(TvLiveStyle.panel(a, TvLiveStyle.PANEL_RADIUS));

        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ChannelVm.TitleSpec channelSpec = ChannelVm.parseTitleSpec(channel.name);
        TextView title = text(channelSpec.title + " · 节目单", TvLiveStyle.T_H1, TvLiveStyle.TEXT);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        if (!channelSpec.badge.isEmpty()) {
            TextView specTag = text(channelSpec.badge, TvLiveStyle.T_CAP, TvLiveStyle.CATCHUP);
            specTag.setTypeface(null, Typeface.BOLD);
            specTag.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            specTag.setBackground(TvLiveStyle.badge(a, TvLiveStyle.ROW_SELECTED));
            LinearLayout.LayoutParams specParams = new LinearLayout.LayoutParams(-2, -2);
            specParams.leftMargin = a.dp(10);
            header.addView(specTag, specParams);
        }
        if (catchup) {
            TextView capability =
                    text("支持回看 " + catchupDays + " 天", TvLiveStyle.T_SUB, TvLiveStyle.CATCHUP);
            LinearLayout.LayoutParams tag = new LinearLayout.LayoutParams(-2, -2);
            tag.leftMargin = a.dp(12);
            header.addView(capability, tag);
        }
        header.setMinimumHeight(a.dp(40));
        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout dates = a.row();
        dates.setGravity(Gravity.CENTER_VERTICAL);
        dateScroll =
                new HorizontalScrollView(a) {
                    @Override
                    public void requestChildFocus(View child, View focused) {
                        super.requestChildFocus(child, focused);
                        post(
                                () -> {
                                    if (focused != null
                                            && focused.hasFocus()
                                            && modal.isShowing()) {
                                        revealDate(child, focused);
                                    }
                                });
                    }
                };
        dateScroll.setHorizontalScrollBarEnabled(false);
        dateScroll.setFocusable(false);
        dateScroll.setFillViewport(true);
        LinearLayout dateTabs = a.row();
        dateTabs.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        Calendar date = Calendar.getInstance();
        date.add(Calendar.DAY_OF_YEAR, -today);
        SimpleDateFormat dayLabel = new SimpleDateFormat("MM-dd", Locale.ROOT);
        for (int i = 0; i < tabs.length; i++) {
            final int target = i;
            int labelIndex = i - today + 2;
            String label =
                    labelIndex < 0 ? dayLabel.format(date.getTime()) : DAY_LABELS[labelIndex];
            TvLivePill tab =
                    new TvLivePill(
                            a,
                            label,
                            null,
                            "live-epg-day-offset-" + (i - today),
                            () -> selectDay(target, true));
            date.add(Calendar.DAY_OF_YEAR, 1);
            tabs[i] = tab;
            tab.setOnKeyListener(
                    (view, key, event) -> {
                        if (key != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                                || event.getAction() != android.view.KeyEvent.ACTION_DOWN)
                            return false;
                        selectDay(target, true);
                        return true;
                    });
            LinearLayout.LayoutParams tabParams =
                    new LinearLayout.LayoutParams(a.dp(88), a.dp(TvLiveStyle.PILL_HEIGHT));
            tabParams.rightMargin = a.dp(TvLiveStyle.GRID);
            dateTabs.addView(tab, tabParams);
        }
        dateScroll.addView(dateTabs, new HorizontalScrollView.LayoutParams(-2, -1));
        dates.addView(dateScroll, new LinearLayout.LayoutParams(0, -2, 1f));
        if (inPlayer
                && a.playbackControls.resolved != null
                && a.playbackControls.resolved.media.optBoolean("catchupReplay")) {
            dates.addView(
                    new TvLivePill(
                            a,
                            "返回直播",
                            TvLiveGlyphs.Icon.PLAY,
                            "live-epg-return",
                            this::tuneChannel),
                    new LinearLayout.LayoutParams(a.dp(136), a.dp(TvLiveStyle.PILL_HEIGHT)));
        }
        panel.addView(dates, new LinearLayout.LayoutParams(-1, a.dp(54)));
        warning = text("节目单过大，已截断", TvLiveStyle.T_SUB, TvLiveStyle.LIVE);
        warning.setVisibility(View.GONE);
        panel.addView(warning, new LinearLayout.LayoutParams(-1, a.dp(26)));

        empty = text("", TvLiveStyle.T_BODY, TvLiveStyle.MUTED);
        empty.setSingleLine(false);
        empty.setMaxLines(3);
        empty.setGravity(Gravity.CENTER);
        panel.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1f));
        retry =
                new TvLivePill(
                        a,
                        "刷新节目单",
                        TvLiveGlyphs.Icon.REFRESH,
                        "live-epg-retry",
                        () -> requestGuide(true));
        retry.setVisibility(View.GONE);
        panel.addView(retry, new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT)));
        list = new RecyclerView(a);
        list.setTag("live-epg-list");
        list.setClipToPadding(false);
        list.setItemAnimator(null);
        list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        layout =
                new LinearLayoutManager(a) {
                    @Override
                    public void onLayoutCompleted(RecyclerView.State state) {
                        super.onLayoutCompleted(state);
                        if (pendingFocus == RecyclerView.NO_POSITION) return;
                        RecyclerView.ViewHolder row =
                                list.findViewHolderForAdapterPosition(pendingFocus);
                        if (row != null) {
                            pendingFocus = RecyclerView.NO_POSITION;
                            row.itemView.requestFocus();
                        }
                    }
                };
        list.setLayoutManager(layout);
        list.setAdapter(adapter);
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    static void show(
            MainActivity a, LiveSession session, LiveCatalog.Channel channel, boolean inPlayer) {
        show(a, session, channel, inPlayer, null);
    }

    static void show(
            MainActivity a,
            LiveSession session,
            LiveCatalog.Channel channel,
            boolean inPlayer,
            Runnable onBack) {
        if (channel == null || session == null) return;
        if (a.isFinishing() || a.liveSession != session || (inPlayer && a.playbackControls == null))
            return;
        TvLiveEpgDialog dialog = new TvLiveEpgDialog(a, session, channel, inPlayer);
        dialog.modal.setBackAction(onBack);
        boolean perChannel = !LiveController.perChannelEpgTemplate(a, session).isEmpty();
        boolean loading = (session.epgGuide == null || perChannel) && dialog.hasGuideSource;
        dialog.bind(session.epgGuide, loading && !perChannel, session.epgLoadFailed, false);
        dialog.modal.present(
                dialog.panel,
                Math.max(1, Math.min(a.dp(480), a.windowWidth() - a.dp(64))),
                Math.max(1, Math.min(a.dp(470), a.windowHeight() - a.dp(64))),
                dialog.tabs[dialog.today]);
        dialog.dateScroll.post(
                () -> {
                    View todayTab = dialog.tabs[dialog.today];
                    if (todayTab.hasFocus() && todayTab.getParent() instanceof View) {
                        dialog.revealDate((View) todayTab.getParent(), todayTab);
                    }
                });
        if (loading || session.epgLoading) dialog.requestGuide(false);
    }

    private void tuneChannel() {
        int index = session.channels.indexOf(channel);
        if (index < 0 || channel.streams.isEmpty()) {
            a.toast("此频道暂无可用线路");
            return;
        }
        modal.finish(() -> LiveController.tuneFromGuide(a, session, channel));
    }

    private void revealDate(View tabsRow, View tab) {
        if (tab.getParent() != tabsRow || dateScroll.getWidth() <= 0) return;
        int x =
                TvPlayerWindowBounds.reveal(
                        tab.getLeft(),
                        tab.getRight(),
                        dateScroll.getWidth(),
                        tabsRow.getWidth(),
                        dateScroll.getScrollX(),
                        a.dp(4));
        dateScroll.scrollTo(x, 0);
    }

    private void requestGuide(boolean force) {
        if (!LiveController.perChannelEpgTemplate(a, session).isEmpty()) {
            if (force) {
                diypFetchedDays.remove(day);
                diypFailedDays.remove(day);
                tabs[day].requestFocus();
            }
            fetchPerChannelDay(day, force || rows.isEmpty(), force);
            return;
        }
        if (force) {
            tabs[day].requestFocus();
            bind(session.epgGuide, true, false, false);
        }
        LiveController.ensureEpgGuideAsync(
                a,
                session,
                force,
                force ? channel : null,
                (guide, update) -> {
                    if (update != LiveSession.EpgUpdate.SUPERSEDED
                            && modal.isShowing()
                            && a.liveSession == session) {
                        boolean failed =
                                update == LiveSession.EpgUpdate.COMPLETE && session.epgLoadFailed;
                        boolean loading = update == LiveSession.EpgUpdate.SNAPSHOT;
                        bind(guide, loading, failed, tabs[day].hasFocus());
                    }
                });
    }

    private long dayMidnightMs(int targetDay) {
        Calendar midnight = Calendar.getInstance();
        midnight.setTimeInMillis(System.currentTimeMillis());
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);
        midnight.add(Calendar.DAY_OF_YEAR, targetDay - today);
        return midnight.getTimeInMillis();
    }

    private void fetchPerChannelDay(int targetDay, boolean showLoading) {
        fetchPerChannelDay(targetDay, showLoading, false);
    }

    private void fetchPerChannelDay(int targetDay, boolean showLoading, boolean force) {
        if (!beginPerChannelDay(targetDay, force)) return;
        if (showLoading) bind(session.epgGuide, true, false, false);
        long midnightMs = dayMidnightMs(targetDay);
        boolean queued =
                LiveController.ensureChannelEpgResultAsync(
                        a,
                        session,
                        channel,
                        midnightMs,
                        force,
                        result -> completePerChannelDay(targetDay, result));
        if (!queued)
            completePerChannelDay(
                    targetDay, LiveEpgService.ChannelProgramsResult.failure("节目单请求未能启动"));
    }

    private boolean beginPerChannelDay(int targetDay, boolean force) {
        if (diypPendingDays.contains(targetDay) || (!force && diypFetchedDays.contains(targetDay)))
            return false;
        diypPendingDays.add(targetDay);
        refusedDays.remove(targetDay);
        diypFailedDays.remove(targetDay);
        return true;
    }

    private void completePerChannelDay(int targetDay, LiveEpgService.ChannelProgramsResult result) {
        diypPendingDays.remove(targetDay);
        if (result.success) {
            diypFetchedDays.add(targetDay);
            diypFailedDays.remove(targetDay);
        } else {
            diypFetchedDays.remove(targetDay);
            diypFailedDays.add(targetDay);
            if (LiveEpgService.Issue.REFUSED.label.equals(result.error)) refusedDays.add(targetDay);
        }
        if (modal.isShowing() && a.liveSession == session) {
            if (targetDay == day)
                bind(session.epgGuide, false, diypFailedDays.contains(day), tabs[day].hasFocus());
        }
    }

    private boolean shouldFetchPerChannelDay(int targetDay) {
        return !diypFetchedDays.contains(targetDay)
                && !diypPendingDays.contains(targetDay)
                && !diypFailedDays.contains(targetDay);
    }

    private void selectPerChannelDay(int targetDay) {
        if (day != targetDay) diypFailedDays.remove(targetDay);
    }

    private String perChannelDayMessage(int targetDay) {
        return diypFailedDays.contains(targetDay)
                ? (refusedDays.contains(targetDay)
                        ? LiveEpgService.Issue.REFUSED.label
                        : "节目单加载失败，可重试")
                : diypPendingDays.contains(targetDay) ? "正在加载节目单…" : "该日期暂无节目单";
    }

    private void bind(
            LiveEpgService.Guide guide, boolean loading, boolean failed, boolean moveFocus) {
        truncated = guide != null && guide.truncated();
        long nowTs = System.currentTimeMillis();
        programmes =
                guide == null
                        ? Collections.emptyList()
                        : guide.programsFor(
                                channel.id, channel.options.get("tvg-name"), channel.name, nowTs);
        String inline = channel.options.get("epg");
        guideLoading = loading;
        canRefresh = hasGuideSource && !loading;
        emptyMessage =
                !loading && session.epgIssue != null
                        ? session.epgIssue.label
                        : scheduleStatus(
                                hasGuideSource,
                                loading,
                                failed,
                                inline,
                                guide,
                                programmes.isEmpty());
        selectDay(day, moveFocus || !modal.isShowing());
    }

    static String scheduleStatus(
            boolean configured,
            boolean loading,
            boolean failed,
            String inline,
            LiveEpgService.Guide guide,
            boolean unmatched) {
        if (failed) return "节目单加载失败，可重试";
        if (loading) return "正在加载节目单…";
        if (inline != null && !inline.trim().isEmpty()) return "正在播出 · " + inline.trim();
        if (!configured) return "当前直播源未提供节目单地址";
        if (guide != null && guide.isEmpty()) return guide.emptyNotice();
        if (unmatched && guide != null) return "节目单中没有匹配的频道或时段";
        return "该日期暂无节目单";
    }

    private void selectDay(int target, boolean moveFocus) {
        selectPerChannelDay(target);
        day = target;
        now = System.currentTimeMillis();
        Calendar midnight = Calendar.getInstance();
        midnight.setTimeInMillis(now);
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        midnight.set(Calendar.MILLISECOND, 0);
        midnight.add(Calendar.DAY_OF_YEAR, day - today);
        long start = midnight.getTimeInMillis();
        midnight.add(Calendar.DAY_OF_YEAR, 1);
        long end = midnight.getTimeInMillis();
        List<LiveEpgService.Program> next = new ArrayList<>();
        int current = -1;
        int first = -1;
        for (LiveEpgService.Program programme : programmes) {
            if (programme.startMs >= end
                    || (programme.startMs < start && programme.stopMs <= start)) continue;
            if (programme.isLiveAt(now)) current = next.size();
            if (first < 0
                    && (programme.stopMs <= 0 || programme.stopMs > now || canReplay(programme))) {
                first = next.size();
            }
            next.add(programme);
        }
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setIdle(i == day ? TvLiveStyle.ROW_SELECTED : TvLiveStyle.ROW);
            tabs[i].setSelected(i == day);
        }
        rows = next;
        boolean perChannel = !LiveController.perChannelEpgTemplate(a, session).isEmpty();
        boolean retryable = perChannel ? !diypPendingDays.contains(day) : canRefresh;
        retry.setVisibility(retryable ? View.VISIBLE : View.GONE);
        if (perChannel) emptyMessage = perChannelDayMessage(day);
        boolean refreshFailed =
                perChannel
                        ? diypFailedDays.contains(day)
                        : !guideLoading && session.epgIssue != null;
        boolean refused =
                perChannel
                        ? refusedDays.contains(day)
                        : session.epgIssue == LiveEpgService.Issue.REFUSED;
        String notice = retainedNotice(!rows.isEmpty(), refreshFailed, refused, truncated);
        warning.setText(notice);
        warning.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
        pendingFocus = moveFocus ? (current >= 0 ? current : first) : RecyclerView.NO_POSITION;
        empty.setText(day != today && emptyMessage.startsWith("正在播出") ? "该日期暂无节目单" : emptyMessage);
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
        layout.scrollToPositionWithOffset(Math.max(0, current >= 0 ? current : first), 0);
        if (moveFocus && pendingFocus == RecyclerView.NO_POSITION) {
            View fallback =
                    rows.isEmpty() && retry.getVisibility() == View.VISIBLE ? retry : tabs[day];
            fallback.requestFocus();
        }
        if (rows.isEmpty()
                && modal.isShowing()
                && !LiveController.perChannelEpgTemplate(a, session).isEmpty()
                && shouldFetchPerChannelDay(day)) {
            fetchPerChannelDay(day, true);
        }
    }

    static String retainedNotice(
            boolean hasRows, boolean failed, boolean refused, boolean truncated) {
        if (hasRows && failed) return refused ? "节目单源拒绝访问，已保留原节目单" : "刷新失败，已保留原节目单";
        return truncated ? "节目单过大，已截断" : "";
    }

    private boolean canReplay(LiveEpgService.Program programme) {
        if (!catchup || programme == null || programme.stopMs <= 0 || programme.stopMs > now) {
            return false;
        }
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        return LiveEpgService.resolveCatchupStream(
                        channel, udpxy, -1, programme.startMs, programme.stopMs, null, now)
                != null;
    }

    private TextView text(String value, float size, int color) {
        TextView text = a.text(value, size, color);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        return text;
    }

    private final class ProgrammeAdapter extends RecyclerView.Adapter<ProgrammeRow> {
        @Override
        public int getItemCount() {
            return rows.size();
        }

        @Override
        public ProgrammeRow onCreateViewHolder(ViewGroup parent, int type) {
            return new ProgrammeRow(a.row());
        }

        @Override
        public void onBindViewHolder(ProgrammeRow holder, int position) {
            LiveEpgService.Program programme = rows.get(position);
            boolean current = programme.isLiveAt(now);
            boolean past = programme.stopMs > 0 && programme.stopMs <= now;
            boolean replay = canReplay(programme);
            boolean available = !past || replay;
            holder.row.setTag(
                    current
                            ? "live-epg-current"
                            : replay ? "live-epg-replay" : "live-epg-programme");
            holder.row.setFocusable(available);
            holder.row.setFocusableInTouchMode(available);
            holder.row.setAlpha(available ? 1f : .74f);
            boolean first =
                    position == 0
                            || (rows.get(position - 1).stopMs > 0
                                    && rows.get(position - 1).stopMs <= now
                                    && !canReplay(rows.get(position - 1)));
            View above = retry.getVisibility() == View.VISIBLE ? retry : tabs[day];
            holder.row.setNextFocusUpId(first ? above.getId() : View.NO_ID);
            holder.clock.setText(timeFormat.format(new Date(programme.startMs)));
            holder.title.setText(programme.title);
            long minutes = Math.max(1L, (programme.startMs - now + 59999L) / 60000L);
            holder.badge.setText(
                    current
                            ? "直播中"
                            : replay ? "回看" : past ? "已播" : minutes < 60 ? minutes + " 分钟后" : "待播");
            if (replay) {
                holder.row.setOnClickListener(
                        view ->
                                modal.finish(
                                        () -> {
                                            if (a.liveSession == session)
                                                LiveController.playCatchupProgram(
                                                        a, channel, programme);
                                        }));
            } else if (current) {
                holder.row.setOnClickListener(view -> tuneChannel());
            } else {
                holder.row.setOnClickListener(null);
            }
            holder.row.setClickable(replay || current);
            holder.current = current;
            holder.replay = replay;
            holder.style(holder.row.isFocused());
        }
    }

    private final class ProgrammeRow extends RecyclerView.ViewHolder {
        final LinearLayout row;
        final TextView clock;
        final TextView title;
        final TextView badge;
        boolean current;
        boolean replay;

        ProgrammeRow(LinearLayout row) {
            super(row);
            this.row = row;
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(14), 0, a.dp(14), 0);
            row.setMinimumHeight(a.dp(48));
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            UiCompat.setDefaultFocusHighlightEnabled(row, false);
            FocusMotion.prepare(a, row);
            clock = text("", TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
            clock.setTypeface(Typeface.MONOSPACE);
            int clockWidth =
                    Math.max(
                            a.dp(64),
                            (int) Math.ceil(clock.getPaint().measureText("00:00")) + a.dp(12));
            row.addView(clock, new LinearLayout.LayoutParams(clockWidth, -2));
            title = text("", TvLiveStyle.T_BODY, TvLiveStyle.TEXT);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
            badge = text("", TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
            badge.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            badge.setPadding(a.dp(8), 0, 0, 0);
            row.addView(badge, new LinearLayout.LayoutParams(-2, -2));
            row.setOnFocusChangeListener((view, focused) -> style(focused));
        }

        void style(boolean focused) {
            TvLiveStyle.styleRow(a, row, focused, current);
            clock.setTextColor(focused ? TvLiveStyle.FOCUS_TEXT : TvLiveStyle.MUTED);
            title.setTextColor(focused ? TvLiveStyle.FOCUS_TEXT : TvLiveStyle.TEXT);
            badge.setTextColor(
                    focused
                            ? TvLiveStyle.FOCUS_TEXT
                            : current
                                    ? TvLiveStyle.LIVE
                                    : replay ? TvLiveStyle.CATCHUP : TvLiveStyle.MUTED);
        }
    }
}
