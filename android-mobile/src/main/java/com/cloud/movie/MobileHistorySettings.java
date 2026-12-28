package com.cloud.movie;

import java.util.ArrayList;
import java.util.List;

/** Shared record actions. History already displays the local list and its clear button. */
final class MobileHistorySettings {
    static final String CLEAR_NOTE =
            "清空当前观看历史，保留收藏和下载。开启观影同步时，当前账号的其他设备也会同步删除。" + "普通本地记录会在下次局域网同步时移除。";

    private MobileHistorySettings() {}

    static void show(MainActivity a, Runnable updated) {
        show(a, updated, true);
    }

    static void showFromLibrary(MainActivity a, Runnable updated) {
        show(a, updated, false);
    }

    private static void show(MainActivity a, Runnable updated, boolean includeLocalActions) {
        if (a.privateMode || a.isFinishing() || a.isDestroyed() || !a.foreground) return;
        Origin origin = new Origin(a);
        Runnable refreshed =
                () -> {
                    if (origin.current(a) && updated != null) updated.run();
                };
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (includeLocalActions) {
            labels.add("查看本机观看历史");
            actions.add(
                    () -> {
                        MobileRootShell.librarySubTab = 0;
                        MobileRootShell.openTab(a, MobileRootShell.TAB_LIBRARY);
                    });
        }
        int localCount = labels.size();
        ViewingLibrary.addHistoryActions(
                a,
                refreshed,
                labels,
                actions,
                () -> {
                    if (!origin.current(a)) return;
                    if (labels.size() == localCount) {
                        labels.add("登录账号以同步观看记录");
                        actions.add(() -> MobileAccountPage.open(a));
                    }
                    if (includeLocalActions) {
                        labels.add("清空观看历史");
                        actions.add(
                                () ->
                                        MobileBottomSheet.showConfirm(
                                                a,
                                                "清空观看历史？",
                                                CLEAR_NOTE,
                                                "清空全部",
                                                true,
                                                () -> {
                                                    if (origin.current(a))
                                                        CloudSyncDialog.clearHistoryWithTombstone(
                                                                a, refreshed);
                                                }));
                    }
                    new MobileWebsiteDialog(a)
                            .setTitle("同步")
                            .setItems(
                                    labels.toArray(new String[0]),
                                    (dialog, which) -> {
                                        if (origin.current(a)) actions.get(which).run();
                                    })
                            .show();
                });
    }

    /** A tab switch can reuse the same Activity Screen; only refresh the page that opened us. */
    private static final class Origin {
        final Object screen, root;
        final MobileRootShell shell;
        final long generation;
        final int tab, librarySub, settingsSub;

        Origin(MainActivity a) {
            screen = a.current;
            root = a.root;
            shell = a.mobileShell;
            generation = CloudTvSession.get(a).generation();
            tab = MobileRootShell.activeTab;
            librarySub = MobileRootShell.librarySubTab;
            settingsSub = MobileRootShell.settingsSubPage;
        }

        boolean current(MainActivity a) {
            return !a.privateMode
                    && !a.isFinishing()
                    && !a.isDestroyed()
                    && a.foreground
                    && CloudTvSession.get(a).generation() == generation
                    && a.current == screen
                    && a.root == root
                    && a.mobileShell == shell
                    && MobileRootShell.activeTab == tab
                    && (tab != MobileRootShell.TAB_LIBRARY
                            || MobileRootShell.librarySubTab == librarySub)
                    && (tab != MobileRootShell.TAB_SETTINGS
                            || MobileRootShell.settingsSubPage == settingsSub);
        }
    }
}
