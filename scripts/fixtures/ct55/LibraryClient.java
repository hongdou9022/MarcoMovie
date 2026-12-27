// The runner inserts the client's actual SQLite, projection, scheduling and outbox methods.
import java.io.*;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

class ViewingLibrary extends Host {
    static final String PROCESS="fixture";
    static final Map<String,Long> seeks=new HashMap<>(),due=new HashMap<>();
    static final Map<String,ScheduledFuture<?>> alarms=new HashMap<>();
    static ViewingLibrary active;
    final String owner="same-account", device="DEVICE", setting="library."+owner+".", pending=setting+"edit.";
    final String prefix="ct@"+owner+"@ct_", site=prefix+"line";
    final MainActivity a=new MainActivity();
    final SharedPreferences raw=new SharedPreferences();
    final Object writeLock=raw;
    final long generation=1;
    long login=generation;
    int wireVersion=1;
    SQLiteDatabase db;
    BIND resumeBindings;
    static class IdentityHold extends Exception { IdentityHold(String reason){super(reason);} }
    static class Observation { String site,id,media,owner; }
    Observation observation;
    void check() throws IOException {if(a.privateMode||login!=generation)throw new IOException();}
    void warmResumeBindings(){}
    boolean quarantine(JSONObject o){return false;}
    void negotiate(JSONObject capabilities,String flight){require(wireVersion==1,"unexpected negotiation");}
    interface Write {void run()throws Exception;}
    void localEdit(Write w,Runnable saved,Runnable failed) throws Exception {w.run();saved.run();}
    String knownSeries(JSONObject row){throw new AssertionError();}
    String historyOwner(JSONObject row){throw new AssertionError();}
    boolean selectedOwner(String s,String v,String m,String e,String ep){throw new AssertionError();}
    JSONObject favoriteBinding(String s,String v,String ed){throw new AssertionError();}
    JSONObject manageBatch(String name,JSONObject edit){throw new AssertionError();}
    // HISTORY_SCENARIOS

    // CLIENT
    // SYNC_SCENARIOS

    JSONArray cards(String field){return new JSONArray(raw.getString(field,"[]"));}
    // With Serial GC a full collection moves surviving objects into the tenured
    // pool. Reading the whole heap here would include a fresh allocation buffer.
    static final MemoryPoolMXBean tenured=ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(p->p.getName().equals("Tenured Gen")).findFirst().orElseThrow();
    static long liveHeap() {
        System.gc();
        return tenured.getUsage().getUsed();
    }

    void benchmark(int count, String version, boolean cached) throws Exception {
        boolean batched=!version.equals("baseline");
        wireVersion=2;
        open();
        com.sun.management.ThreadMXBean threads=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        long thread=Thread.currentThread().getId();
        long[] elapsed=new long[5],allocated=new long[5],used=new long[5],progress=new long[5];
        try {
            if(cached)project();
            for(int i=-2;i<elapsed.length;i++){
                if(!cached)raw.data.clear();
                db.queries=0;
                db.progressNanos=0;
                System.gc();
                for(MemoryPoolMXBean pool:ManagementFactory.getMemoryPoolMXBeans())pool.resetPeakUsage();
                long before=threads.getThreadAllocatedBytes(thread);
                long start=System.nanoTime();
                project();
                long duration=System.nanoTime()-start;
                long delta=threads.getThreadAllocatedBytes(thread)-before;
                long peak=ManagementFactory.getMemoryPoolMXBeans().stream().filter(p->p.getType()==MemoryType.HEAP)
                        .mapToLong(p->p.getPeakUsage().getUsed()).sum();
                if(i>=0){elapsed[i]=duration;allocated[i]=delta;used[i]=peak;progress[i]=db.progressNanos;}
                int expected=1+(batched?(count+99)/100:count);
                require(db.queries==expected,"SQL "+db.queries+" expected "+expected);
                if(batched){
                    require(db.maxBinds==Math.min(count,100),"batch size");
                    db.verifyPlan();
                }
                JSONArray history=cards(Prefs.WATCH_HISTORY);
                require(history.length()==count && cards(Prefs.FAVORITES).length()==count,"card count");
                for(int j=0;j<count;j++){
                    JSONObject row=history.getJSONObject(j);
                    int n=count-j-1;
                    require(row.getLong("position")==7000+n && row.getLong("duration")==1800000
                            && row.getString("cloudMedia").equals(String.format(Locale.ROOT,"work-%05d",n))
                            && row.getString("cloudEpisode").equals("s02-e6")
                            && row.getString("cloudEdition").equals("cut"),"wrong target "+row);
                }
            }
            Arrays.sort(elapsed);Arrays.sort(allocated);Arrays.sort(used);Arrays.sort(progress);
            Files.writeString(Path.of("projection.json"),raw.getString(Prefs.WATCH_HISTORY,"")+"\n"+raw.getString(Prefs.FAVORITES,""));
            // One separate pass with the cursor closing and the projection maps still reachable.
            // Full collections must not affect the timing or allocation samples above.
            if(!cached)raw.data.clear();
            long[] retained={-1};
            db.afterScan=()->retained[0]=liveHeap();
            long beforeScan=liveHeap();
            db.queries=0;
            project();
            db.afterScan=null;
            require(retained[0]>=0,"main cursor was not observed");
            System.out.printf(Locale.ROOT,"%s %s %s n=%d queries=%d max_batch=%d ms=%.3f progress_ms=%.3f allocated=%d heap_pool_peaks=%d scan_live_delta=%d SQLite=%s%n",
                    device,version,cached?"cached":"cold",count,db.queries,db.maxBinds,elapsed[2]/1e6,progress[2]/1e6,
                    allocated[2],used[2],retained[0]-beforeScan,db.connection.getDatabase().libversion());
            if(cached)return;
            // Keep only the main-edition third. Simulate a backlog of old timer
            // samples. Each must resolve its own source and observe the peer revision.
            wireVersion=1;
            raw.data.clear();
            int samples=0;
            for(int n=0;n<count;n+=3){
                String line=prefix+"line-0",vod="vod-"+n;
                JSONObject row=new JSONObject().put("site",line).put("id",vod).put("episode","S02E06");
                raw.data.put(sampleKey(line,vod),new JSONObject().put("row",row).put("ep","s02-e6")
                        .put("observed",0).toString());
                samples++;
            }
            db.queries=0;
            project();
            require(db.queries==1+2*(batched?(samples+99)/100:samples),"sample queries "+db.queries);
            require(raw.data.keySet().stream().noneMatch(k->k.startsWith(setting+"sample.")),"stale samples");
            System.out.println(device+" stale samples="+samples+" SQL="+db.queries);
        } finally {db.close();}
    }

    // Same-account change log. A separate process plays each leg. No HTTP or user data.
    JSONArray log=new JSONArray();
    int reads,writes,requests,callbacks;
    boolean offline;
    final Queue<JSONObject> injected=new ArrayDeque<>();
    JSONObject change(String kind,String key,JSONObject value) {
        return new JSONObject().put("kind",kind).put("key",key).put("revision",log.length()+1)
                .put("deleted",value==null).put("value",value);
    }
    JSONObject page(long upper,JSONArray changes,String token){
        return new JSONObject().put("schemaVersion",wireVersion).put("revision",upper)
                .put("changes",changes).put("hasMore",token!=null).put("nextPage",token).put("nextCursor",upper);
    }
    JSONObject request(String path,JSONObject body) throws Exception {
        requests++;
        if(offline)throw new IOException("synthetic outage");
        if(!injected.isEmpty())return injected.remove();
        if(expireContinuation && body!=null && body.has("page")){
            expireContinuation=false;
            throw new Rejected(409,"{\"error\":\"snapshot_required\"}");
        }
        if(historyTest && path.equals("me/library/sync"))return historySync(body);
        if(scenario && path.equals("me/library/sync") && body.getJSONArray("operations").length()!=0)
            return publish(body);
        if(path.equals("me/capabilities"))return new JSONObject().put("librarySync",
                new JSONObject().put("enabled",true).put("schemaVersion",1));
        if(path.equals("me/library/state"))return new JSONObject().put("revision",log.length())
                .put("minRevision",0).put("deviceSeq",raw.getLong(setting+"seq",0));
        if(path.startsWith("me/library/snapshot?"))return page(log.length(),log,null);
        require(path.equals("me/library/sync"),"unexpected path "+path);
        JSONArray ops=body.getJSONArray("operations");
        int start=body.getInt("cursor");
        JSONObject receipt=null;
        if(ops.length()==0)reads++;
        else {
            writes++;
            require(ops.length()==1 && start==log.length(),"unexpected operation group or cursor");
            JSONObject op=ops.getJSONObject(0);
            require("show".equals(op.getString("mediaId")),"cross-media upload");
            String type=op.getString("type");
            String kind=type.substring(0,type.indexOf('.'));
            if(kind.equals("favorite"))op.put("addedAt",now);
            if(kind.equals("history"))op.put("watchedAt",now);
            String key=kind.equals("progress")?op.getString("episodeId"):"show";
            log.put(change(kind,key,type.endsWith(".remove")?null:op));
            receipt=new JSONObject().put("batchId",body.getString("batchId"))
                    .put("deviceSeq",body.getLong("deviceSeq")).put("appliedRevision",log.length());
        }
        JSONArray changes=new JSONArray();
        for(int i=start;i<log.length();i++)changes.put(log.getJSONObject(i));
        return page(log.length(),changes,null).put("receipt",receipt);
    }

    void bootstrap() throws Exception {
        log.put(change("media","show",new JSONObject().put("mediaId","show").put("title","合成剧")));
        log.put(change("source","binding",new JSONObject().put("mediaId","show").put("sourceId","binding")
                .put("lineId","line").put("vodId","vod").put("editionId","main")));
        open();
        try {pages(true,null);} finally {db.close();}
        raw.edit().putString(setting+"device",device).putLong(setting+"checked",now).putLong(setting+"last",now-5000).apply();
    }

    void event(String field,JSONObject row,boolean boundary) {
        WatchHistory.boundary=boundary;
        JSONArray after=row==null?new JSONArray():new JSONArray().put(row);
        SharedPreferences.Editor edit=raw.edit();
        record(a,owner,edit,field,cards(field),after);
        edit.putString(field,after.toString()).apply();
    }
    JSONObject row(int ep,int position){
        return new JSONObject().put("site",site).put("id","vod").put("title","合成剧")
                .put("episode","第"+ep+"集").put("position",position).put("duration",90000).put("updated",now);
    }
    void verifyCard(int ep,int position,boolean favorite){
        JSONArray history=cards(Prefs.WATCH_HISTORY);
        require(history.length()==1 && cards(Prefs.FAVORITES).length()==(favorite?1:0),"missing card "+raw.data);
        JSONObject card=history.getJSONObject(0);
        require(card.getInt("position")==position && ("ep-"+ep).equals(card.getString("cloudEpisode"))
                && site.equals(card.getString("site")),"wrong card "+card);
    }

    void peerEpisode() {
        JSONObject next=new JSONObject().put("mediaId","show").put("episodeId","ep-2")
                .put("editionId","main").put("lineId","line").put("episodeLabel","第2集");
        log.put(change("history","show",new JSONObject(next.toString()).put("watchedAt",now)));
        log.put(change("progress","ep-2",next.put("positionMs",19000).put("durationMs",90000)
                .put("updatedAt",now).put("deviceId","peer")));
    }

    void alarmCheck(boolean manual) throws Exception {
        bootstrap();
        event(Prefs.WATCH_HISTORY,row(1,24000),true);
        IO.advance(250);verifyCard(1,24000,false);
        long last=raw.getLong(setting+"last",0);
        require(last==now && !hasWork(),"initial upload");
        int sent=writes;
        if(manual){
            foreground(a);
            IO.advance(100);
            manualProgressSync(()->callbacks++);
            require(callbacks==1 && raw.getLong(setting+"last",0)==now,"manual failed");
            IO.advance(100);peerEpisode();
            IO.advance(100);foreground(a);
            int before=reads;
            IO.advance(3699);
            require(reads==before,"early read before the first alarm");
            IO.advance(1);
            require(reads==before+1,"new foreground lost after manual sync");
            verifyCard(2,19000,false);
        }else{
            IO.advance(100);
            log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
            event(Prefs.WATCH_HISTORY,row(1,24000),true);
            require(hasWork(),"no duplicate boundary");
            int before=requests;
            foreground(a);
            IO.advance(250);
            require(requests!=before || raw.getLong(setting+"last",0)==last,"no request advanced last");
            require(requests==before+1 && raw.getLong(setting+"last",0)==now,"merged read missed 250ms alarm");
            IO.advance(350);
            require(requests==before+1,"no read after duplicate boundary");
            verifyCard(1,24000,true);
        }
        int done=requests;
        IO.advance(8000);
        require(writes==sent && requests==done && alarms.isEmpty(),"unwanted upload or repeated read");
        if(!manual){
            long synced=raw.getLong(setting+"last",0);
            raw.edit().putString(setting+"status","before duplicate").apply();
            event(Prefs.WATCH_HISTORY,row(1,24000),true);
            IO.advance(250);
            require(needsResumeRead(),"duplicate suppressed a later resume check");
            require(requests==done && !hasWork() && synced==raw.getLong(setting+"last",0)
                    && "before duplicate".equals(raw.getString(setting+"status","")),"fake sync on write-only alarm");
            foreground(a);
            IO.advance(100);
            event(Prefs.WATCH_HISTORY,row(1,24000),true);
            IO.advance(250);
            require(requests==done+1 && writes==sent && !needsResumeRead(),"earlier boundary lost queued read");
            IO.advance(4000);
            require(requests==done+1 && alarms.isEmpty(),"old timer fired twice");
        }
        System.out.println(device+(manual?" new foreground after manual":" duplicate boundary with foreground")+" PASS");
    }

    void visiblePage(boolean history) throws Exception {
        bootstrap();
        String kind=history?Prefs.WATCH_HISTORY:Prefs.FAVORITES;
        a.ui.defer=true;
        callbacks=-1;
        a.draw=()->{
            if(callbacks<0)require(cards(kind).length()==0,"page not empty");
            else require(cards(kind).length()>0,"redraw before commit");
            callbacks++;
        };
        if(history)a.historyPage();
        else new FavoritesScreen(a).show();
        require(callbacks==0 && !alarms.isEmpty(),"initial page read");
        if(history)peerEpisode();
        else log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
        IO.advance(600);
        require(reads==1 && callbacks==0 && cards(kind).length()==1,"missing read or inline redraw");
        a.ui.drain();
        int clears=history && device.equals("tv")?0:1;
        require(callbacks==1 && a.body.clears==clears && a.captures==1 && a.restores==1,
                "empty page did not redraw with focus preservation");
        IO.advance(5000);
        require(reads==1 && alarms.isEmpty(),"redraw loop");
        foreground(a);IO.advance(600);a.ui.drain();
        require(reads==2 && callbacks==1,"unchanged projection redrew");
        if(history)log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
        else peerEpisode();
        foreground(a);IO.advance(4000);a.ui.drain();
        require(reads==3 && callbacks==1,"unrelated projection redrew");

        // Real projection and delayed UI dispatch, with an intervening page or account change.
        Screen first=a.current;
        log.put(change("favorite","show",null));
        log.put(change("history","show",null));
        foreground(a);IO.advance(4000);
        require(!a.ui.posted.isEmpty(),"missing delayed post");
        a.current=new Screen();
        a.current.historyChanged=a.current.favoritesChanged=()->{throw new AssertionError("wrong page");};
        a.ui.drain();
        a.current=first;
        first.historyChanged=first.favoritesChanged=()->callbacks++;
        peerEpisode();
        foreground(a);IO.advance(4000);
        require(!a.ui.posted.isEmpty(),"missing account post");
        login++;a.ui.drain();login=generation;
        require(callbacks==1,"stale UI callback");

        a.foreground=false;
        log.put(change("history","show",null));
        log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
        foreground(a);IO.advance(4000);a.ui.drain();
        require(callbacks==1 && a.libraryResume!=null,"background redraw");
        a.foreground=true;a.libraryResume.run();a.libraryResume=null;a.ui.drain();
        require(callbacks==2 && alarms.isEmpty(),"missing or duplicate shelf redraw");
        System.out.println(device+" "+kind+" empty -> visible, unchanged, other list, page, account and resume PASS");
    }

    void replay(String mode,Path file,boolean baseline) throws Exception {
        bootstrap();
        if(mode.equals("publish")){
            JSONObject item=row(1,24000);
            event(Prefs.WATCH_HISTORY,item,true);
            event(Prefs.FAVORITES,item,false);
            IO.advance(249);require(writes==0,"early write");
            IO.advance(1);require(writes==3 && !hasWork(),"write coalescing");
            verifyCard(1,24000,true);
            Files.writeString(file,log.toString());
            System.out.println(device+" first episode + favorite uploaded at 250ms");
            return;
        }
        log=new JSONArray(Files.readString(file));
        String retained=setting+"retained.test";
        String conflict=pending+"favorite.unrelated";
        raw.edit().putString(retained,"local-only").putString(conflict,"{\"conflict\":\"pending\"}").apply();
        onRevision(a,"somebody-else",log.length());
        require(alarms.isEmpty(),"other owner");
        foreground(a);foreground(a);
        IO.advance(599);require(reads==0,"early read");
        IO.advance(1);
        if(baseline){
            require(reads==0 && alarms.isEmpty(),"baseline should skip a five-second return");
            System.out.println(device+" baseline skipped recent foreground, no read queued="+alarms.isEmpty());
            return;
        }
        require(reads==1 && callbacks==0 && cursor()==log.length(),"foreground did not read");
        require(raw.contains(retained)&&raw.contains(conflict),"lost retained sample or conflict");
        if(mode.equals("exchange")){
            verifyCard(1,24000,true);
            event(Prefs.WATCH_HISTORY,row(2,19000),true);
            event(Prefs.FAVORITES,null,false);
            IO.advance(250);
            require(writes==3 && !hasWork(),"return boundary");
            verifyCard(2,19000,false);
            Files.writeString(file,log.toString());
            System.out.println(device+" received 24s + favorite at 600ms, sent E2 19s + removal after 250ms");
        }else{
            verifyCard(2,19000,false);
            System.out.println(device+" received E2 19s + removal at 600ms");
        }
        int episode=mode.equals("exchange")?2:3;
        if(episode==3){
            event(Prefs.WATCH_HISTORY,row(3,20000),true);
            IO.advance(250);verifyCard(3,20000,false);
        }
        int saved=writes;
        event(Prefs.WATCH_HISTORY,row(episode,33000),false);
        int before=reads;
        foreground(a);foreground(a);
        IO.advance(3999);
        require(reads==before && writes==saved,"early foreground or timed upload");
        IO.advance(1);
        require(reads==before+1 && writes==saved && raw.contains(sampleKey(site,"vod")),"timer promotion");
        foreground(a);
        IO.advance(100);
        manualProgressSync(()->callbacks++);
        require(callbacks==1 && writes==saved+1 && !raw.contains(sampleKey(site,"vod")),"manual boundary");
        verifyCard(episode,33000,false);
        int manualRequests=requests;
        IO.advance(4000);
        require(requests==manualRequests,"redundant auto read after successful manual sync");
        int initial=reads;
        log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
        raw.edit().putLong(setting+"hint",log.length()).apply(); // restart with a lost alarm
        onRevision(a,owner,log.length());onRevision(a,owner,log.length());
        IO.advance(449);require(reads==initial,"hint early");
        IO.advance(1);require(reads==initial+1,"persisted hint ignored");
        verifyCard(episode,33000,true);
        onRevision(a,owner,log.length());
        require(alarms.isEmpty(),"consumed hint repeated");
        foreground(a);
        raw.edit().putLong(setting+"retry",now+6000).apply();
        int blocked=requests;
        IO.advance(5999);require(requests==blocked,"bypassed retry after alarm");
        IO.advance(1);require(requests==blocked+1,"cooldown never recovered");
        raw.edit().putLong(setting+"capabilityRetry",now+7000).apply();
        foreground(a);IO.advance(6999);require(requests==blocked+1,"capability cooldown");
        IO.advance(1);require(requests==blocked+2,"capability recovery");
        offline=true;
        event(Prefs.WATCH_HISTORY,row(episode,35000),true);
        IO.advance(250);require(hasWork(),"lost offline flight");
        offline=false;
        foreground(a);IO.advance(600);
        require(!hasWork() && writes==saved+2,"offline recovery");
        verifyCard(episode,35000,true);
        int limit=requests;
        foreground(a);login++;
        IO.advance(4000);require(requests==limit,"stale generation");
        login=generation;foreground(a);a.privateMode=true;
        IO.advance(4000);require(requests==limit,"private");
        a.privateMode=false;raw.edit().putBoolean(setting+"enabled",false).apply();
        foreground(a);onRevision(a,owner,log.length()+1);IO.advance(60000);
        require(requests==limit && raw.contains(retained) && raw.contains(conflict),"disabled or local data lost");
        System.out.println(device+" rapid return 4000ms / hint 450ms / manual 33s / offline 35s / retry and account gates passed");
    }

    void pageChecks() throws Exception {
        bootstrap();
        open();
        try{
            JSONObject history=new JSONObject().put("mediaId","show").put("editionId","main")
                    .put("episodeId","ep-1").put("watchedAt",now).put("lineId","line");
            JSONObject p=new JSONObject().put("mediaId","show").put("editionId","main")
                    .put("episodeId","ep-1").put("positionMs",9500).put("durationMs",90000);
            JSONObject h=change("history","show",history),first=change("progress","one",p);
            injected.add(page(4,new JSONArray().put(h),"a.a"));
            injected.add(page(4,new JSONArray().put(first),"a.a"));
            try{pages(false,null);throw new AssertionError("repeated token");}catch(IOException expected){}
            require(cursor()==2 && find("history","show")==null,"partial publish");
            injected.add(page(4,new JSONArray().put(h),"a.a"));
            injected.add(page(4,new JSONArray().put(h).put(first),null));
            pages(false,null);
            project();verifyCard(1,9500,false);
            JSONObject other=change("progress","other",new JSONObject(p.toString()).put("positionMs",65500)).put("revision",5);
            injected.add(page(5,new JSONArray().put(other),null));
            pages(false,null);
            int expected=find("progress","show\nmain\nep-1").getInt("positionMs");
            project();verifyCard(1,expected,false);
            String sample=sampleKey(site,"vod");
            raw.edit().putString(sample,new JSONObject().put("row",row(1,12500)).put("ep","ep-1")
                    .put("observed",2).toString()).apply();
            project();require(!raw.contains(sample),"peer revision should retire stale sample");
            JSONObject remove=change("progress","one",null).put("revision",6);
            JSONObject removeOther=change("progress","other",null).put("revision",7);
            injected.add(page(7,new JSONArray().put(remove).put(removeOther),null));
            pages(false,null);
            project();verifyCard(1,0,false);
            require(cards(Prefs.WATCH_HISTORY).getJSONObject(0).getInt("duration")==0,"stale duration");
        }finally{db.close();}
        System.out.println(device+" page replay, token rejection, duplicate refs, stale sample and missing row passed");
    }
    // Exercise a legacy snapshot allowed by identity(): a source needs no sourceId
    // to be stored. It must not poison the scan or authorize resume borrowing.
    void mixedProjection() throws Exception {
        bootstrap();
        peerEpisode();
        // Before CT55 mobile wrote even unchanged false flags. Start with the
        // explicit default so both generations have the same preference keys.
        raw.data.put(setting+key("hidden",site,"vod"),false);
        log.put(change("source","orphan",new JSONObject().put("mediaId","unlisted")
                .put("lineId","old").put("vodId","missing").put("editionId","main")));
        log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("addedAt",now)));
        open();
        try {
            pages(true,null);
            // Two legacy preference names resolve to one exact progress ref.
            String sample=new JSONObject().put("row",row(2,11000)).put("ep","ep-2").put("observed",0).toString();
            raw.data.put(setting+"sample.legacy1",sample);
            raw.data.put(setting+"sample.legacy2",sample);
            project();
            require(db.maxBinds<=1 && !raw.contains(setting+"sample.legacy1") && !raw.contains(setting+"sample.legacy2"),
                    "duplicate progress binds or missing callbacks");
            verifyCard(2,19000,true);
            require(resumeBindings.activeMedia("old\nmissing\nmain","",id->false).isEmpty(),"trusted orphan");
            require(resumeBindings.activeMedia("line\nvod\nmain","binding",id->false).equals("show"),
                    "orphan suppressed valid binding");
            StringBuilder output=new StringBuilder();
            output.append(cards(Prefs.WATCH_HISTORY)).append('\n').append(cards(Prefs.FAVORITES)).append('\n');

            wireVersion=2;
            // A disputed range still forces the TV/phone favorite onto its own subject.
            JSONObject season=new JSONObject().put("kind","season").put("season",2);
            log.put(change("source","blocked",new JSONObject().put("mediaId","show").put("sourceId","blocked")
                    .put("lineId","line").put("vodId","vod").put("editionId","main")
                    .put("status","disputed").put("scope",season)));
            log.put(change("favorite","show",new JSONObject().put("mediaId","show").put("pinnedRank",2)));
            for(int i=0;i<3;i++){
                String media="tie"+i, id="vod"+i;
                String ep=i==0?LibraryWire.localEpisode(id,"",0):i==1?"s02-e001":"ep-9";
                log.put(change("media",media,new JSONObject().put("mediaId",media).put("title","合成\"剧\n"+i)
                        .put("profile",new JSONObject().put("extra",true)).put("year",2025)));
                JSONObject src=new JSONObject().put("mediaId",media).put("sourceId",id).put("vodId",id)
                        .put("lineId","line").put("editionId","main");
                if(i==1)src.put("scope",season).put("mapping",new JSONObject().put("mode","identity"));
                log.put(change("source",id,src));
                log.put(change("favorite",media,new JSONObject().put("mediaId",media).put("addedAt",now)));
                JSONObject h=new JSONObject().put("mediaId",media).put("editionId","main").put("episodeId",ep)
                        .put("watchedAt",now).put("lineId","offline").put("hidden",true);
                log.put(change("history",media,h));
                log.put(change("progress",media,new JSONObject(h.toString()).put("positionMs",100+i)));
            }
            pages(true,null);
            project();
            require(resumeBindings.activeMedia("line\nvod\nmain","binding",id->false).isEmpty(),"disputed duplicate");
            require(cards(Prefs.FAVORITES).getJSONObject(0).getString("site").equals(prefix+"library-only"),
                    "ranged favorite or rank lost");
            require(raw.getBoolean(setting+key("hidden",site,"vod1\ntie1"),false),"mapped hidden key");
            require(raw.getBoolean(setting+key("hidden",site,"vod2"),false),"plain hidden key");
            require(raw.getInt(setting+key("rank",prefix+"library-only","show"),0)==2,"wrong rank key");
            String retained=setting+"retained.test";
            raw.data.put(retained,"untouched");
            raw.data.put(pending+key("history",site,"vod1\ntie1"),"{\"conflict\":\"unresolved\"}");
            for(int i=0;i<2;i++){
                project();
                require("untouched".equals(raw.data.get(retained)),"retained sample modified");
                output.append(new TreeMap<>(raw.data)).append('\n');
            }
            Files.writeString(Path.of("mixed.txt"),output);
            Map<String,Object> before=new HashMap<>(raw.data);
            BIND previous=resumeBindings;
            db.afterScan=()->login++;
            try {project();throw new AssertionError("cancelled projection committed");}
            catch(IOException expected){require(login!=generation,"unexpected cancellation");}
            require(before.equals(raw.data)&&previous==resumeBindings,"changed account was published");
        } finally {db.close();}
        System.out.println(device+" legacy orphan, disputed range, tied cards, exact keys and generation guard PASS");
    }

    void scopedSamples() throws Exception {
        wireVersion=2;
        log=new JSONArray();
        log.put(change("media","show",new JSONObject().put("mediaId","show").put("title","合成剧")));
        for(int season=1;season<=2;season++){
            String source="season-"+season;
            log.put(change("source",source,new JSONObject().put("sourceId",source).put("mediaId","show")
                    .put("lineId","line").put("vodId","vod").put("editionId","cut")
                    .put("scope",new JSONObject().put("kind","season").put("season",season))));
            log.put(change("progress",source,new JSONObject().put("mediaId","show").put("editionId","cut")
                    .put("episodeId","s0"+season+"-e001").put("positionMs",season*11000).put("durationMs",90000)));
        }
        log.put(change("history","show",new JSONObject().put("mediaId","show").put("episodeId","s02-e001")
                .put("lineId","line").put("sourceId","season-2").put("editionId","cut").put("watchedAt",now)));
        open();
        try {
            pages(true,null);
            JSONObject sample=new JSONObject().put("ep","s02e01").put("observed",3)
                    .put("capturedSource","season-2").put("capturedSourceRevision",4)
                    .put("row",row(1,5000).put("episode","S02E01").put("cloudEdition","cut"));
            String key=sampleKey(site,"vod");
            raw.data.put(key,sample.toString());
            raw.data.put(setting+"excluded.season-2",true);
            project();
            JSONObject placeholder=cards(Prefs.WATCH_HISTORY).getJSONObject(0);
            require(raw.contains(key) && placeholder.getString("site").equals(prefix+"library-only")
                    && placeholder.getInt("position")==22000,"excluded season lost sample or borrowed another season");
            raw.data.remove(setting+"excluded.season-2");
            raw.data.put(key,sample.put("capturedSourceRevision",2).toString());
            project();
            require(raw.contains(key),"stale source stamp discarded sample");
            raw.data.put(key,sample.put("capturedSourceRevision",4).toString());
            String ack=setting+"own."+pending+key("progress",site,"vod")+".s02e01";
            raw.data.put(ack,5L);
            project();
            require(raw.contains(key),"own earlier receipt discarded sample");
            raw.data.remove(ack);
            project();
            JSONObject card=cards(Prefs.WATCH_HISTORY).getJSONObject(0);
            require(!raw.contains(key) && card.getInt("position")==22000 && card.getString("site").equals(site)
                    && card.getString("cloudEpisode").equals("s02-e001"),"wrong season or revision");
            JSONObject duplicate=new JSONObject(log.getJSONObject(3).getJSONObject("value").toString()).put("sourceId","extra");
            injected.add(page(7,new JSONArray().put(change("source","extra",duplicate)),null));
            pages(false,null);
            raw.data.put(key,sample.toString());
            project();require(raw.contains(key),"overlapping scopes discarded sample");
        }finally{db.close();}
        System.out.println(device+" season scopes, exclusion, changed binding, own receipt and ambiguity passed");
    }

    // MOBILE_SHELF
    public static void main(String[] args) throws Exception {
        active=new ViewingLibrary();
        boolean baseline=args[1].equals("baseline");
        if(args[0].startsWith("history-")){
            active.historyOrder(args[0],Path.of(args[2]),args[1].equals("current"));
            return;
        }
        if(active.scenario(args[0],Path.of(args[2])))return;
        // MOBILE_ENTRY
        if(args[0].equals("bench") || args[0].equals("cached"))
            active.benchmark(Integer.parseInt(args[2]),args[1],args[0].equals("cached"));
        else if(args[0].startsWith("visible-"))active.visiblePage(args[0].equals("visible-history"));
        else if(args[0].startsWith("alarm-"))active.alarmCheck(args[0].equals("alarm-manual"));
        else if(args[0].equals("mixed"))active.mixedProjection();
        else if(args[0].equals("pages")){active.pageChecks();active.scopedSamples();}
        else active.replay(args[0],Path.of(args[2]),baseline);
    }
}
