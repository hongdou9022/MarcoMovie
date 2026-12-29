"""Execute TV stage/sample methods with synthetic storage; optionally prove the baseline fails."""
from pathlib import Path
import argparse
import os
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool

ROOT = Path(__file__).resolve().parents[2]
REL = "android-tv/src/main/java/com/cloud/movie/tv/ViewingLibrary.java"
SOURCE = ROOT / REL


def production(code):
    start = code.index("    private static JSONObject sampleRow(")
    stage = code[start:code.index("    // Never delay local storage.", start)]
    start = code.index("    private void submitCurrentSample(")
    submit = code[start:code.index("    private void manualProgressSync(", start)]
    start = code.index("    private boolean sameProgressSample(")
    sample = code[start:code.index("    private void showProgressChoices(", start)]
    return stage + submit + sample


FIXTURE = r"""
package com.cloud.movie.tv;
import java.util.*;
import org.json.*;
public class StageProbe {
    static int checks;
    static void check(boolean ok,String label){checks++;if(!ok)throw new AssertionError(label);}
    static final String PROCESS="test-process";
    static class WatchHistory {
        static boolean seek;
        static String currentCheckpoint(){return null;}
        static boolean atUserSeek(){return seek;}
        static boolean atRemoteSeek(){return seek;}
    }
    static class TvOriginEvidence {static JSONObject get(Object a,String site,String id){return new JSONObject();}}
    static class SharedPreferences {
        Map<String,Object> state=new HashMap<>();
        String getString(String k,String d){return (String)state.getOrDefault(k,d);}
        int getInt(String k,int d){return (int)state.getOrDefault(k,d);}
        Map<String,?> getAll(){return new HashMap<>(state);}
        Editor edit(){return new Editor();}
        class Editor {
            Map<String,Object> writes=new HashMap<>();Set<String> removed=new HashSet<>();
            Editor putString(String k,String v){writes.put(k,v);removed.remove(k);return this;}
            Editor putBoolean(String k,boolean v){writes.put(k,v);removed.remove(k);return this;}
            Editor remove(String k){writes.remove(k);removed.add(k);return this;}
            void apply(){for(String k:removed)state.remove(k);state.putAll(writes);}
        }
    }
    Object a=new Object();SharedPreferences raw=new SharedPreferences();
    String owner="synthetic",setting="library.synthetic.",pending=setting+"edit.";
    long generation=7;
    long cursor(){return 18;}
    boolean enabled(){return true;}
    void check(){}
    boolean sampleBelongsTo(JSONObject row,boolean episode){return true;}
    String key(String kind,String site,String id){return kind+"."+LibraryWire.label(site+"\n"+id);}
    String cardRef(String kind,JSONObject row)throws Exception{return key(kind,row.getString("site"),row.getString("id"));}
    String sampleKey(String site,String id){return setting+"sample."+key("history",site,id);}
    void recordEdition(JSONObject row)throws Exception{if(!row.has("cloudEdition"))row.put("cloudEdition","main");}
    void stampSource(JSONObject edit,JSONObject row)throws Exception{
        edit.put("capturedSource","source-"+row.optString("cloudEdition","main"))
            .put("capturedSourceRevision",12).put("sampleMedia",row.optString("cloudMedia"))
            .put("sampleTarget",row.optString("cloudEpisode",row.optString("cloudMedia").equals("season-b")?"s02e01":"s01e01"));
    }
    JSONObject row(int position)throws Exception{return new JSONObject().put("site","ct@synthetic@ct_line")
        .put("id","vod").put("episode","第1集").put("title","受控分季剧")
        .put("cloudEdition","edition-a").put("cloudMedia","season-a").put("cloudEpisode","s01e01")
        .put("position",position).put("duration",100000).put("updated",1000);}
    String queuedKey(JSONObject row)throws Exception{return pending+key("progress",row.getString("site"),row.getString("id"))+"."+LibraryWire.episode(row);}
    JSONObject pending(JSONObject row)throws Exception{
        JSONObject result=new JSONObject().put("type","progress").put("row",row).put("stamp","frozen")
            .put("conflict","其他设备已接管").put("observed",11).put("at",2000);
        stampSource(result,row);return result;
    }
    void stageChecks()throws Exception{
        raw.state.put(setting+"wire",2);
        JSONObject old=row(24000),later=row(41000);String key=queuedKey(old),frozen=pending(old).toString();
        raw.state.put(key,frozen);SharedPreferences.Editor edit=raw.edit();
        stage(edit,"progress",later,false,18,"new-opening");edit.apply();
        check(frozen.equals(raw.getString(key,null)),"frozen progress conflict was overwritten");
        WatchHistory.seek=true;edit=raw.edit();stage(edit,"progress",row(0),false,18,null);edit.apply();
        check(frozen.equals(raw.getString(key,null)),"explicit player seek resolved conflict without review");
        edit=raw.edit();stage(edit,"progress",row(100000),false,18,null);edit.apply();WatchHistory.seek=false;
        check(frozen.equals(raw.getString(key,null)),"completion replaced frozen conflict");
        JSONObject season=row(33000).put("cloudEdition","edition-b").put("cloudMedia","season-b").put("cloudEpisode","s02e01");
        edit=raw.edit();stage(edit,"progress",season,false,18,null);edit.apply();
        check(frozen.equals(raw.getString(key,null)),"another season borrowed the pending conflict key");
        JSONObject episode=row(45000).put("episode","第2集");edit=raw.edit();stage(edit,"progress",episode,false,18,null);edit.apply();
        check(raw.getString(queuedKey(episode),null)!=null&&frozen.equals(raw.getString(key,null)),"other episode blocked or old conflict changed");
        raw.state.remove(key);edit=raw.edit();stage(edit,"progress",later,false,18,null);edit.apply();
        check(new JSONObject(raw.getString(key,null)).getJSONObject("row").getInt("position")==41000,"ordinary stage lost latest position");
        raw.state.put(key,frozen);
    }
    void samples()throws Exception{
        JSONObject old=row(24000),edit=pending(old);
        JSONObject sample=new JSONObject().put("ep","ep-1").put("row",new JSONObject(old.toString()));stampSource(sample,old);
        check(sameProgressSample(edit,sample.toString()),"identical sample not recognized");
        for(String field:new String[]{"position","duration","updated","cloudMedia","cloudEdition"}){
            JSONObject changed=new JSONObject(sample.toString());
            changed.getJSONObject("row").put(field,field.startsWith("cloud")?"other":999);
            check(!sameProgressSample(edit,changed.toString()),"new "+field+" sample would be deleted");
        }
        for(String field:new String[]{"sampleMedia","sampleTarget","capturedSource","capturedSourceRevision"}){
            JSONObject changed=new JSONObject(sample.toString()).put(field,field.endsWith("Revision")?99:"other");
            check(!sameProgressSample(edit,changed.toString()),"new "+field+" sample would be deleted");
        }
        String sk=sampleKey(old.getString("site"),old.getString("id"));
        sample.put("process",PROCESS).put("gen",generation).put("observed",17);
        raw.state.put(sk,sample.toString());submitCurrentSample();
        check(raw.getString(sk,null)!=null,"manual sync dropped a sample behind a conflict");
        raw.state.remove(queuedKey(old));submitCurrentSample();
        check(raw.getString(sk,null)==null&&raw.getString(queuedKey(old),null)!=null,"manual sync cannot promote an ordinary sample");
    }
    CURRENT_CHECKS
    public static void main(String[] args)throws Exception{
        StageProbe probe=new StageProbe();probe.stageChecks();probe.samples();CURRENT_CALL
        System.out.println("PASS TV frozen progress/sample boundaries: "+checks+" checks");
    }
"""

CURRENT_CHECKS = r"""
    void labelsAndCapture()throws Exception{
        JSONObject old=row(24000),edit=pending(old);
        String label=progressChoiceLabel(edit);
        for(String part:new String[]{"受控分季剧","edition-a","s01e01","24 秒 / 100 秒","其他设备已接管"})
            check(label.contains(part),"missing conflict context "+part);
        JSONObject saved=localSample(old,"ep-1",11,new JSONObject(),"",null);
        JSONObject next=localSample(row(35000),"ep-1",11,saved,"",null);
        check(next.getJSONObject("row").getInt("position")==35000&&next.getString("capturedSource").equals(saved.getString("capturedSource")),"same scope failed to reuse capture");
        JSONObject season=row(45000).put("cloudEdition","edition-b").put("cloudMedia","season-b").put("cloudEpisode","s02e01");
        next=localSample(season,"ep-1",18,saved,"",null);
        check("edition-b".equals(next.getJSONObject("row").getString("cloudEdition"))
            &&"season-b".equals(next.getString("sampleMedia"))&&"s02e01".equals(next.getString("sampleTarget")),"new season reused another season's capture");
    }
"""


def run(code, baseline=False):
    with tempfile.TemporaryDirectory(prefix="tv-progress-conflict-", dir=ROOT / "android-tv/build") as tmp:
        work = Path(tmp)
        extra = "" if baseline else CURRENT_CHECKS
        fixture = FIXTURE.replace("CURRENT_CHECKS", extra).replace("CURRENT_CALL", "" if baseline else "probe.labelsAndCapture();")
        java = work / "StageProbe.java"
        java.write_text(fixture + production(code) + "}\n", encoding="utf8")
        jar = str(ensure_json_jar())
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", jar, "-d", tmp,
                        str(ROOT / "android-tv/src/main/java/com/cloud/movie/tv/LibraryWire.java"), str(java)], check=True)
        result = subprocess.run([tool("java"), "-Dfile.encoding=UTF-8", "-cp", tmp + os.pathsep + jar,
                                 "com.cloud.movie.tv.StageProbe"], capture_output=True, text=True, encoding="utf8")
        if baseline:
            if result.returncode == 0 or "frozen progress conflict was overwritten" not in result.stderr:
                raise AssertionError(f"baseline did not reproduce the expected overwrite: {result.stdout}{result.stderr}")
            print("EXPECTED RED baseline: frozen progress conflict was overwritten")
        else:
            print(result.stdout, end="")
            if result.returncode:
                raise AssertionError(result.stderr)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--compare-ref")
    args = parser.parse_args()
    (ROOT / "android-tv/build").mkdir(exist_ok=True)
    if args.compare_ref:
        baseline = subprocess.run(["git", "show", args.compare_ref + ":" + REL], cwd=ROOT,
                                  capture_output=True, text=True, encoding="utf8", check=True).stdout
        run(baseline, baseline=True)
    run(SOURCE.read_text("utf8"))
