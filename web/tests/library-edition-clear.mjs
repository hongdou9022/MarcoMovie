// Explicitly synthetic. Two actual native-device sessions and real Worker + local D1; no real-site mutation.
import assert from 'node:assert/strict';import {writeFile}from'node:fs/promises';import {fixture,media,uid,tick,sqlLine}from'./library-harness.mjs';
const user=uid(),x=await fixture({identityAccounts:[user],upgrade:true});const a=await x.device(await x.user('vip',user)),peer=await x.device(user,'android_tv');const H={'X-Library-Schema':'2'},path='/api/v2/me/library/',m=uid(),line='fixture-line';const r=(dev,s,verb='GET',body)=>x.request(path+s,verb,body,dev,H);
function ok(v){assert.equal(v.status,200,JSON.stringify(v.data));return v.data}
async function submit(dev,ops){const state=ok(await r(dev,'state'));let b={schemaVersion:2,deviceSeq:state.deviceSeq+1,batchId:uid(),cursor:state.revision,operations:ops};return {b,data:ok(await r(dev,'sync','POST',b))}}
const bind=(editionId,vodId,revision)=>({type:'source.bind',mediaId:m,mediaRevision:revision,baseRevision:0,editionId,vodId,lineId:line,matchType:'confirmed',scope:{kind:'whole'},mapping:{formatVersion:1,mode:'identity',segments:[],exceptions:[]},evidence:['manual'],ruleVersion:1});
try{
 await sqlLine(x.db,line);
 await submit(a,[{...media(m),profile:{editions:[{editionId:'main',kind:'main',label:'Theatrical'},{editionId:'edit-alt',kind:'cut',label:'Alternate'}]}},bind('main','first',0),{...tick(m,uid(),0,1,37000),episodeId:'ep1',sourceOpIndex:1},{type:'history.update',mediaId:m,baseRevision:0,editionId:'main',episodeId:'ep1',lineId:line,sourceOpIndex:1}]);
 const second=await submit(a,[bind('edit-alt','second',1),{...tick(m,uid(),0,1,82000),episodeId:'ep1',editionId:'edit-alt',sourceOpIndex:0},{type:'history.update',mediaId:m,baseRevision:1,episodeId:'ep1',editionId:'edit-alt',lineId:line,sourceOpIndex:0}]);
 const snap=async()=>ok(await r(peer,'snapshot')).changes;
 const pre=await snap(),progress=pre.filter(v=>v.kind==='progress'&&!v.deleted),target=progress.find(v=>v.value.editionId==='edit-alt');assert.equal(progress.length,2);
 const clear=await submit(peer,[{type:'progress.clear',scope:'episode',mediaId:m,episodeId:'ep1',editionId:target.value.editionId,baseRevision:target.revision}]);
 assert.equal(ok(await r(peer,'sync','POST',clear.b)).receipt.replayed,true);
 const after=await snap();const live=after.filter(v=>v.kind==='progress'&&!v.deleted);
 assert.equal(live.length,1);assert.equal(live[0].value.editionId,'main');assert.equal(live[0].value.positionMs,37000);
 assert.equal(after.filter(v=>v.kind==='source'&&!v.deleted).length,2);
 const out={basis:'fresh per-run real local Worker/D1; synthetic account, phone+TV native session types, no physical UI or original site writes',mainPositionBefore:37000,mainPositionAfter:37000,alternateBeforeMs:82000,alternateProgressAfter:0,activeSourcesAfter:2,replayed:true};
 await writeFile('../docs/client-upgrade/android-library/al14-evidence/history-clear-worker.json',JSON.stringify(out,null,2));console.log('PASS exact edition/episode clear preserves main and both sources; replay idempotent');
}finally{await x.close()}
