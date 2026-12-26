"""Replay production TV history confirmations on controlled UI, storage and library queues."""
from pathlib import Path
import os
import subprocess
import tempfile
from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

src = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie/tv"
library = (src / "ViewingLibrary.java").read_text("utf8")


def methods(start, end):
    at = library.index("    private " + start)
    return library[at:library.index("    " + end, at)]


production = (methods("void manualProgressSync(", "private void syncNow(")
              + methods("interface ChoiceWrite ", "private void runAndNotify(")
              + methods("void keepCheckpoint(", "private boolean sameSampleScope(")
              + methods("void confirmHistory(", "static boolean missing(")
              + methods("void progressChoices(", "private void resolve("))

fixture = r"""
import java.io.*;
import java.util.*;
import org.json.*;
public class OrderProbe {
    static class Queue {
        Deque<Runnable> tasks=new ArrayDeque<>();
        void execute(Runnable r){tasks.add(r);}
        void post(Runnable r){execute(r);}
        void drain(){
            Queue previous=active;
            active=this;
            try {while(!tasks.isEmpty()) tasks.remove().run();} finally {active=previous;}
        }
    }
    static Queue IO=new Queue(),ui=new Queue(),active=ui;
    static class WatchHistory {static Queue STORAGE_EXECUTOR=new Queue();}
    static void must(boolean pass,String detail){if(!pass)throw new AssertionError(detail);}
    static class Host {
        Queue ui=OrderProbe.ui;
        boolean privateMode;
        Object player,playingBookmark,current=new Object();
        boolean isFinishing(){return false;}
        boolean isDestroyed(){return false;}
        int writes,toasts;
        void toast(String message){must(active==ui,"worker toast");toasts++;}
        void savePlaybackHistory(boolean force){
            must(force && active==ui,"player access outside UI");
            WatchHistory.STORAGE_EXECUTOR.execute(()->writes++);
        }
    }
    static class LibraryWire {
        static int n;
        static String uuid(){return Integer.toString(++n);}
        static String episode(JSONObject row){return row.optString("episode");}
    }
    static class WorkerPreferences {
        static boolean persist(SharedPreferences.Editor editor){editor.apply();return true;}
    }
    String key(String kind,String site,String id){return kind+"."+site+"."+id;}
    static class SharedPreferences {
        Map<String,String> state=new HashMap<>();
        int scans,writes;
        Map<String,String> getAll(){must(active==IO,"UI scanned pending entries");scans++;return new HashMap<>(state);}
        boolean contains(String k){return state.containsKey(k);}
        String getString(String k,String d){return state.getOrDefault(k,d);}
        Editor edit(){must(active==IO,"UI created editor");return new Editor();}
        class Editor {
            Map<String,String> next=new HashMap<>(state);
            Editor putString(String key,String value){next.put(key,value);return this;}
            Editor remove(String key){next.remove(key);return this;}
            void apply(){must(active==IO,"write outside IO");state=next;writes++;}
        }
    }
    static class TvWebsiteDialog {
        interface Click {void onClick(Object dialog,int index);}
        static Click current;
        Click next;
        TvWebsiteDialog(Host host){must(active==ui,"worker opened dialog");}
        TvWebsiteDialog setTitle(String title){return this;}
        TvWebsiteDialog setMessage(String message){return this;}
        TvWebsiteDialog setNegativeButton(String title,Click c){return this;}
        TvWebsiteDialog setPositiveButton(String title,Click c){next=c;return this;}
        TvWebsiteDialog setItems(String[] labels,Click c){next=c;return this;}
        void show(){current=next;}
        static void choose(int i){Click c=current;current=null;c.onClick(null,i);}
    }
    Host a=new Host();
    SharedPreferences raw=new SharedPreferences();
    String pending="p.",setting="s.";
    boolean valid=true,enabled=true,remaining;
    int syncs,samples,revision=12;
    int cursor(){return revision;}
    void check()throws Exception{if(!valid)throw new IOException();}
    boolean enabled(){return enabled;}
    boolean hasWork(){must(active==IO,"UI checked work");return remaining;}
    void schedule(long delay){syncs++;}
    String sampleKey(String site,String id){return site+id;}
    void runAndNotify(Runnable updated){must(active==ui,"UI refresh outside UI");syncs++;}
    void syncNow(Runnable updated){runAndNotify(updated);}
    void submitCurrentSample(){
        must(active==WatchHistory.STORAGE_EXECUTOR && a.writes==1,"manual sample out of order");
        samples++;
    }
    void drain(){WatchHistory.STORAGE_EXECUTOR.drain();IO.drain();ui.drain();}

    void run() throws Exception {
        WatchHistory.STORAGE_EXECUTOR.execute(()->a.writes++);
        manualProgressSync(null);
        must(samples==0 && syncs==0,"manual sync was inline");
        drain();
        must(samples==1 && syncs==1,"no sample promotion");
        a.player=a.playingBookmark=new Object();
        manualProgressSync(null);
        ui.drain();
        must(syncs==1,"sync raced decoder checkpoint");
        drain();
        must(samples==1 && syncs==2 && a.writes==2,"live sample mismatch");
        String key="p.progress.1";
        String initial=new JSONObject().put("conflict",true).put("row",new JSONObject()
            .put("position",65432).put("site","site").put("id","id")).toString();
        raw.state.put(key,initial);
        progressChoices(null);
        must(raw.scans==0 && IO.tasks.isEmpty(),"query ran before storage barrier");
        drain();
        raw.state.put(key,initial+" ");
        TvWebsiteDialog.choose(0);TvWebsiteDialog.choose(0);
        drain();
        must(raw.writes==0 && a.toasts==1 && syncs==2,"replaced conflict was deleted");
        progressChoices(null);drain();
        TvWebsiteDialog.choose(0);TvWebsiteDialog.choose(2);
        must(raw.writes==0,"restart was inline");
        drain();
        JSONObject choice=new JSONObject(raw.state.get(key));
        must(raw.writes==1 && choice.getJSONObject("row").getLong("position")==0
            && "restart".equals(choice.getString("explicit")) && syncs==3,"restart lost intent");
        raw.state.put("s.cursor","12");
        confirmHistory("history","clear",null,12,null);
        TvWebsiteDialog.choose(0);
        WatchHistory.STORAGE_EXECUTOR.drain();
        valid=false; IO.drain();ui.drain();
        must(raw.writes==1 && a.toasts==1 && syncs==3,"old confirmation crossed login");
        valid=true;
        confirmHistory("history","clear",null,12,null);TvWebsiteDialog.choose(0);
        revision++;drain();
        must(raw.writes==1 && a.toasts==2,"stale clear");
        confirmHistory("history","clear",null,13,null);TvWebsiteDialog.choose(0);
        WatchHistory.STORAGE_EXECUTOR.execute(()->remaining=true);
        drain();
        must(raw.writes==1,"cleared with pending work");
        remaining=false;
        confirmHistory("history","clear",null,13,null);TvWebsiteDialog.choose(0);drain();
        must(raw.writes==2 && syncs==4,"clear dispatch");
        raw.state.put(key,initial);progressChoices(null);
        WatchHistory.STORAGE_EXECUTOR.drain();IO.drain();
        a.current=new Object();ui.drain();
        must(TvWebsiteDialog.current==null,"stale choice shown after navigation");
        System.out.println("PASS TV history writer ordering, manual sample, conflict version, restart, stale account, revision and navigation");
    }
    public static void main(String[] args)throws Exception{new OrderProbe().run();}
"""

with tempfile.TemporaryDirectory(prefix="tv-history-order-") as tmp:
    probe = Path(tmp) / "OrderProbe.java"
    probe.write_text(fixture + production + "}\n", encoding="utf8")
    jar = str(ensure_json_jar())
    subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", jar, "-d", tmp, probe], check=True)
    subprocess.run([tool("java"), "-cp", tmp + os.pathsep + jar, "OrderProbe"], check=True)
