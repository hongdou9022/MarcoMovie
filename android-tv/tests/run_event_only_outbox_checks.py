"""AL13: execute real outbox/migration/manual-submit methods against an in-memory preference backend."""
from pathlib import Path
import subprocess, tempfile, os
from java_dependencies import ensure_json_jar
root=Path(__file__).resolve().parents[1]
base=root/'src/main/java/com/pilipala/marcomovie'
src=(base/'ViewingLibrary.java').read_text('utf8')
def methods(a,b):
 return src[src.index(a):src.index(b,src.index(a)+len(a))].replace("SharedPreferences.Editor","Store")
methods_java=methods("    private static JSONObject sampleRow","    private void schedule(")+methods("    private boolean hasWork(","    static void flush(")+methods("    private void submitCurrentSample(","    private void manualProgressSync(")+methods("    private void retireLegacyTicks(","    private void run(")
# Regression: when two episodes settle within the same 250 ms debounce, the network writer
# must finish the previous episode before publishing the next (history, first progress).
if "    private static void orderPlaybackBoundaries(" in src:
 methods_java+=methods("    private static void orderPlaybackBoundaries(","    private void retireLegacyTicks(")
else:
 assert "Collections.sort(names);" in src, "unknown writer ordering"
 methods_java+="    private static void orderPlaybackBoundaries(List<String> keys,Map<String,?> rows){Collections.sort(keys);}"
head="""
import java.io.*;import java.util.*;import org.json.*;
class ProbeQueue {
 static class Store {
  final Map<String,Object> m=new HashMap<>(); Map<String,?> getAll(){return new HashMap<>(m);} boolean contains(String k){return m.containsKey(k);}
  String getString(String k,String d){return (String)m.getOrDefault(k,d);} boolean getBoolean(String k,boolean d){return (boolean)m.getOrDefault(k,d);}
  Store putString(String k,String v){m.put(k,v);return this;} Store putBoolean(String k,boolean v){m.put(k,v);return this;}
  boolean commit(){return true;} void apply(){} Store edit(){return this;}Store remove(String k){m.remove(k);return this;}
 }
 Store raw=new Store();String owner="qa",setting="scope.",pending=setting+"edit.";static final String PROCESS="process";long generation=10;
 boolean on=true,authorized=true;Map<String,Long> seeks=new HashMap<>();boolean enabled(){return on;}long cursor(){return 19;}
 void check()throws IOException{if(!authorized)throw new IOException("revoked");}String key(String k,String site,String id){return k+"."+id;}
 String sampleKey(String site,String id){return setting+"sample."+key("history",site,id);}
 Object a=new Object();
 static class WatchHistory {static String currentCheckpoint(){return null;}}
 static class TvOriginEvidence {static JSONObject get(Object a,String site,String id){return new JSONObject();}}
 boolean sampleBelongsTo(JSONObject row,boolean single){return raw.contains(sampleKey("",row.optString("id")));}
 String cardRef(String kind,JSONObject row){return key(kind,row.optString("site"),row.optString("id"))+"."+row.optString("cloudMedia");}
 void recordEdition(JSONObject row){if(!row.has("cloudEdition"))row.put("cloudEdition","main");}
 void stampSource(JSONObject change,JSONObject row){change.put("capturedSource","").put("capturedSourceRevision",0);}
"""
tail="""
 static void must(boolean x,String m){if(!x)throw new AssertionError(m);}
 JSONObject row(String id,int pos)throws Exception{return new JSONObject().put("site","ct@qa@ct_line").put("id",id).put("episode","第1集").put("title","Synthetic").put("position",pos).put("duration",200000).put("updated",10000);}
 String prog(String id){return pending+"progress."+id+".ep-1";}
 void sample(String id,String proc,int gen,int pos)throws Exception{JSONObject r=row(id,pos);raw.putString(sampleKey("",id),new JSONObject().put("row",r).put("ep","ep-1").put("process",proc).put("gen",gen).put("observed",8).toString());}
 void legacy(String id,int pos,String flag)throws Exception{JSONObject r=new JSONObject().put("row",row(id,pos)).put("observed",7).put("type","progress");if(!flag.isEmpty())r.put(flag,true);raw.putString(prog(id),r.toString());}
 void checkAll()throws Exception{
  sample("a",PROCESS,10,612000);must(!hasWork(),"checkpoint alone cannot drain");stage(raw,"favorite",row("a",50),false);must(hasWork()&&!raw.contains(prog("a")),"favorite cannot capture local progress");
  raw.remove(pending+"favorite.a");submitCurrentSample();JSONObject event=new JSONObject(raw.getString(prog("a"),""));must(event.getJSONObject("row").getLong("position")==612000&&event.getLong("observed")==8,"explicit submit captures local position + original baseline");
  raw.remove(prog("a"));sample("dead","old",10,30000);sample("different",PROCESS,9,25000);submitCurrentSample();must(!hasWork(),"restart/account generation cannot promote old samples");
  on=false;stage(raw,"progress",row("off",15000),false);must(!hasWork(),"disabled queue held");on=true;must(!hasWork(),"re-enabled does not force disabled values");
  sample("revoked",PROCESS,10,20000);authorized=false;try{submitCurrentSample();throw new AssertionError("revoked");}catch(IOException ok){} authorized=true;must(!raw.contains(prog("revoked")),"revoked never submits");
  legacy("ordinary",30000,"");legacy("flight",30000,"");legacy("conflict",30000,"conflict");legacy("private",30000,"explicit");legacy("seek",30000,"seek");legacy("done",199400,"");legacy("history",30000,"");raw.putString(pending+"history.history","{}");
  raw.putString(setting+"flight",new JSONObject().put("name",prog("flight")).toString());retireLegacyTicks();must(!raw.contains(prog("ordinary"))&&raw.contains(sampleKey("","ordinary")),"old passive tick demoted");
  for(String id:new String[]{"flight","conflict","private","seek","done","history","off"})must(raw.contains(prog(id)),"protected "+id);retireLegacyTicks();
  Map<String,String> ordering=new HashMap<>();
  String hist="edit.history.a",oldEp="edit.progress.a.ep-1",newEp="edit.progress.a.ep-2",other="edit.progress.b.ep-1",newer="edit.progress.a.ep-4";
  for(String[] spec:new String[][]{{hist,"history","a","Episode 02","200"},{oldEp,"progress","a","Episode 01","199"},
      {newEp,"progress","a","Episode 02","200"},{other,"progress","b","Episode 01","170"},{newer,"progress","a","Episode 04","250"}}){
   JSONObject r=row(spec[2],23000).put("episode",spec[3]);ordering.put(spec[0],new JSONObject().put("type",spec[1]).put("row",r).put("at",Long.parseLong(spec[4])).toString());
  }
  List<String> keys=new ArrayList<>(ordering.keySet());orderPlaybackBoundaries(keys,ordering);
  must(keys.indexOf(oldEp)<keys.indexOf(hist)&&keys.indexOf(hist)<keys.indexOf(newEp),"settle old before new history, then first positive progress");
  must(keys.indexOf(other)>keys.indexOf(hist)&&keys.indexOf(newer)>keys.indexOf(hist),"unrelated and later rows retain old order");
  JSONObject old=new JSONObject(ordering.get(oldEp));ordering.put(oldEp,old.put("at",200L).toString());orderPlaybackBoundaries(keys,ordering);
  must(keys.indexOf(oldEp)<keys.indexOf(hist),"equal wall-clock stamps preserve episode boundary");
  ordering.put(oldEp,old.put("conflict",true).toString());orderPlaybackBoundaries(keys,ordering);
  must(keys.indexOf(oldEp)>keys.indexOf(hist),"do not promote held conflicts");
  JSONObject open=row("fresh",2100);
  stage(raw,"history",open,false,19,"frame-1");stage(raw,"progress",open,false,19,"frame-1");
  must("frame-1".equals(new JSONObject(raw.getString(pending+"history.fresh","")).getString("tvOpening")),"history carries first frame");
  must("frame-1".equals(new JSONObject(raw.getString(prog("fresh"),"")).getString("tvOpening")),"tick carries first frame");
  stage(raw,"progress",row("fresh",5100),false,19,"frame-2");
  must(!new JSONObject(raw.getString(prog("fresh"),"")).has("tvOpening"),"replacement must fall back to independent delivery");
  System.out.println("PASS 20 outbox/migration/account boundaries, real production methods + deterministic in-memory persistence");
 }
 public static void main(String[] args)throws Exception{new ProbeQueue().checkAll();}
}
"""
wire=(base/'LibraryWire.java').read_text('utf8').replace('package com.pilipala.marcomovie;','')
jar=ensure_json_jar()
with tempfile.TemporaryDirectory() as wd:
 p=Path(wd);(p/'ProbeQueue.java').write_text(head+methods_java+tail,'utf8');(p/'LibraryWire.java').write_text(wire,'utf8')
 subprocess.run(['javac','-encoding','UTF-8','-cp',str(jar),'-d',wd,str(p/'ProbeQueue.java'),str(p/'LibraryWire.java')],check=True)
 subprocess.run(['java','-cp',os.pathsep.join((wd,str(jar))),'ProbeQueue'],check=True)
