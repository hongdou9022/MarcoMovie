"""Run the production TV chooser, ownership, catalog and window parser with a gated fake runtime."""
from pathlib import Path
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

TV = Path(__file__).resolve().parents[1]
SRC = TV / "src/main/java/com/cloud/movie/tv"
STUBS = {
    "Context.java": "package android.content;public class Context {public static final int MODE_PRIVATE=0;}",
    "SharedPreferences.java": """
package android.content;
public class SharedPreferences {
    final java.util.Map<String,String> data=new java.util.HashMap<>();
    public boolean contains(String k){return data.containsKey(k);}
    public String getString(String k,String d){return data.getOrDefault(k,d);}
    public SharedPreferences edit(){return this;}
    public SharedPreferences putString(String k,String v){data.put(k,v);return this;}
    public SharedPreferences remove(String k){data.remove(k);return this;}
    public void apply(){}
}
""",
    "Log.java": """
package android.util;
public class Log {
    public static final int DEBUG=3;
    public static boolean isLoggable(String tag,int level){return false;}
    public static int d(String tag,String msg){return 0;}
}
""",
}

HARNESS = r"""
package com.cloud.movie.tv;
import android.content.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import com.cloud.movie.tv.DanmuProvider.Candidate;

class Cms {
    static class Site {String key="site";String danmakuUrl="";}
    static class Video {
        String id="42",title="星海实验室",year="2026",tmdbMovieId="",genre="";
        List<Line> lines=new ArrayList<>();
    }
    static class Line {String name="a";List<Episode> episodes=new ArrayList<>();}
    static class Episode {String name="第一集",url="first";JSONObject media=new JSONObject();}
}
class LibraryWire {static String label(String key){return key;}}
class CloudTvManagedSites {static boolean managed(MainActivity a,Cms.Site s){return s!=null;}}
class VideoSkipStore {
    static String recordKey(String site,String video){return site+video;}
    static String videoKeyFrom(Cms.Video video,Object unused){return video.id;}
}
class SeriesScrapeStore {
    static class OverrideRecord {String danmuTitleOverride;Map<Integer,Integer> episodeNumberOverrides;int episodeOffset;}
    static OverrideRecord load(Object... args){return null;}
}
class TvSeriesScraper {
    static int resolveDanmuEpisodeNumber(Object... args){return 0;}
    static boolean isSingleMovieLine(Object... args){return false;}
}
class CloudTvTvStation {
    long epoch=1;
    static CloudTvTvStation of(MainActivity a){return a.station;}
    long generation(){return epoch;}
}
class DanmuSettingsPanel {
    static class DanmuConfig {
        List<String> blockRules=Collections.emptyList();
        boolean showScroll=true,showBottom=true,showTop=true;
        String serverUrls="";boolean enabled=true;int timeOffsetMs=2000;
    }
    static DanmuConfig loadConfig(MainActivity a,boolean tv,String id){return a.settings;}
}
class MainActivity extends Context {
    boolean privateMode,switchingPrivacy,live,cast;
    static class Config {List<String> danmakuUrls=Collections.emptyList();}
    final Config config=new Config();
    final DanmuSettingsPanel.DanmuConfig settings=new DanmuSettingsPanel.DanmuConfig();
    final CloudTvTvStation station=new CloudTvTvStation();
    final SharedPreferences prefs=new SharedPreferences();
    final TvDanmuRuntime runtime=new TvDanmuRuntime();
    static class Ui extends LinkedBlockingQueue<Runnable> {void post(Runnable r){add(r);}}
    final Ui ui=new Ui();
    boolean isLive(){return live;} boolean isCast(){return cast;}
    boolean isFinishing(){return false;} boolean isDestroyed(){return false;}
    SharedPreferences getSharedPreferences(String k,int mode){return prefs;}
    Context getApplicationContext(){return this;}
}
class TvDanmuHttp {static class Unavailable extends IOException {}}
class TvDanmuRuntime {
    int first,second,extra,extraSearches,searches;
    boolean failCatalog,failSecond;
    final List<String> windows=new CopyOnWriteArrayList<>();
    final CountDownLatch preview=new CountDownLatch(1),catalog=new CountDownLatch(1);
    interface Progress {void group(JSONObject group);}
    static boolean supportsWindow(String url){return true;}
    static JSONObject call(Context app,String method,JSONObject q,long timeout,CancellationToken token)
            throws IOException {return call(app,method,q,timeout,token,null);}
    static JSONObject call(Context app,String method,JSONObject q,long timeout,CancellationToken token,
            Progress progress)throws IOException {
        TvDanmuRuntime f=((MainActivity)app).runtime;
        JSONObject reply=new JSONObject().put("success",true);
        if(method.equals("search")){
            f.searches++;
            if(q.optBoolean("ctSupplement")){
                f.extraSearches++;
                JSONArray more=new JSONArray();
                if(f.extra>0)more.put(show("sohu",3)).put(show("migu",4));
                return reply.put("animes",more);
            }
            JSONObject one=show("qq",1);
            if(progress!=null)progress.group(new JSONObject().put("success",true).put("animes",new JSONArray().put(one)));
            try{if(!f.catalog.await(5,TimeUnit.SECONDS))throw new IOException("catalog gate timeout");}
            catch(InterruptedException e){throw new IOException(e);}
            if(f.failCatalog)throw new IOException("offline");
            return reply.put("animes",new JSONArray().put(one).put(show("youku",2)));
        }
        if(method.equals("detail")){
            int id=q.getInt("animeId");
            String source=id==4?"migu":id==3?"sohu":id==1?"qq":"youku";
            JSONArray episodes=new JSONArray();
            for(int i=1;i<=2;i++)episodes.put(new JSONObject().put("episodeTitle","第"+i+"集")
                    .put("url","https://"+source+".invalid/"+i));
            return reply.put("bangumi",new JSONObject().put("animeTitle","星海实验室").put("episodes",episodes));
        }
        if(!method.equals("window"))throw new AssertionError(method);
        boolean other=q.getString("url").contains("sohu.invalid");
        boolean early=q.getString("url").contains("qq.invalid");
        int index=q.getInt("startMs")/30000;
        f.windows.add((other?"sohu":early?"qq":"youku")+index);
        if(early)f.preview.countDown();
        if(early && f.first<0)throw new IOException("first unavailable");
        if(!other && !early && f.failSecond)throw new IOException("second unavailable");
        JSONArray comments=new JSONArray();
        for(int i=0;i<(other?f.extra:early?f.first:f.second);i++)comments.put(new JSONObject()
                .put("time",index*30.0+i/10.0).put("mode",early?2:0).put("text",(early?"过滤":"第")+i+"条"));
        return reply.put("comments",comments);
    }
    static JSONObject show(String source,int id){return new JSONObject().put("animeTitle","星海实验室")
            .put("startDate","2026-01-01").put("animeId",id).put("source",source);}
}
public class TvPlaybackProbe implements AutoCloseable {
    final MainActivity a=new MainActivity();
    final TvDanmuRuntime runtime=a.runtime;
    final TvDanmuPlayback playback=new TvDanmuPlayback(a);
    final Cms.Site site=new Cms.Site();final Cms.Video video=new Cms.Video();
    final Cms.Line line=new Cms.Line();final Cms.Episode ep=new Cms.Episode();
    final DanmuOwnership.RequestContext owner=DanmuOwnership.GLOBAL.beginResolve("site","42","a","第一集","first",0,false);
    Candidate selected; int deliveries;
    TvPlaybackProbe(int first,int second){
        runtime.first=first;runtime.second=second;
        line.episodes.add(ep);video.lines.add(line);
    }
    void start(int position){
        check(playback.attach(owner,site,video,line,ep,position,a.settings,(p,c,failed)->{
            deliveries++;selected=c;
        })!=null,"attach");
    }
    void waitPreview()throws Exception{check(runtime.preview.await(3,TimeUnit.SECONDS),"preview");}
    Runnable awaitReply()throws Exception{
        Runnable r=a.ui.poll(3,TimeUnit.SECONDS);check(r!=null,"no UI callback for "+runtime.windows);return r;
    }
    public void close(){runtime.catalog.countDown();playback.close();DanmuOwnership.GLOBAL.clearActiveScope();}
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    static void compare(int first,int second,boolean failCatalog,boolean failSecond,boolean pickSecond)throws Exception{
        try(TvPlaybackProbe test=new TvPlaybackProbe(first,second)){
            test.runtime.failCatalog=failCatalog;test.runtime.failSecond=failSecond;
            test.start(29500);test.waitPreview();
            if(first<30)test.runtime.catalog.countDown();
            test.awaitReply().run();
            check(test.deliveries==1&&test.selected!=null,"one result");
            check(test.selected.sourceOrigin.contains("youku")==pickSecond,"choice "+first+" "+second);
            int best=pickSecond?second:first;
            check(test.playback.dense(test.owner,1)==(best>=30),"dense first window");
            check(!test.playback.dense(test.owner,2),"late source checks current window");
            check(test.playback.richerThanDirect(1,2)==(best>=4),"direct minimum and ratio");
            check(!test.playback.richerThanDirect(1,30)&&!test.playback.richerThanDirect(0,0),"protect dense and different window");
            if(best>=30)check(test.runtime.extraSearches==0,"no supplement for a dense window");
            if(first>=30||failCatalog)check(test.runtime.windows.equals(Arrays.asList("qq1")),"fast or offline");
            else check(test.runtime.windows.equals(Arrays.asList("qq1","youku1")),"deduplicate preview");
        }
    }
    public static void main(String[] args)throws Exception{
        try(TvPlaybackProbe test=new TvPlaybackProbe(2,3)){
            DanmuSettingsPanel.DanmuConfig cfg=test.a.settings;
            cfg.showScroll=cfg.showTop=cfg.showBottom=false;
            test.playback.warm(test.owner,test.site,test.video,test.line,test.ep,0);
            check(test.playback.attach(test.owner,test.site,test.video,test.line,test.ep,0,cfg,null)==null,
                    "all types hidden must suppress attach");
            check(test.runtime.searches==0 && test.runtime.windows.isEmpty(),"hidden warm cannot search");
            cfg.showScroll=true;
            test.start(29500);test.waitPreview();test.runtime.catalog.countDown();test.awaitReply().run();
            check(test.deliveries==1 && test.runtime.windows.equals(Arrays.asList("qq1","youku1")),
                    "one visible type resumes at the effective position");
            test.playback.bind(test.site,test.video,test.ep,test.video.title,test.selected);
            try(DanmuSegmentCache cache=new DanmuSegmentCache(test.playback.provider(),0)){
                cache.bindSession(test.selected.boundEpisodeId);
                cache.onPlaybackTick(31000,true);
                check(cache.awaitIdle(2000),"mount");
                DanmuProvider.EpisodeSession mounted=cache.getCurrentSession();
                test.runtime.windows.clear();
                cache.setDisplayTypes(false,false,false);
                cache.onPlaybackTick(53000,true);
                cache.onSeekInitiated();cache.onSeekSettled(122000);cache.onPlaybackTick(142000,true);
                check(cache.awaitIdle(2000) && test.runtime.windows.isEmpty(),"hidden seek, tick and prefetch");
                check(cache.getCurrentSession()==mounted && test.playback.bound(test.site,test.video,test.ep),
                        "hidden preserves the mounted and saved choice");
                cache.setDisplayTypes(true,false,false);
                for(int i=0;i<40;i++)cache.onPlaybackTick(134000,true);
                check(cache.awaitIdle(2000) && test.runtime.windows.equals(Collections.singletonList("youku4")),
                        "restore mounted window exactly once");
            }
        }
        try(TvPlaybackProbe test=new TvPlaybackProbe(30,150)){
            for(int mode=0;mode<2;mode++){
                test.a.live=mode==0;
                test.a.cast=mode==1;
                check(!test.playback.available(test.site,test.video,test.ep)
                        && test.playback.attach(test.owner,test.site,test.video,test.line,test.ep,
                                0,test.a.settings,null)==null,"live/cast cannot start built-in danmu");
            }
            check(test.runtime.windows.isEmpty(),"no built-in live/cast window");
            test.a.cast=false;
            test.start(0);test.awaitReply().run();
            check(test.deliveries==1 && test.runtime.windows.equals(Collections.singletonList("qq0")),
                    "VOD can attach after live/cast");
        }
        compare(2,150,false,false,true);compare(30,150,false,false,false);
        compare(8,5,false,false,false);compare(1,4,false,false,true);
        compare(7,100,true,false,false);compare(5,100,false,true,false);
        for(boolean words:new boolean[]{true,false})try(TvPlaybackProbe test=new TvPlaybackProbe(65,42)){
            if(words)test.a.settings.blockRules=Collections.singletonList("过滤");
            else test.a.settings.showTop=false;
            test.start(29500);test.waitPreview();test.runtime.catalog.countDown();test.awaitReply().run();
            check(test.runtime.extraSearches==0 && test.selected.sourceOrigin.equals("builtin:youku")
                    && test.runtime.windows.equals(Arrays.asList("qq1","youku1")),
                    "fully blocked preview cannot claim a dense window");
            test.a.settings.blockRules=Collections.emptyList();
            test.a.settings.showTop=true;
            test.start(29500);test.awaitReply().run();
            check(test.selected.sourceOrigin.equals("builtin:qq") && test.runtime.windows.size()==2,
                    "filter changes recompare cached windows");
        }
        for(int count:new int[]{9,88})try(TvPlaybackProbe test=new TvPlaybackProbe(2,3)){
            test.runtime.extra=count;
            test.start(29500);test.waitPreview();test.runtime.catalog.countDown();test.awaitReply().run();
            check(test.deliveries==1 && test.runtime.extraSearches==1 && test.selected!=null
                    && "builtin:sohu".equals(test.selected.sourceOrigin)
                    && test.runtime.windows.equals(Arrays.asList("qq1","youku1","sohu1")),
                    "sparse comparison includes supplements and respects three attempts even when still sparse");
        }
        try(TvPlaybackProbe test=new TvPlaybackProbe(-1,86)){
            test.start(29500);test.waitPreview();test.runtime.catalog.countDown();test.awaitReply().run();
            test.playback.cancel(test.owner);
            test.runtime.first=50;
            test.start(29500);test.awaitReply().run();
            check(test.deliveries==2 && test.selected.sourceOrigin.contains("youku")
                    && test.runtime.windows.equals(Arrays.asList("qq1","youku1")),
                    "Calibrated hot window skips previous failing origin");
            test.start(62000);test.awaitReply().run();
            check(test.selected.sourceOrigin.contains("qq") && test.runtime.windows.get(2).equals("qq2"),
                    "The next window does not inherit another window's density");
        }
        try(TvPlaybackProbe test=new TvPlaybackProbe(2,150)){
            test.start(0);test.waitPreview();test.runtime.catalog.countDown();test.awaitReply().run();
            test.playback.bind(test.site,test.video,test.ep,test.video.title,test.selected);
            test.runtime.second=1;test.runtime.first=120;
            test.start(31000);test.awaitReply().run();
            check(test.deliveries==2 && test.selected.sourceOrigin.contains("youku")
                    && !test.runtime.windows.contains("qq1"),"pinned sparse match survives seek");
        }
        for(int action=0;action<4;action++)try(TvPlaybackProbe test=new TvPlaybackProbe(48,80)){
            test.start(0);Runnable late=test.awaitReply();
            switch(action){
                case 0:test.playback.cancel(test.owner);break;
                case 1:DanmuOwnership.GLOBAL.beginResolve("site","42","a","第二集","second",1,true);break;
                case 2:test.a.station.epoch++;break;
                case 3:test.playback.close();break;
            }
            late.run();check(test.deliveries==0,"stale callback "+action);
        }
        System.out.println("PASS TV live/cast gate, VOD preview, dense early return, sparse/IO fallback, direct comparison, manual, close/switch/account");
    }
}
"""

def main():
    jar = ensure_json_jar()
    sources = [SRC / (name + ".java") for name in (
        "DanmuProvider", "DanmuOwnership", "DanmuSegmentCache", "TvDanmuMatch",
        "TvDanmuProvider", "TvDanmuPlayback",
    )]
    (TV / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="tv-playback-danmu-", dir=TV / "build") as out:
        work = Path(out)
        for name, contents in {**STUBS, "TvPlaybackProbe.java": HARNESS}.items():
            (work / name).write_text(contents, "utf-8")
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "--release", "8", "-cp", str(jar),
                        "-d", out, *sources, *work.glob("*.java")], check=True)
        subprocess.run([tool("java"), "-cp", out + os.pathsep + str(jar),
                        "com.cloud.movie.tv.TvPlaybackProbe"], check=True, timeout=40)

if __name__ == "__main__":
    main()
