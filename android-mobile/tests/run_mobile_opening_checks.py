"""Exercise the mobile v2 writer against an in-memory outbox, source snapshot and server."""
from pathlib import Path
import os
import subprocess
import tempfile
from java_dependencies import ensure_json_jar

base = Path(__file__).resolve().parents[1] / 'src/main/java/com/cloud/movie'
src = (base / 'ViewingLibrary.java').read_text('utf8')
jar = ensure_json_jar()


def methods(start, end):
    at = src.index(start)
    return src[at:src.index(end, at+len(start))].replace('SharedPreferences.Editor', 'Store')


writer = ''.join([
    methods('    private String key(', '    private static Map<String, JSONObject> managed'),
    methods('    private static String cardKey(', '    // Save the intent'),
    methods('    private static JSONObject sampleRow(', '    private void schedule('),
    methods('    private static final class Rejected ', '    private JSONObject request('),
    methods('    private void consume(', '    private static volatile ManagedResumeBindings'),
    methods('    private static boolean plainActive(', '    private String knownSeries('),
    methods('    private JSONObject envelope(', '    /** Called only'),
    methods('    private static final class IdentityHold ', '    // One bounded'),
    methods('    private void shapeV2(', '    private void negotiate('),
    methods('    private long seq;', '    private static void sortProjectedCards('),
])
available = methods('        Set<String> availableSites = new HashSet<>();', '        check();')
fixture = r'''
package com.cloud.movie;
import java.io.*;
import java.util.*;
import org.json.*;

class OpeningProbe {
 static class WorkerPreferences { static boolean persist(Store edit){return edit.commit();} }
    static class Store extends HashMap<String,Object> {
        Store edit(){return this;} boolean commit(){return true;} void apply(){}
        Map<String,?> getAll(){return this;}
        Store putString(String k,String v){put(k,v);return this;}
        Store putLong(String k,long v){put(k,v);return this;}
        Store putBoolean(String k,boolean v){put(k,v);return this;}
        Store remove(String k){super.remove(k);return this;}
        String getString(String k,String d){return (String)getOrDefault(k,d);}
        boolean getBoolean(String k,boolean d){return (boolean)getOrDefault(k,d);}
        long getLong(String k,long d){return (long)getOrDefault(k,d);}
    }
    class Cursor implements AutoCloseable {
        boolean visited;
        boolean moveToFirst(){return source!=null;}
        boolean moveToNext(){if(visited)return false;visited=true;return moveToFirst();}
        String getString(int i){return source.toString();}
        long getLong(int i){return 7;}
        public void close(){}
    }
    Cursor rawQuery(String sql,String[] args){return new Cursor();}
    OpeningProbe db=this;
    static class MobileOriginCredits {static JSONObject get(Object a,String s,String i){return new JSONObject();}}
    static class WatchHistory {static String writingAnchor(){return "";}}
    static class HistoryResumeMatcher {static int extractSeasonNumber(String s){return 2;}}
    static class Observation {String owner,media,id,site;}
    Observation observation;
    Object a;
    boolean enabled(){return true;} long cursor(){return 10;}
    boolean ownsSample(JSONObject r,boolean single){return false;}
    String sampleKey(String site,String id){return "unused";}
    String anchorKey(String key){return key;}
    void noteOwnCheckpoint(Store e,JSONObject op,long revision){}
    void pages(boolean full,JSONObject response){} void schedule(long delay){} void refresh(boolean full){}
    String knownSeries(JSONObject r){return "";}
    String editionOption(String line,String vod){return "selection";}
    JSONObject manageBatch(String name,JSONObject item){throw new AssertionError();}
    void recordEdition(JSONObject r){if(wireVersion==2)r.put("cloudEdition",edition);}
    String playbackEdition(OpeningProbe db,String line,String id,String hint){return edition;}
    void stampSource(JSONObject event,JSONObject r)throws Exception{
        if(wireVersion!=2)return;
        event.put("capturedSource",source==null?"":"bound").put("capturedSourceRevision",source==null?0:7);
        if(source!=null){
            event.put("capturedMedia","known").put("capturedEpisode",scoped("line","v",edition,r).getString("_target"));
            if(mapped)event.put("mapped",true);
        }
    }
    JSONObject find(String kind,String ref){
        if(kind.equals("progress")&&ref.equals(existing))return new JSONObject().put("_rev",7);
        return null;
    }
    JSONObject request(String path,JSONObject req)throws Exception{
        if(reject)throw new Rejected(409,"{\"error\":\"conflict\"}");
        if(lost)throw new IOException("connection lost");
        return new JSONObject().put("receipt",new JSONObject().put("batchId",req.getString("batchId"))
            .put("deviceSeq",req.getLong("deviceSeq")).put("appliedRevision",11));
    }
    final Store raw=new Store();
    final Object writeLock=raw;
    final Map<String,Long> seeks=new HashMap<>();
    final String owner="qa",device="pad",prefix="ct@qa@ct_",site=prefix+"line",setting="qa.",pending=setting+"edit.";
    final String PROCESS="opening-probe";
    final long generation=1;
    final String pk=pending+key("progress",site,"v")+".ep-2";
    String hk,edition="main",existing="";
    int wireVersion=2;
    boolean mapped,reject,lost;
    JSONObject source;
    int checks;
    void must(boolean ok,String label){if(!ok)throw new AssertionError(label);checks++;}
    static final class Cms {
        static final class Site {
            String key;
            String[] alternateKeys;
            boolean managed;
            Site(String key,boolean managed,String alias) {
                this.key=key;this.managed=managed;this.alternateKeys=new String[]{alias};
            }
        }
        static final class Config {final List<Site> sites=new ArrayList<>();}
    }
    static final class CloudTvManagedSites {static boolean tagged(Cms.Site site){return site.managed;}}
    static final class LocalCatalogue {
        Cms.Config config=new Cms.Config();
        boolean available(Cms.Site site){return !site.key.endsWith("_disabled");}
    }
    void checkAvailableSources(){
        LocalCatalogue a=new LocalCatalogue();
        a.config.sites.add(new Cms.Site(prefix+"now",true,"ct_previous"));
        a.config.sites.add(new Cms.Site("ct@another@ct_now",true,"ct_foreign"));
        a.config.sites.add(new Cms.Site(prefix+"legacy",false,"ct_unsigned"));
        a.config.sites.add(new Cms.Site(prefix+"disabled",true,"ct_hidden"));
''' + available + r'''
        must(availableSites.contains(prefix+"now") && availableSites.contains(prefix+"previous"),
             "retired primary remains available under its original account and line ID");
        must(!availableSites.contains(prefix+"ct_previous"),"no duplicate ct_ in projected aliases");
        must(!availableSites.contains(prefix+"foreign")&&!availableSites.contains(prefix+"unsigned")
             &&!availableSites.contains(prefix+"hidden"), "only visible, current-owner managed aliases");
    }
    void queue(String mode)throws Exception{
        source=null;raw.clear();reject=lost=false;existing="";
        wireVersion=mode.equals("legacy")?1:2;
        mapped=mode.equals("mapped");
        edition=mapped?"other-cut":"main";
        JSONObject r=new JSONObject().put("site",site).put("id","v").put("episode","第2集").put("title","Local")
            .put("duration",90000).put("position",1500);
        if(mode.equals("bound")||mapped){
            source=new JSONObject().put("sourceId","bound").put("mediaId","known").put("editionId",edition);
            if(mapped){
                r.put("cloudMedia","known");
                source.put("mapping",new JSONObject().put("mode","explicit").put("exceptions",
                    new JSONArray().put(new JSONObject().put("from","2").put("to","s02-e005"))));
            }
        }
        hk=pending+key("history",site,mapped?"v\nknown":"v");
        for(String k:new String[]{"history","progress"})stage(raw,k,r,false,10,wireVersion==2?"opening-a":null);
    }
    JSONObject queued(String name){return new JSONObject(raw.getString(name,null));}
    JSONObject front()throws Exception{return prepare(hk,queued(hk));}
    JSONObject flight()throws Exception{return combineTransition(front());}
    JSONArray ops(JSONObject f){return f.getJSONObject("request").getJSONArray("operations");}
    void separate(String label)throws Exception{
        must(!flight().has("secondaries")&&raw.containsKey(hk)&&raw.containsKey(pk),label);
    }
    void check()throws Exception{
        for(String mode:new String[]{"fresh","bound","mapped"}){
            queue(mode);
            JSONObject f=flight();
            JSONArray batch=ops(f);
            must(batch.length()==(source==null?4:2)&&transitionStillPending(f),mode);
            JSONObject h=batch.getJSONObject(batch.length()-2),p=batch.getJSONObject(batch.length()-1);
            must("history.update".equals(h.getString("type"))&&"progress.update".equals(p.getString("type"))
                &&p.getLong("positionMs")==1500&&p.getLong("baseRevision")==0&&p.getLong("observedRevision")==10
                &&"tick".equals(p.getString("intent"))&&p.getLong("sessionSeq")==1,"first tick");
            must(h.getString("mediaId").equals(p.getString("mediaId"))&&edition.equals(p.getString("editionId"))
                &&(mapped?"s02-e005":"ep-2").equals(p.getString("episodeId")),"mapped episode");
            if(source==null)must(batch.getJSONObject(0).getString("mediaId").equals(p.getString("mediaId"))
                &&h.getInt("sourceOpIndex")==1&&p.getInt("sourceOpIndex")==1&&!p.has("sourceId"),"shared new source");
            else must("bound".equals(p.getString("sourceId"))&&p.getLong("sourceRevision")==7&&!p.has("sourceOpIndex"),"existing source");
            must(!f.getJSONObject("request").toString().contains("opening-a"),"local markers stay local");
            String serialized=f.toString();
            raw.putString(setting+"flight",serialized);
            lost=true;
            try{send(f);throw new AssertionError("missing network error");}catch(IOException expected){}
            must(serialized.equals(raw.get(setting+"flight")),"retain exact flight");
            lost=false;send(queued(setting+"flight"));
            must(!raw.containsKey(pk)&&!raw.containsKey(hk)&&!raw.containsKey(setting+"flight")
                &&p.getString("playSessionId").equals(raw.get(setting+"play."+pk))&&!raw.containsKey(setting+"play."+hk)
                &&raw.getLong(setting+"own."+pk,0)==11&&raw.getLong(setting+"own."+hk,0)==11,"receipt");
        }
        queue("legacy");separate("v1 unchanged");
        queue("mapped");existing="known\nother-cut\ns02-e005";separate("prior checkpoint");
        for(String k:new String[]{"remove","local","seek","explicit","conflict","resumeAnchor","opening","observed",
                "capturedMedia","capturedSource","capturedSourceRevision","capturedEpisode","mapped"}){
            queue("bound");raw.putString(pk,queued(pk).put(k,true).toString());separate(k);
        }
        for(String k:new String[]{"site","id","episode","index","cloudEdition","cloudMedia","trialMedia","duration","position",
            "title","originProfile","tmdbKey","doubanId"}){
            queue("fresh");JSONObject p=queued(pk);p.getJSONObject("row").put(k,"changed");raw.putString(pk,p.toString());separate(k);
        }
        for(int pos:new int[]{0,90000}){
            queue("fresh");
            for(String k:new String[]{pk,hk}){JSONObject e=queued(k);e.getJSONObject("row").put("position",pos);raw.putString(k,e.toString());}
            separate("zero or complete");
        }
        for(String key:new String[]{"mediaId","editionId","vodId","lineId"}){
            queue("fresh");JSONObject f=front();ops(f).getJSONObject(1).put(key,"different");
            must(!combineTransition(f).has("secondaries"),"mismatched bind "+key);
        }
        for(String key:new String[]{"episodeId","sourceOpIndex","mediaId","sourceId"}){
            queue("fresh");JSONObject f=front();ops(f).getJSONObject(2).put(key,"different");
            must(!combineTransition(f).has("secondaries"),"mismatched history "+key);
        }
        queue("fresh");raw.remove(pk);must(!flight().has("secondaries"),"no durable progress");
        queue("mapped");JSONObject moved=front().put("name",pending+key("history",site,"v"));
        must(!combineTransition(moved).has("secondaries"),"unscoped mapped history");
        queue("fresh");JSONObject f=flight();reject=true;
        raw.putString(setting+"flight",f.toString());send(f);
        must(!raw.containsKey(setting+"flight"),"rejected flight released");
        separate("retry individual history first");
        queue("bound");f=flight();
        stage(raw,"progress",queued(pk).getJSONObject("row").put("position",3800),false,10,"another");
        must(!transitionStillPending(f)&&!queued(pk).has("opening"),"later event cancels pairing");
        send(f);must(raw.containsKey(pk)&&!raw.containsKey(hk),"ack retains later change");
        queue("fresh");f=flight();
        stage(raw,"history",queued(hk).getJSONObject("row").put("episode","第3集"),false);
        send(f);must(raw.containsKey(hk)&&!raw.containsKey(pk),"ack retains newer history");
        queue("bound");
        String prev=pending+key("progress",site,"v")+".ep-1";
        stage(raw,"progress",queued(pk).getJSONObject("row").put("episode","第1集").put("position",90000),false);
        raw.putString(prev,queued(prev).put("at",queued(hk).getLong("at")-1).toString());
        f=combineTransition(prepare(prev,queued(prev)));must(ops(f).length()==3,"existing transition");
        send(f);
        must(ops(f).getJSONObject(0).getString("playSessionId").equals(raw.get(setting+"play."+prev))
            &&ops(f).getJSONObject(2).getString("playSessionId").equals(raw.get(setting+"play."+pk)),"transition sessions");
        System.out.println("PASS mobile v2 opening, "+checks+" checks");
    }
    public static void main(String[] args)throws Exception{
        OpeningProbe probe=new OpeningProbe();
        probe.checkAvailableSources();
        probe.check();
    }
'''
with tempfile.TemporaryDirectory() as temp:
    path = Path(temp)/'OpeningProbe.java'
    path.write_text(fixture+writer+'}\n', encoding='utf8')
    deps = [base / (name+'.java') for name in ('MobileEpisodeBatch','LibraryWire','MobileEpisodeScope',
                                               'MobileHistorySelection','MobileViewingEvent','MobileViewingReceipt')]
    subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',temp,str(path),*map(str,deps)], check=True)
    subprocess.run(['java','-cp',os.pathsep.join([temp,str(jar)]),'com.cloud.movie.OpeningProbe'], check=True)
