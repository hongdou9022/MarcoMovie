package com.cloud.movie.tv;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import static com.cloud.movie.tv.TvSourceEditChecks.*;

/** Memory-only account, dialog and cursor adapters. No Android input or real SQLite assertion. */
final class TvScopedFavoriteChecks {
    static void choose(
            TvScopedFavorite scope,
            Cms.Site site,
            Cms.Video video,
            TvScopedFavorite.Changed changed) {
        scope.choose(
                site,
                video,
                changed,
                () -> {
                    throw new AssertionError("unexpected unscoped favorite");
                });
        ViewingLibrary.drain();
    }

    static void confirm(int index) {
        TvWebsiteDialog.click(index);
        ViewingLibrary.drain();
    }

    static void run() throws Exception {
        String library = "ct@sample@ct_library-only";
        MainActivity a = new MainActivity();
        Cms.Site site = a.config.sites.get(0);
        site.alternateKeys = new String[] {"ct_fallback"};
        java.util.Set<String> keys = ViewingLibrary.availableSiteKeys(a, "sample");
        check(
                keys.contains(site.key)
                        && keys.contains("ct@sample@ct_fallback")
                        && !keys.contains("ct@sample@ct_ct_fallback"),
                "alternate site keys retain a single provider prefix");
        check(
                ViewingLibrary.availableSiteKeys(a, "other").isEmpty(),
                "alternate keys are account scoped");
        site.tagged = false;
        check(
                ViewingLibrary.availableSiteKeys(a, "sample").size() == 1,
                "untagged site cannot supply aliases");
        site.tagged = true;
        Cms.Video video = new Cms.Video();
        video.id = "v42";
        JSONObject m1 = media(1), m2 = media(2);
        JSONObject source =
                new JSONObject()
                        .put("sourceId", LibraryWire.uuid())
                        .put("mediaId", m1.get("mediaId"))
                        .put("lineId", "line")
                        .put("vodId", "v42")
                        .put("editionId", "main")
                        .put("_rev", 4);
        JSONObject other =
                copy(source)
                        .put("sourceId", LibraryWire.uuid())
                        .put("mediaId", m2.get("mediaId"))
                        .put("scope", TvSourceEdit.absolute(13, 24));
        ViewingLibrary state = new ViewingLibrary(source, m1, m2);
        ViewingLibrary.scope =
                new TvScopedFavorite(
                        a,
                        "sample",
                        () -> {
                            if (a.revoked) throw new java.io.IOException();
                        });
        TvScopedFavorite scope = ViewingLibrary.scope;
        boolean[] plain = {false};
        scope.choose(site, video, value -> {}, () -> plain[0] = true);
        check(!plain[0], "initial lookup queued");
        ViewingLibrary.drain();
        check(plain[0], "plain favorites retain the existing path");
        source.put("scope", TvSourceEdit.absolute(1, 12));
        state.db.rows.add(other);
        boolean[] selected = {false};
        choose(scope, site, video, v -> selected[0] = v);
        check(TvWebsiteDialog.labels.length == 2, "season choices");
        TvWebsiteDialog.click(1);
        check(
                a.prefs.value.equals("[]") && !selected[0],
                "confirmation does not read and write on the click stack");
        ViewingLibrary.drain();
        String first = a.prefs.value;
        check(
                selected[0]
                        && Favorites.contains(first, library, m2.getString("mediaId"))
                        && !Favorites.contains(first, site.key, video.id),
                "selected media only");
        Favorites.Entry entry = Favorites.read(first).get(0);
        TvScopedFavorite.Selection stateDisplay = new TvScopedFavorite.Selection();
        boolean[] displayed = {false};
        int opens = SQLiteDatabase.opens;
        check(
                !TvScopedFavorite.selected(a, site, video.id) && opens == SQLiteDatabase.opens,
                "direct lookup does not read SQLite");
        stateDisplay.bind(a, site, video.id, false, value -> displayed[0] = value);
        stateDisplay.bind(a, site, video.id, false, value -> displayed[0] = value);
        check(!displayed[0] && opens == SQLiteDatabase.opens, "push detail lookup is asynchronous");
        ViewingLibrary.drain();
        check(
                displayed[0] && SQLiteDatabase.opens == opens + 1,
                "ready and resolved bindings share a single read");
        stateDisplay.bind(a, site, video.id, false, value -> displayed[0] = value);
        stateDisplay.bind(a, site, "v43", false, value -> displayed[0] = value);
        ViewingLibrary.drain();
        check(!displayed[0], "prior video cannot repaint the favorite");
        stateDisplay.bind(a, site, video.id, false, value -> displayed[0] = value);
        stateDisplay.cancel();
        ViewingLibrary.drain();
        check(!displayed[0], "confirmed selection supersedes late lookup");
        stateDisplay.bind(a, site, video.id, false, value -> displayed[0] = value);
        ViewingLibrary.workers.remove().run();
        a.revoked = true;
        ViewingLibrary.drain();
        check(!displayed[0], "account change after SQLite read invalidates callback");
        a.revoked = false;
        boolean[] missing = {false};
        check(
                scope.recover(entry, () -> missing[0] = true) && a.listing == null,
                "recovery scheduled before navigation");
        ViewingLibrary.drain();
        check(a.listing.id.equals(video.id) && !missing[0], "open actual station video");
        a.listing = null;
        scope.recover(entry, () -> missing[0] = true);
        a.current = new Object();
        ViewingLibrary.drain();
        check(a.listing == null && !missing[0], "stale screen ignores recovery");
        JSONObject secondary =
                copy(other).put("sourceId", LibraryWire.uuid()).put("vodId", "other");
        state.db.rows.add(secondary);
        scope.recover(entry, () -> missing[0] = true);
        ViewingLibrary.drain();
        check(
                TvWebsiteDialog.labels.length == 2 && a.listing == null,
                "multiple recovery candidates");
        TvWebsiteDialog.click(1);
        secondary.put("_rev", 19);
        ViewingLibrary.drain();
        check(
                a.listing == null && !missing[0],
                "recovery rechecks candidate revision after confirmation");
        state.db.rows.remove(secondary);
        choose(scope, site, video, v -> selected[0] = v);
        confirm(0);
        check(Favorites.read(a.prefs.value).size() == 2, "shared vod independent favorites");
        choose(scope, site, video, v -> selected[0] = v);
        confirm(1);
        check(
                selected[0]
                        && Favorites.read(a.prefs.value).size() == 1
                        && Favorites.contains(a.prefs.value, library, m1.getString("mediaId")),
                "cancel only selected season");
        choose(scope, site, video, v -> selected[0] = v);
        TvWebsiteDialog.click(0);
        source.put("_rev", 5);
        ViewingLibrary.drain();
        check(Favorites.read(a.prefs.value).size() == 1, "stale source cannot cancel");
        choose(scope, site, video, v -> selected[0] = v);
        TvWebsiteDialog.click(0);
        a.revoked = true;
        ViewingLibrary.drain();
        check(
                Favorites.read(a.prefs.value).size() == 1,
                "account revoked while confirmation was enqueued");
        a.revoked = false;
        choose(scope, site, video, v -> selected[0] = v);
        TvWebsiteDialog.click(0);
        a.current = new Object();
        ViewingLibrary.drain();
        check(Favorites.read(a.prefs.value).size() == 1, "navigation cancels deferred favorite");
        other.put("status", "disputed");
        scope.recover(entry, () -> missing[0] = true);
        ViewingLibrary.drain();
        check(missing[0] && a.listing == null, "disputed route invokes missing-source recovery");
        choose(scope, site, video, v -> selected[0] = v);
        check(TvWebsiteDialog.labels.length == 1, "skip disputed choice");
    }
}

class Cursor implements AutoCloseable {
    int index = -1;
    final List<String[]> rows = new ArrayList<>();

    public void close() {}

    boolean moveToNext() {
        return ++index < rows.size();
    }

    boolean moveToFirst() {
        index = 0;
        return !rows.isEmpty();
    }

    String getString(int i) {
        return rows.get(index)[i];
    }

    long getLong(int i) {
        return Long.parseLong(getString(i));
    }
}

class SQLiteDatabase implements AutoCloseable {
    static SQLiteDatabase instance;
    static int opens;
    static final int OPEN_READONLY = 1;
    final List<JSONObject> rows = new ArrayList<>();
    final Map<String, JSONObject> owners = new HashMap<>();

    static SQLiteDatabase openDatabase(String path, Object factory, int flags) {
        opens++;
        return instance;
    }

    public void close() {}

    Cursor rawQuery(String sql, String[] args) {
        Cursor out = new Cursor();
        for (JSONObject src : rows) {
            String id = src.getString("mediaId");
            if (sql.contains("AND k=? AND media=?")
                    && (!args[0].equals(src.getString("sourceId")) || !args[1].equals(id)))
                continue;
            if (sql.contains("media=?") && args.length == 1 && !id.equals(args[0])) continue;
            if (sql.contains("s.ref>=")
                    && !args[0].equals(
                            src.getString("lineId") + "\n" + src.getString("vodId") + "\n"))
                continue;
            JSONObject media = owners.get(id);
            out.rows.add(
                    new String[] {
                        src.toString(),
                        src.optString("_rev"),
                        media.toString(),
                        media.optString("_rev")
                    });
        }
        return out;
    }
}

class SharedPreferences {
    String value = "[]";
    boolean blocked;

    boolean getBoolean(String key, boolean fallback) {
        return blocked;
    }

    String getString(String key, String fallback) {
        return value;
    }

    SharedPreferences edit() {
        return this;
    }

    SharedPreferences putString(String key, String data) {
        value = data;
        return this;
    }

    void apply() {}
}

class Prefs {
    static final String FILE = "prefs", FAVORITES = "favorites";
}

class Cms {
    static class Site {
        String key = "ct@sample@ct_line";
        boolean tagged = true;
        String[] alternateKeys = {};
    }

    static class Video {
        String title, id, poster, doubanId, year, remarks, action, tag;
    }

    static class Config {
        List<Site> sites = Arrays.asList(new Site());
    }
}

class MainActivity {
    static class Ui {
        void post(Runnable task) {
            ViewingLibrary.workers.add(task);
        }
    }

    final Ui ui = new Ui();
    Object current;
    boolean revoked;
    Cms.Config config = new Cms.Config();
    Cms.Video listing;
    SharedPreferences prefs = new SharedPreferences();

    SharedPreferences getSharedPreferences(String file, int mode) {
        return prefs;
    }

    File getNoBackupFilesDir() {
        return new File(System.getProperty("tv.test.dir"));
    }

    boolean available(Cms.Site s) {
        return true;
    }

    boolean isDestroyed() {
        return false;
    }

    boolean isFinishing() {
        return false;
    }

    void openListing(Cms.Site site, Cms.Video v) {
        listing = v;
    }

    void toast(String message) {}
}

class CloudTvManagedSites {
    static boolean managed(MainActivity a, Cms.Site site) {
        return !a.revoked;
    }

    static boolean tagged(Cms.Site site) {
        return site.tagged;
    }
}

class CloudSyncDialog {
    static void onFavoriteToggled(MainActivity a, String site, String id, boolean active) {}
}

class TvSourceEditor {
    static String sourceName(JSONObject src, JSONObject media) {
        return media.optString("title");
    }
}

class TvWebsiteDialog {
    interface Click {
        void choose(Object dialog, int index);
    }

    static String[] labels;
    static Click callback;

    TvWebsiteDialog(MainActivity a) {}

    TvWebsiteDialog setTitle(String title) {
        return this;
    }

    TvWebsiteDialog setItems(String[] items, Click click) {
        labels = items;
        callback = click;
        return this;
    }

    static void click(int i) {
        callback.choose(null, i);
    }

    void show() {}
}
