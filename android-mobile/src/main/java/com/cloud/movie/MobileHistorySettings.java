package com.cloud.movie;

import java.util.ArrayList;
import java.util.List;

/** Entry point shared by Settings and the history toolbar. */
final class MobileHistorySettings {
    private MobileHistorySettings() {}

    static void show(MainActivity a) {
        show(a, a::refresh);
    }

    static void show(MainActivity a, Runnable updated) {
        if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
        long generation = CloudTvSession.get(a).generation();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("查看本机观看历史");
        actions.add(() -> {
            MobileRootShell.librarySubTab = 0;
            MobileRootShell.openTab(a, MobileRootShell.TAB_LIBRARY);
        });
        ViewingLibrary.addHistoryActions(a, updated, labels, actions, () -> {
            if (current(a, generation)) display(a, updated, generation, labels, actions);
        });
    }

    private static void display(MainActivity a, Runnable updated, long generation,
            List<String> labels, List<Runnable> actions) {
        labels.add("清空本机观看记录");
        actions.add(() -> MobileBottomSheet.showConfirm(
                a, "清空本机观看记录？", "只清除本机历史，保留网站记录、收藏和下载。网站记录可能会再次显示。",
                "确认清空", true, () -> {
                    if (current(a, generation)) CloudSyncDialog.clearHistoryWithTombstone(a, updated);
                }));
        new MobileWebsiteDialog(a).setTitle("观看历史")
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (current(a, generation)) actions.get(which).run();
                }).show();
    }

    private static boolean current(MainActivity a, long generation) {
        return !a.privateMode && !a.isFinishing() && !a.isDestroyed()
                && CloudTvSession.get(a).generation() == generation;
    }
}
