package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.view.Gravity;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Shared live channel and group actions for the guide and playback drawer. */
final class TvLiveChannelActions {
    private TvLiveChannelActions() {}

    static boolean canReorder(LiveCatalog.Group group) {
        return group != null
                && group.name != null
                && !group.name.trim().isEmpty()
                && !LivePreferences.SEARCH_GROUP_NAME.equals(group.name)
                && !group.channels.isEmpty();
    }

    static boolean canHide(LiveCatalog.Group group) {
        return canReorder(group) && !LivePreferences.FAVORITES_GROUP_NAME.equals(group.name);
    }

    static boolean toggleFavorite(MainActivity a, LiveCatalog.Channel channel) {
        boolean favorite = LivePreferences.toggleFavorite(a, channel);
        a.toast(favorite ? "已收藏：" + channel.name : "已取消收藏：" + channel.name);
        return favorite;
    }

    static int reorder(MainActivity a, LiveCatalog.Group group, int position, String operation) {
        boolean mergedMode =
                a != null
                        && a.liveSession != null
                        && a.liveSession.catalog != null
                        && a.liveSession.catalog.mergedSingleSource;
        return reorder(a, group, position, operation, mergedMode);
    }

    static int reorder(
            MainActivity a,
            LiveCatalog.Group group,
            int position,
            String operation,
            boolean mergedMode) {
        if (!canReorder(group) || position < 0 || position >= group.channels.size())
            return position;
        return LivePreferences.reorderChannel(
                a, group.name, group.channels, position, operation, mergedMode);
    }

    static void showQrOrder(
            MainActivity a,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Group group,
            boolean playableOnly,
            Runnable onChanged) {
        if (!canReorder(group)) {
            a.toast("当前分组不支持扫码排台");
            return;
        }
        boolean mergedMode = catalog != null && catalog.mergedSingleSource;
        TvLiveOrderDialog.show(
                a,
                group.name,
                group.channels,
                TvLiveChannelDrawer.defaultGroupChannels(a, catalog, group.name, playableOnly),
                mergedMode,
                onChanged);
    }

    static void showMenu(
            MainActivity a,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Group group,
            ChannelVm row,
            int position,
            boolean reordering,
            boolean playableOnly,
            Runnable onChanged,
            Runnable toggleReorder,
            Runnable afterReset,
            Runnable chooseLines,
            Runnable hideGroup) {
        if (row == null) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add(row.favorite ? "取消收藏此频道" : "收藏此频道");
        actions.add(
                () -> {
                    toggleFavorite(a, row.channel);
                    onChanged.run();
                });
        if (row.lineCount > 1 && chooseLines != null) {
            labels.add("选择播放线路（共 " + row.lineCount + " 条）");
            actions.add(chooseLines);
        }
        if (canReorder(group)) {
            final boolean mergedMode = catalog != null && catalog.mergedSingleSource;
            labels.add(reordering ? "完成频道排台" : "调整频道顺序");
            actions.add(toggleReorder);
            labels.add("置顶此频道");
            actions.add(
                    () -> {
                        reorder(a, group, position, LivePreferences.ORDER_TOP, mergedMode);
                        onChanged.run();
                    });
            labels.add("置底此频道");
            actions.add(
                    () -> {
                        reorder(a, group, position, LivePreferences.ORDER_BOTTOM, mergedMode);
                        onChanged.run();
                    });
            labels.add("手机扫码排台");
            actions.add(() -> showQrOrder(a, catalog, group, playableOnly, onChanged));
            labels.add("恢复本组默认排序");
            actions.add(
                    () ->
                            new AppDialog.Builder(a)
                                    .live()
                                    .setTitle("恢复本组默认排序？")
                                    .setMessage("此分组的自定义排台将被替换。")
                                    .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton(
                                            "恢复默认",
                                            (d, which) -> {
                                                reorder(
                                                        a,
                                                        group,
                                                        position,
                                                        LivePreferences.ORDER_RESET,
                                                        mergedMode);
                                                a.toast("已恢复「" + group.name + "」默认排序");
                                                afterReset.run();
                                            })
                                    .show());
        }
        if (canHide(group) && hideGroup != null) {
            labels.add("隐藏分组「" + group.name + "」");
            actions.add(hideGroup);
        }
        new AppDialog.Builder(a)
                .live()
                .setTitle(row.name)
                .setItems(
                        labels.toArray(new String[0]),
                        (dialog, which) -> {
                            if (which >= 0 && which < actions.size()) actions.get(which).run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static void confirmHide(MainActivity a, LiveCatalog.Group group, Runnable onChanged) {
        if (!canHide(group)) return;
        new AppDialog.Builder(a)
                .live()
                .setTitle("隐藏分组「" + group.name + "」？")
                .setMessage("可以在分组管理中恢复显示。")
                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "隐藏分组",
                        (dialog, which) -> {
                            LivePreferences.toggleBlockedGroup(a, group.name);
                            a.toast("已隐藏分组：" + group.name);
                            onChanged.run();
                        })
                .show();
    }

    static void showGroupManager(MainActivity a, LiveCatalog.Catalog catalog, Runnable onChanged) {
        if (catalog == null || catalog.groups.isEmpty()) {
            a.toast("当前直播源暂无可管理的分组");
            return;
        }
        List<LiveCatalog.Group> groups = new ArrayList<>();
        for (LiveCatalog.Group group : catalog.groups) {
            if (canHide(group)) groups.add(group);
        }
        if (groups.isEmpty()) {
            a.toast("当前直播源暂无可管理的分组");
            return;
        }
        Set<String> hidden = LivePreferences.loadBlockedGroups(a);
        Set<String> draft = new LinkedHashSet<>(hidden);
        LinearLayout rows = a.vertical();
        // Only materialize one page, even if a playlist contains thousands of groups.
        final int pageSize = 12;
        final int[] page = {0};
        Runnable render =
                new Runnable() {
                    @Override
                    public void run() {
                        rows.removeAllViews();
                        int start = page[0] * pageSize;
                        int end = Math.min(start + pageSize, groups.size());
                        if (start > 0) {
                            rows.addView(
                                    new TvLivePill(
                                            a,
                                            "上一页",
                                            null,
                                            "live-groups-prev",
                                            () -> {
                                                page[0]--;
                                                run();
                                            }));
                        }
                        for (int i = start; i < end; i++) {
                            LiveCatalog.Group group = groups.get(i);
                            String key = group.name.trim();
                            TvLivePill choice =
                                    new TvLivePill(
                                            a, " ", null, "live-group-toggle-" + i, () -> {});
                            choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                            Runnable bind =
                                    () -> {
                                        boolean blocked = draft.contains(key);
                                        choice.label.setText(
                                                (blocked ? "隐藏" : "显示")
                                                        + "    "
                                                        + group.name
                                                        + "  ·  "
                                                        + group.channels.size()
                                                        + " 台");
                                        choice.setIdle(
                                                blocked
                                                        ? TvLiveStyle.ROW
                                                        : TvLiveStyle.ROW_SELECTED);
                                    };
                            bind.run();
                            choice.setOnClickListener(
                                    v -> {
                                        if (!draft.remove(key)) draft.add(key);
                                        bind.run();
                                    });
                            LinearLayout.LayoutParams lp =
                                    new LinearLayout.LayoutParams(
                                            -1, a.dp(TvLiveStyle.PILL_HEIGHT));
                            lp.topMargin = a.dp(4);
                            rows.addView(choice, lp);
                        }
                        if (end < groups.size()) {
                            rows.addView(
                                    new TvLivePill(
                                            a,
                                            "下一页",
                                            null,
                                            "live-groups-next",
                                            () -> {
                                                page[0]++;
                                                run();
                                            }));
                        }
                        if (rows.isAttachedToWindow())
                            rows.getChildAt(start > 0 ? 1 : 0).requestFocus();
                    }
                };
        render.run();
        AppDialog dialog =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("分组管理")
                        .setMessage("按确定切换显示或隐藏，保存后生效。")
                        .setView(rows)
                        .setNegativeButton("取消", null)
                        .setNeutralButton("全部显示", null)
                        .setPositiveButton(
                                "保存",
                                (d, which) -> {
                                    if (draft.equals(hidden)) return;
                                    Set<String> next =
                                            new LinkedHashSet<>(
                                                    LivePreferences.loadBlockedGroups(a));
                                    for (LiveCatalog.Group group : groups) {
                                        String key = group.name.trim();
                                        if (draft.contains(key) == hidden.contains(key)) continue;
                                        if (draft.contains(key)) next.add(key);
                                        else next.remove(key);
                                    }
                                    a.prefs
                                            .edit()
                                            .putString(
                                                    Prefs.LIVE_BLOCKED_GROUPS,
                                                    LivePreferences.serializeStringSet(next))
                                            .apply();
                                    onChanged.run();
                                })
                        .create();
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener(
                        v -> {
                            for (LiveCatalog.Group group : groups) draft.remove(group.name.trim());
                            render.run();
                        });
    }
}
