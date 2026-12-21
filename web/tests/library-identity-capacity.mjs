// No network/cloud bindings. Measured routes are reused in explicitly labelled scenarios, not bills.
import {fixture,uid,media,tick,favorite,sqlLine} from './library-harness.mjs';
import {readFile,writeFile,mkdir,mkdtemp,rm} from 'node:fs/promises';import {tmpdir} from 'node:os';import {join,resolve,dirname,basename} from 'node:path';import {spawnSync} from 'node:child_process';import assert from 'node:assert/strict';
const range=n=>Array.from({length:n},(_,i)=>i),U=range(10).map(()=>uid()),root='/api/v2/me/library/',H={'X-Library-Schema':'2'},t0=Date.now(),day=86400000;
const folder=await mkdtemp(join(tmpdir(),'cloudtv-library-synthetic-'));
const x=await fixture({identityAccounts:U,persist:folder,deferIdentity:true}),db=x.db;
const sql=async(s,...args)=>(await db.prepare(s).bind(...args).all()),size=async()=>(await sql('SELECT count(*) FROM users')).meta.size_after;
const ok=r=>{assert.equal(r.status,200,JSON.stringify(r.data));return r.data};
const metrics={},q=(a,f)=>a.slice().sort((x,y)=>x-y)[Math.max(0,Math.ceil(a.length*f)-1)]??0;
const summarize=a=>Object.fromEntries(['ms','responseBytes','queries','rows_read','rows_written'].map(k=>{const v=a.map(z=>z[k]);return[k,{mean:v.reduce((u,b)=>u+b,0)/(v.length||1),p50:q(v,.5),p95:q(v,.95),max:Math.max(...v,0)}]}));
const sample=async(k,f)=>{const p=x.metrics.length;const o=await f();const a=x.metrics.slice(p);metrics[k]={requests:a.length,...summarize(a)};return o};
const D=[],anchor=[],pids=[],S=[],requests=[],zero={formatVersion:1,mode:'identity',segments:[],exceptions:[]};
const ops=(s,l)=>({schemaVersion:2,deviceSeq:s.deviceSeq+1,cursor:s.revision,batchId:uid(),operations:l});
const state=d=>x.request(root+'state','GET',undefined,d,H),send=(d,b)=>x.request(root+'sync','POST',b,d,H);
const backup={schema:'v1',users:10,devices:30},res={scope:'Local Miniflare/D1 measured executions; scenario totals/storage retention are projections, NOT cloud CPU or billing.',base:backup};
try{
 const ins="INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) SELECT ?,json_extract(value,'$[0]'),json_extract(value,'$[1]'),json_extract(value,'$[2]'),json_extract(value,'$[3]'),1,?,0,json_extract(value,'$[4]'),json_extract(value,'$[5]') FROM json_each(?)";
 const J=JSON.stringify;for(let l=0;l<5;l++)await sqlLine(db,'source-'+l);
 for(let i=0;i<10;i++){const u=await x.user('vip',U[i]),ds=[];for(const k of ['android_phone','android_pad','android_tv'])ds.push(await x.device(u,k));D.push(ds);
  const sid=uid();pids.push(sid);let rows=[];
  for(let j=0;j<500;j++){const m=uid(),v=media(m,'Title '+j);delete v.type;delete v.baseRevision;
   if(j===0)anchor[i]=m;rows.push(['media',m,m,m,v,null],['favorite',m,m,m,{mediaId:m,addedAt:t0,pinnedRank:j<10?j+1:null},null]);if(j<200)rows.push(['history',m,m,m,{mediaId:m,editionId:'main',episodeId:'e1',lineId:null,watchedAt:t0,hidden:false},null]);
   for(let l=0;l<5;l++){const sourceId=uid();if(j===0&&l===0)S[i]=sourceId;rows.push(['source',sourceId,m,J(['source-'+l,'vod-'+j,'main']),{sourceId,mediaId:m,lineId:'source-'+l,vodId:'vod-'+j,editionId:'main',matchType:'confirmed'},null])}
   for(let e=0;e<10;e++){const progressId=uid(),episodeId='e'+(e+1);rows.push(['progress',progressId,m,J([m,'main',episodeId]),{progressId,mediaId:m,editionId:'main',episodeId,positionMs:1000,durationMs:2700000,completed:e===9,playSessionId:sid,sessionSeq:1,intentRevision:1},ds[0].id])}
  }
  await sql('INSERT INTO library_state(user_id,revision,favorites,pinned,history,progress) VALUES(?,1,500,10,200,5000)',u);
  // Populate the identical fixture in smaller localhost bridge messages; measured requests start only after seeding.
  for(let j=0;j<rows.length;j+=250){const stm=[];for(let k=j;k<Math.min(j+250,rows.length);k+=25)stm.push(db.prepare(ins).bind(u,t0,J(rows.slice(k,k+25))));await db.batch(stm)}
 }
 backup.DBBytes=await size();backup.rows=(await sql('SELECT kind,count(*) n FROM library_entities GROUP BY kind')).results;
 const migration=await readFile('migrations/0008_library_identity.sql','utf8');await db.exec(migration.split(/\r?\n/).filter(l=>l.trim()&&!l.trim().startsWith('--')).join('\n'));
 const sums=(await sql('SELECT count(*) n,sum(schema_version) schemas,sum(identity_bytes) bytes FROM library_state')).results[0];assert.deepEqual(sums,{n:10,schemas:10,bytes:0});
 res.migration={untouchedRows:backup.rows.reduce((n,r)=>n+r.n,0),...sums,indexedDBBytes:await size()};
 async function snapshots(ver,all=false){let total=0,pages=0;await Promise.all((all?D.flat():D.map(ds=>ds[0])).map(async d=>{let p=null;do{const response=ok(await x.request(root+'snapshot?limit=100'+(p?'&page='+p:''),'GET',undefined,d,ver===2?H:{}));pages++;total+=response.changes.length;p=response.nextPage}while(p)}));return {total,pages}}
 res.v1Snapshot=await sample('v1_full_snapshot',()=>snapshots(1));assert.equal(res.v1Snapshot.total,87000);
 await sample('v2_first_profiles_10',async()=>{await Promise.all(D.map(async(ds,i)=>{const m=anchor[i],op={...media(m,'Title 0'),baseRevision:1,profile:{normalizedTitle:'Title 0',aliases:['Example'],region:'local'}};
   const request=ops({revision:1,deviceSeq:0},[op]);requests[i]=request;ok(await send(ds[0],request))}))});
 res.v2Snapshot=await sample('v2_full_snapshot',()=>snapshots(2));assert.equal(res.v2Snapshot.total,87000);
 res.allDeviceSnapshot=await sample('v2_full_30_devices',()=>snapshots(2,true));assert.equal(res.allDeviceSnapshot.total,261000);
 await sample('thirty_simultaneous_states',async()=>{await Promise.all(D.flat().map(async d=>ok(await state(d))))});
 async function event(name,build,devIndex=0){const ss=await Promise.all(D.map(ds=>state(ds[devIndex])));await sample(name,async()=>{await Promise.all(D.map(async(ds,i)=>{const req=ops(ok(ss[i]),build(i));requests[i]=req;ok(await send(ds[devIndex],req))}))})}
 await event('pause_or_exit',i=>[{...tick(anchor[i],pids[i],1,2,5000),episodeId:'e1',sourceId:S[i],sourceRevision:1}]);
 await sample('replay',async()=>{for(let i=0;i<10;i++)assert.ok(ok(await send(D[i][0],requests[i])).receipt.replayed)});
 await event('complete',i=>{const o={...tick(anchor[i],pids[i],3,3,2700000),episodeId:'e1',sourceId:S[i],sourceRevision:1,type:'progress.complete'};delete o.intent;return[o]});
 await event('favorite_remove',i=>[favorite(anchor[i],'remove',1)]);
 await event('favorite_restore',i=>[favorite(anchor[i],'add',5)]);
 await event('start_existing_episode',i=>[{type:'history.update',mediaId:anchor[i],baseRevision:1,editionId:'main',episodeId:'e2',lineId:'source-0',sourceId:S[i],sourceRevision:1},{...tick(anchor[i],pids[i],1,2,6000),episodeId:'e2',sourceId:S[i],sourceRevision:1}]);
 await event('takeover',i=>[{...tick(anchor[i],uid(),7,1,6000),episodeId:'e2',intent:'takeover',sourceId:S[i],sourceRevision:1}],2);
 await event('bind_evidence',i=>[{type:'source.bind',baseRevision:1,mediaId:anchor[i],mediaRevision:2,lineId:'source-0',vodId:'vod-0',editionId:'main',matchType:'confirmed',scope:{kind:'whole'},mapping:zero,evidence:['manual'],ruleVersion:1}]);
 for(let i=0;i<10;i++)S[i]=(await db.prepare("SELECT key FROM library_entities WHERE user_id=? AND kind='source' AND natural=?").bind(U[i],J(['source-0','vod-0','main'])).first()).key;
 await event('mapping_update',i=>[{type:'source.map',baseRevision:9,mediaId:anchor[i],mediaRevision:2,sourceId:S[i],mapping:zero,evidence:['manual','same_cut'],ruleVersion:2}]);
 await sample('delta_empty',async()=>{await Promise.all(D.map(async ds=>ok(await send(ds[0],{schemaVersion:2,cursor:10,operations:[]}))))});
 await event('completed_then_actual_next_start',i=>{const z={sourceId:S[i],sourceRevision:10},done={...tick(anchor[i],pids[i],1,3,2700000),episodeId:'e3',type:'progress.complete',...z};delete done.intent;
 return [done,{type:'history.update',mediaId:anchor[i],baseRevision:7,editionId:'main',episodeId:'e4',lineId:'source-0',...z},{...tick(anchor[i],pids[i],1,2,1000),episodeId:'e4',...z}]});
 await sample('disputed_and_conflict',async()=>{const ds=D[0],rev=ok(await state(ds[0]));const r={type:'source.review',baseRevision:10,mediaId:anchor[0],sourceId:S[0],action:'dispute',reasonCode:'id_conflict'};
 const [a,b]=await Promise.all([send(ds[0],ops(rev,[r])),send(ds[1],ops({...rev,deviceSeq:0},[r]))]);assert.deepEqual([a.status,b.status].sort(),[200,409])});
 const base=await size();res.fullPlusTouchedBytes=base;res.rawAccounting=(await sql('SELECT sum(identity_bytes) identityBytes FROM library_state')).results[0];
 await sample('thirty_simultaneous_replay_or_read',async()=>{await Promise.all(D.flatMap((ds,i)=>ds.map(async(d,k)=>k===0?ok(await send(d,requests[i])):ok(await state(d)))))});
 await sample('maintenance',async()=>{ok(await x.request('/_fixture_tick'))});
 const old=JSON.parse(await readFile('../docs/client-upgrade/web-sync/capacity-evidence-local.json','utf8'));
 const pages=spawnSync(process.env.PYTHON||'python',['-X','utf8','tests/library-storage.py',folder],{encoding:'utf8',maxBuffer:4*1024*1024});if(pages.error||pages.status!==0||!pages.stdout.trim())throw Error('isolated physical page counter: '+(pages.error?.message||pages.stderr?.split(/\r?\n/).filter(Boolean).at(-1)||('exit '+pages.status)));
 res.bytes={sqlite:await size(),source:'allocated local database with complete v1 base + sampled v2 extension; scenario extension cap shown separately',tablePages:JSON.parse(pages.stdout)};
 res.routeMetrics=metrics;
 const mean=(key,field)=>metrics[key][field].mean;
 let scenarios=[];for(const hours of [2,4,8])for(const [name,allTV,short]of [['normal',false,false],['alwaysTV',true,false],['short',false,true]]){
 const k=hours/4,events={start_existing_episode:(60+(short?300:0))*k,complete:(60+(short?300:0))*k,pause_or_exit:40*k,favorite_remove:10,favorite_restore:10,takeover:10, v2_first_profiles_10:50,bind_evidence:30,mapping_update:10};const B=Object.values(events).reduce((x,y)=>x+y,0),P=Math.ceil((allTV?240:4*10*.4*k)*80)+60;
 const breakdown={...events,replay:Math.ceil(.02*B),delta_empty:Math.ceil(160*k)+30,thirty_simultaneous_states:30};
 const extra=Object.fromEntries(['rows_read','rows_written'].map(k=>[k,Object.entries(breakdown).reduce((n,[op,c])=>n+c*mean(op,k),0)]));
 const requests=2197+P+Object.values(breakdown).reduce((p,x)=>p+x,0);
 const dailyLibraryWrites=Math.ceil(extra.rows_written+B*2+20);scenarios.push({name,hours,baselineAssumption:'non-library traffic anchored to AL14 4h reference; 2/8h vary viewing and pairing only; not a site peak bound',events,polls:P,requests,rowsRead:Math.ceil(114923+16*P+extra.rows_read+4256),rowsWritten:3833+dailyLibraryWrites,dailyLibraryWrites});
 }res.scenarios=scenarios;
 res.combinedScenarios=scenarios.filter(v=>v.name==='short').map(v=>{const n=Math.min(v.events.complete,v.events.start_existing_episode);
 const deltaR=n*(mean('completed_then_actual_next_start','rows_read')-mean('complete','rows_read')-mean('start_existing_episode','rows_read'));
 const deltaW=n*(mean('completed_then_actual_next_start','rows_written')-mean('complete','rows_written')-mean('start_existing_episode','rows_written')-2);
 return {hours:v.hours,note:'only where both durable actual events are pending; no prestart or lost exit',matchedTransitions:n,requestsUpperBound:v.requests-n,rowsReadUpperBound:Math.ceil(v.rowsRead+deltaR),libraryWrites:Math.ceil(v.dailyLibraryWrites+deltaW),siteWrites:Math.ceil(v.rowsWritten+deltaW)}
 });
 assert.ok(metrics.mapping_update.rows_read.max<200,'mapping read exceeded per-title indexed budget');assert.ok(Math.max(...Object.values(metrics).map(m=>m.queries.max))<=50,'D1 local query budget');
 // Long-term bounded receipts and tombstones vs unbounded old catalog growth, not 365 days of observation.
 res.retention=[7,30,90,365].map(days=>({days,projection:Math.ceil(base+Math.min(days,7)*280*old.receiptMarginalBytesPerRow+Math.min(days,90)*20*old.tombMarginalBytesPerRow+days*128*1024),extensionWorstCaseAdditional:10*8388608}));
 res.caveats=['Not an online CPU or billing measurement. Other projects usage unavailable.','30-device reads and mixed reconnects measured locally, not thirty playback UIs.','Setup D1 statements are outside per-route totals. Event mix is an assumption.'];
 await mkdir('artifacts',{recursive:true});await writeFile('artifacts/al14-identity-capacity.json',JSON.stringify(res,null,2));console.log(JSON.stringify({baseline:res.v1Snapshot,v2:res.v2Snapshot,scenarios,elapsed:(Date.now()-t0)/1000}));
}finally{await x.close();if(dirname(resolve(folder))===resolve(tmpdir())&&basename(folder).startsWith('cloudtv-library-synthetic-'))await rm(folder,{recursive:true,force:true})}
