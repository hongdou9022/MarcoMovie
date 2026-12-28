"""JVM integration tests for real mobile/TV scoring, selection, cache & first-match policy."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'android-mobile/tests'))
from java_dependencies import ensure_json_jar


ANDROID = {
    "content/Context": """public class Context {
        public static final String CONNECTIVITY_SERVICE="connectivity";
        public static final int MODE_PRIVATE=0;
    }""",
    "content/SharedPreferences": """public class SharedPreferences {
        private final java.util.Map<String,String> rows = new java.util.HashMap<>();
        public String lastWriteThread="";
        public int mainScans;
        public java.util.concurrent.CountDownLatch scanEntered, releaseScan;
        public boolean contains(String k){return rows.containsKey(k);}
        public String getString(String k,String d){return rows.getOrDefault(k,d);}
        public java.util.Map<String,?> getAll(){
            if (Thread.currentThread().getName().equals("main")) mainScans++;
            if(scanEntered!=null && releaseScan!=null){
                scanEntered.countDown();
                try{releaseScan.await(3,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            }
            return new java.util.HashMap<>(rows);
        }
        public Editor edit(){return new Editor();}
        public class Editor {
            public Editor putString(String k,String v){lastWriteThread=Thread.currentThread().getName();rows.put(k,v);return this;}
            public Editor remove(String k){rows.remove(k);return this;}
            public void apply(){}
        }
    }""",
    "content/ContentResolver": """public class ContentResolver {}""",
    "provider/Settings": """public class Settings {
        public static class Global {
            public static int bootCount=42;
            public static int getInt(android.content.ContentResolver resolver,String key,int fallback){return bootCount;}
        }
    }""",
    "os/Build": """public class Build { public static class VERSION { public static int SDK_INT=35; } }""",
    "net/Network": """public class Network {
        private final String id; public Network(String id){this.id=id;}
        public String toString(){return id;}
    }""",
    "net/ConnectivityManager": """public class ConnectivityManager {
        public int lookups;
        public boolean metered, offline, unavailable;
        public String connection="wifi-one";
        public Network getActiveNetwork(){return unavailable ? null : new Network(connection);}
        public boolean isActiveNetworkMetered(){return metered;}
        public NetworkInfo getActiveNetworkInfo(){lookups++;return offline ? null : new NetworkInfo();}
    }""",
    "net/NetworkInfo": """public class NetworkInfo {
        public boolean isConnected(){return true;}
        public String getExtraInfo(){return "legacy-one";}
        public int getType(){return 1;}
        public String getTypeName(){return "wifi";}
    }""",
}

FIXTURES = r"""
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import com.pilipala.source.PlaybackRouteStats;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

class MainActivity {
    boolean privateMode;
    Cms.Config config;
    Cms.Line activeLine;
    MoviePlayer player;
    SharedPreferences prefs = new SharedPreferences(), stats = new SharedPreferences();
    ConnectivityManager network = new ConnectivityManager();
    SharedPreferences getSharedPreferences(String name, int mode){return stats;}
    Object getSystemService(String name){return network;}
    android.content.ContentResolver getContentResolver(){return new android.content.ContentResolver();}
    boolean available(Cms.Site s){return true;}
    boolean isTvDevice(){return false;}
    boolean isFinishing(){return false;}
    Ui ui=new Ui();
    static class Ui { void post(Runnable action){action.run();} }
    void toast(String s){}
    static class Choice { boolean selected; String line; }
    static class Screen { Choice selection; }
    Screen current;
}
class Cms {
    static boolean isDirectStreamUrl(String u){return u.endsWith(".m3u8");}
    static boolean isNetdiskSharePage(String u){return u.startsWith("https://drive.uc.cn/s/");}
    static class Config { List<Site> sites = new ArrayList<>(); }
    static class Site { String[] alternateKeys={}; String name, key, api="", originalApi=""; Site(String k){key=name=k;} }
    static class Video { String id="movie-secret"; List<Line> lines = new ArrayList<>(); }
    static class Episode { String name="正片", url="episode"; JSONObject media = new JSONObject(); }
    static class Line {
        String name;
        List<Episode> episodes = Arrays.asList(new Episode());
        Line(String n){name=n;}
        String rawName(){return name;}
        String lineId(){return name;}
    }
}
class MoviePlayer {
    long delay;
    int size, pos=1200;
    long routeSession=1;
    long getRouteSessionId(){return routeSession;}
    MoviePlayer(long d,int h){delay=d;size=h;}
    boolean isPlaying(){return true;}
    int getCurrentPosition(){return pos;}
    long getFirstFrameMs(){return delay;}
    double getSpeed(){return 1;}
    int getVideoWidth(){return size*16/9;}
    int getVideoHeight(){return size;}
    JSONObject decoderDiagnostics(){return new JSONObject().put("height",size).put("width",getVideoWidth());}
    JSONObject playbackTelemetry(){return decoderDiagnostics();}
}
class LibraryWire { static String label(String s){return UUID.nameUUIDFromBytes(s.getBytes()).toString();} }
class HistoryResumeMatcher {
    static int extractEpisodeNumber(String value){return 0;}
    static int extractSeasonNumber(String value){return 0;}
    static int extractExplicitLineSeasonNumber(String value){return 0;}
}
class TvSeriesScraper { static String cleanLineDisplayName(String value){return value;} }
class ViewingLibrary { static boolean sameMedia(Object... args){return false;} }
class MobileDownloads { static final String DOWNLOAD_SITE_KEY="download"; }
class Prefs { static final String PREFERRED_SITE="site", SELECTED_SITE="selected", PREFERRED_LINE="line"; }
class PlaybackLineRules {
    static JSONObject loadRuleForSite(MainActivity a,Cms.Site site){return null;}
    static int preferredLineIndex(List<Cms.Line> lines,JSONObject rule){return -1;}
    static boolean matchesLine(Cms.Line l,String name){return name.equals(l.name);}
}
class NetdiskStore {
    static long driveRevision;
    static long revision(){return driveRevision;}
    static boolean hasExplicitDirectMediaUrl(Cms.Line line){return Cms.isDirectStreamUrl(line.episodes.get(0).url);}
    static String detectLineDriveKey(Cms.Line line){return "优汐".equals(line.name) ? "uc" : "";}
    static String detectDriveKeyFromEpisodeUrl(String url){return "";}
    static boolean isExtendedNetdiskLine(Cms.Line line){return false;}
    static String detectExtendedLineDriveKey(Cms.Line line){return "";}
    static boolean isLoggedIn(MainActivity a,String key){return false;}
}
class NetdiskCookieSync {
    static final Map<String,String> vault=new HashMap<>();
    static Map<String,String> readVaultMap(MainActivity a){return vault;}
}
class TvWebsiteDriveAccess { static void updatePlaybackDrives(MainActivity a,Cms.Site s,Set<String> available){} }
class AccountPanel { static boolean isDriveReadyForLine(MainActivity a,Cms.Site s,String key){return NetdiskCookieSync.vault.containsKey(key);} }
class SourcePicker { static void show(MainActivity a){} static boolean refreshVisibleShellInPlace(MainActivity a){return false;} }
class AppDialog {
    static class Builder {
        Builder(MainActivity a){}
        Builder wrapChoices(){return this;}
        Builder setTitle(String title){return this;}
        Builder setMessage(String message){return this;}
        Builder setPositiveButton(String text,java.util.function.BiConsumer<Object,Integer> fn){return this;}
        Builder setNeutralButton(String text,java.util.function.BiConsumer<Object,Integer> fn){return this;}
        Builder setItems(String[] items, java.util.function.BiConsumer<Object,Integer> fn){return this;}
        Builder setNegativeButton(String text,Object fn){return this;}
        void show(){}
    }
}
class MobileBottomSheet {
    static void showPicker(MainActivity a,String t,String d,String[] items,int i,java.util.function.IntConsumer fn){}
}
class MobileCuratedDiscovery { static String normalizeMatchKey(String s){return s;} }
class SearchVariants { static List<String> sequelVariants(String s){return Collections.emptyList();} }
class RequestScope {
    static void checkCurrent() throws java.io.InterruptedIOException {}
    void configureSearchBudget(long ms){}
    void cancel(){}
    <T> T call(Callable<T> work) throws Exception {return work.call();}
}
"""

CHECKS = r"""
class Checks {
    static int passed;
    static void check(boolean ok, String label){
        if (!ok) throw new AssertionError(label);
        passed++;
    }
    static double value(long now,JSONArray samples){return PlaybackRouteStats.expected(samples,now,null,null);}
    static void awaitWrites(){
        try { JOURNAL.background(()->{}).get(5,TimeUnit.SECONDS); }
        catch(Exception e){throw new RuntimeException(e);}
    }
    static void observe(MainActivity a,MoviePlayer p,Cms.Site site,Cms.Video v,Cms.Line line,int kind){
        JOURNAL.OBSERVE(a,p,site.key,v.id,line,"正片",kind);
        awaitWrites();
    }
    public static void main(String[] args) throws Exception {
        String body = "Value <!DOCTYPE html> SECRET of type String cannot be converted to JSONObject";
        String html = com.pilipala.source.PluginResponse.formatFailure(new Exception(new JSONException(body)));
        check(html.contains("网页") && !html.contains("SECRET"), "HTML is distinct from device support");
        String bad = com.pilipala.source.PluginResponse.formatFailure(new JSONException("SECRET"));
        check(bad.contains("格式") && !bad.contains("SECRET"), "malformed response is not displayed");
        check(com.pilipala.source.PluginResponse.formatFailure(new IllegalArgumentException(body)).isEmpty(),
                "other plugin errors keep their classification");
        long now=System.currentTimeMillis();
        JSONArray slow=new JSONArray().put(now).put(1).put(6000).put(-1).put("film").put("e").put(720);
        JSONArray fast=new JSONArray().put(now).put(1).put(300).put(-1).put("film").put("e").put(720);
        JSONArray clear=new JSONArray().put(now).put(1).put(300).put(-1).put("film").put("e").put(2160);
        JSONArray fail=new JSONArray().put(now).put(0).put(-1).put(-1).put("film").put("e");
        JSONArray stall=new JSONArray().put(now).put(2);
        check(value(now,new JSONArray().put(fast)) > value(now,new JSONArray().put(slow)), "startup");
        check(value(now,new JSONArray().put(clear)) > value(now,new JSONArray().put(fast)), "resolution");
        check(value(now,new JSONArray().put(fast).put(stall)) < value(now,new JSONArray().put(fast)), "buffering");
        check(value(now,new JSONArray().put(fast).put(fail)) < value(now,new JSONArray().put(fail).put(fast)), "decay");
        check(value(now+15L*86400000,new JSONArray().put(clear))==.5, "expiry");
        check(value(now-5,new JSONArray().put(clear))==.5, "future");
        check(PlaybackRouteStats.expected(new JSONArray().put(fail), now, "film", "e") < 0, "failed episode");
        check(PlaybackRouteStats.expected(new JSONArray().put(fail), now, "film", "other") >= 0, "different episode");
        MainActivity a=new MainActivity();
        Cms.Site site=new Cms.Site("ct@one@ct_sample"), other=new Cms.Site("ct@two@ct_sample");
        Cms.Video v=new Cms.Video();
        Cms.Line original=new Cms.Line("original"), hd=new Cms.Line("hd");
        v.lines.add(original);v.lines.add(hd);
        check(SourcePreferences.lineIndex(a,site,v)==0,"cold start");
        Cms.Video ucVideo=new Cms.Video();
        Cms.Line ucLine=new Cms.Line("优汐");
        ucLine.episodes.get(0).url="https://drive.uc.cn/s/example";
        ucVideo.lines.add(ucLine);ucVideo.lines.add(original);
        NetdiskCookieSync.vault.put("uc_tv","token");
        check(SourcePreferences.lineIndex(a,site,ucVideo)==1,"CT-31 TV token alone cannot qualify an ordinary UC line");
        NetdiskCookieSync.vault.put("uc","cookie");
        check(SourcePreferences.lineIndex(a,site,ucVideo)==0,"CT-31 ordinary UC available");
        NetdiskCookieSync.vault.clear();
        ucLine.episodes.get(0).url="https://media.test/live.m3u8";
        check(SourcePreferences.lineIndex(a,site,ucVideo)==0,"CT-31 a direct URL with a disk alias stays available");
        MoviePlayer p=new MoviePlayer(300,2160);
        observe(a,p,site,v,hd,1);
        observe(a,p,site,v,hd,1);
        check(a.stats.getAll().size()==2,"site plus route");
        for(Object saved:a.stats.getAll().values()){
            check(new JSONArray((String)saved).length()==1,"unique per player");
            check(!saved.toString().contains(v.id) && !saved.toString().contains(site.key),"no raw IDs");
        }
        observe(a,new MoviePlayer(6500,480),site,v,original,1);
        check(SourcePreferences.lineIndex(a,site,v)==1,"fast HD route wins");
        Cms.Site fallback=new Cms.Site("ct@one@ct_backup");
        fallback.alternateKeys=new String[]{"ct_sample"};
        other.alternateKeys=new String[]{"ct_sample"};
        check(SourcePreferences.lineIndex(a,fallback,v)==1,"duplicate fallback retains HD observations");
        check(v.lines.get(0)==original,"picker order unchanged");
        check(SourcePreferences.lineIndex(a,other,v)==0,"account separation");
        a.network.metered=true;
        check(SourcePreferences.lineIndex(a,site,v)==0,"network separation");
        a.network.metered=false;
        a.prefs.edit().putString("line","original").apply();
        check(SourcePreferences.lineIndex(a,site,v)==0,"manual preference");
        a.prefs.edit().remove("line").apply();
        List<Cms.Site> sites=new ArrayList<>(Arrays.asList(other,site));
        new JOURNAL.Sites(a).prioritize(sites);
        check(sites.get(0)==site,"site score");
        a.prefs.edit().putString("site",SourcePreferences.identity(other)).apply();
        new JOURNAL.Sites(a).prioritize(sites);
        check(sites.get(0)==other,"explicit site");
        a.privateMode=true;
        observe(a,new MoviePlayer(300,1080),other,v,hd,1);
        check(SourcePreferences.lineIndex(a,site,v)==0 && a.stats.getAll().size()==3,"incognito");
        a.privateMode=false;
        for(int i=0;i<30;i++) observe(a,new MoviePlayer(-1,0),site,v,hd,0);
        check(SourcePreferences.lineIndex(a,site,v)==0,"bad line demoted");
        int max=0;
        for(Object saved:a.stats.getAll().values()) max=Math.max(max,new JSONArray((String)saved).length());
        check(max==24,"rolling history cap");
        JOURNAL.unresolved(a,other,v,original,original.episodes.get(0),JOURNAL.network(a)); awaitWrites();
        check(SourcePreferences.lineIndex(a,other,v)==1,"empty parser result demotes failed line");
        Map<String,?> before=a.stats.getAll();
        observe(a,new MoviePlayer(150,2160),new Cms.Site("live"),v,original,1);
        observe(a,new MoviePlayer(150,2160),new Cms.Site("download"),v,original,1);
        check(a.stats.getAll().equals(before),"live and downloads excluded");
        SharedPreferences store=new SharedPreferences();
        for(int i=0;i<512;i++) store.edit().putString("entry"+i,"[]").apply();
        PlaybackRouteStats.save(store,"new-route","new-site",now,clear);
        check(store.getAll().size()==512 && store.contains("new-route") && store.contains("new-site"),"bounded keys");
        CT40
        EXTRA
        System.out.println("PASS JOURNAL ("+passed+" checks)");
    }
}
"""

RACE = r"""
        ExecutorService coordinator=Executors.newSingleThreadExecutor(), pool=Executors.newFixedThreadPool(2);
        try{
            for(boolean late:new boolean[]{false,true}){
                List<String> received=new CopyOnWriteArrayList<>();
                CountDownLatch complete=new CountDownLatch(1), response=new CountDownLatch(1);
                CuratedSourceRace.streamFind(Arrays.asList(other,site),coordinator,pool,candidate->{
                    if(candidate==site){
                        if(late) response.await(1500,TimeUnit.MILLISECONDS);
                        else Thread.sleep(30);
                    }
                    return new CuratedSourceRace.Match(candidate,v,90);
                },3000,3000,new CuratedSourceRace.StreamListener(){
                    public int playbackPriority(Cms.Site s){return s==site?75:50;}
                    public void onMatch(CuratedSourceRace.Match m,boolean first){
                        received.add(m.site.key+(first?"*":""));
                        response.countDown();
                    }
                    public void onProgress(int n,int t,int m){}
                    public void onComplete(List<CuratedSourceRace.Match> all){complete.countDown();}
                });
                check(complete.await(4,TimeUnit.SECONDS),"stream completes");
                check(received.size()==2 && received.get(0).equals((late?other:site).key+"*")
                        && !received.get(1).endsWith("*"),"bounded first-match grace");
            }
            CuratedSourceRace.Match cached=CuratedSourceRace.find(Arrays.asList(site,other),pool,candidate->{
                if(candidate==site) Thread.sleep(32);
                return new CuratedSourceRace.Match(candidate,v,95);
            },3000,s->s==site?75:50);
            check(cached!=null && cached.site==site,"prefetch honors a stronger ready result");
            CuratedSourceRace.putMultiCached(7,"current","film",cached);
            check(CuratedSourceRace.getAllCached(7,"current","film").size()==1,"drive cache seeded");
            NetdiskStore.driveRevision++;
            check(CuratedSourceRace.getAllCached(7,"current","film").isEmpty(),"revoked drive drops cached routes");
        }finally{coordinator.shutdownNow();pool.shutdownNow();}
"""



CT40 = r"""
        check(PlaybackRouteStats.expected(new JSONArray().put(fail).put(fail).put(fast),now,"film","e") >= 0,
                "CT40 later success ends cooldown");
        check(PlaybackRouteStats.expected(new JSONArray().put(fail),now,"another-film","e") >= 0,
                "CT40 another film cannot trigger episode cooldown");
        check(value(now,new JSONArray().put(fail).put(fail)) < value(now,new JSONArray().put(fail)),
                "CT40 consecutive failures demote site starts");
        JSONArray quickSearch = new JSONArray().put(now).put(3).put(-1).put(-1).put("film").put("").put(0).put(100);
        JSONArray slowSearch = new JSONArray().put(now).put(3).put(-1).put(-1).put("film").put("").put(0).put(9000);
        check(value(now,new JSONArray().put(quickSearch)) > value(now,new JSONArray().put(slowSearch)),
                "CT40 measured search tie breaker");
        check(PlaybackRouteStats.expected(new JSONArray().put(fail).put(quickSearch),now,"film","e") < 0,
                "CT40 search is not playback recovery");
        JSONObject measured = PlaybackRouteStats.summary(new JSONArray().put(fast).put(slowSearch).put(stall).put(fail),now);
        check(measured.optLong("startupMs")==300 && measured.optLong("searchMs")==9000
                && measured.optInt("pixels")==720 && measured.optInt("failures")==1 && measured.optInt("stalls")==1,
                "CT40 raw observation summary");
        check(PlaybackRouteStats.summary(new JSONArray().put(fail),now).optLong("pixels")==-1,
                "CT40 missing dimensions are not invented");
        SharedPreferences oneKey = new SharedPreferences();
        for(int i=0;i<511;i++) oneKey.edit().putString("old"+i,"[]").apply();
        PlaybackRouteStats.save(oneKey,"search","search",now,quickSearch);
        check(oneKey.getAll().size()==512,"CT40 site-only search uses one key budget");
        for(int i=0;i<30;i++) PlaybackRouteStats.save(oneKey,"search","search",now,quickSearch);
        check(new JSONArray(oneKey.getString("search","[]")).length()==6,"CT40 bounded search budget");
        PlaybackRouteStats.save(oneKey,"mixed","mixed",now,fast);
        for(int i=0;i<30;i++) PlaybackRouteStats.save(oneKey,"mixed","mixed",now,quickSearch);
        check(PlaybackRouteStats.summary(new JSONArray(oneKey.getString("mixed","[]")),now).optInt("wins")==1,
                "CT40 searches retain playback observations");
        MainActivity b = new MainActivity();
        Cms.Site mine = new Cms.Site("ct@mine@ct_main"), theirs = new Cms.Site("ct@theirs@ct_main");
        Cms.Site promoted = new Cms.Site("ct@mine@ct_promoted");
        promoted.alternateKeys = new String[]{"ct_main","ct_main","ct_promoted"};
        check(SourcePreferences.lineIndex(b,mine,v)==0,"CT40 first choice before observations");
        observe(b,new MoviePlayer(300,2160),mine,v,hd,1);
        observe(b,new MoviePlayer(6500,480),mine,v,original,1);
        check(SourcePreferences.lineIndex(b,mine,v)==1,"CT40 measured fast clear line preferred");
        check(JOURNAL.reviewRoutes(b,mine,JOURNAL.network(b)).length()==2,"CT40 individual route histories available");
        MoviePlayer retried=new MoviePlayer(300,2160);
        observe(b,retried,mine,v,hd,0);
        observe(b,retried,mine,v,hd,1);
        check(SourcePreferences.lineIndex(b,mine,v)==1,"CT40 same-player retry success restores preferred line");
        String firstNet=JOURNAL.network(b);
        JOURNAL.searched(b,mine,v,firstNet,1200); awaitWrites();
        check(PlaybackRouteStats.summary(JOURNAL.review(b,mine,firstNet),now+10000).optLong("searchMs")==1200,
                "CT40 search stored separately");
        check(JOURNAL.review(b,promoted,firstNet).length()==JOURNAL.review(b,mine,firstNet).length(),
                "CT40 aliases deduplicated");
        b.network.connection="wifi-two";
        check(SourcePreferences.lineIndex(b,mine,v)==0,"CT40 two Wi-Fi connections are isolated");
        String secondNet=JOURNAL.network(b);
        observe(b,new MoviePlayer(300,2160),mine,v,hd,1);
        JOURNAL.searched(b,mine,v,firstNet,5); awaitWrites();
        check(PlaybackRouteStats.summary(JOURNAL.review(b,mine,secondNet),now+10000).optInt("searches")==0,
                "CT40 network switch discards in-flight search");
        b.network.connection="wifi-one";
        observe(b,new MoviePlayer(300,1080),theirs,v,hd,1);
        int theirsCount=JOURNAL.review(b,theirs,firstNet).length();
        b.prefs.edit().putString("line","hd").apply();
        JOURNAL.reset(b,promoted,firstNet);
        check(JOURNAL.review(b,mine,firstNet).length()==0,"CT40 reset includes promoted aliases");
        check(JOURNAL.review(b,theirs,firstNet).length()==theirsCount,"CT40 reset preserves other owner");
        check(JOURNAL.review(b,mine,secondNet).length()>0,"CT40 reset preserves other connection");
        check("hd".equals(b.prefs.getString("line","")),"CT40 reset preserves manual preference");
        b.prefs.edit().remove("line").apply();
        check(SourcePreferences.lineIndex(b,mine,v)==0,"CT40 reset restores initial comparison order");
        Map<String,?> noNetwork=b.stats.getAll();
        b.network.unavailable=true;
        observe(b,new MoviePlayer(300,2160),mine,v,hd,1);
        JOURNAL.searched(b,mine,v,firstNet,5); awaitWrites();
        check(b.stats.getAll().equals(noNetwork) && SourcePreferences.lineIndex(b,mine,v)==0,
                "CT40 unknown connection does not pool observations");
        b.network.unavailable=false; b.network.offline=true;
        observe(b,new MoviePlayer(300,2160),mine,v,hd,1);
        check(b.stats.getAll().equals(noNetwork),"CT40 offline excluded");
        MainActivity startTarget=new MainActivity();
        Cms.Video episodes=new Cms.Video();
        Cms.Line firstRoute=new Cms.Line("A"), secondRoute=new Cms.Line("B");
        episodes.lines.add(firstRoute);episodes.lines.add(secondRoute);
        JOURNAL.OBSERVE(startTarget,new MoviePlayer(300,2160),mine.key,episodes.id,firstRoute,"第2集",1);awaitWrites();
        JOURNAL.unresolved(startTarget,mine,episodes,firstRoute,firstRoute.episodes.get(0),JOURNAL.network(startTarget));awaitWrites();
        check(SourcePreferences.lineIndex(startTarget,mine,episodes)==1,
                "CT40 normal first episode start honors that episode's failure despite episode two HD success");
        startTarget.prefs.edit().putString("line","A").apply();
        check(SourcePreferences.lineIndex(startTarget,mine,episodes)==0,"CT40 manual line still overrides episode cooldown");
        MainActivity recovery = new MainActivity();
        Cms.Episode sourceEp = firstRoute.episodes.get(0), backupEp = secondRoute.episodes.get(0);
        sourceEp.name = "第04集";
        backupEp.name = "EP04";
        JOURNAL.unresolved(recovery, mine, episodes, secondRoute, backupEp, JOURNAL.network(recovery));
        awaitWrites();
        check(!RECOVERY_ORDER.contains(secondRoute), "CT68 EP04 failure blocks recovery from 第04集");
        sourceEp.name = "第05集";
        check(RECOVERY_ORDER.contains(secondRoute), "CT68 another episode unaffected");
        sourceEp.name = "第04集";
        MoviePlayer session = new MoviePlayer(420, 1080);
        for (int step = 0; step < 7200; step++) {
            session.pos = 2000 + step * 1000;
            JOURNAL.OBSERVE(recovery, session, mine.key, episodes.id, secondRoute, backupEp.name, 1);
        }
        awaitWrites();
        check(RECOVERY_ORDER.contains(secondRoute), "CT68 actual retry success restores EP04");
        check(JOURNAL.review(recovery, mine, JOURNAL.network(recovery)).length() == 2,
                "CT68 two hours of ticks yield one additional success");
        System.out.printf(Locale.ROOT, "CT68 generic scores 6000ms/720p=%.2f 300ms/720p=%.2f 300ms/2160p=%.2f%n",
                100 * value(now, new JSONArray().put(slow)), 100 * value(now, new JSONArray().put(fast)),
                100 * value(now, new JSONArray().put(clear)));
        JSONArray aliases=new JSONArray().put(fast);
        JSONArray searchAlias=new JSONArray();for(int i=0;i<24;i++)searchAlias.put(quickSearch);
        for(int i=0;i<4;i++)aliases=PlaybackRouteStats.merge(aliases,searchAlias);
        check(PlaybackRouteStats.summary(aliases,now).optInt("wins")==1 && aliases.length()==7,
                "CT40 alias merges share the six-search budget");
        MainActivity expired=new MainActivity();observe(expired,new MoviePlayer(300,1080),mine,v,hd,1);
        for(String key:expired.stats.getAll().keySet())expired.stats.edit().putString(key,
                new JSONArray().put(new JSONArray().put(now-15L*86400000).put(1)).toString()).apply();
        check(JOURNAL.review(expired,mine,JOURNAL.network(expired)).length()==0
                && JOURNAL.reviewRoutes(expired,mine,JOURNAL.network(expired)).length()==0,
                "CT40 expired review rows and route details are absent");
        JSONArray expiredReport=new JSONArray().put(EXPIRED_ROW);
        String report=ROUTE_SCREEN.report(expiredReport,new JSONArray());
        check(!report.contains("expired-marker") && report.contains("成功 0"),"CT40 report does not list expired observations");
        MainActivity c=new MainActivity();
        MoviePlayer fixed=new MoviePlayer(300,1080);
        observe(c,fixed,mine,v,hd,1);
        String cnet=JOURNAL.network(c);
        int reads=c.network.lookups;
        int scans=c.stats.mainScans;
        for(int i=0;i<100;i++) observe(c,fixed,mine,v,hd,1);
        check(c.network.lookups==reads && c.stats.mainScans==scans,"CT40 duplicate UI ticks avoid network lookup and disk scan");
        c.network.connection="cellular"; c.network.metered=true;
        observe(c,fixed,mine,v,hd,1);
        JOURNAL.unresolved(c,mine,v,hd,hd.episodes.get(0),cnet);awaitWrites();
        check(JOURNAL.review(c,mine,JOURNAL.network(c)).length()==0,"CT40 old first frame and parser failure are not assigned to cellular");
        c.network.connection="wifi-one"; c.network.metered=false;
        observe(c,fixed,mine,v,hd,1);
        check(JOURNAL.review(c,mine,cnet).length()==1,"CT40 Wi-Fi round trip does not repeat original frame");
        MoviePlayer second=new MoviePlayer(300,1080);
        observe(c,second,theirs,v,hd,1);
        int secondRows=JOURNAL.review(c,theirs,cnet).length();
        JOURNAL.reset(c,mine,cnet);
        observe(c,second,theirs,v,hd,1);
        observe(c,fixed,mine,v,hd,1);
        check(JOURNAL.review(c,theirs,cnet).length()==secondRows,"CT40 resetting A keeps B session deduplication");
        check(JOURNAL.review(c,mine,cnet).length()==0,"CT40 reset does not replay A's old first frame");
        MoviePlayer pending=new MoviePlayer(300,1080); pending.pos=0;
        observe(c,pending,mine,v,original,1);
        c.network.connection="cellular"; pending.pos=1200;
        observe(c,pending,mine,v,original,1);
        c.network.connection="wifi-one";
        observe(c,pending,mine,v,original,1);
        check(JOURNAL.review(c,mine,cnet).length()==0,"CT40 pending first frame binds its first connection");
        c.stats.scanEntered=new CountDownLatch(1);c.stats.releaseScan=new CountDownLatch(1);
        JOURNAL.OBSERVE(c,new MoviePlayer(300,1080),mine.key,v.id,hd,"正片",1);
        check(c.stats.scanEntered.await(1,TimeUnit.SECONDS),"CT40 write is queued independently");
        check(c.stats.lastWriteThread.equals("route-observations"),"CT40 writes use the dedicated queue");
        c.stats.releaseScan.countDown();awaitWrites();
        fixed.routeSession++;
        observe(c,fixed,mine,v,hd,1);
        check(JOURNAL.review(c,mine,cnet).length()==2,"CT40 new prepare on the same player creates a new observation");
        String beforeBoot=JOURNAL.network(c);
        java.lang.reflect.Field boot=JOURNAL.class.getDeclaredField("boot");boot.setAccessible(true);
        android.provider.Settings.Global.bootCount++;boot.set(null,null);
        String afterBoot=JOURNAL.network(c);
        check(!beforeBoot.equals(afterBoot) && JOURNAL.review(c,mine,afterBoot).length()==0,
                "CT40 reused netId after reboot cannot read prior connection observations");
        android.provider.Settings.Global.bootCount=-1;boot.set(null,null);
        String processBucket=JOURNAL.network(c);
        check(!processBucket.equals(afterBoot) && processBucket.equals(JOURNAL.network(c)),
                "CT40 unavailable boot counter uses stable process bucket");
        System.out.println("CT40 comparison: cold=original, measured=hd, other-wifi=original, reset=original");
"""

def run(tv):
    package = 'com.cloud.movie' + ('.tv' if tv else '')
    project = 'android-tv' if tv else 'android-mobile'
    journal = 'TvRouteHistory' if tv else 'MobileLineJournal'
    source = ROOT / project / 'src/main/java' / package.replace('.', '/')
    checks = CHECKS.replace('JOURNAL', journal).replace('OBSERVE', 'sample' if tv else 'observe')
    expired = ('new JSONObject().put("t",now-15L*86400000).put("k",1).put("line","expired-marker")'
               if tv else 'new JSONArray().put(now-15L*86400000).put(1).put(-1).put(-1).put("").put("").put(0).put(-1).put("expired-marker")')
    cases = CT40.replace('JOURNAL', journal).replace('OBSERVE', 'sample' if tv else 'observe')
    cases = cases.replace('EXPIRED_ROW', expired).replace('ROUTE_SCREEN', 'TvRouteScores' if tv else 'MobileRouteScores')
    order = ('TvRouteHistory.prioritize(recovery,mine,episodes,sourceEp,episodes.lines)' if tv else
             'MobileLineJournal.ranked(recovery,mine,episodes,firstRoute,sourceEp,episodes.lines)')
    cases = cases.replace('RECOVERY_ORDER', order)
    checks = checks.replace('CT40', cases).replace('EXTRA', '' if tv else RACE)
    jar = ensure_json_jar()
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        for key, code in ANDROID.items():
            path = folder / 'android' / (key + '.java')
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('package android.' + path.parent.name + ';\n' + code, encoding='utf8')
        (folder / 'Checks.java').write_text('package ' + package + ';\n' + FIXTURES + checks, encoding='utf8')
        files = [*folder.rglob('*.java'), ROOT / 'shared/java/com/pilipala/source/PlaybackRouteStats.java',
                 ROOT / 'shared/java/com/pilipala/source/PluginResponse.java',
                 source / (journal + '.java'), source / 'SourcePreferences.java', source / 'PlaybackLineSelection.java',
                 source / ('TvRouteScores.java' if tv else 'MobileRouteScores.java')]
        if not tv:
            files.append(source / 'CuratedSourceRace.java')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, '-cp', str(jar), *map(str, files)], check=True)
        subprocess.run(['java', '-cp', tmp + os.pathsep + str(jar), package + '.Checks'], check=True)


if __name__ == '__main__':
    run(False)
    run(True)
