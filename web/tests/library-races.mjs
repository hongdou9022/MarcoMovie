import assert from 'node:assert/strict';import {fixture,uid,media,favorite,tick,sqlLine} from './library-harness.mjs';
export async function races(x){
 const u=await x.user(),a=await x.device(u),b=await x.device(u,'android_tv'),i=uid(),j=uid(),session=uid();
 const ok=r=>{assert.equal(r.status,200,JSON.stringify(r.data));return r.data},refused=(r,code)=>{assert.equal(r.status,409,JSON.stringify(r.data));assert.equal(r.data.reason??r.data.error,code)};
 const r1=ok(await x.batch(a,[media(i),favorite(i),tick(i,session,0,1,500)]));
 const r2=ok(await x.batch(b,[media(j),favorite(j)]));const merge=(a,b,from,to)=>({type:'media.merge',mediaId:a,targetMediaId:b,baseRevision:from,targetRevision:to,confirmed:true});
 const r3=ok(await x.batch(a,[merge(i,j,r1.revision,r2.revision)]));assert.deepEqual(r3.receipt.mediaAliases,[{from:i,to:j}]);assert.equal((await x.state(a)).data.counts.favorites,1);assert.equal((await x.state(a)).data.counts.progress,1);
 refused(await x.batch(b,[favorite(i)]),'merged');
 const another=uid();ok(await x.batch(b,[{...media(another),season:2},favorite(another)]));refused(await x.batch(b,[merge(another,j,r3.revision+1,2)]),'incompatible_identity');
 const duplicate=uid();const dr=ok(await x.batch(b,[media(duplicate),tick(duplicate,uid(),0,1,250)]));refused(await x.batch(a,[merge(duplicate,j,dr.revision,2)]),'progress_mismatch');
 refused(await x.batch(a,[tick(j,session,r3.revision,2,600,{durationMs:4020000})]),'duration_mismatch');
 let line='source-race';await sqlLine(x.db,line);
 const bind=(m,k)=>({type:'source.bind',mediaId:m,lineId:line,vodId:'vod'+k,editionId:'main',matchType:'confirmed',baseRevision:0});
 ok(await x.batch(a,Array.from({length:5},(_,k)=>bind(j,k))));refused(await x.batch(a,[bind(j,6)]),'quota_exceeded');refused(await x.batch(a,[bind(another,1)]),'source_bound');
 const pins=[];for(let k=0;k<11;k++){const m=uid();const rr=ok(await x.batch(a,[media(m),favorite(m)]));pins.push({m,r:rr.revision});if(k<10)ok(await x.batch(a,[{type:'favorite.pin',mediaId:m,pinnedRank:k+1,baseRevision:rr.revision}]))}
 refused(await x.batch(b,[{type:'favorite.pin',mediaId:pins[10].m,pinnedRank:1,baseRevision:pins[10].r}]),'rank_taken');
 const r0=await x.state(a),target=uid(),req={schemaVersion:1,cursor:r0.data.revision,batchId:uid(),deviceSeq:r0.data.deviceSeq+1,operations:[media(target),favorite(target)]};
 const collision=await Promise.all([x.send(a,req),x.send(a,req)]);collision.forEach(ok);assert.equal(collision.filter(v=>v.data.receipt.replayed).length,1);
 refused(await x.send(a,{...req,batchId:uid(),deviceSeq:req.deviceSeq+2}),'sequence_gap');
 const p=ok(await x.snap(a,'?limit=1'));const d=await x.send(a,{schemaVersion:1,cursor:0,operations:[],page:p.nextPage});assert.equal(d.status,400);
 const mediaOp={type:'progress.clear',scope:'episode',mediaId:j,episodeId:'s01e02',editionId:'main',baseRevision:r3.revision};
 ok(await x.batch(a,[mediaOp]));const t=ok(await x.state(a));refused(await x.batch(b,[{...tick(j,uid(),0,1,500),observedRevision:r3.revision}]),'deleted');
 ok(await x.batch(a,[{type:'progress.clear',scope:'media',mediaId:j,baseRevision:t.revision}]));
 const clearr=ok(await x.state(a));ok(await x.batch(a,[{type:'progress.clear',scope:'all',baseRevision:clearr.revision}]));
 const clock=uid(),play=uid();
 const cl=ok(await x.batch(a,[media(clock),favorite(clock),tick(clock,play,0,1,500)]));
 const current=async ()=>ok(await x.snap(b)).changes.find(c=>c.kind==='progress'&&c.value.mediaId===clock);
 const first=await current();
 assert.equal(first.value.sessionSeq,1);
 const hold=ok(await x.batch(a,[tick(clock,play,cl.revision,8,500)]));
 assert.equal(hold.revision,cl.revision);
 assert.deepEqual(hold.changes,[]);
 assert.deepEqual(await current(),first);
 refused(await x.batch(a,[tick(clock,play,cl.revision,7,600)]),'stale_session');
 const moved=ok(await x.batch(a,[tick(clock,play,cl.revision,9,600)]));
 const saved=await current();
 assert.equal(saved.revision,moved.revision);
 assert.equal(saved.value.sessionSeq,9);
 assert.equal(saved.value.positionMs,600);
 console.log('PASS v1 equal-position ticks only advance the private sequence watermark');
 const strong=uid(),dup=uid(),season2=uid();ok(await x.batch(a,[{...media(strong),season:1,externalIds:{tmdb:'123456'}},favorite(strong)]));refused(await x.batch(b,[{...media(dup),season:1,externalIds:{tmdb:'123456'}},favorite(dup)]),'identity_already_bound');ok(await x.batch(b,[{...media(season2),season:2,externalIds:{tmdb:'123456'}},favorite(season2)]));
 assert.equal((await x.request('/api/v2/me/library/sync','POST',{},a,{'Content-Type':'application/jsonbroken'})).status,415);
 const from=uid(),to=uid(),sourcePlay=uid(),targetPlay=uid();
 const orig=ok(await x.batch(a,[media(from),favorite(from),tick(from,sourcePlay,0,1,100)])),dst=ok(await x.batch(a,[media(to),favorite(to),tick(to,targetPlay,0,1,100)]));
 const oldG=dst.changes.find(z=>z.kind==='progress'&&z.value?.mediaId===to);assert.ok(oldG);
 ok(await x.batch(a,[{type:'progress.clear',scope:'episode',baseRevision:oldG.revision,mediaId:to,editionId:'main',episodeId:'s01e02'}]));ok(await x.batch(a,[tick(from,sourcePlay,orig.revision,8,100)]));
 const merged=ok(await x.batch(a,[merge(from,to,orig.revision,dst.revision)]));refused(await x.batch(a,[tick(to,sourcePlay,merged.revision,7,200)]),'stale_session');
 const pre=ok(await x.state(a)),ids8=Array.from({length:4},()=>uid());const late=ids8.flatMap(z=>[media(z),favorite(z)]);late[7]={type:'progress.clear',scope:'episode',mediaId:ids8[3],editionId:'main',episodeId:'s01e02',baseRevision:0};assert.equal((await x.batch(a,late)).status,400);assert.deepEqual(ok(await x.state(a)),pre);
 const bound=await x.db.prepare("SELECT key,rev FROM library_entities WHERE user_id=? AND kind='source' AND media=? AND json_extract(body,'$.vodId')='vod0'").bind(u,j).first();assert.ok(bound);assert.equal((await x.batch(a,[bind(j,0),{type:'source.unbind',mediaId:j,sourceId:bound.key,baseRevision:bound.rev}])).status,400);
 const afterLast=ok(await x.state(a));const recorded=await x.db.prepare('SELECT last_batch_id,last_digest,last_applied_revision FROM library_devices WHERE user_id=? AND device_id=?').bind(u,a.id).first();assert.ok(recorded.last_batch_id&&recorded.last_digest.length===64&&recorded.last_applied_revision===afterLast.revision);
 const minute=Math.floor(Date.now()/60000);await x.db.prepare('UPDATE library_devices SET minute=?,accepted=120 WHERE user_id=? AND device_id=?').bind(minute,u,a.id).run();const denied=await x.batch(a,[favorite(j)]);assert.equal(denied.status,429);assert.equal(ok(await x.state(a)).deviceSeq,afterLast.deviceSeq);
 const headers={'Content-Type':'text/plain'};assert.equal((await x.request('/api/v2/me/library/sync','POST',{},a,headers)).status,415);
 assert.equal((await x.request('/api/v2/me/library/sync','POST','x'.repeat(262145),a)).status,413);
 console.log('PASS WS-T07/08/09/10/14, identity/merge/alias, quota & concurrent duplicate, scope guards and media-type/size boundaries')
}
if(process.argv[1]?.endsWith('library-races.mjs')){
 const {playbackRaces}=await import('./library-playback-races.mjs');
 const {continuity}=await import('./library-continuity.mjs');
 const x=await fixture();
 try{await races(x)}finally{await x.close()}
 await playbackRaces();
 await continuity();
}
