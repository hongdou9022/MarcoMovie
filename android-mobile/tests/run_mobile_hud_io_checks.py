"""CT-96: exercise the mobile overlay's actual tick, visibility, sampling and detach paths on a JVM."""
import argparse
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin

ROOT = Path(__file__).resolve().parents[2]
SRC = Path("android-mobile/src/main/java/com/cloud/movie")
BASE = "570d8d6f72ac7e4ec6f4652909e0b7c51ae34fb8"


def between(text, start, end):
    i = text.index(start)
    return text[i:text.index(end, i)]


def method(text, signature):
    return between(text, "    " + signature, "\n    }") + "\n    }\n"


ANDROID = {
    "os/Handler": """
import java.util.concurrent.*;
public class Handler {
    public final BlockingQueue<Runnable> ready = new LinkedBlockingQueue<>();
    public Runnable delayed;
    public boolean post(Runnable r) {return ready.offer(r);}
    public boolean postDelayed(Runnable r,long ms) {
        if (delayed!=null || ms!=1000) throw new AssertionError("duplicate or mistimed pulse");
        delayed=r; return true;
    }
    public void removeCallbacks(Runnable r) {if (delayed==r) delayed=null; ready.remove(r);}
    public Runnable take() throws Exception {
        Runnable r=ready.poll(5,TimeUnit.SECONDS);
        if (r==null) throw new AssertionError("missing callback");
        return r;
    }
}""",
    "os/SystemClock": """public class SystemClock {
    public static volatile long now;
    public static long elapsedRealtime(){return now;}
}""",
    "os/Process": "public class Process {public static int myUid(){return 41;}}",
    "net/TrafficStats": """
import java.util.concurrent.*;
public class TrafficStats {
    public static final long UNSUPPORTED=-1;
    public static volatile long uid=1024, total=1024000;
    public static volatile int cap=50, status=2, blocked;
    public static volatile boolean failRx, failBattery, failSticky;
    public static volatile CountDownLatch entered, release;
    public static final Thread ui=Thread.currentThread();
    public static final java.util.Set<Thread> workers=ConcurrentHashMap.newKeySet();
    public static int uiCalls, uidCalls, totalCalls, services, properties, broadcasts;
    public static void mainOnly(){if(Thread.currentThread()!=ui)throw new AssertionError("UI on worker");}
    public static void call(int op) {
        try {
            if(Thread.currentThread()==ui){uiCalls++;Thread.sleep(20);return;}
            workers.add(Thread.currentThread());
            if(op==blocked){
                entered.countDown();
                if(!release.await(8,TimeUnit.SECONDS))throw new AssertionError("hung UI");
            }
        }catch(InterruptedException e){throw new AssertionError(e);}
    }
    public static long getUidRxBytes(int id){
        if(id!=41)throw new AssertionError("wrong uid");
        uidCalls++;call(1);if(failRx)throw new SecurityException();return uid;
    }
    public static long getTotalRxBytes(){totalCalls++;call(2);return total;}
}""",
    "os/BatteryManager": """
import static android.net.TrafficStats.*;
public class BatteryManager {
    public static final String EXTRA_STATUS="status";
    public static final int BATTERY_PROPERTY_CAPACITY=4, BATTERY_STATUS_FULL=5, BATTERY_STATUS_CHARGING=2;
    public int getIntProperty(int key){
        if(key!=4)throw new AssertionError();
        properties++;call(4);if(failBattery)throw new IllegalStateException();return cap;
    }
}""",
    "content/Intent": """public class Intent {
    public static final String ACTION_BATTERY_CHANGED="battery";
    public int getIntExtra(String key,int fallback){return android.net.TrafficStats.status;}
}""",
    "content/IntentFilter": """public class IntentFilter {
    public IntentFilter(String action){if(!"battery".equals(action))throw new AssertionError();}
}""",
    "content/Context": """
import static android.net.TrafficStats.*;
public class Context {
    public static final String BATTERY_SERVICE="bm";
    public Object getSystemService(String name) {
        if(getClass()!=Context.class)mainOnly();
        if(!"bm".equals(name))throw new AssertionError();
        services++;call(3);return new android.os.BatteryManager();
    }
    public Intent registerReceiver(Object receiver,IntentFilter filter){
        if(getClass()!=Context.class)mainOnly();
        if(receiver!=null)throw new AssertionError("receiver retained");
        broadcasts++;call(5);if(failSticky)throw new SecurityException();return new Intent();
    }
}""",
}

# Views record both HUD outputs. Real player time, skip and view operations must stay on the UI.
HOST = """
package com.cloud.movie;
import android.content.*;
import android.os.*;
import android.net.TrafficStats;
import static android.net.TrafficStats.*;
import java.text.*;
import java.util.*;
import java.util.concurrent.*;

class Prefs {
    // PREF_KEYS
    int mask=7, anchor;
    boolean follow, configured=true;
    int getInt(String key,int d){
        mainOnly();
        if(key.equals(PLAYER_CORNER_HUD))return configured?mask:d;
        return key.equals(PLAYER_CORNER_HUD_ANCHOR)?anchor:d;
    }
    boolean contains(String key){mainOnly();return configured;}
    boolean getBoolean(String key,boolean d){mainOnly();return key.equals(PLAYER_CORNER_HUD_FOLLOW_CONTROLS)?follow:d;}
}
class View {
    void removeOnLayoutChangeListener(Object o){mainOnly();}
    View animate(){return this;}
    void cancel(){mainOnly();}
    void setAccentColor(int x){mainOnly();}
    void setFraction(float f){mainOnly();}
}
class MobileTheme {int accent; static MobileTheme of(MainActivity a){return new MobileTheme();}}
class IntroSkipEvaluator {
    static final int ACTION_SEEK=1,ACTION_NEXT_EPISODE=2;
    static class Decision {int action,targetMs;String toastMessage;}
    int ticks;
    Decision evaluate(int p,int d,boolean n,boolean auto){mainOnly();ticks++;return new Decision();}
}
class MainActivity extends Context {
    int generation,fullscreenPlaybackSession,playbackResolveSerial;
    final Handler ui=new Handler();
    final Prefs prefs=new Prefs();
    boolean foreground=true,prepared=true,playbackTicksPaused,controlsVisible,miniMode,playerLocked;
    boolean tabletop,finishing,destroying,watch;
    MainActivity player=this,playbackControls=this,activeLine,activeEpisode,foldableTabletop=this;
    List<MainActivity> episodes;
    View playbackLayer=new View();
    MobilePlayerOverlay mobilePlayerOverlay;
    PlayerChrome playerChrome=new PlayerChrome(this);
    Context getApplicationContext(){mainOnly();return new Context();}
    Prefs mobilePrefs(){mainOnly();return prefs;}
    boolean isFinishing(){mainOnly();return finishing;}
    boolean isTabletopActive(){mainOnly();return tabletop;}
    boolean isLive(){mainOnly();return false;}
    boolean hasWatchBar(){return watch;}
    int getDuration(){mainOnly();return 10000;}
    int getCurrentPosition(){mainOnly();return 1000;}
    void toast(String s){throw new AssertionError();}
    void step(int x){throw new AssertionError();}
    void seekTo(int x){throw new AssertionError();}
    void stop(){ // STOP
    }
}
class PlayerChrome {
    final MainActivity a;
    boolean progressOnlyMode, isLiveStream;
    View mobileTopStatusRow=new View();
    PlayerChrome(MainActivity a){this.a=a;}
    void setMobileRatings(String text){mainOnly();}
    // TOP_MASK
    int renders,bat;
    boolean charging;
    String speed;
    void updateMobileTopStatus(String clock,int level,boolean charge,String net){
        mainOnly();renders++;bat=level;speed=net;charging=charge;
    }
}
class MobileFullscreenRatings {
    String visibleText(boolean controls,boolean locked,boolean mini,boolean pip){mainOnly();return "";}
    void close(){mainOnly();}
}
class MobilePlayerOverlay {
    MainActivity a;
    boolean pipMode;
    final MobileFullscreenRatings ratings=new MobileFullscreenRatings();
    MobilePlayerOverlay(MainActivity host){a=host;host.mobilePlayerOverlay=this;}
    boolean closed,adjustingPosition,lastControlsVisibleForWatermark,mini,corner;
    final View miniBar=new View(),hudCapsule=new View(),watermarkView=new View(),letterboxGlow=null;
    Runnable watermarkFadeTask=()->{};
    Object containerLayoutListener,capsuleLayoutListener,watermarkLayoutListener;
    final IntroSkipEvaluator skipEvaluator=new IntroSkipEvaluator();
    final SimpleDateFormat clockFmt=new SimpleDateFormat("HH:mm",Locale.US);
    void renderIdleCornerCapsule(int mask,String net,int level,boolean charge,String clock){
        mainOnly();
        corner=true;
        PlayerChrome c=a.playerChrome;
        if(c.bat!=level || c.charging!=charge || !net.equals(c.speed))throw new AssertionError("HUD mismatch");
    }
    void restartWatermarkFadeTimerIfNeeded(){}
    void updateWatermarkVisibility(boolean animate){mainOnly();}
    void updateCapsuleSafeMargins(){mainOnly();}
    void setMiniBarVisible(boolean show){mainOnly();mini=show;}
    void setIdleCapsuleVisible(boolean show){mainOnly();corner=show;}
    boolean isSlimBarEnabled(){return true;}
    void stopPositionDragMode(boolean toast){}
    void removeParent(View v){mainOnly();}
    // OVERLAY
    void tick(){a.ui.removeCallbacks(pulse);pulse.run();}
}
"""

BASELINE = """
class Probe {
    public static void main(String[] args){
        mainOnly();
        MainActivity a=new MainActivity();
        MobilePlayerOverlay o=new MobilePlayerOverlay(a);
        long start=System.nanoTime();
        o.tick();
        int first=uiCalls;
        o.syncControlsVisibility();
        int sync=uiCalls-first;
        o.applyPositionPrefsNow();
        int position=uiCalls-first-sync;
        System.out.println("baseline UI calls: pulse="+first+" sync="+sync+" position="+position+
                " injected20ms elapsedMs="+TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
        if(first!=4 || sync!=3 || position!=6)throw new AssertionError();
        a.prefs.mask=0;
        o.tick();
        if(uiCalls!=17)throw new AssertionError("disabled HUD");
        System.out.println("disabled HUD UI calls=4");
    }
}
"""

CHECKS = """
class Probe {
    static final MainActivity a=new MainActivity();
    static final PlayerChrome c=a.playerChrome;
    static final Prefs p=a.prefs;
    static MobilePlayerOverlay o=new MobilePlayerOverlay(a);
    static int checks;
    static void check(boolean ok,String label){checks++;if(!ok)throw new AssertionError(label);}
    static void sample(long now,long bytes,String expected)throws Exception {
        SystemClock.now=now;uid=bytes;
        int ticks=o.skipEvaluator.ticks;
        o.tick();
        a.ui.take().run();
        check(c.speed.equals(expected),now+" expected "+expected+" got "+c.speed);
        check(o.skipEvaluator.ticks==ticks+1,"sample reran skip");
    }
    static void noRead(String label){
        o.syncControlsVisibility();o.tick();
        check(o.samplesCleared(),label);
    }
    static void block(int op)throws Exception {
        entered=new CountDownLatch(1);release=new CountDownLatch(1);blocked=op;
        SystemClock.now+=1000;o.tick();
        check(entered.await(5,TimeUnit.SECONDS),"worker did not reach "+op);
    }
    static void resume(){blocked=0;release.countDown();}
    static void slow()throws Exception {
        block(1);
        int ticks=o.skipEvaluator.ticks;
        for(int i=0;i<128;i++){
            o.tick();o.syncControlsVisibility();o.applyPositionPrefsNow();
        }
        check(o.skipEvaluator.ticks==ticks+128 && o.mini,"slow service stalled HUD");
        check(uidCalls==1 && uiCalls==0 && properties==0,"extra or synchronous read");
        SystemClock.now=2000;
        resume();a.ui.take().run();
        check(c.speed.isEmpty() && c.bat==50 && c.charging,"first reading");
        int renders=c.renders;
        for(int i=0;i<64;i++){o.syncControlsVisibility();o.applyPositionPrefsNow();}
        check(c.renders==renders+128 && uidCalls==1 && properties==1,"refresh bypassed cache");
        SystemClock.now=2399;o.tick();
        check(!o.reading() && uidCalls==1 && c.speed.isEmpty(),"short window");
        sample(2400,5120,"10 KB/s");
        sample(4400,5120+2097152,"1.0 MB/s");
        sample(5400,5120+2097152,"0 KB/s");
        sample(6400,512,"");
        sample(7400,1536,"1 KB/s");
        sample(8400,0,"");
        check(totalCalls==0,"zero is not unsupported");
        sample(9400,1048576,"");
        sample(10400,-1,"");
        total+=3072;sample(11400,-1,"3 KB/s");
        total=-1;sample(12400,-1,"");
        total=524288;sample(13400,-1,"");
        sample(14400,999999,"");
        check(totalCalls==4,"UID fallback");
        failRx=true;cap=0;status=5;sample(15400,2048,"");
        check(c.bat==0 && c.charging,"full and zero capacity remain valid");
        failRx=false;cap=101;sample(16400,3072,"");
        check(c.bat==-1 && !c.charging,"invalid capacity");
        failBattery=true;sample(17400,4096,"1 KB/s");
        check(c.bat==-1 && !c.charging,"unavailable battery");
        failBattery=false;cap=100;failSticky=true;sample(18400,5120,"1 KB/s");
        check(c.bat==100 && !c.charging,"sticky failure");
        failSticky=false;status=3;sample(18000,6144,"");
        check(!c.charging,"discharging");
    }
    static void visibility()throws Exception {
        int traffic=uidCalls,batteries=properties,sticky=broadcasts;
        p.mask=0;noRead("off");
        p.mask=Prefs.HUD_CLOCK|Prefs.HUD_PROGRESS;noRead("local fields only");
        p.mask=7;a.miniMode=true;noRead("mini");
        a.miniMode=false;a.tabletop=true;noRead("tabletop");
        a.tabletop=false;a.playerLocked=true;noRead("locked");
        a.playerLocked=false;p.follow=true;noRead("follows hidden controls");
        a.controlsVisible=true;c.progressOnlyMode=true;noRead("progress only");
        c.progressOnlyMode=false;p.configured=false;a.watch=true;noRead("watch default clock");
        check(traffic==uidCalls && batteries==properties && sticky==broadcasts,"hidden work");
        p.configured=true;p.mask=Prefs.HUD_BATTERY;
        sample(20000,1096,"");
        check(!o.corner && uidCalls==traffic && c.bat==100,"top row battery only");
        p.mask=Prefs.HUD_NET_SPEED;p.anchor=1;
        sample(21000,4096,"");
        sample(22000,6144,"2 KB/s");
        check(o.corner && properties==batteries+1 && broadcasts==sticky+1 && c.bat==-1,"custom network only");
        a.controlsVisible=false;noRead("custom follows controls");
        o.adjustingPosition=true;sample(22500,7168,"");
        check(o.corner,"drag preview");
        o.adjustingPosition=false;noRead("ended drag");
        p.follow=false;p.anchor=0;a.watch=false;p.mask=7;
        sample(23000,8192,"");
    }
    static void lifecycle()throws Exception {
        block(4);
        a.stop();a.playbackTicksPaused=true;o.syncPulse();
        check(a.ui.delayed==null && o.samplesCleared(),"stop");
        noRead("stopped");
        a.foreground=true;a.playbackTicksPaused=false;o.syncPulse();
        a.ui.take().run();
        resume();a.ui.take().run();
        check(a.ui.delayed!=null && c.bat==100 && c.speed.isEmpty(),"resumed");
        // Background audio keeps the progress/skip clock but the HUD has no viewer.
        int ticks=o.skipEvaluator.ticks;
        a.stop();noRead("background audio");
        check(o.skipEvaluator.ticks==ticks+1 && a.ui.delayed!=null,"background clock");
        a.foreground=true;sample(26000,20480,"");
        block(5);
        p.mask=0;noRead("hide pending");
        p.mask=7;cap=81;o.syncControlsVisibility();
        resume();a.ui.take().run();
        check(c.bat==81 && c.speed.isEmpty(),"reshow");
        SystemClock.now+=1000;cap=22;o.tick();
        Runnable beforeStop=a.ui.take();
        a.stop();a.foreground=true;a.playbackTicksPaused=false;
        int prior=c.renders;beforeStop.run();
        check(c.renders==prior && o.samplesCleared(),"quick stop/start published an old reading");
        cap=81;sample(SystemClock.now+1000,1024,"");
        // Hold a posted result over a session change, page change and in-place live retune.
        for(int i=0;i<3;i++){
            SystemClock.now+=1000;cap=12;o.tick();
            Runnable old=a.ui.take();
            if(i==0)a.fullscreenPlaybackSession++;
            else if(i==1)a.generation++;
            else a.playbackResolveSerial++;
            int renders=c.renders;
            old.run();
            check(c.renders==renders && c.bat==81 && o.samplesCleared(),"late result");
            cap=81;sample(SystemClock.now+1000,65536,"");
        }
        a.playbackLayer=null;noRead("removed layer");
        a.playbackLayer=new View();a.destroying=true;noRead("destroying");
        a.destroying=false;
        block(1);
        int before=uidCalls;
        for(int i=0;i<128;i++){a.fullscreenPlaybackSession++;o.tick();}
        o.detach();
        check(a.ui.delayed==null && o.samplesCleared(),"exit while blocked");
        o=new MobilePlayerOverlay(a);
        cap=39;o.tick();
        resume();a.ui.take().run();
        check(uidCalls==before+1 && c.bat==39 && c.speed.isEmpty(),"stale work or baseline");
        SystemClock.now+=1000;cap=11;o.tick();Runnable stale=a.ui.take();
        o.detach();int renders=c.renders;stale.run();o.syncControlsVisibility();o.syncPulse();
        check(c.renders==renders && a.ui.delayed==null && a.ui.ready.isEmpty(),"callback after close");
    }
    public static void main(String[] args)throws Exception {
        mainOnly();
        slow();visibility();lifecycle();
        check(uiCalls==0 && workers.size()==1 && services==properties,"thread confinement");
        System.out.println("CT-96 PASS checks="+checks+" UI calls="+uiCalls+" workers="+workers.size()
                +" UID="+uidCalls+" total="+totalCalls+" capacity="+properties+" sticky="+broadcasts);
    }
}
"""


def run(baseline):
    def read(name):
        path = SRC / (name + ".java")
        if baseline:
            return subprocess.check_output(
                ["git", "show", f"{BASE}:{path.as_posix()}"], cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text(encoding="utf8")

    o = read("MobilePlayerOverlay")
    chrome = read("PlayerChrome")
    prefs = read("Prefs")
    host = read("MainActivity")
    fields = "private long lastRxBytes" if baseline else "private MobileHudSample pendingSample"
    methods = "private String sampleNetSpeed()" if baseline else "private int visibleSampleFields("
    overlay = (
        between(o, "    static final int REAL_CORNER_HUD_MASK", "    static final int WATERMARK_MODE_OFF")
        + between(o, fields, "private long episodeToken")
        + between(o, "private final Runnable pulse =", "\n            };") + "\n            };\n"
        + between(o, "    static int clampAnchor(", "    static boolean isKeepVisibleAfterHudHide(")
        + method(o, "static String formatNetSpeed(")
        + method(o, "void syncPulse()")
        + method(o, "void syncControlsVisibility()")
        + method(o, "void applyPositionPrefsNow()")
        + method(o, "private void updateHudAndMiniBar()")
        + between(o, methods, "    private static void removeParent(")
    )
    top_mask = ""
    if not baseline:
        overlay += method(o, "private boolean showCornerCapsule(")
        overlay += method(o, "private void syncRatings()")
        overlay += """
    boolean reading(){return pendingSample!=null;}
    boolean samplesCleared(){return !reading() && lastSample==null;}
"""
        top_mask = method(chrome, "private boolean watchBarActive(") + method(chrome, "int mobileTopStatusMask(")
    keys = "\n".join(line for line in prefs.splitlines() if "static final" in line
                     and (" PLAYER_CORNER_HUD" in line or " HUD_" in line or " AUTO_NEXT " in line))
    stop = between(method(host, "protected void onStop()"), "foreground = false;", "resumed = false;")
    probe = (HOST.replace("// PREF_KEYS", keys).replace("// STOP", stop)
             .replace("// TOP_MASK", top_mask).replace("// OVERLAY", overlay))
    jdk = resolve_jdk_bin()
    with tempfile.TemporaryDirectory(prefix="hud-io-") as tmp:
        work = Path(tmp)
        for name, body in ANDROID.items():
            path = work / ("android/" + name + ".java")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(f"package android.{path.parent.name};\n{body}\n", encoding="utf8")
        (work / "Probe.java").write_text(probe + (BASELINE if baseline else CHECKS), encoding="utf8")
        files = list(work.rglob("*.java"))
        if not baseline:
            files.append(ROOT / SRC / "MobileHudSample.java")
        subprocess.run([jdk / ("javac" + SUFFIX), "--release", "8", "-encoding", "UTF-8",
                        "-d", work, *files], check=True, cwd=ROOT)
        subprocess.run([jdk / ("java" + SUFFIX), "-cp", work, "com.cloud.movie.Probe"],
                       check=True, cwd=ROOT, timeout=30)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--baseline", action="store_true", help="reproduce 570d8d6f on the host")
    run(parser.parse_args().baseline)
