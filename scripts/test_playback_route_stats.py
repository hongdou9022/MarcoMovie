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
        public boolean contains(String k){return rows.containsKey(k);}
        public String getString(String k,String d){return rows.getOrDefault(k,d);}
        public java.util.Map<String,?> getAll(){return new java.util.HashMap<>(rows);}
        public Editor edit(){return new Editor();}
        public class Editor {
            public Editor putString(String k,String v){rows.put(k,v);return this;}
            public Editor remove(String k){rows.remove(k);return this;}
            public void apply(){}
        }
    }""",
    "net/ConnectivityManager": """public class ConnectivityManager {
        public boolean metered;
        public boolean isActiveNetworkMetered(){return metered;}
        public NetworkInfo getActiveNetworkInfo(){return new NetworkInfo();}
    }""",
    "net/NetworkInfo": """public class NetworkInfo {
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
    boolean available(Cms.Site s){return true;}
    boolean isTvDevice(){return false;}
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
    static class Episode { String name="正片", url="episode"; }
    static class Line {
        String name;
        List<Episode> episodes = Arrays.asList(new Episode());
        Line(String n){name=n;}
        String rawName(){return name;}
    }
}
class MoviePlayer {
    long delay;
    int size, pos=1200;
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
class PlaybackLineSelection { static String lineKey(Cms.Line line){return line.name;} }
class MobileDownloads { static final String DOWNLOAD_SITE_KEY="download"; }
class Prefs { static final String PREFERRED_SITE="site", SELECTED_SITE="selected", PREFERRED_LINE="line"; }
class PlaybackLineRules {
    static JSONObject loadRuleForSite(MainActivity a,Cms.Site site){return null;}
    static int preferredLineIndex(List<Cms.Line> lines,JSONObject rule){return -1;}
    static boolean matchesLine(Cms.Line l,String name){return name.equals(l.name);}
}
class NetdiskStore {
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
    static void observe(MainActivity a,MoviePlayer p,Cms.Site site,Cms.Video v,Cms.Line line,int kind){
        JOURNAL.OBSERVE(a,p,site.key,v.id,line,"正片",kind);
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
        JOURNAL.unresolved(a,other,v,original,original.episodes.get(0));
        check(SourcePreferences.lineIndex(a,other,v)==1,"empty parser result demotes failed line");
        Map<String,?> before=a.stats.getAll();
        observe(a,new MoviePlayer(150,2160),new Cms.Site("live"),v,original,1);
        observe(a,new MoviePlayer(150,2160),new Cms.Site("download"),v,original,1);
        check(a.stats.getAll().equals(before),"live and downloads excluded");
        SharedPreferences store=new SharedPreferences();
        for(int i=0;i<512;i++) store.edit().putString("entry"+i,"[]").apply();
        PlaybackRouteStats.save(store,"new-route","new-site",now,clear);
        check(store.getAll().size()==512 && store.contains("new-route") && store.contains("new-site"),"bounded keys");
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
        }finally{coordinator.shutdownNow();pool.shutdownNow();}
"""


def run(tv):
    package = 'com.cloud.movie' + ('.tv' if tv else '')
    project = 'android-tv' if tv else 'android-mobile'
    journal = 'TvRouteHistory' if tv else 'MobileLineJournal'
    source = ROOT / project / 'src/main/java' / package.replace('.', '/')
    checks = CHECKS.replace('JOURNAL', journal).replace('OBSERVE', 'sample' if tv else 'observe')
    checks = checks.replace('EXTRA', '' if tv else RACE)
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
                 source / (journal + '.java'), source / 'SourcePreferences.java']
        if not tv:
            files.append(source / 'CuratedSourceRace.java')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, '-cp', str(jar), *map(str, files)], check=True)
        subprocess.run(['java', '-cp', tmp + os.pathsep + str(jar), package + '.Checks'], check=True)


if __name__ == '__main__':
    run(False)
    run(True)
