"""Run Android history projections against in-memory library data and compare card ordering."""
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BIN = Path(os.getenv("MARCOMOVIE_JDK") or os.environ["JAVA_HOME"]) / "bin"

PROBE = r"""
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.json.*;
class ProjectionCheck {
    HELPERS
    static class Prefs { static final String WATCH_HISTORY="rows", FAVORITES="favorites"; }
    static class Store extends HashMap<String,Object> {
        Store edit(){return this;}
        void apply(){}
        boolean contains(String k){return containsKey(k);}
        Map<String,?> getAll(){return new HashMap<>(this);}
        String getString(String k,String v){return (String)getOrDefault(k,v);}
        boolean getBoolean(String k,boolean v){return (boolean)getOrDefault(k,v);}
        long getLong(String k,long v){return (long)getOrDefault(k,v);}
        void putString(String k,String v){put(k,v);}
        void putBoolean(String k,boolean v){put(k,v);}
        void putInt(String k,int v){put(k,v);}
    }
    static class LibraryPoster { static String cached(Object... args){return "";} }
    static class IdentityHold extends RuntimeException {}
    void check(){}
    final Store raw=new Store();
    final String owner="viewer", prefix="ct@viewer@ct_", setting="account.", pending="queue.", PROCESS="run";
    final Map<String,JSONObject> history=new HashMap<>(), favorites=new HashMap<>(), titles=new HashMap<>();
    final Map<String,List<JSONObject>> sources=new HashMap<>();
    final BIND index=new BIND(owner,2);
    final int generation=2;
    final Set<String> availableSites=new HashSet<>(), rangedFavorites=new HashSet<>();
    int wireVersion;
    JSONObject scopedSource(List<JSONObject> hits,JSONObject row){return hits==null ? null : hits.get(0);}
    JSONObject find(String kind,String ref){
        if(kind.equals("progress")){
            if(missingProgress)return null;
            progressReads.add(ref);
            return new JSONObject().put("positionMs",8500).put("durationMs",90000);
        }
        for(JSONObject node:sources.get("work"))
            if(ref.equals(node.getString("lineId")+"\nvod\nmain"))return node;
        return null;
    }
    class Cursor implements AutoCloseable {
        final String[] args;
        int index;
        final String kind;
        Cursor(String kind,String[] args){this.kind=kind;this.args=args;index=args.length;}
        boolean moveToNext(){return !(missingProgress && kind.equals("progress")) && --index>=0;}
        String getString(int i){return i==0 ? args[index] : find(kind,args[index]).toString();}
        long getLong(int i){return 7;}
        public void close(){}
    }
    class Database {
        Cursor rawQuery(String sql,String[] args){
            require(sql.contains("AND ref IN (") && args.length<=100 && args.length>0);
            require(new HashSet<>(Arrays.asList(args)).size()==args.length);
            return new Cursor(sql.contains("kind='source'") ? "source" : "progress",args);
        }
    }
    final Database db=new Database();
    boolean missingProgress;
    final List<String> progressReads=new ArrayList<>();
    JSONArray project(int wireVersion) throws Exception {
        this.wireVersion=wireVersion;
        boolean historyChanged=false,favoritesChanged=false;
        // Each real project() starts from newly read tables. The fixtures may
        // project repeatedly after discarding those tables before serialization.
        Map<String, JSONObject> favorites=new HashMap<>(this.favorites);
        Map<String, JSONObject> history=new HashMap<>(this.history);
        Map<String, JSONObject> titles=new HashMap<>(this.titles);
        Map<String, List<CardSource>> sources=new HashMap<>();
        for(Map.Entry<String,List<JSONObject>> item:this.sources.entrySet()){
            List<CardSource> list=new ArrayList<>();
            for(JSONObject node:item.getValue())list.add(new CardSource(prefix,node));
            sources.put(item.getKey(),list);
        }
        PROJECT
        return new JSONArray(raw.getString(Prefs.WATCH_HISTORY,"[]"));
    }
    void combinations(int version,boolean secondCard,boolean sample,boolean reverse) throws Exception {
        titles.put("work",new JSONObject().put("title","test"));
        history.put("work",new JSONObject().put("mediaId","work").put("lineId","A")
                .put("episodeId","ep-2").put("editionId","main").put("watchedAt",90).put("sourceId","source-A"));
        sources.put("work",new ArrayList<>());
        JSONArray rows=new JSONArray();
        for(String line : reverse ? new String[]{"B","A"} : new String[]{"A","B"}){
            String site=prefix+line;
            availableSites.add(site);
            sources.get("work").add(new JSONObject().put("lineId",line).put("vodId","vod")
                    .put("mediaId","work").put("sourceId","source-"+line).put("editionId","main"));
            index.add(line+"\nvod\nmain","work","source-"+line,true);
            JSONObject card=new JSONObject().put("site",site).put("id","vod").put("episode","第02集")
                    .put("position",line.equals("A")?22000:33000).put("updated",80);
            if(version==2)card.put("cloudMedia","work");
            if(secondCard || line.equals("A"))rows.put(card);
            raw.put(setting+"seen."+key("history",site,"vod"),true);
            JSONObject edit=new JSONObject().put("type","progress").put("conflict","peer")
                    .put("row",new JSONObject(card.toString()).put("episode","第01集"));
            if(version==2)edit.put("capturedSource","source-"+line).put("MEDIAPROP","work").put("TARGETPROP","ep-1");
            if(line.equals("B") && sample){
                raw.put(setting+"sample.b",new JSONObject().put("process",PROCESS).put("gen",generation)
                        .put("row",card).put("ep","ep-2").toString());
            } else raw.put(pending+key("progress",site,"vod")+".ep-1",edit.toString());
        }
        raw.put(Prefs.WATCH_HISTORY,rows.toString());
        String a=pending+key("progress",prefix+"A","vod")+".ep-1";
        String b=pending+key("progress",prefix+"B","vod")+".ep-1";
        for(int n=0;n<2;n++){
            JSONArray held=project(version);
            if(held.length()!=1 || held.getJSONObject(0).getInt("position")!=(secondCard?33000:22000))
                throw new AssertionError("v"+version+" B="+secondCard+" sample="+sample+" reverse="+reverse+" pass="+n+" "+held);
            require(raw.contains(a));
        }
        raw.remove(b);
        raw.remove(setting+"sample.b");
        JSONArray adopted=project(version);
        require(adopted.length()==1 && adopted.getJSONObject(0).getInt("position")==8500 && raw.contains(a));
        // A second unresolved edit for the current episode must still lock its own card.
        adopted.getJSONObject(0).put("position",27000);
        raw.put(Prefs.WATCH_HISTORY,adopted.toString());
        String current=pending+key("progress",prefix+"A","vod")+".ep-2";
        JSONObject edit=new JSONObject(raw.getString(a,"{}"));
        edit.getJSONObject("row").put("episode","第02集");
        if(version==2)edit.put("TARGETPROP","ep-2");
        raw.put(current,edit.toString());
        JSONArray locked=project(version);
        require(locked.length()==1 && locked.getJSONObject(0).getInt("position")==27000);
        raw.remove(current);
        JSONArray refreshed=project(version);
        require(refreshed.length()==1 && refreshed.getJSONObject(0).getInt("position")==8500 && raw.contains(a));
    }
    static void require(boolean ok) {
        if (!ok) throw new AssertionError("episode conflict scope");
    }
    void sameTitle() throws Exception {
        JSONObject foreign=new JSONObject().put("site","ct@other@ct_library-only")
                .put("id","first").put("title","Same show").put("position",47123);
        raw.put(Prefs.WATCH_HISTORY,new JSONArray().put(foreign).toString());
        for(String media:new String[]{"first","second","cut"}){
            titles.put(media,new JSONObject().put("title","Same show"));
            history.put(media,new JSONObject().put("mediaId",media)
                    .put("editionId",media.equals("cut")?"short":"main")
                    .put("episodeId",media.equals("second")?"s02-e1":"s01-e1")
                    .put("watchedAt",media.equals("second")?300:media.equals("cut")?200:100));
        }
        favorites.put("cut",new JSONObject().put("mediaId","cut").put("addedAt",101));
        for(int refresh=0;refresh<2;refresh++){
            progressReads.clear();
            JSONArray rows=project(2);
            require(rows.length()==4 && rows.getJSONObject(0).similar(foreign));
            require("second".equals(rows.getJSONObject(1).getString("cloudMedia")));
            require("cut".equals(rows.getJSONObject(2).getString("cloudMedia")));
            require("first".equals(rows.getJSONObject(3).getString("cloudMedia")));
            require(progressReads.size()==3 && progressReads.containsAll(Arrays.asList(
                    "first\nmain\ns01-e1","second\nmain\ns02-e1","cut\nshort\ns01-e1")));
            JSONArray saved=new JSONArray(raw.getString(Prefs.FAVORITES,"[]"));
            require(saved.length()==1 && saved.getJSONObject(0).getString("id").equals("cut"));
        }
    }
    void libraryOnly(boolean pendingEdit,boolean missing) throws Exception {
        String site=prefix+"library-only", ref=key("history",site,"work");
        JSONObject card=new JSONObject().put("site",site).put("id","work")
            .put("title","local").put("episode","ep-1").put("cloudEpisode","ep-1")
            .put("cloudEdition","main").put("cloudMedia","work")
            .put("position",21000).put("duration",70000).put("updated",40);
        raw.put(Prefs.WATCH_HISTORY,new JSONArray().put(card).toString());
        raw.put(setting+"seen."+ref,true);
        if(pendingEdit)raw.put(pending+ref,"{}");
        titles.put("work",new JSONObject().put("title","cloud").put("year",2026)
            .put("externalIds",new JSONObject().put("douban","1234567")));
        history.put("work",new JSONObject().put("mediaId","work").put("episodeId","s02-e2")
            .put("editionId","cut").put("watchedAt",90));
        missingProgress=missing;
        JSONArray projected=project(2);
        require(projected.length()==1);
        JSONObject next=projected.getJSONObject(0);
        if(pendingEdit){
            require(next.toString().equals(card.toString()) && progressReads.isEmpty());
        }else{
            require("s02-e2".equals(next.getString("cloudEpisode")) && "cut".equals(next.getString("cloudEdition")));
            require(next.getInt("position")== (missing?0:8500) && next.getInt("duration")== (missing?0:90000));
            require(next.getString("mediaYear").equals("2026") && next.getString("doubanId").equals("1234567"));
            if(!missing)require(progressReads.equals(Collections.singletonList("work\ncut\ns02-e2")));
        }
    }
    void libraryOnlyFavorite(boolean pendingEdit) throws Exception {
        String site=prefix+"library-only", ref=key("favorite",site,"work");
        JSONObject card=new JSONObject().put("site",site).put("id","work")
            .put("title","local season").put("mediaYear","1998").put("doubanId","7654321");
        raw.put(Prefs.FAVORITES,new JSONArray().put(card).toString());
        raw.put(setting+"seen."+ref,true);
        if(pendingEdit)raw.put(pending+ref,"{}");
        titles.put("work",new JSONObject().put("title","cloud season"));
        favorites.put("work",new JSONObject().put("mediaId","work").put("addedAt",80).put("pinnedRank",1));
        project(2);
        JSONArray projected=new JSONArray(raw.getString(Prefs.FAVORITES,"[]"));
        require(projected.length()==1);
        JSONObject next=projected.getJSONObject(0);
        if(pendingEdit)require(next.toString().equals(card.toString()));
        else require(next.getString("title").equals("cloud season") && !next.has("mediaYear") && !next.has("doubanId"));
        require(progressReads.isEmpty());
    }
    void checkOwner(String line, String vod) throws Exception {
        progressReads.clear();
        JSONArray recent=project(2);
        JSONArray saved=new JSONArray(raw.getString(Prefs.FAVORITES,"[]"));
        require(recent.length()==1 && saved.length()==1);
        for(JSONObject card:new JSONObject[]{recent.getJSONObject(0),saved.getJSONObject(0)}){
            require((prefix+line).equals(card.getString("site")) && vod.equals(card.getString("id")));
            require("123456".equals(card.getString("doubanId")));
        }
        JSONObject row=recent.getJSONObject(0);
        require("work".equals(row.getString("cloudMedia")) && row.getInt("position")==8500);
        require(progressReads.equals(Collections.singletonList("work\nmain\nep-5")));
    }
    void sourceWithdrawal() throws Exception {
        titles.put("work",new JSONObject().put("title","Same title")
                .put("externalIds",new JSONObject().put("douban","123456")));
        favorites.put("work",new JSONObject().put("mediaId","work").put("addedAt",70));
        history.put("work",new JSONObject().put("mediaId","work").put("lineId","A")
                .put("episodeId","ep-5").put("editionId","main").put("watchedAt",90).put("sourceId","sA"));
        List<JSONObject> bindings=new ArrayList<>();
        sources.put("work",bindings);
        for(String line:new String[]{"A","B"}){
            availableSites.add(prefix+line);
            bindings.add(new JSONObject().put("sourceId","s"+line).put("lineId",line).put("vodId","vod")
                    .put("mediaId","work").put("matchType","confirmed").put("editionId","main"));
        }
        checkOwner("A","vod");
        availableSites.remove(prefix+"A");
        checkOwner("B","vod");
        availableSites.remove(prefix+"B");
        checkOwner("A","vod"); // no online replacement, keep the original card
        availableSites.add(prefix+"B");
        checkOwner("B","vod");
        availableSites.add(prefix+"A");
        checkOwner("A","vod");

        // Local exclusion takes effect even before a revised snapshot removes the bad binding.
        raw.putBoolean(setting+"excluded.sA",true);
        checkOwner("B","vod");
        JSONObject removed=bindings.remove(0);
        history.get("work").remove("sourceId");
        titles.put("other",new JSONObject().put("title","Same title")
                .put("externalIds",new JSONObject().put("douban","654321")));
        sources.put("other",Collections.singletonList(removed.put("mediaId","other").put("sourceId","newA")));
        checkOwner("B","vod");
        raw.putBoolean(setting+"excluded.sB",true);
        checkOwner("library-only","work");
        bindings.clear();
        checkOwner("library-only","work");
        bindings.add(new JSONObject().put("sourceId","newB").put("lineId","B").put("vodId","new")
                .put("mediaId","work").put("editionId","main"));
        checkOwner("B","new");
    }
    static void conflicts() throws Exception {
        BIND index = new BIND("viewer", 2);
        String ref="source\nvod\nmain";
        index.add(ref,"work","binding",true);
        JSONObject row=new JSONObject().put("site","ct@viewer@ct_source").put("id","vod").put("episode","第01集");
        JSONObject edit=new JSONObject().put("type","progress").put("row",row).put("conflict","peer");
        JSONObject cloud=new JSONObject().put("episodeId","ep-2").put("lineId","source").put("mediaId","work");
        Map<String,JSONObject> hist=Collections.singletonMap("work",cloud);
        BIND.Blocked active = id -> false;
        JSONObject local=new JSONObject(row.toString()).put("episode","第02集");
        require(otherEpisodeHistory(edit,"viewer",index,active,hist)==cloud);
        require(sameHistoryEpisode(local,cloud));
        require(!sameHistoryEpisode(row,cloud));
        require(!sameHistoryEpisode(new JSONObject(local.toString()).put("cloudMapping","range"),cloud));
        require(!sameHistoryEpisode(new JSONObject(local.toString()).put("cloudEdition","cut"),cloud));
        require(!sameHistoryEpisode(new JSONObject(local.toString()).put("cloudMedia","different"),cloud));
        require(otherEpisodeHistory(edit,"other",index,active,hist)==null);
        require(otherEpisodeHistory(edit,"viewer",index,id -> true,hist)==null);
        require(otherEpisodeHistory(edit,"viewer",index,active,Collections.emptyMap())==null);
        for(String ep : new String[]{"ep-1","local-unknown","feature","s01e02",""}) {
            cloud.put("episodeId",ep);
            require(otherEpisodeHistory(edit,"viewer",index,active,hist)==null);
        }
        cloud.put("episodeId","ep-2");
        for(String flag : new String[]{"local","remove","MAPPING","capturedSource","MEDIAPROP","TARGETPROP"}){
            edit.put(flag,true);
            require(otherEpisodeHistory(edit,"viewer",index,active,hist)==null);
            edit.remove(flag);
        }
        edit.remove("conflict");
        require(otherEpisodeHistory(edit,"viewer",index,active,hist)==null);
        edit.put("conflict","peer");
        edit.put("capturedSource","binding").put("MEDIAPROP","work").put("TARGETPROP","ep-1");
        require(otherEpisodeHistory(edit,"viewer",index,active,hist)==cloud);
        index.add(ref,"work","another",true);
        require(otherEpisodeHistory(edit,"viewer",index,active,hist)==null);
        System.out.println("Other-episode refresh and pending edit protection passed");
    }
    void check(String kind) throws Exception {
        List<JSONObject> rows = new ArrayList<>();
        Map<String,Long> order = new HashMap<>();
        Random random = new Random(39);
        long now = 9999999L;
        for (int i=0;i<5000;i++) {
            JSONObject row=new JSONObject().put("site","a").put("id",i/2);
            if(i%2==1)row.put("cloudMapping","mapped").put("cloudMedia","season-"+i);
            if(i%4!=0)row.put("updated",random.nextInt(600));
            rows.add(row);
            if(i%3==0)order.put(CARD_REF, (long)random.nextInt(300));
        }
        List<JSONObject> expected=new ArrayList<>(rows);
        LibraryWire.count=0;
        Collections.sort(expected, (x,y)->Long.compare(rank(y,kind,order,now), rank(x,kind,order,now)));
        int old=LibraryWire.count;
        LibraryWire.count=0;
        sortProjectedCards(rows,kind,order,now);
        if(!expected.equals(rows) || LibraryWire.count != rows.size() || old <= LibraryWire.count)
            throw new AssertionError("different order, unstable ties, or repeated card identities");
        System.out.println(kind+" cards="+rows.size()+" old="+old+" new="+LibraryWire.count);
    }
    long rank(JSONObject row,String kind,Map<String,Long> order,long now) {
        Long time=order.get(CARD_REF);
        return time!=null ? time : row.optLong("updated",now);
    }
    public static void main(String[] args) throws Exception {
        new ProjectionCheck().sameTitle();
        System.out.println("Same-title season, cut, favorite and foreign account projections passed");
        for(boolean pending : new boolean[]{true,false})for(boolean missing : new boolean[]{false,true})
            new ProjectionCheck().libraryOnly(pending,missing);
        for(boolean pending : new boolean[]{true,false})new ProjectionCheck().libraryOnlyFavorite(pending);
        System.out.println("6 library-only edition/progress/favorite and pending-edit projections passed");
        new ProjectionCheck().sourceWithdrawal();
        System.out.println("10 source withdrawal, recovery, exclusion and ownership projections passed");
        conflicts();
        for(int version:new int[]{1,2})for(int bits=0;bits<8;bits++)
            new ProjectionCheck().combinations(version,(bits&1)!=0,(bits&2)!=0,(bits&4)!=0);
        System.out.println("16 multi-binding projections passed");
        for(String kind : new String[]{"favorite","history"})new ProjectionCheck().check(kind);
    }
}
"""

for edition in ("mobile", "tv"):
    root = ROOT / ("android-" + edition)
    src = root / "src/main/java/com/cloud/movie"
    if edition == "tv":
        src /= "tv"
    library = (src / "ViewingLibrary.java").read_text("utf8")
    wire = (src / "LibraryWire.java").read_text("utf8")

    def method(code, marker):
        start = code.index(marker)
        return code[start:code.index("\n    }", start) + 6]

    wire = wire.split(";", 1)[1].replace("static String label(String s) {",
                                         "static int count; static String label(String s) { count++;")
    sort = method(library, "void sortProjectedCards(")
    if edition == "tv":
        helpers = method(library, "String tvEntry(") + method(library, "String cardRef(")
        key = "cardRef(kind, row)"
    else:
        helpers = method(library, "String cardKey(")
        key = 'kind+"."+LibraryWire.label(cardKey(row))'
    projection = library.split("private void project()", 1)[1].split("sortProjectedCards(visible", 1)[0]
    assert projection.count("raw.getAll()") == 1, "expected one preferences snapshot per projection"
    jar = root / "tests/lib/json-20240303.jar"
    with tempfile.TemporaryDirectory() as temp:
        java = Path(temp) / "ProjectionCheck.java"
        tv = edition == "tv"
        binding = ("Tv" if tv else "") + "ManagedResumeBindings"
        bind_java = Path(temp) / (binding + ".java")
        bind_java.write_text((src / bind_java.name).read_text("utf8").split(";", 1)[1], "utf8")
        wire_java = Path(temp) / "LibraryWire.java"
        wire_java.write_text(wire, "utf8")
        helpers += next(line for line in library.splitlines() if "private String key(" in line)
        helpers += method(library, "static boolean plainActive(")
        helpers += method(library, "boolean projectHidden(")
        helpers += library[library.index("private interface ProjectionTarget"):library.index("private void project()")]
        body = library.split("private void project()", 1)[1]
        start = "Set<String> pendingProgress" if tv else "Map<String,?> projectionState"
        body = body[body.index(start):body.index("if(!WorkerPreferences.persist(ed))")]
        scope_java = Path(temp) / ("TvSourceEdition.java" if tv else "MobileEpisodeScope.java")
        scope_java.write_text((src / scope_java.name).read_text("utf8").split(";", 1)[1], "utf8")
        test = PROBE.replace("BIND",binding).replace("MAPPING","ownerCard" if tv else "mapped")
        extra = []
        if tv:
            helpers += method(library, "static JSONObject otherEpisodeHistory(")
            helpers += method(library, "static boolean sameHistoryEpisode(")
            assert "otherEpisodeHistory(intent,owner,index," in projection and "sameHistoryEpisode(row,other)" in projection
        else:
            policy = Path(temp) / "MobileHistoryProjection.java"
            code = (src / policy.name).read_text("utf8").split(";", 1)[1]
            assert "new MobileHistoryProjection(" in projection and "localHistory.keepLocal(row, local)" in projection
            assert "otherEpisodeHistory(intent, owner, index," in code and "sameHistoryEpisode(row, other)" in code
            policy.write_text(code, "utf8")
            extra.append(policy)
            for name in ("otherEpisodeHistory", "sameHistoryEpisode"):
                test = test.replace(name + "(", policy.stem + "." + name + "(")
        test = test.replace("MEDIAPROP","sampleMedia" if tv else "capturedMedia")
        test = test.replace("TARGETPROP","sampleTarget" if tv else "capturedEpisode")
        test = test.replace("PROJECT", body).replace("HELPERS", helpers + sort).replace("SharedPreferences.Editor", "Store")
        java.write_text(test.replace("CARD_REF",key), "utf8")
        print(edition, flush=True)
        subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", jar, java, bind_java, scope_java,
                        wire_java, *extra], check=True)
        subprocess.run([BIN / "java", "-cp", temp + os.pathsep + str(jar), "ProjectionCheck"], check=True)
