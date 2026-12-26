"""Exercise production TV preference ordering and LAN receipts with in-memory I/O."""
from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import resolve_jdk_bin, SUFFIX
from java_dependencies import ensure_json_jar

root = Path(__file__).resolve().parents[2]
src = root / "android-tv/src/main/java/com/cloud/movie/tv"
jdk, json = resolve_jdk_bin(), ensure_json_jar()


def source(name):
    return (src / (name + ".java")).read_text("utf-8")


def between(text, start, end):
    i = text.index(start)
    return text[i:text.index(end, i)]


picker = source("SourcePicker")
activity = source("MainActivity")
receiver = source("CloudTvTvReceiver")
mobile = source("MobileShell")
home = source("HomeScreen")
assert activity.index("clearRecoveredCrashSite(prefs)") < activity.index("pendingStartupHome =")
assert "loadStartupSources(priorBootCrashes);" in activity
assert mobile.rindex("a.submitPage(", 0, mobile.index("commitLoadingSite(a, siteSnapshot.key)")) > mobile.index("final boolean guardHome")
assert mobile.index("commitLoadingSite(a, siteSnapshot.key)") < mobile.index("SourceEngine eng = a.engine(siteSnapshot)")
for invocation in home.split("commitLoadingSite(a, reqSite.key);")[1:]:
    assert invocation.index("libraryEngine(reqSite)") < 300
assert home.count("commitLoadingSite(a, reqSite.key);") == 2

looper = """package android.os;
public final class Looper {
    private final Thread main=Thread.currentThread();
    private static final Looper singleton=new Looper();
    public static Looper getMainLooper(){return singleton;}
    public Thread getThread(){return main;}
}
"""
preferences = """package android.content;
import java.util.*;
public class SharedPreferences {
    public final Map<String,Object> values=new HashMap<>();
    public final Map<String,Object> disk=new HashMap<>();
    public boolean fail;
    public int writes;
    public Runnable during;
    public Map<String,Object> getAll(){return new HashMap<>(values);}
    public boolean getBoolean(String k,boolean d){return (Boolean)values.getOrDefault(k,d);}
    public String getString(String k,String d){return (String)values.getOrDefault(k,d);}
    public Editor edit(){return new Editor();}
    public class Editor {
        Map<String,Object> changes=new HashMap<>();
        public Editor putString(String k,String v){changes.put(k,v);return this;}
        public Editor putBoolean(String k,boolean v){changes.put(k,v);return this;}
        public Editor remove(String k){changes.put(k,null);return this;}
        public void apply(){changes.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});}
        public boolean commit(){
            if (Thread.currentThread()==android.os.Looper.getMainLooper().getThread())
                throw new AssertionError("main-thread commit");
            writes++;
            apply(); // Android can publish memory changes before a failed disk write.
            Runnable hook=during;during=null;
            if(hook!=null)hook.run();
            if(fail)return false;
            disk.clear();disk.putAll(values);return true;
        }
    }
}
"""
bridge = source("CloudTvLanBridge").split("    static void retry(")[0] + """
    static void retry(MainActivity a){} // Tests trigger pending retries explicitly.
}
"""
probe = r'''package com.cloud.movie.tv;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import android.content.SharedPreferences;
import org.json.JSONObject;
class Prefs {static final String LOADING_SITE="loading", SELECTED_SITE="selected", PREFERRED_SITE="preferred";}
class MarcoRemoteCodec {static boolean isValidUuid(String s){return s.equals("client");}}
class Loop {
    final Queue<Runnable> tasks=new ConcurrentLinkedQueue<>();
    void post(Runnable r){tasks.add(r);}
    void execute(Runnable r){post(r);}
    void drain(){for(Runnable r;(r=tasks.poll())!=null;)r.run();}
}
class MainActivity {
    int generation,toasts,opens;
    boolean privateMode,foreground=true;
    final Loop ui=new Loop();
    final SharedPreferences prefs=new SharedPreferences(), links=new SharedPreferences(), receipts=new SharedPreferences();
    SharedPreferences getSharedPreferences(String name,int mode){
        return name.equals("cloudtv_tv_receipts")?receipts:links;
    }
    void runOnUiThread(Runnable r){ui.post(r);}
    boolean isFinishing(){return false;} boolean isDestroyed(){return false;}
    void toast(String msg){toasts++;}
}
class CloudTvTvStation {
    static final CloudTvTvStation instance=new CloudTvTvStation();
    int generation=1,acks,deletes;
    static CloudTvTvStation of(MainActivity a){return instance;}
    String accountScope(){return "account";}
    long generation(){return generation;}
    String service(){return "station";}
    static String checkedOrigin(String s){return s;}
    void assertGeneration(long n){if(n!=generation)throw new IllegalStateException("switched");}
    CloudTvTvStation api(long gen,String path,String method,JSONObject body,Object other) {
        assertGeneration(gen);
        if(path.endsWith("/ack"))acks++;
        if(method.equals("DELETE"))deletes++;
        return this;
    }
    void ok(){}
    JSONObject object(){return new JSONObject().put("expiresAt",Long.MAX_VALUE).put("code","test").put("tvId","tv");}
}
class CloudTvTvReceiver {
    static final Loop ui=new Loop(), io=new Loop();
    static class Pending {
        int gen;long ownerGen=1,expires=Long.MAX_VALUE,lastRenew;
        String journal="receipt", id="message", lease="lease";
    }
    static Pending pending;
    static void cancelForPairRevocation(MainActivity a){}
    static CloudTvTvStation service(MainActivity a){return CloudTvTvStation.instance;}
    static boolean valid(MainActivity a,int g){return g==a.generation;}
    static void done(MainActivity a,Pending p,String status){pending=null;}
    static void start(MainActivity a,Pending p){a.opens++;}
}
public class Check extends CloudTvTvReceiver {
    AUTHORIZE
    TERMINAL
    static final AtomicLong SITE_PERSIST_SEQ=new AtomicLong();
    static final Loop SITE_PERSIST_EXECUTOR=new Loop();
    PICKER
    RECOVER
    LOADING
    static int n;
    static void check(boolean ok,String title){if(!ok)throw new AssertionError(title);n++;}
    static void worker(Runnable r)throws Exception{
        FutureTask<Void> work=new FutureTask<>(r,null);
        Thread t=new Thread(work,"worker");t.setDaemon(true);t.start();
        work.get(3,TimeUnit.SECONDS);
    }
    static void issue(MainActivity a,boolean expected) {
        boolean accepted=false;
        try{CloudTvLanBridge.issue(a,"client","station");accepted=true;}catch(Exception blocked){}
        check(accepted==expected,"ticket result");
    }
    static void flush(MainActivity a,boolean expected) {
        boolean ok=false;
        try{ok=CloudTvLanBridge.flush(a,1);}catch(Exception blocked){}
        check(ok==expected,"revocation flush");
    }
    static void choose(MainActivity a,String key) {
        commitSelectedSiteForCrashGuard(a,key,SITE_PERSIST_SEQ.incrementAndGet(),()->a.opens++);
    }
    static void receipts()throws Exception{
        for(String which:List.of("failed","expired","switched","ok")){
            MainActivity a=new MainActivity();
            CloudTvTvStation s=service(a);s.generation=1;
            Pending p=pending=new Pending();
            a.receipts.fail=which.equals("failed");
            a.receipts.during=()->{
                if(which.equals("expired"))p.expires=0;
                if(which.equals("switched"))s.generation++;
            };
            authorizeStart(a,p);
            check(a.receipts.writes==0 && a.opens==0,"queued");
            worker(io::drain);
            check(a.opens==0 && a.receipts.writes==1,"one durable marker");
            ui.drain();
            check(a.opens==(which.equals("ok")?1:0),"stale push "+which);
            int prior=s.acks;
            worker(()->terminal(a,p,"opened"));
            check(s.acks==prior+(which.equals("ok")?1:0),"stale ACK "+which);
        }
    }
    public static void main(String[] args)throws Exception{
        MainActivity a=new MainActivity();
        boolean refused=false;
        try{WorkerPreferences.persist(a.prefs.edit());}catch(IllegalStateException expected){refused=true;}
        check(refused && a.prefs.writes==0,"worker required");
        choose(a,"first");choose(a,"second");
        check(a.opens==0 && a.prefs.writes==0,"selection not blocked");
        worker(SITE_PERSIST_EXECUTOR::drain);
        check(a.opens==0 && a.prefs.disk.get("selected").equals("second"),"persist before opening");
        a.ui.drain();check(a.opens==1,"only newest opens");
        a.prefs.fail=true;
        choose(a,"failed");worker(SITE_PERSIST_EXECUTOR::drain);a.ui.drain();
        check(a.opens==1 && a.prefs.values.get("selected").equals("second"),"failed selection restored");
        worker(()->{
            boolean refusedPlugin=false;
            try{commitLoadingSite(a,"bad");}catch(IllegalStateException expected){refusedPlugin=true;}
            check(refusedPlugin,"no plugin without recovery marker");
        });
        a.prefs.fail=false;
        a.prefs.edit().putString("preferred","bad\nold").apply();
        worker(()->clearRecoveredCrashSite(a.prefs));
        check("".equals(a.prefs.disk.get("preferred")) && "".equals(a.prefs.disk.get("selected")),"startup recovery");
        choose(a,"stale");worker(SITE_PERSIST_EXECUTOR::drain);a.generation++;a.ui.drain();
        check(a.opens==1,"navigation supersedes pending selection");
        worker(()->flush(a,true));
        check(a.links.writes==0,"idle receiver does not force disk");
        a.links.fail=true;worker(()->issue(a,false));
        check(a.links.values.isEmpty(),"failed issuance rolled back");
        a.links.fail=false;worker(()->issue(a,true));
        check(a.links.disk.containsKey("link.account.client"),"ticket journal durable");
        a.links.fail=true;worker(()->issue(a,false));
        check(a.links.values.containsKey("link.account.client"),"previous link retained");
        a.links.fail=false;a.links.during=()->CloudTvLanBridge.revoke(a,"client");
        worker(()->issue(a,false));
        check(!a.links.values.containsKey("link.account.client"),"revoke while committing");
        a.links.fail=true;worker(()->flush(a,false));
        check(service(a).deletes==0 && CloudTvLanBridge.hasPending(a,1),"failure retains retry");
        a.links.fail=false;worker(()->flush(a,true));
        check(service(a).deletes==1 && !CloudTvLanBridge.hasPending(a,1),"durable retry");
        a.links.during=()->service(a).generation++;
        worker(()->issue(a,false));check(a.links.values.isEmpty(),"switch while committing");
        receipts();
        System.out.println("PASS "+n+" TV worker-only crash marker, revocation, ticket and receipt checks");
    }
}
'''
probe = (probe
         .replace("    PICKER", between(picker, "    private static void commitSelectedSiteForCrashGuard", "    private static final java.util.concurrent.ExecutorService SITE_PERSIST_EXECUTOR"))
         .replace("    RECOVER", between(activity, "    static void clearRecoveredCrashSite(", "    WatchHistory.Persistence historyPersistence()"))
         .replace("    LOADING", between(home, "    private static void commitLoadingSite(", "    void loadHome()"))
         .replace("    AUTHORIZE", between(receiver, "    private static void authorizeStart(", "    private static void start("))
         .replace("    TERMINAL", between(receiver, "    private static void terminal(", "    private static void release(")))
with tempfile.TemporaryDirectory(prefix="tv-worker-prefs-") as tmp:
    files = []
    for name, content in (("Looper",looper),("SharedPreferences",preferences),("CloudTvLanBridge",bridge),("Check",probe)):
        path = Path(tmp) / (name + ".java")
        path.write_text(content, encoding="utf-8")
        files.append(str(path))
    subprocess.run([str(jdk / ("javac"+SUFFIX)), "-encoding","UTF-8","-cp",str(json),"-d",tmp,
                    *files, str(src / "WorkerPreferences.java")], check=True)
    subprocess.run([str(jdk / ("java"+SUFFIX)), "-cp", tmp+os.pathsep+str(json),
                    "com.cloud.movie.tv.Check"], check=True, timeout=20)
