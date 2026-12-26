import assert from 'node:assert/strict';
import {fixture,uid,media,favorite,tick,sqlLine} from './library-harness.mjs';
import {createHmac,randomBytes} from 'node:crypto';
const testPageKey=randomBytes(32).toString('hex');const x=await fixture({upgrade:true,pageSecret:testPageKey});let n=0;
function check(test,msg){assert.ok(test,msg);console.log('PASS library '+ ++n+' '+msg)}
function expected(v,status,reason){assert.equal(v.status,status,JSON.stringify(v.data));if(reason)assert.equal(v.data.reason??v.data.error,reason);return v.data}
try{
 const U=await x.user(),V=await x.user(),a=await x.device(U),b=await x.device(U,'android_tv'),other=await x.device(V);
 const browser=await x.browser('admin'),vipBrowser=await x.browser('vip');
 const id=uid(),s=uid(),s2=uid();
 const line='demo-a';await sqlLine(x.db,line);await sqlLine(x.db,'demo-b');
 const bind=(lineId,vodId)=>({type:'source.bind',baseRevision:0,mediaId:id,lineId,vodId,editionId:'main',matchType:'confirmed'});
 const h=(lineId,rev=0)=>({type:'history.update',baseRevision:rev,mediaId:id,editionId:'main',episodeId:'s01e02',lineId});
 const fetchPage=(d,cursor,extra={})=>x.send(d,{schemaVersion:1,cursor,operations:[],...extra});
 const library='/api/v2/me/library/';
 for(const route of ['state','sync','snapshot']){const m=route==='sync'?'POST':'GET',body=m==='POST'?{}:undefined;
 expected(await x.request(library+route,m,body),401);
 for(const web of [browser,vipBrowser])expected(await x.request(library+route,m,body,web),403,'native_device_required')}
 check(true,'WS-T01 native bearer mandatory for all three routes; admin and VIP browsers cannot use');
 expected(await x.state(a),200);check((await x.state(other)).data.revision===0,'empty account has no implicit writes');
 check((await x.request('/api/v2/me','GET',undefined,a)).data.libraryRevision===0&&!('libraryRevision' in (await x.request('/api/v2/me','GET',undefined,browser)).data),'native-only revision');
 const capability=(await x.request('/api/v2/me/capabilities','GET',undefined,a)).data.librarySync;
 check(capability.enabled&&capability.schemaVersion===1&&capability.progressIntervalSeconds===90,'capability advertises 90-second progress interval when configured');
 const req={schemaVersion:1,cursor:0,batchId:uid(),deviceSeq:1,operations:[media(id),bind(line,'first'),favorite(id)]};
 const init=expected(await x.send(a,req),200);check(init.revision===1&&init.changes.map(c=>c.kind).join()==='favorite,media,source','E01 create linked records in one revision');
 const replay=expected(await x.send(a,req),200);check(replay.receipt.replayed&&replay.revision===1,'WS-T03 dropped acknowledgement exact replay');expected(await x.send(a,{...req,operations:[favorite(id)]}),409,'batch_reused');
 expected(await x.batch(a,[h(line),tick(id,s,0,1,720000)]),200);
 check((await x.state(other)).data.counts.progress===0,'WS-T02 isolation between VIP accounts with identical possible entity ids');
 expected(await x.batch(a,[tick(id,s,0,1,10000,{episodeId:'s01e03'})]),200);
 await x.db.prepare('DELETE FROM lines WHERE id=?').bind(line).run();
 expected(await x.batch(b,[bind('demo-b','other'),h('demo-b',2),tick(id,s2,2,1,720000,{intent:'takeover'})]),200);
 const hit=(await x.state(a)).data.revision;
 expected(await x.batch(b,[tick(id,s2,hit,2,480000,{intent:'seek'})]),200);
 expected(await x.batch(a,[tick(id,s,2,2,1080000,{observedRevision:2})]),409,'stale_session');
 check(true,'WS-T05/E02–E05 old offline heartbeat cannot replace explicit seek after TV takeover');
 expected(await x.batch(b,[tick(id,s2,hit,3,800000)]),409,'intent_changed');expected(await x.batch(b,[tick(id,s2,hit+1,3,200000)]),409,'position_regressed');
 const rr=(await x.state(b)).data.revision;const complete={...tick(id,s2,rr,3,2100000),type:'progress.complete'};delete complete.intent;expected(await x.batch(b,[complete]),200);expected(await x.batch(b,[tick(id,s2,rr+1,4,2200000)]),409,'completed');
 const rs={...complete,type:'progress.restart',playSessionId:uid(),positionMs:0,sessionSeq:1,baseRevision:rr+1};expected(await x.batch(b,[rs]),200);
 expected(await x.batch(a,[favorite(id,'remove',1)]),200);const deleted=(await x.state(a)).data.revision;
 expected(await x.batch(a,[{...favorite(id),observedRevision:1}]),409,'deleted');expected(await x.batch(a,[favorite(id,'add',deleted)]),200);
 check(true,'WS-T04 observed deletion required before a new favorite');
 expected(await x.batch(a,[{type:'history.hide',baseRevision:hit,mediaId:id}]),200);
 const hist=(await x.state(a)).data.revision;expected(await x.batch(a,[{type:'history.remove',baseRevision:hist,mediaId:id,clearProgress:false}]),200);
 check((await x.state(a)).data.counts.progress===2,'history removal preserves progress unless requested');
 const before=(await x.state(a)).data;const bad=uid();expected(await x.batch(a,[media(bad),{...favorite(id,'remove',1)}]),409);
 check((await x.state(a)).data.deviceSeq===before.deviceSeq&&!((await x.snap(a)).data.changes.some(i=>i.key===bad)),'WS-T10 all changes rolled back on later conflict');
 expected(await x.send(a,{schemaVersion:1,cursor:0,operations:[],userId:V}),400);expected(await x.send(a,{schemaVersion:3,cursor:0,operations:[]}),400);expected(await x.send(a,{schemaVersion:2,cursor:0,operations:[]}),503);
 expected(await x.batch(a,[{...favorite(id),url:'https://media.invalid'}]),400);
 expected(await x.batch(a,Array(9).fill(favorite(id))),400);
 const ids=Array.from({length:4},()=>uid());const eight=ids.flatMap(i=>[media(i),favorite(i)]);
 expected(await x.batch(a,eight),200);check(true,'strict nested schema, 0/8/9 ops and max write body');
 let p=expected(await x.snap(a,'?limit=2'),200);const H=p.revision;check(p.hasMore&&p.nextCursor===null,'WS-T09 keyset continuation before advancing cursor');
 expected(await x.snap(other,'?page='+p.nextPage),400);expected(await x.snap(b,'?page='+p.nextPage),400);
 const originalPage=p.nextPage;const payload=JSON.parse(Buffer.from(originalPage.split('.')[0],'base64url'));payload.exp=Date.now()-1;const expiredPayload=Buffer.from(JSON.stringify(payload));const expiredPage=expiredPayload.toString('base64url')+'.'+createHmac('sha256',testPageKey).update(expiredPayload).digest('base64url');expected(await x.snap(a,'?page='+expiredPage),409,'page_expired');const mutated=expected(await x.batch(a,[favorite(ids[0],'remove',H)]),200);
 let seen=p.changes;while(p.hasMore){p=expected(await x.snap(a,'?limit=2&page='+p.nextPage),200);seen=seen.concat(p.changes)}
 check(p.nextCursor===H&&new Set(seen.map(c=>c.kind+c.key)).size===seen.length,'stable pages without duplicates');
 check(expected(await fetchPage(a,H),200).changes.some(c=>c.key===ids[0]&&c.deleted),'concurrent snapshot deletion arrives on catch-up');
 expected(await x.snap(a,'?page='+originalPage.replace(/^./,v=>v==='a'?'b':'a')),400);
 expected(await fetchPage(a,mutated.revision+100),409,'cursor_ahead');
 const rev=(await x.state(a)).data.revision;expected(await x.batch(a,[{type:'history.clear',baseRevision:rev,clearProgress:true}]),200);
 const after=(await x.state(a)).data;check(after.counts.progress===0&&after.counts.history===0&&after.counts.favorites>0,'WS-T06 clear keeps favorites');
 expected(await x.batch(a,[tick(id,s,0,1,10000,{observedRevision:rev})]),409,'cleared');
 const srcrev=1, srckey=init.changes.find(x=>x.kind==='source').key;
 expected(await x.batch(a,[{type:'source.unbind',baseRevision:srcrev,sourceId:srckey,mediaId:id}]),200);
 expected(await x.batch(a,[{...bind(line,'new')}]),409,'line_unavailable');
 check(true,'WS-T13 delisted route does not remove film/progress; cannot bind new item on it');
 const nom=(await x.state(a)).data;expected(await x.batch(a,[favorite(id)]),200);check((await x.state(a)).data.revision===nom.revision,'WS-T15 no business revision for equivalent favorite');
 await x.db.prepare('UPDATE library_operations SET expires=0 WHERE user_id=?').bind(U).run();await x.request('/_fixture_tick');
 expected(await x.send(a,req),409,'sequence_replayed');check(true,'WS-T14 receipt expiry does not remove device high-water');
 const confirmedState=(await x.state(a)).data;const oldReceipt={schemaVersion:1,cursor:0,deviceSeq:confirmedState.deviceSeq+1,batchId:uid(),operations:[favorite(id)]};expected(await x.send(a,oldReceipt),200);
 await x.db.prepare("UPDATE library_entities SET at=0 WHERE user_id=? AND deleted=1").bind(U).run();await x.request('/_fixture_tick');await x.request('/_fixture_tick');
 const floor=(await x.state(a)).data.minRevision;check(floor>0,'90-day GC advances minimum revision');const acknowledged=expected(await x.send(a,oldReceipt),409,'snapshot_required');assert.equal(acknowledged.receipt.replayed,true);expected(await fetchPage(a,0),409,'snapshot_required');expected(await fetchPage(a,floor),200);
 const saved=(await x.state(a)).data;await x.db.exec("CREATE TRIGGER library_fixture_abort BEFORE INSERT ON library_operations BEGIN SELECT RAISE(ABORT,'fixture_write_failure'); END;");
 expected(await x.batch(a,[{type:'favorite.pin',mediaId:id,baseRevision:deleted+1,pinnedRank:1}]),500);
 assert.deepEqual((await x.state(a)).data,saved);await x.db.exec('DROP TRIGGER library_fixture_abort');check(true,'WS-T15 actual D1 late statement failure rolls back rows, counts and watermark');
 const disabledUser=await x.user(),onlyDisabled=await x.device(disabledUser);expected(await x.state(onlyDisabled),200);await x.db.prepare('UPDATE users SET enabled=0 WHERE id=?').bind(disabledUser).run();expected(await x.state(onlyDisabled),401);await x.db.prepare('UPDATE users SET enabled=1 WHERE id=?').bind(disabledUser).run();expected(await x.state(onlyDisabled),200);
 await x.db.prepare('UPDATE devices SET revoked=1 WHERE id=?').bind(b.id).run();expected(await x.state(b),401);
 await x.db.prepare('UPDATE users SET session_version=session_version+1 WHERE id=?').bind(U).run();expected(await x.state(a),401);
 await x.db.prepare('UPDATE users SET enabled=0 WHERE id=?').bind(U).run();expected(await x.state(a),401);
 check((await x.db.prepare('SELECT count(*) n FROM library_entities WHERE user_id=?').bind(U).first()).n>0,'disabling/revoking accounts does not erase content');
 await x.db.prepare('DELETE FROM users WHERE id=?').bind(U).run();for(const table of ['library_state','library_entities','library_devices','library_operations','library_orphans'])assert.equal((await x.db.prepare('SELECT count(*) n FROM '+table+' WHERE user_id=?').bind(U).first()).n,0);check(true,'WS-T12 permanent account deletion cascades');
 console.log('Library suite checks:',n)
}finally{await x.close()}
const disabled=await fixture({on:false});try{const a=await disabled.device(await disabled.user());expected(await disabled.state(a),503,'library_unavailable');check(!(await disabled.request('/api/v2/me/capabilities','GET',undefined,a)).data.librarySync.enabled,'off gate');}finally{await disabled.close()}
const missing=await fixture({pageSecret:''});try{const a=await missing.device(await missing.user());expected(await missing.state(a),503,'library_unavailable');check(true,'missing signing secret keeps service unavailable')}finally{await missing.close()}
