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
    int next=-1,secondMode=0;
    boolean failCatalog,failSecond,ambiguous,differentDuration,differentEdition;
    JSONObject current=new JSONObject(),alternative=new JSONObject(),finalCurrent;
    boolean omitCurrent,missingYears,oneSidedDuration,duplicateTiming,emptyOnce,previewDuration;
    String currentLabel="第1集",alternativeLabel="第1集";
    final List<String> windows=new CopyOnWriteArrayList<>();
    final CountDownLatch preview=new CountDownLatch(1),catalog=new CountDownLatch(1);
    final CountDownLatch reading=new CountDownLatch(1),release=new CountDownLatch(1);
    boolean slow,failLookahead;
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
            if(f.missingYears)one.remove("startDate");
            if(progress!=null)progress.group(new JSONObject().put("success",true).put("animes",new JSONArray().put(one)));
            try{if(!f.catalog.await(5,TimeUnit.SECONDS))throw new IOException("catalog gate timeout");}
            catch(InterruptedException e){throw new IOException(e);}
            if(f.failCatalog)throw new IOException("offline");
            if(f.emptyOnce && f.searches==1)return reply.put("animes",new JSONArray());
            JSONArray complete=new JSONArray();
            if(!f.omitCurrent)complete.put(f.finalCurrent==null?one:show("qq",5));
            JSONObject other=show("youku",2);
            if(f.missingYears)other.remove("startDate");
            return reply.put("animes",complete.put(other));
        }
        if(method.equals("detail")){
            int id=q.getInt("animeId");
            String source=id==4?"migu":id==3?"sohu":id==1||id==5?"qq":"youku";
            JSONArray episodes=new JSONArray();
            for(int i=1;i<=2;i++){
                JSONObject fields=id==1?f.current:id==5?f.finalCurrent:f.alternative;
                String label=i==1?(id==2?f.alternativeLabel:f.currentLabel):"第"+i+"集";
                JSONObject row=new JSONObject(fields.toString()).put("episodeTitle",label+(id==2&&f.differentEdition?" 海外版":""))
                        .put("url","https://"+source+".invalid/"+i);
                episodes.put(row);
                if(id==2 && i==1 && f.duplicateTiming)episodes.put(new JSONObject(row.toString()).put("offsetMs",1500));
            }
            if(id==2 && f.ambiguous)episodes.put(new JSONObject().put("episodeTitle","第1集")
                    .put("url","https://youku.invalid/another"));
            return reply.put("bangumi",new JSONObject().put("animeTitle","星海实验室").put("episodes",episodes));
        }
        if(!method.equals("window"))throw new AssertionError(method);
        boolean other=q.getString("url").contains("sohu.invalid");
        boolean early=q.getString("url").contains("qq.invalid");
        int index=q.getInt("startMs")/30000;
        f.windows.add((other?"sohu":early?"qq":"youku")+index);
        if(early)f.preview.countDown();
        if(f.slow && index==1 && !early){
            f.reading.countDown();
            try{if(!f.release.await(3,TimeUnit.SECONDS))throw new IOException("slow candidate timeout");}
            catch(InterruptedException e){throw new IOException(e);}
        }
        if(early && f.first<0)throw new IOException("first unavailable");
        if(early && index==2 && f.failLookahead)throw new IOException("lookahead unavailable");
        if(!other && !early && f.failSecond)throw new IOException("second unavailable");
        JSONArray comments=new JSONArray();
        int count=other?f.extra:early?(index>0 && f.next>=0?f.next:f.first):f.second;
        for(int i=0;i<count;i++)comments.put(new JSONObject()
                .put("time",index*30.0+i/10.0).put("mode",early?2:f.secondMode).put("text",(early?"过滤":"第")+i+"条"));
        // Out-of-window rows and aggregate metadata must not decide the current density.
        comments.put(new JSONObject().put("time",index*30.0+30).put("text","下一窗"));
        if(f.differentDuration)reply.put("durationMs",early?1200000:1500000);
        if(f.oneSidedDuration && early)reply.put("durationMs",1200000);
        if(f.previewDuration && early && index==0)reply.put("durationMs",1200000);
        return reply.put("comments",comments).put("nativeValid",10000);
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
    Candidate selected; int deliveries,replacements;
    DanmuSegmentCache cache;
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
    public void close(){
        runtime.catalog.countDown();
        runtime.release.countDown();
        if(cache!=null)cache.close();
        playback.close();DanmuOwnership.GLOBAL.clearActiveScope();
    }
    void mount(boolean late)throws Exception{
        if(!late)runtime.catalog.countDown();
        start(0);awaitReply().run();
        check(selected!=null && selected.sourceOrigin.equals("builtin:qq"),"mount A");
        cache=new DanmuSegmentCache(playback.provider(),0);
        cache.setTimeOffsetMs(a.settings.timeOffsetMs);
        playback.follow(owner,cache,new TvDanmuPlayback.Playback(){
            public DanmuSettingsPanel.DanmuConfig settings(){return a.settings;}
            public void changed(Candidate choice){selected=choice;replacements++;}
        });
        cache.bindSession(selected.boundEpisodeId);
        tick(0,true);
        check(runtime.windows.equals(Collections.singletonList("qq0")),"first window cannot wait for B");
    }
    void tick(int raw,boolean playing)throws Exception{
        cache.onPlaybackTick(raw,playing);
        check(cache.awaitIdle(3000),"segment cache idle");
        cache.onPlaybackTick(raw,playing);
    }
    // Drain the real chooser and UI queues, including replies that enqueue a second worker.
    void drain()throws Exception{
        java.lang.reflect.Field field=TvDanmuPlayback.class.getDeclaredField("workers");
        field.setAccessible(true);
        ThreadPoolExecutor pool=(ThreadPoolExecutor)field.get(playback);
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(System.nanoTime()<until){
            Runnable r=a.ui.poll(5,TimeUnit.MILLISECONDS);
            if(r!=null){r.run();continue;}
            if(pool.getCompletedTaskCount()==pool.getTaskCount() && a.ui.isEmpty())return;
        }
        throw new AssertionError("chooser did not settle "+runtime.windows);
    }
    static void prefetchAfterComparison()throws Exception{
        for(int mode=0;mode<4;mode++)try(TvPlaybackProbe t=new TvPlaybackProbe(45,mode==1?29:80)){
            t.runtime.next=2;t.runtime.slow=true;
            t.runtime.failSecond=mode==2;t.runtime.failLookahead=mode==2;
            boolean late=mode==3;
            t.mount(late);
            if(!late)t.drain();
            t.tick(17000,true); // warm A1
            if(late){
                t.tick(47000,true); // first W1 tick is already beyond the prefetch threshold
                check(t.runtime.windows.equals(Arrays.asList("qq0","qq1")),"A2 before late directory "+t.runtime.windows);
                t.runtime.catalog.countDown();t.awaitReply().run();
            }else t.tick(29000,true);
            check(t.runtime.reading.await(3,TimeUnit.SECONDS),"B1 started");
            t.tick(47000,true);
            check(t.runtime.windows.equals(Arrays.asList("qq0","qq1","youku1")),
                    "A2 must wait while B1 is pending "+t.runtime.windows);
            t.runtime.release.countDown();
            boolean swap=mode==0 || late;
            if(swap){
                Runnable publish=t.awaitReply();
                t.tick(48000,true);
                check(!t.runtime.windows.contains("qq2"),"wait for main thread switch");
                publish.run();
            }
            t.drain();
            for(int i=0;i<20;i++)t.tick(49000+i,true);
            check(t.replacements==(swap?1:0) && t.runtime.windows.equals(Arrays.asList(
                    "qq0","qq1","youku1",swap?"youku2":"qq2")),"resume once on retained track "+t.runtime.windows);
        }
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.runtime.next=2;t.mount(false);t.drain();
            t.playback.bind(t.site,t.video,t.ep,t.video.title,t.selected);
            t.cache.close();t.mount(false);
            t.tick(17000,true);t.tick(47000,true);
            check(t.runtime.windows.equals(Arrays.asList("qq0","qq1","qq2")),"manual lookahead remains active");
        }
        System.out.println("PASS CT132 TV lookahead waits for B1 and resumes on winner, IO backoff, late catalogue, manual");
    }
    static void continuous(int current,int alternative,boolean replace,boolean late)throws Exception{
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,alternative)){
            t.runtime.next=current;
            t.mount(late);
            t.tick(17000,true); // effective 19s: A1 prefetched, still watching A0
            check(t.cache.currentWindowCount()==45 && t.cache.isWindowCached(1),"A0 dense, A1 cached");
            t.tick(28000,false);
            if(!late)t.drain();
            check(t.runtime.windows.equals(Arrays.asList("qq0","qq1")),"prefetch or pause must not compare");
            t.tick(28000,true);
            for(int i=0;i<120;i++)t.cache.onPlaybackTick(29000,true);
            if(late)t.runtime.catalog.countDown();
            t.drain();
            check(t.deliveries==1 && t.replacements==(replace?1:0),"continuous "+current+" / "+alternative);
            check(t.cache.getCurrentSession().boundEpisodeId.equals(t.selected.boundEpisodeId)
                    && t.cache.currentWindowCount()==(replace?alternative:current),"one active source");
            check(t.cache.visibleWindowSnapshot(29000).stream().allMatch(item->
                    item.text.startsWith(replace?"第":"过滤")),"no mixed previous tail");
            t.tick(29000,false);t.tick(29000,true);
            // Stay within W1 but outside the previous 12 s tail on an explicit seek.
            t.cache.onSeekInitiated();t.cache.onSeekSettled(44000);t.tick(44000,true);
            t.drain();
            check(t.runtime.searches-t.runtime.extraSearches==1 && t.runtime.extraSearches<=1,"bounded directory");
            check(t.runtime.windows.equals(current>=30?Arrays.asList("qq0","qq1")
                    :Arrays.asList("qq0","qq1","youku1")),"bounded slice requests "+t.runtime.windows);
        }
    }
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
            check(test.playback.dense(test.owner,1,null,test.a.settings)==(best>=30),"dense first window");
            check(!test.playback.dense(test.owner,2,null,test.a.settings),"late source checks current window");
            check(test.playback.richerThanDirect(1,2)==(best>=4),"direct minimum and ratio");
            check(!test.playback.richerThanDirect(1,30)&&!test.playback.richerThanDirect(0,0),"protect dense and different window");
            if(best>=30)check(test.runtime.extraSearches==0,"no supplement for a dense window");
            if(first>=30||failCatalog)check(test.runtime.windows.equals(Arrays.asList("qq1")),"fast or offline");
            else check(test.runtime.windows.equals(Arrays.asList("qq1","youku1")),"deduplicate preview");
        }
    }
    void verifyTiming(boolean compatible, String what)throws Exception{
        runtime.next=2;
        mount(true);
        tick(29000,true);
        check(cache.currentWindowCount()==2 && replacements==0,"A retained before full directory "+what);
        runtime.catalog.countDown();
        drain();
        check(deliveries==1 && replacements==(compatible?1:0)
                && selected.sourceOrigin.equals(compatible?"builtin:youku":"builtin:qq")
                && cache.getCurrentSession().boundEpisodeId.equals(selected.boundEpisodeId)
                && cache.currentWindowCount()==(compatible?80:2),"timeline "+what+" "+runtime.windows);
    }
    public static void main(String[] args)throws Exception{
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,0)){
            t.mount(false);t.drain();
            t.a.settings.showTop=false;
            t.cache.setDisplayTypes(true,false,true);
            t.tick(0,true);t.drain();
            check(t.cache.currentWindowCount()==0 && !t.playback.dense(t.owner,0,t.cache,t.a.settings),
                    "initial 45 cannot suppress a late direct source after all 45 were filtered");
            t.a.settings.showTop=true;
            t.cache.setDisplayTypes(true,true,true);
            t.tick(29000,true);t.drain();
            check(t.cache.currentWindowCount()==45 && t.playback.dense(t.owner,1,t.cache,t.a.settings),
                    "a later dense window stays protected without a source switch");
        }
        prefetchAfterComparison();
        JSONArray timelines=new JSONArray(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[1])),
                java.nio.charset.StandardCharsets.UTF_8));
        for(int i=0;i<timelines.length();i++)try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            JSONObject row=timelines.getJSONObject(i);
            t.runtime.current=row.getJSONObject("current");
            t.runtime.alternative=row.getJSONObject("alternative");
            t.verifyTiming(row.getBoolean("compatible"),row.toString());
        }
        for(int i=0;i<12;i++)try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            switch(i){
                case 0:t.runtime.missingYears=true;break;
                case 1:t.ep.name=t.runtime.currentLabel=t.runtime.alternativeLabel="正片";break;
                case 2:t.runtime.omitCurrent=true;break;
                case 3:t.runtime.current.put("edition","初版");
                    t.runtime.finalCurrent=t.runtime.alternative.put("edition","重剪");break;
                case 4:t.runtime.oneSidedDuration=true;break;
                case 5:t.runtime.duplicateTiming=true;break;
                case 6:t.runtime.finalCurrent=new JSONObject().put("timelineId","新时间轴");break;
                case 7:t.runtime.emptyOnce=true;break;
                case 8:t.runtime.previewDuration=true;break;
                case 9:t.runtime.current=t.runtime.alternative.put("offsetMs","未知");break;
                case 10:t.ep.name="20261022";t.runtime.currentLabel="20261022第1期";
                    t.runtime.alternativeLabel="20261022第2期";break;
                case 11:t.ep.name="第3期上";t.runtime.currentLabel="20261029第3期上";
                    t.runtime.alternativeLabel="第3期上";break;
            }
            t.verifyTiming(false,"guard "+i);
        }
        try(TvPlaybackProbe t=new TvPlaybackProbe(2,80)){
            t.runtime.current.put("offsetMs",1000);
            t.start(0);t.waitPreview();t.runtime.catalog.countDown();t.awaitReply().run();
            check(t.selected.sourceOrigin.equals("builtin:youku"),"initial selection does not apply reselection rules");
            t.playback.bind(t.site,t.video,t.ep,t.video.title,t.selected);
            t.runtime.second=1;t.runtime.next=80;t.start(31000);t.awaitReply().run();
            check(t.selected.sourceOrigin.equals("builtin:youku") && !t.runtime.windows.contains("qq1"),
                    "timing metadata cannot replace a manual choice");
        }
        System.out.println("PASS CT125 TV timeline="+timelines.length()+" and preview, year, episode and duration guards");
        JSONArray shared=new JSONArray(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])),
                java.nio.charset.StandardCharsets.UTF_8));
        for(int i=0;i<shared.length();i++){
            JSONObject row=shared.getJSONObject(i);
            int current=row.getInt("current"), alternative=row.getInt("alternative");
            boolean replace=row.getBoolean("replace");
            check(TvDanmuPlayback.shouldReplace(current,alternative)==replace,"shared threshold "+row);
            continuous(current,alternative,replace,false);
        }
        continuous(2,80,true,true);
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.runtime.next=2;t.runtime.slow=true;
            t.mount(false);t.tick(29000,true);
            check(t.runtime.reading.await(3,TimeUnit.SECONDS) && t.cache.currentWindowCount()==2,
                    "the old track stays visible during the slow request");
            t.cache.onSeekInitiated();t.cache.onSeekSettled(74000);t.tick(74000,true);
            t.runtime.release.countDown();t.drain();
            check(t.replacements==1 && t.cache.isCurrentWindow(2) && t.cache.currentWindowCount()==80
                    && t.runtime.windows.equals(Arrays.asList("qq0","qq1","youku1","qq2","youku2")),
                    "an in-flight old request cannot win after seek");
            t.runtime.next=80;t.runtime.second=2;
            t.tick(102000,true);t.drain();
            check(t.replacements==2 && t.selected.sourceOrigin.equals("builtin:qq")
                    && t.cache.currentWindowCount()==80 && t.runtime.searches==1,
                    "the new source remains monitored without another attach");
        }
        for(int action=0;action<9;action++)try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.runtime.next=2;
            t.mount(false);t.tick(29000,true);
            Runnable late=t.awaitReply(); // B is already ready, but may no longer be applicable.
            switch(action){
                case 0:t.cache.onSeekInitiated();t.cache.onSeekSettled(63000);break;
                case 1:t.cache.onPlaybackTick(29000,false);break;
                case 2:t.cache.setDisplayTypes(false,false,false);t.playback.suspend(t.owner);break;
                case 3:t.playback.bind(t.site,t.video,t.ep,t.video.title,t.selected);break;
                case 4:DanmuOwnership.GLOBAL.beginResolve("site","42","a","第二集","second",1,true);break;
                case 5:t.a.station.epoch++;break;
                case 6:t.a.privateMode=true;break;
                case 7:t.cache.onPlaybackTick(63000,true);break;
                case 8:t.a.settings.serverUrls="https://personal.invalid";break;
            }
            late.run();t.drain();
            check(t.replacements==0 && t.cache.getCurrentSession().boundEpisodeId.equals(t.selected.boundEpisodeId),
                    "stale or protected comparison "+action);
        }
        for(int variant=0;variant<5;variant++)try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.runtime.next=2;
            t.runtime.ambiguous=variant==0;t.runtime.differentEdition=variant==1;
            t.runtime.differentDuration=variant==2;t.runtime.failSecond=variant==3;
            t.mount(false);
            if(variant==4){
                t.playback.bind(t.site,t.video,t.ep,t.video.title,t.selected);
                t.cache.close();t.mount(false);
            }
            t.tick(29000,true);t.drain();t.tick(29000,false);t.tick(29000,true);t.drain();
            check(t.replacements==0 && t.cache.currentWindowCount()==2,"ambiguous, edit, duration, IO or pinned "+variant);
            if(variant==4)check(t.runtime.windows.equals(Arrays.asList("qq0","qq1"))
                    && t.runtime.extraSearches==0,"manual source does not probe");
            if(variant==3)check(Collections.frequency(t.runtime.windows,"youku1")==1,
                    "a failure cannot cause a second automatic lookup");
        }
        for(boolean words:new boolean[]{true,false})try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.mount(false);
            if(words){
                t.a.settings.blockRules=Arrays.asList("过滤","第");
                t.cache.setBlockFilter(DanmuProvider.BlockFilter.compile(t.a.settings.blockRules));
            }else{
                t.a.settings.showTop=t.a.settings.showScroll=false;
                t.cache.setDisplayTypes(false,false,true);
            }
            t.tick(29000,true);t.drain();
            check(t.cache.currentWindowCount()==0 && t.replacements==0,"both tracks filtered");
            if(words){
                t.a.settings.blockRules=Collections.singletonList("过滤");
                t.cache.setBlockFilter(DanmuProvider.BlockFilter.compile(t.a.settings.blockRules));
            }else{
                t.a.settings.showScroll=true;
                t.cache.setDisplayTypes(true,false,true);
            }
            t.tick(29000,true);t.drain();
            check(t.replacements==1 && t.cache.currentWindowCount()==80
                    && Collections.frequency(t.runtime.windows,"youku1")==1,
                    "filter changes compare the cached visible slice");
        }
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,4)){
            t.runtime.next=2;t.runtime.extra=80;
            t.mount(false);t.tick(29000,true);t.drain();
            check(t.replacements==1 && t.selected.sourceOrigin.equals("builtin:sohu") && t.runtime.extraSearches==1
                    && t.runtime.windows.equals(Arrays.asList("qq0","qq1","youku1","sohu1")),
                    "reuse primary then one supplemental directory within the 2-alternative budget");
        }
        try(TvPlaybackProbe t=new TvPlaybackProbe(45,80)){
            t.runtime.next=2;t.mount(true);t.tick(29000,true);
            t.cache.setDisplayTypes(false,false,false);t.playback.suspend(t.owner);
            t.runtime.catalog.countDown();t.drain();t.tick(75000,true);
            check(t.replacements==0 && t.runtime.windows.equals(Arrays.asList("qq0","qq1")),
                    "late directory while hidden cannot probe or prefetch");
            t.cache.setDisplayTypes(true,true,true);t.tick(75000,true);t.drain();
            check(t.replacements==1 && t.runtime.windows.equals(Arrays.asList("qq0","qq1","qq2","youku2")),
                    "resume comparison only at the new position");
        }
        System.out.println("PASS CT125 TV shared="+shared.length()+" continuous/late 45->2 vs 80, filtered, hidden/resume, manual, stale, budget");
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
                        "com.cloud.movie.tv.TvPlaybackProbe", str(TV.parent / "scripts/fixtures/ct125/reselection.json"),
                        str(TV.parent / "scripts/fixtures/ct125/timeline.json")],
                       check=True, timeout=40)

if __name__ == "__main__":
    main()
