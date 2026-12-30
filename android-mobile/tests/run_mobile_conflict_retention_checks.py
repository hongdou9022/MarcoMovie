"""Execute the mobile journal methods with synthetic conflicts; no device or account.

--compare-ref compiles the same probe against an older Git revision for a red/green
comparison. Only temporary files below android-mobile/build are created.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar

ROOT = Path(__file__).resolve().parents[2]
SOURCE = "android-mobile/src/main/java/com/cloud/movie/ViewingLibrary.java"
BASE = ROOT / "android-mobile/src/main/java/com/cloud/movie"

HARNESS = r'''
package com.cloud.movie;
import java.io.*;
import java.util.*;
import org.json.*;
class ConflictRetentionProbe {
    static int checks;
    static void must(boolean ok,String detail){checks++;if(!ok)throw new AssertionError(detail);}
    static class Store extends HashMap<String,Object> {
        Store edit(){return this;}
        boolean contains(String k){return containsKey(k);}
        String getString(String k,String other){return (String)getOrDefault(k,other);}
        boolean getBoolean(String k,boolean other){return (boolean)getOrDefault(k,other);}
        Map<String,?> getAll(){return new HashMap<>(this);}
        Store putString(String k,String v){put(k,v);return this;}
        Store putBoolean(String k,boolean v){put(k,v);return this;}
        Store remove(String k){super.remove(k);return this;}
        void apply(){}
    }
    static class WatchHistory {static String writingAnchor(){return "";}}
    static class MobileOriginCredits {static JSONObject get(Object a,String s,String i){return new JSONObject();}}
    final Store raw=new Store();
    final Object writeLock=raw;
    final Map<String,Long> seeks=new HashMap<>();
    final String owner="synthetic",setting="account.",pending=setting+"edit.";
    static final String PROCESS="test-process";
    final long generation=7;
    final Object a=null;
    long revision=21;
    boolean on=true,authorized=true;
    boolean enabled(){return on;}
    long cursor(){return revision;}
    void check()throws IOException{if(!authorized)throw new IOException("account changed");}
    String sampleKey(String site,String id){return setting+"sample."+key("history",site,id);}
    void recordEdition(JSONObject row){}
    void stampSource(JSONObject event,JSONObject row){
        event.put("capturedSource","source-"+row.optString("cloudEdition","main"))
            .put("capturedSourceRevision",3).put("capturedMedia",row.optString("cloudMedia"))
            .put("capturedEpisode",row.optString("cloudEdition","main").equals("main")?"s01-e1":"s02-e1");
    }
    JSONObject row(String edition,int position){
        return new JSONObject().put("site","ct@synthetic@ct_line").put("id","same-vod")
            .put("title","受控分季").put("episode","第1集").put("cloudMedia","media-"+edition)
            .put("cloudEdition",edition).put("position",position).put("duration",90000).put("updated",position);
    }
    String progress(JSONObject row){return pending+key("progress",row.getString("site"),row.getString("id"))+".ep-1";}
    String sample(JSONObject row){return sampleKey(row.getString("site"),row.getString("id"));}
    JSONObject read(String key){return new JSONObject(raw.getString(key,"{}"));}
    void run()throws Exception{
        JSONObject original=row("main",24000);
        stage(raw,"progress",original,false,12,"opening");
        String k=progress(original),s=sample(original);
        JSONObject held=read(k).put("conflict","peer changed").put("seek",true).put("explicit","takeover");
        raw.putString(k,held.toString());String frozen=raw.getString(k,null);
        for(String edition:new String[]{"main","cut"})for(int position:new int[]{36000,18000,90000}){
            JSONObject newer=row(edition,position);
            seeks.put(k,System.currentTimeMillis());
            stage(raw,"progress",newer,false,revision,"another-opening");
            must(frozen.equals(raw.getString(k,null)),"unconfirmed progress version was replaced by playback");
            String retained=raw.keySet().stream().filter(n->n.startsWith(setting+"retained.")
                    &&edition.equals(read(n).getJSONObject("row").optString("cloudEdition"))).findFirst().get();
            JSONObject local=read(retained);
            must(local.getJSONObject("row").getInt("position")==position,"new boundary position lost");
            must(local.getJSONObject("row").getString("cloudEdition").equals(edition),"new edition was merged");
            must(local.getString("capturedMedia").equals("media-"+edition),"sample crossed media");
            must(local.getString("capturedEpisode").equals(edition.equals("main")?"s01-e1":"s02-e1"),"sample crossed season");
            must(!seeks.containsKey(k),"unconfirmed seek leaked to a later playback");
            submitCurrentSample();
            must(frozen.equals(raw.getString(k,null))&&raw.contains(retained)&&!raw.contains(s),"manual sync consumed unresolved conflict or reactivated a sample");
            must(!sameProgressSample(held,raw.getString(retained,null)),"new sample matched old conflict");
        }
        must(raw.keySet().stream().filter(n->n.startsWith(setting+"retained.")).count()==2,"season samples collided or grew per tick");
        JSONObject tick=new JSONObject().put("ep","ep-1").put("row",row("cut",41000))
            .put("process",PROCESS).put("gen",generation).put("observed",19);
        String latest=tick.toString();raw.putString(s,latest);
        authorized=false;
        try{submitCurrentSample();throw new AssertionError("account change accepted");}catch(IOException expected){}
        must(latest.equals(raw.getString(s,null))&&frozen.equals(raw.getString(k,null)),"account change changed journal");
        authorized=true;
        // A normal active sample can still be submitted when no choice is pending.
        raw.remove(k);submitCurrentSample();
        must(!raw.contains(s)&&read(k).getJSONObject("row").getString("cloudEdition").equals("cut"),"resolved conflict cannot retain new season");
        must(!read(k).has("conflict"),"resolved conflict was silently resurrected");
        JSONObject exact=new JSONObject().put("ep","ep-1").put("row",new JSONObject(original.toString()));
        for(String field:new String[]{"capturedSource","capturedSourceRevision","capturedMedia","capturedEpisode"})exact.put(field,held.get(field));
        must(sameProgressSample(held,exact.toString()),"identical checkpoint not recognized");
        for(String field:new String[]{"position","duration","updated","cloudMedia","cloudEdition"}){
            JSONObject changed=new JSONObject(exact.toString()),r=changed.getJSONObject("row");
            r.put(field,field.startsWith("cloud")?"different":r.getLong(field)+1);
            must(!sameProgressSample(held,changed.toString()),"new sample discarded: "+field);
        }
        for(String field:new String[]{"capturedSource","capturedSourceRevision","capturedMedia","capturedEpisode"}){
            JSONObject changed=new JSONObject(exact.toString());changed.put(field,field.endsWith("Revision")?4:"other");
            must(!sameProgressSample(held,changed.toString()),"new attribution discarded: "+field);
        }
        System.out.println("PASS mobile conflict retention ("+checks+" checks)");
    }
    public static void main(String[]args)throws Exception{new ConflictRetentionProbe().run();}
METHODS
}
'''


def run(source_ref=None):
    code = (subprocess.check_output(["git", "show", f"{source_ref}:{SOURCE}"], cwd=ROOT).decode("utf8")
            if source_ref else (ROOT / SOURCE).read_text("utf8"))

    def section(first, last):
        start = code.index(first)
        return code[start:code.index(last, start)]

    methods = (section("    private String key(", "    private static Map<String, JSONObject> managed")
               + section("    private static String cardKey(", "    // Save the intent")
               + section("    private boolean ownsSample(", "    private void stampSource(")
               + section("    private static JSONObject sampleRow(", "    private void schedule(")
               + section("    private void submitCurrentSample(", "    private void manualProgressSync(")
               + section("    private boolean sameProgressSample(", "    private void showProgressChoices("))
    methods = methods.replace("SharedPreferences.Editor", "Store")
    build = ROOT / "android-mobile/build"
    build.mkdir(parents=True, exist_ok=True)
    jar = ensure_json_jar()
    with tempfile.TemporaryDirectory(prefix="ct48-conflict-", dir=build) as tmp:
        probe = Path(tmp) / "ConflictRetentionProbe.java"
        probe.write_text(HARNESS.replace("METHODS", methods), "utf8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-cp", str(jar), "-d", tmp,
                        str(probe), str(BASE / "LibraryWire.java")], cwd=ROOT, check=True)
        result = subprocess.run(["java", "-cp", tmp + os.pathsep + str(jar), "com.cloud.movie.ConflictRetentionProbe"],
                                cwd=ROOT, capture_output=True, text=True, encoding="utf8")
        if source_ref:
            if not result.returncode or "unconfirmed progress version was replaced by playback" not in result.stderr:
                raise AssertionError(f"expected baseline overwrite not observed: {result.stdout}{result.stderr}")
            print("EXPECTED RED mobile baseline: playback replaced the unconfirmed version")
        else:
            if result.returncode:
                raise AssertionError(result.stderr)
            print(result.stdout, end="")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compare-ref")
    args = parser.parse_args()
    if args.compare_ref:
        run(args.compare_ref)
    run()
