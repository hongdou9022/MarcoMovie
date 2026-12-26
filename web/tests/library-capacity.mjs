import {fixture,uid,tick,media,favorite} from './library-harness.mjs';
import {mkdir,writeFile,mkdtemp,readdir} from 'node:fs/promises';import {tmpdir} from 'node:os';import {join} from 'node:path';import {spawnSync} from 'node:child_process';
import assert from 'node:assert/strict';import {pbkdf2Sync,randomBytes} from 'node:crypto';
const folder=await mkdtemp(join(tmpdir(),'cloudtv-library-synthetic-'));
const x=await fixture({persist:folder});const t0=Date.now(),DAY=86400000;const result={environment:'local Miniflare/SQLite; capacity extrapolation, not remote billing',accounts:10,devices:30,limits:{favorites:500,history:200,progress:5000,pinned:10,sourcesPerMedia:5}},users=[],devs=[],anchors=[],sessions=[],tables={},metrics={};
const range=n=>Array.from({length:n},(_,i)=>i), ok=r=>{assert.equal(r.status,200,JSON.stringify(r.data));return r.data};
const agg=a=>{const t=a.map(v=>v.ms).sort((a,b)=>a-b),avg=k=>a.reduce((s,v)=>s+v[k],0)/(a.length||1);return {calls:a.length,queries:+avg('queries').toFixed(2),maxSQL:Math.max(0,...a.map(v=>v.queries)),reads:+avg('rows_read').toFixed(2),writes:+avg('rows_written').toFixed(2),meanMs:+avg('ms').toFixed(2),p95Ms:+(t[Math.ceil(t.length*.95)-1]??0).toFixed(2),p99Ms:+(t[Math.ceil(t.length*.99)-1]??0).toFixed(2),failed:a.filter(v=>v.status>=400).length}};
const sample=async(name,fn)=>{const start=x.metrics.length;await fn();metrics[name]=agg(x.metrics.slice(start))};
const json=JSON.stringify;const seedSQL="INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer) SELECT ?,json_extract(value,'$[0]'),json_extract(value,'$[1]'),json_extract(value,'$[2]'),json_extract(value,'$[3]'),1,?,0,json_extract(value,'$[4]'),json_extract(value,'$[5]') FROM json_each(?)";
const {db}=x;const pageSize=async()=>(await db.prepare('SELECT count(*) FROM users').all()).meta.size_after;
const flow=(d,seq,cursor,op)=>({schemaVersion:1,cursor,batchId:uid(),deviceSeq:seq,operations:[op]});
try{
 const emptySize=await pageSize();const testPass=randomBytes(24).toString('hex'),salt=randomBytes(24).toString('hex'),hash='pbkdf2-sha256$100000$'+salt+'$'+pbkdf2Sync(testPass,salt,100000,32,'sha256').toString('hex');
 const admin=await x.browser('admin');result.webAdministrators=1;
 for(const i of range(10)){const u=await x.user('vip');users.push(u);await db.prepare('UPDATE users SET password_hash=? WHERE id=?').bind(hash,u).run();const devices=[];devs.push(devices);
 for(const k of ['android_phone','android_pad','android_tv'])devices.push(await x.device(u,k));const sid=uid();sessions.push(sid);let rows=[];
 for(const j of range(500)){const m=uid();if(j===0)anchors.push(m);const fm=media(m,'Synthetic film '+j);delete fm.type;delete fm.baseRevision;
 rows.push(['media',m,m,m,fm,null],['favorite',m,m,m,{mediaId:m,addedAt:t0,pinnedRank:j<10?j+1:null},null]);
 if(j<200)rows.push(['history',m,m,m,{mediaId:m,editionId:'main',episodeId:'s01e01',lineId:null,watchedAt:t0,hidden:false},null]);
 for(const l of range(5)){const id=uid(),line='source-'+l,vod='item-'+j;rows.push(['source',id,m,json([line,vod,'main']),{sourceId:id,mediaId:m,lineId:line,vodId:vod,editionId:'main',matchType:'confirmed'},null])}
 for(const ep of range(10)){const id=uid(),episodeId='s01e'+String(ep+1).padStart(2,'0');rows.push(['progress',id,m,json([m,'main',episodeId]),{progressId:id,mediaId:m,editionId:'main',episodeId,positionMs:1000,durationMs:2700000,completed:j>1&&ep===9,playSessionId:sid,sessionSeq:1,intentRevision:1},devices[ep%3].id])}
 }
 const stm=[];for(let i=0;i<rows.length;i+=100)stm.push(db.prepare(seedSQL).bind(u,t0,JSON.stringify(rows.slice(i,i+100))));for(let j=0;j<stm.length;j+=24)await db.batch(stm.slice(j,j+24));
 await db.prepare('INSERT INTO library_state(user_id,revision,favorites,pinned,history,progress) VALUES(?,1,500,10,200,5000)').bind(u).run();
 await db.prepare("INSERT INTO pairs(id,mobile_id,tv_id,status) VALUES(?,?,?,'active')").bind(uid(),devices[0].id,devices[2].id).run();
 }
 await sample('burst_30_login',async()=>{await Promise.all(devs.flat().map(async(d,i)=>{const v=ok(await x.request('/api/v2/auth/login','POST',{username:d.user,password:testPass,clientKind:d.kind,installationId:d.installation},undefined,{'CF-Connecting-IP':'192.0.2.'+(1+Math.floor(i/3))}));d.token=v.accessToken;if(i===0){const f=ok(await x.request('/api/v2/auth/refresh','POST',{refreshToken:v.refreshToken},undefined,{'CF-Connecting-IP':'192.0.2.1'}));d.token=f.accessToken}}))});
 // One month of rotated/otherwise retired sessions from ten 4h/day users, not raw credentials.
 for(const i of range(10)){const id=users[i],dev=devs[i][0].id;for(let batch=0;batch<4;batch++)await db.prepare("INSERT INTO sessions(id,user_id,device_id,family,version,access_hash,refresh_hash,csrf_hash,access_until,refresh_until,revoked) SELECT value,?,?,value,1,'qa-a-'||value,'qa-r-'||value,'qa-c-'||value,?,?,1 FROM json_each(?)").bind(id,dev,t0-1,t0+20*DAY,JSON.stringify(range(120).map(()=>uid()))).run()}
 result.syntheticRetainedSessions=4800;
 result.fullDBBytes=await pageSize();result.emptyDBBytes=emptySize;result.entityCounts=(await db.prepare('SELECT kind,count(*) n FROM library_entities GROUP BY kind ORDER BY kind').all()).results;
 let coverage=0;await sample('full_snapshot_10_accounts',async()=>{await Promise.all(devs.map(async ds=>{let token=null;do{const v=ok(await x.snap(ds[0],'?limit=100'+(token?'&page='+token:'')));coverage+=v.changes.length;token=v.nextPage}while(token)}))});assert.equal(coverage,87000);result.fullSnapshotRows=coverage;
 // For steady-state writes the stored author device of s01e02 is the pad.
 const seq=range(10).map(()=>0),rv=range(10).map(()=>1),ps=range(10).map(()=>1);
 const heart=async(i)=>{const req=flow(devs[i][1],++seq[i],rv[i],tick(anchors[i],sessions[i],rv[i],++ps[i],1000+ps[i]*100));const r=await x.send(devs[i][1],req);rv[i]=ok(r).revision;if(!result.heartbeatSqlProfile)result.heartbeatSqlProfile=r.statementMetrics;return req};
 let last;await sample('steady_tick',async()=>{for(const i of range(40))last=await heart(i%10)});
 await sample('lost_response_replay',async()=>{const r=ok(await x.send(devs[9][1],last));assert.equal(r.receipt.replayed,true)});
 await sample('peak_10_writers',async()=>{await Promise.all(range(10).map(heart))});
 await sample('burst_30_states',async()=>{await Promise.all(devs.flat().map(async d=>ok(await x.state(d))))});
 await sample('no_change_pull',async()=>{await Promise.all(devs.map(async(ds,i)=>ok(await x.send(ds[0],{schemaVersion:1,cursor:rv[i],operations:[]}))))});
 await sample('quota_rejection',async()=>{const i=0,m=uid();const r=await x.send(devs[i][1],{...flow(devs[i][1],seq[i]+1,rv[i],media(m)),operations:[media(m),favorite(m)]});assert.equal(r.data.error,'quota_exceeded')});
 const s0=await x.state(devs[0][0]);const old=(await db.prepare("SELECT key,rev FROM library_entities WHERE user_id=? AND kind='favorite' AND json_extract(body,'$.pinnedRank') IS NULL LIMIT 1").bind(users[0]).first());
 const start=ok(await x.batch(devs[0][0],[favorite(old.key,'remove',old.rev)]));const make=(d,no)=>{const m=uid();return x.send(d,{schemaVersion:1,cursor:start.revision,batchId:uid(),deviceSeq:no,operations:[media(m),favorite(m)]})};
 const contested=await Promise.all([make(devs[0][0],2),make(devs[0][2],1)]);assert.deepEqual(contested.map(r=>r.status).sort(),[200,409]);assert.equal((await x.state(devs[0][0])).data.counts.favorites,500);result.lastSlotRace=contested.map(r=>r.status);
 const current=ok(await x.state(devs[1][0]));const inserted=ok(await x.batch(devs[1][0],[tick(anchors[1],uid(),0,1,0,{episodeId:'bonus'})]));assert.equal(inserted.changes.filter(r=>r.kind==='progress'&&r.deleted).length,1);assert.equal(ok(await x.state(devs[1][0])).counts.progress,5000);
 const histNew=(await db.prepare("SELECT key FROM library_entities WHERE user_id=? AND kind='media' AND key NOT IN(SELECT key FROM library_entities WHERE user_id=? AND kind='history') LIMIT 1").bind(users[1],users[1]).first()).key;
 const hr=ok(await x.batch(devs[1][0],[{type:'history.update',baseRevision:0,mediaId:histNew,editionId:'main',episodeId:'s01e01',lineId:null}]));assert.equal(hr.changes.filter(r=>r.kind==='history'&&r.deleted).length,1);
 // All three types exchange a playback session using the current point, never a last-write-wins overwrite.
 await sample('device_takeover',async()=>{const i=2;let baseline=rv[i];for(const d of [devs[i][0],devs[i][2],devs[i][1]]){const v=ok(await x.batch(d,[tick(anchors[i],uid(),baseline,1,1000+ps[i]*100,{intent:'takeover'})]));baseline=v.revision}});
 await sample('offline_backlog',async()=>{const i=3;for(let j=0;j<24;j++)await heart(i)});
 await sample('cron_empty',async()=>{ok(await x.request('/_fixture_tick'))});
 // Measure baseline routes with the real implementation against synthetic data.
 await x.request('/api/v2/me/settings/bootstrap','POST',{fields:{}},devs[0][1]);
 const baseCalls={me:['/api/v2/me','GET'],devices:['/api/v2/me/devices','GET'],pairs:['/api/v2/pairs','GET'],claim:['/api/v2/pushes/claim','POST',{}],settings:['/api/v2/me/settings/android_pad','GET'],catalog:['/api/v2/catalog','GET'],adminUsers:['/api/v2/admin/users','GET'],meSubscription:['/api/v2/me/subscription','GET']};
 for(const [k,[p,m,body]] of Object.entries(baseCalls)){
  const actor=k==='adminUsers'?admin:devs[0][k==='claim'||k==='pairs'?2:1];
  await sample('base_'+k,async()=>{for(let n=0;n<3;n++)ok(await x.request(p,m,body,actor))});
 }
 // Profile the real background handlers separately. Queue / DO notification envelopes are counted
 // locally, not billed by a cloud account. Downstream execution is driven explicitly and measured.
 const day=Math.floor(t0/DAY)*DAY, bg='/_fixture_background/';result.backgroundOps={};
 // Supply only a synthetic source and keep Miniflare outbound networking closed.
 const {webcrypto}=await import('node:crypto');
 const create=await x.request('/api/v2/admin/feeds','POST',{name:'Capacity source',url:'https://example.test/catalog',allowlist:'Demo',denylist:''},admin);
 assert.equal(create.status,200,JSON.stringify(create.data));const feedId=create.data.id;
 const template=await db.prepare('SELECT * FROM feeds WHERE id=?').bind(feedId).first();
 for(let i=1;i<20;i++)await db.prepare("INSERT INTO feeds(id,name,url_cipher,allowlist,denylist,enabled) VALUES(?,?,?,'Demo','',1)").bind('capfeed'+i,'Demo '+i,template.url_cipher).run();
 // Isolate queue notifications of admin creation from the measured daily run.
 await db.prepare("UPDATE outbox SET status='sent' WHERE status='pending'").run();
 await sample('base_daily20',async()=>{const r=ok(await x.request(bg+'day?ms='+day));result.backgroundOps.daily=r});
 const nr=(await db.prepare("SELECT id FROM runs WHERE kind='daily' AND feed_id=? ORDER BY day DESC LIMIT 1").bind(feedId).first()).id;
 await sample('base_feed_first100',async()=>{result.backgroundOps.first=ok(await x.request(bg+'fetch?run='+nr))});
 await sample('base_publish',async()=>{result.backgroundOps.publish=ok(await x.request(bg+'publish'))});
 ok(await x.request(bg+'day?ms='+(day+DAY)));const nr2=(await db.prepare("SELECT id FROM runs WHERE kind='daily' AND feed_id=? ORDER BY day DESC LIMIT 1").bind(feedId).first()).id;
 await sample('base_feed_unchanged100',async()=>{result.backgroundOps.unchanged=ok(await x.request(bg+'fetch?run='+nr2))});
 const cache=await db.prepare("SELECT count(DISTINCT object_key) n,sum(length(CAST(body AS BLOB))) bytes FROM catalog_chunks WHERE object_key LIKE 'feed-cache/%'").first();
 assert.equal(cache.n,1,'unchanged refresh must reuse one local replay key');
 assert.ok(cache.bytes>0);
 result.catalogStorage={backend:'d1',feedCacheBytes:cache.bytes};
 const oneRun=await db.prepare("SELECT status,counts FROM runs WHERE id=?").bind(nr2).first();assert.equal(oneRun.status,'success');assert.equal(JSON.parse(oneRun.counts).after,100);
 const beforeCount=(await db.prepare("SELECT count(*) n FROM runs WHERE kind='daily'").first()).n;ok(await x.request(bg+'day?ms='+(day+DAY)));assert.equal((await db.prepare("SELECT count(*) n FROM runs WHERE kind='daily'").first()).n,beforeCount);
 // Explicitly age only this synthetic database, to measure normal scheduled cleanup.
 await db.prepare("UPDATE library_operations SET expires=0 WHERE user_id=?").bind(users[3]).run();
 await sample('cron_expired',async()=>{ok(await x.request('/_fixture_tick'))});
 // Thirty actual authenticated device changes across ten accounts; on an optimistic race, retry boundedly from fresh state.
 await sample('burst_30_write_and_recover',async()=>{await Promise.all(devs.flat().map(async(d,k)=>{const account=Math.floor(k/3);const key=uid();for(let n=0;n<6;n++){const st=ok(await x.state(d));const body={schemaVersion:1,cursor:st.revision,batchId:uid(),deviceSeq:st.deviceSeq+1,operations:[media(key),{type:'history.update',baseRevision:0,mediaId:key,editionId:'main',episodeId:'sync',lineId:null}]};const v=await x.send(d,body);if(v.status===200)return;assert.equal(v.status,409,JSON.stringify(v.data))}throw Error('30-device burst could not converge for '+account)}))});
 const eventD=devs[5][0],eventM=uid(),eventSession=uid();let es=ok(await x.state(eventD));const fkey=await db.prepare("SELECT key,rev FROM library_entities WHERE user_id=? AND kind='favorite' AND deleted=0 AND json_extract(body,'$.pinnedRank') IS NULL LIMIT 1").bind(users[5]).first();
 await sample('event_favorite_remove',async()=>{es=ok(await x.send(eventD,flow(eventD,es.deviceSeq+1,es.revision,favorite(fkey.key,'remove',fkey.rev))))});es=ok(await x.state(eventD));
 await sample('event_favorite_restore',async()=>{ok(await x.send(eventD,flow(eventD,es.deviceSeq+1,es.revision,favorite(fkey.key,'add',es.revision))))});es=ok(await x.state(eventD));
 await sample('event_new_episode_at_limit',async()=>{ok(await x.send(eventD,{schemaVersion:1,cursor:es.revision,batchId:uid(),deviceSeq:es.deviceSeq+1,operations:[media(eventM),{type:'history.update',baseRevision:0,mediaId:eventM,editionId:'main',episodeId:'s01e02',lineId:null},tick(eventM,eventSession,0,1,100)]}))});es=ok(await x.state(eventD));
 const complete={...tick(eventM,eventSession,es.revision,2,2700000),type:'progress.complete'};delete complete.intent;
 await sample('event_complete',async()=>{ok(await x.send(eventD,flow(eventD,es.deviceSeq+1,es.revision,complete)))});
 const qplan=(await db.prepare("EXPLAIN QUERY PLAN SELECT kind,key,body FROM library_entities WHERE user_id=? AND (rev,kind,key)>(?,?,?) ORDER BY rev,kind,key LIMIT 101").bind(users[0],0,'','').all()).results;
 result.pageQueryPlan=qplan.map(v=>v.detail);result.metrics=metrics;result.runSeconds=(Date.now()-t0)/1000;
 const sqlStats=spawnSync(process.env.PYTHON||'python',['-X','utf8','tests/library-storage.py',folder],{encoding:'utf8'});
 if(sqlStats.status!==0)throw Error(sqlStats.stderr);
 result.tableIndexBytes=sqlStats.status===0&&sqlStats.stdout.trim()?JSON.parse(sqlStats.stdout.trim()):null;
 const used=await pageSize(),receiptInsert="INSERT INTO library_operations(user_id,device_id,batch_id,seq,digest,revision,aliases,expires) SELECT ?,?,value,10000+CAST(key AS INTEGER),?,100,'[]',? FROM json_each(?)";for(let k=0;k<20;k++)await db.prepare(receiptInsert).bind(users[k%10],devs[k%10][0].id,'0'.repeat(64),t0+7*DAY,JSON.stringify(range(200).map(()=>uid()))).run();
 result.receiptMarginalBytesPerRow=((await pageSize())-used)/4000;
 const tombBase=await pageSize();for(let k=0;k<20;k++)await db.prepare("INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body) SELECT ?,'progress',value,?,value,2,?,1,NULL FROM json_each(?)").bind(users[k%10],anchors[k%10],t0,JSON.stringify(range(200).map(()=>uid()))).run();result.tombMarginalBytesPerRow=((await pageSize())-tombBase)/4000;
 await mkdir('artifacts',{recursive:true});await writeFile('artifacts/library-capacity.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
}finally{await x.close()}
