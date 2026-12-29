"""Replay the TV error callback, queued reopen and retry budget without a device or network."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from java_dependencies import JAVA_DEPENDENCIES_DIR, ensure_json_jar, verified_file
from run_tv_playback_ui_checks import page_owner

ROOT = Path(__file__).resolve().parents[2]
SRC = Path("android-tv/src/main/java/com/cloud/movie/tv")


def between(s, first, end):
    i = s.index(first)
    return s[i:s.index(end, i)]


def method(s, signature):
    return between(s, "\n    " + signature, "\n    }") + "\n    }\n"


def source(ref):
    def read(name):
        path = SRC / (name + ".java")
        if ref:
            return subprocess.check_output(["git", "show", f"{ref}:{path.as_posix()}"],
                                           cwd=ROOT).decode()
        return (ROOT / path).read_text(encoding="utf-8")

    pc, movie, cms, media = map(read, ("PlaybackController", "MoviePlayer", "Cms", "MediaOptions"))
    controls = read("PlaybackControls")
    resume = (between(controls, "boolean explicitRestart = a.resumeAt", "pendingResumeMs = 0;") +
              between(controls, "if (!historyResume || !a.player.atHlsResume(seek))", "if (historyResume) {") +
              "}}}")
    owner, capture = page_owner(pc)
    if "class PlayerErrorHandler" in pc:
        listener = method(pc, "private static final class PlayerErrorHandler")
        # Run the same parts of the listener as the inline baseline using the enclosing test inputs.
        policy = read("TvPlaybackErrorPolicy")
        owner += "static " + policy[policy.index("final class TvPlaybackErrorPolicy"):]
        callback = (capture + "class Recovery { boolean run() {\n" +
                    between(listener, "if (!owner.owns(ready))", "if (cmsRefreshStarted") +
                    between(listener, "int preservedResumePos =", "int failedExtLoopPort") +
                    between(listener, "if (reconnect(", "boolean isLiveForIso") + "return false; }\n" +
                    between(listener, "private boolean reconnect(", "private void restartWithFallback(") +
                    between(listener, "private boolean fallbackBackend(", "if (mp instanceof MpvPlayer") +
                    "return false; }} if (new Recovery().run()) return true;\n")
    else:
        listener = pc[pc.index("ready.setOnErrorListener("):]
        callback = (capture + between(listener, "if (!owner." if owner else "if (ticket", "if (cmsRefreshStarted") +
                    between(listener, "int preservedResumePos", "int failedExtLoopPort") +
                    between(listener, "boolean stuckTimeout", "if (mp instanceof MpvPlayer"))
    # Execute the native backend's actual selection conditions, including container exclusions.
    system = between(pc, "else if (!ep.media.optBoolean(\"_systemErrorFallback\")", "else if (useMpv)")
    enhanced = "boolean recoverAudioStall(" in pc
    player = between(movie, "protected volatile boolean lastStuckPlayer", "public static MoviePlayer createIjk")
    # Start already prepared. Only the READY / BUFFERING transitions are relevant here.
    player += (between(movie, "public void onPlaybackStateChanged(", "if (!readySent && !unsupportedVideo)")
               + "}}")
    if enhanced:
        player += between(movie, "private int bufferedUnderruns", "protected volatile boolean lastStuckPlayer")
        player += ("public void " + between(movie, "onAudioUnderrun(", "@Override")
                   + "void pause(){boolean playWhenReady=false;" +
                   between(movie, "if (!playWhenReady) bufferedUnderruns", "notifyPlayIntent(playWhenReady)") +
                   "} void seek(){" + between(movie.split("public void seekTo(int ms)")[1],
                                              "bufferedUnderruns", "exoPendingSeekGen") +
                   "} void prepare(){" + between(movie.split("decoderStartupStall.reset();")[1],
                                                 "bufferedUnderruns", "main.removeCallbacks") + "}")
    else:
        player += "void onAudioUnderrun(EventTime t,int b,long ms,long elapsed){}"
        player += "void pause(){} void seek(){} void prepare(){}"
    edge_end = "\n        }" if "private void onBuffering(boolean buf," in pc else "});"
    active = (between(pc, "if (!buf && !systemContainerUnsupported", edge_end)
              if "ready.hasSustainedAudioUnderruns()" in pc else "")
    return (HOST.replace("// CALLBACK", callback)
            .replace("// ACTIVE", active)
            .replace("// RESUME", resume)
            .replace("// WAIT", between(pc.split("ready.prepareForForegroundVod(")[1],
                                        ".startsFromBeginning());", "if (liveWatchdog == null")
                     .split(".startsFromBeginning());", 1)[1])
            .replace("// PLAYER", player.replace("androidx.media3.common.Format", "Format"))
            .replace("// RELEASE", between(movie.split("public void onPlayerError(")[1],
                                          "if (released)", "if (!hlsFallbackAttempted"))
            .replace("// ERROR", between(movie.split("public void onPlayerError(")[1],
                                        "lastStuckPlayer =", "for (Throwable cause = error;"))
            .replace("// RECOVER", owner + between(pc, "private static boolean automaticAudioRecovery(",
                                            "private static void handleRecoverablePlaybackException(")
                     if enhanced else "")
            .replace("// CASES", CASES if enhanced else "")
            .replace("// SYSTEM", system)
            .replace("// MEDIA", between(media, "private static final String[] RECOVERY_KEYS",
                                         "static String extractDanmakuUrl"))
            .replace("// CMS", method(cms, "public static boolean isMedia(") +
                     method(cms, "public static boolean isHttp("))
            .replace("// CONTAINER", method(movie, "static boolean isSystemPlayerUnsupportedContainer(")))


HOST = r"""
package com.cloud.movie.tv;
import androidx.media3.common.util.StuckPlayerException;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import java.util.*;
import java.net.URL;
import org.json.*;

class Probe {
    static class Cms {
        static class Video {}
        static class Site { String key="ct@fixture"; boolean disk; boolean isNetdiskSite(){return disk;} }
        static class Line {}
        static class Episode {
            String name="Episode", url="https://media.invalid/clip.mp4";
            JSONObject media=new JSONObject();
            Map<String,String> headers=new HashMap<>();
            JSONObject details;
        }
        // CMS
    }
    static class MediaOptions {
        // MEDIA
    }
    static class BlurayIsoProxy { static boolean isBlurayProxyUrl(String u){return u.contains("/bluray/");} }
    static class android {static class os {static class Build {static class VERSION {static int SDK_INT=24;}}}}
    static class SystemClock { static long now; static long elapsedRealtime(){return now;} }
    static class EventTime {long currentPlaybackPositionMs,totalBufferedDurationMs,realtimeMs;}
    static class Format {
        String sampleMimeType,containerMimeType=MimeTypes.VIDEO_MP4;
        int cryptoType=C.CRYPTO_TYPE_NONE; Object drmInitData;
        Format(String mime){sampleMimeType=mime;}
    }
    static class PlaybackException extends Exception {
        static final int ERROR_CODE_TIMEOUT=1003;
        int errorCode;
        PlaybackException(int code,Throwable cause){super(cause);errorCode=code;}
    }
    static class MoviePlayer {
        int position=4400, duration=90000, target=-1;
        int getDuration(){return duration;}
        boolean atHlsResume(int ms){return false;}
        void seekTo(int ms){target=ms;}
        int getCurrentPosition(){return position;}
        boolean released,ijkMode,dv5GlToneMap,hdrVideo,dolbyVisionTrackDetected,seekInFlight,lastTlsError;
        boolean readySent=true,progressiveVod=true,play=true;
        int state=Player.STATE_READY,suppression;
        long ahead=85000;
        float speed=1f;
        PlaybackException failure;
        MoviePlayer getPlaybackParameters(){return this;}
        long getTotalBufferedDuration(){return ahead;}
        int getPlaybackState(){return state;}
        int getPlaybackSuppressionReason(){return suppression;}
        PlaybackException getPlayerError(){return failure;}
        boolean exoSeekDiscontinuitySeen,bufferingActive;
        long exoPendingSeekGen;
        int rebufferings;
        void notifyBufferingChanged(boolean active,int percent){
            bufferingActive=active;
            if(active)rebufferings++;
        }
        void finishInitialTransfer(){}
        long completedSeekGeneration(){return 0;}
        void confirmSeekCompleted(long id){throw new AssertionError("unexpected seek");}
        int lastHttpStatus; long seekGeneration;
        MoviePlayer exo=this,loadControl=this;
        Format video=new Format(MimeTypes.VIDEO_H264),audio=new Format(MimeTypes.AUDIO_AAC);
        Format getVideoFormat(){return video;} Format getAudioFormat(){return audio;}
        boolean getPlayWhenReady(){return play;}
        long seekGeneration(){return seekGeneration;}
        boolean isSeekInFlight(){return seekInFlight;}
        void underruns(int count,int start,int buffered){
            for(int i=0;i<count;i++){
                EventTime t=new EventTime();
                t.currentPlaybackPositionMs=start+i*100;
                t.totalBufferedDurationMs=buffered;
                t.realtimeMs=SystemClock.now;
                onAudioUnderrun(t,1024,10,100);
            }
        }
        void fail(PlaybackException error){
            // RELEASE
            failure=error;
            // ERROR
        }
        // PLAYER
        // CONTAINER
    }
    static class SystemPlayer extends MoviePlayer { SystemPlayer(MainActivity a){} }
    static class Prefs { static String PLAYER_ENGINE="engine",DECODER_MODE="decoder"; }
    static class TvPlaybackRecovery {static boolean allowBackup(MainActivity a,Cms.Site s){return a.allow;}}
    static class CloudTvManagedSites {static boolean playable(MainActivity a,Cms.Site s){return a.playable;}}
    static class MainActivity {
        Cms.Site site=new Cms.Site();
        MainActivity prefs=this,seekGesture=this,seekBatch=this,playbackControls=this,playerChrome=this;
        boolean active,batch,transitioning,miniMode,dialogOpen,cast,destroyed,live;
        boolean allow=true,playable=true;
        Runnable cancelSourceSelection,playbackClock; long delay;
        int playbackResolveSerial,decoder,engine=-1,releases,errors;
        boolean isDestroyed(){return destroyed;} boolean isLive(){return live;}
        boolean isCast(){return cast;} boolean isTvDevice(){return true;}
        boolean belongsTo(MoviePlayer p,int s){return batch;}
        boolean contains(String k){return engine!=-1;}
        int getInt(String k,int d){return k.equals(Prefs.DECODER_MODE)?decoder:engine;}
        void setTerminalError(String m){errors++;}
        int generation=1,playbackSessionId=1,resumeAt;
        boolean prepared=true,playing=true,foreground=true,finishing;
        Cms.Line activeLine=new Cms.Line();
        Cms.Episode activeEpisode=new Cms.Episode(),resolved=new Cms.Episode();
        MoviePlayer player=new MoviePlayer();
        MainActivity ui=this,playStatus=this;
        Queue<Runnable> queue=new ArrayDeque<>();
        List<String> opens=new ArrayList<>();
        boolean isFinishing(){return finishing;}
        void toast(String s){} void setText(String s){}
        void post(Runnable r){queue.add(r);}
        void postDelayed(Runnable r,long ms){delay=ms;post(r);}
        void drain(){while(!queue.isEmpty())queue.remove().run();}
    }
    static void releaseFailedVod(MainActivity a,MoviePlayer p){a.releases++;a.playbackSessionId++;a.player=null;}
    static void clearPendingHistoryMigration(MainActivity a){} static void showControls(MainActivity a,boolean b){}
    // RECOVER
    static boolean unsupported(Cms.Episode ep){
        return MoviePlayer.isSystemPlayerUnsupportedContainer(ep.url,ep.name,ep.media.optString("mime"));
    }
    static int introPosition(int duration){return 0;}
    static void prepared(MainActivity a,Cms.Site site){
        int duration=a.player.getDuration();
        // RESUME
    }
    static void playerPage(MainActivity a,Cms.Site s,Cms.Video v,Cms.Episode ep,boolean play){
        String playUrl=ep.url;
        int engPref=Math.max(0,a.engine);
        boolean systemContainerUnsupported=unsupported(ep);
        MoviePlayer candidate=null;
        if(false) throw new AssertionError();
        // SYSTEM
        else candidate=new MoviePlayer();
        a.opens.add((candidate instanceof SystemPlayer?"system":"media3")+"@"+a.resumeAt);
        a.generation++; a.playbackSessionId++; a.resolved=ep; a.player=candidate;
        a.playing=play;
        prepared(a,s);
    }
    static void waiting(MainActivity a){
        int ticket=a.generation,sessionId=a.playbackSessionId;
        MoviePlayer ready=a.player;
        Cms.Episode ep=a.resolved;
        a.prepared=false;
        // WAIT
    }
    static void resolveWithinPlayRequest(MainActivity a,Cms.Site s,Cms.Video v,
            Cms.Line line,Cms.Episode original){
        Cms.Episode next=new Cms.Episode();
        MediaOptions.copyRecoveryState(original,next);
        playerPage(a,s,v,next,true);
    }
    static boolean error(MainActivity a,int what){
        MoviePlayer mp=a.player,ready=mp;
        int ticket=a.generation,sessionId=a.playbackSessionId,currentPos=mp.getCurrentPosition();
        Cms.Site s=a.site;
        Cms.Video v=new Cms.Video();
        Cms.Episode ep=a.resolved;
        boolean playWhenPrepared=true,unavailable=false,systemContainerUnsupported=unsupported(ep);
        // CALLBACK
        return false; // no further same-source timeout recovery
    }
    static void edge(MainActivity a){
        final MoviePlayer ready=a.player;
        int ticket=a.generation,sessionId=a.playbackSessionId;
        Cms.Episode ep=a.resolved;
        Cms.Site s=a.site;
        Cms.Video v=new Cms.Video();
        boolean buf=false,systemContainerUnsupported=unsupported(ep);
        // ACTIVE
    }
    static MainActivity oscillating(int gap,int progress,int buffer,boolean cycle){
        MainActivity a=new MainActivity();
        for(int i=0;i<12;i++){
            SystemClock.now=gap*i;
            a.player.position=1100+i*progress;
            a.player.underruns(1,a.player.position,buffer);
            if(cycle){
                a.player.onPlaybackStateChanged(Player.STATE_BUFFERING);
                a.player.onPlaybackStateChanged(Player.STATE_READY);
            }
        }
        return a;
    }
    static void stall(MainActivity a,int code,int type){
        Throwable cause=type<0 ? new java.util.concurrent.TimeoutException()
                : new StuckPlayerException(type,30000);
        a.player.fail(new PlaybackException(code,cause));
        error(a,code);
    }
    static MainActivity sample(){
        MainActivity a=new MainActivity();
        for(int i=0;i<14;i++){
            a.player.onPlaybackStateChanged(Player.STATE_BUFFERING);
            a.player.underruns(1,800+100*i,12000);
            a.player.onPlaybackStateChanged(Player.STATE_READY);
        }
        a.player.underruns(5,2200,12000);
        check(a.player.rebufferings==14 && a.queue.isEmpty(),"rebuffering alone");
        return a;
    }
    static void check(boolean condition,Object detail){
        if(!condition)throw new AssertionError(detail);
    }
    public static void main(String[] args) throws Exception {
        MainActivity a=sample();
        for(int i=0;i<5;i++){
            a.player.fail(new PlaybackException(1003,new StuckPlayerException(StuckPlayerException.STUCK_PLAYING_NO_PROGRESS,30000)));
            if(!error(a,1003))break;
            a.drain();
            if(a.player instanceof SystemPlayer || a.player==null) break;
            a.player.underruns(19,800,12000);
        }
        int count=a.resolved.media.optInt("_ioReconnectCount");
        System.out.println("1003: "+a.opens+" ioRetries="+count);
        if(args.length!=0){
            check(a.opens.toString().equals("[media3@4400, media3@0]") && count==2,a.opens);
            return;
        }
        check(a.opens.toString().equals("[system@4400]") && a.player.target==4400 && count==0,a.opens);
        // CASES
    }
}
"""


CASES = r"""
        check(a.engine==-1 && !a.activeEpisode.media.has("_systemFallback"),"sticky engine");
        check(a.activeEpisode.media.optBoolean("_audioStallTried"),"original missing budget");
        error(a,1);a.drain();
        check(a.opens.size()==1 && a.errors==1 && a.releases==1,"native failure loop");

        MainActivity startup=sample();
        stall(startup,1003,2);startup.drain();startup.prepared=false;startup.resumeAt=4400;
        startup.player.position=0;error(startup,1);startup.drain();
        check(startup.opens.size()==1 && startup.errors==1 && startup.resumeAt==4400,"native startup failure");
        MainActivity silent=sample();
        stall(silent,1003,2);silent.drain();waiting(silent);silent.drain();
        check(silent.errors==1 && silent.releases==1 && silent.opens.size()==1 && silent.delay==30000,
              "native prepare without callback: terminal="+silent.errors+" deadline="+silent.delay);
        MainActivity manual=new MainActivity();manual.player=new SystemPlayer(manual);waiting(manual);
        check(manual.queue.isEmpty(),"deadline for manual player");
        for(int i=0;i<6;i++){
            MainActivity h=sample();stall(h,1003,2);h.drain();waiting(h);
            if(i==0)h.prepared=true;
            if(i==1)h.playbackSessionId++;
            if(i==2)h.player=new MoviePlayer();
            if(i==3)h.finishing=true;
            if(i==4)h.cancelSourceSelection=()->{};
            if(i==5)h.transitioning=true;
            h.drain();check(h.errors==0 && h.releases==0,"late timer "+i);
        }
        MainActivity direct=sample();
        direct.resolved=direct.activeEpisode;
        direct.resolved.headers.put("X-Fixture","keep");
        direct.resolved.media.put("_ioReconnectCount",1);
        stall(direct,1003,2); stall(direct,1003,2); direct.drain();
        check(direct.opens.toString().equals("[system@4400]") && direct.resolved!=direct.activeEpisode
              && direct.resolved.headers.equals(direct.activeEpisode.headers)
              && !direct.activeEpisode.media.has("_systemFallback")
              && direct.resolved.media.optInt("_ioReconnectCount")==1,"direct duplicate callbacks");
        Cms.Episode fresh=new Cms.Episode();
        MediaOptions.copyRecoveryState(direct.activeEpisode,fresh);
        check(fresh.media.optBoolean("_audioStallTried") && !fresh.media.has("_systemFallback"),"transfer");
        MainActivity again=sample();
        again.resolved=fresh;
        stall(again,1003,2);again.drain();
        check(again.opens.isEmpty() && again.errors==1,"spent budget reopens after resolution");
        MediaOptions.copyRecoveryState(null,fresh);
        check(!fresh.media.has("_audioStallTried"),"user retry");
        for(int type:new int[]{-1,0,1,3,4}){
            MainActivity h=sample();
            stall(h,1003,type); h.drain();
            check(h.opens.toString().equals("[media3@4400]"),"generic or buffering timeout "+type);
        }
        for(int sdk:new int[]{23,24,25,26,35}){
            android.os.Build.VERSION.SDK_INT=sdk;
            MainActivity h=sample();
            stall(h,1003,2);h.drain();
            check((h.player instanceof SystemPlayer)==(sdk<=25),"api "+sdk);
        }
        android.os.Build.VERSION.SDK_INT=24;
        List<java.util.function.Consumer<MainActivity>> exclusions=Arrays.asList(
            h->h.engine=0,h->h.engine=1,h->h.engine=2,h->h.engine=3,h->h.decoder=1,h->h.decoder=2,
            h->h.allow=false,h->h.cast=true,h->h.live=true,h->h.site.key="live",h->h.site.disk=true,
            h->h.resolved.url="file:///clip.mp4",h->h.resolved.name="disc.iso",
            h->h.resolved.url="https://media.invalid/bluray/clip.mp4",
            h->h.resolved.media.put("extra",new JSONObject().put("audio","separate")),
            h->h.resolved.media.put("playerType",2),h->h.resolved.media.put("drm",new JSONObject()),
            h->h.resolved.media.put("drmScheme","protected"),h->h.resolved.media.put("embySession",true),
            h->h.player.lastHttpStatus=403,h->h.player.lastHttpStatus=404,h->h.player.lastTlsError=true,
            h->h.player.duration=5400,h->h.player.position=0,h->h.player.position=8200,h->h.player.pause(),h->h.player.prepare(),
            h->h.player.seek(),h->h.player.underruns(1,4100,2999));
        for(java.util.function.Consumer<MainActivity> exclude:exclusions){
            MainActivity h=sample();exclude.accept(h);stall(h,1003,2);h.drain();
            check(!h.resolved.media.has("_systemFallback") && !h.activeEpisode.media.has("_audioStallTried"),
                  "exclusion "+exclusions.indexOf(exclude));
        }
        for(String key:Arrays.asList("live","catchupReplay","_softwareFallback","_mpvFallback",
                "_dvProfile5Detected","_dvMpvFallback","_systemErrorFallback","_audioStallTried")){
            MainActivity h=sample();h.resolved.media.put(key,true);stall(h,1003,2);h.drain();
            check(!(h.player instanceof SystemPlayer),key);
        }
        List<java.util.function.Consumer<MoviePlayer>> badAudio=Arrays.asList(
            p->p.ijkMode=true,p->p.dv5GlToneMap=true,p->p.hdrVideo=true,p->p.dolbyVisionTrackDetected=true,
            p->p.video.sampleMimeType="video/hevc",p->p.audio.sampleMimeType="audio/flac",
            p->p.video.containerMimeType="video/webm",p->p.video.drmInitData="protected",p->p.audio=null,
            p->p.readySent=false,p->p.progressiveVod=false,p->p.seekInFlight=true,p->p.play=false);
        for(java.util.function.Consumer<MoviePlayer> exclude:badAudio){
            MainActivity h=new MainActivity();exclude.accept(h.player);
            h.player.underruns(19,800,12000);stall(h,1003,2);h.drain();
            check(!(h.player instanceof SystemPlayer),"audio "+badAudio.indexOf(exclude));
        }
        for(int n:new int[]{0,1,2,3}){
            MainActivity h=new MainActivity();h.player.underruns(n,800,3000);stall(h,1003,2);h.drain();
            check((h.player instanceof SystemPlayer)==(n==3),"count "+n);
        }
        List<java.util.function.Consumer<MainActivity>> cancellations=Arrays.asList(
            h->h.generation++,h->h.playbackSessionId++,h->h.playbackResolveSerial++,h->h.playing=false,
            h->h.foreground=false,h->h.finishing=true,h->h.destroyed=true,h->h.miniMode=true,
            h->h.cancelSourceSelection=()->{},h->h.transitioning=true,h->h.dialogOpen=true,
            h->h.activeEpisode=new Cms.Episode(),h->h.activeLine=new Cms.Line(),h->h.player=new MoviePlayer(),
            h->h.active=true,h->h.batch=true,h->h.player.seekInFlight=true,h->h.player.seekGeneration++,
            h->h.engine=0,h->h.decoder=1,h->h.playable=false,h->h.allow=false,h->h.player.pause(),
            h->h.resolved=new Cms.Episode());
        for(java.util.function.Consumer<MainActivity> cancel:cancellations){
            MainActivity h=sample();stall(h,1003,2);cancel.accept(h);h.drain();
            check(h.opens.isEmpty() && h.resumeAt==0 && !h.resolved.media.has("_audioStallTried"),
                  "late recovery "+cancellations.indexOf(cancel));
        }
        MainActivity paused=sample();
        paused.playing=false;stall(paused,1003,2);paused.playing=true;paused.drain();
        check(paused.opens.isEmpty() && paused.errors==1,"pause at error");
        MainActivity seek=sample();
        seek.active=true;stall(seek,1003,2);seek.active=false;seek.drain();
        check(seek.opens.isEmpty() && seek.errors==1,"seek at error");
        MainActivity cold=sample();
        cold.player.underruns(20,1000,0);stall(cold,1003,2);cold.drain();
        check(cold.opens.toString().equals("[media3@4400]"),"no buffered data");
        MainActivity noTimeout=sample();
        stall(noTimeout,2004,2);noTimeout.drain();
        check(!(noTimeout.player instanceof SystemPlayer),"HTTP error");
        MainActivity active=oscillating(2000,300,85000,true);
        for(int i=0;i<125;i++)edge(active);
        check(active.queue.size()==1,"duplicate active handoffs");
        active.drain();
        check(active.opens.toString().equals("[system@4400]") && active.player.target==4400,
              "sustained underruns without error "+active.opens);
        MainActivity advanced=oscillating(2000,300,85000,true);
        edge(advanced);advanced.player.position=4600;advanced.drain();
        check(advanced.player.target==4600,"position advanced before dispatch");
        MainActivity healthy=oscillating(2000,300,85000,true);
        edge(healthy);healthy.player.position=6900;healthy.drain();
        check(healthy.opens.isEmpty() && healthy.releases==0,"progress resumed");
        MainActivity shortBuffer=oscillating(2000,300,85000,true);
        shortBuffer.player.ahead=100;
        shortBuffer.player.onPlaybackStateChanged(Player.STATE_BUFFERING);
        shortBuffer.player.ahead=85000;
        shortBuffer.player.onPlaybackStateChanged(Player.STATE_READY);
        edge(shortBuffer);shortBuffer.drain();
        check(shortBuffer.opens.isEmpty(),"recovered network buffer");
        for(MainActivity h:Arrays.asList(oscillating(50,100,85000,true),oscillating(2000,1600,85000,true),
                oscillating(2000,300,9000,true),oscillating(2000,300,85000,false))){
            edge(h);h.drain();
            check(h.opens.isEmpty() && h.releases==0,"short, progressing, low buffer or no rebuffering");
        }
        List<java.util.function.Consumer<MainActivity>> recovered=Arrays.asList(
            h->SystemClock.now+=4000,h->h.player.speed=0.5f,h->h.player.ahead=100,h->h.player.suppression=1,
            h->h.player.state=Player.STATE_IDLE,h->h.player.state=Player.STATE_ENDED,h->h.player.play=false,
            h->h.player.position+=5000,h->h.player.seek(),h->h.player.pause(),h->h.player.released=true,
            h->h.resolved.media.put("_audioStallTried",true),h->h.resolved.name="disc.iso");
        for(java.util.function.Consumer<MainActivity> exclude:recovered){
            MainActivity h=oscillating(2000,300,85000,true);exclude.accept(h);edge(h);h.drain();
            check(h.opens.isEmpty() && h.releases==0,"active gate "+recovered.indexOf(exclude));
        }
        for(java.util.function.Consumer<MainActivity> cancel:cancellations){
            MainActivity h=oscillating(2000,300,85000,true);edge(h);cancel.accept(h);h.drain();
            check(h.opens.isEmpty() && h.releases==0,"active cancellation "+cancellations.indexOf(cancel));
        }
        MainActivity retiring=oscillating(2000,300,85000,true);
        edge(retiring);retiring.player.released=true;
        retiring.player.fail(new PlaybackException(1003,new androidx.media3.exoplayer.ExoTimeoutException(
                androidx.media3.exoplayer.ExoTimeoutException.TIMEOUT_OPERATION_RELEASE)));
        retiring.drain();
        check(retiring.player.failure==null && retiring.opens.isEmpty(),"release in progress");
        for(int operation=0;operation<=3;operation++){
            MainActivity h=oscillating(2000,300,85000,true);
            h.player.fail(new PlaybackException(1003,new androidx.media3.exoplayer.ExoTimeoutException(operation)));
            edge(h);error(h,1003);h.drain();
            check(h.opens.toString().equals("[media3@4400]"),"ExoTimeoutException "+operation);
        }
        System.out.println("PASS media evidence, preferences, seek target, cancellation and native failure");
"""


# Run the pinned detector bytecode with a single stable timeline, advancing elapsed time
# via player events. Only the Android looper and its player/clock dependencies are doubles.
def detector(tmp, cp):
    files = {
        "android.os.Looper": "public class Looper {}",
        "android.os.Handler": "public class Handler { public interface Callback { boolean handleMessage(Message m); } }",
        "android.os.Message": "public class Message {public int what;}",
        "androidx.media3.common.Timeline": """
public class Timeline {
    public static class Period {
        public long getDurationMs(){return 90000;}
        public long getPositionInWindowMs(){return 0;}
    }
    public boolean isEmpty(){return false;}
    public Object getUidOfPeriod(int i){return this;}
    public Period getPeriodByUid(Object id,Period p){return p;}
}""",
        "androidx.media3.common.PlaybackParameters": "public class PlaybackParameters {public float speed=1;}",
        "androidx.media3.common.Player": """
public interface Player {
    class Events {}
    interface Listener {void onEvents(Player player,Events events);}
    void addListener(Listener l);
    boolean isPlaying();
    default int getPlaybackState(){return isPlaying()?3:2;}
    default int getPlaybackSuppressionReason(){return 0;}
    default boolean getPlayWhenReady(){return true;}
    default android.os.Looper getApplicationLooper(){return null;}
    default PlaybackParameters getPlaybackParameters(){return new PlaybackParameters();}
    Timeline getCurrentTimeline();
    default int getCurrentPeriodIndex(){return 0;}
    default int getCurrentAdGroupIndex(){return -1;}
    default int getCurrentAdIndexInAdGroup(){return -1;}
    default long getCurrentPosition(){return 4400;}
    default long getBufferedPosition(){return 90000;}
    default long getTotalBufferedDuration(){return 85600;}
    default long getDuration(){return 90000;}
}""",
        "androidx.media3.common.util.Clock": """
public interface Clock {
    long elapsedRealtime();
    HandlerWrapper createHandler(android.os.Looper l,android.os.Handler.Callback c);
}""",
        "androidx.media3.common.util.HandlerWrapper": """
public interface HandlerWrapper {
    default boolean sendEmptyMessageDelayed(int id,int delay){return true;}
    default void removeMessages(int id){}
}""",
        "androidx.media3.common.util.Trace": """
import androidx.media3.common.*;
public class Trace implements Player,Clock,HandlerWrapper {
    final Timeline timeline=new Timeline();
    Listener listener; boolean playing; long now; StuckPlayerException error;
    public void addListener(Listener l){listener=l;}
    public boolean isPlaying(){return playing;}
    public Timeline getCurrentTimeline(){return timeline;}
    public long elapsedRealtime(){return now;}
    public HandlerWrapper createHandler(android.os.Looper l,android.os.Handler.Callback c){return this;}
    void event(boolean ready,long ms){playing=ready;now=ms;listener.onEvents(this,null);}
    public static void main(String[] args){
        Trace t=new Trace();
        new StuckPlayerDetector(t,e->t.error=e,t,600000,30000,120000,600000);
        for(int i=0;i<125;i++){t.event(false,i*1000);t.event(true,i*1000+500);}
        if(t.error!=null)throw new AssertionError("oscillation fired a timeout");
        t.event(true,154499);
        if(t.error!=null)throw new AssertionError("early");
        t.event(true,154500);
        if(t.error==null || t.error.stuckType!=StuckPlayerException.STUCK_PLAYING_NO_PROGRESS)
            throw new AssertionError("no stuck-playing timeout");
        System.out.println("PASS Media3 detector: 125 oscillations without timeout, then 30s READY -> "+t.error);
    }
}"""}
    sources = []
    for name, text in files.items():
        package, cls = name.rsplit(".", 1)
        file = Path(tmp) / (cls + ".java")
        file.write_text(f"package {package};\n{text}", encoding="utf8")
        sources.append(str(file))
    subprocess.run(["javac", "--release", "8", "-cp", cp, "-d", tmp, *sources], check=True, cwd=ROOT)
    subprocess.run(["java", "-cp", cp, "androidx.media3.common.util.Trace"], check=True, cwd=ROOT)


def run(ref):
    with tempfile.TemporaryDirectory(dir=ROOT, prefix="tv-stall-") as tmp:
        probe = Path(tmp) / "Probe.java"
        probe.write_text(source(ref), encoding="utf-8")
        manifest = (ROOT / "android-tv/media-dependencies.json").read_text(encoding="utf-8")
        jars = []
        for dep in json.loads(manifest):
            if dep["name"] not in ("media3-common", "media3-exoplayer"):
                continue
            aar = JAVA_DEPENDENCIES_DIR / dep["url"].split("/")[-1]
            verified_file(aar, dep["url"], dep["sha256"])
            with zipfile.ZipFile(aar) as z:
                jars.append(z.extract("classes.jar", Path(tmp) / dep["name"]))
        cp = os.pathsep.join([tmp, str(ensure_json_jar()), *jars])
        subprocess.run(["javac", "-encoding", "UTF-8", "--release", "8", "-cp", cp, "-d", tmp,
                        str(probe), str(ROOT / SRC / "PlaybackFailure.java")], check=True, cwd=ROOT)
        subprocess.run(["java", "-cp", cp, "com.cloud.movie.tv.Probe", *(["baseline"] if ref else [])],
                       check=True, cwd=ROOT)
        if not ref:
            detector(tmp, cp)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    opts = parser.parse_args()
    if opts.compare_ref:
        run(opts.compare_ref)
    run(None)
