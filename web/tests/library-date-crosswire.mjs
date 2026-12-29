// Deterministic local Worker/D1. Native coordinates come from each platform's production JVM run.
import assert from 'node:assert/strict';
import {readFile,writeFile} from 'node:fs/promises';
import {fixture,media,uid,tick,sqlLine} from './library-harness.mjs';
const records=JSON.parse(await readFile(new URL('../../docs/client-upgrade/android-library/al14-evidence/date-wire-after.json',import.meta.url),'utf8')).platforms;
const val=(k,id)=>{const v=records[k].find(z=>z.case===id);assert(v.passed);return v.actual};
const account=uid(),x=await fixture({identityAccounts:[account],upgrade:true}),phone=await x.device(await x.user('vip',account)),tv=await x.device(account,'android_tv');
const pre='/api/v2/me/library/', H={'X-Library-Schema':'2'},id=uid(),e='main',line='date-fixture';
const req=(d,r,method='GET',body)=>x.request(pre+r,method,body,d,H);
const ok=v=>{assert.equal(v.status,200,JSON.stringify(v.data));return v.data};
const snapshot=async dev=>ok(await req(dev,'snapshot')).changes;
async function post(dev,ops){let s=ok(await req(dev,'state'));let b={schemaVersion:2,batchId:uid(),cursor:s.revision,deviceSeq:s.deviceSeq+1,operations:ops};return {b,d:ok(await req(dev,'sync','POST',b))}}
const mapping={formatVersion:1,mode:'explicit',segments:[],exceptions:[{from:'20261218-a',to:'s02-e008'},{from:'20261218-b',to:'s02-e009'}]};
try{
 await sqlLine(x.db,line);
 const mUp=val('mobile','up'),vUp=val('tv','up'),mDown=val('mobile','down'),vDown=val('tv','down');assert.equal(mUp,vUp);assert.equal(mDown,vDown);assert.notEqual(mUp,mDown);
 const bind={type:'source.bind',mediaId:id,mediaRevision:0,baseRevision:0,editionId:e,vodId:'dates',lineId:line,matchType:'confirmed',scope:{kind:'date',from:'20260101',to:'20261231'},mapping,evidence:['manual','confirmed_mapping'],ruleVersion:1};
 const first=await post(phone,[media(id),bind,{...tick(id,uid(),0,1,41000),episodeId:mUp,sourceOpIndex:1}]);
 const view=await snapshot(tv),src=view.find(c=>c.kind==='source'),up=view.find(c=>c.kind==='progress');assert.deepEqual(src.value.mapping,mapping);assert.equal(up.value.episodeId,vUp);assert.equal(up.value.positionMs,41000);
 const second=await post(tv,[{...tick(id,uid(),0,1,93000),episodeId:vDown,sourceId:src.key,sourceRevision:src.revision}]);assert.equal(ok(await req(tv,'sync','POST',second.b)).receipt.replayed,true);
 const back=(await snapshot(phone)).filter(c=>c.kind==='progress'&&!c.deleted);assert.equal(back.length,2);
 assert.equal(back.find(c=>c.value.episodeId===mUp).value.positionMs,41000);assert.equal(back.find(c=>c.value.episodeId===mDown).value.positionMs,93000);
 assert(back.every(c=>c.value.sourceId===src.key&&c.value.mediaId===id&&c.value.editionId===e));
 const out={basis:'Independent mobile and TV JVM projections fed into real local Worker/D1, synthetic account and both device sessions. Not physical playback.',phoneToTv:{episode:vUp,positionMs:41000},tvToPhone:{episode:mDown,positionMs:93000},activeProgressRows:back.length,ownerUnchanged:true,replayed:true};
 if(!process.argv.includes('--no-write')) await writeFile(new URL('../../docs/client-upgrade/android-library/al14-evidence/date-crosswire-worker.json',import.meta.url),JSON.stringify(out,null,2));
 console.log('PASS two JVM date parts stay separate across native session types, local service and replay')
}finally{await x.close()}
