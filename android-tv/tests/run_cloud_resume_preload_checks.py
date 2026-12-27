"""Run the production cold resume path with deterministic account and SQLite stand-ins."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / "src/main/java/com/cloud/movie/tv"
jar = root / "tests/lib/json-20240303.jar"
text = (src / "ViewingLibrary.java").read_text("utf8")


def section(first, end):
    left = text.index(first)
    return text[left:text.index(end, left)]


lifecycle = section("    static void foreground(MainActivity", "    static boolean pinned(")
readers = section("    private static volatile TvManagedResumeBindings resumeBindings;", "    // Automatic failover")
plain = section("    private static boolean plainActive(", "    private String knownSeries(")
assert "SQLiteDatabase" not in readers.split("static List<WatchHistory.Entry> resumeHistory", 1)[1]
assert "SQLiteDatabase.OPEN_READONLY" in readers

fixture = r"""
package com.cloud.movie.tv;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

class ViewingLibrary {
    static final Thread main = Thread.currentThread();
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    static int assertions;
    static void verify(boolean ok) {
        if (!ok) throw new AssertionError("failed at " + (assertions+1));
        assertions++;
    }
    static class MainActivity {
        volatile String owner = "a";
        volatile long generation = 1;
        volatile boolean enabled = true;
        final Raw raw = new Raw();
        int scheduled;
        File getNoBackupFilesDir() {
            verify(Thread.currentThread()!=main);
            return new File(".");
        }
    }
    static class Raw {
        Set<String> excluded = new HashSet<>();
        long getLong(String k,long fallback) { return System.currentTimeMillis(); }
        boolean contains(String k) { return false; }
        boolean getBoolean(String k,boolean f) { return excluded.contains(k); }
        Map<String,?> getAll() {
            if(Thread.currentThread()==main)throw new AssertionError("UI preference scan");
            return Collections.emptyMap();
        }
    }
    static class SQLiteDatabase implements AutoCloseable {
        static final int OPEN_READONLY = 1;
        static int opened, closed;
        static Runnable onClose;
        static boolean corrupt;
        static SQLiteDatabase openDatabase(String p, Object f, int mode) {
            verify(Thread.currentThread()!=main && mode==OPEN_READONLY && p.endsWith("library-a.db"));
            opened++;
            return new SQLiteDatabase();
        }
        Cursor rawQuery(String q,String[] args) {
            verify(q.contains("kind='source'"));
            return new Cursor();
        }
        public void close() {
            closed++;
            if (onClose!=null)onClose.run();
        }
    }
    static class Cursor implements AutoCloseable {
        int i=-1;
        String[][] rows={
            {"primary\nmovie\nmain","same","{\"sourceId\":\"A\"}"},
            {"backup\nmovie\nmain","same","{\"sourceId\":\"B\"}"},
            {"disputed\nmovie\nmain","same","{\"sourceId\":\"C\",\"status\":\"disputed\"}"},
            {"season\nmovie\nmain","same","{\"sourceId\":\"D\",\"scope\":{\"kind\":\"season\"}}"},
            {"other\nmovie\nmain","else","{\"sourceId\":\"E\"}"}
        };
        boolean moveToNext(){return ++i<rows.length;}
        String getString(int col) {
            return SQLiteDatabase.corrupt && i==4 && col==2 ? "{" : rows[i][col];
        }
        public void close(){}
    }
    static class WatchHistory {
        static final ExecutorService STORAGE_EXECUTOR = Executors.newSingleThreadExecutor();
        static class Entry {
            String id="movie", site, cloudMedia="same", cloudEdition="main", cloudEpisode="ep-1", cloudMapping="";
            Entry(String site){this.site="ct@a@ct_"+site;}
        }
    }
    static class Cms {
        static class Site { String key="ct@a@ct_primary"; }
        static class Video { String id="movie"; }
    }
    static class CloudTvManagedSites { static boolean managed(MainActivity a,Cms.Site site){return true;} }
    static class LibraryWire {
        static String line(String site,String owner){return site.substring(("ct@"+owner+"@ct_").length());}
        static boolean safe(String id,int limit){return !id.isEmpty();}
    }
    static boolean compatibleCloudMetadata(WatchHistory.Entry entry,Cms.Video video){return true;}
    final MainActivity a;
    final Raw raw;
    final String owner, setting, prefix, pending="test.";
    final long generation;
    ViewingLibrary(MainActivity host){
        a=host; raw=a.raw;owner=a.owner;generation=a.generation;
        prefix="ct@"+owner+"@ct_";setting="library."+owner+".";
    }
    boolean enabled(){return a.enabled;}
    void schedule(long delay){a.scheduled++;}
    void schedule(long delay,boolean autoRead){verify(autoRead);schedule(delay);}
    void check() throws IOException {
        if(!a.owner.equals(owner)||generation!=a.generation)throw new IOException();
    }
""" + lifecycle + readers + plain + r"""
    static void drain() throws Exception {
        WatchHistory.STORAGE_EXECUTOR.submit(()->{}).get(4,TimeUnit.SECONDS);
        IO.submit(()->{}).get(4,TimeUnit.SECONDS);
    }
    public static void main(String[] args)throws Exception {
        try {
            MainActivity a=new MainActivity();
            Cms.Site site=new Cms.Site();
            Cms.Video v=new Cms.Video();
            WatchHistory.Entry base=new WatchHistory.Entry("primary");
            WatchHistory.Entry backup=new WatchHistory.Entry("backup");
            WatchHistory.Entry foreign=new WatchHistory.Entry("backup");
            foreign.site="ct@b@ct_backup";
            List<WatchHistory.Entry> data=Arrays.asList(base,backup,foreign,
                    new WatchHistory.Entry("disputed"),new WatchHistory.Entry("season"),
                    new WatchHistory.Entry("other"));
            verify(resumeHistory(a,site,v,data).equals(Arrays.asList(base)));
            verify(SQLiteDatabase.opened==0);
            flush(a);drain();
            verify(SQLiteDatabase.opened==0);
            foreground(a);drain();
            verify(SQLiteDatabase.opened==0 && resumeBindings==null);
            verify(new File("library-a.db").createNewFile());
            SQLiteDatabase.corrupt=true;
            foreground(a);drain();
            verify(SQLiteDatabase.opened==1 && SQLiteDatabase.closed==1 && resumeBindings==null);
            SQLiteDatabase.corrupt=false;
            SQLiteDatabase.onClose=()->a.generation++;
            foreground(a);drain();
            verify(SQLiteDatabase.opened==2 && SQLiteDatabase.closed==2 && resumeBindings==null);
            SQLiteDatabase.onClose=null;
            foreground(a);drain();
            verify(SQLiteDatabase.opened==3 && SQLiteDatabase.closed==3 && resumeBindings!=null);
            verify(resumeHistory(a,site,v,data).equals(Arrays.asList(base,backup)));
            a.raw.excluded.add("library.a.excluded.B");
            verify(resumeHistory(a,site,v,data).equals(Arrays.asList(base)));
            a.raw.excluded.clear();
            foreground(a);drain();
            verify(SQLiteDatabase.opened==3);
            a.enabled=false;
            verify(resumeHistory(a,site,v,data).equals(Arrays.asList(base)));
            a.enabled=true;
            a.generation++;
            verify(resumeHistory(a,site,v,data).equals(Arrays.asList(base)));
            a.owner="b";
            verify(resumeHistory(a,site,v,data).isEmpty());
            verify(SQLiteDatabase.opened==3);
            System.out.println("PASS com.cloud.movie.tv offline resume, foreground, stale generation, exclusion and logout");
        }finally{
            IO.shutdownNow();
            WatchHistory.STORAGE_EXECUTOR.shutdownNow();
        }
    }
}
"""

with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "ViewingLibrary.java"
    java.write_text(fixture, "utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", str(jar), "-d", work,
                    str(src / "TvManagedResumeBindings.java"), str(java)], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join([work, str(jar)]),
                    "com.cloud.movie.tv.ViewingLibrary"], check=True, cwd=work, timeout=25)
