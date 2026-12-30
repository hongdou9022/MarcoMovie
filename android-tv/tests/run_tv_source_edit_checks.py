"""Run real TV v2 editing, queue preparation and favorite choices against in-memory rows."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from java_dependencies import ensure_json_jar

tests = Path(__file__).resolve().parent
src = tests.parent / 'src/main/java/com/cloud/movie/tv'
library = (src/'ViewingLibrary.java').read_text('utf8')
detail = (src/'DetailScreen.java').read_text('utf8')
focus = detail.split('static void bindFavoriteAction(',1)[1].split('static Button glassNavButton(',1)[0].split('favorite.setOnFocusChangeListener(',1)[1]
assert 'favorite.isSelected()' in focus and 'TvScopedFavorite.selected' not in focus
assert (src/'TvV17DetailScreen.java').read_text('utf8').count('favoriteSelection.bind(') == 2
batch = library[library.index('    private JSONObject sourceEditBatch('):library.index('    private JSONObject manageBatch(')]
envelope = library[library.index('    private JSONObject envelope('):]
envelope = envelope[:envelope.index('}') + 1]
available = library[library.index('    static Set<String> availableSiteKeys('):library.index('    private void sortProjectedCards(')]
assert 'if (action.equals("editSource")) return sourceEditBatch(name, edit, row, base);' in library
queue = """
package com.cloud.movie.tv;
import org.json.*;
import java.util.*;
class ViewingLibrary {
    static final Queue<Runnable> workers=new ArrayDeque<>();
    static void readFavorite(Runnable task){ workers.add(task); }
    static void afterHistory(Runnable task){ workers.add(task); }
    static void drain(){ while(!workers.isEmpty())workers.remove().run(); }
    static class IdentityHold extends Exception{IdentityHold(String text){super(text);}}
    static TvScopedFavorite scope;
    static void saveFavorite(MainActivity a,SharedPreferences prefs,String site,Cms.Video entry,String current,
                             boolean selected,TvScopedFavorite.Guard guard) throws Exception {
        guard.check();
        if (prefs != a.prefs || !Thread.holdsLock(prefs) || !current.equals(prefs.value))
            throw new AssertionError("stale favorite transaction");
        prefs.value=Favorites.toggle(current,site,entry);
        if (Favorites.contains(prefs.value,site,entry.id) != selected) throw new AssertionError("wrong media");
    }
    static TvScopedFavorite favoriteScope(MainActivity a,String site) { return scope; }
    String setting="test.",pending="edit.",device="tv";
    int wireVersion=2;
    long seq=3;
    boolean excluded;
    long cursor(){return 11;}
    SQLiteDatabase db = new SQLiteDatabase();
    SharedPreferences raw = new SharedPreferences();
    ViewingLibrary(JSONObject src,JSONObject... owners) {
        SQLiteDatabase.instance=db;
        db.rows.add(src);
        for(JSONObject media : owners)db.owners.put(media.getString("mediaId"),media);
    }
    JSONObject find(String kind,String key) { return db.owners.get(key); }
    JSONObject request(JSONObject op)throws Exception {
        raw.blocked=excluded;
        JSONObject flight=sourceEditBatch(pending+"sourceChoice."+op.getString("sourceId"),
                new JSONObject().put("row",op),op,op.getLong("observedRevision"));
        return flight.getJSONObject("request");
    }
""" + envelope + '\n' + available + batch + '}\n'
with TemporaryDirectory(prefix='tv-source-edit-') as td:
    work = Path(td)
    (work/'library-sample.db').touch()
    (work/'ViewingLibrary.java').write_text(queue, 'utf8')
    favorite = (src/'TvScopedFavorite.java').read_text('utf8')
    (work/'TvScopedFavorite.java').write_text('\n'.join(line for line in favorite.splitlines()
                                                       if not line.startswith('import android.')), 'utf8')
    jar = str(ensure_json_jar())
    sources = [work/'ViewingLibrary.java', work/'TvScopedFavorite.java', tests/'TvSourceEditChecks.java',
               tests/'TvScopedFavoriteChecks.java', src/'TvSourceEdit.java', src/'TvSourceEdition.java',
               src/'LibraryWire.java', src/'Favorites.java']
    subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', jar, '-d', td, *sources], check=True)
    subprocess.run(['java', '-Dtv.test.dir='+td, '-cp', td+os.pathsep+jar,
                    'com.cloud.movie.tv.TvSourceEditChecks'], check=True)
