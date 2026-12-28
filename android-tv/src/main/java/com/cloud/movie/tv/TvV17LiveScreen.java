package com.cloud.movie.tv;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class TvV17LiveScreen {
    static final class ReturnFocusState {
        final String sourceUrl;
        final String groupName;
        final String channelOrderKey;
        final String channelName;
        final String channelId;
        final String firstStreamUrl;

        ReturnFocusState(
                String sourceUrl,
                String groupName,
                String channelOrderKey,
                String channelName,
                String channelId,
                String firstStreamUrl) {
            this.sourceUrl = sourceUrl == null ? "" : sourceUrl.trim();
            this.groupName = groupName == null ? "" : groupName.trim();
            this.channelOrderKey = channelOrderKey == null ? "" : channelOrderKey.trim();
            this.channelName = channelName == null ? "" : channelName.trim();
            this.channelId = channelId == null ? "" : channelId.trim();
            this.firstStreamUrl = firstStreamUrl == null ? "" : firstStreamUrl.trim();
        }
    }

    static final class ReturnFocusMatch {
        final int groupIndex;
        final String groupName;
        final int channelIndex;
        final String channelOrderKey;

        ReturnFocusMatch(
                int groupIndex, String groupName, int channelIndex, String channelOrderKey) {
            this.groupIndex = groupIndex;
            this.groupName = groupName == null ? "" : groupName;
            this.channelIndex = channelIndex;
            this.channelOrderKey = channelOrderKey == null ? "" : channelOrderKey;
        }
    }

    private final MainActivity a;
    private final LiveAutoPlayPolicy.AutoPlayIntent entryAutoPlayIntent;
    private LiveAutoPlayPolicy.AutoPlayIntent autoPlayIntent;
    private LiveLineMemory.LastSuccessRecord pendingAutoPlayRecord;
    private final TvMenuAction.Release menuRelease = new TvMenuAction.Release();
    private final Runnable bindInspector = this::bindPendingInspector;
    private final SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.ROOT);
    private ReturnFocusState pendingReturnFocus;
    private FrameLayout pageRoot;
    private FrameLayout body;
    private FrameLayout message;
    private LinearLayout columns;
    private TvLiveGroupRail rail;
    private TvLiveChannelAdapter adapter;
    private RecyclerView channels;
    private TvLiveEpgCard inspector;
    private TvLiveNumberInput numberInput;
    private TextView headerStatus;
    private LinearLayout headerEnd;
    private TextView hints;
    private TvLivePill sourcePill;
    private TvLivePill searchPill;
    private TvLivePill watch;
    private TvLivePill favorite;
    private TvLivePill programme;

    private TvSearchContext context;
    private List<LiveCatalog.Source> sources = Collections.emptyList();
    private List<LiveCatalog.Group> displayGroups = Collections.emptyList();
    private Set<String> favorites = Collections.emptySet();
    private LiveCatalog.Catalog rawCatalog;
    private LiveCatalog.Group boundGroup;
    private LiveSession session;
    private ChannelVm pendingInspector;
    private ChannelVm inspected;
    private LiveCatalog.Channel diypRequestedChannel;
    private int activeSourceIdx;
    private int activeGroupIdx;
    private int loadSerial;
    private String activeGroupName = "";
    private String searchQuery = "";
    private String beforeSearchGroup = "";
    private final TvLiveGuideLayout.Positions positions = new TvLiveGuideLayout.Positions();
    private boolean channelBindPending;
    private boolean deferredGuideRefresh;
    private String pendingFocusChannelKey = "";
    private List<String> pendingFocusRawKeys = Collections.emptyList();
    private String reorderChannelKey = "";
    private boolean reordering;
    private boolean changedOrder;
    private boolean loading;
    private boolean firstCatalog;
    private long openedAt;
    private long shellReadyAt;
    private long catalogReadyAt;
    private String failure = "";
    private EmptyState empty;
    private long loadedAt;

    static int resolveActiveGroupIndex(
            List<LiveCatalog.Group> groups, String preferredGroupName, int fallbackIdx) {
        return TvLiveReturnFocus.resolveActiveGroupIndex(groups, preferredGroupName, fallbackIdx);
    }

    static void clearReturnFocus() {
        TvLiveReturnFocus.clearReturnFocus();
    }

    static ReturnFocusState peekReturnFocus() {
        return TvLiveReturnFocus.peekReturnFocus();
    }

    static void rememberReturnFocus(
            String sourceUrl, String groupName, String orderKey, LiveCatalog.Channel channel) {
        TvLiveReturnFocus.rememberReturnFocus(sourceUrl, groupName, orderKey, channel);
    }

    static void rememberLiveChannel(
            LiveCatalog.Source source, LiveSession session, LiveCatalog.Channel channel) {
        TvLiveReturnFocus.rememberLiveChannel(source, session, channel);
    }

    static ReturnFocusMatch resolveReturnFocus(
            List<LiveCatalog.Group> displayGroups, ReturnFocusState state) {
        return TvLiveReturnFocus.resolveReturnFocus(displayGroups, state);
    }

    TvV17LiveScreen(MainActivity activity) {
        this(activity, null);
    }

    TvV17LiveScreen(MainActivity activity, LiveAutoPlayPolicy.AutoPlayIntent entryIntent) {
        a = activity;
        entryAutoPlayIntent = entryIntent;
    }

    private void cancelAutoPlayIntent() {
        if (autoPlayIntent != null) {
            autoPlayIntent.invalidate();
            autoPlayIntent = null;
        }
        pendingAutoPlayRecord = null;
        if (a != null) a.invalidateLiveAutoPlayIntents();
    }

    private boolean sourceMatchesKey(LiveCatalog.Source source, String wanted) {
        int index = LiveCatalog.findSourceIndex(sources, wanted);
        return index >= 0 && sources.get(index) == source;
    }

    enum EmptyState {
        GUEST("未登录", "请在「网站账号与线路」登录大会员账号，查看网站提供的直播频道。"),
        EXPIRED("登录已失效", "请在「网站账号与线路」重新登录。"),
        DENIED("网站未授权读取订阅", "请在「网站账号与线路」确认账号和访问权限。"),
        UNKNOWN("尚未确认网站直播频道", "可选择「刷新网站线路」获取订阅。"),
        UNAVAILABLE("网站订阅加载失败", "请检查网络，稍后选择「刷新网站线路」。"),
        CACHED("缓存中没有直播频道", "联网后请选择「刷新网站线路」。"),
        EMPTY("网站暂无直播频道", "网站启用直播源后，请选择「刷新网站线路」。"),
        DISABLED("本机已停用全部直播源", "请在「订阅自带直播源」中启用所需的直播源并保存。");
        final String title, detail;

        EmptyState(String title, String detail) {
            this.title = title;
            this.detail = detail;
        }
    }

    private static final class Publication {
        final long generation;
        final EmptyState state;

        Publication(long generation, EmptyState state) {
            this.generation = generation;
            this.state = state;
        }
    }

    // Empty and failed subscriptions can both have a null config. Only the UI thread
    // remembers the outcome, scoped to the activity and the signed-in generation.
    private static final java.util.WeakHashMap<MainActivity, Publication> publications =
            new java.util.WeakHashMap<>();

    static EmptyState emptyState(MainActivity a, List<LiveCatalog.Source> sources) {
        if (!sources.isEmpty()) return null;
        CloudTvTvStation station = CloudTvTvStation.of(a);
        if (station.name().isEmpty()) {
            return station.generation() == CloudTvTvReceiver.expiredGeneration
                    ? EmptyState.EXPIRED
                    : EmptyState.GUEST;
        }
        if (!a.prefs.getStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, Collections.emptySet()).isEmpty()
                && !LiveController.subscriptionFeeds(a).isEmpty()) return EmptyState.DISABLED;
        Publication current = publications.get(a);
        if (current == null || current.generation != station.generation())
            return EmptyState.UNKNOWN;
        return current.state;
    }

    static void subscriptionResult(
            MainActivity a,
            long generation,
            CloudTvTvStation.Library results,
            boolean denied,
            boolean same) {
        if (generation != CloudTvTvStation.of(a).generation()) return;
        if (results != null && !results.noLiveFeeds) {
            publications.remove(a);
            return;
        }
        EmptyState next =
                denied
                        ? EmptyState.DENIED
                        : results == null
                                ? EmptyState.UNAVAILABLE
                                : results.suffix.isEmpty() ? EmptyState.EMPTY : EmptyState.CACHED;
        Publication previous = publications.put(a, new Publication(generation, next));
        if (same
                && a.current != null
                && a.current.liveScreen
                && (previous == null || previous.generation != generation || previous.state != next)
                && LiveController.sourcesFor(a).isEmpty()) a.refresh();
    }

    void show() {
        openedAt = android.os.SystemClock.elapsedRealtime();
        a.renderPage("", "");
        if (entryAutoPlayIntent != null) {
            autoPlayIntent =
                    new LiveAutoPlayPolicy.AutoPlayIntent(entryAutoPlayIntent.nonce, a.generation);
            a.registerActiveLiveAutoPlayIntent(autoPlayIntent);
        }
        context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        String websiteKey = a.current == null ? null : a.current.websiteLiveKey;
        if (a.current != null) a.current.websiteLiveKey = null;
        sources =
                websiteKey == null ? LiveController.sourcesFor(a) : LiveController.rawSourcesFor(a);
        int requestedIndex = LiveCatalog.findSourceIndex(sources, websiteKey);
        pendingReturnFocus = websiteKey == null ? peekReturnFocus() : null;
        firstCatalog = true;
        LiveLineMemory memory = LiveController.lineMemory(a);
        boolean autoPlayWanted =
                websiteKey == null
                        && autoPlayIntent != null
                        && autoPlayIntent.isActive(a.generation)
                        && !a.privateMode
                        && memory.autoPlayLastChannel();
        LiveLineMemory.LastSuccessRecord lastSuccess =
                autoPlayWanted ? memory.lastSuccessRecord() : null;
        int autoSrcIdx =
                LiveAutoPlayPolicy.resolveTargetSourceIndex(
                        sources, lastSuccess, autoPlayWanted, a.privateMode);
        if (websiteKey != null) {
            cancelAutoPlayIntent();
            if (requestedIndex < 0) {
                a.toast("该直播源已停用或已更新，请刷新网站线路");
                a.onBackPressed();
                return;
            }
            activeSourceIdx = requestedIndex;
        } else if (autoSrcIdx >= 0) {
            activeSourceIdx = autoSrcIdx;
            pendingAutoPlayRecord = lastSuccess;
            pendingReturnFocus = null;
        } else {
            cancelAutoPlayIntent();
            int returnSrcIdx = -1;
            if (pendingReturnFocus != null && !pendingReturnFocus.sourceUrl.isEmpty()) {
                returnSrcIdx = LiveCatalog.findSourceIndex(sources, pendingReturnFocus.sourceUrl);
            }
            if (returnSrcIdx >= 0) {
                activeSourceIdx = returnSrcIdx;
            } else {
                activeSourceIdx =
                        LivePreferences.resolveInitialSourceIndex(
                                sources,
                                a.privateMode
                                        ? ""
                                        : LivePreferences.channelState(a)
                                                .getString(Prefs.LIVE_LAST_SOURCE_URL, ""));
            }
        }
        pageRoot = a.root;
        if (a.scroll != null) pageRoot.removeView(a.scroll);
        TvLiveStyle.applyBackdrop(a, pageRoot);

        LinearLayout shell = new GuideShell();
        shell.setTag("v17-live-shell");
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setClipChildren(false);
        shell.setClipToPadding(false);
        shell.setPadding(
                a.dp(TvLiveStyle.PAGE_X),
                a.dp(TvLiveStyle.PAGE_TOP),
                a.dp(TvLiveStyle.PAGE_X),
                a.dp(24));
        pageRoot.addView(shell, new FrameLayout.LayoutParams(-1, -1));
        buildHeader(shell);
        body = new FrameLayout(a);
        body.setClipChildren(false);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1f);
        bodyParams.topMargin = a.dp(TvLiveStyle.GRID);
        shell.addView(body, bodyParams);
        buildColumns();
        message = new FrameLayout(a);
        body.addView(message, new FrameLayout.LayoutParams(-1, -1));
        hints = a.text("", TvLiveStyle.T_CAP, TvLiveStyle.MUTED);
        hints.setGravity(Gravity.CENTER_VERTICAL);
        hints.setSingleLine(true);
        hints.setEllipsize(TextUtils.TruncateAt.END);
        shell.addView(hints, new LinearLayout.LayoutParams(-1, a.dp(28)));
        numberInput = new TvLiveNumberInput(a, this::tuneNumber);
        numberInput.setOnInputVisibility(
                visible -> {
                    headerEnd.animate().cancel();
                    float alpha = visible ? 0f : 1f;
                    if (FocusMotion.isReducedMotion(a)) headerEnd.setAlpha(alpha);
                    else
                        headerEnd
                                .animate()
                                .alpha(alpha)
                                .setDuration(MotionTokens.DURATION_FAST_MS)
                                .start();
                });
        pageRoot.addView(numberInput, numberInput.overlayParams());
        shellReadyAt = android.os.SystemClock.elapsedRealtime();

        empty = emptyState(a, sources);
        updateHeaderStatus();
        if (empty != null) {
            cancelAutoPlayIntent();
            showMessage(empty.title, empty.detail, false, false);
        } else if (pendingAutoPlayRecord != null
                && autoPlayIntent != null
                && autoPlayIntent.isActive(a.generation)) {
            loadAutoPlayTargetSource();
        } else {
            loadActiveSource(false);
        }
    }

    private void buildHeader(LinearLayout shell) {
        LinearLayout bar = a.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        LinearLayout heading = a.vertical();
        TextView title = a.text("直播", TvLiveStyle.T_TITLE, TvLiveStyle.TEXT);
        title.setTypeface(null, Typeface.BOLD);
        heading.addView(title, new LinearLayout.LayoutParams(-2, -2));
        headerStatus = a.text("", TvLiveStyle.T_CAP, TvLiveStyle.FAINT);
        headerStatus.setSingleLine(true);
        headerStatus.setMaxWidth(Math.min(a.dp(192), a.windowWidth() / 5));
        headerStatus.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(headerStatus, new LinearLayout.LayoutParams(-2, -2));
        bar.addView(heading, new LinearLayout.LayoutParams(-2, -2));

        sourcePill =
                new TvLivePill(
                        a,
                        "直播源",
                        TvLiveGlyphs.Icon.CHEVRON_DOWN,
                        "v17-live-source",
                        this::chooseSource);
        sourcePill.label.setMaxWidth(Math.min(a.dp(204), a.windowWidth() / 5));
        addHeaderPill(bar, sourcePill);
        bar.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        searchPill =
                new TvLivePill(
                        a,
                        "搜索",
                        TvLiveGlyphs.Icon.SEARCH,
                        "v17-live-search",
                        this::onSearchActionClicked);
        addHeaderPill(bar, searchPill);
        headerEnd = a.row();
        headerEnd.setGravity(Gravity.CENTER_VERTICAL);
        addHeaderPill(
                headerEnd,
                new TvLivePill(a, "更多", TvLiveGlyphs.Icon.MORE, "v17-live-more", this::showMore));
        TextView clock = TvPageSurface.clock(a);
        clock.setTextColor(TvLiveStyle.MUTED);
        clock.setTextSize(TvLiveStyle.T_SUB);
        clock.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams clockParams = new LinearLayout.LayoutParams(-2, -2);
        clockParams.leftMargin = a.dp(12);
        headerEnd.addView(clock, clockParams);
        bar.addView(headerEnd, new LinearLayout.LayoutParams(-2, -1));
        shell.addView(bar, new LinearLayout.LayoutParams(-1, a.dp(56)));
    }

    private void addHeaderPill(LinearLayout bar, TvLivePill pill) {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(-2, a.dp(TvLiveStyle.PILL_HEIGHT));
        lp.leftMargin = a.dp(TvLiveStyle.GRID);
        bar.addView(pill, lp);
    }

    private void buildColumns() {
        columns = a.row();
        columns.setClipChildren(false);
        columns.setClipToPadding(false);
        body.addView(columns, new FrameLayout.LayoutParams(-1, -1));
        int widthDp = Math.round(a.windowWidth() / a.getResources().getDisplayMetrics().density);
        int usableWidth = Math.max(360, widthDp - 2 * TvLiveStyle.PAGE_X);
        rail =
                new TvLiveGroupRail(
                        a,
                        true,
                        TvLiveStyle.GROUP_SETTLE_MS,
                        new TvLiveGroupRail.Listener() {
                            @Override
                            public void onGroup(int index, boolean enter) {
                                selectGroup(index, enter);
                            }

                            @Override
                            public void onManage() {
                                showGroupManager();
                            }

                            @Override
                            public boolean onKey(View row, int index, int key, KeyEvent event) {
                                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                                if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                                    FocusMotion.nudgeBoundary(a, row, key);
                                    return true;
                                }
                                if (key == KeyEvent.KEYCODE_DPAD_UP && index == 0) {
                                    sourcePill.requestFocus();
                                    return true;
                                }
                                return false;
                            }
                        });
        columns.addView(
                rail, new LinearLayout.LayoutParams(a.dp(Math.min(164, usableWidth / 5)), -1));

        adapter =
                new TvLiveChannelAdapter(
                        a,
                        false,
                        new TvLiveChannelAdapter.Listener() {
                            @Override
                            public void onFocus(ChannelVm row, int position) {
                                if (boundGroup != activeGroup()) return;
                                if (openedAt > 0) {
                                    long now = android.os.SystemClock.elapsedRealtime();
                                    android.util.Log.d(
                                            "TvV17LiveScreen",
                                            "first focusMs="
                                                    + (now - openedAt)
                                                    + " shellMs="
                                                    + (shellReadyAt - openedAt)
                                                    + " catalogueMs="
                                                    + (catalogReadyAt - shellReadyAt));
                                    openedAt = 0;
                                }
                                menuRelease.reset();
                                if (searchQuery.isEmpty())
                                    positions.remember(activeGroupName, row.channelOrderKey);
                                pendingInspector = row;
                                a.ui.removeCallbacks(bindInspector);
                                a.ui.postDelayed(bindInspector, TvLiveStyle.INSPECTOR_SETTLE_MS);
                            }

                            @Override
                            public void onBlur() {
                                menuRelease.reset();
                            }

                            @Override
                            public void onProgrammeChanged(ChannelVm row) {
                                if (pendingInspector != null
                                        && pendingInspector.channel == row.channel)
                                    pendingInspector = row;
                                if (inspected != null && inspected.channel == row.channel)
                                    bindInspector(row);
                            }

                            @Override
                            public void onPlay(ChannelVm row, int position) {
                                if (boundGroup != activeGroup()) return;
                                if (reordering) finishReorder(row.channelOrderKey);
                                else play(row.channel, row.channelOrderKey, 0);
                            }

                            @Override
                            public boolean onKey(
                                    View view,
                                    ChannelVm row,
                                    int position,
                                    int key,
                                    KeyEvent event) {
                                return onChannelKey(view, row, position, key, event);
                            }

                            @Override
                            public void onMenu(ChannelVm row, int position) {
                                if (boundGroup == activeGroup()) showChannelMenu(row);
                            }
                        });
        channels = adapter.createList();
        channels.setTag("v17-live-channel-list");
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(0, -1, 1f);
        listParams.leftMargin = a.dp(TvLiveStyle.GRID);
        listParams.rightMargin = a.dp(TvLiveStyle.GRID);
        columns.addView(channels, listParams);

        LinearLayout panel = a.vertical();
        int inset = a.dp(usableWidth < 752 ? 12 : 20);
        panel.setPadding(inset, inset, inset, inset);
        panel.setBackground(TvLiveStyle.panel(a, TvLiveStyle.PANEL_RADIUS));
        columns.addView(
                panel,
                new LinearLayout.LayoutParams(a.dp(Math.min(416, (usableWidth * 45) / 100)), -1));
        inspector = new TvLiveEpgCard(a, TvLiveEpgCard.Mode.GUIDE);
        panel.addView(inspector, new LinearLayout.LayoutParams(-1, 0, 1f));
        watch =
                new TvLivePill(
                        a,
                        "立即观看",
                        TvLiveGlyphs.Icon.PLAY,
                        "v17-live-inspector-play",
                        () -> {
                            if (inspected != null)
                                play(inspected.channel, inspected.channelOrderKey, 0);
                        });
        watch.setIdle(0xff27443f);
        int pillHeight = a.dp(TvLiveStyle.PILL_HEIGHT);
        panel.addView(watch, new LinearLayout.LayoutParams(-1, pillHeight));
        LinearLayout actions = a.row();
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-1, pillHeight);
        actionParams.topMargin = a.dp(TvLiveStyle.PILL_PADDING);
        panel.addView(actions, actionParams);
        favorite =
                new TvLivePill(
                        a,
                        "收藏",
                        TvLiveGlyphs.Icon.STAR_OUTLINE,
                        "v17-live-inspector-fav",
                        () -> {
                            if (inspected != null) toggleFavorite(inspected);
                        });
        favorite.setContentDescription("收藏频道");
        programme =
                new TvLivePill(
                        a, "节目单", null, "v17-live-inspector-epg", () -> showProgramme(inspected));
        addInspectorPill(actions, favorite, 1f);
        addInspectorPill(actions, programme, 1f);
        for (TvLivePill pill : new TvLivePill[] {watch, favorite, programme}) {
            pill.setOnKeyListener(
                    (view, key, event) -> {
                        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (pill == programme) favorite.requestFocus();
                            else focusInspectedChannel();
                        } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            if (pill == favorite) programme.requestFocus();
                            else FocusMotion.nudgeBoundary(a, view, key);
                        } else if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (pill == watch) programme.requestFocus();
                            else FocusMotion.nudgeBoundary(a, view, key);
                        } else if (key == KeyEvent.KEYCODE_DPAD_UP) {
                            if (pill != watch && watch.isFocusable()) watch.requestFocus();
                            else searchPill.requestFocus();
                        } else return false;
                        return true;
                    });
        }
        bindInspector(null);
    }

    private void focusInspectedChannel() {
        int pos = inspected == null ? 0 : adapter.indexForKey(inspected.channelOrderKey);
        adapter.focusChannel(Math.max(0, pos), false);
    }

    private void addInspectorPill(LinearLayout actions, TvLivePill pill, float weight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, weight);
        if (actions.getChildCount() != 0) lp.leftMargin = a.dp(TvLiveStyle.PILL_PADDING);
        actions.addView(pill, lp);
    }

    private void showMessage(String title, String details, boolean failed, boolean busy) {
        boundGroup = null;
        channelBindPending = false;
        deferredGuideRefresh = false;
        a.ui.removeCallbacks(bindInspector);
        pendingInspector = null;
        bindInspector(null);
        adapter.cancelPending();
        columns.setVisibility(View.GONE);
        message.setVisibility(View.VISIBLE);
        message.removeAllViews();
        LinearLayout card = a.vertical();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(a.dp(24), a.dp(24), a.dp(24), a.dp(24));
        card.setBackground(TvLiveStyle.panel(a, TvLiveStyle.PANEL_RADIUS));
        if (!failed && !busy && searchQuery.isEmpty()) {
            card.addView(
                    new BroadcastGlyph(a, TvLiveStyle.TEXT),
                    new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));
            a.gap(card, TvLiveStyle.GRID);
        }
        TextView heading = a.text(title, TvLiveStyle.T_H1, TvLiveStyle.TEXT);
        heading.setGravity(Gravity.CENTER);
        card.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        if (!details.isEmpty()) {
            a.gap(card, TvLiveStyle.GRID);
            TextView text = a.text(details, TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
            text.setGravity(Gravity.CENTER);
            card.addView(text, new LinearLayout.LayoutParams(-1, -2));
        }
        if (!busy) {
            a.gap(card, 16);
            LinearLayout buttons = a.row();
            buttons.setGravity(Gravity.CENTER);
            card.addView(buttons, new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT)));
            if (failed) {
                addMessagePill(
                        buttons,
                        "重试",
                        TvLiveGlyphs.Icon.REFRESH,
                        "v17-live-retry",
                        () -> loadActiveSource(true));
                addMessagePill(
                        buttons,
                        "切换源",
                        TvLiveGlyphs.Icon.CHEVRON_DOWN,
                        "v17-live-switch-source",
                        this::chooseSource);
            } else if (!searchQuery.isEmpty()) {
                addMessagePill(
                        buttons,
                        "重新搜索",
                        TvLiveGlyphs.Icon.SEARCH,
                        "v17-live-edit-search",
                        this::editSearch);
                addMessagePill(
                        buttons, "清除搜索", null, "v17-live-clear-search", () -> applyQuery(""));
            } else if (rawCatalog != null && rawCatalog.channelCount() > 0) {
                addMessagePill(
                        buttons, "分组管理", null, "v17-live-show-groups", this::showGroupManager);
                addMessagePill(
                        buttons,
                        "切换源",
                        TvLiveGlyphs.Icon.CHEVRON_DOWN,
                        "v17-live-switch-source",
                        this::chooseSource);
            } else {
                if (empty == EmptyState.DISABLED) {
                    addMessagePill(
                            buttons, "订阅自带直播源", null, "v17-live-feeds", this::showSubscriptions);
                } else {
                    addMessagePill(
                            buttons,
                            "网站账号与线路",
                            null,
                            "v17-live-account",
                            () -> TvWebsiteSources.account(a));
                }
                if (empty != EmptyState.GUEST && empty != EmptyState.EXPIRED) {
                    addMessagePill(
                            buttons,
                            "刷新网站线路",
                            TvLiveGlyphs.Icon.REFRESH,
                            "v17-live-website-refresh",
                            () -> CloudTvTvReceiver.refresh(a, true));
                }
            }
            View target = buttons.getChildAt(0);
            a.tvInitialFocus = target;
            card.post(
                    () -> {
                        if (active()
                                && target.isShown()
                                && (a.getCurrentFocus() == null || !a.getCurrentFocus().isShown()))
                            target.requestFocus();
                    });
        }
        int width =
                Math.max(1, Math.min(a.dp(480), a.windowWidth() - a.dp(2 * TvLiveStyle.PAGE_X)));
        FrameLayout.LayoutParams cardParams =
                new FrameLayout.LayoutParams(width, -2, Gravity.CENTER);
        message.addView(card, cardParams);
    }

    private void addMessagePill(
            LinearLayout buttons,
            String text,
            TvLiveGlyphs.Icon icon,
            String tag,
            Runnable action) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (buttons.getChildCount() != 0) lp.leftMargin = a.dp(12);
        buttons.addView(new TvLivePill(a, text, icon, tag, action), lp);
    }

    private boolean active() {
        return a.root == pageRoot
                && !a.isFinishing()
                && context.matches(a.config, a.privateMode, a.engineEpoch);
    }

    private LiveCatalog.Source activeSource() {
        return sources.isEmpty() ? null : sources.get(activeSourceIdx);
    }

    private LiveCatalog.Group activeGroup() {
        return activeGroupIdx >= 0 && activeGroupIdx < displayGroups.size()
                ? displayGroups.get(activeGroupIdx)
                : null;
    }

    private static final class PrepareInput {
        final LiveCatalog.Source source;
        final int sourceIdx;
        final Set<String> favorites;
        final Set<String> blockedGroups;
        final Map<String, List<String>> rawOrders;
        final Map<String, List<String>> mergedOrders;
        final Set<String> mergedResetGroups;
        final String udpxy;
        final LiveEpgService.Guide cachedGuide;
        final LiveLineMemory.LastSuccessRecord record;
        final String legacyLastChannelKey;
        final boolean shouldResolveRemembered;

        PrepareInput(
                LiveCatalog.Source source,
                int sourceIdx,
                Set<String> favorites,
                Set<String> blockedGroups,
                Map<String, List<String>> rawOrders,
                Map<String, List<String>> mergedOrders,
                Set<String> mergedResetGroups,
                String udpxy,
                LiveEpgService.Guide cachedGuide,
                LiveLineMemory.LastSuccessRecord record,
                String legacyLastChannelKey,
                boolean shouldResolveRemembered) {
            this.source = source;
            this.sourceIdx = sourceIdx;
            this.favorites = favorites;
            this.blockedGroups = blockedGroups;
            this.rawOrders = rawOrders;
            this.mergedOrders = mergedOrders;
            this.mergedResetGroups = mergedResetGroups;
            this.udpxy = udpxy == null ? "" : udpxy;
            this.cachedGuide = cachedGuide;
            this.record = record;
            this.legacyLastChannelKey = legacyLastChannelKey == null ? "" : legacyLastChannelKey;
            this.shouldResolveRemembered = shouldResolveRemembered;
        }
    }

    private static final class PreparedCatalog {
        final LiveCatalog.Catalog catalog;
        final LiveSession opened;
        final Set<String> favorites;
        final LiveAutoPlayPolicy.ResolvedTarget resolvedTarget;
        final boolean lookupDone;
        final String legacyGroupName;
        final String legacyChannelOrderKey;

        PreparedCatalog(
                LiveCatalog.Catalog catalog,
                LiveSession opened,
                Set<String> favorites,
                LiveAutoPlayPolicy.ResolvedTarget resolvedTarget,
                boolean lookupDone,
                String legacyGroupName,
                String legacyChannelOrderKey) {
            this.catalog = catalog;
            this.opened = opened;
            this.favorites = favorites;
            this.resolvedTarget = resolvedTarget;
            this.lookupDone = lookupDone;
            this.legacyGroupName = legacyGroupName == null ? "" : legacyGroupName;
            this.legacyChannelOrderKey = legacyChannelOrderKey == null ? "" : legacyChannelOrderKey;
        }
    }

    private PrepareInput capturePrepareInput(
            LiveCatalog.Source source,
            int sourceIdx,
            LiveLineMemory.LastSuccessRecord record,
            boolean shouldResolveRemembered) {
        Set<String> favs = LivePreferences.loadFavorites(a);
        Set<String> blocked = LivePreferences.loadBlockedGroups(a);
        Map<String, List<String>> rawOrders = LivePreferences.loadGroupOrders(a, false);
        Map<String, List<String>> mergedOrders = LivePreferences.loadGroupOrders(a, true);
        Set<String> mergedResets = LivePreferences.loadMergedResetGroups(a);
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        LiveEpgService.Guide cachedGuide = LiveController.peekCachedGuide(a, source);
        String legacyKey = "";
        if (shouldResolveRemembered && source != null && !a.privateMode) {
            LiveLineMemory memory = LiveController.lineMemory(a);
            legacyKey = memory.lastChannel(source.playbackKey());
            if (source.subscription == null
                    && legacyKey.isEmpty()
                    && !source.selectionKey().equals(source.legacySelectionKey()))
                legacyKey = memory.lastChannel(source.legacySelectionKey());
        }
        return new PrepareInput(
                source,
                sourceIdx,
                favs,
                blocked,
                rawOrders,
                mergedOrders,
                mergedResets,
                udpxy,
                cachedGuide,
                record,
                legacyKey,
                shouldResolveRemembered);
    }

    private static PreparedCatalog prepareCatalogOffUi(
            LiveCatalog.Catalog catalog, PrepareInput input) {
        Map<String, List<String>> effectiveOrders =
                LivePreferences.resolveEffectiveGroupOrders(
                        catalog, input.rawOrders, input.mergedOrders, input.mergedResetGroups);
        LiveSession opened =
                new LiveSession(
                        input.source,
                        catalog,
                        input.favorites,
                        input.blockedGroups,
                        effectiveOrders);
        opened.epgGuide = input.cachedGuide;
        LiveAutoPlayPolicy.ResolvedTarget resolved = null;
        boolean lookupDone = false;
        String legacyGroup = "";
        String legacyOrderKey = "";
        if (input.shouldResolveRemembered) {
            if (input.record != null
                    && input.source != null
                    && LiveAutoPlayPolicy.matchesSource(input.source, input.record)) {
                resolved =
                        LiveAutoPlayPolicy.resolveTargetChannel(
                                input.source,
                                input.sourceIdx,
                                opened,
                                input.blockedGroups,
                                input.record,
                                input.udpxy,
                                LocalProxy::rewrite);
                lookupDone = true;
            }
            if (resolved == null && !input.legacyLastChannelKey.isEmpty()) {
                String[] legacyHit =
                        LiveAutoPlayPolicy.resolveLegacyListChannel(
                                opened, input.legacyLastChannelKey);
                if (legacyHit != null) {
                    legacyGroup = legacyHit[0];
                    legacyOrderKey = legacyHit[1];
                }
            }
        }
        return new PreparedCatalog(
                catalog,
                opened,
                input.favorites,
                resolved,
                lookupDone,
                legacyGroup,
                legacyOrderKey);
    }

    private void loadAutoPlayTargetSource() {
        final LiveCatalog.Source source = activeSource();
        final int targetSrcIdx = activeSourceIdx;
        if (source == null || pendingAutoPlayRecord == null || autoPlayIntent == null) {
            cancelAutoPlayIntent();
            loadActiveSource(false);
            return;
        }
        final int serial = ++loadSerial;
        final int expectedGen = a.generation;
        final LiveController.CatalogConfigSnapshot frozenSnap =
                LiveController.snapshotConfig(a, source);
        final PrepareInput prepInput =
                capturePrepareInput(source, targetSrcIdx, pendingAutoPlayRecord, true);
        rawCatalog = null;
        session = null;
        failure = "";
        loading = true;
        updateHeaderStatus();
        final LiveCatalog.Catalog cached = LiveController.peekCachedCatalog(frozenSnap);
        if (cached == null) {
            showMessage("正在直达上次频道", "按返回键可取消", false, true);
        }
        a.submitPage(
                () -> {
                    try {
                        LiveCatalog.Catalog catalog =
                                LiveController.loadCatalog(a, source, frozenSnap, false);
                        PreparedCatalog prepared = prepareCatalogOffUi(catalog, prepInput);
                        a.ui.post(
                                () -> {
                                    if (serial != loadSerial
                                            || !active()
                                            || a.generation != expectedGen
                                            || !frozenSnap.equals(
                                                    LiveController.snapshotConfig(a, source))) {
                                        return;
                                    }
                                    finishAutoPlayTargetLoad(source, targetSrcIdx, prepared);
                                });
                    } catch (Exception error) {
                        a.ui.post(
                                () -> {
                                    if (serial != loadSerial
                                            || !active()
                                            || a.generation != expectedGen
                                            || !frozenSnap.equals(
                                                    LiveController.snapshotConfig(a, source))) {
                                        return;
                                    }
                                    cancelAutoPlayIntent();
                                    loading = false;
                                    failure = liveLoadFailure(error);
                                    updateHeaderStatus();
                                    showMessage("直播源加载失败", failure, true, false);
                                });
                    }
                });
    }

    private void finishAutoPlayTargetLoad(
            LiveCatalog.Source source, int sourceIdx, PreparedCatalog prepared) {
        LiveLineMemory.LastSuccessRecord record = pendingAutoPlayRecord;
        LiveAutoPlayPolicy.AutoPlayIntent intent = autoPlayIntent;
        if (record == null || intent == null || !intent.isActive(a.generation)) {
            cancelAutoPlayIntent();
            acceptCatalog(source, prepared);
            return;
        }
        LiveSession opened = prepared.opened;
        LiveAutoPlayPolicy.ResolvedTarget target = prepared.resolvedTarget;
        if (target != null && intent.consume(a.generation)) {
            cancelAutoPlayIntent();
            rawCatalog = prepared.catalog;
            session = opened;
            a.liveSession = opened;
            loading = false;
            firstCatalog = false;
            loadedAt = System.currentTimeMillis();
            activeGroupIdx = target.groupIndex;
            activeGroupName = target.groupName;
            pendingFocusChannelKey = target.channelOrderKey;
            rememberReturnFocus(
                    source.selectionKey(),
                    target.groupName,
                    target.channelOrderKey,
                    target.channel);
            final int launchGen = a.generation;
            final int expectedAttemptId = a.livePlaybackAttemptSeq + 1;
            a.setLiveAutoPlayRecovery(
                    new LiveAutoPlayPolicy.PrePlayerRecovery(
                            launchGen,
                            expectedAttemptId,
                            () -> recoverListAfterAutoPlayFailure(source, prepared, target)));
            boolean launched =
                    LiveController.playFromCatalog(
                            a,
                            source,
                            prepared.catalog,
                            target.channel,
                            target.stream,
                            context,
                            false,
                            true,
                            target.groupName);
            if (launched) {
                return;
            }
            a.clearLiveAutoPlayRecovery();
        }
        cancelAutoPlayIntent();
        acceptCatalog(source, prepared);
    }

    private void recoverListAfterAutoPlayFailure(
            LiveCatalog.Source source,
            PreparedCatalog prepared,
            LiveAutoPlayPolicy.ResolvedTarget target) {
        if (!active() || (a.current != null && a.current.player)) return;
        cancelAutoPlayIntent();
        if (target != null) {
            activeGroupName = target.groupName;
            pendingFocusChannelKey = target.channelOrderKey;
            if (target.channel != null && !target.channel.mergedRawOrderKeys.isEmpty()) {
                pendingFocusRawKeys = new ArrayList<>(target.channel.mergedRawOrderKeys);
            }
        }
        acceptCatalog(source, prepared);
    }

    private static String liveLoadFailure(Exception error) {
        // A provider may embed its entire URL or response in the exception message.
        // Keep only the category and the first application frame for local diagnosis.
        StringBuilder trace = new StringBuilder("catalog");
        Throwable cause = error;
        for (int i = 0; i < 6 && cause != null; i++, cause = cause.getCause()) {
            String type = cause.getClass().getName();
            trace.append(' ')
                    .append(
                            type.startsWith("java.")
                                            || type.startsWith("javax.")
                                            || type.startsWith("android.")
                                            || type.startsWith("org.json.")
                                    ? type
                                    : "external");
            for (StackTraceElement frame : cause.getStackTrace()) {
                if (frame.getClassName().startsWith("com.cloud.movie.tv.")) {
                    trace.append(' ')
                            .append(frame.getClassName())
                            .append(':')
                            .append(frame.getLineNumber());
                    break;
                }
            }
        }
        android.util.Log.w("CloudTvLive", trace.toString());
        return LiveCatalog.loadFailure(error);
    }

    private void loadActiveSource(boolean force) {
        if (!active()) return;
        cancelAutoPlayIntent();
        LiveCatalog.Source source = activeSource();
        if (source == null) return;
        adapter.flushOrder();
        resetReorder();
        if (!a.privateMode) {
            LivePreferences.channelState(a)
                    .edit()
                    .putString(Prefs.LIVE_LAST_SOURCE_URL, source.selectionKey())
                    .apply();
        }
        final int serial = ++loadSerial;
        final int expectedGen = a.generation;
        final int srcIdx = activeSourceIdx;
        final LiveController.CatalogConfigSnapshot frozenSnap =
                LiveController.snapshotConfig(a, source);
        if (inspected != null && rawCatalog != null && pendingFocusChannelKey.isEmpty()) {
            pendingFocusChannelKey = inspected.channelOrderKey;
            if (inspected.channel != null && !inspected.channel.mergedRawOrderKeys.isEmpty()) {
                pendingFocusRawKeys = new ArrayList<>(inspected.channel.mergedRawOrderKeys);
            }
        }
        boolean returning =
                pendingReturnFocus != null
                        && (pendingReturnFocus.sourceUrl.isEmpty()
                                || sourceMatchesKey(source, pendingReturnFocus.sourceUrl));
        boolean resolveRemembered =
                !returning && !a.privateMode && pendingFocusChannelKey.isEmpty();
        LiveLineMemory.LastSuccessRecord record =
                resolveRemembered ? LiveController.lineMemory(a).lastSuccessRecord() : null;
        final PrepareInput prepInput =
                capturePrepareInput(source, srcIdx, record, resolveRemembered);
        rawCatalog = null;
        channelBindPending = false;
        deferredGuideRefresh = false;
        a.ui.removeCallbacks(bindInspector);
        pendingInspector = null;
        diypRequestedChannel = null;
        if (a.liveSession == session) a.liveSession = null;
        session = null;
        failure = "";
        loading = true;
        numberInput.clear();
        bindInspector(null);
        updateHeaderStatus();
        final LiveCatalog.Catalog cached =
                force ? null : LiveController.peekCachedCatalog(frozenSnap);
        if (cached == null) {
            showMessage(force ? "正在刷新频道" : "正在读取频道列表", "", false, true);
        }
        a.submitPage(
                () -> {
                    try {
                        LiveController.CatalogRefresh result =
                                LiveController.loadCatalogKeepingSnapshot(
                                        a, source, frozenSnap, force);
                        PreparedCatalog prepared = prepareCatalogOffUi(result.catalog, prepInput);
                        a.ui.post(
                                () -> {
                                    if (serial == loadSerial
                                            && active()
                                            && a.generation == expectedGen
                                            && frozenSnap.equals(
                                                    LiveController.snapshotConfig(a, source))) {
                                        acceptCatalog(source, prepared);
                                        if (result.failure != null) {
                                            failure = "刷新失败，已保留上次频道";
                                            updateHeaderStatus();
                                            a.toast(liveLoadFailure(result.failure));
                                        }
                                    }
                                });
                    } catch (Exception error) {
                        a.ui.post(
                                () -> {
                                    if (serial != loadSerial
                                            || !active()
                                            || a.generation != expectedGen
                                            || !frozenSnap.equals(
                                                    LiveController.snapshotConfig(a, source)))
                                        return;
                                    loading = false;
                                    failure = liveLoadFailure(error);
                                    updateHeaderStatus();
                                    showMessage("直播源加载失败", failure, true, false);
                                });
                    }
                });
    }

    private void acceptCatalog(LiveCatalog.Source source, PreparedCatalog prepared) {
        catalogReadyAt = android.os.SystemClock.elapsedRealtime();
        boolean initial = firstCatalog;
        firstCatalog = false;
        boolean returning =
                pendingReturnFocus != null
                        && (pendingReturnFocus.sourceUrl.isEmpty()
                                || sourceMatchesKey(source, pendingReturnFocus.sourceUrl));
        if (initial && returning) clearReturnFocus();
        rawCatalog = prepared.catalog;
        LiveSession opened = prepared.opened;
        favorites = prepared.favorites;
        session = opened;
        a.liveSession = opened;
        loading = false;
        loadedAt = System.currentTimeMillis();
        // Reuse the off-UI resolved remembered channel BEFORE binding the list so we never
        // re-run LiveAutoPlayPolicy.resolveTargetChannel or double-render channels on UI thread.
        if (!returning
                && !a.privateMode
                && searchQuery.isEmpty()
                && pendingFocusChannelKey.isEmpty()) {
            if (prepared.resolvedTarget != null) {
                activeGroupName = prepared.resolvedTarget.groupName;
                pendingFocusChannelKey = prepared.resolvedTarget.channelOrderKey;
            } else if (!prepared.legacyChannelOrderKey.isEmpty()) {
                activeGroupName = prepared.legacyGroupName;
                pendingFocusChannelKey = prepared.legacyChannelOrderKey;
            }
        }
        rebuildDisplay(true, false);
        LiveController.ensureEpgGuideAsync(
                a,
                opened,
                () -> {
                    if (!active() || session != opened || a.liveSession != opened) return;
                    updateHeaderStatus();
                    // An EPG snapshot can arrive before the first channel batch. Never
                    // cancel that batch (and its focus request) just to paint subtitles.
                    if (channelBindPending) deferredGuideRefresh = true;
                    else refreshProgrammeRows();
                });
    }

    private void refreshProgrammeRows() {
        if (searchQuery.isEmpty()) renderChannels(false);
        else rebuildDisplay(false);
    }

    private String sourceLabel(LiveCatalog.Source source) {
        return LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)
                ? "智能聚合"
                : TvLiveGuideLayout.safeName(source.name, "直播源 " + (sources.indexOf(source) + 1));
    }

    private void updateHeaderStatus() {
        LiveCatalog.Source source = activeSource();
        int count = sources.size();
        for (LiveCatalog.Source feed : sources) {
            if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(feed.url)) {
                count--;
                break;
            }
        }
        sourcePill.setVisibility(source == null ? View.GONE : View.VISIBLE);
        sourcePill.label.setText(source == null ? "" : sourceLabel(source) + " · " + count + " 个源");
        searchPill.setVisibility(rawCatalog == null ? View.GONE : View.VISIBLE);
        searchPill.label.setText(searchQuery.isEmpty() ? "搜索" : "清除搜索");
        if (loading) headerStatus.setText("正在读取频道");
        else if (!failure.isEmpty()) headerStatus.setText(rawCatalog == null ? "加载失败" : failure);
        else if (rawCatalog == null) headerStatus.setText(source == null ? "" : "正在读取频道");
        else if (searchQuery.isEmpty() && rawCatalog.missingSources > 0)
            headerStatus.setText(
                    "可用 "
                            + rawCatalog.channelCount()
                            + " 台 · "
                            + rawCatalog.missingSources
                            + " 个源未加载");
        else if (searchQuery.isEmpty()) {
            headerStatus.setText(
                    "共 "
                            + rawCatalog.channelCount()
                            + " 台 · 更新于 "
                            + clockFormat.format(new Date(loadedAt)));
        } else {
            LiveCatalog.Group group = activeGroup();
            headerStatus.setText(
                    "搜索「"
                            + searchQuery
                            + "」 · "
                            + (group == null ? 0 : group.channels.size())
                            + " 台");
        }
        if (!loading
                && session != null
                && session.epgGuide != null
                && session.epgGuide.truncated()) {
            headerStatus.append(" · 节目单过大，已截断");
        }
        hints.setText(
                reordering
                        ? "上下键 移动频道    OK 或返回 完成排台"
                        : rawCatalog == null
                                ? ""
                                : !searchQuery.isEmpty()
                                        ? "确定 观看     返回 清除搜索"
                                        : "左键 分组     右键 节目与收藏     确定 观看     长按确定 更多操作     数字 跳台");
    }

    private void rebuildDisplay(boolean moveFocus) {
        rebuildDisplay(moveFocus, true);
    }

    private void rebuildDisplay(boolean moveFocus, boolean refreshSession) {
        if (rawCatalog == null || session == null) return;
        if (refreshSession) adapter.flushOrder();
        if (refreshSession || !searchQuery.isEmpty()) {
            favorites = LivePreferences.loadFavorites(a);
            Set<String> blocked = LivePreferences.loadBlockedGroups(a);
            Map<String, List<String>> orders =
                    LivePreferences.loadGroupOrdersForCatalog(a, rawCatalog);
            if (refreshSession) session.refresh(favorites, blocked, orders);
            displayGroups =
                    searchQuery.isEmpty()
                            ? session.displayGroups
                            : LivePreferences.buildDisplayGroups(
                                    rawCatalog,
                                    favorites,
                                    blocked,
                                    searchQuery,
                                    orders,
                                    session.epgGuide);
        } else {
            displayGroups = session.displayGroups;
        }
        if (pendingReturnFocus != null && searchQuery.isEmpty() && !displayGroups.isEmpty()) {
            LiveCatalog.Source active = activeSource();
            if (pendingReturnFocus.sourceUrl.isEmpty()
                    || active == null
                    || sourceMatchesKey(active, pendingReturnFocus.sourceUrl)) {
                ReturnFocusMatch match = resolveReturnFocus(displayGroups, pendingReturnFocus);
                if (match != null) {
                    activeGroupIdx = match.groupIndex;
                    activeGroupName = match.groupName;
                    pendingFocusChannelKey = match.channelOrderKey;
                }
            }
            pendingReturnFocus = null;
        }
        activeGroupIdx = resolveActiveGroupIndex(displayGroups, activeGroupName, activeGroupIdx);
        LiveCatalog.Group group = activeGroup();
        String previousName = activeGroupName;
        activeGroupName = group == null ? "" : group.name;
        if (reordering
                && (!TvLiveChannelActions.canReorder(group)
                        || (!previousName.isEmpty() && !previousName.equals(activeGroupName))
                        || !LivePreferences.assignGroupChannelKeys(group.channels)
                                .contains(reorderChannelKey))) {
            resetReorder();
        }
        updateHeaderStatus();
        if (displayGroups.isEmpty() && searchQuery.isEmpty() && rawCatalog.channelCount() == 0) {
            showMessage("直播源暂无频道", "可在「更多」中刷新频道，或选择「刷新网站线路」。", false, false);
            return;
        }
        if (group == null || group.channels.isEmpty()) {
            if (searchQuery.isEmpty()) showMessage("分组已隐藏", "在分组管理中重新显示频道。", false, false);
            else showMessage("没有找到相关频道", "请换个频道名或正在播出的节目名。", false, false);
            return;
        }
        boolean leavingEmpty = message.getVisibility() == View.VISIBLE && message.hasFocus();
        message.setVisibility(View.GONE);
        columns.setVisibility(View.VISIBLE);
        rail.submitGroups(displayGroups, activeGroupIdx);
        renderChannels(moveFocus || leavingEmpty);
    }

    private void selectGroup(int index, boolean moveFocus) {
        if (index < 0 || index >= displayGroups.size()) return;
        rail.cancelPending();
        if (index == activeGroupIdx && boundGroup == activeGroup()) {
            if (moveFocus) focusInspectedChannel();
            return;
        }
        if (reordering) {
            String destination = displayGroups.get(index).name;
            finishReorder(null);
            index = resolveActiveGroupIndex(displayGroups, destination, index);
            if (index < 0) return;
        }
        activeGroupIdx = index;
        activeGroupName = displayGroups.get(index).name;
        pendingFocusChannelKey = "";
        rail.setActive(index);
        updateHeaderStatus();
        renderChannels(moveFocus);
    }

    private void renderChannels(boolean moveFocus) {
        LiveCatalog.Group group = activeGroup();
        LiveSession current = session;
        if (current == null) return;
        boolean sameGroup = boundGroup == group;
        ChannelVm target = currentInspectorTarget();
        String key =
                !pendingFocusChannelKey.isEmpty()
                        ? pendingFocusChannelKey
                        : sameGroup && target != null
                                ? target.channelOrderKey
                                : searchQuery.isEmpty() ? positions.in(activeGroupName) : "";
        List<String> rawFocusCandidates = pendingFocusRawKeys;
        pendingFocusChannelKey = "";
        pendingFocusRawKeys = Collections.emptyList();
        if (group != null
                && !group.channels.isEmpty()
                && (!key.isEmpty() || !rawFocusCandidates.isEmpty())) {
            List<String> groupKeys = LivePreferences.assignGroupChannelKeys(group.channels);
            if (key.isEmpty() || !groupKeys.contains(key)) {
                String remapped = remapFocusKeyForGroup(group, groupKeys, key, rawFocusCandidates);
                if (!remapped.isEmpty()) key = remapped;
            }
        }
        final String resolvedKey = key;
        a.ui.removeCallbacks(bindInspector);
        pendingInspector = null;
        if (!sameGroup) bindInspector(null);
        channels.setVisibility(
                group == null || group.channels.isEmpty() ? View.INVISIBLE : View.VISIBLE);
        adapter.setReorderKey(reorderChannelKey);
        List<LiveCatalog.Channel> rows = group == null ? Collections.emptyList() : group.channels;
        channelBindPending = true;
        adapter.submit(
                rows,
                current.channels,
                favorites,
                current.epgGuide,
                null,
                false,
                () -> {
                    if (!active() || session != current || activeGroup() != group) return;
                    channelBindPending = false;
                    boundGroup = group;
                    ChannelVm latest = currentInspectorTarget();
                    String restore =
                            !moveFocus && sameGroup && latest != null
                                    ? latest.channelOrderKey
                                    : resolvedKey;
                    int selected = Math.max(0, adapter.indexForKey(restore));
                    bindInspector(adapter.rowAt(selected));
                    if (moveFocus && !a.isOwnModalDialogShowing()) {
                        if (adapter.getItemCount() > 0)
                            adapter.focusChannel(selected, !sameGroup && selected > 0);
                        else rail.focusActive();
                    }
                    if (deferredGuideRefresh) {
                        deferredGuideRefresh = false;
                        channels.postOnAnimation(
                                () -> {
                                    if (active()
                                            && session == current
                                            && activeGroup() == group
                                            && !channelBindPending) {
                                        refreshProgrammeRows();
                                    }
                                });
                    }
                });
    }

    private void bindPendingInspector() {
        if (active() && boundGroup == activeGroup()) bindInspector(pendingInspector);
    }

    private void bindInspector(ChannelVm row) {
        inspected = row;
        inspector.bind(row);
        watch.setAvailable(row != null && row.lineCount > 0);
        favorite.setAvailable(row != null);
        programme.setAvailable(row != null);
        favorite.setContentDescription(row != null && row.favorite ? "取消收藏" : "收藏频道");
        favorite.label.setText(row != null && row.favorite ? "已收藏" : "收藏");
        favorite.setIcon(
                row != null && row.favorite
                        ? TvLiveGlyphs.Icon.STAR
                        : TvLiveGlyphs.Icon.STAR_OUTLINE);
        programme.label.setText(row != null && row.catchup ? "节目单 / 回看" : "节目单");
        if (row != null
                && session != null
                && row.nowTitle.isEmpty()
                && diypRequestedChannel != row.channel) {
            final LiveSession current = session;
            final LiveCatalog.Channel target = row.channel;
            diypRequestedChannel = target;
            LiveController.ensureChannelEpgAsync(
                    a,
                    current,
                    target,
                    0L,
                    () -> {
                        if (active() && session == current && current.epgGuide != null) {
                            adapter.refreshChannelProgramme(target, current.epgGuide);
                        }
                    });
        }
    }

    private ChannelVm currentInspectorTarget() {
        return pendingInspector != null ? pendingInspector : inspected;
    }

    private boolean onChannelKey(View view, ChannelVm row, int position, int key, KeyEvent event) {
        if (boundGroup != activeGroup()) return true;
        if (key == KeyEvent.KEYCODE_MENU) {
            if (menuRelease.key(
                    event.getAction(),
                    event.getRepeatCount(),
                    event.getDownTime(),
                    event.isCanceled())) showChannelMenu(row);
            return true;
        }
        menuRelease.reset();
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (key == KeyEvent.KEYCODE_BOOKMARK
                || key == KeyEvent.KEYCODE_PROG_YELLOW
                || key == KeyEvent.KEYCODE_STAR) {
            if (event.getRepeatCount() == 0) toggleFavorite(row);
            return true;
        }
        if (reordering) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)
                return true;
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                moveOrderedChannel(view, position, key);
                return true;
            }
        }
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            a.ui.removeCallbacks(bindInspector);
            pendingInspector = null;
            bindInspector(row);
            if (watch.isFocusable()) watch.requestFocus();
            else programme.requestFocus();
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP && position == 0) {
            sourcePill.requestFocus();
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_DOWN && position == adapter.getItemCount() - 1) {
            FocusMotion.nudgeBoundary(a, view, key);
            return true;
        }
        return false;
    }

    private void moveOrderedChannel(View view, int position, int key) {
        LiveCatalog.Group group = activeGroup();
        if (!TvLiveChannelActions.canReorder(group)) return;
        int direction = key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
        if (adapter.moveInGroup(group, position, direction)) changedOrder = true;
        else FocusMotion.nudgeBoundary(a, view, key);
    }

    private void resetReorder() {
        reordering = false;
        changedOrder = false;
        reorderChannelKey = "";
        adapter.setReorderKey("");
    }

    private void finishReorder(String key) {
        boolean moved = changedOrder;
        resetReorder();
        if (moved) {
            if (key == null) {
                rebuildDisplay(false);
                return;
            }
            refreshKeeping(key);
            return;
        }
        updateHeaderStatus();
        if (key != null) {
            int position = adapter.indexForKey(key);
            if (position != RecyclerView.NO_POSITION) adapter.focusChannel(position, false);
        }
    }

    private void toggleReorder(ChannelVm row) {
        if (reordering) {
            finishReorder(row == null ? reorderChannelKey : row.channelOrderKey);
            return;
        }
        if (row == null || !TvLiveChannelActions.canReorder(activeGroup())) {
            a.toast("当前分组暂不支持排台");
            return;
        }
        reordering = true;
        reorderChannelKey = row.channelOrderKey;
        adapter.setReorderKey(reorderChannelKey);
        updateHeaderStatus();
        adapter.focusChannel(adapter.indexForKey(reorderChannelKey), false);
    }

    private void toggleFavorite(ChannelVm row) {
        TvLiveChannelActions.toggleFavorite(a, row.channel);
        refreshKeeping(row.channelOrderKey);
    }

    private void refreshKeeping(String key) {
        pendingFocusChannelKey = key == null ? "" : key;
        rebuildDisplay(channels.hasFocus());
    }

    private void showChannelMenu(ChannelVm row) {
        adapter.flushOrder();
        LiveCatalog.Group group = activeGroup();
        if (group == null) return;
        Runnable refresh = () -> refreshKeeping(row.channelOrderKey);
        TvLiveChannelActions.showMenu(
                a,
                rawCatalog,
                group,
                row,
                group.channels.indexOf(row.channel),
                reordering,
                false,
                refresh,
                () -> toggleReorder(row),
                () -> {
                    resetReorder();
                    refresh.run();
                },
                () -> chooseStream(row),
                () -> TvLiveChannelActions.confirmHide(a, group, () -> rebuildDisplay(true)));
    }

    private static String remapFocusKeyForGroup(
            LiveCatalog.Group group,
            List<String> groupKeys,
            String key,
            List<String> rawFocusCandidates) {
        if (group == null || group.channels == null || group.channels.isEmpty()) return "";
        if (key != null && !key.isEmpty()) {
            for (int i = 0; i < group.channels.size(); i++) {
                LiveCatalog.Channel ch = group.channels.get(i);
                if (ch != null && ch.mergedRawOrderKeys.contains(key)) {
                    return i < groupKeys.size() ? groupKeys.get(i) : "";
                }
            }
        }
        if (rawFocusCandidates != null && !rawFocusCandidates.isEmpty()) {
            for (String candidate : rawFocusCandidates) {
                if (candidate == null || candidate.isEmpty()) continue;
                int directIdx = groupKeys.indexOf(candidate);
                if (directIdx >= 0) return candidate;
                for (int i = 0; i < group.channels.size(); i++) {
                    LiveCatalog.Channel ch = group.channels.get(i);
                    if (ch != null && ch.mergedRawOrderKeys.contains(candidate)) {
                        return i < groupKeys.size() ? groupKeys.get(i) : "";
                    }
                }
            }
        }
        return "";
    }

    private void chooseStream(ChannelVm row) {
        String[] names = LiveController.streamLabelsFor(a, row.channel);
        new AppDialog.Builder(a)
                .live()
                .setTitle(row.name + " · 选择线路（共 " + names.length + " 条）")
                .setItems(
                        names,
                        (dialog, which) -> play(row.channel, row.channelOrderKey, which, true))
                .setNegativeButton("取消", null)
                .show();
    }

    private void play(LiveCatalog.Channel channel, String orderKey, int stream) {
        play(channel, orderKey, stream, false);
    }

    private void play(LiveCatalog.Channel channel, String orderKey, int stream, boolean manual) {
        play(channel, orderKey, stream, manual, activeGroupName);
    }

    private void play(
            LiveCatalog.Channel channel,
            String orderKey,
            int stream,
            boolean manual,
            String launchGroupName) {
        if (!active()) return;
        cancelAutoPlayIntent();
        if (channel == null || stream < 0 || stream >= channel.streams.size()) {
            a.notice("此频道没有可播放的线路。");
            return;
        }
        LiveCatalog.Source source = activeSource();
        if (source == null) return;
        rememberReturnFocus(source.selectionKey(), launchGroupName, orderKey, channel);
        LiveController.playFromCatalog(
                a,
                source,
                rawCatalog,
                channel,
                channel.streams.get(stream),
                context,
                manual,
                false,
                launchGroupName);
    }

    private void tuneNumber(LiveSession owner, int index) {
        if (!active()
                || owner != session
                || !pageRoot.hasWindowFocus()
                || TvDialogFocusCoordinator.peekTopShowingDialog(a, null) != null
                || index < 0
                || index >= owner.channels.size()) return;
        LiveCatalog.Channel channel = owner.channels.get(index);
        LiveCatalog.Group group = activeGroup();
        String targetGroup = activeGroupName;
        if (group == null
                || LivePreferences.FAVORITES_GROUP_NAME.equals(group.name)
                || !group.channels.contains(channel)) {
            LiveCatalog.Group natural = owner.realGroupFor(owner.groups, channel);
            if (natural != null) {
                group = natural;
                targetGroup = natural.name;
            } else {
                targetGroup = "";
            }
        }
        String key =
                group == null
                        ? ""
                        : LivePreferences.channelOrderKeyAt(
                                group.channels, group.channels.indexOf(channel));
        play(channel, key, 0, false, targetGroup);
    }

    private void showProgramme(ChannelVm row) {
        if (row != null) LiveController.showEpgAndCatchupDialog(a, session, row.channel);
    }

    private void showSubscriptions() {
        TvLiveSourceManager.showSubscriptions(a, a::refresh);
    }

    private void chooseSource() {
        cancelAutoPlayIntent();
        if (sources.isEmpty()) return;
        LinkedHashMap<String, List<Integer>> sections = new LinkedHashMap<>();
        for (int i = 0; i < sources.size(); i++) {
            String owner = TvLiveGuideLayout.safeName(sources.get(i).owner, "直播源");
            List<Integer> list = sections.get(owner);
            if (list == null) {
                list = new ArrayList<>();
                sections.put(owner, list);
            }
            list.add(i);
        }
        LinearLayout list = a.vertical();
        AppDialog dialog =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("直播源")
                        .setView(list)
                        .setNegativeButton("取消", null)
                        .setNeutralButton("刷新当前源", (d, which) -> loadActiveSource(true))
                        .setPositiveButton("网站账号", (d, which) -> CloudTvTvReceiver.show(a))
                        .create();
        TvLivePill selected = null;
        if (a.config != null) {
            TvLivePill manage =
                    new TvLivePill(
                            a,
                            "订阅自带直播源  ·  启用或停用",
                            null,
                            "v17-live-feeds",
                            () ->
                                    TvLiveSourceManager.showSubscriptions(
                                            a,
                                            () -> {
                                                dialog.dismiss();
                                                a.refresh();
                                            }));
            list.addView(manage, new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT)));
        }
        for (Map.Entry<String, List<Integer>> section : sections.entrySet()) {
            TextView title = a.text(section.getKey(), TvLiveStyle.T_SUB, TvLiveStyle.MUTED);
            title.setPadding(a.dp(8), a.dp(8), 0, a.dp(4));
            list.addView(title, new LinearLayout.LayoutParams(-1, -2));
            for (int i : section.getValue()) {
                boolean checked = i == activeSourceIdx;
                TvLivePill choice =
                        new TvLivePill(
                                a,
                                (checked ? "当前  ·  " : "") + sourceLabel(sources.get(i)),
                                null,
                                "v17-live-source-choice",
                                () -> {
                                    dialog.dismiss();
                                    selectFeed(i);
                                });
                choice.setIdle(checked ? TvLiveStyle.ROW_SELECTED : TvLiveStyle.ROW);
                choice.setSelected(checked);
                choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                list.addView(
                        choice, new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT)));
                if (checked) selected = choice;
            }
        }
        dialog.show();
        if (selected != null) selected.post(selected::requestFocus);
    }

    private void selectFeed(int index) {
        if (!active() || index < 0 || index >= sources.size()) return;
        cancelAutoPlayIntent();
        if (index == activeSourceIdx) return;
        activeSourceIdx = index;
        positions.clear();
        firstCatalog = false;
        beforeSearchGroup = "";
        pendingReturnFocus = null;
        searchQuery = "";
        activeGroupIdx = 0;
        activeGroupName = "";
        rawCatalog = null;
        pendingFocusChannelKey = "";
        pendingFocusRawKeys = Collections.emptyList();
        loadActiveSource(false);
    }

    private void showMore() {
        cancelAutoPlayIntent();
        if (rawCatalog == null) {
            new AppDialog.Builder(a)
                    .live()
                    .setTitle("直播")
                    .setItems(
                            new String[] {"网站账号与线路", "订阅自带直播源", "直播设置"},
                            (d, which) -> {
                                if (which == 0) TvWebsiteSources.account(a);
                                if (which == 1) showSubscriptions();
                                if (which == 2) showSettings();
                            })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        String[] labels = {
            reordering ? "完成排台" : "排台模式", "分组管理", "刷新", "网站账号与线路", "手机扫码排台", "直播设置", "订阅自带直播源"
        };
        new AppDialog.Builder(a)
                .live()
                .setTitle("直播")
                .setItems(
                        labels,
                        (dialog, which) -> {
                            switch (which) {
                                case 0:
                                    toggleReorder(currentInspectorTarget());
                                    break;
                                case 1:
                                    showGroupManager();
                                    break;
                                case 2:
                                    loadActiveSource(true);
                                    break;
                                case 3:
                                    TvWebsiteSources.account(a);
                                    break;
                                case 4:
                                    TvLiveChannelActions.showQrOrder(
                                            a,
                                            rawCatalog,
                                            activeGroup(),
                                            false,
                                            () -> rebuildDisplay(true));
                                    break;
                                case 5:
                                    showSettings();
                                    break;
                                case 6:
                                    showSubscriptions();
                                    break;
                                default:
                                    break;
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showGroupManager() {
        TvLiveChannelActions.showGroupManager(a, rawCatalog, () -> rebuildDisplay(true));
    }

    private void showSettings() {
        cancelAutoPlayIntent();
        final boolean preferQuality = a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        final boolean mergeSources = a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true);
        final LiveLineMemory memory = LiveController.lineMemory(a);
        final boolean mergeSameName = memory.mergeSameName();
        final boolean reverseSteps = memory.reverseSteps();
        final boolean autoPlayLast = memory.autoPlayLastChannel();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("节目单地址");
        actions.add(() -> SourceController.showEpgDialog(a));
        labels.add("组播转单播网关");
        actions.add(() -> SourceController.showUdpxyDialog(a));
        labels.add("优先高清 · " + (preferQuality ? "开" : "关"));
        actions.add(
                () -> {
                    a.prefs.edit().putBoolean(Prefs.LIVE_HIGH_QUALITY, !preferQuality).apply();
                    if (!sources.isEmpty()) {
                        firstCatalog = false;
                        loadActiveSource(false);
                    }
                });
        labels.add("同名频道合并多线路 · " + (mergeSameName ? "开" : "关"));
        actions.add(() -> toggleSingleSourceMerge(memory, !mergeSameName));
        labels.add("跨源同名频道智能聚合 · " + (mergeSources ? "开" : "关"));
        actions.add(() -> toggleCrossSourceMerge(!mergeSources));
        labels.add("上下键换台 · " + (reverseSteps ? "上键下一台" : "上键上一台"));
        actions.add(() -> memory.reverseSteps(!reverseSteps));
        labels.add("点击直播自动播放上次频道 · " + (autoPlayLast ? "开" : "关"));
        actions.add(
                () -> {
                    boolean next = !autoPlayLast;
                    memory.autoPlayLastChannel(next);
                    a.toast(next ? "已开启：点击直播自动播放上次频道" : "已关闭：点击直播自动播放上次频道");
                });
        new AppDialog.Builder(a)
                .live()
                .setTitle("直播设置")
                .setItems(
                        labels.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < actions.size()) actions.get(which).run();
                        })
                .setNegativeButton("完成", null)
                .show();
    }

    private void toggleSingleSourceMerge(LiveLineMemory memory, boolean nextEnabled) {
        if (reordering) finishReorder(reorderChannelKey);
        else if (adapter != null) adapter.flushOrder();
        ChannelVm focusVm = currentInspectorTarget();
        String focusKey = focusVm != null ? focusVm.channelOrderKey : pendingFocusChannelKey;
        List<String> rawKeys =
                focusVm != null && focusVm.channel != null
                        ? new ArrayList<>(focusVm.channel.mergedRawOrderKeys)
                        : Collections.emptyList();
        memory.mergeSameName(nextEnabled);
        a.preparedLiveDrawer = null;
        TvLiveChannelDrawer.dismissIfShowing();
        firstCatalog = false;
        pendingReturnFocus = null;
        a.toast(nextEnabled ? "已开启同名频道合并多线路" : "已关闭同名频道合并多线路");
        LiveCatalog.Source active = activeSource();
        if (active == null) return;
        if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(active.url)) {
            // Cross-source aggregation stays independent of single-source same-name merge.
            return;
        }
        pendingFocusChannelKey = focusKey == null ? "" : focusKey;
        pendingFocusRawKeys = rawKeys;
        loadActiveSource(false);
    }

    private void toggleCrossSourceMerge(boolean nextEnabled) {
        if (reordering) finishReorder(reorderChannelKey);
        else if (adapter != null) adapter.flushOrder();
        LiveCatalog.Source prevSource = activeSource();
        String prevKey = prevSource != null ? prevSource.selectionKey() : "";
        boolean wasOnMergedVirtual =
                prevSource != null && LiveQualityPolicy.MERGED_SOURCE_URL.equals(prevSource.url);
        a.prefs.edit().putBoolean(Prefs.LIVE_MERGE_SOURCES, nextEnabled).apply();
        a.toast(nextEnabled ? "已开启跨源同名频道智能聚合" : "已关闭跨源同名频道智能聚合");
        sources = LiveController.sourcesFor(a);
        firstCatalog = false;
        if (sources.isEmpty()) {
            activeSourceIdx = 0;
            updateHeaderStatus();
            return;
        }
        if (!wasOnMergedVirtual && !prevKey.isEmpty()) {
            for (int i = 0; i < sources.size(); i++) {
                if (prevKey.equals(sources.get(i).selectionKey())) {
                    activeSourceIdx = i;
                    updateHeaderStatus();
                    return;
                }
            }
        }
        activeSourceIdx = 0;
        positions.clear();
        beforeSearchGroup = "";
        pendingReturnFocus = null;
        searchQuery = "";
        activeGroupIdx = 0;
        activeGroupName = "";
        rawCatalog = null;
        pendingFocusChannelKey = "";
        pendingFocusRawKeys = Collections.emptyList();
        loadActiveSource(false);
    }

    private void openQrImport() {
        SourceController.showLiveImportDialog(a);
        AppDialog dialog = a.appDialog;
        if (dialog == null || dialog.getWindow() == null) return;
        View qr = dialog.getWindow().getDecorView().findViewWithTag(TvQrInputHelper.TAG_QR_BUTTON);
        if (qr != null)
            qr.post(
                    () -> {
                        if (dialog.isShowing()) qr.performClick();
                    });
    }

    private void onSearchActionClicked() {
        if (!searchQuery.isEmpty()) {
            applyQuery("");
            return;
        }
        editSearch();
    }

    private void editSearch() {
        cancelAutoPlayIntent();
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(searchQuery);
        input.setSelection(searchQuery.length());
        input.setHint("频道名或当前节目");
        input.setTextColor(TvLiveStyle.TEXT);
        input.setHintTextColor(TvLiveStyle.FAINT);
        input.setTextSize(TvLiveStyle.T_SUB);
        input.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        input.setBackground(TvLiveStyle.badge(a, TvLiveStyle.RAIL));
        new AppDialog.Builder(a)
                .live()
                .setTitle("搜索直播频道")
                .setView(TvQrInputHelper.wrap(a, input, "搜索直播频道"))
                .setPositiveButton(
                        "搜索", (d, which) -> applyQuery(input.getText().toString().trim()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void applyQuery(String query) {
        if (searchQuery.isEmpty() && !query.isEmpty()) beforeSearchGroup = activeGroupName;
        searchQuery = query;
        activeGroupIdx = 0;
        activeGroupName = query.isEmpty() ? beforeSearchGroup : "";
        resetReorder();
        pendingFocusChannelKey = "";
        rebuildDisplay(true);
    }

    private final class GuideShell extends LinearLayout {
        GuideShell() {
            super(a);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (!reordering && numberInput != null && numberInput.handle(session, event))
                return true;
            int key = event.getKeyCode();
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && channels != null && channels.hasFocus()) {
                if (reordering) return true;
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    menuRelease.reset();
                    rail.focusActive();
                }
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && rail != null && rail.hasGroupFocus()) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    int index = rail.focusedGroupIndex();
                    selectGroup(index >= displayGroups.size() ? activeGroupIdx : index, true);
                }
                return true;
            }
            if (key == KeyEvent.KEYCODE_BACK && reordering) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled())
                    finishReorder(reorderChannelKey);
                return true;
            }
            if (key == KeyEvent.KEYCODE_BACK
                    && (watch.hasFocus() || favorite.hasFocus() || programme.hasFocus())) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled())
                    focusInspectedChannel();
                return true;
            }
            if (key == KeyEvent.KEYCODE_BACK && !searchQuery.isEmpty()) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) applyQuery("");
                return true;
            }
            if (key == KeyEvent.KEYCODE_GUIDE || key == KeyEvent.KEYCODE_INFO) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled())
                    showProgramme(currentInspectorTarget());
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelAutoPlayIntent();
            boolean leavingLive = a.current == null || (!a.current.player && !a.current.liveScreen);
            if (leavingLive) {
                a.playbackResolveSerial++;
                PlaybackController.stopWeb(a);
                a.clearLiveAutoPlayRecovery();
                if (a.liveSession == session) a.liveSession = null;
                if (a.restoredLiveLine == session) a.restoredLiveLine = null;
                if (a.pendingLiveAttempt != null && a.pendingLiveAttempt.liveSession == session) {
                    a.pendingLiveAttempt = null;
                }
                a.preparedLiveDrawer = null;
            }
            a.ui.removeCallbacks(bindInspector);
            if (adapter != null) {
                boolean flushedOrder = adapter.flushOrder();
                adapter.cancelPending();
                if (!leavingLive && session != null && (flushedOrder || changedOrder)) {
                    changedOrder = false;
                    LivePreferences.refreshSession(a, session);
                }
            }
            if (inspector != null) inspector.releaseLogo();
            menuRelease.reset();
            super.onDetachedFromWindow();
        }
    }
}
