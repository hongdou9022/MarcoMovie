"""Exercise actual TV seek math and check Android lifecycle wiring."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
src = root / "android-tv/src/main/java/com/cloud/movie/tv"
controller = (src / "PlaybackController.java").read_text("utf-8")
activity = (src / "MainActivity.java").read_text("utf-8")
controls = (src / "PlaybackControls.java").read_text("utf-8")
remote = (src / "MarcoRemoteMovieAdapter.java").read_text("utf-8")

def method(text, start, end):
    return text[text.index(start):text.index(end, text.index(start))]

switch = method(controller, "static void prepareInPlaceSwitch(", "static void showEpisodeDetails(")
release = method(controller, "static void releasePlayer(MainActivity a, boolean", "static final String")
pause = method(activity, "protected void onPause()", "protected void onStop()")
toggle = method(controller, "static void togglePlayback(", "static boolean isDedicatedSeekKey(")
failure = method(controller, "static void releaseFailedVod(", "private static void safeReleasePlayer(")
detach = method(controller, "private static void detachPlayer(", "static void releaseFailedVod(")
for boundary in (switch, release, failure):
    assert boundary.index("finishAndFlushSeek(a)") < boundary.index("a.playbackSessionId++") < boundary.index("detachPlayer(a)")
assert detach.index("a.player = null") < detach.index("TvPlaybackRecovery.forget(old)") < detach.index("safeReleasePlayer(old)")
assert "WatchHistory.Seek seek = explicitSeek >= 0 ? WatchHistory.Seek.REMOTE" in " ".join(controller.split())
assert "savePlaybackHistory(a, true, target)" in controller
assert "PlaybackController.finishAndFlushSeek(this)" in pause
assert "finishAndFlushSeek(a)" in toggle
assert "PlaybackController.remoteSeekDelta(a," in remote
assert "a.seekBatch.position(a.player, a.playbackSessionId" in controls
assert "player != seekGestureOwner" in activity
assert "a.player == a.seekGestureOwner" in controller
assert "a.ui.postDelayed(a.flushSeekBatch, TvSeekBatch.IDLE_MS)" in controller
assert "PlaybackController.finishAndFlushSeek(a)" in controls

def java_tool(name):
    for env in ("JAVA_HOME", "MARCOMOVIE_JDK"):
        if os.environ.get(env):
            path = Path(os.environ[env]) / "bin" / (name + (".exe" if os.name == "nt" else ""))
            if path.exists():
                return str(path)
    found = shutil.which(name)
    if not found:
        raise RuntimeError("Missing " + name)
    return found

with tempfile.TemporaryDirectory(prefix="tv-seek-batch-") as tmp:
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "SeekGesture.java"), str(src / "TvSeekBatch.java"),
                    str(root / "android-tv/tests/TvSeekBatchChecks.java")], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.tv.TvSeekBatchChecks"], check=True)
print("PASS TV seek lifecycle wiring")

# Execute the controller's actual dispatch methods. Keep the decoder at the old clock
# until the test explicitly acknowledges a seek, just like an asynchronous engine.
dispatch = method(controller, "private static void queueSeek(", "private static int pendingSeekPosition(")
dispatch += method(controller, "static void flushSeekBatch(", "private static void finishSeek(MainActivity a, boolean commit, boolean")
with tempfile.TemporaryDirectory(prefix="tv-seek-dispatch-") as tmp:
    probe = Path(tmp) / "SeekDispatch.java"
    probe.write_text("""package com.cloud.movie.tv;
class SeekDispatch {
 static class Decoder {
    int position=60000, duration=600000, calls, target;
    boolean inFlight;
    int getCurrentPosition(){return position;}
    int getDuration(){return duration;}
    boolean isSeekInFlight(){return inFlight;}
    void seekTo(int t){target=t;calls++;inFlight=true;}
 }
 static class UI {
    Runnable task;
    int preview;
    UI timeline=this;
    void setProgress(int target){preview=target;}
    void updateTouchSeekPreview(int target,int duration){}
    void settleSeekPreview(int target,int duration){}
    void recordUserSeek(int target){}
    int displayPosition(int pos){return pos;}
    void update(){}
    void setText(String text){}
    void removeCallbacks(Runnable r){if(task==r)task=null;}
    void postDelayed(Runnable r,long delay){if(task!=null||delay!=250)throw new AssertionError();task=r;}
 }
 static class MainActivity {
    UI ui=new UI(),playbackControls=ui,playClock=ui,playerChrome=ui;
    int playbackSessionId=1,resumeAt,checkpoints,last;
    boolean prepared=true,live;
    boolean isLive(){return live;}
    Decoder player=new Decoder(),playingBookmark=new Decoder();
    TvSeekBatch seekBatch=new TvSeekBatch();
    SeekGesture seekGesture=new SeekGesture();
    Runnable flushSeekBatch=()->SeekDispatch.flushSeekBatch(this);
 }
 static class AppLog {static void w(String tag,String message,Exception failure){}}
 static String formatTime(int position){return String.valueOf(position);}
 static void notifyPendingHistoryMigrationSeek(MainActivity a,int t){}
 static void finishSeek(MainActivity a,boolean... bits){throw new AssertionError("unexpected gesture");}
 static void savePlaybackHistory(MainActivity a,boolean force,int target){
    if(!force)throw new AssertionError();a.checkpoints++;a.last=target;
 }
 """ + dispatch + """
 public static void main(String[] args){
    MainActivity a=new MainActivity();
    for(int i=1;i<=6;i++)queueSeek(a,60000+i*15000);
    if(a.player.calls!=0||a.checkpoints!=0)throw new AssertionError("premature dispatch");
    a.ui.task.run();finishAndFlushSeek(a);
    if(a.player.calls!=1||a.checkpoints!=1||a.last!=150000||a.ui.task!=null)throw new AssertionError("six taps");
    a.player.position=150000;a.player.inFlight=false;
    for(int i=0;i<6;i++)remoteSeekDelta(a,-10000);
    if(a.ui.preview!=90000||a.player.calls!=1)throw new AssertionError("phone preview");
    finishAndFlushSeek(a);
    if(a.player.target!=90000||a.player.calls!=2||a.checkpoints!=2||a.last!=90000)throw new AssertionError("pause flush");
    remoteSeekDelta(a,-300000);a.ui.task.run();
    if(a.player.calls!=3||a.last!=0||a.checkpoints!=3)throw new AssertionError("explicit zero");
    remoteSeekDelta(a,10000);a.playbackSessionId++;a.ui.task.run();
    if(a.player.calls!=3||a.checkpoints!=3)throw new AssertionError("stale session");
    a.live=true;remoteSeekDelta(a,10000);queueSeek(a,40000);
    if(a.ui.task!=null)throw new AssertionError("live");
    System.out.println("PASS controller dispatch: 6 TV taps / 6 phone deltas, one seek and checkpoint per burst; pause, zero, session and live");
 }
}""", encoding="utf-8")
    subprocess.run([java_tool("javac"), "-encoding", "UTF-8", "-d", tmp,
                    str(src / "SeekGesture.java"), str(src / "TvSeekBatch.java"), str(probe)], check=True)
    subprocess.run([java_tool("java"), "-cp", tmp, "com.cloud.movie.tv.SeekDispatch"], check=True)
