package com.pilipala.marcomovie;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import static com.pilipala.marcomovie.TvSourceEditChecks.*;

/** Memory-only account, dialog and cursor adapters. No Android input or real SQLite assertion. */
final class TvScopedFavoriteChecks {
    static void run() throws Exception {
        String library = "ct@sample@ct_library-only";
        MainActivity a = new MainActivity();
        Cms.Site site = a.config.sites.get(0);
        Cms.Video video = new Cms.Video();
        video.id = "v42";
        JSONObject m1 = media(1), m2 = media(2);
        JSONObject source = new JSONObject().put("sourceId", LibraryWire.uuid()).put("mediaId", m1.get("mediaId"))
                .put("lineId", "line").put("vodId", "v42").put("editionId", "main").put("_rev", 4);
        JSONObject other = copy(source).put("sourceId", LibraryWire.uuid()).put("mediaId", m2.get("mediaId"))
                .put("scope", TvSourceEdit.absolute(13,24));
        ViewingLibrary state = new ViewingLibrary(source, m1, m2);
        ViewingLibrary.scope = new TvScopedFavorite(a, "sample", () -> {
            if (a.revoked) throw new java.io.IOException();
        });
        TvScopedFavorite scope = ViewingLibrary.scope;
        check(!scope.choose(site, video, value -> {}), "plain favorites retain the existing path");
        source.put("scope", TvSourceEdit.absolute(1,12));
        state.db.rows.add(other);
        boolean[] selected = {false};
        check(scope.choose(site,video,v -> selected[0]=v) && TvWebsiteDialog.labels.length == 2, "season choices");
        TvWebsiteDialog.click(1);
        String first = a.prefs.value;
        check(selected[0] && Favorites.contains(first,library,m2.getString("mediaId"))
                && !Favorites.contains(first,site.key,video.id), "selected media only");
        Favorites.Entry entry = Favorites.read(first).get(0);
        check(scope.recover(entry) && a.listing.id.equals(video.id), "open actual station video");
        scope.choose(site,video,v -> selected[0]=v);
        TvWebsiteDialog.click(0);
        check(Favorites.read(a.prefs.value).size()==2, "shared vod independent favorites");
        scope.choose(site,video,v -> selected[0]=v);
        TvWebsiteDialog.click(1);
        check(selected[0] && Favorites.read(a.prefs.value).size()==1
                && Favorites.contains(a.prefs.value,library,m1.getString("mediaId")), "cancel only selected season");
        scope.choose(site,video,v -> selected[0]=v);
        source.put("_rev",5);
        TvWebsiteDialog.click(0);
        check(Favorites.read(a.prefs.value).size()==1, "stale source cannot cancel");
        scope.choose(site,video,v -> selected[0]=v);
        a.revoked = true;
        TvWebsiteDialog.click(0);
        check(Favorites.read(a.prefs.value).size()==1, "stale account");
        a.revoked = false;
        other.put("status","disputed");
        check(!scope.recover(entry), "disputed route unavailable");
        scope.choose(site,video,v -> selected[0]=v);
        check(TvWebsiteDialog.labels.length==1, "skip disputed choice");
    }
}

class Cursor implements AutoCloseable {
    int index = -1;
    final List<String[]> rows = new ArrayList<>();
    public void close() {}
    boolean moveToNext() { return ++index < rows.size(); }
    boolean moveToFirst() { index=0; return !rows.isEmpty(); }
    String getString(int i) { return rows.get(index)[i]; }
    long getLong(int i) { return Long.parseLong(getString(i)); }
}

class SQLiteDatabase implements AutoCloseable {
    static SQLiteDatabase instance;
    static final int OPEN_READONLY = 1;
    final List<JSONObject> rows = new ArrayList<>();
    final Map<String,JSONObject> owners = new HashMap<>();
    static SQLiteDatabase openDatabase(String path, Object factory, int flags) { return instance; }
    public void close() {}
    Cursor rawQuery(String sql, String[] args) {
        Cursor out = new Cursor();
        for (JSONObject src : rows) {
            String id = src.getString("mediaId");
            if (sql.contains("AND k=? AND media=?") && (!args[0].equals(src.getString("sourceId")) || !args[1].equals(id))) continue;
            if (sql.contains("media=?") && args.length == 1 && !id.equals(args[0])) continue;
            if (sql.contains("s.ref>=") && !args[0].equals(src.getString("lineId")+"\n"+src.getString("vodId")+"\n")) continue;
            JSONObject media = owners.get(id);
            out.rows.add(new String[]{src.toString(),src.optString("_rev"),media.toString(),media.optString("_rev")});
        }
        return out;
    }
}

class SharedPreferences {
    String value="[]";
    boolean blocked;
    boolean getBoolean(String key, boolean fallback) { return blocked; }
    String getString(String key, String fallback) { return value; }
    SharedPreferences edit() { return this; }
    SharedPreferences putString(String key,String data) { value=data; return this; }
    void apply() {}
}
class Prefs { static final String FILE="prefs", FAVORITES="favorites"; }
class Cms {
    static class Site { String key="ct@sample@ct_line"; }
    static class Video { String title, id, poster, doubanId, year, remarks, action, tag; }
    static class Config { List<Site> sites = Arrays.asList(new Site()); }
}
class MainActivity {
    Object current;
    boolean revoked;
    Cms.Config config = new Cms.Config();
    Cms.Video listing;
    SharedPreferences prefs = new SharedPreferences();
    SharedPreferences getSharedPreferences(String file,int mode) { return prefs; }
    File getNoBackupFilesDir() { return new File(System.getProperty("tv.test.dir")); }
    boolean available(Cms.Site s) { return true; }
    boolean isDestroyed() { return false; }
    boolean isFinishing() { return false; }
    void openListing(Cms.Site site, Cms.Video v) { listing = v; }
    void toast(String message) {}
}
class CloudTvManagedSites { static boolean managed(MainActivity a,Cms.Site site) { return !a.revoked; } }
class CloudSyncDialog { static void onFavoriteToggled(MainActivity a,String site,String id,boolean active) {} }
class TvSourceEditor { static String sourceName(JSONObject src,JSONObject media) { return media.optString("title"); } }
class TvWebsiteDialog {
    interface Click { void choose(Object dialog,int index); }
    static String[] labels;
    static Click callback;
    TvWebsiteDialog(MainActivity a) {}
    TvWebsiteDialog setTitle(String title) { return this; }
    TvWebsiteDialog setItems(String[] items,Click click) { labels=items;callback=click;return this; }
    static void click(int i) { callback.choose(null,i); }
    void show() {}
}
