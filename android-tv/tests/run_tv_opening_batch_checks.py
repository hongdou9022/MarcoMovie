"""Exercise TV's real batch construction and durable outbox guard on the host JVM."""
from pathlib import Path
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar

src = Path(__file__).resolve().parents[1] / "src/main/java/com/pilipala/marcomovie"
library = (src / "ViewingLibrary.java").read_text("utf8")
methods = library[library.index("    private JSONObject combineOpening("):library.index("    private JSONObject combineTransition(")]
methods += library[library.index("    private boolean transitionStillPending("):library.index("    private void send(JSONObject f)")]
probe = r'''
package com.pilipala.marcomovie;
import org.json.*;
class TvBatchProbe {
    String pending="user/", saved;
    boolean exists;
    String key(String kind,String site,String id){return kind+"."+site+"."+id;}
    class Store {
        String getString(String name,String fallback){
            return name.equals("user/progress.ct@qa@ct_line.7.ep-4") ? saved : fallback;
        }
    }
    Store raw=new Store();
    JSONObject find(String kind,String ref){
        if (!kind.equals("progress") || !ref.equals("m\nmain\nep-4")) throw new AssertionError(ref);
        return exists ? new JSONObject() : null;
    }
    METHODS

    static void check(boolean test,String message){if(!test)throw new AssertionError(message);}
    static JSONObject staged(String type,boolean fresh)throws Exception {
        JSONObject row=new JSONObject().put("site","ct@qa@ct_line").put("id","7").put("episode","第4集")
            .put("position",2100).put("duration",60000).put("cloudEdition","main");
        JSONObject event=new JSONObject().put("row",row).put("type",type).put("observed",9)
            .put("stamp",type).put("tvOpening","frame").put("capturedSource",fresh?"":"s");
        if(!fresh)event.put("capturedSourceRevision",5).put("sampleMedia","m").put("sampleTarget","ep-4");
        return event;
    }
    void run(String test)throws Exception{
        boolean fresh=test.startsWith("new");
        JSONObject pointer=LibraryWire.op("history.update","m",0).put("observedRevision",9)
            .put("editionId","main").put("lineId","line").put("episodeId","ep-4");
        JSONArray ops=new JSONArray();
        if(fresh){
            LibraryWire.create(ops,"m","line",new JSONObject().put("title","Season").put("id","7"));
            pointer.put("sourceOpIndex",1);
        }else pointer.put("sourceId","s").put("sourceRevision",5);
        ops.put(pointer);
        JSONObject history=staged("history",fresh), progress=staged("progress",fresh), row=progress.getJSONObject("row");
        switch(test){
            case "newWrongSourceOp":pointer.put("sourceOpIndex",0);break;
            case "newOtherTitle":ops.getJSONObject(0).put("mediaId","other");break;
            case "newOtherVod":ops.getJSONObject(1).put("vodId","other");break;
            case "newMissingStamp":progress.remove("stamp");break;
            case "newOtherLine":pointer.put("lineId","other");break;
            case "newAnonymous":progress.remove("tvOpening");break;
            case "differentFrame":progress.put("tvOpening","second");break;
            case "seek":progress.put("seek",true);break;
            case "stale":progress.put("observed",7);break;
            case "takeover":progress.put("explicit","takeover");break;
            case "local":history.put("local",true);break;
            case "remove":history.put("remove",true);break;
            case "conflict":progress.put("conflict","stale");break;
            case "otherEdition":row.put("cloudEdition","special");break;
            case "otherMedia":progress.put("sampleMedia","other");break;
            case "otherEpisode":row.put("episode","第5集");break;
            case "trial":row.put("trialMedia","candidate");break;
            case "legacyTarget":progress.put("sampleTarget","ep-7");break;
            case "otherSource":pointer.put("sourceId","s2");break;
            case "oldRevision":pointer.put("sourceRevision",6);break;
            case "existing":exists=true;break;
            case "complete":case "zero":
                int pos=test.equals("zero")?0:60000;
                row.put("position",pos);history.getJSONObject("row").put("position",pos);break;
        }
        saved=progress.toString();
        int before=ops.length();
        JSONObject flight=combineOpening(new JSONObject(),history,ops);
        if(!test.equals("new") && !test.equals("bound")){
            check(!flight.has("secondaries") && before==ops.length(),test);
            return;
        }
        check(ops.length()==before+1 && transitionStillPending(flight),test);
        JSONObject tick=ops.getJSONObject(before);
        check(tick.getString("type").equals("progress.update") && tick.getString("intent").equals("tick")
            && tick.getLong("positionMs")==2100 && tick.getLong("sessionSeq")==1 && tick.getLong("baseRevision")==0,test);
        check(tick.getString("episodeId").equals("ep-4") && tick.getString("mediaId").equals("m")
            && !tick.has("tvOpening") && !tick.has("stamp"),test);
        check(fresh ? tick.getInt("sourceOpIndex")==1 && !tick.has("sourceId")
            : tick.getString("sourceId").equals("s") && tick.getLong("sourceRevision")==5,test);
        String name=TvOpeningBatch.sessionKey("history",flight.getJSONArray("secondaries"),ops.length(),before);
        check(name.endsWith(".ep-4"),test);
        saved=progress.put("stamp","newer").toString();
        check(!transitionStillPending(flight),"keep replacement");
    }
    public static void main(String[] args)throws Exception{
        for(String test:args)new TvBatchProbe().run(test);
        JSONArray next=new JSONArray().put(new JSONObject().put("name","history")).put(new JSONObject().put("name","next"));
        check(TvOpeningBatch.sessionKey("old",next,3,0).equals("old"),"closing owner");
        check(TvOpeningBatch.sessionKey("old",next,3,2).equals("next"),"next owner");
        check(TvOpeningBatch.sessionKey("single",null,3,2).equals("single"),"fallback owner");
        System.out.println("PASS TV "+args.length+" openings and 3 receipt mappings");
    }
}
'''
cases = """new bound newWrongSourceOp newOtherTitle newOtherVod newMissingStamp newOtherLine newAnonymous
differentFrame seek stale takeover local remove conflict otherEdition otherMedia otherEpisode trial legacyTarget
otherSource oldRevision existing complete zero""".split()
with tempfile.TemporaryDirectory() as tmp:
    test = Path(tmp) / "TvBatchProbe.java"
    test.write_text(probe.replace("    METHODS", methods), encoding="utf8")
    jar = str(ensure_json_jar())
    subprocess.run(["javac","-encoding","UTF-8","-cp",jar,"-d",tmp,str(src/"LibraryWire.java"),
                    str(src/"TvOpeningBatch.java"),str(test)], check=True)
    subprocess.run(["java","-cp",os.pathsep.join([tmp,jar]),"com.pilipala.marcomovie.TvBatchProbe",*cases], check=True)
