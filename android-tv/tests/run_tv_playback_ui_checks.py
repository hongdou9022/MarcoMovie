"""TV playback UI hot paths. Compile production methods with deterministic JVM doubles, no device."""
import argparse
from pathlib import Path
import subprocess
import tempfile
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
TV = Path("android-tv/src/main")
SRC = TV / "java/com/cloud/movie/tv"


def between(s, first, after):
    start = s.index(first)
    return s[start:s.index(after, start)]


def method(s, signature):
    return between(s, "\n    " + signature, "\n    }") + "\n    }\n"


def page_owner(controller):
    if "final PlayerPageOwner owner =" not in controller:
        return "", ""
    return (method(controller, "private static final class PlayerPageOwner"),
            between(controller, "final PlayerPageOwner owner =", "\n") + "\n")


def probe(read):
    main, controls, chrome, controller, touch, player, guard, watch = (
        read(SRC / (name + ".java")) for name in (
            "MainActivity", "PlaybackControls", "PlayerChrome", "PlaybackController",
            "TouchPlayerGesture", "MoviePlayer", "hud/PlaybackStateProbe", "WatchStreamInfo"))
    # Keep the real clock's early and late ownership checks, overlay sync, tick and rescheduling.
    # Omit persistence, watchdog recovery and the player progress report itself.
    clock = method(controller, "static void clock(")
    stable = clock.split("action = PlaybackOutputState.WatchdogAction.REPORT_STALLED;")[1]
    clock = (between(clock, "static void clock(", "SourcePreferences.notePlayback") + """
        PlaybackOutputState outputState = a.output;
        PlaybackOutputState.WatchdogAction action = PlaybackOutputState.WatchdogAction.NONE;
        Surface curSurface = null;
        boolean mpvVoOk = false;
    """ + stable[stable.index("}")+1:stable.index("if (action ==")]
             + "if (!a.seekGesture.active) {\n" + clock[clock.index("if (a.playbackControls != null) a.playbackControls.tick();"):])
    clock = clock.replace("} catch (Exception ignored) {\n        }", "")
    # Keep ownership and UI delivery, leaving recovery and network sampling to their own suites.
    owner, capture = page_owner(controller)
    if "ready.setOnBufferingListener(this::onBuffering)" in controller:
        listener = between(controller, "private void onBuffering(boolean buf,", "\n        }")
        dispatch = ("(buf, pct) -> " + between(listener, "{", "return;") + "return;\n" +
                    between(listener, "outputState.onBufferingChanged(", "if (liveWatchdog") + "}")
    else:
        listener = between(controller, "ready.setOnBufferingListener(", "ready.setOnVideoOutputListener(")
        dispatch = (between(listener, "(buf, pct) ->", "return;") + "return;\n" +
                    between(listener, "outputState.onBufferingChanged(", "if (tvLiveOsd") + "}")
    tick = method(controls, "void tick()")
    tick = (tick[:tick.index("if (pendingResumeMs")] + "int actualPosition=a.player.position;\n"
            + tick[tick.index("int position = displayPosition(actualPosition);"):])
    changes = "public void onPictureInPictureModeChanged(boolean" in main
    return (HOST
            .replace("// PIP", method(main, "public void onPictureInPictureModeChanged(boolean") if changes else "")
            .replace("// RESUME", between(method(main, "protected void onResume()"), "foreground = true;",
                                         "if (libraryResume != null)"))
            .replace("// CLOCK", owner + clock + method(controller, "private static void syncChromeLoadingForOutputState("))
            .replace("// DISPATCH", capture + "ready.setOnBufferingListener(" + dispatch + ");")
            .replace("// NOTIFY", method(player, "public void setOnBufferingListener(")
                     + method(player, "protected void notifyBufferingChanged(")
                     + (method(player, "final boolean needsRebufferUidBaseline(")
                        if "needsRebufferUidBaseline(" in player else ""))
            .replace("// WATCH", "static " + watch[watch.index("final class WatchStreamInfo"):])
            .replace("// GUARD", method(guard, "public static boolean canRunSkipCountdown("))
            .replace("// HEADER", between(controls, "void refreshPlayPauseGlyph() {", "Button pp =") + "}\n"
                     + between(controls, "private void updateWatchHeader() {", "a.playerChrome.setWatchInfo") + "}")
            .replace("// CONTROLS", tick + method(controls, "boolean canRunSkipCountdown()")
                     + method(controls, "void syncSkipCountdownLifecycle()"))
            .replace("// GESTURE", method(touch, "void syncRuntimeState()"))
            .replace("// ENV", between(touch, "env.screenLocked = a.playerLocked;", "env.liveStream ="))
            .replace("// TICKER", between(chrome, "final Runnable persistentClockTicker =", "a.playerOverlay = overlay;"))
            .replace("// CHROME", between(chrome, "static final class OverlayState", "    boolean progressOnlyMode")
                     + between(chrome, "    void update() {", "    /** Subtle unobtrusive")
                     + "".join(method(chrome, sign) for sign in (
                         "void setBuffering(", "private void mirrorOverlayFields(", "void applyOutputOverlayMode(",
                         "void setLoadingStatus(", "private static String clampLoadingText(",
                         "private void syncPersistentLogoVisibility(", "void syncClockViews(",
                         "static boolean shouldShowTvTopRightHud(", "static boolean shouldSuppressLiveHudRedraws(",
                         "static boolean shouldBringTopRightHudToFront(", "static boolean shouldRefreshHudText("))))


HOST = r"""
package com.cloud.movie.tv;
import java.util.*;

class Probe {
    static boolean baseline;
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    static class Build { static class VERSION { static int SDK_INT; } }
    static class SystemClock {
        static long now;
        static long uptimeMillis(){return now;} static long elapsedRealtime(){return now;}
    }
    static class android { static class os {
        static class Build extends Probe.Build {}
        static class SystemClock extends Probe.SystemClock {}
    }}
    static class View {
        static final int GONE=8, VISIBLE=0, INVISIBLE=4;
        int visibility=GONE; String text="", description=""; boolean attached, active;
        interface OnAttachStateChangeListener {void onViewAttachedToWindow(View v); void onViewDetachedFromWindow(View v);}
        OnAttachStateChangeListener listener;
        void addOnAttachStateChangeListener(OnAttachStateChangeListener l){listener=l;}
        void attach(){attached=true;listener.onViewAttachedToWindow(this);}
        void detach(){attached=false;listener.onViewDetachedFromWindow(this);}
        boolean isAttachedToWindow(){return attached;}
        List<Runnable> pending=new ArrayList<>();
        void postDelayed(Runnable r,long ms){
            check(ms==(listener==null?1000:15000),"unexpected clock interval");
            pending.add(r);
        }
        void removeCallbacks(Runnable r){pending.removeIf(x->x==r);}
        void fire(){check(pending.size()==1,"expected one pending task"); pending.remove(0).run();}
        void setVisibility(int v){visibility=v;} int getVisibility(){return visibility;}
        boolean visible(){return visibility==VISIBLE;}
        void setContentDescription(String s){description=s;}
        String getContentDescription(){return description;}
        void start(boolean sampleUidBaseline){start();}
        String getText(){return text;} void setText(String s){text=s;} int length(){return text.length();}
        void setActive(boolean v){active=v;} void start(){active=true;} void stop(){active=false;}
        void setReducedMotion(boolean v){} void setAlpha(float v){} void invalidate(){} void bringToFront(){}
        View animate(){return this;} View alpha(float v){return this;} View setDuration(int ms){return this;}
        void cancel(){} int getChildCount(){return 0;} View getChildAt(int i){return null;}
        void setMiniModeSuppressed(boolean b){} void onControlsVisibilityChanged(boolean b){}
    }
    static class Cms { static class Site {String key="vod",name="fixture";}
        static class Video {String title="fixture";} static class Episode {String name="1";} static class Line extends Episode{} }
    static class JSONObject { int optInt(String key){return key.equals("width")?256:144;}
        int optInt(String key,int fallback){return fallback;}
        String optString(String key){return "";} double optDouble(String key,double d){return d;} }
    // WATCH
    static class MoviePlayer {
        int duration, durationReads, resolutions, badges, diagnostics, position, probes;
        boolean released, bufferingActive; int bufferingPercent=-2;
        boolean readySent=true, transferCounterInstalled; long lastMeasuredBytesPerSec=-1;
        final Object bufferingLock=new Object(); OnBufferingListener bufferingListener;
        interface OnBufferingListener {void onBufferingChanged(boolean b,int p);}
        static class Main { Queue<Runnable> jobs=new ArrayDeque<>(); void post(Runnable r){jobs.add(r);} }
        Main main=new Main();
        // NOTIFY
        void deliver(boolean b,int p){
            notifyBufferingChanged(b,p);
            notifyBufferingChanged(b,p);
            check(main.jobs.size()==1,"identical event must be filtered");
            main.jobs.remove().run();
        }
        int getDuration(){durationReads++;return 90000;} int getCurrentPosition(){return position;}
        String videoResolution(){resolutions++;return "256x144";} String mediaBadges(){badges++;return "144P";}
        JSONObject decoderDiagnostics(){diagnostics++;return new JSONObject();}
        int getVideoWidth(){return 256;} int getVideoHeight(){return 144;}
    }
    static class Activity {
        int queries; boolean platformPip;
        boolean isInPictureInPictureMode(){check(Build.VERSION.SDK_INT>=24,"API 23 query");queries++;return platformPip;}
        public void onPictureInPictureModeChanged(boolean p){}
        public void onPictureInPictureModeChanged(boolean p,Object config){onPictureInPictureModeChanged(p);}
    }
    static class MainActivity extends Activity {
        boolean inSystemPip, miniMode, controlsVisible, playerLocked, foreground=true, playing=true, prepared=true, reduced=true;
        int generation, playbackSessionId; Runnable playbackClock; Object markerHost, playbackLoading;
        View ui=new View(), playStatus=new View(), seekGesture=new View(), playbackLayer=new View();
        Cms.Line activeLine; Cms.Episode activeEpisode; Prefs prefs=new Prefs();
        MoviePlayer player=new MoviePlayer(), playingBookmark; Watchdog liveWatchdog;
        PlaybackOutputState output=new PlaybackOutputState(0,false,true);
        TouchPlayerGesture touchPlayerGesture; Controls playbackControls=new Controls(this);
        PlayerChrome playerChrome=new PlayerChrome(this);
        boolean isTvDevice(){return true;} boolean isPortrait(){return false;} int windowHeight(){return 720;}
        int dp(int v){return v;} boolean isFinishing(){return false;}
        MainActivity(){
            output.onSurfaceAttached(1,true,1); output.onVideoTrackPresence(true,1);
            output.onDecoderPrepared(2,true); output.onFirstFrameRendered(1,3);
            playerChrome.overlayState.setLoading(false); playerChrome.mirrorOverlayFields();
            int ticket=generation, sessionId=playbackSessionId;
            MoviePlayer ready=player; MainActivity a=this; PlaybackOutputState outputState=output;
            // DISPATCH
        }
        // HomeInputProbe exercises the real warmup and its scheduler. Here the PiP owner
        // only needs to record the handoff so the test cannot schedule work on the player.
        int warmupRequests;
        void resumeTvPhoneticWarmup(){ warmupRequests++; }
        // PIP
        void resume(){ // RESUME
        }
    }
    static class Surface{} static class VideoOutput{}
    static class Watchdog {void fail(String s){throw new AssertionError(s);}}
    static final String STALLED_NO_PICTURE_MESSAGE="stalled";
    static void showControls(MainActivity a,boolean show){a.controlsVisible=show;}
    static boolean isMpvVoConfigured(MoviePlayer p,Surface s){return false;}
    // CLOCK
    static class PlaybackStateProbe {
        static class Snapshot{}
        static Snapshot inspect(MoviePlayer p){p.probes++;return new Snapshot();}
        static boolean isPlaybackIntended(boolean playing,Snapshot snap){return playing;}
        static boolean isAudioFocusSuppressed(Snapshot s){return false;}
        // GUARD
    }
    static class PlayerGestureStateMachine {
        enum State { IDLE, LOCKED_IDLE, HOLD }
        enum InterruptReason { PIP_OR_MINI, BACKGROUND, SCREEN_LOCKED, AUDIO_FOCUS_LOST, PLAYBACK_PAUSED }
        State state=State.HOLD;
        State getState(){return state;} boolean isAnySpeedOverrideActive(){return false;}
        void setScreenLocked(boolean b,long ms){state=State.IDLE;}
    }
    static class TouchPlayerGesture {
        MainActivity a; PlayerGestureStateMachine fsm=new PlayerGestureStateMachine();
        TouchPlayerGesture(MainActivity a){this.a=a;}
        void cancelWithReason(PlayerGestureStateMachine.InterruptReason r){fsm.state=PlayerGestureStateMachine.State.IDLE;}
        // GESTURE
        boolean screenLocked, miniOrPip;
        boolean blocked(){TouchPlayerGesture env=this;
            // ENV
            return miniOrPip;
        }
    }
    static class PlayerHudPrefs { static boolean isSkipCountdownEnabled(MainActivity a){return true;} }
    static class Controls {
        MainActivity a; Cms.Site site=new Cms.Site(); WatchStreamInfo watchStream=new WatchStreamInfo();
        boolean modernTv=true;
        int pendingIntroSkipMs, skips; boolean transitioning, outroSkipCancelledForEpisode; long tail;
        TvMarkerTailGate markerTail=new TvMarkerTailGate(); Dialog activeDialog; Pill skipCountdownPill=new Pill();
        static class Dialog {boolean isShowing(){return true;}}
        class Pill {
            boolean active; int starts;
            boolean isActive(){return active;}
            void syncPlaybackGuard(){if(active && !canRunSkipCountdown()) active=false;}
            void start(boolean intro,int target,boolean hidden,boolean modal){active=true;starts++;}
        }
        Controls(MainActivity a){this.a=a;}
        void syncDanmuPlaybackState(){} void tickSleepTimer(){} boolean isUserSeeking(){return false;}
        void syncTimelineView(int p,int d){} void executeSkipAction(boolean intro,int target){skips++;}
        int displayPosition(int pos){return pos;} long outroPosition(int d){return tail;}
        // HEADER
        // CONTROLS
    }
    static class Prefs {
        static final String TV_PLAYER_TOP_RIGHT_HUD="hud", PLAYER_ALWAYS_SHOW_CLOCK="clock";
        boolean getBoolean(String key,boolean fallback){return fallback;}
    }
    static class LiveController {static boolean isTvLivePlayback(MainActivity a){return a.playerChrome.isLiveStream;}}
    static class PlayerChrome {
        MainActivity a;
        boolean modernTv=true, persistentLogoEnabled=true, manualHudShown, cornerEligible, quietStartup,
                isLiveStream, automaticEpisode, hdrSurfaceActive, progressOnlyMode;
        int lastVideoWidth, lastVideoHeight, updates, clocks, progress;
        String lastPersistentClockText="",lastWallClock="",lastWallClockText=""; Cms.Video chromeVideo;
        View loadingPill=new View(), loadingSpeedMonitor=new View(), loadingText=new View(), loadingSubText=new View(),
                brandLoader=new View(), tvMinimalPauseBadge=new View(), state=new View(), centerRow=new View(),
                persistentClock=new View(), tvTopRightHud=new View(), wallClock=new View(), hudProgressView=new View(),
                persistentTitleLogo=new View(), startSpecBanner, resolution=new View(), badgeRow=new View(), titleView;
        // R3HudChecks exercises the banner geometry. Track layout requests across PiP here.
        int bannerLayouts;
        void syncStartSpecBannerSafeLayout(Object rect){bannerLayouts++;}
        Runnable fadeCorner=()->{};
        PlayerChrome(MainActivity a){this.a=a;
            hudProgressView.setText("0");
            // TICKER
        }
        void updateTvTouchBack(){updates++;} void syncSlimProgressVisibility(int d,boolean live){progress++;}
        void syncSleepHudPill(long ms){} void syncTvScrubCapsule(){} void syncErrorPanel(){} void focusPrimaryErrorAction(){}
        void updatePlaybackHud(int pos,int dur,boolean live){hudProgressView.setText(""+pos);}
        String formatWallTime(){clocks++;return ""+(SystemClock.now/60000);} String styledWallTime(String s){return s;}
        String activeSiteName(){return "";} String formatStyle1HeaderTitle(String... args){return "";}
        String buildHudBadgeLabels(String s,int w,int h,String l,String e,boolean live){return s;}
        void renderBadgePills(String s){}
        // CHROME
    }
    static void clocks(int api){
        Build.VERSION.SDK_INT=api;
        MainActivity a=new MainActivity(); PlayerChrome c=a.playerChrome;
        for(int i=0;i<32;i++){c.persistentClock.attach();c.persistentClock.detach();}
        check(c.persistentClock.pending.isEmpty(),"detached ticker");
        c.persistentClock.attach();
        for(int i=0;i<90;i++){
            SystemClock.now=i*1000; a.player.position=i*1000;
            if(i==0) clock(a,0,0,null,null,null,null,null); else a.ui.fire();
            if(i%15==14)c.persistentClock.fire();
            check(c.tvTopRightHud.visible(),"HUD visible");
            check(c.persistentClock.text.equals(""+(i/60)),"clock minute");
        }
        check(a.ui.pending.size()==1 && c.persistentClock.pending.size()==1,"clock ownership");
        a.playbackSessionId++; a.ui.fire();
        a.playerChrome=new PlayerChrome(a); c.persistentClock.fire();
        check(a.ui.pending.isEmpty() && c.persistentClock.pending.isEmpty(),"old session stopped");
        System.out.printf("API%d 90 ticks + 6 wall refreshes: PiP=%d updates=%d clocks=%d skipProbes=%d%n",
            api,a.queries,c.updates,c.clocks,a.player.probes);
        check(a.queries==(baseline && api>=24?276:0),"steady PiP");
        check(c.updates==(baseline?180:90) && c.clocks==c.updates+6,"steady render count");
        check(a.player.probes==(baseline?90:0),"no outro");
    }
    static void buffers(boolean visible){
        MainActivity a=new MainActivity(); PlayerChrome c=a.playerChrome; MoviePlayer p=a.player;
        a.controlsVisible=visible;
        c.tvTopRightHud.setVisibility(visible?View.GONE:View.VISIBLE); // already displayed before rebuffer
        for(int n=0;n<240;n++){
            SystemClock.now=n*50; boolean active=n%2==0;
            p.deliver(active,active?-1:100);
            check(c.buffering==active && a.output.buffering==active && c.loadingPill.visible()==active,
                  "each edge delivered");
            check(c.loadingSpeedMonitor.active==active && c.brandLoader.active==active,"loading feedback");
            check(!c.tvMinimalPauseBadge.visible() && !c.state.visible(),"playing");
        }
        System.out.printf("240 edges controls=%b: PiP=%d full=%d clocks=%d progress=%d duration=%d res=%d badges=%d diagnostics=%d%n",
            visible,a.queries,c.updates,c.clocks,c.progress,p.durationReads,p.resolutions,p.badges,p.diagnostics);
        int renders=baseline?240:0, metadata=baseline?(visible?240:120):0;
        check(a.queries==(visible?0:renders) && c.updates==renders && c.clocks==renders,"buffer UI");
        check(c.progress==renders && p.durationReads==renders,"buffer progress");
        check(p.resolutions==metadata && p.badges==metadata && p.diagnostics==(baseline?2:0),"buffer media info");
        check(a.ui.pending.isEmpty() && p.main.jobs.isEmpty(),"no deferred rendering");
        c.resolution.setVisibility(View.VISIBLE); // exercise the visible resolution label
        a.controlsVisible=true; c.update();
        check(p.resolutions==metadata+1 && p.diagnostics>0 && c.wallClock.visible(),"show updated toolbar");
        c.modernTv=a.playbackControls.modernTv=false; a.playing=false;
        p.deliver(true,43);
        check(c.bufferingPercent==43 && c.loadingPill.description.contains("43%") && !c.state.visible(),"percent");
        p.deliver(false,100);
        check(c.state.visible() && a.playStatus.visible(),"paused recovery");
        a.controlsVisible=false; p.deliver(true,66); p.deliver(false,100);
        check(c.tvMinimalPauseBadge.visible(),"minimal pause");
        a.miniMode=true; p.deliver(true,23);
        check(!c.loadingPill.visible() && !c.tvMinimalPauseBadge.visible(),"mini");
        a.miniMode=false; p.deliver(false,100);
        c.overlayState.setWaitingForFirstFrame(true,true); c.mirrorOverlayFields();
        p.deliver(true,7); p.deliver(false,100);
        check(c.waitingForFirstFrame && c.loadingPill.visible(),"first frame still pending");
        clock(a,0,0,null,null,null,null,null);
        check(!c.waitingForFirstFrame && !c.loadingPill.visible(),"first frame cleared");
        c.overlayState.setTerminalError("fault"); c.update();
        p.deliver(true,25); p.deliver(false,100);
        check(c.terminalError && !c.loadingPill.visible() && !c.brandLoader.active,"fault wins");
        c.overlayState.applyOutputOverlayMode(PlaybackOutputState.UiOverlayMode.READY_CLEAN,"",true); c.update();
        c.isLiveStream=true; int before=c.updates;
        p.deliver(true,27); p.deliver(false,100);
        check(!c.loadingPill.visible() && c.updates==before+2,"live OSD path");
        c.isLiveStream=false;
        p.notifyBufferingChanged(true,5); a.playbackSessionId++; p.main.jobs.remove().run();
        check(!c.buffering && !a.output.buffering,"old player ignored");
        a.ui.fire(); check(a.ui.pending.isEmpty(),"no stale timer");
        MainActivity leaving=new MainActivity(); MoviePlayer old=leaving.player;
        old.notifyBufferingChanged(true,12); old.released=true; old.main.jobs.remove().run();
        check(!leaving.output.buffering && !leaving.playerChrome.loadingPill.visible(),"released listener");
    }
    static void modes(int api){
        Build.VERSION.SDK_INT=api;
        MainActivity a=new MainActivity(); PlayerChrome c=a.playerChrome; Controls b=a.playbackControls;
        a.touchPlayerGesture=new TouchPlayerGesture(a);
        a.resume(); c.syncClockViews(); b.skipCountdownPill.active=true;
        check(a.queries==0 && c.persistentTitleLogo.visible() && b.canRunSkipCountdown(),"normal");
        if(api==23)return;
        a.platformPip=true;
        if(api==24)a.onPictureInPictureModeChanged(true); else a.onPictureInPictureModeChanged(true,new Object());
        check(!c.persistentTitleLogo.visible() && c.tvTopRightHud.visible()
                && !b.skipCountdownPill.active && !b.canRunSkipCountdown(),"enter");
        check(a.touchPlayerGesture.blocked() && a.touchPlayerGesture.fsm.state==PlayerGestureStateMachine.State.IDLE,"touch");
        b.tail=5000; a.player.position=4999; int before=a.player.probes; b.tick();
        check(a.player.probes==before,"early tail probe");
        a.player.position=5000; b.tick();
        check(b.skipCountdownPill.starts==0 && a.queries==0,"blocked tail");
        a.resume(); check(a.inSystemPip && a.queries==1,"visible PiP");
        a.miniMode=true; a.platformPip=false;
        if(api==24)a.onPictureInPictureModeChanged(false); else a.resume();
        check(!a.inSystemPip && a.miniMode && !b.canRunSkipCountdown() && a.touchPlayerGesture.blocked(),"independent mini");
        a.miniMode=false; a.foreground=false; b.tick(); check(b.skipCountdownPill.starts==0,"background");
        a.resume(); c.syncClockViews(); b.tick();
        check(c.persistentTitleLogo.visible() && !a.touchPlayerGesture.blocked() && b.skipCountdownPill.starts==1,"return");
        int queries=a.queries;
        int layouts=c.bannerLayouts;
        check(layouts>=2,"reposition start banner after logo transitions");
        for(int i=0;i<30;i++){b.syncSkipCountdownLifecycle();c.syncClockViews();a.touchPlayerGesture.blocked();}
        check(a.queries==queries && b.skipCountdownPill.active,"countdown, gesture and HUD stay local");
        check(c.bannerLayouts==layouts,"stable logo never remeasures the start banner");
        a.playing=false; a.player.deliver(true,30);
        check(!b.skipCountdownPill.active,"pause still dismisses");
        a.playbackControls=null; int reads=c.clocks;
        a.onPictureInPictureModeChanged(true); a.onPictureInPictureModeChanged(false);
        check(c.clocks==reads && !new MainActivity().inSystemPip,"exit and recreation");
    }
    public static void main(String[] args){
        baseline=Boolean.parseBoolean(args[0]);
        clocks(23); clocks(24); buffers(false); buffers(true);
        if(!baseline){modes(23); modes(24); modes(26);}
    }
}
"""


def run(ref=None):
    def read(path):
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"], cwd=ROOT, encoding="utf8")
        return (ROOT / path).read_text("utf8")

    android = "{http://schemas.android.com/apk/res/android}"
    manifest = ElementTree.fromstring(read(TV / "AndroidManifest.xml"))
    activity = next(a for a in manifest.findall("application/activity") if a.get(android+"name")==".MainActivity")
    assert activity.get(android+"supportsPictureInPicture", "false") == "false", "review PiP startup if opted in"
    print(ref or "working tree", flush=True)
    with tempfile.TemporaryDirectory(dir=ROOT, prefix="tv-ui-") as tmp:
        files = []
        for name in ("Probe", "PlaybackOutputState", "TvMarkerTailGate", "WatchSpecs"):
            path = Path(tmp) / (name + ".java")
            path.write_text(probe(read) if name == "Probe" else read(SRC / path.name), encoding="utf8")
            files.append(path)
        subprocess.run(["javac", "-encoding", "UTF-8", "--release", "8", "-d", tmp, *files], cwd=ROOT, check=True)
        subprocess.run(["java", "-cp", tmp, "com.cloud.movie.tv.Probe", str(bool(ref))], cwd=ROOT, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref", help="also verify the pre-CT92 baseline (d502f39c)")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref)
    run()
    print("PASS TV playback UI and PiP")
