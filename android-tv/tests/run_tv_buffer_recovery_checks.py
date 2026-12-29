"""Run the actual TV buffering clock and check its player lifecycle integration."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
src = root / "android-tv/src/main/java/com/cloud/movie/tv"


def java_tool(name):
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    result = shutil.which(name)
    if not result:
        raise RuntimeError("Missing " + name)
    return result


with tempfile.TemporaryDirectory(prefix="tv-buffer-recovery-") as tmp:
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "TvBufferRecoveryClock.java"),
                    str(root / "android-tv/tests/TvBufferRecoveryClockChecks.java")], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.tv.TvBufferRecoveryClockChecks"], check=True)

recovery = (src / "TvPlaybackRecovery.java").read_text("utf-8")
player = (src / "MoviePlayer.java").read_text("utf-8")
assert "h.ui.removeCallbacks(h.check)" in recovery
assert "observations.get(player) != current" in recovery
assert "current.clock.observe" in recovery and "gate.valid()" in recovery
assert "TvPlaybackRecovery.forget(this)" in player
assert "markBaseReleased();" in player
assert "listener == bufferingListener" in player
print("PASS TV buffering timer and player lifecycle integration guards")

# Run the real scheduler against a single-slot Handler and a controllable monotonic clock.
# In particular a stale runnable must not take ownership of a subsequent loading interval.
with tempfile.TemporaryDirectory(prefix="tv-buffer-events-") as tmp:
    files = {
        "Context": """package android.content;
public class Context { public static final String CONNECTIVITY_SERVICE="network"; }""",
        "NetworkInfo": """package android.net;
public class NetworkInfo {public boolean connected=true; public boolean isConnected(){return connected;}}""",
        "ConnectivityManager": """package android.net;
public class ConnectivityManager { public NetworkInfo info=new NetworkInfo(); public NetworkInfo getActiveNetworkInfo(){return info;} }""",
        "SystemClock": """package android.os;
public class SystemClock { public static long now; public static long elapsedRealtime(){return now;} }""",
        "Handler": """package android.os;
public class Handler {
    public Runnable next;
    public void removeCallbacks(Runnable r){if(next==r)next=null;}
    public void postDelayed(Runnable r,long delay){
        if(next!=null || delay<=0) throw new AssertionError("overlapping callbacks");
        next=r;
    }
    public void tick(long time){SystemClock.now=time;Runnable r=next;next=null;r.run();}
}""",
        "BufferEvents": """package com.cloud.movie.tv;
class MainActivity {
    final android.os.Handler ui=new android.os.Handler();
    final android.net.ConnectivityManager network=new android.net.ConnectivityManager();
    boolean dead;
    boolean isDestroyed(){return dead;}
    boolean isFinishing(){return false;}
    Object getSystemService(String key){return network;}
}
class MoviePlayer {
    int position;
    int libraryRetryDelay(){return 1;}
    int libraryHttpStatus(){return 0;}
    int getCurrentPosition(){return position;}
}
class Cms {
    static class Site {String key="ct@fixture";}
    static class Episode {org.json.JSONObject media;}
}
class ViewingLibrary {
    static boolean enabled=true;
    static int mode, identityReads, modeReads;
    static boolean identityReady(MainActivity a,String key){identityReads++;return enabled && key.startsWith("ct@");}
    static int recoveryMode(MainActivity a){modeReads++;return mode;}
}
public class BufferEvents {
    static MainActivity a=new MainActivity();
    static MoviePlayer p=new MoviePlayer();
    static boolean playing=true;
    static int hops;
    static void event(boolean loading){
        TvPlaybackRecovery.event(a,p,new Cms.Site(),loading,()->playing,()->hops++);
    }
    static void check(boolean ok){if(!ok)throw new AssertionError("at "+android.os.SystemClock.now);}
    public static void main(String[] args){
        Cms.Site local=new Cms.Site();
        local.key="download";
        for (int i=0;i<120;i++) {
            TvPlaybackRecovery.event(a,p,local,true,()->playing,()->hops++);
            TvPlaybackRecovery.event(a,p,local,false,()->playing,()->hops++);
        }
        check(ViewingLibrary.identityReads==0 && ViewingLibrary.modeReads==0 && a.ui.next==null);
        ViewingLibrary.enabled=false;event(true);check(a.ui.next==null);
        ViewingLibrary.enabled=true;ViewingLibrary.mode=3;event(true);check(a.ui.next==null);
        ViewingLibrary.mode=0;event(true);check(ViewingLibrary.identityReads==3 && ViewingLibrary.modeReads==2);
        Runnable obsolete=a.ui.next;event(false);
        event(true);event(true);obsolete.run();check(hops==0);
        playing=false;a.ui.tick(9000);playing=true;a.ui.tick(14000);check(hops==0);
        p.position=30000;a.ui.tick(22000);p.position=10000;a.ui.tick(30000);check(hops==0);
        a.network.info.connected=false;a.ui.tick(38000);a.network.info.connected=true;
        a.ui.tick(47000);a.ui.tick(54999);check(hops==0);
        a.ui.tick(55000);check(hops==1 && a.ui.next==null);
        event(false);event(true);a.ui.tick(58000);event(false);
        event(true);a.ui.tick(62000);check(hops==1);
        Runnable released=a.ui.next;TvPlaybackRecovery.forget(p);released.run();check(a.ui.next==null && hops==1);
        event(true);a.dead=true;a.ui.tick(79000);check(a.ui.next==null && hops==1);
        System.out.println("PASS TV buffer scheduler cancellation, seek, pause, network, release and retry");
        System.out.println("PASS 120 download rebuffer pairs with zero library lookups, one mode read per eligible start");
    }
}""",
    }
    inputs = []
    for name, source in files.items():
        target = Path(tmp) / (name + ".java")
        target.write_text(source, encoding="utf-8")
        inputs.append(str(target))
    jar = root / "android-tv/tests/lib/json-20240303.jar"
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-cp", str(jar), "-d", tmp,
                    str(src / "TvPlaybackRecovery.java"), str(src / "TvBufferRecoveryClock.java"), *inputs], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp + os.pathsep + str(jar),
                    "com.cloud.movie.tv.BufferEvents"], check=True)
