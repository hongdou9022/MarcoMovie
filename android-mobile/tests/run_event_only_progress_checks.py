"""Run this platform's actual event classification branch against a small JVM preference fixture."""
from pathlib import Path
import subprocess,tempfile,os
root=Path(__file__).resolve().parents[1]
src=(root/"src/main/java/com/cloud/movie/ViewingLibrary.java").read_text("utf8")
wire=(root/"src/main/java/com/cloud/movie/LibraryWire.java").read_text("utf8")
branch=src[src.index("if (old != null && favorites)"):src.index("for (Map.Entry<String, JSONObject> old : prior.entrySet())")]
branch=branch[:branch.rfind("}")].replace("continue;","return;")
stub="""import org.json.*;import java.util.*;
class Probe {
 static class Store extends HashMap<String,String> {
 boolean getBoolean(String k,boolean def){return k.contains("seen.");}
 String getString(String k,String def){return getOrDefault(k,def);}
 int wire=1;
 int getInt(String k,int def){return k.endsWith(".wire")?wire:def;}
 boolean contains(String k){return containsKey(k);}
 Store putString(String k,String v){put(k,v);return this;}
 }
 static class WatchHistory{static boolean boundary;static boolean atPlaybackBoundary(){return boundary;}}
 static final String PROCESS="one";int generation=1; static final Map<String,Long> seeks=new HashMap<>();
 Store raw=new Store();List<String> events=new ArrayList<>();String owner="a",setting="a.",pending="a.edit.";
 """+src[src.index("    private String editionHint("):src.index("    // Capture the source watermark")]+"""
 """+src[src.index("    private String editionOption("):src.index("    private String playbackEdition(")]+"""
 boolean frozen;int sourceReads;long view=10,sourceRev=7;
 boolean quarantine(JSONObject row){return frozen;}
 void recordEdition(JSONObject row)throws Exception{row.put("cloudEdition","alternate");}
 void stampSource(JSONObject event,JSONObject row)throws Exception{sourceReads++;event.put("capturedSource","fixture-source").put("capturedSourceRevision",sourceRev);}
 long cursor(){return view;}String key(String kind,String site,String id){return kind+"."+site+"."+id;}
 String sampleKey(String site,String id){return setting+"sample."+key("history",site,id);}
 static JSONObject sampleRow(JSONObject r){return new JSONObject(r.toString());}
 """+src[src.index("    private boolean reservedProgress("):src.index("    private boolean stage(")].replace("SharedPreferences.Editor","Store")+"""
 void stage(Store edit,String kind,JSONObject row,boolean remove){events.add(kind+":"+row.optLong("position"));}
 String historyOpening,progressOpening;
 boolean stage(Store edit,String kind,JSONObject row,boolean remove,long observed,String opening){
 if(kind.equals("history"))historyOpening=opening;else progressOpening=opening;
 stage(edit,kind,row,remove);return true;}
 void step(JSONObject old,JSONObject row,boolean favorites,boolean event)throws Exception{
 WatchHistory.boundary=event; Probe s=this; Store edit=raw; String kind=favorites?"favorite":"history";long delay=Long.MAX_VALUE;
 """
tail="""
 }
 static JSONObject row(String e,int pos)throws Exception{return new JSONObject().put("site","s").put("id","v").put("episode",e).put("index",0).put("position",pos).put("duration",1800000);}
 void want(String... x){if(!events.equals(Arrays.asList(x)))throw new AssertionError(events+" vs "+Arrays.toString(x));events.clear();}
 public static void main(String[] args)throws Exception{
 for(int version:new int[]{1,2})for(int advertised:new int[]{60,90,-1}){
 Probe s=new Probe();s.raw.wire=version;JSONObject one=row("第1集",120000),zero=row("第2集",0),e=row("第2集",1000);
 s.step(one,zero,false,false);s.want();s.step(zero,e,false,false);s.want("history:1000","progress:1000");
 if(!Objects.equals(s.historyOpening,s.progressOpening)||(version==2)!=(s.historyOpening!=null))throw new AssertionError("v2 opening pair only");
 for(int i=1;i<=620;i++){JSONObject n=row("第2集",1000+1000*i);s.step(e,n,false,false);e=n;}
 s.want();JSONObject checkpoint=new JSONObject(s.raw.get(s.sampleKey("s","v")));
 if(checkpoint.getJSONObject("row").getLong("position")!=621000 || checkpoint.getLong("observed")!=10)throw new AssertionError("local sample");
 if(version==2){if(s.sourceReads!=1||checkpoint.optLong("capturedSourceRevision")!=7||!"alternate".equals(checkpoint.getJSONObject("row").optString("cloudEdition")))throw new AssertionError("binding snapshot must be captured once per cursor");
 s.view=12;s.sourceRev=11;s.step(e,row("第2集",621100),false,false);s.want();JSONObject refreshed=new JSONObject(s.raw.get(s.sampleKey("s","v")));if(refreshed.optLong("captureCursor")!=12||refreshed.optLong("capturedSourceRevision")!=11||s.sourceReads!=2)throw new AssertionError("new cursor must capture again");}
 else if(s.sourceReads!=0||checkpoint.has("capturedSource"))throw new AssertionError("schema1 captured a v2 pointer");
 s.frozen=true;s.step(e,row("第2集",621500),false,true);s.want();s.frozen=false;
 s.step(null,e,true,false);s.want("favorite:621000");
 s.step(e,row("第2集",622000),false,true);s.want("progress:622000");
 if(s.progressOpening!=null)throw new AssertionError("pause cannot inherit opening");
 s.step(row("第2集",622000),row("第2集",1799000),false,false);s.want("progress:1799000");
 JSONObject after=row("特别篇",0);s.step(e,after,false,false);s.want();
 s.step(after,row("第3集",0),false,false);s.want();s.step(row("第3集",0),row("第3集",1000),false,false);s.want("history:1000","progress:1000");
 s.step(one,one,false,true);s.want();
 s.step(one,row("EP1",120000),false,true);s.want();
 s.step(one,row("第5集",120000),false,true);s.want("history:120000","progress:120000");
 s.step(row("特别篇",22000),row("特别篇",22000).put("index",2),false,false);s.want("history:22000","progress:22000");
 }
 System.out.println("PASS schemas 1/2 x 3 capability modes: 620 non-upload ticks each; first, favorite, pause, complete, zero and next episode");
 }
}
"""
wire=wire.replace("package com.cloud.movie;","")
from java_dependencies import ensure_json_jar
jar=ensure_json_jar()
with tempfile.TemporaryDirectory() as td:
 d=Path(td);(d/"Probe.java").write_text(stub+branch+tail,"utf8");(d/"LibraryWire.java").write_text(wire,"utf8")
 subprocess.run(["javac","-encoding","UTF-8","-cp",str(jar),"-d",td,str(d/"Probe.java"),str(d/"LibraryWire.java")],check=True)
 subprocess.run(["java","-cp",os.pathsep.join([td,str(jar)]),"Probe"],check=True)
# ordinary samples must never be scanned by a scheduler/flight writer
assert 'urgent.' not in src and 'nextDelay(' not in src and 'progressAt' not in src
compact=''.join(src.split())
assert 'retireLegacyTicks();open()' in compact and 'if(k.startsWith(pending))names.add(k)' in compact
manual=src[src.index('private void manualProgressSync('):src.index('private void syncNow(')]
local=src[src.index('private void localEdit('):src.index('private void manageSources(')]
assert 's.manualProgressSync(updated)' in src
assert 'if(!live){localEdit(this::submitCurrentSample,()->syncNow(updated),null);return;}' in "".join(manual.split())
assert local.index('WatchHistory.STORAGE_EXECUTOR.execute') < local.index('edit.write();') < local.index('a.runOnUiThread(') < local.index('if (error == null) saved.run();')
assert manual.index('a.savePlaybackHistory(true)') < manual.index('WatchHistory.STORAGE_EXECUTOR.execute') < manual.rindex('syncNow(updated)')
