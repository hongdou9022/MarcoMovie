import {actor,C,Environ,sql,one,digest} from "../common";
import {LibraryFault,State,Row,Obj,empty,unpack,tuple,counts,limits,validate,stable,reject} from "./model";
import {policy,natural} from "./identity";
import {Plan} from "./plan";
export const enabled=(e:Environ)=>e.LIBRARY_SYNC_ENABLED==="1"&&typeof e.LIBRARY_PAGE_SECRET==="string"&&e.LIBRARY_PAGE_SECRET.length>=32;
export const capability=(e:Environ)=>({enabled:enabled(e),schemaVersion:1,maxBatchSize:8,maxPageSize:100,progressIntervalSeconds:90,limits});
export function requireNative(c:C){if(!/^Bearer [a-f0-9]{64}$/.test(c.req.header("Authorization")??"")||!actor(c).device_id||!actor(c).kind)reject(403,"native_device_required");if(!enabled(c.env))reject(503,"library_unavailable")}
const eligible=(c:C)=>c.env.LIBRARY_IDENTITY_ENABLED==="1"&&(c.env.LIBRARY_IDENTITY_ACCOUNTS??"").split(",").map(s=>s.trim()).includes(actor(c).id);
// A rolling Worker may temporarily see 0007. Never force a real database migration just to advertise capabilities.
const ready=async(c:C)=>!!await one(c.env,"SELECT 1 ok FROM sqlite_master WHERE type='view' AND name='library_identity_assert'");
export async function capabilities(c:C){const cap=capability(c.env),a=actor(c);const row=cap.enabled?await one(c.env,"SELECT * FROM library_state WHERE user_id=?",a.id):null;
 const s=Number(row?.schema_version??1),on=cap.enabled&&(s===2||eligible(c)&&(row?.schema_version!==undefined||await ready(c)));
 return {librarySync:{...cap,enabled:cap.enabled&&s===1},libraryIdentity:{enabled:on,supportedSchemas:on?[1,2]:[1],accountSchema:s,...policy}};
}
export function requested(c:C,fallback=1){const h=c.req.header("X-Library-Schema");if(h===undefined)return fallback;if(h!=="1"&&h!=="2")reject(400,"unsupported_schema");return Number(h)}
async function gate(c:C,s:State,ver:number,writes=false){if(ver===2&&s.schema_version===undefined&&!(await ready(c)))reject(503,"library_identity_unavailable");if(ver===1&&(s.schema_version??1)===2)reject(409,"schema_upgrade_required",{accountSchema:2});if(ver===2&&(s.schema_version??1)===1&&!eligible(c))reject(503,"library_identity_unavailable");if(writes&&ver===2&&c.env.LIBRARY_IDENTITY_ENABLED==="paused")reject(503,"library_identity_paused")}
const now=()=>Date.now();
const live="EXISTS(SELECT 1 FROM sessions s JOIN users u ON u.id=s.user_id JOIN devices d ON d.id=s.device_id AND d.user_id=s.user_id WHERE s.id=? AND s.user_id=? AND s.device_id=? AND s.revoked=0 AND s.access_until>CAST(unixepoch('subsec')*1000 AS INTEGER) AND u.enabled=1 AND s.version=u.session_version AND d.revoked=0)";
const authArgs=(c:C)=>[actor(c).session_id,actor(c).id,actor(c).device_id];
const st=(c:C)=>sql(c.env,"SELECT * FROM library_state WHERE user_id=?",actor(c).id);
const summary=(c:C)=>sql(c.env,"SELECT COALESCE((SELECT seq FROM library_devices WHERE user_id=? AND device_id=?),0) seq, COALESCE((SELECT accepted FROM library_devices WHERE user_id=? AND device_id=? AND minute=?),0) accepted,"+live+" live",actor(c).id,actor(c).device_id,actor(c).id,actor(c).device_id,Math.floor(now()/60000),...authArgs(c));
export async function state(c:C){const [s,d]=await c.env.DB.batch<Obj>([st(c),summary(c)]);if(!(d.results[0] as any).live)reject(401,"unauthenticated");const v=(s.results[0]??empty) as State;const ver=requested(c);await gate(c,v,ver);return {schemaVersion:ver,...(ver===2?{accountSchema:v.schema_version??1,identityBytes:v.identity_bytes??0,identityBytesLimit:policy.identityBytes}:{}),revision:v.revision,minRevision:v.min_revision,deviceSeq:d.results[0].seq,counts:counts(v),limits}}
const lineQuery="SELECT l.id FROM lines l LEFT JOIN feeds f ON f.id=l.feed_id LEFT JOIN line_flags lf ON lf.line_id=l.id AND lf.user_id=? LEFT JOIN feed_flags ff ON ff.feed_id=f.id AND ff.user_id=? WHERE l.id IN(SELECT value FROM json_each(?)) AND COALESCE(lf.enabled,l.enabled)=1 AND (l.feed_id IS NULL OR COALESCE(ff.enabled,f.enabled)=1)";
function sourceLines(ops:Obj[]){return [...new Set(ops.filter(o=>o.type==="source.bind").map(o=>o.lineId))]}
const mergeCap=120;
async function plan(c:C,b:Obj,s:State){
 const a=actor(c),u=a.id,ops:Obj[]=b.operations,ids=JSON.stringify([...new Set(ops.flatMap(o=>[o.mediaId,o.targetMediaId,...(o.parts??[]).map((x:Obj)=>x.mediaId)].filter(Boolean)))]),statements:D1PreparedStatement[]=[];
 const q=(s:string,...args:any[])=>statements.push(sql(c.env,s,...args));
 const ents="SELECT * FROM library_entities WHERE user_id=? AND ";
 const media=" IN(SELECT value FROM json_each(?))";
 const merge=ops[0].type==="media.merge";
 if(merge)q(ents+"media"+media+" LIMIT 121",u,ids);
 else{
  q(ents+"kind IN ('media','alias','history','favorite') AND key"+media,u,ids);
  const progress=ops.filter(o=>o.type.startsWith("progress.")&&o.episodeId).map(o=>tuple(o.mediaId,o.editionId,o.episodeId));
  if(progress.length)q("SELECT e.* FROM json_each(?) j CROSS JOIN library_entities e INDEXED BY library_natural WHERE e.user_id=? AND e.kind='progress' AND e.natural=j.value",JSON.stringify(progress),u);
  if(ops.some(o=>o.type.startsWith("source.")||o.type==="history.update"||b.schemaVersion===2&&o.type.startsWith("progress.")))q("SELECT e.* FROM json_each(?) j CROSS JOIN library_entities e INDEXED BY library_by_media WHERE e.user_id=? AND e.media=j.value AND e.kind='source' AND e.deleted=0",ids,u);
  // Whole already has the unique v1 natural key. Index only nonwhole ranges so migration does not duplicate every legacy binding.
  const bindings=[...new Set(ops.filter(o=>o.type==="source.bind").flatMap(o=>[natural(o.lineId,o.vodId,o.editionId,o.scope),natural(o.lineId,o.vodId,o.editionId)]))];
  if(bindings.length)q("SELECT e.* FROM json_each(?) j CROSS JOIN library_entities e INDEXED BY library_natural WHERE e.user_id=? AND e.kind='source' AND e.natural=j.value",JSON.stringify(bindings),u);
  if(b.schemaVersion===2){
   for(const o of ops.filter(o=>o.type==="source.bind"))q("SELECT * FROM library_entities INDEXED BY library_source_scope WHERE user_id=? AND kind='source' AND deleted=0 AND json_extract(body,'$.scope.kind')<>'whole' AND json_extract(body,'$.lineId')=? AND json_extract(body,'$.vodId')=? AND json_extract(body,'$.editionId')=? LIMIT 33",u,o.lineId,o.vodId,o.editionId);
   for(const o of ops.filter(o=>o.type==="source.split"))q("SELECT e.* FROM library_entities anchor CROSS JOIN library_entities e INDEXED BY library_source_scope WHERE anchor.user_id=? AND anchor.kind='source' AND anchor.key=? AND e.user_id=anchor.user_id AND e.kind='source' AND e.deleted=0 AND json_extract(e.body,'$.scope.kind')<>'whole' AND json_extract(e.body,'$.lineId')=json_extract(anchor.body,'$.lineId') AND json_extract(e.body,'$.vodId')=json_extract(anchor.body,'$.vodId') AND json_extract(e.body,'$.editionId')=json_extract(anchor.body,'$.editionId') LIMIT 33",u,o.sourceId);
   for(const o of ops.filter(o=>o.type==="source.map"||o.type==="media.upsert"&&o.profile?.editions))q("SELECT * FROM library_entities INDEXED BY library_by_media WHERE user_id=? AND media=? AND deleted=0 AND kind IN ('progress','history','source')",u,o.mediaId);
  }
  const dels=ops.filter(o=>o.sourceId).map(o=>o.sourceId);if(dels.length)q(ents+"kind='source' AND key"+media,u,JSON.stringify(dels));
 }
 for(const ns of ["tmdb","imdb","douban"]){
  const values=ops.filter(o=>o.type==="media.upsert"&&o.externalIds[ns]).map(o=>o.externalIds[ns]);
  // An existing v2 title may acquire a season while retaining an earlier ID.
  // Read only the requested keys and use the same account-local strong ID index.
  const retained=b.schemaVersion===2?ops.filter(o=>o.type==="media.upsert"&&o.baseRevision>0&&o.season!=null&&!o.externalIds[ns]).map(o=>o.mediaId):[];
  if(!values.length&&!retained.length)continue;
  const expr="json_extract(body,'$.externalIds."+ns+"')";
  const lookup=retained.length?"(SELECT value FROM json_each(?) UNION SELECT "+expr+" FROM library_entities WHERE user_id=? AND kind='media' AND key"+media+" AND deleted=0)":"json_each(?)";
  q("SELECT e.* FROM "+lookup+" j CROSS JOIN library_entities e INDEXED BY library_strong_"+ns+" WHERE e.user_id=? AND e.kind='media' AND e.deleted=0 AND "+expr+" IS NOT NULL AND "+expr+"=j.value",JSON.stringify(values),...(retained.length?[u,JSON.stringify(retained)]:[]),u);
 }
 if(ops.some(o=>o.type==="favorite.pin"))q(ents+"kind='favorite' AND deleted=0 AND json_extract(body,'$.pinnedRank') IS NOT NULL",u);
 if(s.history+ops.filter(o=>o.type==="history.update").length>200)q("SELECT * FROM library_entities INDEXED BY library_old_history WHERE user_id=? AND kind='history' AND deleted=0 ORDER BY at,key LIMIT 16",u);
 const activeLines=sourceLines(ops);
 if(activeLines.length)q(lineQuery,u,u,JSON.stringify(activeLines));
 const cm=ops[0];const wide=cm.type==="progress.clear"&&cm.scope==="media"||cm.type==="history.remove"&&cm.clearProgress;
 if(wide)q("SELECT COUNT(*) n FROM library_entities WHERE user_id=? AND media=? AND kind='progress' AND deleted=0",u,cm.mediaId);
 const answers=await c.env.DB.batch<Obj>(statements);const n=wide?Number(answers.pop()!.results[0].n):0;const usable=new Set(activeLines.length?answers.pop()!.results.map(r=>String(r.id)):[]);
 const entities=answers.flatMap(x=>x.results.map(unpack));
 if(b.schemaVersion===2){const linked=new Set(ops.filter(o=>o.sourceId&&(o.type.startsWith("progress.")||o.type==="history.update"||o.type==="source.map"||o.type==="source.split"||o.type==="source.review"&&o.action==="confirm")).map(o=>o.sourceId));
  const lines=[...new Set(entities.filter(r=>r.kind==="source"&&r.body&&linked.has(r.key)).map(r=>r.body!.lineId))];
  if(lines.length){const allowed=await sql(c.env,lineQuery,u,u,JSON.stringify(lines)).all<Obj>();for(const r of allowed.results)usable.add(r.id);
   for(const row of entities)if(row.kind==="source"&&row.body&&linked.has(row.key)&&!usable.has(row.body.lineId))reject(409,"conflict",{reason:"line_unavailable",opIndex:ops.findIndex(o=>o.sourceId===row.key),currentRevision:row.rev})}
 }
 if(merge&&entities.length>mergeCap)reject(409,"conflict",{opIndex:0,reason:"merge_too_large",kind:"media",currentRevision:s.revision});
 if(s.progress+ops.filter(o=>o.type.startsWith("progress.")&&o.type!=="progress.clear"&&!entities.some(r=>r.kind==="progress"&&!r.deleted&&r.natural===tuple(o.mediaId,o.editionId,o.episodeId))).length>5000){
  const done=await sql(c.env,`SELECT p.* FROM library_entities p INDEXED BY library_evict_done LEFT JOIN library_entities h ON h.user_id=p.user_id AND h.kind='history' AND h.key=p.media AND h.deleted=0 WHERE p.user_id=? AND p.kind='progress' AND p.deleted=0 AND json_extract(p.body,'$.completed')=1 AND (h.key IS NULL OR json_extract(h.body,'$.editionId')<>json_extract(p.body,'$.editionId') OR json_extract(h.body,'$.episodeId')<>json_extract(p.body,'$.episodeId')) ORDER BY p.at,p.key LIMIT 24`,u).all();
  const candidates=done.results.length>=16?done:await sql(c.env,`SELECT p.* FROM library_entities p LEFT JOIN library_entities h ON h.user_id=p.user_id AND h.key=p.media AND h.kind='history' AND h.deleted=0 LEFT JOIN library_entities f ON f.user_id=p.user_id AND f.key=p.media AND f.kind='favorite' AND f.deleted=0 WHERE p.user_id=? AND p.kind='progress' AND p.deleted=0 AND (h.key IS NULL OR json_extract(h.body,'$.editionId')<>json_extract(p.body,'$.editionId') OR json_extract(h.body,'$.episodeId')<>json_extract(p.body,'$.episodeId')) AND (json_extract(p.body,'$.completed')=1 OR (h.key IS NULL AND f.key IS NULL AND p.at<=?)) ORDER BY json_extract(p.body,'$.completed') DESC,p.at,p.key LIMIT 24`,u,now()-86400000).all();
  const extra=candidates.results.map(unpack);entities.push(...extra);
  const owners=JSON.stringify([...new Set(extra.map(r=>r.media))]);entities.push(...(await sql(c.env,ents+"kind IN ('favorite','history') AND key"+media,u,owners).all()).results.map(unpack))
 }
 const p=new Plan(s,entities,a.device_id!,now(),usable,n);p.run(b);return p
}
const UPSERT=`INSERT INTO library_entities(user_id,kind,key,media,natural,rev,at,deleted,body,writer,clear_rev,seen_seq) SELECT ?,json_extract(value,'$.kind'),json_extract(value,'$.key'),json_extract(value,'$.media'),json_extract(value,'$.natural'),json_extract(value,'$.rev'),json_extract(value,'$.at'),json_extract(value,'$.deleted'),json_extract(value,'$.body'),json_extract(value,'$.writer'),json_extract(value,'$.clear_rev'),coalesce(json_extract(value,'$.seen_seq'),0) FROM json_each(?) WHERE 1 ON CONFLICT(user_id,kind,key) DO UPDATE SET media=excluded.media,natural=excluded.natural,rev=excluded.rev,at=excluded.at,deleted=excluded.deleted,body=excluded.body,writer=excluded.writer,clear_rev=excluded.clear_rev,seen_seq=excluded.seen_seq`;
const receipt=(b:Obj,rev:number,aliases:any[],replayed:boolean)=>({batchId:b.batchId,deviceSeq:b.deviceSeq,appliedRevision:rev,replayed,mediaAliases:aliases});
async function commit(c:C,b:Obj,hash:string,p:Plan,seq:number){
 const a=actor(c),u=a.id,v=p.s,s=p.previous,qs:D1PreparedStatement[]=[],q=(s:string,...args:any[])=>qs.push(sql(c.env,s,...args));
 if(s.schema_version!==undefined||await ready(c))q("INSERT INTO library_assert SELECT COALESCE((SELECT schema_version FROM library_state WHERE user_id=?),1)=?",u,s.schema_version??1);
 if(b.schemaVersion===2)q("INSERT OR IGNORE INTO library_state(user_id) VALUES(?)",u);
 q("INSERT INTO library_assert SELECT "+live+" AND COALESCE((SELECT revision FROM library_state WHERE user_id=?),0)=? AND COALESCE((SELECT min_revision FROM library_state WHERE user_id=?),0)=? AND COALESCE((SELECT seq FROM library_devices WHERE user_id=? AND device_id=?),0)=?",...authArgs(c),u,s.revision,u,s.min_revision,u,a.device_id,seq);
 const lines=[...p.lines];if(lines.length)q("INSERT INTO library_assert SELECT (SELECT count(*) FROM ("+lineQuery+"))=?",u,u,JSON.stringify(lines),lines.length);
 for(const clear of p.clears){const where="user_id=? AND kind=? AND deleted=0"+(clear.media?" AND media=?":"");const args=[u,clear.kind,...(clear.media?[clear.media]:[])];
  q("UPDATE library_entities SET body=NULL,writer=NULL,deleted=1,rev=?,at=? WHERE "+where,p.rev,p.now,...args);
 }
 if(p.sequenceOnly.size)q("WITH changes(k,n) AS (SELECT json_extract(value,'$[0]'),json_extract(value,'$[1]') FROM json_each(?)) UPDATE library_entities SET seen_seq=(SELECT n FROM changes WHERE k=key) WHERE user_id=? AND kind='progress' AND key IN(SELECT k FROM changes)",JSON.stringify([...p.sequenceOnly]),u);
 const dirty:Row[]=[];
 // Preserve the media and natural-key indexes on playback, including an episode transition.
 // Keep clears, merges and tombstones on the ordered upsert path.
 const playback=b.operations.every((o:Obj)=>["history.update","progress.update","progress.complete","progress.restart"].includes(o.type));
 for(const r of p.changed.values()){
  const prior=p.originals.get(p.id(r));
  if(playback && (r.kind==="history"||r.kind==="progress") && prior && !prior.deleted && !r.deleted &&
     prior.media===r.media && prior.natural===r.natural && prior.clear_rev===r.clear_rev){
   q("UPDATE library_entities SET body=?,rev=?,at=?,writer=?,seen_seq=? WHERE user_id=? AND kind=? AND key=?",
     JSON.stringify(r.body),r.rev,r.at,r.writer,r.seen_seq??0,u,r.kind,r.key);
  }else dirty.push(r);
 }
 const tomb=dirty.filter(r=>r.deleted),other=dirty.filter(r=>!r.deleted);
 for(const list of [tomb,other])if(list.length)q(UPSERT,u,JSON.stringify(list));
 // Test the final references after both bulk clears and individual writes. A
 // retained favorite or another episode must not consume a maintenance slot.
 if(p.clears.length||p.orphans.size){
  const candidates=p.clears.length
   ?"SELECT DISTINCT media FROM library_entities INDEXED BY library_page WHERE user_id=? AND rev=? AND deleted=1"
   :"SELECT value media FROM json_each(?)";
  q("INSERT OR IGNORE INTO library_orphans(user_id,media) SELECT ?,c.media FROM ("+candidates+") c WHERE NOT EXISTS (SELECT 1 FROM library_entities e INDEXED BY library_by_media WHERE e.user_id=? AND e.media=c.media AND e.kind IN ('favorite','history','progress') AND e.deleted=0)",
    u,...(p.clears.length?[u,p.rev]:[JSON.stringify([...p.orphans])]),u);
 }
 if(v.revision!==s.revision)q("INSERT INTO library_state(user_id,revision,min_revision,favorites,pinned,history,progress,history_clear,progress_clear) VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(user_id) DO UPDATE SET revision=excluded.revision,favorites=excluded.favorites,pinned=excluded.pinned,history=excluded.history,progress=excluded.progress,history_clear=excluded.history_clear,progress_clear=excluded.progress_clear",u,v.revision,v.min_revision,v.favorites,v.pinned,v.history,v.progress,v.history_clear,v.progress_clear);
 if(b.schemaVersion===2){
  if((s.schema_version??1)===1)q("UPDATE library_state SET schema_version=2 WHERE user_id=?",u);
  q("INSERT INTO library_identity_assert SELECT identity_bytes<=? FROM library_state WHERE user_id=?",policy.identityBytes,u)
 }
 q("INSERT INTO library_devices(user_id,device_id,seq,last_batch_id,last_digest,last_applied_revision,minute,accepted) VALUES(?,?,?,?,?,?,?,1) ON CONFLICT(user_id,device_id) DO UPDATE SET seq=excluded.seq,last_batch_id=excluded.last_batch_id,last_digest=excluded.last_digest,last_applied_revision=excluded.last_applied_revision,accepted=CASE WHEN minute=excluded.minute THEN accepted+1 ELSE 1 END,minute=excluded.minute",u,a.device_id,b.deviceSeq,b.batchId,hash,v.revision,Math.floor(p.now/60000));
 q("INSERT INTO library_operations VALUES(?,?,?,?,?,?,?,?)",u,a.device_id,b.batchId,b.deviceSeq,hash,v.revision,JSON.stringify(p.aliases),p.now+7*86400000);
 await c.env.DB.batch(qs);
}
export async function apply(c:C,b:Obj){
 validate(b);if(requested(c,b.schemaVersion)!==b.schemaVersion)reject(400,"schema_mismatch");if(!b.operations.length)return null;const a=actor(c);
 const hash=await digest(stable({schemaVersion:b.schemaVersion,cursor:b.cursor,batchId:b.batchId,deviceSeq:b.deviceSeq,operations:b.operations}));
 const checkpoint=async()=>{
  const [state,dev,rec]=await c.env.DB.batch<Obj>([st(c),summary(c),sql(c.env,"SELECT * FROM library_operations WHERE user_id=? AND device_id=? AND batch_id=? AND expires>?",a.id,a.device_id,b.batchId,now())]);
  if(!dev.results[0].live)reject(401,"unauthenticated");
  const s=(state.results[0]??empty) as State,seq=Number(dev.results[0].seq),r=rec.results[0];
  await gate(c,s,b.schemaVersion,true);
  if(r){if(r.digest!==hash||r.seq!==b.deviceSeq)reject(409,"batch_reused");return {s,seq,replay:receipt(b,Number(r.revision),JSON.parse(String(r.aliases)),true)}}
  if(Number(dev.results[0].accepted)>=120){c.header("Retry-After",String(60-Math.floor(now()/1000)%60));reject(429,"rate_limited")}
  if(b.deviceSeq<=seq)reject(409,"sequence_replayed",{deviceSeq:seq});if(b.deviceSeq!==seq+1)reject(409,"sequence_gap",{deviceSeq:seq});
  if(b.cursor<s.min_revision)reject(409,"snapshot_required");if(b.cursor>s.revision)reject(409,"cursor_ahead");
  return {s,seq,replay:null}
 };
 for(let attempt=0;attempt<2;attempt++){
  const {s,seq,replay}=await checkpoint();
  if(replay)return replay;
  let p:Plan;
  try{p=await plan(c,b,s)}catch(e){
   // A duplicate may commit between the receipt read and the entity reads. Its own
   // changes can now fail planning before the transactional guard ever runs.
   if(e instanceof LibraryFault&&e.status===409){
    const current=await checkpoint();
    if(current.replay)return current.replay;
   }
   throw e
  }
  if(b.schemaVersion===2&&(s.schema_version??1)===1)p.s.revision=p.rev;
  try{await commit(c,b,hash,p,seq);return receipt(b,p.s.revision,p.aliases,false)}catch(e){
   const msg=String(e)+String((e as any)?.cause);
   if(msg.includes("identity_byte_quota"))reject(409,"quota_exceeded",{resource:"identityBytes",limit:policy.identityBytes});
   if(!/library_guard|UNIQUE constraint/.test(msg))throw e;
   if(attempt){
    const current=await checkpoint();
    if(current.replay)return current.replay;
    reject(409,"conflict",{reason:"concurrent_write"})
   }
  }
 }
 return null;
}
type Page={u:string,d:string,s:number,m:"delta"|"snapshot",c:number,h:number,r:number,k:string,id:string,exp:number};
const enc=new TextEncoder(),to64=(b:Uint8Array)=>btoa(String.fromCharCode(...b)).replace(/=/g,"").replace(/\+/g,"-").replace(/\//g,"_"),from64=(s:string)=>Uint8Array.from(atob(s.replace(/-/g,"+").replace(/_/g,"/")),x=>x.charCodeAt(0));
const pageKey=(e:Environ)=>crypto.subtle.importKey("raw",enc.encode(e.LIBRARY_PAGE_SECRET!),{name:"HMAC",hash:"SHA-256"},false,["sign","verify"]);
async function seal(e:Environ,p:Page){const data=enc.encode(JSON.stringify(p));return to64(data)+"."+to64(new Uint8Array(await crypto.subtle.sign("HMAC",await pageKey(e),data)))}
async function open(c:C,s:string,m:string,cursor:number,ver:number){let p:Page;try{
 if(s.length>2048||!/^[-_a-zA-Z0-9]+\.[-_a-zA-Z0-9]+$/.test(s))throw 0;
 const [x,y]=s.split("."),data=from64(x);if(!await crypto.subtle.verify("HMAC",await pageKey(c.env),from64(y),data))throw 0;
 p=JSON.parse(new TextDecoder().decode(data));if(p.s!==ver||p.u!==actor(c).id||p.d!==actor(c).device_id||p.m!==m||p.c!==cursor)throw 0;
 }catch{reject(400,"invalid_page")}if(p.exp<=now())reject(409,"page_expired");return p}
export async function page(c:C,m:"delta"|"snapshot",cursor:number,limit:number,token:string|undefined,rc:Obj|null,ver=requested(c)){
 const u=actor(c).id,p=token?await open(c,token,m,cursor,ver):undefined;
 const range=p?"(rev,kind,key)>(?,?,?) AND rev<=?":"rev>? AND rev<=COALESCE((SELECT revision FROM library_state WHERE user_id=?),0)";
 const [s,auth,ret]=await c.env.DB.batch<Obj>([st(c),summary(c),sql(c.env,"SELECT kind,key,rev,deleted,body FROM library_entities WHERE user_id=? AND "+range+(m==="snapshot"?" AND deleted=0":"")+" ORDER BY rev,kind,key LIMIT ?",u,...(p?[p.r,p.k,p.id,p.h]:[cursor,u]),limit+1)]);
 if(!auth.results[0].live)reject(401,"unauthenticated");
 const v=(s.results[0]??empty) as State,h=p?.h??v.revision;await gate(c,v,ver);
 if((m==="delta"?cursor:h)<v.min_revision)reject(409,"snapshot_required",rc?{receipt:rc}:{});
 if(cursor>v.revision)reject(409,"cursor_ahead");
 const items:any[]=[];let bytes=0;
 for(const row of ret.results.slice(0,limit)){const item={kind:row.kind,key:row.key,revision:row.rev,deleted:!!row.deleted,value:row.body?JSON.parse(String(row.body)):null};bytes+=enc.encode(JSON.stringify(item)).length;if(bytes>250000&&items.length)break;items.push(item)}
 const last=items.at(-1),more=ret.results.length>items.length;
 const nextPage=more?await seal(c.env,{u,d:actor(c).device_id!,s:ver,m,c:cursor,h,r:last.revision,k:last.kind,id:last.key,exp:p?.exp??now()+1800000}):null;
 return {schemaVersion:ver,revision:h,nextCursor:more?null:h,hasMore:more,nextPage,receipt:rc,changes:items}
}
