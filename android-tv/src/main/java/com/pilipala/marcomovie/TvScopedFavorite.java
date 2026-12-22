package com.pilipala.marcomovie;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/** One favorite per library media, even when several seasons share the same station video. */
final class TvScopedFavorite {
    interface Changed { void refresh(boolean selected); }
    interface Guard { void check() throws Exception; }

    private final MainActivity a;
    private final String owner, prefix, library, setting;
    private final File path;
    private final Guard guard;
    private final SharedPreferences raw;

    TvScopedFavorite(MainActivity a, String owner, Guard guard) {
        this.a = a;
        this.owner = owner;
        this.guard = guard;
        prefix = "ct@" + owner + "@ct_";
        library = prefix + "library-only";
        setting = "library." + owner + ".";
        path = new File(a.getNoBackupFilesDir(), "library-" + owner + ".db");
        raw = a.getSharedPreferences(Prefs.FILE, 0);
    }

    private static final class Member {
        final JSONObject source, media;
        final String id;
        final long rev, mediaRev;

        Member(Cursor c) throws Exception {
            source = new JSONObject(c.getString(0));
            rev = c.getLong(1);
            media = new JSONObject(c.getString(2));
            mediaRev = c.getLong(3);
            id = media.getString("mediaId");
        }

        boolean same(Member shown) {
            return rev == shown.rev && mediaRev == shown.mediaRev && id.equals(shown.id)
                    && source.optString("sourceId").equals(shown.source.optString("sourceId"));
        }
    }

    private boolean active(JSONObject src) {
        return "active".equals(src.optString("status", "active"))
                && !raw.getBoolean(setting+"excluded."+src.optString("sourceId"), false);
    }

    private static final String JOIN = "SELECT s.value,s.rev,m.value,m.rev FROM entity s "+
            "JOIN entity m ON m.kind='media' AND m.k=s.media WHERE s.kind='source' AND ";

    // A second, whole source for a split season must address the same favorite as the split source.
    private List<Member> members(Cms.Site site, String vod) throws Exception {
        guard.check();
        if (!CloudTvManagedSites.managed(a, site)) throw new IOException();
        if (!path.isFile()) return null;
        String key = LibraryWire.line(site.key, owner) + "\n" + vod + "\n";
        Map<String,Member> active = new LinkedHashMap<>();
        boolean scoped = false;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor c = db.rawQuery(JOIN+"s.ref>=? AND s.ref<? ORDER BY s.k", new String[]{key, key+"\uffff"})) {
            while (c.moveToNext()) {
                Member member = new Member(c);
                if (active(member.source)) active.put(member.id, member);
                if (scoped) continue;
                try (Cursor others = db.rawQuery("SELECT value FROM entity WHERE kind='source' AND media=?",
                        new String[]{member.id})) {
                    while (others.moveToNext()) {
                        JSONObject scope = new JSONObject(others.getString(0)).optJSONObject("scope");
                        if (scope != null && !"whole".equals(scope.optString("kind"))) { scoped = true; break; }
                    }
                }
            }
        }
        guard.check();
        return scoped ? new ArrayList<>(active.values()) : null;
    }

    static boolean selected(MainActivity a, Cms.Site site, String id) {
        String favorites = a.prefs.getString(Prefs.FAVORITES, "[]");
        if (site == null) return false;
        if (Favorites.contains(favorites, site.key, id)) return true;
        if (!favorites.contains("@ct_library-only")) return false;
        try {
            TvScopedFavorite scope = ViewingLibrary.favoriteScope(a, site.key);
            if (scope == null) return false;
            List<Member> targets = scope.members(site, id);
            if (targets != null) for (Member target : targets) {
                if (Favorites.contains(favorites, scope.library, target.id)) return true;
            }
        } catch (Exception unavailable) { /* no confirmed owner */ }
        return false;
    }

    boolean choose(Cms.Site site, Cms.Video video, Changed changed) throws Exception {
        List<Member> targets = members(site, video.id);
        if (targets == null) return false;
        if (targets.isEmpty()) { a.toast("此来源待核实，暂不更改收藏"); return true; }
        String current = a.prefs.getString(Prefs.FAVORITES, "[]");
        String[] labels = new String[targets.size()];
        boolean[] selected = new boolean[labels.length];
        for (int i = 0; i < labels.length; i++) {
            Member target = targets.get(i);
            selected[i] = Favorites.contains(current, library, target.id);
            labels[i] = (selected[i] ? "取消收藏 · " : "加入收藏 · ")
                    + TvSourceEditor.sourceName(target.source, target.media);
        }
        Object screen = a.current;
        new TvWebsiteDialog(a).setTitle("选择收藏的影片 · 各版本共用").setItems(labels, (d, i) -> {
            try {
                if (screen != a.current || a.isFinishing() || a.isDestroyed()) return;
                Member shown = targets.get(i);
                List<Member> latest = members(site, video.id);
                if (latest != null) for (Member m : latest) {
                    if (!m.same(shown)) continue;
                    Cms.Video entry = new Cms.Video();
                    entry.id = m.id;
                    entry.title = m.media.getString("title");
                    entry.poster = video.poster == null ? "" : video.poster;
                    entry.year = m.media.isNull("year") ? "" : m.media.optString("year");
                    JSONObject ids = m.media.optJSONObject("externalIds");
                    entry.doubanId = ids == null ? "" : ids.optString("douban");
                    synchronized (raw) {
                        guard.check();
                        String now = a.prefs.getString(Prefs.FAVORITES, "[]");
                        if (Favorites.contains(now, library, m.id) != selected[i]) throw new IOException();
                        if (!selected[i] && Favorites.read(now).size() >= Favorites.LIMIT) {
                            a.toast("收藏已满，请先取消部分收藏"); return;
                        }
                        a.prefs.edit().putString(Prefs.FAVORITES, Favorites.toggle(now, library, entry)).apply();
                    }
                    CloudSyncDialog.onFavoriteToggled(a, library, m.id, !selected[i]);
                    changed.refresh(selected(a, site, video.id));
                    return;
                }
                throw new IOException();
            } catch (Exception stale) { a.toast("收藏或来源已变化，请重新选择"); }
        }).show();
        return true;
    }

    private Cms.Site available(JSONObject src) {
        if (!active(src) || a.config == null || a.config.sites == null) return null;
        for (Cms.Site site : a.config.sites) {
            if (site != null && (prefix+src.optString("lineId")).equals(site.key)
                    && CloudTvManagedSites.managed(a, site) && a.available(site)) return site;
        }
        return null;
    }

    private List<Member> routes(String id) throws Exception {
        guard.check();
        List<Member> result = new ArrayList<>();
        if (path.isFile()) {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                 Cursor c = db.rawQuery(JOIN+"s.media=? ORDER BY s.k", new String[]{id})) {
                while (c.moveToNext()) {
                    Member row = new Member(c);
                    if (available(row.source) != null) result.add(row);
                }
            }
        }
        guard.check();
        return result;
    }

    private void open(Favorites.Entry favorite, Member member) throws Exception {
        guard.check();
        Cms.Site site = available(member.source);
        if (site == null) throw new IOException();
        Cms.Video listing = favorite.video();
        listing.id = member.source.getString("vodId");
        a.openListing(site, listing);
    }

    boolean recover(Favorites.Entry favorite) throws Exception {
        if (!library.equals(favorite.site)) return false;
        List<Member> options = routes(favorite.id);
        if (options.isEmpty()) return false;
        if (options.size() == 1) { open(favorite, options.get(0)); return true; }
        String[] labels = new String[options.size()];
        for (int i = 0; i < labels.length; i++) {
            Member option = options.get(i);
            labels[i] = TvSourceEditor.sourceName(option.source, option.media);
        }
        new TvWebsiteDialog(a).setTitle("选择已核实的来源").setItems(labels, (d,i) -> {
            try {
                for (Member item : routes(favorite.id)) {
                    if (item.same(options.get(i))) { open(favorite, item); return; }
                }
                throw new IOException();
            } catch (Exception stale) { a.toast("来源已变化，请重新选择"); }
        }).show();
        return true;
    }
}
