package com.cloud.movie.tv;

import java.util.*;
import android.content.SharedPreferences;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class TvGroupChoice {
    private static final ExecutorService disk =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "tv-group-choices"));

    private static String source(TvSearchMatcher.Hit h) {
        return h.hitId().stableKey();
    }

    private static String ownerOf(MainActivity a) {
        if (a.privateMode) return "";
        try {
            return CloudTvTvStation.of(a).accountScope();
        } catch (Exception noAccount) {
            return "";
        }
    }

    private static String pair(String x, String y) {
        String a = x.compareTo(y) <= 0 ? x : y, b = a.equals(x) ? y : x;
        return LibraryWire.label(a.length() + ":" + a + b);
    }

    static List<List<TvSearchMatcher.Hit>> partition(MainActivity a, List<TvSearchMatcher.Hit> in) {
        List<List<TvSearchMatcher.Hit>> out = new ArrayList<>();
        String owner = ownerOf(a);
        if (a.privateMode || owner == null || !owner.matches("[a-f0-9]{64}")) {
            out.add(in);
            return out;
        }
        SharedPreferences p = a.getSharedPreferences(Prefs.FILE, 0);
        for (TvSearchMatcher.Hit item : in) {
            List<TvSearchMatcher.Hit> dest = null;
            for (List<TvSearchMatcher.Hit> tried : out) {
                boolean veto = false;
                for (TvSearchMatcher.Hit other : tried) {
                    if (p.getBoolean(
                            "search.exclude." + owner + "." + pair(source(item), source(other)),
                            false)) {
                        veto = true;
                        break;
                    }
                }
                if (!veto) {
                    dest = tried;
                    break;
                }
            }
            if (dest == null) {
                dest = new ArrayList<>();
                out.add(dest);
            }
            dest.add(item);
        }
        return out;
    }

    static void choose(MainActivity a, List<TvSearchMatcher.Hit> hits, Runnable redraw) {
        String owner = ownerOf(a);
        long gen = CloudTvTvStation.of(a).generation();
        if (a.privateMode || owner == null || !owner.matches("[a-f0-9]{64}")) return;
        String[] labels = new String[hits.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = hits.get(i).site.name + " · " + hits.get(i).video.title;
        new android.app.AlertDialog.Builder(a)
                .setTitle("哪个来源不是同一部？")
                .setItems(
                        labels,
                        (d, i) -> {
                            if (a.privateMode
                                    || !owner.equals(ownerOf(a))
                                    || gen != CloudTvTvStation.of(a).generation()) return;
                            String id = source(hits.get(i));
                            List<String> excluded = new ArrayList<>();
                            for (TvSearchMatcher.Hit other : hits)
                                if (!id.equals(source(other)))
                                    excluded.add(
                                            "search.exclude."
                                                    + owner
                                                    + "."
                                                    + pair(id, source(other)));
                            disk.execute(
                                    () -> {
                                        if (a.privateMode
                                                || !owner.equals(ownerOf(a))
                                                || gen != CloudTvTvStation.of(a).generation())
                                            return;
                                        SharedPreferences.Editor e =
                                                a.getSharedPreferences(Prefs.FILE, 0).edit();
                                        for (String key : excluded) e.putBoolean(key, true);
                                        boolean saved = WorkerPreferences.persist(e);
                                        a.runOnUiThread(
                                                () -> {
                                                    if (a.isFinishing()
                                                            || a.isDestroyed()
                                                            || a.privateMode
                                                            || !owner.equals(ownerOf(a))
                                                            || gen
                                                                    != CloudTvTvStation.of(a)
                                                                            .generation()) return;
                                                    if (saved) {
                                                        if (redraw != null) redraw.run();
                                                    } else a.toast("无法保存来源选择，请重试");
                                                });
                                    });
                        })
                .setNegativeButton("取消", null)
                .show();
    }
}
