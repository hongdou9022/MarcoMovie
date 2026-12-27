    // CT-88. Only the server and Android host are simulated. Each leg uses a fresh client JVM.
    boolean historyTest;
    long high(){return log.getJSONObject(log.length()-1).getLong("revision");}
    JSONObject latest(String kind,String key){
        for(int i=log.length()-1;i>=0;i--){
            JSONObject x=log.getJSONObject(i);
            if(kind.equals(x.getString("kind")) && key.equals(x.getString("key")))return x;
        }
        return null;
    }

    JSONObject historySync(JSONObject request) throws Exception {
        JSONArray ops=request.getJSONArray("operations"),changes=new JSONArray();
        long start=request.getLong("cursor"),rev=high()+1;
        if(ops.length()>0){
            require(ops.length()<=2 && request.getLong("deviceSeq")==raw.getLong(setting+"seq",0)+1,"batch");
            // Check both baselines before acknowledging either operation. One revision per batch.
            JSONArray batch=new JSONArray();
            List<String> accepted=new ArrayList<>();
            for(int i=0;i<ops.length();i++){
                JSONObject op=ops.getJSONObject(i);
                String type=op.getString("type"),media=op.getString("mediaId"),ep=op.getString("episodeId");
                boolean history=type.equals("history.update");
                require(history || type.equals("progress.update"),"unexpected "+type);
                String kind=history?"history":"progress",key=history?media:media+"-"+ep;
                JSONObject old=latest(kind,key);
                if((old==null?0:old.getLong("revision"))!=op.getLong("baseRevision"))
                    throw new Rejected(409,new JSONObject().put("error","conflict").put("kind",kind)
                            .put("opIndex",i).put("reason",old!=null && old.optBoolean("deleted")?"deleted":"stale").toString());
                require("main".equals(op.getString("editionId")) && start>=op.getLong("observedRevision")
                        && op.getLong("observedRevision")>=op.getLong("baseRevision"),"scope or watermark");
                if(wireVersion==2)require((media.equals("show")?"binding":"clean-source").equals(op.getString("sourceId"))
                        && op.getLong("sourceRevision")== (media.equals("show")?2:4),"v2 binding");
                for(String local:new String[]{"resumeRevision","resumePosition","resumeAnchor","tvStart","tvStartMs",
                        "tvCheckpoint","watchedAt","updated"})require(!op.has(local),"local marker sent "+local);
                JSONObject value=new JSONObject(op,new String[]{"mediaId","episodeId","editionId","lineId","sourceId",
                        "sourceRevision","playSessionId","sessionSeq","positionMs","durationMs"});
                if(history)value.put("watchedAt",2000000000000L+rev).put("hidden",false);
                else {
                    value.put("progressId",key).put("completed",false);
                    if(old!=null){
                        JSONObject prior=old.getJSONObject("value");
                        if("takeover".equals(op.optString("intent")))
                            require(op.getInt("positionMs")==prior.getInt("positionMs"),"takeover moved progress");
                        else require(op.getString("playSessionId").equals(prior.getString("playSessionId"))
                                && op.getLong("sessionSeq")>prior.getLong("sessionSeq"),"stale tick");
                    }
                }
                batch.put(change(kind,key,value).put("revision",rev));
                accepted.add(media+"/"+op.optString("intent",type)+"/"+op.optInt("positionMs"));
            }
            submitted.addAll(accepted);
            for(int i=0;i<batch.length();i++)log.put(batch.get(i));
            writes++;
        }
        for(int i=0;i<log.length();i++)if(log.getJSONObject(i).getLong("revision")>start)changes.put(log.get(i));
        JSONObject response=page(high(),changes,null);
        if(ops.length()>0)response.put("receipt",new JSONObject().put("batchId",request.getString("batchId"))
                .put("deviceSeq",request.getLong("deviceSeq")).put("appliedRevision",rev));
        return response;
    }

    String playerStart(String id,int ep,int position){
        WatchHistory.Entry entry=new WatchHistory.Entry();
        entry.site=site;entry.id=id;entry.episode="第"+ep+"集";entry.position=position;
        require(resume(a,site,id,entry.episode,entry.index)==position,"wrong player start");
        // CHECKPOINT
    }
    void checkHead(String first,int at){
        JSONArray rows=cards(Prefs.WATCH_HISTORY);
        List<WatchHistory.Entry> entries=new ArrayList<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            WatchHistory.Entry e=new WatchHistory.Entry();
            e.site=row.getString("site");e.id=row.getString("id");e.episode=row.getString("episode");
            e.position=row.getInt("position");
            entries.add(e);
        }
        WatchHistory.Entry top=continuing(a,entries).get(0);
        require(first.equals(top.id) && at==top.position && resume(a,site,top.id,top.episode,0)==at,
                "history and player differ "+rows);
    }
    void twoTitles(boolean overlap) throws Exception {
        log.put(change("media","clean",new JSONObject().put("mediaId","clean").put("title","丁")));
        log.put(change("source","clean-source",new JSONObject().put("mediaId","clean").put("sourceId","clean-source")
                .put("lineId","line").put("vodId","free").put("editionId","main")));
        run(true);
        if(overlap){
            savePosition("vod",1,1000,false);IO.advance(250);
            JSONObject peer=remote("clean",2,14000);
            log.put(change("history","clean",new JSONObject(peer.toString()).put("watchedAt",2000000000000L+high()+1)));
            log.put(change("progress","clean-ep-2",peer));
            run(true);checkHead("free",14000);
            savePosition("vod",1,64000,true);IO.advance(250);
            checkHead("free",14000);
            log.put(change("progress","clean-ep-2",remote("clean",2,27000).put("sessionSeq",2)));
            run(true);
        }else{
            savePosition("vod",1,64000,true);IO.advance(250);
            checkHead("vod",64000);
            savePosition("free",2,27000,true);IO.advance(250);
        }
        checkHead("free",27000);
        require(!hasWork(),"initial episodes didn't drain "+raw.data);
    }
    void historyGuard(String test) throws Exception {
        historyTest=true;
        WatchHistory.checkpoint=null;
        bootstrap();twoTitles(false);
        submitted.clear();writes=0;
        String pk=pending+key("progress",site,"vod")+".ep-1";
        String hk=pending+key("history",site,"vod");
        long before=latest("history","show").getLong("revision");
        WatchHistory.checkpoint=playerStart("vod",1,64000);
        switch(test){
            case "unchanged":
                savePosition("vod",1,64000,true);IO.advance(800);
                require(writes==0,"unchanged resume wrote");
                break;
            case "passive":
                log.put(change("progress","show-ep-1",remote("show",1,81000)));
                run(true);
                require(writes==0 && card("vod").getInt("position")==81000,"passive read");
                break;
            case "no-start":
                WatchHistory.checkpoint=null;
                savePosition("vod",1,77000,true);IO.advance(800);
                require(writes==1,"missing ordinary progress");
                break;
            case "queued-delete":
                SharedPreferences.Editor removal=raw.edit();
                stage(removal,"history",card("vod"),true);
                removal.apply();
                String pendingDelete=raw.getString(hk,null);
                SharedPreferences.Editor late=raw.edit();
                stage(late,"history",card("vod"),false);
                late.apply();
                require(pendingDelete.equals(raw.getString(hk,null)),"local removal lost");
                break;
            case "late":
                log.put(change("history","clean",new JSONObject(latest("history","clean").getJSONObject("value").toString())
                        .put("watchedAt",2000000000000L+high()+1)));
                run(true);
                savePosition("vod",1,77000,true);IO.advance(800);
                require(writes==1,"late boundary changed progress policy");
                break;
            case "remove-race":
                savePosition("vod",1,77000,true);
                log.put(change("history","show",null));
                before=high();IO.advance(800);
                require(!raw.contains(pk) && !hasWork() && writes==1 && cards(Prefs.WATCH_HISTORY).length()==1,
                        "history race blocked independent progress "+submitted);
                break;
            case "hidden":
            case "deleted":
                boolean hidden=test.equals("hidden");
                JSONObject h=new JSONObject(latest("history","show").getJSONObject("value").toString());
                log.put(change("history","show",hidden?h.put("hidden",true):null));
                run(true);
                before=high();
                savePosition("vod",1,77000,true);IO.advance(800);
                require(writes==1 && !raw.contains(pk) && !raw.contains(hk),"independent progress "+submitted);
                require(cards(Prefs.WATCH_HISTORY).length()==(hidden?2:1),"removed row reappeared");
                break;
            case "collision":
            case "stale":
                if(test.equals("collision"))savePosition("vod",1,77000,true);
                log.put(change("progress","show-ep-1",remote("show",1,81000)));
                if(test.equals("stale")){run(true);savePosition("vod",1,77000,true);}
                IO.advance(800);
                String frozen=raw.getString(pk,"{}");
                require(new JSONObject(frozen).has("conflict") && resume(a,site,"vod","第1集",0)==-1,
                        "same-episode conflict lost");
                savePosition("vod",1,88000,true);IO.advance(800);
                require(writes==0 && frozen.equals(raw.getString(pk,null)),"revisit replaced pending choice");
                break;
            case "reclaim":
                log.put(change("progress","show-ep-1",remote("show",1,70000)));
                run(true);
                WatchHistory.checkpoint=playerStart("vod",1,70000);
                savePosition("vod",1,77000,true);IO.advance(800);
                require(submitted.equals(Arrays.asList("show/takeover/70000","show/history.update/0","show/tick/77000")),
                        "actual new player did not reclaim "+submitted);
                checkHead("vod",77000);
                System.out.println(device+" actual new player "+submitted);
                return;
            case "offline":
                offline=true;
                savePosition("vod",1,77000,true);IO.advance(250);
                String flight=raw.getString(setting+"flight",null);
                require(writes==0 && new JSONObject(flight).getJSONObject("request").getJSONArray("operations").length()==2,
                        "offline flight missing");
                offline=false;foreground(a);IO.advance(1500);
                require(writes==1 && !raw.contains(setting+"flight") && !hasWork(),"flight did not drain");
                checkHead("vod",77000);
                System.out.println(device+" offline retry "+submitted);
                return;
            case "repeat":
                savePosition("vod",1,77000,true);IO.advance(800);
                checkHead("vod",77000);
                before=latest("history","show").getLong("revision");
                String activeStart=WatchHistory.checkpoint;
                WatchHistory.checkpoint=playerStart("vod",1,77000);
                savePosition("vod",1,78000,true);IO.advance(800);
                WatchHistory.checkpoint=activeStart;
                log.put(change("history","clean",new JSONObject(latest("history","clean").getJSONObject("value").toString())
                        .put("watchedAt",2000000000000L+high()+1)));
                run(true);
                savePosition("vod",1,80000,true);IO.advance(800);
                require(writes==3 && Collections.frequency(submitted,"show/history.update/0")==1,"repeated writes");
                break;
            default:throw new AssertionError(test);
        }
        require(before==latest("history","show").getLong("revision"),test+" stole history "+submitted);
        checkHead("free",27000);
        System.out.println(device+" "+test+" protected "+submitted);
    }
    void historyOrder(String leg,Path file,boolean fixed) throws Exception {
        historyTest=true;
        if(leg.equals("history-guards")){
            for(String test:new String[]{"unchanged","passive","no-start","late","collision","stale","repeat","hidden","deleted",
                    "reclaim","offline","remove-race","queued-delete"}){
                active=new ViewingLibrary();
                active.historyGuard(test);
            }
            return;
        }
        Path prefs=file.resolveSibling("preferences.json"),mirror=file.resolveSibling("saved.db");
        Path actual=Path.of("library-"+owner+".db");
        if(leg.equals("history-restart")){
            Files.copy(mirror,actual);
            JSONObject state=new JSONObject(Files.readString(prefs));
            state.keySet().forEach(k->raw.data.put(k,state.get(k)));
            log=new JSONArray(Files.readString(file));
            checkHead(fixed?"vod":"free",fixed?77000:27000);
            run(true);
            require(writes==0 && !hasWork(),"restart uploaded");
        }else{
            bootstrap();
            if(leg.equals("history-v2")){
                wireVersion=2;raw.edit().putInt(setting+"wire",2).apply();
            }
        }
        if(leg.equals("history-local")||leg.equals("history-seed")||leg.equals("history-v2")){
            twoTitles(leg.equals("history-seed"));
            if(leg.equals("history-seed")){Files.writeString(file,log.toString());return;}
        }else if(!leg.equals("history-restart")){
            log=new JSONArray(Files.readString(file));
            run(true);
            require(writes==0,"passive read uploaded");
        }
        if(!leg.equals("history-read")&&!leg.equals("history-restart")){
            checkHead("free",27000);
            WatchHistory.checkpoint=playerStart("vod",1,64000);
            submitted.clear();writes=0;
            savePosition("vod",1,0,false);
            savePosition("vod",1,64000,false);
            savePosition("vod",1,68000,false);IO.advance(12000);
            require(!hasWork() && writes==0,"preroll or tick uploaded");
            savePosition("vod",1,77000,true);IO.advance(249);
            String pk=pending+key("progress",site,"vod")+".ep-1";
            require(raw.contains(pk) && writes==0,"exit not persisted before debounce");
            IO.advance(501);
            require(!raw.contains(pk) && !hasWork() && !raw.contains(setting+"flight"),"exit didn't drain "+raw.data);
            boolean peer=leg.equals("history-peer");
            require(writes==(peer?2:1) && submitted.contains("show/tick/77000")
                    && (!peer||submitted.contains("show/takeover/64000")),"write count or progress "+submitted);
            require(Collections.frequency(submitted,"show/history.update/0")== (fixed?1:0),"revisit count "+submitted);
            Files.writeString(file,log.toString());
            Files.writeString(prefs,new JSONObject(raw.getAll()).toString());
            Files.copy(actual,mirror,StandardCopyOption.REPLACE_EXISTING);
        }
        require(card("vod").getInt("position")==77000 && card("free").getInt("position")==27000,"lost progress");
        checkHead(fixed?"vod":"free",fixed?77000:27000);
        System.out.println(device+" "+leg+" first="+cards(Prefs.WATCH_HISTORY).getJSONObject(0).getString("id")
                +" A=77000 B=27000 "+submitted);
    }
