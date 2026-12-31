"""Verify push triggers, lease monitoring, revocation order, and page validation."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
src = root / "android-tv/src/main/java/com/cloud/movie/tv"
receiver = (src / "CloudTvTvReceiver.java").read_text("utf-8")
bridge = (src / "CloudTvLanBridge.java").read_text("utf-8")
activity = (src / "MainActivity.java").read_text("utf-8")
home = (src / "HomeDock.java").read_text("utf-8")
request = receiver[receiver.index("private static void request("):receiver.index("private static void scheduleMonitor(")]
monitor = receiver[receiver.index("private static void monitor("):receiver.index("private static void offer(")]
assert request.count('"pushes/claim"') == 1
assert request.index("CloudTvLanBridge.flush") < request.index('"pushes/claim"')
assert request.index("CloudTvLanBridge.hasPending") > request.index('"pushes/claim"')
assert "startupFetched.contains(scope)" in request and "startupFetched.add(scope)" in request
assert '"pushes/claim"' not in monitor and '"/renew"' in monitor
assert "scheduleMonitor(a, p)" in monitor
assert "CloudTvTvReceiver.resume(this)" in activity and "CloudTvTvReceiver.pause(this)" in activity
assert 'case "nav-push"' in home and "CloudTvTvReceiver.getPushes(a)" in home
assert "cancelForPairRevocation" in bridge and '"lan-pairs/"+client' in "".join(bridge.split())

source=receiver
compact = "".join(source.split())
assert 'service(a).api(p.ownerGen,"pushes/"+p.id+"/ack"' in compact
assert 'service(a).api(p.ownerGen,"pushes/"+p.id+"/release"' in compact
expiry = source[source.index('    static void sessionExpired('):source.index('    enum Setting')]
playback = source[source.index('    private static void start('):source.index('    private static void done(')]
activity = (root / 'android-tv/src/main/java/com/cloud/movie/tv/MainActivity.java').read_text('utf-8')
assert 'CloudTvTvReceiver.resume(this)' in activity and 'CloudTvTvReceiver.pause(this)' in activity
test = '''
public class PollChecks {
EXPIRY
PLAYBACK
    static class CloudTvTvStation {
        long gen=1; String user="";
        long generation(){return gen;}
        String name(){return user;}
    }
    static class Ui { Runnable task; void post(Runnable event){task=event;} }
    static final Ui ui=new Ui();
    static final java.util.concurrent.Executor prefsIo=Runnable::run;
    static class CloudTvTvPages {static boolean open(MainActivity a,Object p){return true;}}
    static final CloudTvTvStation session=new CloudTvTvStation();
    static CloudTvTvStation service(MainActivity a){return session;}
    static class SharedPreferences {
        int writes;
        SharedPreferences edit(){return this;}
        SharedPreferences putString(String key,String value){writes++;return this;}
        boolean commit(){return true;}
    }
    static class MoviePlayer {
        boolean hasRenderedFirstFrameOnCurrentSurface(){return true;}
        int getCurrentPosition(){return 0;}
        void seekTo(int ms){throw new AssertionError("unexpected seek");}
    }
    static class MainActivity {
        static MainActivity activeActivity;
        boolean privateMode,cloudPlayingManaged=true;
        boolean isFinishing(){return false;} boolean isDestroyed(){return false;}
        MoviePlayer player=new MoviePlayer();
        Object config=new Object(),activeEpisode,activeLine;
        int resumeAt,closed,recreated,starts;
        String cloudCatalogLabel="previous";
        java.util.ArrayList<String> back=new java.util.ArrayList<>();
        final SharedPreferences state=new SharedPreferences();
        SharedPreferences getSharedPreferences(String key,int mode){return state;}
        void playerPage(Object s,Object v,Object ep){starts++;player=new MoviePlayer();activeEpisode=ep;}
        void closeEngines(){closed++;}
        void releasePlayer(){player=null;}
        void recreate(){recreated++;}
    }
    static class Pending {
        int gen,position;long ownerGen=1,expires=Long.MAX_VALUE;
        boolean started;Object line,s,v,page,ep=new Object();String journal="owner.1";MoviePlayer previous;
    }
    static Pending pending;
    static int replies;
    static void done(MainActivity a,Pending p,String status){replies++;}
    static boolean valid(MainActivity a,int g){return true;}
    static void pause(MainActivity a){pending=null;}
    static class TvAccountSettings {
        TvAccountSettings(MainActivity a){} void detach(){}
    }
    static class TvTmdbArtworkClient {static void clearCache(){}}
    static class TvRatingBinding {
        static int refreshes;
        static void refresh(MainActivity a){
            if (a != MainActivity.activeActivity) throw new AssertionError("inactive owner");
            refreshes++;
        }
    }
    static class Toast {
        static final int LENGTH_SHORT=0;
        static Toast makeText(MainActivity a,String text,int duration){return new Toast();}
        void show(){}
    }
    static void callbackChecks(){
        MainActivity a=MainActivity.activeActivity=new MainActivity();
        Pending p=pending=new Pending();
        sessionExpired(session,1);
        session.gen=2; session.user="new";
        ui.task.run();
        if(a.recreated!=0||a.closed!=0||pending!=p||TvRatingBinding.refreshes!=0)
            throw new AssertionError("old expiry reached new account");
        start(a,p);
        if(a.starts!=0||a.state.writes!=0)throw new AssertionError("old account started playback");
        p.ownerGen=2;
        start(a,p);
        if(a.starts!=1||a.state.writes!=0)throw new AssertionError("authorized playback lost");
        session.gen=3;
        checkFrame(a,p);
        if(replies!=0)throw new AssertionError("old account sent frame acknowledgement");
        session.user="";
        sessionExpired(session,3);
        ui.task.run();
        ui.task.run(); // worker acknowledges settings detachment
        if(TvRatingBinding.refreshes!=1)throw new AssertionError("expired ratings not refreshed once");
        if(a.recreated!=1||a.closed!=1||a.player!=null||a.config!=null||pending!=null)
            throw new AssertionError("expired screen not cleared");
    }
    public static void main(String[] args) {
        callbackChecks();
        System.out.println("PASS TV receiver expiry, stale callbacks and account isolation");
    }
}
'''.replace('EXPIRY', expiry).replace('PLAYBACK', playback)
def java_tool(name):
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + (".exe" if os.name == "nt" else ""))
        if candidate.exists():
            return str(candidate)
    result = shutil.which(name)
    if not result:
        raise RuntimeError("Missing " + name)
    return result

authorize=receiver[receiver.index("private static void authorizeStart("):receiver.index("private static void start(")]
assert authorize.index("WorkerPreferences.persist") < authorize.index("ui.post(() -> start(a, p))")
assert 'service(a).assertGeneration(p.ownerGen)' in receiver and 's.assertGeneration(ownerGen)' in request
with tempfile.TemporaryDirectory(prefix="tv-push-check-") as tmp:
    probe=Path(tmp)/"PollChecks.java"
    probe.write_text(test,encoding="utf-8")
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,str(probe)],check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "PollChecks"],check=True)
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "TvPushPage.java"), str(root / "android-tv/tests/TvPushPageChecks.java")], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.tv.TvPushPageChecks"], check=True)
print("PASS TV push trigger and revocation checks")
