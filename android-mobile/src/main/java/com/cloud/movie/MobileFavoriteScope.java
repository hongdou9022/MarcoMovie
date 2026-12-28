package com.cloud.movie;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/** A website card may cover several seasons. Favorite the selected media, never the first source row. */
final class MobileFavoriteScope {
    private final MainActivity a;
    private final CloudTvSession account;
    private final Object screen;
    private final int page, wire;
    private final SharedPreferences prefs;
    private final String owner, prefix, setting, library;
    private final long generation, cursor;
    private final SharedPreferences raw;

    private File file() {
        return new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
    }

    private MobileFavoriteScope(MainActivity a) throws Exception {
        this.a = a;
        screen = a.current;
        page = a.generation;
        prefs = a.prefs;
        account = CloudTvSession.get(a);
        generation = account.generation();
        owner = account.owner();
        if (!owner.matches("[a-f0-9]{64}")) throw new IllegalStateException();
        prefix = "ct@" + owner + "@ct_";
        setting = "library." + owner + ".";
        library = prefix + "library-only";
        raw = a.getSharedPreferences(Prefs.FILE, 0);
        cursor = raw.getLong(setting + "cursor", 0);
        wire = raw.getInt(setting + "wire", 1);
    }

    private boolean visible() {
        return a.current == screen
                && a.generation == page
                && a.prefs == prefs
                && !a.privateMode
                && !a.isFinishing()
                && !a.isDestroyed()
                && generation == account.generation();
    }

    boolean current() {
        return visible() && sameRevision();
    }

    boolean sameRevision() {
        try {
            account.assertGeneration(generation);
            return wire == raw.getInt(setting + "wire", 1)
                    && (wire != 2 || cursor == raw.getLong(setting + "cursor", 0));
        } catch (Exception changed) {
            return false;
        }
    }

    private boolean active(JSONObject source) {
        String id = source.optString("sourceId");
        return !id.isEmpty()
                && "active".equals(source.optString("status", "active"))
                && !raw.getBoolean(setting + "excluded." + id, false)
                && !raw.contains(setting + "edit.sourceChoice." + id);
    }

    static final class Choices {
        final Map<String, JSONObject> media = new LinkedHashMap<>();
        final Map<String, JSONObject> sources = new LinkedHashMap<>();
        boolean scoped;

        void include(JSONObject owner, JSONObject binding, JSONObject sibling, boolean usable) {
            JSONObject scope = sibling.optJSONObject("scope");
            if (scope != null && !"whole".equals(scope.optString("kind"))) scoped = true;
            String id = owner.optString("mediaId");
            if (!usable || id.isEmpty() || !id.equals(binding.optString("mediaId"))) return;
            if (!media.containsKey(id)) {
                media.put(id, owner);
                sources.put(id, binding);
            }
        }

        boolean selected(String raw, String library) {
            for (String id : media.keySet()) if (Favorites.contains(raw, library, id)) return true;
            return false;
        }
    }

    private Choices choices(String line, String vod) throws Exception {
        Choices choices = new Choices();
        String ref = line + "\n" + vod + "\n";
        // A whole binding on another site still opens the same split-media favorite.
        String sql =
                "SELECT m.value,d.value,b.value FROM entity d JOIN entity m ON m.kind='media' AND m.k=d.media "
                        + "JOIN entity b ON b.kind='source' AND b.media=d.media "
                        + "WHERE d.kind='source' AND d.ref>=? AND d.ref<? ORDER BY d.rev DESC,d.k";
        try (SQLiteDatabase db =
                        SQLiteDatabase.openDatabase(
                                file().getPath(), null, SQLiteDatabase.OPEN_READONLY);
                Cursor c = db.rawQuery(sql, new String[] {ref, ref + "\uffff"})) {
            while (c.moveToNext()) {
                JSONObject src = new JSONObject(c.getString(1));
                choices.include(
                        new JSONObject(c.getString(0)),
                        src,
                        new JSONObject(c.getString(2)),
                        active(src));
            }
        }
        return choices;
    }

    interface Ordinary {
        void run(MobileFavoriteScope scope, MobileScopedLibrary.FavoriteGuard bound);
    }

    static void route(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Ordinary ordinary,
            CloudSyncDialog.BooleanCallback done) {
        route(a, site, video, () -> true, ordinary, done);
    }

    /** Null ordinary means paint the heart only. Retain the v2 watermark across the queued write. */
    static void route(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            MobileScopedLibrary.FavoriteGuard bound,
            Ordinary ordinary,
            CloudSyncDialog.BooleanCallback done) {
        if (a.privateMode
                || site == null
                || site.key == null
                || !site.key.startsWith("ct@")
                || video == null) {
            if (ordinary != null) ordinary.run(null, bound);
            return;
        }
        try {
            MobileFavoriteScope scope = new MobileFavoriteScope(a);
            if (!site.key.startsWith(scope.prefix) || !CloudTvManagedSites.managed(a, site))
                throw new IllegalStateException();
            if (scope.wire != 2) {
                if (ordinary != null) ordinary.run(scope, bound);
                return;
            }
            String key = site.key, line = key.substring(scope.prefix.length()), vod = video.id;
            if (!LibraryWire.safe(line, 128) || !LibraryWire.safe(vod, 256))
                throw new IllegalStateException();
            WatchHistory.STORAGE_EXECUTOR.execute(
                    () -> {
                        try {
                            Choices choices = scope.choices(line, vod);
                            String shown =
                                    choices.scoped
                                            ? scope.prefs.getString(Prefs.FAVORITES, "[]")
                                            : "";
                            boolean selected =
                                    choices.scoped && choices.selected(shown, scope.library);
                            a.runOnUiThread(
                                    () -> {
                                        if (!scope.visible()
                                                || !bound.current()
                                                || !key.equals(site.key)
                                                || !vod.equals(video.id)) return;
                                        if (!scope.current()
                                                || !CloudTvManagedSites.managed(a, site)) {
                                            if (ordinary != null) a.toast("观影资料已更新，请重新选择");
                                            return;
                                        }
                                        if (!choices.scoped) {
                                            if (ordinary != null) ordinary.run(scope, bound);
                                            return;
                                        }
                                        if (ordinary == null) done.onResult(selected);
                                        else scope.pick(site, video, choices, shown, bound, done);
                                    });
                        } catch (Exception unavailable) {
                            if (ordinary != null)
                                a.runOnUiThread(
                                        () -> {
                                            if (scope.visible()
                                                    && bound.current()
                                                    && key.equals(site.key)
                                                    && vod.equals(video.id)) a.toast("请同步后重新选择收藏");
                                        });
                        }
                    });
        } catch (Exception changed) {
            if (ordinary != null) a.toast("请确认当前账号和来源");
        }
    }

    private void pick(
            Cms.Site site,
            Cms.Video video,
            Choices choices,
            String shown,
            MobileScopedLibrary.FavoriteGuard bound,
            CloudSyncDialog.BooleanCallback done) {
        if (choices.media.isEmpty()) {
            a.toast("暂无可用的绑定，请先核实来源");
            return;
        }
        String key = site.key, vod = video.id;
        List<JSONObject> options = new ArrayList<>(choices.media.values());
        String[] labels = new String[options.size()];
        for (int i = 0; i < options.size(); i++) {
            JSONObject media = options.get(i);
            String id = media.optString("mediaId");
            labels[i] =
                    (Favorites.contains(shown, library, id) ? "取消收藏" : "收藏")
                            + " · "
                            + media.optString("title")
                            + (media.isNull("year") ? "" : " (" + media.optInt("year") + ")")
                            + (media.isNull("season")
                                    ? ""
                                    : " · 第 " + media.optInt("season") + " 季")
                            + " · "
                            + MobileSourceRules.scopeLabel(choices.sources.get(id))
                            + " · "
                            + id.substring(0, Math.min(8, id.length()));
        }
        new MobileWebsiteDialog(a)
                .setTitle("选择要收藏或取消的影片")
                .setItems(
                        labels,
                        (dialog, i) -> {
                            if (!visible() || !bound.current()) return;
                            JSONObject media = options.get(i);
                            Cms.Video target = new Cms.Video();
                            target.id = media.optString("mediaId");
                            target.title = media.optString("title");
                            target.poster = video.poster;
                            target.year = media.isNull("year") ? "" : media.optString("year");
                            JSONObject ids = media.optJSONObject("externalIds");
                            if (ids != null) target.doubanId = ids.optString("douban");
                            boolean before = Favorites.contains(shown, library, target.id);
                            MobileScopedLibrary.FavoriteGuard eligible =
                                    () ->
                                            current()
                                                    && key.equals(site.key)
                                                    && vod.equals(video.id)
                                                    && CloudTvManagedSites.managed(a, site)
                                                    && active(choices.sources.get(target.id));
                            WatchHistory.STORAGE_EXECUTOR.execute(
                                    () -> {
                                        final boolean selected;
                                        try {
                                            synchronized (MobileScopedLibrary.writeLock(raw)) {
                                                if (!eligible.current()
                                                        || before
                                                                != Favorites.contains(
                                                                        prefs.getString(
                                                                                Prefs.FAVORITES,
                                                                                "[]"),
                                                                        library,
                                                                        target.id)) {
                                                    a.runOnUiThread(
                                                            () -> {
                                                                if (visible() && bound.current())
                                                                    a.toast("收藏或来源已变化，请重新选择");
                                                            });
                                                    return;
                                                }
                                                CloudSyncDialog.toggleFavoriteWithTombstoneSync(
                                                        prefs,
                                                        false,
                                                        library,
                                                        target,
                                                        System.currentTimeMillis(),
                                                        eligible);
                                                selected =
                                                        choices.selected(
                                                                prefs.getString(
                                                                        Prefs.FAVORITES, "[]"),
                                                                library);
                                            }
                                        } catch (Exception failed) {
                                            String message =
                                                    failed instanceof CloudSyncDialog.FavoriteFull
                                                            ? "收藏已满，请先取消部分收藏"
                                                            : "收藏未能保存，请稍后重试";
                                            a.runOnUiThread(
                                                    () -> {
                                                        if (visible() && bound.current())
                                                            a.toast(message);
                                                    });
                                            return;
                                        }
                                        a.runOnUiThread(
                                                () -> {
                                                    if (!bound.current() || !eligible.current())
                                                        return;
                                                    done.onResult(selected);
                                                    a.toast(
                                                            (before ? "已取消收藏 · " : "已收藏 · ")
                                                                    + target.title);
                                                });
                                    });
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static boolean recover(MainActivity a, Favorites.Entry favorite, Runnable unavailable) {
        if (a.privateMode || !favorite.site.endsWith("@ct_library-only")) return false;
        try {
            MobileFavoriteScope scope = new MobileFavoriteScope(a);
            if (!scope.library.equals(favorite.site) || scope.wire != 2) return false;
            WatchHistory.STORAGE_EXECUTOR.execute(
                    () -> {
                        List<JSONObject> sources = new ArrayList<>();
                        try (SQLiteDatabase db =
                                        SQLiteDatabase.openDatabase(
                                                scope.file().getPath(),
                                                null,
                                                SQLiteDatabase.OPEN_READONLY);
                                Cursor rows =
                                        db.rawQuery(
                                                "SELECT value FROM entity WHERE kind='source' AND media=? ORDER BY rev DESC,k",
                                                new String[] {favorite.id})) {
                            while (rows.moveToNext()) {
                                JSONObject src = new JSONObject(rows.getString(0));
                                if (scope.active(src)
                                        && favorite.id.equals(src.optString("mediaId")))
                                    sources.add(src);
                            }
                        } catch (Exception invalid) {
                            sources.clear();
                        }
                        a.runOnUiThread(() -> scope.open(favorite, sources, unavailable));
                    });
            return true;
        } catch (Exception changed) {
            return false;
        }
    }

    private Cms.Site available(JSONObject source) {
        if (a.config == null
                || a.config.sites == null
                || !active(source)
                || !LibraryWire.safe(source.optString("vodId"), 256)) return null;
        String key = prefix + source.optString("lineId");
        for (Cms.Site site : a.config.sites)
            if (site != null
                    && key.equals(site.key)
                    && CloudTvManagedSites.managed(a, site)
                    && a.available(site)) return site;
        return null;
    }

    private void open(Favorites.Entry favorite, List<JSONObject> sources, Runnable unavailable) {
        if (!current()) return;
        List<JSONObject> options = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (JSONObject src : sources) {
            Cms.Site site = available(src);
            if (site == null) continue;
            options.add(src);
            labels.add(
                    site.name
                            + " · "
                            + src.optString("editionId", "main")
                            + " · "
                            + MobileSourceRules.scopeLabel(src));
        }
        if (options.isEmpty()) {
            unavailable.run();
            return;
        }
        if (options.size() == 1) {
            detail(favorite, options.get(0));
            return;
        }
        new MobileWebsiteDialog(a)
                .setTitle("选择已绑定来源 · " + favorite.title)
                .setItems(labels.toArray(new String[0]), (d, i) -> detail(favorite, options.get(i)))
                .show();
    }

    private void detail(Favorites.Entry favorite, JSONObject source) {
        Cms.Site site = current() ? available(source) : null;
        if (site == null) {
            a.toast("来源已变化，请重新选择");
            return;
        }
        Cms.Video listing = favorite.video();
        listing.id = source.optString("vodId");
        a.openListing(site, listing);
    }
}
