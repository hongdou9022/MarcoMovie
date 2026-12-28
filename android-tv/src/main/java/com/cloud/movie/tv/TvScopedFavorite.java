package com.cloud.movie.tv;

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
    interface Changed {
        void refresh(boolean selected);

        default boolean latest() {
            return true;
        }

        default boolean canChoose() {
            return latest();
        }

        default void scoped(boolean selected, boolean any) {
            refresh(any);
        }

        default void enqueue(Runnable task) {
            ViewingLibrary.afterHistory(task);
        }
    }

    interface Guard {
        void check() throws Exception;
    }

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
            return rev == shown.rev
                    && mediaRev == shown.mediaRev
                    && id.equals(shown.id)
                    && source.optString("sourceId").equals(shown.source.optString("sourceId"));
        }
    }

    private boolean active(JSONObject src) {
        return "active".equals(src.optString("status", "active"))
                && !raw.getBoolean(setting + "excluded." + src.optString("sourceId"), false);
    }

    private static final String JOIN =
            "SELECT s.value,s.rev,m.value,m.rev FROM entity s "
                    + "JOIN entity m ON m.kind='media' AND m.k=s.media WHERE s.kind='source' AND ";

    // A second, whole source for a split season must address the same favorite as the split source.
    private List<Member> members(Cms.Site site, String vod) throws Exception {
        guard.check();
        if (!CloudTvManagedSites.managed(a, site)) throw new IOException();
        if (!path.isFile()) return null;
        String key = LibraryWire.line(site.key, owner) + "\n" + vod + "\n";
        Map<String, Member> active = new LinkedHashMap<>();
        boolean scoped = false, matched = false;
        try (SQLiteDatabase db =
                        SQLiteDatabase.openDatabase(
                                path.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                Cursor c =
                        db.rawQuery(
                                JOIN + "s.ref>=? AND s.ref<? ORDER BY s.k",
                                new String[] {key, key + "\uffff"})) {
            while (c.moveToNext()) {
                matched = true;
                Member member = new Member(c);
                if (active(member.source)) active.put(member.id, member);
                if (scoped) continue;
                try (Cursor others =
                        db.rawQuery(
                                "SELECT value FROM entity WHERE kind='source' AND media=?",
                                new String[] {member.id})) {
                    while (others.moveToNext()) {
                        JSONObject scope =
                                new JSONObject(others.getString(0)).optJSONObject("scope");
                        if (scope != null && !"whole".equals(scope.optString("kind"))) {
                            scoped = true;
                            break;
                        }
                    }
                }
            }
        }
        guard.check();
        // A disputed or excluded whole source must not fall back to a new station favorite.
        return scoped || (matched && active.isEmpty()) ? new ArrayList<>(active.values()) : null;
    }

    static boolean selected(MainActivity a, Cms.Site site, String id) {
        return site != null
                && Favorites.contains(a.prefs.getString(Prefs.FAVORITES, "[]"), site.key, id);
    }

    enum State {
        ADD,
        REMOVE,
        CHOOSE,
        MANAGE,
        UNAVAILABLE
    }

    // Run on the library worker. The menu and the chooser must agree even when no
    // season has been saved yet, or all the bindings have since been excluded.
    static State menuState(TvScopedFavorite scope, Cms.Site site, String id, String list)
            throws Exception {
        List<Member> targets = scope == null ? null : scope.members(site, id);
        if (targets == null)
            return Favorites.contains(list, site.key, id) ? State.REMOVE : State.ADD;
        if (targets.isEmpty()) return State.UNAVAILABLE;
        for (Favorites.Entry row : Favorites.read(list)) {
            if (!scope.library.equals(row.site)) continue;
            for (Member item : targets) if (item.id.equals(row.id)) return State.MANAGE;
        }
        return State.CHOOSE;
    }

    // One binding per button. A push may bind its prepared video twice before first paint.
    static final class Selection {
        private int serial;
        private Cms.Site boundSite;
        private String boundId;
        private volatile int binding, lastSaved;
        private int presses;
        private int queued;
        private volatile int completed;

        // A slow website request must not hold up the first local menu lookup.
        // Only queue behind the writer when this control still has an edit in flight.
        void readForMenu(Runnable read) {
            serial++; // A new menu supersedes any chooser not shown yet.
            if (completed == queued) ViewingLibrary.readFavorite(read);
            else ViewingLibrary.afterHistory(read);
        }

        // Each press toggles in order. A later failure must not hide the last saved state.
        final class Press implements Changed {
            private final int target = binding, number = ++presses, menu = serial;
            private final Changed paint;

            final State shown;

            Press(Changed paint, State shown) {
                this.paint = paint;
                this.shown = shown;
            }

            boolean bound() {
                return target == binding;
            }

            public boolean latest() {
                return number == presses;
            }

            public boolean canChoose() {
                return latest() && (shown == null || menu == serial) && paint.canChoose();
            }

            public void enqueue(Runnable task) {
                int ticket = ++queued;
                ViewingLibrary.afterHistory(
                        () -> {
                            try {
                                task.run();
                            } finally {
                                completed = ticket;
                            }
                        });
            }

            void saved() {
                lastSaved = number;
            }

            boolean latestSaved() {
                return number == lastSaved;
            }

            public void refresh(boolean selected) {
                paint.refresh(selected);
            }

            // The action reports the chosen season. A detail heart represents all seasons.
            public void scoped(boolean selected, boolean any) {
                refresh(shown == null ? any : selected);
            }
        }

        private Cms.Site pendingSite;
        private String pendingId, pendingList;

        void cancel() {
            serial++;
            pendingSite = null;
            pendingId = pendingList = null;
        }

        void bind(MainActivity a, Cms.Site site, String id, boolean direct, Changed changed) {
            if (site != boundSite || !java.util.Objects.equals(id, boundId)) {
                boundSite = site;
                boundId = id;
                binding++;
            }
            String list = a.prefs.getString(Prefs.FAVORITES, "[]");
            if (site != null
                    && site == pendingSite
                    && id != null
                    && id.equals(pendingId)
                    && list.equals(pendingList)) return;
            cancel();
            changed.refresh(direct);
            if (direct || site == null || id == null || !list.contains("@ct_library-only")) return;
            final TvScopedFavorite scope;
            try {
                scope = ViewingLibrary.favoriteScope(a, site.key);
            } catch (Exception stale) {
                return;
            }
            if (scope == null) return;
            pendingSite = site;
            pendingId = id;
            pendingList = list;
            int ticket = serial;
            Object screen = a.current;
            ViewingLibrary.readFavorite(
                    () -> {
                        boolean found = false;
                        try {
                            List<Member> items = scope.members(site, id);
                            if (items != null)
                                for (Member item : items) {
                                    if (Favorites.contains(list, scope.library, item.id)) {
                                        found = true;
                                        break;
                                    }
                                }
                        } catch (Exception stale) {
                            /* keep the direct result */
                        }
                        boolean value = found;
                        a.ui.post(
                                () -> {
                                    if (ticket != serial) return;
                                    cancel();
                                    if (!scope.current(screen, site)) return;
                                    if (!list.equals(a.prefs.getString(Prefs.FAVORITES, "[]"))) {
                                        bind(a, site, id, selected(a, site, id), changed);
                                    } else if (value) changed.refresh(true);
                                });
                    });
        }
    }

    private boolean current(Object screen, Cms.Site site) {
        try {
            guard.check();
            return a.current == screen
                    && !a.isFinishing()
                    && !a.isDestroyed()
                    && CloudTvManagedSites.managed(a, site);
        } catch (Exception stale) {
            return false;
        }
    }

    private void notice(Object screen, Cms.Site site, String message) {
        a.ui.post(
                () -> {
                    if (current(screen, site)) a.toast(message);
                });
    }

    void choose(Cms.Site site, Cms.Video video, Changed changed, Runnable plain) {
        Object screen = a.current;
        String vod = video.id;
        String poster = video.poster == null ? "" : video.poster;
        changed.enqueue(
                () -> {
                    try {
                        List<Member> targets;
                        synchronized (raw) {
                            if (!current(screen, site)) return;
                            targets = members(site, vod);
                            if (targets == null) {
                                plain.run();
                                return;
                            }
                        }
                        if (targets.isEmpty()) {
                            notice(screen, site, "此来源待核实，暂不更改收藏");
                            return;
                        }
                        String favorites = a.prefs.getString(Prefs.FAVORITES, "[]");
                        String[] labels = new String[targets.size()];
                        boolean[] selected = new boolean[labels.length];
                        for (int i = 0; i < labels.length; i++) {
                            Member target = targets.get(i);
                            selected[i] = Favorites.contains(favorites, library, target.id);
                            labels[i] =
                                    (selected[i] ? "取消收藏 · " : "加入收藏 · ")
                                            + TvSourceEditor.sourceName(
                                                    target.source, target.media);
                        }
                        a.ui.post(
                                () -> {
                                    if (!current(screen, site) || !changed.canChoose()) return;
                                    new TvWebsiteDialog(a)
                                            .setTitle("选择收藏的影片 · 各版本共用")
                                            .setItems(
                                                    labels,
                                                    (d, i) -> {
                                                        if (current(screen, site)
                                                                && changed.canChoose())
                                                            confirm(
                                                                    screen,
                                                                    site,
                                                                    vod,
                                                                    poster,
                                                                    targets.get(i),
                                                                    selected[i],
                                                                    changed);
                                                    })
                                            .show();
                                });
                    } catch (Exception stale) {
                        notice(screen, site, "收藏或来源已变化，请重新选择");
                    }
                });
    }

    private void confirm(
            Object screen,
            Cms.Site site,
            String vod,
            String poster,
            Member shown,
            boolean selected,
            Changed changed) {
        // Re-read the exact source and media revisions on the same writer as projection.
        changed.enqueue(
                () -> {
                    try {
                        if (!current(screen, site)) return;
                        List<Member> latest = members(site, vod);
                        if (latest != null)
                            for (Member m : latest) {
                                if (!m.same(shown)) continue;
                                Cms.Video entry = new Cms.Video();
                                entry.id = m.id;
                                entry.title = m.media.getString("title");
                                entry.poster = poster;
                                entry.year =
                                        m.media.isNull("year") ? "" : m.media.optString("year");
                                JSONObject ids = m.media.optJSONObject("externalIds");
                                entry.doubanId = ids == null ? "" : ids.optString("douban");
                                synchronized (raw) {
                                    if (!current(screen, site)) return;
                                    String now = a.prefs.getString(Prefs.FAVORITES, "[]");
                                    if (!active(m.source)
                                            || Favorites.contains(now, library, m.id) != selected)
                                        throw new IOException();
                                    if (!selected
                                            && Favorites.read(now).size() >= Favorites.LIMIT) {
                                        notice(screen, site, "收藏已满，请先取消部分收藏");
                                        return;
                                    }
                                    ViewingLibrary.saveFavorite(
                                            a, a.prefs, library, entry, now, !selected, guard);
                                }
                                String saved = a.prefs.getString(Prefs.FAVORITES, "[]");
                                if (Favorites.contains(saved, library, m.id) == selected)
                                    throw new IOException();
                                boolean any = Favorites.contains(saved, site.key, vod);
                                for (Member item : latest)
                                    if (Favorites.contains(saved, library, item.id)) any = true;
                                final boolean active = any;
                                a.ui.post(
                                        () -> {
                                            if (!current(screen, site) || !changed.latest()) return;
                                            CloudSyncDialog.onFavoriteToggled(
                                                    a, library, m.id, !selected);
                                            changed.scoped(!selected, active);
                                        });
                                return;
                            }
                        throw new IOException();
                    } catch (Exception stale) {
                        notice(screen, site, "收藏或来源已变化，请重新选择");
                    }
                });
    }

    private Cms.Site available(JSONObject src) {
        if (!active(src) || a.config == null || a.config.sites == null) return null;
        for (Cms.Site site : a.config.sites) {
            if (site != null
                    && (prefix + src.optString("lineId")).equals(site.key)
                    && CloudTvManagedSites.managed(a, site)
                    && a.available(site)) return site;
        }
        return null;
    }

    private List<Member> routes(String id) throws Exception {
        guard.check();
        List<Member> result = new ArrayList<>();
        if (path.isFile()) {
            try (SQLiteDatabase db =
                            SQLiteDatabase.openDatabase(
                                    path.getPath(), null, SQLiteDatabase.OPEN_READONLY);
                    Cursor c = db.rawQuery(JOIN + "s.media=? ORDER BY s.k", new String[] {id})) {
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

    private static long recoverySerial; // UI thread only

    boolean recover(Favorites.Entry favorite, Runnable missing) {
        if (!library.equals(favorite.site)) return false;
        loadRoutes(favorite, missing, a.current, ++recoverySerial, null);
        return true;
    }

    private void loadRoutes(
            Favorites.Entry favorite, Runnable missing, Object screen, long ticket, Member shown) {
        ViewingLibrary.readFavorite(
                () -> {
                    List<Member> rows;
                    try {
                        rows = routes(favorite.id);
                    } catch (Exception stale) {
                        rows = null;
                    }
                    final List<Member> options = rows;
                    a.ui.post(
                            () -> {
                                if (ticket != recoverySerial
                                        || a.current != screen
                                        || a.isDestroyed()
                                        || a.isFinishing()) return;
                                try {
                                    guard.check();
                                } catch (Exception stale) {
                                    return;
                                }
                                try {
                                    if (options == null) throw new IOException();
                                    if (shown != null) {
                                        for (Member item : options)
                                            if (item.same(shown)) {
                                                open(favorite, item);
                                                return;
                                            }
                                        throw new IOException();
                                    }
                                    if (options.isEmpty()) {
                                        missing.run();
                                        return;
                                    }
                                    if (options.size() == 1) {
                                        open(favorite, options.get(0));
                                        return;
                                    }
                                    String[] labels = new String[options.size()];
                                    for (int i = 0; i < labels.length; i++) {
                                        Member option = options.get(i);
                                        labels[i] =
                                                TvSourceEditor.sourceName(
                                                        option.source, option.media);
                                    }
                                    new TvWebsiteDialog(a)
                                            .setTitle("选择已核实的来源")
                                            .setItems(
                                                    labels,
                                                    (d, i) -> {
                                                        if (ticket == recoverySerial
                                                                && a.current == screen)
                                                            loadRoutes(
                                                                    favorite,
                                                                    missing,
                                                                    screen,
                                                                    ticket,
                                                                    options.get(i));
                                                    })
                                            .show();
                                } catch (Exception stale) {
                                    a.toast("来源已变化，请重新选择");
                                }
                            });
                });
    }
}
