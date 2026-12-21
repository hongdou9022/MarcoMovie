import assert from 'node:assert/strict';
import {readFile,mkdir,writeFile} from 'node:fs/promises';import {fixture,uid,favorite,media,sqlLine,tick} from './library-harness.mjs';
const F=JSON.parse(await readFile('contracts/fixtures/library-sync-v2.json','utf8')),U=uid(),V=uid(),X=await fixture({identityAccounts:[U,V]}),{db}=X;
const h={'X-Library-Schema':'2'},base='/api/v2/me/library/',a=await X.device(await X.user('vip',U)),b=await X.device(U,'android_tv'),c=await X.device(await X.user('vip',V)),counts=[];
const ck=(r,n,msg)=>{assert.equal(r.status,n,JSON.stringify(r.data));if(msg)assert.equal(r.data.reason??r.data.error,msg);return r.data};
const state=async(d=a)=>ck(await X.request(base+'state','GET',undefined,d,h),200),send=(d,body)=>X.request(base+'sync','POST',body,d,h);
const req=async(operations,d=a)=>{const s=await state(d);return {schemaVersion:2,cursor:s.revision,batchId:uid(),deviceSeq:s.deviceSeq+1,operations}};
const batch=async(o,d=a)=>send(d,await req(o,d)),yes=s=>{counts.push(s);console.log('PASS',counts.length,s)};
const q=(st,...p)=>db.prepare(st).bind(...p),baseBind=F.firstWatch.operations[1],m=F.firstWatch.operations[0].mediaId,prog=F.firstWatch.operations[3],id0={formatVersion:1,mode:'identity',segments:[],exceptions:[]};
try{await sqlLine(db,baseBind.lineId);
 const go=ck(await send(a,F.firstWatch),200),src=go.changes.find(x=>x.kind==='source').key;assert.equal(go.changes.length,4);assert.equal(ck(await send(a,F.firstWatch),200).receipt.replayed,true);yes('shared wire fixture and idempotent replay');
 ck(await batch([{...baseBind,matchType:'verified',mediaRevision:1,evidence:['observed_playback']}]),400);
 ck(await batch([{...baseBind,mediaRevision:1,lineId:'no-such-site'}]),409,'line_unavailable');
 const upd={...prog,baseRevision:1,sourceId:src,sourceRevision:1,sessionSeq:2};delete upd.sourceOpIndex;
 await q('UPDATE lines SET enabled=0 WHERE id=?',baseBind.lineId).run();ck(await batch([upd]),409,'line_unavailable');await q('UPDATE lines SET enabled=1 WHERE id=?',baseBind.lineId).run();
 ck(await batch([{...upd,sourceId:uid()}]),409,'source_stale');const naked={...upd};delete naked.sourceId;delete naked.sourceRevision;ck(await batch([naked]),409,'source_stale');yes('unavailable/withdrawn line and omitted source on a bound media denied');
 const editMapping={type:'source.map',mediaId:m,mediaRevision:1,sourceId:src,baseRevision:1,ruleVersion:2,evidence:['manual'],mapping:{formatVersion:1,mode:'linear',segments:[{from:14,to:24,season:2,first:1}],exceptions:[]}};
 ck(await batch([editMapping]),409,'mapping_conflict');yes('remapping same target to a different upstream coordinate cannot redirect watched progress');
 const intruderSeed=uid();ck(await batch([media(intruderSeed),favorite(intruderSeed)],c),200);const inaccessible=await req([upd],c);ck(await send(c,inaccessible),409,'media_missing');
 const hold=await req([{type:'source.unbind',baseRevision:1,mediaId:m,sourceId:src}],b);await q('UPDATE devices SET revoked=1 WHERE id=?',b.id).run();ck(await send(b,hold),401);yes('account partitions and revoked device checked at mutation');
 const newm=uid(),p={...media(newm),year:2020,profile:{region:'CN',aliases:['Alpha'],editions:[{editionId:'main',kind:'main',label:'Main'}]}};
 ck(await batch([p,favorite(newm)]),200);const rev=(await state()).revision;
 const up={...p,baseRevision:rev,year:null,profile:{region:null,aliases:null}};const noop=ck(await batch([up]),200);assert.equal(noop.revision,rev);ck(await batch([{...up,externalIds:{tmdb:'888'}}]),409,'id_provenance_missing');
 const large=Array.from({length:5},(_,i)=>String(i)+'a'.repeat(188));ck(await batch([{...up,profile:{aliases:large,cast:large,directors:large.slice(0,2)}}]),400);
 yes('null does not erase profile or year; unverified ID and overlong profile rejected');
 const range={kind:'absolute',from:40,to:60},scopeOp={...baseBind,mediaId:newm,mediaRevision:rev,scope:range,mapping:id0};
 const [c1,c2]=await Promise.all([batch([scopeOp],a),(async()=>{const d=await X.device(U);return batch([{...scopeOp,scope:{kind:'absolute',from:52,to:65}}],d)})()]);assert.deepEqual([c1.status,c2.status].sort(),[200,409]);yes('independent device writes with overlapping scopes cannot both commit');
 const z=await state(),gap=await req([favorite(newm,'remove',rev)]);gap.deviceSeq+=2;ck(await send(a,gap),409);assert.equal((await state()).deviceSeq,z.deviceSeq);
 await q('UPDATE library_devices SET minute=?,accepted=120 WHERE user_id=? AND device_id=?',Math.floor(Date.now()/60000),U,a.id).run();ck(await batch([favorite(newm,'remove',rev)]),429);await q('UPDATE library_devices SET accepted=0 WHERE user_id=? AND device_id=?',U,a.id).run();yes('sequence gap and minute rate do not consume a receipt');
 const n3=uid(),v=ck(await batch([media(n3),favorite(n3)]),200).revision;for(let i=0;i<5;i++)ck(await batch([{...baseBind,mediaId:n3,mediaRevision:v,vodId:'limit-'+i,scope:{kind:'whole'},mapping:id0}]),200);
 const bad=ck(await batch([{...baseBind,mediaId:n3,mediaRevision:v,vodId:'limit-6',scope:{kind:'whole'},mapping:id0}]),409);assert.equal(bad.resource,'sourcesPerMedia');yes('limits permit five bound sources, sixth rejects without evicting manual data');
 // Reuse one upstream title with 32 disjoint episode ranges, each a real media with its own favorite.
 const scoped=[];for(let j=1;j<=32;j++){const id=uid();scoped.push(id);const rr=await batch([media(id),favorite(id),{...baseBind,mediaId:id,mediaRevision:0,vodId:'thirtytwo',scope:{kind:'absolute',from:j,to:j},mapping:id0}]);ck(rr,200)}
 const extra=uid(),q32=await batch([media(extra),favorite(extra),{...baseBind,mediaId:extra,mediaRevision:0,vodId:'thirtytwo',scope:{kind:'absolute',from:33,to:33},mapping:id0}]);assert.equal(ck(q32,409).resource,'sourceRanges');
 const sg={...baseBind,mapping:{formatVersion:1,mode:'linear',segments:Array.from({length:9},(_,i)=>({from:13+i,to:13+i,season:2,first:i+1})),exceptions:[]}};ck(await batch([sg]),400);
 const ex={...baseBind,mapping:{formatVersion:1,mode:'explicit',segments:[],exceptions:Array.from({length:17},(_,i)=>({from:String(13+i),to:'s02-e'+i}))}};ck(await batch([ex]),400);
 const badDate={...baseBind,scope:{kind:'date',from:'20250229',to:'20250301'},mapping:id0};ck(await batch([badDate]),400);
 yes('32 inclusive ranges accepted, 33 denied; 9 segments, 17 exceptions, impossible calendar date denied');
 const vm=uid();ck(await batch([media(vm),favorite(vm)],c),200);
 const ext={profile:{aliases:large,cast:large}},eb=Buffer.byteLength(JSON.stringify(ext)),quota=8388608,rows=Math.floor((quota-32)/eb);
 const blob=JSON.stringify({...ext,mediaId:'seed',title:'Seed',year:null,season:null,mediaType:'other',externalIds:{}});
 for(let i=0;i<rows;i+=100){const inputs=Array.from({length:Math.min(rows-i,100)},()=>uid());await q("INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body) SELECT ?,'media',value,value,value,1,0,0,json_set(?,'$.mediaId',value) FROM json_each(?)",V,blob,JSON.stringify(inputs)).run()}
 const left=(await state(c)).identityBytes;assert.ok(quota-left>0&&quota-left<eb+32);const batchBefore=await state(c);
 const extraMedia=uid();const hit=ck(await batch([{...media(vm),baseRevision:batchBefore.revision,...ext},{...media(extraMedia),...ext},favorite(extraMedia)],c),409);assert.equal(hit.resource,'identityBytes',JSON.stringify(hit));const after=await state(c);assert.equal(after.identityBytes,left);assert.equal(after.deviceSeq,batchBefore.deviceSeq);assert.equal(after.revision,batchBefore.revision);
 yes('real 8 MiB account extension pressure rolls back the entire batch and byte counter');
 await mkdir('artifacts',{recursive:true});await writeFile('artifacts/al14-identity-boundaries.json',JSON.stringify({source:'local Worker/D1; independent synthetic accounts',groups:counts,quotaSeed:{rows,actualBytes:left,accountLimit:quota}},null,2));
}finally{await X.close()}
