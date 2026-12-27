    // CT-67. Each leg runs in a new JVM with its own SQLite mirror and synthetic preferences.
    boolean scenario;
    boolean expireContinuation;
    JSONObject acceptedRequest,acceptedResponse;
    final List<String> submitted=new ArrayList<>();
    final String disputed=pending+key("progress",site,"vod")+".ep-4";
    String frozen;
    JSONObject publish(JSONObject request) throws Exception {
        if(acceptedRequest!=null){
            require(acceptedRequest.similar(request),"retry replaced the accepted flight");
            acceptedRequest=null;
            return acceptedResponse;
        }
        JSONArray ops=request.getJSONArray("operations");
        require(ops.length()==1,"unexpected v1 operation count");
        JSONObject op=ops.getJSONObject(0);
        String type=op.getString("type"),media=op.getString("mediaId"),ep=op.getString("episodeId");
        require("main".equals(op.getString("editionId")),"unexpected edition on v1");
        String kind=type.substring(0,type.indexOf('.'));
        String id=kind.equals("progress")?media+"-"+ep:media;
        long base=0;
        for(int i=log.length()-1;i>=0;i--){
            JSONObject entry=log.getJSONObject(i);
            if(kind.equals(entry.getString("kind")) && id.equals(entry.getString("key"))){
                base=entry.getLong("revision");break;
            }
        }
        if(base!=op.getLong("baseRevision"))throw new Rejected(409,"{\"error\":\"conflict\"}");
        require(request.getLong("deviceSeq")==raw.getLong(setting+"seq",0)+1,"device sequence");
        JSONObject value=new JSONObject(op.toString());
        if(kind.equals("history"))value.put("watchedAt",now);
        else value.put("progressId",id).put("updatedAt",now);
        submitted.add(media+"/"+ep+"/"+op.optString("intent",type)+"/"+op.optInt("positionMs"));
        log.put(change(kind,id,value));
        JSONObject receipt=new JSONObject().put("batchId",request.getString("batchId"))
                .put("deviceSeq",request.getLong("deviceSeq")).put("appliedRevision",log.length());
        JSONArray changes=new JSONArray();
        for(int i=request.getInt("cursor");i<log.length();i++)changes.put(log.get(i));
        writes++;
        JSONObject response=page(log.length(),changes,null).put("receipt",receipt);
        if(expireContinuation){
            acceptedRequest=request;
            acceptedResponse=response;
            return page(log.length(),new JSONArray(),"next.part").put("receipt",receipt);
        }
        return response;
    }

    JSONObject remote(String media,int ep,int position){
        return new JSONObject().put("mediaId",media).put("episodeId","ep-"+ep).put("lineId","line")
                .put("editionId","main").put("progressId",media+"-ep-"+ep).put("playSessionId","remote")
                .put("sessionSeq",1).put("positionMs",position).put("durationMs",3188000).put("updatedAt",now);
    }
    void remoteEpisode(String media,int ep,int position){
        JSONObject value=remote(media,ep,position);
        log.put(change("history",media,new JSONObject(value.toString()).put("watchedAt",now)));
        log.put(change("progress",media+"-ep-"+ep,value));
    }
    void seedSync() throws Exception {
        bootstrap();
        remoteEpisode("show",4,290261);
        log.put(change("media","clean",new JSONObject().put("mediaId","clean").put("title","独立样本")));
        log.put(change("source","clean-source",new JSONObject().put("mediaId","clean").put("sourceId","clean-source")
                .put("lineId","line").put("vodId","free").put("editionId","main")));
        foreground(a);IO.advance(600);
        verifyCard(4,290261,false);
    }
    JSONObject card(String id) {
        JSONArray rows=cards(Prefs.WATCH_HISTORY);
        for(int i=0;i<rows.length();i++)if(id.equals(rows.getJSONObject(i).getString("id")))return rows.getJSONObject(i);
        throw new AssertionError("missing card "+id);
    }
    void savePosition(String id,int ep,int position,boolean boundary) {
        JSONArray before=cards(Prefs.WATCH_HISTORY),after=new JSONArray();
        JSONObject next=row(ep,position).put("id",id).put("duration",3188000)
                .put("cloudMedia",id.equals("vod")?"show":"clean").put("cloudEdition","main");
        after.put(next);
        for(int i=0;i<before.length();i++)
            if(!id.equals(before.getJSONObject(i).getString("id")))after.put(before.get(i));
        WatchHistory.boundary=boundary;
        SharedPreferences.Editor editor=raw.edit();
        record(a,owner,editor,Prefs.WATCH_HISTORY,before,after);
        editor.putString(Prefs.WATCH_HISTORY,after.toString()).apply();
    }
    void dispute() throws Exception {
        SharedPreferences.Editor edit=raw.edit();
        stage(edit,"progress",row(4,7000).put("duration",3188000).put("cloudMedia","show"),false,2);
        edit.apply();
        run();
        frozen=raw.getString(disputed,null);
        require(new JSONObject(frozen).has("conflict"),"stale edit not held");
    }
    void verifyDispute(int position) {
        require(frozen.equals(raw.getString(disputed,null)),"original 7s conflict modified");
        require(progressChoiceLabel(new JSONObject(frozen)).contains("本机 7 秒 / 3188 秒"),"wrong conflict label");
        int count=0;
        for(Map.Entry<String,?> e:raw.getAll().entrySet())if(e.getKey().startsWith(setting+"retained.")){
            JSONObject held=new JSONObject((String)e.getValue());
            require(held.getString("ep").equals("ep-4") && held.getJSONObject("row").getInt("position")==position,
                    "wrong retained checkpoint");
            require(progressChoiceLabel(held).contains("本机 "+position/1000+" 秒 / 3188 秒"),"wrong retained label");
            count++;
        }
        require(count==1 && card("vod").getInt("position")==position,"retained/card mismatch");
        require(!raw.contains(sampleKey(site,"vod")),"retained became active");
    }
    void exchangeScenario(String leg,Path file) throws Exception {
        if(leg.equals("conflicted")){
            seedSync();dispute();
            savePosition("vod",4,284000,false);verifyDispute(284000);
            savePosition("vod",4,340000,true);IO.advance(250);verifyDispute(340000);
            require(submitted.isEmpty(),"disputed progress uploaded");
            savePosition("free",1,24000,true);IO.advance(250);
            require(submitted.equals(Arrays.asList("clean/ep-1/history.update/0","clean/ep-1/tick/24000")),
                    "unrelated title did not drain "+submitted);
            verifyDispute(340000);
            Files.writeString(file,new JSONObject().put("log",log).put("frozen",frozen)
                    .put("preferences",new JSONObject(raw.getAll())).toString());
            return;
        }
        JSONObject exchange=new JSONObject(Files.readString(file));
        if(leg.equals("peer")){
            bootstrap();log=exchange.getJSONArray("log");foreground(a);IO.advance(600);
            require(resume(a,site,"vod","第4集",0)==290261 && resume(a,site,"free","第1集",0)==24000,
                    "peer failed to read original positions");
            savePosition("vod",4,416000,true);IO.advance(750);
            require(submitted.equals(Arrays.asList("show/ep-4/takeover/290261","show/ep-4/tick/416000")),
                    "takeover must precede the new value "+submitted);
            savePosition("free",1,33000,false);IO.advance(4000);
            require(writes==2,"timer was uploaded");
            offline=true;savePosition("free",1,39000,true);IO.advance(250);
            require(raw.contains(setting+"flight") && card("free").getInt("position")==39000,"offline flight lost");
            offline=false;foreground(a);IO.advance(1100);
            require(!hasWork() && submitted.subList(2,submitted.size()).equals(
                    Arrays.asList("clean/ep-1/takeover/24000","clean/ep-1/tick/39000")),"retry order "+submitted);
            require(card("vod").getInt("position")==416000 && card("free").getInt("position")==39000,"peer projection");
            Files.writeString(file,exchange.toString());
            return;
        }
        JSONObject preferences=exchange.getJSONObject("preferences");
        preferences.keySet().forEach(k->raw.data.put(k,preferences.get(k)));
        frozen=exchange.getString("frozen");
        log=exchange.getJSONArray("log");
        // Restore the first device's durable mirror at its original cursor before foregrounding.
        open();
        try{
            long previous=preferences.getLong(setting+"cursor");
            JSONArray original=new JSONArray();
            for(int i=0;i<previous;i++)original.put(log.get(i));
            injected.add(page(previous,original,null));
            pages(true,null);
        }finally{db.close();}
        now+=10000;
        a.current.historyChanged=()->{
            verifyDispute(340000);
            require(card("free").getInt("position")==39000,"UI notified before preference commit");
            callbacks++;
        };
        foreground(a);IO.advance(600);
        require(callbacks==1 && cursor()==log.length() && writes==0 && !hasWork(),"peer read blocked");
        verifyDispute(340000);
        open();
        try{require(find("progress","show\nmain\nep-4").getInt("positionMs")==416000,"mirror did not advance");}
        finally{db.close();}
        require(resume(a,site,"free","第1集",0)==39000,"clean playback differs from card");
        int picked=resume(a,site,"vod","第4集",0);
        require(picked==-1,"unresolved progress selected for automatic resume: "+picked);
    }

    void disorder() throws Exception {
        seedSync();
        JSONObject early=change("progress","show-ep-4",remote("show",4,330000));
        JSONObject late=change("progress","show-ep-4",remote("show",4,180000)).put("revision",8);
        injected.add(page(8,new JSONArray().put(late),"part.one"));
        injected.add(page(8,new JSONArray().put(early),null));
        run(true);
        int actual=card("vod").getInt("position");
        require(cursor()==8 && actual==180000 && resume(a,site,"vod","第4集",0)==180000,
                "late old page replaced a newer rewind: "+actual);
        injected.add(page(10,new JSONArray().put(change("progress","show-ep-4",null).put("revision",10))
                .put(early.put("revision",9)),null));
        run(true);
        verifyCard(4,0,false);
        require(resume(a,site,"vod","第4集",0)==-1,"stale row revived a deletion");
    }
    void receiptOrder() throws Exception {
        seedSync();
        offline=true;savePosition("vod",4,300000,true);IO.advance(250);offline=false;
        String flight=raw.getString(setting+"flight",null);
        JSONObject request=new JSONObject(flight).getJSONObject("request");
        long initial=cursor();
        JSONObject wrong=new JSONObject().put("batchId","other").put("deviceSeq",request.getLong("deviceSeq"))
                .put("appliedRevision",initial+1);
        injected.add(page(initial+1,new JSONArray().put(change("progress","show-ep-4",remote("show",4,88000))),null)
                .put("receipt",wrong));
        run(true);
        require(flight.equals(raw.getString(setting+"flight",null)) && cursor()==initial,"wrong receipt advanced cursor "+cursor());
        wrong.put("batchId",request.getString("batchId")).put("deviceSeq",request.getLong("deviceSeq")+1);
        injected.add(page(initial+1,new JSONArray(),null).put("receipt",wrong));
        run(true);
        require(flight.equals(raw.getString(setting+"flight",null)) && cursor()==initial,"wrong deviceSeq acknowledged");
        wrong.put("deviceSeq",request.getLong("deviceSeq")).put("appliedRevision",initial+2);
        injected.add(page(initial+1,new JSONArray(),null).put("receipt",wrong));
        run(true);
        require(flight.equals(raw.getString(setting+"flight",null)) && cursor()==initial,"future revision acknowledged");
        open();
        try{require(find("progress","show\nmain\nep-4").getInt("positionMs")==290261,"wrong receipt poisoned SQLite");}
        finally{db.close();}
        expireContinuation=true;
        run(true);
        require(!expireContinuation && flight.equals(raw.getString(setting+"flight",null)) && cursor()==initial,
                "continuation error treated as rejection of the write");
        run(true);IO.advance(500);
        require(acceptedRequest==null && writes==2 && !hasWork() && card("vod").getInt("position")==300000,
                "exact replay failed");
    }
    void switchEpisode() throws Exception {
        seedSync();dispute();
        savePosition("vod",5,31000,true);IO.advance(250);
        verifyCard(5,31000,false);
        remoteEpisode("show",6,45000);run(true);
        require(card("vod").getInt("position")==45000,"E4 conflict blocked ordinary E5 -> E6");
        verifyCard(6,45000,false);
        require(frozen.equals(raw.getString(disputed,null)),"switch erased E4");
    }
    void collision() throws Exception {
        seedSync();
        savePosition("vod",4,350000,true);
        log.put(change("progress","show-ep-4",remote("show",4,416000)));
        IO.advance(250);
        frozen=raw.getString(disputed,null);
        require("conflict".equals(new JSONObject(frozen).getString("conflict")),"missing 409");
        savePosition("free",1,12000,true);IO.advance(250);
        require(!hasWork() && writes==2 && frozen.equals(raw.getString(disputed,null)),"409 blocked clean write");
        require(card("vod").getInt("position")==350000,"peer overwrote pending local card");
        savePosition("vod",5,21000,true);IO.advance(250);
        savePosition("vod",4,361000,true);IO.advance(250);
        require(writes==4 && frozen.equals(raw.getString(disputed,null)),"disputed revisit moved history "+submitted);
    }
    void isolation() throws Exception {
        seedSync();
        String other="ct@another@ct_line";
        require(resume(a,other,"vod","第4集",0)==-1,"other account resumed");
        onRevision(a,"another",cursor()+1);
        require(alarms.isEmpty(),"other account scheduled work");
        SharedPreferences.Editor edit=raw.edit();
        stage(edit,"progress",row(4,400000).put("duration",3151000).put("cloudEdition","cut"),false);
        edit.apply();run(true);IO.advance(500);
        require(writes==0 && new JSONObject(raw.getString(disputed,"{}")).has("conflict"),
                "different cut leaked into main "+submitted);
    }
    void editions() throws Exception {
        seedSync();
        wireVersion=2;
        raw.edit().putInt(setting+"wire",2).apply();
        open();
        try{
            JSONObject alternate=new JSONObject().put("mediaId","show").put("sourceId","shorter")
                    .put("lineId","line").put("vodId","vod").put("editionId","cut");
            log.put(change("source","shorter",alternate));
            log.put(change("progress","cut-ep-4",remote("show",4,52000).put("durationMs",3151000)
                    .put("editionId","cut").put("progressId","cut-ep-4")));
            pages(false,null);
            require(resume(a,site,"vod","第4集",0)==-1,"ambiguous cut selected");
            raw.edit().putString(editionOption("line","vod"),"cut").apply();
            require(resume(a,site,"vod","第4集",0)==52000,"wrong cut");
            raw.edit().putString(editionOption("line","vod"),"main").apply();
            require(resume(a,site,"vod","第4集",0)==290261,"wrong main");
            log.put(change("source","shorter",null));
            pages(false,null);
            JSONObject cut=row(4,65000).put("duration",3151000).put("cloudEdition","cut");
            SharedPreferences.Editor editor=raw.edit();
            stage(editor,"progress",cut,false);editor.apply();
            JSONObject queued=new JSONObject(raw.getString(disputed,"{}"));
            require("cut".equals(queued.getJSONObject("row").getString("cloudEdition")),"lost original edition");
            try{prepare(disputed,queued);throw new AssertionError("removed edition fell back to main");}
            catch(IdentityHold expected){require(submitted.isEmpty(),"removed edition uploaded");}
        }finally{db.close();}
    }
    boolean scenario(String leg,Path file) throws Exception {
        scenario=true;
        switch(leg){
            case "conflicted":case "peer":case "recheck":exchangeScenario(leg,file);break;
            case "disorder":disorder();break;
            case "receipt":receiptOrder();break;
            case "isolation":isolation();break;
            case "editions":editions();break;
            case "switch":switchEpisode();break;
            case "collision":collision();break;
            default:scenario=false;return false;
        }
        System.out.println(device+" CT67 "+leg+" passed "+submitted);
        return true;
    }
