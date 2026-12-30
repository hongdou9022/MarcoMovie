"""Replay Android journal, conflict decisions, receipt handling and v1 resume.

Two separate JVMs exchange synthetic account snapshots through an isolated file.
The Android preferences, UI, SQLite and transport boundaries are in memory.
"""
import json
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

PROBE = r'''
import java.util.*;
import java.io.*;
import java.nio.file.*;
import org.json.*;

class ViewingLibrary {
    static int checks;
    static void must(boolean ok,String label){checks++;if(!ok)throw new AssertionError(label);}
    static final String PROCESS="synthetic";
    final String owner="same-account",prefix="ct@"+owner+"@ct_",site=prefix+"line",id="vod";
    final String setting="library."+owner+".",pending=setting+"edit.",device="DEVICE";
    final String pk=pending+key("progress",site,id)+".ep-1",sk=sampleKey(site,id);
    String selected="main";
    int wireVersion=1;
    long generation=8,revision=15;
    boolean mismatch;
    static JSONObject mirror;
    JSONObject favorite,history;
    long cursor(){return revision;}
    void check(){}
    boolean enabled(){return true;}
    boolean quarantine(JSONObject row){return false;}
    void schedule(long delay){}
    static class Prefs {static final String FAVORITES="favorites",WATCH_HISTORY="history";}
    static class SharedPreferences {
        Map<String,Object> state=new HashMap<>();
        Map<String,?> getAll(){return new HashMap<>(state);}
        boolean contains(String k){return state.containsKey(k);}
        String getString(String k,String d){return (String)state.getOrDefault(k,d);}
        long getLong(String k,long d){return (long)state.getOrDefault(k,d);}
        int getInt(String k,int d){return (int)state.getOrDefault(k,d);}
        boolean getBoolean(String k,boolean d){return (boolean)state.getOrDefault(k,d);}
        Editor edit(){return new Editor();}
        class Editor {
            Map<String,Object> delta=new HashMap<>();
            Editor remove(String k){delta.put(k,null);return this;}
            Editor putString(String k,String v){delta.put(k,v);return this;}
            Editor putBoolean(String k,boolean v){delta.put(k,v);return this;}
            Editor putLong(String k,long v){delta.put(k,v);return this;}
            void apply(){delta.forEach((k,v)->{if(v==null)state.remove(k);else state.put(k,v);});}
        }
    }
    static class WorkerPreferences {static boolean persist(SharedPreferences.Editor ed){ed.apply();return true;}}
    static class Queue {void execute(Runnable r){r.run();}void post(Runnable r){r.run();}}
    static class WatchHistory {
        static final int LIMIT=100;
        static final Queue STORAGE_EXECUTOR=new Queue();
        static boolean boundary;
        static boolean atPlaybackBoundary(){return boundary;}
        static boolean atUserSeek(){return false;}
        static boolean atRemoteSeek(){return false;}
        static String writingAnchor(){return null;}
        static String currentCheckpoint(){return null;}
        static class Entry {int position;String tvCheckpoint;}
    }
    static class MainActivity {
        ViewingLibrary library;
        SharedPreferences prefs=new SharedPreferences();
        Object current=new Object();boolean privateMode;
        Queue ui=new Queue();
        File getNoBackupFilesDir(){return new File(".");}
        void toast(String ignored){}
    }
    static class Dialog {
        interface Click {void choose(Object d,int which);}
        static Click shown;
        Dialog(MainActivity a){}
        Dialog setTitle(String s){return this;}
        Dialog setMessage(String s){return this;}
        Dialog setItems(String[] items,Click c){shown=c;return this;}
        Dialog setNegativeButton(String label,Click c){return this;}
        Dialog setPositiveButton(String label,Click c){shown=c;return this;}
        void show(){}
    }
    interface Write {void run()throws Exception;}
    void localEdit(Write w,Runnable saved,Runnable failed){try{w.run();}catch(Exception e){throw new AssertionError(e);}}
    void saveChoice(Write w,Runnable updated,String error){localEdit(w,null,null);}
    void afterHistory(Runnable r){r.run();}
    void runAndNotify(Runnable r){}
    boolean currentScreen(Object screen){return a.current==screen;}
    final MainActivity a=new MainActivity();
    final SharedPreferences raw=new SharedPreferences();
    final Object writeLock=raw;
    static final Map<String,Long> seeks=new HashMap<>();
    static final long REMOTE_SEEK_QUIET_MS=1250L;
    static class MobileOriginCredits {static JSONObject get(Object a,String s,String id){return new JSONObject();}}
    static class TvOriginEvidence extends MobileOriginCredits {}
    static class IdentityHold extends Exception {IdentityHold(String s){super(s);}}
    static class Observation {String owner,media,site,id;}
    Observation observation;
    static class HistoryResumeMatcher {static int extractSeasonNumber(String s){throw new AssertionError();}}
    static class Cursor implements AutoCloseable {
        boolean moveToFirst(){return true;} boolean moveToNext(){return false;}
        String getString(int i){return mirror.toString();}long getLong(int i){return mirror.getLong("_rev");}
        public void close(){}
    }
    static class SQLiteDatabase implements AutoCloseable {
        static final int OPEN_READONLY=1;
        static SQLiteDatabase openDatabase(String path,Object factory,int flags){return new SQLiteDatabase();}
        Cursor rawQuery(String query,String[] args){
            must(query.contains("JOIN entity p")&&args[0].equals("ep-1")&&args[1].equals("line\nvod\nmain"),
                "unexpected SQLite read or different episode");
            return new Cursor();
        }
        public void close(){}
    }
    SQLiteDatabase db=new SQLiteDatabase();
    String playbackEdition(SQLiteDatabase db,String line,String vod,String hint){return selected;}
    static String[] localTarget(ViewingLibrary lib,SQLiteDatabase db,String source,String name,String ep){throw new AssertionError();}
    String historyOwner(JSONObject row){throw new AssertionError();}
    boolean selectedOwner(String line,String id,String m,String ed,String ep){throw new AssertionError();}
    boolean plainActive(JSONObject binding){return true;}
    String knownSeries(JSONObject row){throw new AssertionError();}
    String editionOption(String line,String id){return "edition";}
    JSONObject manageBatch(String name,JSONObject item){throw new AssertionError();}
    JSONObject favoriteBinding(String l,String v,String e){return scoped(l,v,e,new JSONObject());}
    JSONObject scoped(String line,String id,String edition,JSONObject row){
        return new JSONObject().put("sourceId","source").put("_rev",3).put("mediaId","show")
                .put("_target","s01-e1").put("editionId",edition);
    }
    void recordEdition(JSONObject row){}
    void stampSource(JSONObject event,JSONObject row){
        if(wireVersion==2)event.put("capturedSource","source").put("capturedSourceRevision",3)
                .put("MEDIA_FIELD",row.optString("cloudMedia","show"))
                .put("TARGET_FIELD",row.optString("cloudMedia","show").equals("show")?"s01-e1":"s02-e1");
    }
    void shapeV2(JSONArray ops,JSONObject source,JSONObject row,long observed){}
    JSONObject find(String kind,String ref){
        if(kind.equals("source"))return scoped("line",id,"main",new JSONObject());
        if(kind.equals("favorite")&&ref.equals("show"))return favorite;
        if(kind.equals("history")&&ref.equals("show"))return history;
        if(kind.equals("progress")&&ref.equals("show\nmain\nep-1"))return mirror;
        return null;
    }
    JSONObject envelope(long cursor,long seq,JSONArray ops)throws Exception{return LibraryWire.batch(cursor,seq,ops);}
    void noteOwnCheckpoint(SharedPreferences.Editor editor,JSONObject op,long rev){}
    void refresh(boolean full){throw new AssertionError();}
    boolean offline;
    JSONObject accepted,reply;
    JSONObject request(String path,JSONObject request)throws Rejected,IOException{
        must(path.equals("me/library/sync"),"transport escaped synthetic sync");
        if(offline)throw new IOException("offline");
        if(accepted!=null){
            must(accepted.similar(request),"retry changed the accepted batch");
            return new JSONObject(reply.toString());
        }
        JSONObject receipt=new JSONObject().put("batchId",mismatch?"wrong":request.getString("batchId"))
                .put("deviceSeq",request.getLong("deviceSeq")).put("appliedRevision",revision+1);
        return new JSONObject().put("receipt",receipt).put("op",request.getJSONArray("operations").getJSONObject(0));
    }
    void pages(boolean snapshot,JSONObject reply){
        if(mismatch)return;
        if(accepted!=null && revision==reply.getJSONObject("receipt").getLong("appliedRevision"))return;
        JSONObject op=reply.getJSONObject("op");
        must("show".equals(op.getString("mediaId")),"wrong subject");
        if(op.getString("type").startsWith("progress.")){
            if("ep-2".equals(op.getString("episodeId"))){revision++;return;}
            must("main".equals(op.getString("editionId"))&&"ep-1".equals(op.getString("episodeId")),
                    "unconfirmed target reached transport");
            mirror=new JSONObject(op.toString()).put("_rev",++revision);
        }else{
            revision++;
            switch(op.getString("type")){
                case "favorite.add": favorite=op.put("_rev",revision);break;
                case "favorite.remove": favorite=null;break;
                case "history.update": history=op.put("_rev",revision);break;
                case "history.remove": history=null;break;
                default: throw new AssertionError("unexpected event "+op);
            }
        }
    }
    JSONObject row(int episode,int position){
        return new JSONObject().put("site",site).put("id",id).put("title","合成剧集").put("episode","第"+episode+"集")
                .put("position",position).put("duration",90000).put("updated",position+1000)
                .put("cloudMedia","show").put("cloudEdition","main");
    }
    JSONObject get(String key){return new JSONObject(raw.getString(key,"{}"));}
    void save(JSONObject previous,JSONObject next,boolean boundary){
        WatchHistory.boundary=boundary;
        SharedPreferences.Editor ed=raw.edit();
        record(a,owner,ed,Prefs.WATCH_HISTORY,new JSONArray().put(previous),new JSONArray().put(next));
        ed.apply();
    }
    boolean held(int pos,String media){
        for(String k:raw.state.keySet())if(k.startsWith(setting+"retained.")){
            JSONObject r=get(k).getJSONObject("row");
            if(r.getInt("position")==pos&&media.equals(r.getString("cloudMedia")))return true;
        }
        return false;
    }
    void reset(int wire)throws Exception{
        a.library=this;raw.state.clear();wireVersion=wire;selected="main";revision=15;seq=0;
        favorite=null;history=null;
        raw.state.put(setting+"wire",wire);
        mirror=new JSONObject().put("mediaId","show").put("episodeId","ep-1").put("editionId","main")
                .put("positionMs",63000).put("durationMs",90000).put("playSessionId","peer")
                .put("sessionSeq",2).put("_rev",12);
        SharedPreferences.Editor editor=raw.edit();stage(editor,"progress",row(1,24000),false,10,null);editor.apply();
        raw.state.put(pk,get(pk).put("conflict","另一设备有更新").toString());
    }
    void choose(int action){
        progressChoices(null);Dialog.shown.choose(null,0);Dialog.shown.choose(null,action);
    }
    void receipt(String key,boolean lost)throws Exception{
        JSONObject f=prepare(key,get(key));must(f!=null,"missing flight");
        String serialized=f.toString();raw.state.put(setting+"flight",serialized);
        if(lost){
            mismatch=true;
            try{send(f);throw new AssertionError("wrong receipt accepted");}catch(IOException expected){}
            must(raw.contains(key)&&serialized.equals(raw.getString(setting+"flight",null)),"bad receipt consumed decision");
            mismatch=false;
        }
        send(get(setting+"flight"));
        must(!raw.contains(setting+"flight"),"receipt did not release flight");
    }
    void run()throws Exception{
        reset(1);
        JSONObject shared=new JSONObject().put("ep","ep-1").put("row",row(1,41000)).put("observed",13);
        raw.state.put(sk,shared.toString());
        save(row(1,41000),row(2,1500),true);
        must(!raw.contains(sk)&&held(41000,"show"),"legacy sample discarded when second episode opened");
        receipt(pending+key("progress",site,id)+".ep-2",false);
        must(held(41000,"show")&&get(pk).has("conflict"),"legacy sample or conflict lost on receipt");
        reset(1);
        for(int tick=0;tick<620;tick++)save(row(1,24000+tick),row(1,24001+tick),false);
        must(held(24620,"show")&&raw.state.keySet().stream().filter(k->k.startsWith(setting+"retained.")).count()==1,
                "one retained position per target, not per callback");
        for(boolean timer:new boolean[]{false,true}){
            reset(1);String frozen=raw.getString(pk,null);
            save(row(1,24000),row(1,41000),!timer);
            must(frozen.equals(raw.getString(pk,null))&&held(41000,"show"),"later sample replaced disputed event");
            save(row(1,41000),row(2,1500),true);
            must(held(41000,"show")&&frozen.equals(raw.getString(pk,null)),"switch discarded previous checkpoint");
            String second=pending+key("progress",site,id)+".ep-2";
            must(get(second).getJSONObject("row").getInt("position")==1500,"episode two blocked");
            receipt(second,false);
            must(held(41000,"show")&&frozen.equals(raw.getString(pk,null))&&!raw.contains(second),"episode two receipt consumed episode one");
        }
        for(int action:new int[]{0,2,1}){
            reset(1);
            // Legacy builds used the shared active slot even while this episode was disputed.
            JSONObject active=new JSONObject().put("ep","ep-1").put("row",row(1,41000))
                    .put("observed",13).put("process",PROCESS).put("gen",generation);
            raw.state.put(sk,active.toString());
            choose(action);
            int expected=action==0?63000:action==1?24000:0;
            must(held(41000,"show")&&!raw.contains(sk),"choice erased or reused 41-second sample");
            must(resume(a,site,id,"第1集",0)==expected,"v1 resume ignored explicit choice");
            if(action!=0){
                String frozen=raw.getString(pk,null);
                JSONObject later=row(1,47000).put("cloudEdition","cut").put("cloudMedia","other-season");
                save(row(1,41000),later,true);submitCurrentSample();
                must(frozen.equals(raw.getString(pk,null))&&held(47000,"other-season"),"decision crossed target");
                receipt(pk,true);
                if(action==1){
                    must(get(pk).optBoolean("awaitingPosition")&&!get(pk).has("explicit"),"takeover lost follow-up state");
                    String follow=raw.getString(pk,null);
                    save(later,new JSONObject(later.toString()).put("position",49000),true);
                    must(follow.equals(raw.getString(pk,null)),"second phase replaced by other season");
                    receipt(pk,false);
                }
            }
            must(!raw.contains(pk)&&resume(a,site,id,"第1集",0)==expected,"post-receipt resume replaced decision");
            must(held(41000,"show"),"ack erased retained checkpoint");
        }
        for(int action:new int[]{1,2}){
            reset(2);choose(action);String chosen=raw.getString(pk,null);
            JSONObject next=row(1,41000).put("cloudEdition","cut").put("cloudMedia","other-season");
            save(row(1,24000),next,true);submitCurrentSample();
            must(chosen.equals(raw.getString(pk,null))&&held(41000,"other-season"),"offline decision moved to a new target");
            selected="cut";
            try{prepare(pk,get(pk));throw new AssertionError("remap accepted");}catch(IdentityHold expected){}
            must(chosen.equals(raw.getString(pk,null)),"edition mismatch rewrote selection");
        }
        reset(1);
        String history=pending+key("history",site,id),pin=pending+key("pin",site,id);
        String dispute=get(pk).put("type","history").toString();
        raw.state.put(history,dispute);
        save(row(1,24000),row(2,1000),true);
        must(dispute.equals(raw.getString(history,null)),"background history overwrote conflict");
        String pinned=get(pk).put("type","pin").toString();
        raw.state.put(pin,pinned);
        SharedPreferences.Editor e=raw.edit();
        record(a,owner,e,Prefs.FAVORITES,new JSONArray().put(row(1,1)),new JSONArray());e.apply();
        must(pinned.equals(raw.getString(pin,null)),"removing favorite silently resolved pin dispute");
    }
    void cardRoundTrip(boolean add)throws Exception{
        JSONObject card=row(1,24000);
        for(String kind:new String[]{"favorite","history"}){
            String key=pending+key(kind,site,id);
            SharedPreferences.Editor editor=raw.edit();
            stage(editor,kind,card,!add,revision,null);editor.apply();
            receipt(key,false);
            must(!raw.contains(key)&&(find(kind,"show")!=null)==add,"wrong card state after "+kind+" receipt");
        }
    }
    // A later edit can replace either member while an opening batch waits for its receipt.
    void openingReceipt(boolean replaceTick)throws Exception{
        reset(2);
        raw.state.remove(pk);mirror=null;
        String hk=pending+key("history",site,id),opening=LibraryWire.uuid();
        SharedPreferences.Editor ed=raw.edit();
        for(String kind:new String[]{"history","progress"})
            must(stage(ed,kind,row(1,1200),false,revision,opening),"opening not queued");
        ed.apply();
        JSONObject flight=prepare(hk,get(hk));
        JSONArray ops=flight.getJSONObject("request").getJSONArray("operations");
        // The fixture has one synthetic binding and no v2 source database.
        ops.getJSONObject(0).put("sourceId","source").put("sourceRevision",3);
        combineOpening(flight,flight.getJSONObject("item"),ops);
        must(ops.length()==2&&flight.getJSONArray("secondaries").length()==1,"opening not combined");
        raw.state.put(setting+"flight",flight.toString());
        String replaced=replaceTick?pk:hk;
        ed=raw.edit();
        must(stage(ed,replaceTick?"progress":"history",row(1,5300),false),"replacement not queued");
        ed.apply();
        String newer=raw.getString(replaced,null);
        send(get(setting+"flight"));
        must(newer.equals(raw.state.get(replaced))&&!raw.contains(replaceTick?hk:pk),
                "opening receipt crossed pending stamps");
        must(raw.getLong(setting+"own."+hk,-1)==16&&raw.getLong(setting+"own."+pk,-1)==16
                &&ops.getJSONObject(1).getString("playSessionId").equals(raw.state.get(setting+"play."+pk))
                &&!raw.contains(setting+"play."+hk)&&!raw.contains(setting+"flight"),"opening receipt ownership");
    }
    // Use the same edits on each platform. Keep the platform's distinct captured identity fields.
    JSONObject boundaries()throws Exception{
        openingReceipt(false);
        openingReceipt(true);
        reset(1);
        Map<String,Object> initial=new HashMap<>(raw.state);
        SharedPreferences.Editor ed=raw.edit();
        record(a,"another",ed,Prefs.FAVORITES,new JSONArray(),new JSONArray().put(row(1,1000)));
        record(a,owner,ed,Prefs.WATCH_HISTORY,new JSONArray(),
                new JSONArray().put(row(1,1000).put("site","ct@another@ct_line")));
        ed.apply();
        must(raw.state.equals(initial),"foreign owner or site wrote to local queue");

        for(String field:new String[]{"MEDIA_FIELD","TARGET_FIELD","cloudEdition","capturedSourceRevision"}){
            reset(2);choose(2);
            JSONObject decision=get(pk);
            if(field.equals("cloudEdition"))decision.getJSONObject("row").put(field,"cut");
            else if(field.equals("capturedSourceRevision"))decision.put(field,2);
            else decision.put(field,field.equals("MEDIA_FIELD")?"other-season":"s02-e1");
            raw.state.put(pk,decision.toString());
            try{prepare(pk,get(pk));throw new AssertionError("stale target accepted: "+field);}
            catch(IdentityHold expected){}
            must(decision.toString().equals(raw.state.get(pk)),"target mismatch rewrote restart");
        }

        reset(1);
        raw.state.remove(pk);
        save(row(1,23000),row(1,26000),false);
        String checkpoint=raw.getString(sk,null);
        must(checkpoint!=null&&!raw.contains(pk),"timer entered the outbox");
        String fk=pending+key("favorite",site,id);
        ed=raw.edit();
        record(a,owner,ed,Prefs.FAVORITES,new JSONArray(),new JSONArray().put(row(1,26000)));ed.apply();
        JSONObject flight=prepare(fk,get(fk)),request=flight.getJSONObject("request");
        JSONArray operations=request.getJSONArray("operations");
        must(operations.length()==1&&"favorite.add".equals(operations.getJSONObject(0).getString("type")),
                "favorite moved progress");
        String frozen=flight.toString();
        raw.state.put(setting+"flight",frozen);offline=true;
        try{send(get(setting+"flight"));throw new AssertionError("offline acknowledged");}
        catch(IOException expected){}finally{offline=false;}
        must(frozen.equals(raw.state.get(setting+"flight"))&&seq==0&&raw.contains(fk),"offline lost flight");
        accepted=new JSONObject(request.toString());
        reply=new JSONObject().put("op",operations.getJSONObject(0)).put("receipt",new JSONObject()
                .put("batchId",request.getString("batchId")).put("deviceSeq",1).put("appliedRevision",16));
        ed=raw.edit();stage(ed,"favorite",row(1,26000),true);ed.apply();
        String replacement=raw.getString(fk,null);
        must(get(fk).getBoolean("remove"),"replacement not queued");
        for(int i=0;i<2;i++){
            // Lost persistence of the flight removal can redeliver the same accepted receipt.
            raw.state.put(setting+"flight",frozen);
            send(get(setting+"flight"));
            must(!raw.contains(setting+"flight")&&seq==1&&revision==16&&replacement.equals(raw.state.get(fk)),
                    "duplicate receipt consumed newer edit");
            must(checkpoint.equals(raw.state.get(sk))&&!raw.contains(pk),"favorite uploaded timer sample");
        }
        accepted=null;reply=null;
        JSONObject removal=prepare(fk,get(fk)).getJSONObject("request").getJSONArray("operations").getJSONObject(0);
        must("favorite.remove".equals(removal.getString("type"))&&removal.getLong("baseRevision")==16,
                "own receipt did not authorize newer remove");

        reset(1);
        mirror.put("completed",true);
        JSONObject passive=get(pk).put("observed",revision);
        passive.remove("conflict");raw.state.put(pk,passive.toString());
        must(prepare(pk,get(pk))==null&&get(pk).has("conflict"),"completed episode restarted implicitly");
        choose(2);
        JSONObject restart=prepare(pk,get(pk));
        JSONObject op=restart.getJSONObject("request").getJSONArray("operations").getJSONObject(0);
        must("progress.restart".equals(op.getString("type"))&&op.getLong("positionMs")==0
                &&op.getLong("sessionSeq")==1&&!"peer".equals(op.getString("playSessionId"))
                &&!restart.getBoolean("follow"),"explicit restart lost");
        op.remove("playSessionId"); // the only random field in this operation
        return new JSONObject().put("restart",op).put("remove",removal).put("add",operations);
    }
    public static void main(String[] args)throws Exception{
        ViewingLibrary lib=new ViewingLibrary();
        if(args[0].equals("boundaries")){System.out.println(lib.boundaries());return;}
        lib.run();lib.reset(1);
        Path transfer=Paths.get(args[0]);
        if(Files.exists(transfer)){
            JSONObject handoff=new JSONObject(Files.readString(transfer));
            must(lib.owner.equals(handoff.getString("owner"))&&!lib.device.equals(handoff.getString("device")),"wrong peer");
            mirror=handoff.getJSONObject("progress");lib.raw.state.clear();
            lib.favorite=handoff.optJSONObject("favorite");lib.history=handoff.optJSONObject("history");
            lib.revision=handoff.getLong("revision");
            must(resume(lib.a,lib.site,lib.id,"第1集",0)==Integer.parseInt(args[1]),"other device resume differs");
            boolean hasCards=Integer.parseInt(args[1])>0;
            must((lib.favorite!=null)==hasCards&&(lib.history!=null)==hasCards,"history/favorite state diverged");
            if(hasCards){
                must("ep-1".equals(lib.history.getString("episodeId")),"wrong remote history episode");
                lib.cardRoundTrip(false);
            }
        }else{
            lib.cardRoundTrip(true);
        }
        if(!Files.exists(transfer)||Integer.parseInt(args[1])>0){
            if(!lib.raw.contains(lib.pk)){
                SharedPreferences.Editor e=lib.raw.edit();lib.stage(e,"progress",lib.row(1,30000),false,lib.revision,null);e.apply();
                lib.raw.state.put(lib.pk,lib.get(lib.pk).put("conflict","另一设备有更新").toString());
            }
            lib.choose(Integer.parseInt(args[2]));lib.receipt(lib.pk,false);
            if(lib.raw.contains(lib.pk))lib.receipt(lib.pk,false);
            Files.writeString(transfer,new JSONObject().put("owner",lib.owner).put("device",lib.device)
                    .put("progress",mirror).put("revision",lib.revision)
                    .put("favorite",lib.favorite).put("history",lib.history).toString());
        }
        System.out.println("PASS DEVICE journal / receipts / resume ("+checks+" checks)");
    }
METHODS
}
'''


def compile_probe(edition, work):
    tv = edition == "tv"
    package = "com.cloud.movie" + (".tv" if tv else "")
    root = ROOT / f"android-{edition}"
    source = root / "src/main/java" / package.replace(".", "/")
    code = (source / "ViewingLibrary.java").read_text("utf8")

    def section(start, stop):
        i = code.index(start)
        return code[i:code.index(stop, i)]

    methods = [
        section("    private String sampleKey(", "\n    }") + "\n    }",
        section("    private String key(", "    // Capture the source watermark"),
        section("    private boolean sampleBelongsTo(" if tv else "    private boolean ownsSample(",
                "    private void stampSource("),
        section("    private static JSONObject sampleRow(", "    // Never delay local storage." if tv else "    private void schedule("),
        section("    private void submitCurrentSample(", "    private void manualProgressSync("),
        section("    private void progressChoices(", "    private void resolve("),
        section("    private static final class Rejected ", "    private JSONObject request("),
        section("    private boolean acceptLocalResume(", "    static void markTvResume(" if tv else "    static int resume("),
        section("    static int resume(", "    private JSONObject find("),
        section("    private void consume(", "    private static volatile "),
        section("    private long seq;", "    private JSONObject combineTransition("),
        section("    private void send(JSONObject f)", "    static Set<String> availableSiteKeys(" if tv else "    private static void sortProjectedCards("),
    ]
    if not tv:
        methods.append(section("    private static String conflictReason(", "    private static String otherChoiceLabel("))
    body = "\n".join(methods).replace("new ViewingLibrary(a)", "a.library")
    body = body.replace("TvWebsiteDialog" if tv else "MobileWebsiteDialog", "Dialog")
    fixture = PROBE.replace("DEVICE", edition).replace("METHODS", body)
    fixture = fixture.replace("MEDIA_FIELD", "sampleMedia" if tv else "capturedMedia")
    fixture = fixture.replace("TARGET_FIELD", "sampleTarget" if tv else "capturedEpisode")
    out = work / edition
    out.mkdir()
    java = out / "ViewingLibrary.java"
    java.write_text("package " + package + ";\n" + fixture, "utf8")
    jar = root / "tests/lib/json-20240303.jar"
    names = (["TvOpeningBatch", "TvSourceEdition", "TvHistoryRowTarget",
              "TvViewingEvent", "TvViewingReceipt"] if tv else
             ["MobileEpisodeBatch", "MobileEpisodeScope", "MobileHistorySelection",
              "MobileViewingEvent", "MobileViewingReceipt"])
    deps = [source / (n + ".java") for n in ["LibraryWire", *names]]
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", jar, "-d", out, java, *deps],
                   cwd=work, check=True)
    return [BIN / "java", "-cp", str(out) + os.pathsep + str(jar), package + ".ViewingLibrary"]


if __name__ == "__main__":
    build = ROOT / "android-mobile/build"
    build.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ct48-replay-", dir=build) as tmp:
        work = Path(tmp)
        (work / "library-same-account.db").touch()
        mobile = compile_probe("mobile", work)
        tv = compile_probe("tv", work)
        decisions = [json.loads(subprocess.check_output([*client, "boundaries"], cwd=work, timeout=30))
                     for client in (mobile, tv)]
        assert decisions[0] == decisions[1], decisions
        print("PASS same journal input, owner/season/edition, timer, offline replay, combined/duplicate receipt and restart")
        for client, expect, action in ((mobile, -1, 1), (tv, 24000, 2), (mobile, 0, 1)):
            subprocess.run([*client, "mirror.json", str(expect), str(action)], cwd=work, check=True, timeout=30)
        print("PASS same-account mobile favorite + history + 24s -> TV remove + restart -> mobile no cards + 0s")
