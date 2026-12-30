"""Exercise Android viewing conflict dialogs with real code, synthetic records and controlled workers."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

HARNESS = r"""
import java.util.*;
import java.util.concurrent.*;
import java.io.IOException;
import org.json.*;

public class ReviewProbe {
    static final Thread MAIN = Thread.currentThread();
    static int checks;
    static void require(boolean value,String detail) {
        checks++;
        if (!value) throw new AssertionError(detail);
    }
    // Workers really execute off the UI. The test controls when to drain each queue.
    static class Queue {
        final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        final ExecutorService worker;
        Queue(boolean ui) { worker=ui?null:Executors.newSingleThreadExecutor(); }
        void execute(Runnable r) { tasks.add(r); }
        void post(Runnable r) { execute(r); }
        void drain() throws Exception {
            while(!tasks.isEmpty()) {
                Runnable task=tasks.remove();
                if(worker==null) task.run(); else worker.submit(task).get(4,TimeUnit.SECONDS);
            }
        }
    }
    static final Queue IO = new Queue(false), UI = new Queue(true);
    static class WatchHistory { static Queue STORAGE_EXECUTOR = new Queue(false); }
    void drain() throws Exception { WatchHistory.STORAGE_EXECUTOR.drain(); IO.drain(); UI.drain(); }
    static class Host {
        Queue ui=UI;
        Object current=new Object();
        boolean foreground=true;
        ReviewProbe owner;
        ReviewProbe library() throws IOException {owner.check();return owner;}
        boolean isDestroyed(){return false;}
        boolean isFinishing(){return false;}
        void runOnUiThread(Runnable r){ui.post(r);}
        void toast(String msg){require(Thread.currentThread()==MAIN,"worker toast");}
    }
    static class IdentityHold extends Exception { IdentityHold(String text){super(text);} }
    static class SharedPreferences {
        Map<String,Object> data=new HashMap<>();
        int writes;
        boolean fail;
        boolean contains(String k){return data.containsKey(k);}
        String getString(String k,String d){return (String)data.getOrDefault(k,d);}
        boolean getBoolean(String k,boolean d){return (boolean)data.getOrDefault(k,d);}
        int getInt(String k,int d){return (int)data.getOrDefault(k,d);}
        Map<String,?> getAll(){
            require(Thread.currentThread()!=MAIN,"UI scanned the journal");return new HashMap<>(data);
        }
        Editor edit(){return new Editor();}
        class Editor {
            Map<String,Object> draft=new HashMap<>(data);
            Editor putString(String k,String v){draft.put(k,v);return this;}
            Editor putBoolean(String k,boolean v){draft.put(k,v);return this;}
            Editor remove(String k){draft.remove(k);return this;}
            void apply(){
                require(Thread.currentThread()!=MAIN,"UI saved the journal");
                require(Thread.holdsLock(SharedPreferences.this),"journal write not locked");
                data=draft;writes++;
            }
            boolean commit(){if(fail)return false;apply();return true;}
        }
    }
    static class WorkerPreferences {
        static boolean persist(SharedPreferences.Editor editor){return editor.commit();}
    }
    static class DIALOG {
        interface Click{void choose(Object d,int which);}
        Click next;
        static Click current;
        static String[] labels;
        static String message,title;
        DIALOG(Host a){require(Thread.currentThread()==MAIN,"worker dialog");}
        DIALOG setTitle(String text){title=text;return this;}
        DIALOG setMessage(String text){message=text;return this;}
        DIALOG setItems(String[] values,Click c){labels=values;next=c;return this;}
        DIALOG setNegativeButton(String label,Click c){return this;}
        DIALOG setPositiveButton(String label,Click c){next=c;return this;}
        void show(){current=next;}
        static void click(int index){Click f=current;current=null;f.choose(null,index);}
    }
    Host a=new Host();
    SharedPreferences raw=new SharedPreferences();
    Object writeLock=raw;
    String setting="owner.",pending=setting+"edit.";
    String key=pending+"progress.title.ep-1",sample="sample.title",sourceKey=pending+"sourceChoice.s";
    long revision=18;
    boolean valid=true,allowed=true;
    int syncs;
    long cursor(){return revision;}
    boolean enabled(){return allowed;}
    void check()throws IOException{if(!valid)throw new IOException();}
    String sampleKey(String site,String id){return "sample."+id;}
    String key(String type,String site,String id){return type+"."+site+"."+id;}
    String editionOption(String line,String vod){return line+"."+vod;}
    void runAndNotify(Runnable updated){require(Thread.currentThread()==MAIN,"worker refresh");syncs++;}
    void schedule(int delay){syncs++;}
    void EDITOR(JSONObject op,long observed,boolean split,Runnable done){throw new AssertionError("unexpected action");}
    String row(int pos) throws Exception {
        return new JSONObject().put("type","progress").put("conflict","changed").put("row",
            new JSONObject().put("id","title").put("episode","第1集").put("site","line")
                .put("position",pos).put("title","Synthetic")).toString();
    }
    String checkpoint(int episode,int position) throws Exception {
        return new JSONObject().put("ep","ep-"+episode).put("row",new JSONObject().put("position",position)
                .put("site","line").put("id","title").put("episode","第"+episode+"集")).toString();
    }
    void reset()throws Exception{
        raw=new SharedPreferences();
        writeLock=raw;
        syncs=0;allowed=valid=true;
        DIALOG.current=null;DIALOG.labels=null;DIALOG.title=DIALOG.message=null;
        raw.data.put(setting+"wire",2);
        raw.data.put(key,row(24000));raw.data.put(sample,checkpoint(1,24000));
        raw.data.put(setting+"play."+key,"local");raw.data.put("other.account","unrelated");
    }
    void choose(int i){DIALOG.click(i);}
    void progress()throws Exception{progressChoices(null);require(DIALOG.current==null,"synchronous UI query");drain();}
    void review(int which)throws Exception{
        JSONObject v=new JSONObject().put("_rev",11).put("lineId","line").put("sourceId","s")
                .put("mediaId","movie").put("vodId","vod");
        sourceActions(v,"Synthetic",a.current,cursor(),null);choose(which);
    }
    void unchanged(String message){require(raw.writes==0 && syncs==0,message);}
    int selected=-1;
    static void accountAction(Host host,int action,Runnable updated){host.owner.selected=action;}
    class Menu {
        List<String> labels=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        int shown;
        Menu(){
            selected=-1;a.owner=ReviewProbe.this;
            addHistoryActions(a,null,labels,actions,()->{
                require(Thread.currentThread()==MAIN,"worker displayed menu");
                require(labels.size()==actions.size(),"orphan menu item");
                shown++;
            });
        }
        int index(String label){for(int i=0;i<labels.size();i++)if(labels.get(i).startsWith(label))return i;return -1;}
        void select(String label){require(index(label)>=0,"missing "+label);actions.get(index(label)).run();}
    }
    void menus() throws Exception {
        reset();valid=false;Menu menu=new Menu();drain();
        require(menu.shown==1&&menu.labels.isEmpty(),"signed-out access");
        reset();allowed=false;menu=new Menu();drain();
        require(menu.shown==1&&menu.labels.size()==1&&menu.index("恢复已暂停")==0,"paused menu");
        allowed=true;menu.select("恢复已暂停");require(selected==-1,"old resume action toggled sync");
        reset();allowed=false;menu=new Menu();menu.select("恢复已暂停");
        require(selected==0,"paused account cannot explicitly resume");
        reset();raw.data.remove(key);raw.data.put(setting+"status","最近同步成功");
        raw.data.put("other.edit.favorite.x",row(500));raw.data.put(setting+"wire",1);
        menu=new Menu();drain();
        require(menu.shown==1&&menu.index("立即同步 · 最近同步成功")==0&&menu.index("其他冲突")==-1,
                "wrong status or another account included");
        require(menu.index("来源绑定")==-1&&menu.index("关闭观影同步")==-1,"disabled feature");
        unchanged("menu caused a sync");
        menu.select("立即同步");require(selected==1,"manual sync not reachable");
        reset();raw.data.remove(key);raw.data.put(setting+"status","未同步，已保留本地数据");menu=new Menu();drain();
        require(menu.index("立即同步 · 未同步，已保留本地数据")==0,"missing failure status");
        reset();menu=new Menu();drain();
        require(menu.index("立即同步 · 1 项冲突待处理")==0&&menu.index("其他冲突")==-1,
                "single episode offered for bulk discard");
        menu.select("处理单集续播冲突");require(selected==4,"episode choice disabled");
        menu.select("来源绑定");require(selected==6,"source review disabled");
        menu.select("合并本机离线记录");require(selected==2,"offline merge disabled");
        allowed=false;menu.select("立即同步");require(selected==2,"late menu resumed paused account");
        reset();Menu stale=new Menu();menu=new Menu();drain();
        require(stale.shown==0&&menu.shown==1,"rapid taps opened duplicate menus");
        reset();menu=new Menu();a.current=new Object();drain();require(menu.shown==0,"page changed during scan");
        reset();menu=new Menu();allowed=false;drain();require(menu.shown==0,"paused during scan");
        reset();menu=new Menu();valid=false;drain();require(menu.shown==0,"logged out during scan");
        reset();String favorite=pending+"favorite.title";
        raw.data.put(favorite,new JSONObject(row(0)).put("type","favorite").toString());
        menu=new Menu();drain();
        require(menu.index("立即同步 · 2 项冲突待处理")==0&&menu.index("其他冲突 · 逐项核对（1 项）")>0,
                "separate counts for history and other conflicts");
        menu.select("其他冲突");drain();unchanged("bulk choice without confirmation");
        require(DIALOG.current!=null,"no conflict picker");choose(0);
        require(DIALOG.current!=null&&DIALOG.message.contains("仅放弃这项"),"no per-item confirmation");DIALOG.current=null;
        menu.select("其他冲突");drain();choose(0);choose(0);drain();
        require(!raw.contains(favorite)&&raw.contains(key)&&raw.contains(sample)&&syncs==1,
                "non-episode decision removed episode or automatic loop");
    }
    void individualOthers()throws Exception {
        String first=pending+"favorite.a",second=pending+"favorite.b";
        for(int change=0;change<5;change++){
            reset();
            String one=new JSONObject(row(0)).put("type","favorite").put("remove",true).toString();
            String two=new JSONObject(row(0)).put("type","favorite").put("remove",false).toString();
            raw.data.put(first,one);raw.data.put(second,two);
            otherChoices(null);require(DIALOG.current==null,"UI read conflicts synchronously");drain();
            require(DIALOG.labels.length==2&&DIALOG.labels[0].contains("取消收藏")
                    &&DIALOG.labels[1].contains("添加收藏"),"favorite intents not distinguished");
            choose(0);unchanged("selecting a record discarded conflict");
            if(change==0){DIALOG.current=null;unchanged("cancel changed journal");continue;}
            if(change==1)raw.data.put(first,new JSONObject(one).put("at",2).toString());
            if(change==2)revision++;
            if(change==3)valid=false;
            choose(0);drain();
            if(change<4)unchanged("stale individual confirmation changed journal");
            else require(!raw.contains(first)&&two.equals(raw.getString(second,null))
                    &&raw.contains(key)&&raw.contains(sample)&&syncs==1,"individual choice consumed other conflicts");
        }
        reset();otherChoices(null);a.current=new Object();drain();
        require(DIALOG.current==null,"other picker survived page change");
        reset();otherChoices(null);allowed=false;drain();
        require(DIALOG.current==null,"other picker survived sync pause");
    }
    void run()throws Exception {
        menus();
        individualOthers();
        reset();JSONObject labeled=new JSONObject(raw.getString(key,null));
        labeled.getJSONObject("row").put("cloudEdition","cut");
        labeled.put("TARGET_FIELD","s02-e1").put("conflict","identity_conflict");
        raw.data.put(key,labeled.toString());progress();
        require(DIALOG.labels[0].contains("cut")&&DIALOG.labels[0].contains("s02-e1")
                &&DIALOG.labels[0].contains("来源归属"),"conflict label omitted edition, canonical episode or reason");
        for(String field:new String[]{"position","duration","updated","cloudEdition","cloudMedia"}){
            reset();JSONObject newer=new JSONObject(raw.getString(sample,null)),r=newer.getJSONObject("row");
            r.put(field,field.startsWith("cloud")?"another":r.optLong(field)+1);
            raw.data.put(sample,newer.toString());progress();choose(0);choose(0);drain();
            require(!raw.contains(key)&&!raw.contains(sample)&&raw.data.containsValue(newer.toString()),
                    "old confirmation erased or reactivated newer sample: "+field);
            progress();require(DIALOG.labels.length==1&&DIALOG.labels[0].contains("本机暂存"),"retained sample inaccessible");
            choose(0);require(DIALOG.message.contains("不会自动续播或上传"),"missing local-only notice");
            choose(0);drain();require(!raw.data.containsValue(newer.toString())&&syncs==1,"cleanup changed sync state");
        }
        reset();progress();raw.data.put(key,row(73000));choose(0);choose(0);drain();
        unchanged("newer progress removed before selection");
        reset();progress();choose(0);raw.data.remove(key);choose(2);drain();
        unchanged("removed conflict resurrected");
        reset();progress();choose(0);choose(2);raw.data.put(sample,checkpoint(1,44000));drain();
        unchanged("newer playback replaced by restart");
        reset();progress();choose(0);choose(2);revision++;drain();
        unchanged("stale remote revision");
        reset();progress();choose(0);choose(1);allowed=false;drain();
        unchanged("edit during opt-out");
        reset();progress();valid=false;choose(0);
        require(DIALOG.current==null,"stale menu crossed accounts");
        reset();progress();choose(0);choose(2);valid=false;drain();unchanged("late restart crossed accounts");
        reset();progressChoices(null);a.current=new Object();drain();
        require(DIALOG.current==null,"menu after page change");
        reset();raw.data.put(sample,checkpoint(2,35000));progress();choose(0);choose(0);drain();
        require(!raw.contains(key)&&!raw.contains(setting+"play."+key)&&raw.contains(sample),"adopt removed another episode");
        require("unrelated".equals(raw.getString("other.account",null))&&syncs==1,"wrong owner");
        reset();progress();choose(0);choose(0);drain();
        require(!raw.contains(key)&&!raw.contains(sample)&&syncs==1,"adopt retained stale sample");
        for(int i=1;i<=2;i++){
            reset();progress();choose(0);choose(i);drain();
            JSONObject edit=new JSONObject(raw.getString(key,null));
            require(!edit.has("conflict")&&edit.getBoolean("seek")&&edit.getLong("observed")==revision,"missing decision");
            require(edit.getString("explicit").equals(i==1?"takeover":"restart")
                    &&edit.getJSONObject("row").getInt("position")== (i==1?24000:0)
                    && !raw.contains(sample)&&syncs==1,"wrong resume intent");
        }
        String offline=pending+"favorite.title",other=pending+"favorite.other";
        String removed=new JSONObject(row(0)).put("type","favorite").put("local",true).put("remove",true).toString();
        String restored=new JSONObject(removed).put("remove",false).toString();
        reset();raw.data.put(offline,removed);confirmOfflineMerge(null);drain();
        raw.data.put(offline,restored);choose(0);drain();
        unchanged("offline removal overwritten while confirming");
        require(restored.equals(raw.getString(offline,null)),"restored favorite lost");
        reset();raw.data.put(offline,removed);confirmOfflineMerge(null);drain();
        raw.data.put(other,restored);choose(0);drain();
        JSONObject queued=new JSONObject(raw.getString(offline,null));
        require(queued.getBoolean("remove")&&!queued.getBoolean("local")&&queued.has("conflict")
                &&restored.equals(raw.getString(other,null))&&syncs==1,"wrong merge scope");
        reset();raw.data.put(offline,removed);otherChoices(null);drain();choose(0);choose(0);valid=false;drain();
        unchanged("individual resolution crossed account after confirmation");
        reset();raw.data.put(offline,removed);otherChoices(null);drain();choose(0);choose(0);raw.data.put(offline,restored);drain();
        unchanged("individual resolution replaced a newer edit after confirmation");
        reset();raw.data.put(offline,removed);otherChoices(null);drain();choose(0);raw.fail=true;choose(0);drain();
        unchanged("storage failure reported successful resolution");
        reset();String history=pending+"history.mapped-season";
        raw.data.put(history,new JSONObject(row(0)).put("type","history").toString());
        otherChoices(null);drain();choose(0);choose(0);drain();
        require(raw.getBoolean(setting+"seen.history.mapped-season",false)&&!raw.contains(history)
                &&raw.contains(sample)&&raw.contains(key),"mapped history marked the wrong season or discarded progress");
        reset();String pin=pending+"pin.show";raw.data.put(pin,new JSONObject(row(0)).put("type","pin").toString());
        otherChoices(null);drain();choose(0);choose(0);drain();
        require(!raw.contains(setting+"seen.history.line.title")&&!raw.contains(pin),"pin changed history ownership");
        reset();review(0);DIALOG.current=null;drain();unchanged("cancel had effects");
        reset();review(0);valid=false;choose(0);drain();unchanged("stale user action");
        reset();review(0);choose(0);revision++;drain();unchanged("source changed after confirm");
        reset();review(2);choose(0);raw.data.put(sourceKey,"offline review");drain();
        unchanged("existing offline review overwritten");
        reset();review(1);choose(0);allowed=false;drain();unchanged("disabled during review");
        reset();review(2);raw.fail=true;choose(0);drain();unchanged("failed review reported success");
        for(int j=0;j<3;j++){
            reset();review(j);choose(0);unchanged("saved on UI");drain();
            JSONObject edit=new JSONObject(raw.getString(sourceKey,null));
            require(edit.getString("action").equals(new String[]{"disputeSource","confirmSource","unlinkSource"}[j])
                    &&edit.getLong("observed")==revision&&edit.getJSONObject("row").getLong("sourceRevision")==11,"wrong review");
            require(raw.getBoolean(setting+"excluded.s",false)==(j!=1)&&syncs==1,"wrong exclusion");
        }
        System.out.println("PASS "+getClass().getPackage().getName()+" ("+checks+" checks)");
    }
    public static void main(String[]args)throws Exception{
        try { new ReviewProbe().run(); } finally {
            IO.worker.shutdownNow();WatchHistory.STORAGE_EXECUTOR.worker.shutdownNow();
        }
    }
}
"""


def run(tv):
    root = ROOT / ("android-tv" if tv else "android-mobile")
    package = "com.cloud.movie" + (".tv" if tv else "")
    src = root / "src/main/java" / package.replace(".", "/")
    library = (src / "ViewingLibrary.java").read_text("utf8")

    def between(start, stop):
        i = library.index(start)
        return library[i:library.index(stop, i)]

    if tv:
        worker = between("    private interface ChoiceWrite ", "    private void runAndNotify(")
        stop = "    private void checkSourceEdit("
    else:
        worker = between("    private interface LocalEdit ", "    private void manageSources(")
        stop = "    private JSONObject sourceForEdit("
    assert "if(i==1){s.manualProgressSync(updated)" in "".join(library.split())
    # The Android session constructor is the only host-specific part of the menu.
    menu = between("    private static long historyMenuRequest;", "    static void show(MainActivity")
    menu = menu.replace("new ViewingLibrary(a)", "a.library()")
    menu = menu.replace("ViewingLibrary", "ReviewProbe").replace("MainActivity", "Host")
    first = "    private static String otherChoiceLabel(" if tv else "    private static String conflictReason("
    retained = (between("    private void keepCheckpoint(", "    private boolean sameSampleScope(") if tv else
                between("    private void retainSample(", "    private boolean stage("))
    methods = (menu + worker + between("    private boolean sourceScreen(", stop)
               + retained + between(first, "    private static final class Rejected"))
    harness = HARNESS.replace("DIALOG", "TvWebsiteDialog" if tv else "MobileWebsiteDialog")
    harness = harness.replace("EDITOR", "sourceEditor" if tv else "editSource")
    harness = harness.replace("TARGET_FIELD", "sampleTarget" if tv else "capturedEpisode")
    jar = root / "tests/lib/json-20240303.jar"
    with tempfile.TemporaryDirectory(prefix="viewing-ui-") as tmp:
        path = Path(tmp) / "ReviewProbe.java"
        path.write_text("package " + package + ";\n" + harness.rstrip()[:-1] + methods + "}\n", "utf8")
        subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", jar, "-d", tmp,
                        path, src / "LibraryWire.java"], check=True)
        subprocess.run([BIN / "java", "-cp", tmp + os.pathsep + str(jar),
                        package + ".ReviewProbe"], check=True, timeout=30)


if __name__ == "__main__":
    run(False)
    run(True)
