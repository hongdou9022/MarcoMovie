package com.cloud.movie;

import java.util.*;
import android.content.SharedPreferences;

final class MobileGroupSeparation {
    private static final java.util.concurrent.ExecutorService STORAGE =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static String source(MobileSearchPage.Hit h) {
        return h.site.key.length() + ":" + h.site.key + h.video.id;
    }

    private static String ownerOf(MainActivity a) {
        if (a.privateMode) return "";
        try {
            return CloudTvSession.get(a).owner();
        } catch (Exception noAccount) {
            return "";
        }
    }

    private static String pair(String x, String y) {
        String a = x.compareTo(y) <= 0 ? x : y, b = a.equals(x) ? y : x;
        return LibraryWire.label(a.length() + ":" + a + b);
    }

    static List<List<MobileSearchPage.Hit>> partition(
            MainActivity a, List<MobileSearchPage.Hit> in) {
        List<List<MobileSearchPage.Hit>> out = new ArrayList<>();
        String owner = ownerOf(a);
        if (a.privateMode || owner == null || !owner.matches("[a-f0-9]{64}")) {
            out.add(in);
            return out;
        }
        SharedPreferences p = a.getSharedPreferences(Prefs.FILE, 0);
        for (MobileSearchPage.Hit item : in) {
            List<MobileSearchPage.Hit> dest = null;
            for (List<MobileSearchPage.Hit> tried : out) {
                boolean veto = false;
                for (MobileSearchPage.Hit other : tried) {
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

    static void choose(MainActivity a, List<MobileSearchPage.Hit> hits, Runnable redraw) {
        String owner = ownerOf(a);
        long gen = CloudTvSession.get(a).generation();
        if (a.privateMode || owner == null || !owner.matches("[a-f0-9]{64}")) return;
        String[] labels = new String[hits.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = hits.get(i).site.name + " · " + hits.get(i).video.title;
        new MobileWebsiteDialog(a)
                .setTitle("哪个来源不是同一部？")
                .setItems(
                        labels,
                        (d, i) -> {
                            if (a.privateMode
                                    || !owner.equals(ownerOf(a))
                                    || gen != CloudTvSession.get(a).generation()) return;
                            String id = source(hits.get(i));
                            List<String> keys = new ArrayList<>();
                            for (MobileSearchPage.Hit other : hits)
                                if (!id.equals(source(other)))
                                    keys.add(
                                            "search.exclude."
                                                    + owner
                                                    + "."
                                                    + pair(id, source(other)));
                            STORAGE.execute(
                                    () -> {
                                        if (a.privateMode
                                                || !owner.equals(ownerOf(a))
                                                || gen != CloudTvSession.get(a).generation())
                                            return;
                                        SharedPreferences.Editor e =
                                                a.getSharedPreferences(Prefs.FILE, 0).edit();
                                        for (String key : keys) e.putBoolean(key, true);
                                        boolean saved = WorkerPreferences.persist(e);
                                        a.runOnUiThread(
                                                () -> {
                                                    if (a.isFinishing()
                                                            || a.isDestroyed()
                                                            || a.privateMode
                                                            || !owner.equals(ownerOf(a))
                                                            || gen
                                                                    != CloudTvSession.get(a)
                                                                            .generation()) return;
                                                    if (saved) {
                                                        if (redraw != null) redraw.run();
                                                    } else a.toast("无法保存来源分组，请重试");
                                                });
                                    });
                        })
                .setNegativeButton("取消", null)
                .show();
    }
}
