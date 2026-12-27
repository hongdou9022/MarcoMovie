"""CT-91: run real mobile journal and search metrics with delayed services and controlled handovers."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile

tests = Path(__file__).resolve().parent
root = tests.parents[1]
src = Path("android-mobile/src/main/java/com/cloud/movie")
sys.path.insert(0, str(root / "scripts"))
import test_playback_route_stats as ct40

# Extend the shared CT-40 Android fixture locally. No device, network or user preferences.
android = dict(ct40.ANDROID)
android["content/Context"] = android["content/Context"].rstrip("} ") + """
    public Object getSystemService(String key){return null;}
    public ContentResolver getContentResolver(){return new ContentResolver();}
    public SharedPreferences getSharedPreferences(String key,int mode){return null;}
    public BroadcastReceiver receiver;
    public boolean denyReceiver;
    public int registrations;
    public Intent registerReceiver(BroadcastReceiver r,IntentFilter f){
        android.net.ConnectivityManager.call();
        registrations++;
        if(denyReceiver)throw new SecurityException();
        if(receiver!=null)throw new AssertionError("duplicate broadcast receiver");
        receiver=r;return null;
    }
}"""
android["net/Network"] = android["net/Network"].rstrip("} ") + """
    public boolean equals(Object other){return other instanceof Network && id.equals(other.toString());}
    public int hashCode(){return id.hashCode();}
}"""
android["content/BroadcastReceiver"] = "public abstract class BroadcastReceiver {public abstract void onReceive(Context c,Intent i);}"
android["content/IntentFilter"] = "public class IntentFilter {public IntentFilter(String action){}}"
android["content/Intent"] = "public class Intent {}"
android["provider/Settings"] = android["provider/Settings"].replace(
    "return bootCount;", "android.net.ConnectivityManager.call();return bootCount;")
android["net/NetworkCapabilities"] = """public class NetworkCapabilities {
    public static final int NET_CAPABILITY_NOT_METERED=11;
    public boolean hasCapability(int c){return false;}
}"""
android["net/ConnectivityManager"] = """
import java.util.concurrent.*;
public class ConnectivityManager {
    public static final String CONNECTIVITY_ACTION="change";
    public static int uiCalls;
    public static volatile CountDownLatch entered, release;
    public static void call(){
        try {
            if(Thread.currentThread().getName().equals("main")){uiCalls++;Thread.sleep(60);}
            else if(entered!=null){entered.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError();}
        } catch(InterruptedException e){throw new AssertionError(e);}
    }
    public volatile String id="A";
    public boolean metered, deny;
    public String switchDuringRead;
    private void worker(){if(Thread.currentThread().getName().equals("main"))uiMetadata++;}
    public int uiMetadata;
    public volatile int reads;
    public Network getActiveNetwork(){worker();reads++;return id==null?null:new Network(id);}
    public NetworkInfo getActiveNetworkInfo(){
        call();
        if(switchDuringRead!=null){id=switchDuringRead;switchDuringRead=null;}
        return id==null?null:new NetworkInfo();
    }
    public boolean isActiveNetworkMetered(){worker();return metered;}
    public static class NetworkCallback {
        public void onAvailable(Network n){}
        public void onLost(Network n){}
        public void onCapabilitiesChanged(Network n,NetworkCapabilities c){}
    }
    public NetworkCallback callback;
    public int registrations;
    public void registerDefaultNetworkCallback(NetworkCallback cb){
        call();registrations++;if(deny)throw new SecurityException();
        if(callback!=null)throw new AssertionError("duplicate callback");
        callback=cb;
    }
}"""

fixtures = (ct40.FIXTURES.replace("class MainActivity {", """class MainActivity extends android.content.Context {
    public android.content.Context getApplicationContext(){return this;}
    int uiPrefs;
    SharedPreferences search = new SharedPreferences();
""").replace("SharedPreferences getSharedPreferences(String name, int mode){return stats;}", """
    public SharedPreferences getSharedPreferences(String name, int mode){
        if(Thread.currentThread().getName().equals("main"))uiPrefs++;
        return name.contains("search")?search:stats;
    }""").replace("Object getSystemService", "public Object getSystemService")
    .replace("android.content.ContentResolver getContentResolver", "public android.content.ContentResolver getContentResolver")
    .replace("class Cms {", """class Cms {
    List<Video> videos=Collections.emptyList();
    static Cms listing(String x){return new Cms();}
    static Cms jsonListing(JSONObject x){return new Cms();}""")
    .replace("class RequestScope {", """class RequestScope {
    static RequestScope current(){return null;}
    boolean cancelled;"""))
fixtures += """
class CloudTvSession {
    static final CloudTvSession user=new CloudTvSession();
    static CloudTvSession get(android.content.Context c){return user;}
    long epoch;
    String owner="one";
    long generation(){return epoch;}
    String ownerAt(long g){return epoch==g?owner:"";}
}
class SearchCoordinator {
    enum Outcome { RESULT, EMPTY, BUSY, TIMEOUT, FAILED, VERIFICATION_REQUIRED }
    static class VerificationRequiredException extends Exception {}
}
"""

baseline = """
class Probe {
    public static void main(String[] args)throws Exception {
        MainActivity a=new MainActivity();a.config=new Cms.Config();
        Cms.Site s=new Cms.Site("ct@one@ct_test");
        Cms.Video v=new Cms.Video();Cms.Line l=new Cms.Line("hd");v.lines.add(l);
        MoviePlayer p=new MoviePlayer(300,1080);
        long start=System.nanoTime();
        MobileLineJournal.observe(a,p,s.key,v.id,l,"ep",1);
        long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
        int first=ConnectivityManager.uiCalls;
        MobileLineJournal.background(()->{}).get();
        MobileLineJournal.observe(a,p,s.key,v.id,l,"ep",1);
        if(first!=3 || first!=ConnectivityManager.uiCalls || elapsed<175)throw new AssertionError();
        MobileLineJournal.ranked(a,s,v,null,null,v.lines);
        new MobileLineJournal.Sites(a).priority(s);
        MobileSearchStats stats=new MobileSearchStats(a);
        for(int i=0;i<23;i++)if(!stats.current())throw new AssertionError();
        System.out.println("baseline first="+elapsed+"ms ("+first+" delayed calls), duplicate=0, "
                +"rank+sites+search/23="+(ConnectivityManager.uiCalls-first)+", UI prefs="+a.uiPrefs);
        if(ConnectivityManager.uiCalls-first!=26 || a.uiPrefs!=2)throw new AssertionError();
    }
}
"""

def run(old):
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        for key, code in android.items():
            path = folder / "android" / (key + ".java")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("package android." + path.parent.name + ";\n" + code, "utf8")
        (folder / "CatPawHost.java").write_text("""package com.pilipala.catpaw;
public class CatPawHost {public static class DrpySourceException extends Exception {public String code;}}""", "utf8")
        (folder / "Probe.java").write_text("package com.cloud.movie;\n" + fixtures + (baseline if old else ""), "utf8")
        if not old:
            path = tests / "MobileRouteIoChecks.java"
            (folder / path.name).write_bytes(path.read_bytes())
        sources = ["MobileLineJournal", "SourcePreferences", "PlaybackLineSelection", "MobileSearchStats"]
        if not old:
            sources.append("MobileRouteConnection")
        for name in sources:
            path = src / (name + ".java")
            data = subprocess.check_output(["git", "show", "d502f39c:" + path.as_posix()], cwd=root) if old else (root / path).read_bytes()
            (folder / path.name).write_bytes(data)
        jar = str(ct40.ensure_json_jar())
        shared = root / "shared/java/com/pilipala/source/PlaybackRouteStats.java"
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-cp", jar, "-d", tmp,
                        *folder.rglob("*.java"), shared], check=True)
        main = "Probe" if old else "MobileRouteIoChecks"
        for api in ([24] if old else [23, 24, 35, "denied", "vendor"]):
            subprocess.run(["java", "-cp", tmp + os.pathsep + jar, "com.cloud.movie." + main, str(api)],
                           check=True, timeout=30)


if __name__ == "__main__":
    run("--baseline" in sys.argv)
