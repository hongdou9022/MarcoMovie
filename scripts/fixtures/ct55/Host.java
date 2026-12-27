// Packaged separately for each client by test_cloudtv_library_client.py.
import java.io.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteLimits;

class Host {
    static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static class Cursor implements AutoCloseable {
        final PreparedStatement statement;
        final ResultSet rows;
        Cursor(PreparedStatement statement) throws SQLException {
            this.statement = statement;
            rows = statement.executeQuery();
        }
        boolean moveToNext() throws SQLException { return rows.next(); }
        boolean moveToFirst() throws SQLException { return rows.next(); }
        String getString(int i) throws SQLException { return rows.getString(i + 1); }
        int getInt(int i) throws SQLException { return rows.getInt(i + 1); }
        long getLong(int i) throws SQLException { return rows.getLong(i + 1); }
        SQLiteDatabase metric;
        long opened;
        Runnable onClose;
        public void close() throws SQLException {
            statement.close();
            if(onClose!=null)onClose.run();
            if(metric!=null)metric.progressNanos+=System.nanoTime()-opened;
        }
    }

    static class SQLiteStatement implements AutoCloseable {
        final PreparedStatement insert;
        SQLiteStatement(PreparedStatement statement) { insert = statement; }
        void bindLong(int i,long n) throws SQLException { insert.setLong(i,n); }
        void bindNull(int i) throws SQLException { insert.setNull(i,Types.NULL); }
        void bindString(int i,String s) throws SQLException { insert.setString(i,s); }
        void clearBindings() throws SQLException { insert.clearParameters(); }
        void executeInsert() throws SQLException { insert.executeUpdate(); }
        public void close() throws SQLException { insert.close(); }
    }

    static class SQLiteDatabase implements AutoCloseable {
        static final int OPEN_READONLY=1;
        static SQLiteDatabase openDatabase(String path,Object ignored,int flags) throws SQLException {
            require(flags==OPEN_READONLY && new File(path).isFile(),"missing resume mirror");
            SQLiteDatabase store=new SQLiteDatabase(new File(path));
            store.execSQL("PRAGMA query_only=ON");
            return store;
        }
        final SQLiteConnection connection;
        boolean commit;
        int queries, maxBinds;
        long progressNanos;
        Runnable afterScan;
        String batch;
        SQLiteDatabase(File file) throws SQLException {
            connection = (SQLiteConnection) DriverManager.getConnection("jdbc:sqlite:" + file);
            connection.setLimit(SQLiteLimits.SQLITE_LIMIT_VARIABLE_NUMBER,999);
            require(connection.getDatabase().limit(SQLiteLimits.SQLITE_LIMIT_VARIABLE_NUMBER.getId(),-1)==999,
                    "bind limit not applied");
        }
        static SQLiteDatabase openOrCreateDatabase(File file,Object ignored) {
            try { return new SQLiteDatabase(file); }
            catch(SQLException e) { throw new AssertionError(e); }
        }
        void execSQL(String sql) {
            try (Statement s=connection.createStatement()) { s.execute(sql); }
            catch(SQLException e) { throw new AssertionError(e); }
        }
        PreparedStatement prepare(String sql,String[] args) throws SQLException {
            PreparedStatement s=connection.prepareStatement(sql);
            if(args!=null)for(int i=0;i<args.length;i++)s.setString(i+1,args[i]);
            return s;
        }
        Cursor rawQuery(String sql,String[] args) throws SQLException {
            queries++;
            boolean progress=sql.contains("kind='progress' AND ref IN (") ||
                    (sql.contains("kind=? AND ref=?") && "progress".equals(args[0]));
            long start=progress?System.nanoTime():0;
            if(sql.contains("kind='progress' AND ref IN (")) {
                require(args.length>0 && args.length<=100, "unbounded query");
                if(afterScan!=null)require(new HashSet<>(Arrays.asList(args)).size()==args.length, "duplicate progress bind");
                if(args.length>maxBinds){batch=sql; maxBinds=args.length;}
            }
            Cursor c=new Cursor(prepare(sql,args));
            if(afterScan!=null && sql.startsWith("SELECT kind,media,value FROM entity"))c.onClose=afterScan;
            if(progress){c.metric=this;c.opened=start;}
            return c;
        }
        void verifyPlan() throws SQLException {
            String[] refs=new String[maxBinds];
            Arrays.fill(refs,"work-00000\ncut\ns02-e6");
            try(Cursor plan=new Cursor(prepare("EXPLAIN QUERY PLAN "+batch,refs))){
                require(plan.moveToNext(),"empty plan");
                String detail=plan.getString(3);
                require(detail.contains("lookup") && detail.contains("kind=? AND ref=?"),detail);
            }
        }
        SQLiteStatement compileStatement(String sql) throws SQLException {
            return new SQLiteStatement(connection.prepareStatement(sql));
        }
        void delete(String table,String where,String[] args) throws SQLException {
            try(PreparedStatement s=prepare("DELETE FROM "+table+" WHERE "+where,args)){s.executeUpdate();}
        }
        void beginTransaction() throws SQLException { connection.setAutoCommit(false); commit=false; }
        void setTransactionSuccessful() { commit=true; }
        void endTransaction() throws SQLException {
            if(!commit)connection.rollback();
            connection.setAutoCommit(true);
        }
        public void close() {
            try {connection.close();} catch(SQLException e){throw new AssertionError(e);}
        }
    }

    // No sleeps. Run timers in due-time order, including work scheduled by callbacks.
    static long now=1000000;
    static long nowMs(){return now;}
    static class Alarm extends FutureTask<Void> implements ScheduledFuture<Void> {
        final long due;
        Alarm(Runnable r,long due){super(r,null); this.due=due;}
        public long getDelay(TimeUnit unit){return unit.convert(due-now,TimeUnit.MILLISECONDS);}
        public int compareTo(Delayed other){return Long.compare(due,((Alarm)other).due);}
    }
    static class TimerQueue {
        final PriorityQueue<Alarm> queue=new PriorityQueue<>();
        void execute(Runnable r){r.run();}
        boolean defer;
        final Queue<Runnable> posted=new ArrayDeque<>();
        void post(Runnable r){if(defer)posted.add(r);else r.run();}
        void drain(){while(!posted.isEmpty())posted.remove().run();}
        ScheduledFuture<?> schedule(Runnable r,long delay,TimeUnit unit){
            Alarm next=new Alarm(r,now+unit.toMillis(delay));queue.add(next);return next;
        }
        void advance(long ms) throws Exception {
            long end=now+ms;
            while(!queue.isEmpty() && queue.peek().due<=end){
                Alarm next=queue.remove();
                if(!next.isCancelled()){now=next.due;next.run();next.get();}
            }
            now=end;
        }
    }
    static final TimerQueue IO=new TimerQueue();
    static class Prefs { static final String WATCH_HISTORY="rows",FAVORITES="favorites"; }
    static class SharedPreferences {
        final Map<String,Object> data=new HashMap<>();
        Map<String,?> getAll(){return new HashMap<>(data);}
        boolean contains(String k){return data.containsKey(k);}
        String getString(String k,String d){return (String)data.getOrDefault(k,d);}
        long getLong(String k,long d){return ((Number)data.getOrDefault(k,d)).longValue();}
        int getInt(String k,int d){return (Integer)data.getOrDefault(k,d);}
        boolean getBoolean(String k,boolean d){return (Boolean)data.getOrDefault(k,d);}
        Editor edit(){return new Editor();}
        class Editor {
            final Map<String,Object> delta=new HashMap<>();
            Editor putString(String k,String v){delta.put(k,v);return this;}
            Editor putLong(String k,long v){delta.put(k,v);return this;}
            Editor putInt(String k,int v){delta.put(k,v);return this;}
            Editor putBoolean(String k,boolean v){delta.put(k,v);return this;}
            Editor remove(String k){delta.put(k,null);return this;}
            void apply(){delta.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});}
        }
    }
    static class WorkerPreferences {
        static boolean persist(SharedPreferences.Editor edit){edit.apply();return true;}
    }
    static class HistoryResumeMatcher {static int extractSeasonNumber(String s){throw new AssertionError();}}
    static class WatchHistory {
        static class Entry {
            String site,id,episode,tvCheckpoint; int index,position;
            String key(){return site+"\n"+id;}
        }
        static String checkpoint;
        static String writingAnchor(){return checkpoint;}
        static String currentCheckpoint(){return checkpoint;}
        static boolean boundary;
        static final int LIMIT=200;
        static final TimerQueue STORAGE_EXECUTOR=IO;
        static boolean atPlaybackBoundary(){return boundary;}
        static boolean atUserSeek(){return false;}
        static boolean atRemoteSeek(){return false;}
        static long rev;
        static void bumpRevision(){rev++;}
        static long revision(){return rev;}
    }
    static class Cms {
        static class Config {List<Site> sites=new ArrayList<>();}
        static class Site {String key; String[] alternateKeys;}
    }
    static class CloudTvManagedSites {static boolean tagged(Cms.Site s){return false;}}
    static class LibraryPoster {static String cached(Object... args){return "";}}
    static class MobileOriginCredits {static JSONObject get(Object a,String s,String id){return new JSONObject();}}
    static class TvOriginEvidence extends MobileOriginCredits {}
    static class MobileFloatingMiniPlayer {
        static boolean isActive(MainActivity a){return false;}
        static void flushHistory(MainActivity a){throw new AssertionError();}
    }
    static class Screen {Object retainedHome,mobileHome; Runnable historyChanged,favoritesChanged;}
    static class Rows {
        int clears;
        void removeAllViews(){clears++;}
    }
    static class ImageLoader {static void detachImageViews(Rows rows){}}
    static class CatalogScreen {
        static void historyPage(MainActivity a){a.draw.run();}
        static void historyPage(MainActivity a,boolean refresh){require(refresh,"history re-entry");a.draw.run();}
        static void renderHistoryRows(MainActivity a){a.draw.run();}
    }
    static class FavoritesScreen {
        final MainActivity a;
        FavoritesScreen(MainActivity activity){a=activity;}
        void renderRows(){a.draw.run();}
        // FAVORITES
    }
    static class MainActivity {
        final SharedPreferences prefs=new SharedPreferences();
        Runnable draw;
        void renderPage(String title,String sub){}
        final Rows body=new Rows();
        int captures,restores;
        Object tvInitialFocus;
        void capture(){captures++;}
        void restore(Screen page){require(page==current,"restored wrong screen");restores++;}
        // ROWS
        final TimerQueue ui=IO;
        Screen current=new Screen();
        Object root,mobileShell;
        Runnable libraryResume;
        final Cms.Config config=new Cms.Config();
        boolean foreground=true,privateMode;
        Object player,playingBookmark;
        MainActivity inlinePlayer;
        boolean available(Cms.Site site){return true;}
        boolean isDestroyed(){return false;}
        boolean isFinishing(){return false;}
        File getNoBackupFilesDir(){return new File(".");}
        void savePlaybackHistory(boolean flag){throw new AssertionError();}
        void flushHistoryProgress(){throw new AssertionError();}
        void runOnUiThread(Runnable work){work.run();}
        void applyBackgroundHomeDataSync(String why,boolean force){}
        void toast(String label){}
    }
}
