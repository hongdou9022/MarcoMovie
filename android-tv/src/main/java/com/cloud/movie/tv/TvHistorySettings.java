package com.cloud.movie.tv;

import java.util.ArrayList;
import java.util.List;

/** TV remote-accessible history menu. The history page owns local record removal. */
final class TvHistorySettings {
    private TvHistorySettings() {}

    static void show(MainActivity a) {
        open(a, true);
    }

    static void manage(MainActivity a) {
        open(a, false);
    }

    private static void open(MainActivity a, boolean includeLocal) {
        if (a.isFinishing() || a.isDestroyed()) return;
        if (a.privateMode) {
            a.open(new MainActivity.Screen(a::historyPage), true);
            return;
        }
        final long epoch = CloudTvTvStation.of(a).generation();
        List<String> names = new ArrayList<>();
        List<Runnable> choices = new ArrayList<>();
        if (includeLocal) {
            names.add("查看本机观看历史");
            choices.add(() -> a.open(new MainActivity.Screen(a::historyPage), true));
        }
        ViewingLibrary.addHistoryActions(
                a,
                a::refresh,
                names,
                choices,
                () -> {
                    if (!a.isFinishing()
                            && !a.isDestroyed()
                            && !a.privateMode
                            && epoch == CloudTvTvStation.of(a).generation())
                        display(a, includeLocal, epoch, names, choices);
                });
    }

    private static void display(
            MainActivity a,
            boolean includeLocal,
            long epoch,
            List<String> names,
            List<Runnable> choices) {
        if (choices.isEmpty()) return;
        if (includeLocal && choices.size() == 1) {
            choices.get(0).run();
            return;
        }
        new TvWebsiteDialog(a)
                .setTitle("观看历史")
                .setItems(
                        names.toArray(new String[0]),
                        (dialog, index) -> {
                            if (!a.isFinishing()
                                    && !a.isDestroyed()
                                    && !a.privateMode
                                    && epoch == CloudTvTvStation.of(a).generation())
                                choices.get(index).run();
                        })
                .show();
    }
}
