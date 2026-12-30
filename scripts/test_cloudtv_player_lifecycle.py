"""CT-80. Run one edition's Java scheduling paths with a blocked worker and a manual UI loop."""
import argparse
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]


def between(text, start, end):
    pos = text.index(start)
    return text[pos:text.index(end, pos)]


def method(text, signature):
    return between(text, "    " + signature, "\n    }") + "\n    }\n"


# Each Handler owns its callbacks, even when they share the same looper.
HANDLER = """
package android.os;
import java.util.*;
public class Handler {
    public static final List<Handler> all = new ArrayList<>();
    public final List<Runnable> queue = new ArrayList<>();
    public Handler(Looper looper){ all.add(this); }
    public boolean post(Runnable r){ queue.add(r); return true; }
    public boolean postDelayed(Runnable r, long ms){ return post(r); }
    public void removeCallbacks(Runnable r){ queue.removeIf(task -> task == r); }
    public void removeCallbacksAndMessages(Object token){ queue.clear(); }
    public void step(){
        List<Runnable> batch = new ArrayList<>(queue);
        queue.clear();
        for(Runnable r: batch) r.run();
    }
}
"""

PROBE = """
import android.os.*;
import java.util.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
class Probe {
    static final int N = 256;
    static final boolean baseline = BASELINE;
    static void check(boolean ok, String why){ if (!ok) throw new AssertionError(why); }
    static class MoviePlayer {
        int releases;
        void release(){ check(++releases == 1, "double release"); }
    }
    static class MainActivity {
        final Handler ui = new Handler(Looper.getMainLooper());
        MoviePlayer player;
        Runnable hideControls, playbackClock, fullscreenClock;
        FutureTask<Void> playerInit;
        int generation, playbackSessionId, fullscreenPlaybackSession, hidden, ticks;
        boolean prepared, playing, playbackTicksPaused;
        boolean isFinishing(){ return false; }
        MainActivity playbackOutputState, playerChrome;
        boolean dialogOpen, reportedStalled, terminalError;
        // HOST
    }
    static void showControls(MainActivity a, boolean show){if(!show) a.hidden++;}
    static void tickClock(MainActivity a){a.ticks++;}
    // CONTROLLER
    static void submit(MainActivity a, Runnable work){ SUBMIT; }
    static void leave(MainActivity a){ LEAVE }
    static void start(MainActivity a){
        a.player = new MoviePlayer();
        a.prepared = a.playing = true;
        START;
    }

    // Measure captured payloads while the first task is still blocked. Count actual dispatches
    // separately, after unblocking. Do not use GC timing for a pass/fail decision.
    static class Load implements Runnable {
        final byte[] payload = new byte[32768];
        final AtomicInteger calls;
        Load(AtomicInteger calls){this.calls=calls;}
        public void run(){calls.incrementAndGet();}
    }
    static void queued(boolean exit) throws Exception {
        MainActivity a = new MainActivity(), other = new MainActivity();
        CountDownLatch entered = new CountDownLatch(1), unblock = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger(), latest = new AtomicInteger();
        AtomicInteger neighbor = new AtomicInteger();
        List<WeakReference<byte[]>> refs = new ArrayList<>();
        FutureTask<Void> busy = new FutureTask<>(() -> {
            entered.countDown();
            try { check(unblock.await(15, TimeUnit.SECONDS), "blocked too long"); }
            catch(InterruptedException e){throw new AssertionError(e);}
        }, null);
        submit(a, busy);
        try {
            check(entered.await(5, TimeUnit.SECONDS), "worker did not start");
            leave(a); // cancel a running task without interrupting its work
            submit(other, neighbor::incrementAndGet);
            for(int i=0;i<N;i++){
                Load job = new Load(calls);
                refs.add(new WeakReference<>(job.payload));
                submit(a, job);
                leave(a);
            }
            if(!exit) submit(a, latest::incrementAndGet);
            if (!baseline) check(((ThreadPoolExecutor)PLAYER_INIT).getQueue().size()==(exit?1:2),
                    "cancelled launch still occupies queue");
            System.gc();
            System.out.print("exit="+exit+" retained32KiB="+refs.stream().filter(r->r.get()!=null).count());
        } finally { unblock.countDown(); }
        busy.get(5, TimeUnit.SECONDS);
        PLAYER_INIT.submit(()->{}).get(5, TimeUnit.SECONDS);
        System.out.println(" obsoleteDispatches="+calls+" latest="+latest+" other="+neighbor);
        check(calls.get()==(baseline?N:0) && latest.get()==(exit?0:1) && neighbor.get()==1,
                "obsolete launch or wrong owner");
    }

    static void switchLoop(){
        MainActivity a = new MainActivity();
        for(int i=0;i<N;i++){
            start(a);
            scheduleHide(a);
            Runnable late = a.hideControls;
            leave(a);
            start(a);
            late.run();
            leave(a);
        }
        System.out.println("switches="+N+" pendingAfterExit="+a.ui.queue.size()+" staleHide="+a.hidden);
        check(a.hidden==(baseline?N:0), "old session hid the new controls");
        if(!baseline) check(a.ui.queue.isEmpty(), "clock or hide task retained");
        a.ui.step();
        check(a.ui.queue.isEmpty(), "callback revived after leave");
    }

    // Run the native subtitle listener's expiry code with a long cue and a newer overlapping cue.
    static class SystemPlayer {
        final Handler main = new Handler(Looper.getMainLooper());
        boolean prepared = true, released;
        int captionVersion;
        Runnable captionExpiry, clearCaption;
        String shown;
        // LOADS
        long getDurationUs(){return 90000000;}
        void caption(CharSequence text){
            // CANCEL CAPTION
            shown=text.toString();
        }
        void cue(String text){
            SystemPlayer owner=this, data=this;
            caption(text);
            // POST CAPTION
        }
        void release(){
            released=true;
            // RELEASE CAPTION
            caption("");
        }
    }
    static void captions(){
        SystemPlayer p = new SystemPlayer();
        p.cue("first");
        Runnable late=p.main.queue.get(0);
        for(int i=1;i<N;i++) p.cue("current");
        late.run();
        check("current".equals(p.shown), "late cue erased the new caption");
        int pending = p.main.queue.size();
        p.main.step();
        check(p.shown.isEmpty(), "current subtitle never expired");
        for(int i=0;i<N;i++) p.cue("last");
        p.release();
        System.out.println("overlappingCues="+pending+" afterRelease="+p.main.queue.size());
        check(pending==(baseline?N:1) && p.main.queue.size()==REMAINING, "caption expiry queue");
        SystemPlayer mounting = new SystemPlayer();
        Runnable cleanup=()->{if(mounting.released)mounting.shown="discard";};
        mounting.main.post(cleanup);
        FutureTask<Void> waiting = new FutureTask<>(()->null);
        mounting.main.post(waiting);
        mounting.release();
        mounting.main.step();
        System.out.println("postedMountCleaned="+("discard".equals(mounting.shown))+" pendingCallDone="+waiting.isDone());
        check("discard".equals(mounting.shown)==CLEANED && waiting.isDone()==CLEANED, "cleanup or caller lost");
    }
    // EXTRA
    public static void main(String[] args) throws Exception {
        try {
            queued(false);
            queued(true);
            switchLoop();
            captions();
            loads();
            lifecycle();
        } finally { PLAYER_INIT.shutdownNow(); }
    }
}
"""


MOBILE = """
    static class Overlay {
        final MainActivity a;
        boolean closed;
        int updates;
        Overlay(MainActivity a){ this.a = a; }
        void updateHudAndMiniBar(){ updates++; }
        // PULSE
    }
    static void cancelFullscreenLiveStallWatchdog(MainActivity a){}
    static void cancelFullscreenLiveHealthyReset(MainActivity a){}
    static void inline() throws Exception {
        MainActivity a = new MainActivity();
        ThreadPoolExecutor worker=(ThreadPoolExecutor)Executors.newFixedThreadPool(1);
        CountDownLatch release=new CountDownLatch(1);
        AtomicInteger late=new AtomicInteger(), other=new AtomicInteger();
        INLINE_SETUP
        try {
            worker.execute(()->{
                try { release.await(5,TimeUnit.SECONDS); } catch(InterruptedException ignored){}
            });
            worker.execute(other::incrementAndGet);
            for(int i=0;i<N;i++){
                INLINE_SUBMIT
                INLINE_CLEAR
            }
            check(worker.getQueue().size()==(baseline?N+1:1),"inline cancellation affected shared pool");
            release.countDown();
            worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            System.out.println("inlineObsolete="+late+" unrelated="+other);
            check(late.get()==(baseline?N:0) && other.get()==1,"inline or unrelated dispatch");
        } finally {release.countDown();worker.shutdownNow();}
    }
    static void lifecycle() throws Exception {
        inline();
        MainActivity a = new MainActivity();
        Overlay overlay = a.mobilePlayerOverlay = new Overlay(a);
        a.ui.post(overlay.pulse);
        start(a);
        for(int i=0;i<N;i++){
            pausePlaybackTicks(a, true);
            a.ui.step();
            pausePlaybackTicks(a, false);
            pausePlaybackTicks(a, false);
            check(a.ui.queue.size()==2, "missing or duplicate clock/HUD");
            a.ui.step();
        }
        int stopped=a.ticks-1-N;
        System.out.println("stopStart="+N+" stoppedTicks="+stopped+" stoppedHud="+(overlay.updates-N));
        check(stopped==(baseline?N:0) && overlay.updates==N+stopped, "background polling");
        pausePlaybackTicks(a,false);  // background playback enabled
        a.ui.step();
        check(a.ticks==N+stopped+2 && a.ui.queue.size()==2, "background playback interrupted");
        pausePlaybackTicks(a,true);
        leave(a);
        a.ui.removeCallbacks(overlay.pulse);
        a.mobilePlayerOverlay=null;
        pausePlaybackTicks(a,false);
        MainActivity b=new MainActivity();
        for(int i=0;i<N;i++){
            WATCH;
            leave(b);
        }
        System.out.println("deadlinesAfterExit="+b.ui.queue.size());
        check(b.ui.queue.size()==(baseline?N:0), "prepare timeouts retained");
    }
"""


TV_HOST = """
    static class Screen { boolean player=true; }
    PlaybackControls playbackControls;
    Screen current=new Screen();
    StoppedPlayback stoppedTvPlayback;
    PlaybackControls playingBookmark;
    boolean miniMode;
    int resumeAt, restores;
    boolean isTvDevice(){return true;}
    boolean isCast(){return false;}
    boolean isLive(){return false;}
"""
TV_STOP = """
    static class SystemClock { static long elapsedRealtime(){return 0;} }
    static class PlaybackControls {
        Cms.Site site;
        Cms.Video video;
        Cms.Episode resolved;
        int position;
        boolean playWhenPrepared, dialogOpen;
        int displayPosition(int value){return value;}
        static PlaybackControls SESSION_SLEEP_TIMER=new PlaybackControls();
        boolean tick(long ts){return false;}
        static void markSleepTimerInPlaceSwitch(){}
    }
    static void finishAndFlushSeek(MainActivity a){}
    static int safeCurrentPosition(MoviePlayer p){return 12345;}
    static void releasePlayer(MainActivity a, boolean keepScope){leave(a); a.playbackControls=null;}
    static void playerPage(MainActivity a,Cms.Site s,Cms.Video v,Cms.Episode ep,boolean play){
        a.restores++;
        a.playbackControls=new PlaybackControls();
        start(a);
        a.playing=play;
    }
    static void resumeLoop(){
        MainActivity a=new MainActivity();
        a.playbackControls=new PlaybackControls();
        start(a);
        for(int i=0;i<N;i++){
            MoviePlayer current=a.player;
            boolean play=a.playing=i%2==0;
            suspendStoppedPlayback(a);
            suspendStoppedPlayback(a);
            check(current.releases==1 && a.player==null,"stop failed");
            restoreStoppedPlayback(a);
            restoreStoppedPlayback(a);
            check(a.playing==play && a.resumeAt==12345 && a.restores==i+1,"lost return state");
        }
        System.out.println("resume="+a.restores+" pendingBeforeTick="+a.ui.queue.size());
        check(a.ui.queue.size()==(baseline?N+1:1), "old return clocks");
        a.ui.step();
        check(a.ui.queue.size()==1, "more than one active clock");
        suspendStoppedPlayback(a);
        a.current=new MainActivity.Screen();
        restoreStoppedPlayback(a);
        check(a.player==null && a.stoppedTvPlayback==null,"restarted on another screen");
    }
"""


TV = """
    static class TvPlaybackRecovery { static void forget(MoviePlayer p){} }
    static class BlurayIsoProxy {
        static int released;
        static void releaseLeaseIfActive(String lease){ released++; }
    }
    static class Watchdog { boolean isCurrent(){return true;} }
    static void handoff(MainActivity a, MoviePlayer ready){
        final int ticket=a.generation, sessionId=a.playbackSessionId;
        Watchdog liveWatchdog = null;
        String[] mountedIsoLease = {"fixture"};
        // HANDOFF
            a.player=ready;
        });
    }
    static void lifecycle(){
        resumeLoop();
        int released=0;
        for(int i=0;i<N;i++){
            MainActivity a=new MainActivity();
            MoviePlayer candidate=new MoviePlayer();
            handoff(a,candidate);
            a.generation++;
            leave(a);
            a.ui.removeCallbacksAndMessages(null);
            for(Handler h:Handler.all) h.step();
            check(a.player==null, "late attach");
            released+=candidate.releases;
            Handler.all.clear();
        }
        System.out.println("destroyWhileReady="+N+" releases="+released+" leases="+BlurayIsoProxy.released);
        check(released==(baseline?0:N) && released==BlurayIsoProxy.released, "lost player or lease");
        MainActivity active=new MainActivity();
        MoviePlayer current=new MoviePlayer();
        handoff(active,current);
        for(Handler h:Handler.all) h.step();
        check(active.player==current && current.releases==0,"fresh handoff");
        leave(active);
        check(current.releases==1,"installed player leaked");

        ThreadPoolExecutor pageWorker=(ThreadPoolExecutor)Executors.newFixedThreadPool(1);
        pageWorker.execute(()->{});
        // SHUTDOWN
        System.out.println("pageWorkerShutdown="+pageWorker.isShutdown());
        boolean stopped=pageWorker.isShutdown();
        pageWorker.shutdownNow();
        check(stopped!=baseline, "page worker lifetime");
    }
"""


def mobile(read, controller, activity, old, tmp):
    inline = read("MobileInlinePlayer")
    overlay = read("MobilePlayerOverlay")
    host = "MainActivity playbackControls; Overlay mobilePlayerOverlay; Object playbackLayer=new Object();"
    pulses = between(overlay, "private final Runnable pulse =", "\n            };") + "\n            };"
    code = between(controller, "static final ExecutorService PLAYER_RESOLVE", "static final ExecutorService STORAGE")
    clock = method(controller, "static void clock(MainActivity a, int ticket, int sessionId)")
    if old:
        clock = clock.replace(between(clock, "a.syncAutoPip();", "a.ui.postDelayed"), "tickClock(a);")
        code += "static void pausePlaybackTicks(MainActivity a,boolean paused){}\n"
        submit, watch = "PLAYER_INIT.execute(work)", "b.ui.postDelayed(()->{},25000)"
        assert "PLAYER_INIT.execute(" in controller and "a.worker.execute(" in inline
        assert "prepareTimeoutMs > 0L" in inline and "prepareTimeoutMs > 0L" in controller
    else:
        (tmp / "MobilePlayerPreparation.java").write_text(
            read("MobilePlayerPreparation").replace("package com.cloud.movie;", ""), encoding="utf8")
        host += " final MobilePlayerPreparation fullscreenPreparation=new MobilePlayerPreparation();"
        pulses += method(overlay, "void syncPulse()")
        code += method(controller, "private static void clearFullscreenTasks(")
        code += method(controller, "static void pausePlaybackTicks(")
        submit = "a.fullscreenPreparation.submit(PLAYER_INIT, work)"
        watch = "b.fullscreenPreparation.watch(b.ui,()->{},25000)"
        full_calls = "".join(controller.split())
        inline_calls = "".join(inline.split())
        assert "a.fullscreenPreparation.submit(PLAYER_INIT," in full_calls
        assert "a.fullscreenPreparation.watch(a.ui," in full_calls
        assert "preparation.submit(a.worker," in inline_calls and "preparation.watch(a.ui," in inline_calls
        assert "preparation.clear(a.ui)" in method(inline, "private void releaseInternalPlayer(boolean")
        assert "clearFullscreenTasks(a)" in method(controller, "static void prepareInPlaceSwitch(")
        assert "pausePlaybackTicks(this, false)" in method(activity, "protected void onStart(")
        assert "pausePlaybackTicks(this, !keepBgPlay || isFinishing())" in method(activity, "protected void onStop(")
    release = method(controller, "static void releasePlayer(MainActivity a, String keepCloudLeaseId, String")
    leave = between(release, "a.fullscreenPlaybackSession++;", "ISO_PROBE_IN_FLIGHT.remove(a);")
    extra = MOBILE.replace("// PULSE", pulses).replace("WATCH", watch)
    extra = extra.replace("INLINE_SETUP", "" if old else "MobilePlayerPreparation prep=new MobilePlayerPreparation();")
    extra = extra.replace("INLINE_SUBMIT", "worker.execute(late::incrementAndGet);" if old
                          else "prep.submit(worker,late::incrementAndGet);")
    extra = extra.replace("INLINE_CLEAR", "" if old else "prep.clear(a.ui);")
    return (host, code + clock, submit, leave, "clock(a,a.generation,a.fullscreenPlaybackSession)", extra)


def tv(controller, activity, old):
    code = between(controller, "private static final ExecutorService PLAYER_RESOLVE", "static final ExecutorService STORAGE")
    code += method(controller, "private static void detachPlayer(")
    code += method(controller, "private static void safeReleasePlayer(")
    clock = method(controller, "static void clock(")
    # Replace only the UI/decoder sample. Keep the ownership guard and rescheduling.
    end = "a.ui.postDelayed(() -> clock" if old else "if (ticket != a.generation || sessionId != a.playbackSessionId || a.player == null)"
    code += clock.replace(between(clock, "SourcePreferences.notePlayback", end), "tickClock(a);\n")
    code += "static class Surface{} static class VideoOutput{} static class Cms {static class Site{} static class Video{} static class Episode{}}"
    release = method(controller, "static void releasePlayer(MainActivity a, boolean")
    for body in (release, method(controller, "static void prepareInPlaceSwitch("),
                 method(controller, "static void releaseFailedVod(")):
        assert body.index("a.playbackSessionId++") < body.index("detachPlayer(a)")
    assert "releasePlayer(a, true)" in method(controller, "static void suspendStoppedPlayback(")
    submit = "PLAYER_INIT.execute(work)" if old else "submitPlayerInit(a, work)"
    assert ("PLAYER_INIT.execute(" if old else "submitPlayerInit(a,") in "".join(controller.split())
    ready = controller.split("final boolean notifiedMpvFallback = mpvBusyFallback[0];", 1)[1]
    post = ready[:ready.index("if (useSystemBackend")].strip()
    if "owner.current()" in post:
        post = between(controller, "final PlayerPageOwner owner =", "\n") + "\n" + post
    destroy = method(activity, "protected void onDestroy(")
    assert destroy.index("generation++") < destroy.index("releasePlayer()") < destroy.index("ui.removeCallbacksAndMessages(null)")
    shutdown = "pageWorker.shutdownNow();" if "pageWorker.shutdownNow();" in destroy else ""
    extra = TV.replace("// HANDOFF", post).replace("// SHUTDOWN", shutdown)
    code += TV_STOP + between(controller, "static final class StoppedPlayback", "static void playerPage(")
    return (TV_HOST, code, submit, "a.playbackSessionId++; detachPlayer(a);",
            "clock(a,a.generation,a.playbackSessionId,null,null,null,null,null)", extra)


SUBTITLE = """
    static void loads() throws Exception {
        SystemPlayer p=new SystemPlayer();
        CountDownLatch first=new CountDownLatch(1), blocked=new CountDownLatch(2), unblock=new CountDownLatch(1);
        AtomicInteger done=new AtomicInteger();
        List<Thread> readers=new ArrayList<>();
        Runnable load=()->{
            blocked.countDown();
            first.countDown();
            try { unblock.await(10,TimeUnit.SECONDS); }
            catch(InterruptedException e){ throw new AssertionError(e); }
            done.incrementAndGet();
        };
        int rejected=0;
        try {
            for(int i=0;i<40;i++){
                try { p.read(load,readers); }
                catch(RejectedExecutionException full){rejected++;}
                if(i==0)check(first.await(5,TimeUnit.SECONDS),"first read did not start");
                if(i==1)check(blocked.await(5,TimeUnit.SECONDS),"subtitle reads did not start");
            }
            int waiting=p.poolSize();
            p.release();
            int remaining=p.poolSize();
            System.out.println("subtitleReads threads="+(readers.isEmpty()?p.threads():readers.size())
                +" queued="+waiting+" rejected="+rejected+" afterExit="+remaining);
            check(waiting==WAITING && remaining==LEFT && rejected==REJECTED, "subtitle queue");
        } finally {
            unblock.countDown();
            for(Thread t:readers)t.join(5000);
            p.finish();
        }
        check(done.get()==(baseline?40:2),"discarded pending subtitle read");
    }
"""


def subtitle_reads(edition, system, old):
    release = method(system, "public void release()")
    if edition == "mobile":
        pool = "SUBTITLE_EXECUTOR"
        code = between(system, "private static final java.util.concurrent.ThreadPoolExecutor SUBTITLE_EXECUTOR",
                       "private InputStream subtitleInput(")
        if old:
            submit, cancel = "SUBTITLE_EXECUTOR.execute(load);", ""
        else:
            code += between(system, "private final java.util.concurrent.atomic.AtomicLong subtitleMountGen",
                            "    @Override\n    public void addExternalSubtitle(").replace("@Override", "")
            submit, cancel = "loadSubtitle(subtitleMountGen.incrementAndGet(),load);", "cancelPendingSubtitleMount();"
        sizes = (38, 38, 0) if old else (1, 0, 0)
    elif old:
        code = ""
        pool = None
        submit = between(system, "Thread load =", "load.start();") + "load.start();"
        submit = submit.replace(between(submit, "() -> {", '"system-subtitle-load"'), "work, ")
        submit = submit.replace("load.start();", "readers.add(load); load.start();")
        cancel = ""
        sizes = (0, 0, 0)
    else:
        pool = "SUBTITLE_READS"
        code = between(system, "private static final ThreadPoolExecutor SUBTITLE_READS",
                       "    @Override\n    public void addExternalSubtitle(")
        submit, cancel = "queueSubtitle(load);", "cancelSubtitleLoads();"
        sizes = (32, 0, 6)
    if cancel:
        assert cancel in release
    arg = "load" if pool else "work"
    code += "void read(Runnable " + arg + ",List<Thread> readers){" + submit + "}\n"
    if pool:
        code += f"""int threads(){{return {pool}.getPoolSize();}}
            int poolSize(){{return {pool}.getQueue().size();}}
            void finish() throws Exception {{
                {pool}.shutdown();
                check({pool}.awaitTermination(5, TimeUnit.SECONDS),"subtitle reader stalled");
            }}"""
    else:
        code += "int poolSize(){return 0;} int threads(){return 0;} void finish(){}"
    test = SUBTITLE.replace("WAITING", str(sizes[0])).replace("LEFT", str(sizes[1])).replace("REJECTED", str(sizes[2]))
    return code, cancel, test


def run(edition, ref=None):
    src = Path("android-" + edition) / "src/main/java/com/cloud/movie"
    if edition == "tv":
        src /= "tv"

    def read(name):
        path = src / (name + ".java")
        if not ref:
            return (ROOT / path).read_text(encoding="utf8")
        return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"], cwd=ROOT, encoding="utf8")

    print(edition, ref or "working tree", flush=True)
    controller, activity, system = map(read, ["PlaybackController", "MainActivity", "SystemPlayer"])
    old = "a.ui.postDelayed(() -> clock(" in controller
    if not ref and old:
        raise AssertionError("unowned clock")
    with TemporaryDirectory(prefix="ct80-", dir=ROOT) as work:
        tmp = Path(work)
        parts = (mobile(read, controller, activity, old, tmp) if edition == "mobile"
                 else tv(controller, activity, old))
        host, code, submit, leave, start, extra = parts
        cancel = between(method(system, "private void caption("), "caption(CharSequence text) {",
                         "if (subtitleListener").split("{", 1)[1]
        post = system.split("owner.caption(plainCaption(text));", 1)[1].split("\n                    },", 1)[0]
        release = method(system, "public void release()")
        assert 'caption("");' in release
        purge = "main.removeCallbacksAndMessages(null);" if "main.removeCallbacksAndMessages(null)" in release else ""
        reads, cancel_reads, test = subtitle_reads(edition, system, old)
        probe = PROBE.replace("// LOADS", reads).replace("// EXTRA", test + extra)
        for key, val in {
                "BASELINE": str(old).lower(), "// HOST": host,
                "// CONTROLLER": code + method(controller, "static void scheduleHide("),
                "SUBMIT": submit, "LEAVE": leave, "START": start,
                "// CANCEL CAPTION": cancel, "// POST CAPTION": post,
                "// RELEASE CAPTION": cancel_reads + purge, "REMAINING": "N" if old and not purge else "0",
                "CLEANED": str(not purge).lower()}.items():
            probe = probe.replace(key, val)
        (tmp / "Probe.java").write_text(probe, encoding="utf8")
        (tmp / "Handler.java").write_text(HANDLER, encoding="utf8")
        (tmp / "Looper.java").write_text("package android.os; public class Looper {"
            "public static Looper getMainLooper(){return null;}}", encoding="utf8")
        subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", tmp,
                        *tmp.glob("*.java")], cwd=ROOT, check=True, timeout=45)
        subprocess.run(["java", "-Xmx32m", "-XX:+UseSerialGC", "-cp", tmp, "Probe"],
                       cwd=ROOT, check=True, timeout=45)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("edition", nargs="?", choices=["mobile", "tv"], help="default: both, sequentially")
    parser.add_argument("--compare-ref", help="also run the pre-CT-80 implementation")
    args = parser.parse_args()
    for edition in ([args.edition] if args.edition else ["mobile", "tv"]):
        if args.compare_ref:
            run(edition, args.compare_ref)
        run(edition)
