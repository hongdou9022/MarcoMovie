import type {Plan} from "./plan";
import {Obj,Row,stable,reject} from "./model";
import {whole,identity,natural,overlaps,mapping,size,acceptsEpisode,originFor} from "./identity";
export function owner(p:Plan,m:string,ed:string,rev?:number){
 const r=p.by("media",m);if(!r?.body)p.no("media_missing",r);if(rev!==undefined&&r!.rev!==rev&&!(p.created.has(m)&&rev===0))p.no("source_stale",r);
 if(ed!=="main"&&!r!.body!.profile?.editions?.some((e:Obj)=>e.editionId===ed))p.no("edition_unknown",r,true);
}
function room(p:Plan,b:Obj,s:Obj,skip?:string){
 const others=p.active("source").filter(r=>r.key!==skip&&["lineId","vodId","editionId"].every(k=>r.body![k]===b[k]));
 const r=others.find(r=>overlaps(s,r.body!.scope??whole));if(r)p.no("scope_overlap",r,true);if(others.length>=32)p.quota("sourceRanges",32,others.length)
}
function store(p:Plan,id:string,m:string,b:Obj){
 const {sourceId,mediaId,lineId,vodId,editionId,matchType,...extra}=b;
 if(size(extra)>2048)p.quota("sourceExtraBytes",2048,size(extra));p.put("source",id,m,natural(lineId,vodId,editionId,b.scope),b);
}
function clearHistory(p:Plan,r:Row){const h=p.by("history",r.media);if(h?.body?.sourceId===r.key)p.put("history",h.key,h.media,h.natural,{...h.body,lineId:null,sourceId:null,sourceRevision:null},h.writer,h.clear_rev)}
export function changeSource(p:Plan,o:Obj,obs:number,refs:Map<number,Row>){
 if(o.type==="source.bind"){
  owner(p,o.mediaId,o.editionId,o.mediaRevision);
  const n=natural(o.lineId,o.vodId,o.editionId,o.scope),r=p.natural("source",n);
  if(p.boundTargets.has(n))reject(400,"invalid_request",{opIndex:p.i,reason:"duplicate_target"});p.boundTargets.add(n);
  if(!p.lines.has(o.lineId))p.no("line_unavailable",r);
  if(r?.body&&r.media!==o.mediaId)p.no("source_bound",r,true);if(r?.body?.status==="disputed")p.no("source_disputed",r);
  if(r?.deleted&&r.rev!==o.baseRevision)p.no("deleted",r);p.baseline(o,r,obs,true);room(p,o,o.scope,r?.key);
  if(r?.body&&stable(r.body.mapping??identity)!==stable(o.mapping))p.no("mapping_conflict",r);
  const id=r?.key??crypto.randomUUID();store(p,id,o.mediaId,{sourceId:id,mediaId:o.mediaId,lineId:o.lineId,vodId:o.vodId,editionId:o.editionId,matchType:r?.body?.matchType==="confirmed"?"confirmed":o.matchType,scope:o.scope,mapping:o.mapping,evidence:o.evidence,ruleVersion:o.ruleVersion,status:"active"});refs.set(p.i,p.by("source",id)!);return
 }
 const found=p.by("source",o.sourceId);if(!found?.body||found.media!==o.mediaId)p.no("source_stale",found);
 const r=found!,b=r.body!;p.baseline(o,r,obs);owner(p,r.media,b.editionId,o.mediaRevision);
 if(o.type==="source.unbind"){if(p.boundTargets.has(r.natural))reject(400,"invalid_operation",{opIndex:p.i});p.boundTargets.add(r.natural);clearHistory(p,r);p.drop(r);return}
 if(o.type==="source.review"){
  if(o.action==="confirm"&&(o.reasonCode!=="manual_confirm"||["id_conflict","cut_conflict","scope_conflict","reused_id"].includes(b.reasonCode)))p.no("identity_conflict",r,true);
  store(p,r.key,r.media,{...b,scope:b.scope??whole,mapping:b.mapping??identity,ruleVersion:b.ruleVersion??1,evidence:b.evidence??["manual"],status:o.action==="dispute"?"disputed":"active",reasonCode:o.reasonCode,matchType:o.action==="confirm"?"confirmed":b.matchType});return
 }
 if(b.status==="disputed")p.no("source_disputed",r);
 if(o.type==="source.map"){
  const s=b.scope??whole;if(!mapping(o.mapping,s))reject(400,"invalid_operation",{opIndex:p.i});
  if(stable(o.mapping)!==stable(b.mapping??identity)&&p.active("progress",r.media).some(x=>x.body?.sourceId===r.key&&originFor({...b,mapping:o.mapping},x.body.episodeId)!==originFor(b,x.body.episodeId)))p.no("mapping_conflict",r);
  store(p,r.key,r.media,{...b,scope:s,mapping:o.mapping,ruleVersion:o.ruleVersion,evidence:o.evidence,status:"active"});return
 }
 const parts:Obj[]=o.parts,prev=b.scope??whole;
 if(parts.filter(x=>x.mediaId===r.media).length!==1||parts.length===1&&prev.kind!=="whole")p.no("scope_overlap",r);
 if(parts.some(x=>x.scope.kind==="whole"||prev.kind!=="whole"&&(prev.kind!==x.scope.kind||prev.kind==="season"&&prev.season!==x.scope.season||prev.kind!=="season"&&(x.scope.from<prev.from||x.scope.to>prev.to))))p.no("scope_overlap",r);
 clearHistory(p,r);
 for(const x of [...parts].sort((a,c)=>Number(c.mediaId===r.media)-Number(a.mediaId===r.media))){
  owner(p,x.mediaId,b.editionId,x.mediaRevision);const keep=x.mediaId===r.media;room(p,b,x.scope,keep?r.key:undefined);
  const existing=p.natural("source",natural(b.lineId,b.vodId,b.editionId,x.scope));if(existing&&existing.key!==r.key)p.no("scope_overlap",existing);
  const id=keep?r.key:crypto.randomUUID();store(p,id,x.mediaId,{sourceId:id,mediaId:x.mediaId,lineId:b.lineId,vodId:b.vodId,editionId:b.editionId,scope:x.scope,mapping:x.mapping,evidence:x.evidence,ruleVersion:b.ruleVersion??1,status:"active",matchType:x.matchType});
 }
}
export function pointer(p:Plan,o:Obj,refs:Map<number,Row>,old:Row|undefined):Obj{
 owner(p,o.mediaId,o.editionId);
 const tmp=o.sourceOpIndex!==undefined?refs.get(o.sourceOpIndex)?.key:o.sourceId;const r=tmp?p.by("source",tmp):undefined;
 if(!r){const rel=p.active("source",o.mediaId).filter(x=>x.body!.editionId===o.editionId);
  if(o.sourceId||o.sourceOpIndex!==undefined||old?.body?.sourceId||rel.length>0||o.type==="history.update"&&o.lineId!==null)p.no("source_stale",old);return {}}
 if(!r.body||r.media!==o.mediaId||r.body.editionId!==o.editionId||o.sourceRevision!==undefined&&r.rev!==o.sourceRevision)p.no("source_stale",r);
 if(r.body!.status==="disputed")p.no("source_disputed",r);if(!p.lines.has(r.body!.lineId))p.no("line_unavailable",r);
 if(o.type==="history.update"&&o.lineId!==r.body!.lineId||!acceptsEpisode(r.body!,o.episodeId))p.no("mapping_conflict",r,true);
 return {sourceId:r.key,sourceRevision:r.rev}
}
