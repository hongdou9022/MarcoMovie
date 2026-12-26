import {Kind,Obj,Row,State,limits,stable,tuple,reject} from "./model";
import {changeSource,pointer} from "./identity-plan";
import {size} from "./identity";
type Clear={kind:"progress"|"history",media:string|null};
export class Plan{
 readonly changed=new Map<string,Row>();readonly originals=new Map<string,Row>();readonly rows=new Map<string,Row>();
 readonly sequenceOnly=new Map<string,number>(); readonly boundTargets=new Set<string>();
 readonly aliases:{from:string,to:string}[]=[];readonly clears:Clear[]=[];readonly orphans=new Set<string>();readonly created=new Set<string>();readonly touched=new Set<string>();
 readonly s:State;readonly rev:number; i=0; force=false;
 constructor(readonly previous:State,source:Row[],readonly device:string,readonly now:number,readonly lines:Set<string>,readonly mediaProgress:number){
  this.s={...previous};this.rev=previous.revision+1;for(const r of source){this.rows.set(this.id(r),r);this.originals.set(this.id(r),r);}
 }
 id(r:Row){return r.kind+":"+r.key} by(k:Kind,id:string){return this.rows.get(k+":"+id)}
 active(k:Kind,m?:string){return [...this.rows.values()].filter(r=>r.kind===k&&!r.deleted&&(m===undefined||r.media===m))}
 natural(k:Kind,key:string){return [...this.rows.values()].find(r=>r.kind===k&&r.natural===key)}
 no(reason:string,r?:Row,identity=false):never{return reject(409,identity?"identity_conflict":"conflict",{opIndex:this.i,reason,kind:r?.kind??"media",currentRevision:r?.rev??0,...(r?{current:r.body}:{} )})}
 quota(resource:string,limit:number,count:number):never{return reject(409,"quota_exceeded",{opIndex:this.i,resource,limit,count})}
 put(kind:Kind,key:string,media:string,natural:string,body:Obj|null,writer:string|null=null,clear_rev=0){
  const old=this.by(kind,key), r:Row={kind,key,media,natural,body,rev:this.rev,at:this.now,writer,clear_rev,deleted:+!body};
  if(stable(old?.body??null)===stable(body)&&(old?.clear_rev??0)===clear_rev&&old?.media===media&&old?.natural===natural&&old?.writer===writer)return;
  if(!old&&!body)return;
  const d=+!!body-+!!old?.body;
  if(kind==="favorite"){this.s.favorites+=d;this.s.pinned+=+(body?.pinnedRank!=null)-+(old?.body?.pinnedRank!=null)}
  if(kind==="progress"||kind==="history")this.s[kind]+=d;
  this.rows.set(this.id(r),r);this.changed.set(this.id(r),r);
  if(!body&&["progress","history","favorite"].includes(kind))this.orphans.add(media);
 }
 drop(r?:Row){if(r?.body)this.put(r.kind,r.key,r.media,r.natural,null,null,r.clear_rev)}
 baseline(o:Obj,r:Row|undefined,obs:number,creation=false){
  if(!r){if(o.baseRevision!==0)this.no("base_mismatch");return}
  if(r.deleted&&creation){if(o.baseRevision===r.rev||o.baseRevision===0&&obs>=r.rev)return;this.no("deleted",r)}
  if(o.baseRevision!==r.rev)this.no(r.deleted?"deleted":"base_mismatch",r);
 }
 clear(kind:Clear["kind"],m:string|null){this.clears.push({kind,media:m});this.force=true;
  if(kind==="history"){this.s.history=0;this.s.history_clear=this.rev}
  else if(!m){this.s.progress=0;this.s.progress_clear=this.rev}
  else {this.s.progress-=this.mediaProgress;const row=this.by("media",m);if(row?.body)this.put("media",m,m,m,row.body,null,this.rev)}
 }
 run(b:Obj){
  const v2=b.schemaVersion===2,refs=new Map<number,Row>();
  for(const [i,o] of b.operations.entries()){this.i=i;const obs=o.observedRevision??b.cursor;
   if(obs<this.s.min_revision)this.no("baseline_expired");
   const m=o.mediaId,t=o.type,media=this.by("media",m),alias=this.by("alias",m),fv=this.by("favorite",m),h=this.by("history",m);
   if(alias?.body)this.no("merged",alias,true);
   if(m&&t!=="media.upsert"&&!media?.body)this.no("media_missing",media);
   if(t==="media.upsert"){
    const value:Obj={mediaId:m,title:o.title.trim(),year:o.year,mediaType:o.mediaType,season:o.season,externalIds:o.externalIds};
    if(v2){const prev=media?.body??{};value.year=o.year??prev.year??null;value.season=o.season??prev.season??null;value.externalIds={...prev.externalIds,...o.externalIds};
     if(prev.profile||o.profile){value.profile={...prev.profile,...Object.fromEntries(Object.entries(o.profile??{}).filter(([k,v])=>v!==null))};
      if(prev.profile?.idProvenance||o.profile?.idProvenance)value.profile.idProvenance={...prev.profile?.idProvenance,...o.profile?.idProvenance};
      if(size(value.profile)>2048)this.quota("profileBytes",2048,size(value.profile));
      for(const before of prev.profile?.editions??[])if(!value.profile.editions?.some((e:Obj)=>e.editionId===before.editionId)&&[...this.rows.values()].some(r=>r.media===m&&r.body?.editionId===before.editionId))this.no("edition_in_use",media);
     }
     if(o.category||prev.category)value.category=o.category??prev.category;
     for(const k of Object.keys(o.externalIds))if(!prev.externalIds?.[k]&&!value.profile?.idProvenance?.[k])this.no("id_provenance_missing",media,true);
     if(value.profile?.idProvenance&&Object.keys(value.profile.idProvenance).some(k=>!value.externalIds[k]))this.no("id_provenance_missing",media,true);
     const extra={...(value.category?{category:value.category}:{}),...(value.profile?{profile:value.profile}:{})};if(size(extra)>2048)this.quota("profileBytes",2048,size(extra));
    }
    // A v2 edit can supply only the season or only an ID. Compare the final
    // identity, including the fields inherited from the previous record.
    const duplicate=this.active("media").find(r=>r.key!==m&&r.body!.mediaType===value.mediaType&&r.body!.season===value.season&&Object.entries(value.externalIds).some(([k,v])=>r.body!.externalIds[k]===v));
    if(duplicate)this.no("identity_already_bound",duplicate,true);
    if(media?.body&&stable(value)===stable(media.body))continue;
    this.baseline(o,media,obs,true);
    if(media?.body){const v=media.body;if(v.mediaType!==value.mediaType||["year","season"].some(k=>v[k]!=null&&v[k]!==value[k])||Object.entries(v.externalIds).some(([k,x])=>value.externalIds[k]!==x))this.no("incompatible_identity",media,true)}
    else this.created.add(m);
    this.put("media",m,m,m,value,null,media?.clear_rev??0);continue;
   }
   if(t==="media.merge"){this.merge(o,obs);continue}
   if(v2&&t.startsWith("source.")){changeSource(this,o,obs,refs);continue}
   if(t==="source.bind"){
    const nat=tuple(o.lineId,o.vodId,o.editionId),r=this.natural("source",nat);
    if(this.boundTargets.has(nat))reject(400,"invalid_request",{opIndex:this.i,reason:"duplicate_target"});this.boundTargets.add(nat);
    if(r?.body&&r.media!==m)this.no("source_bound",r,true);
    if(r?.body&&r.body.matchType===o.matchType)continue;
    this.baseline(o,r,obs,true);
    if(!this.lines.has(o.lineId))this.no("line_unavailable",r);
    const sourceId=r?.key??crypto.randomUUID();this.put("source",sourceId,m,nat,{sourceId,mediaId:m,lineId:o.lineId,vodId:o.vodId,editionId:o.editionId,matchType:o.matchType});continue
   }
   if(t==="source.unbind"){const r=this.by("source",o.sourceId);if(r){if(this.boundTargets.has(r.natural))reject(400,"invalid_request",{opIndex:this.i,reason:"duplicate_target"});this.boundTargets.add(r.natural)}if(r&&r.media!==m)this.no("source_mismatch");if(r?.deleted)continue;this.baseline(o,r,obs);this.drop(r);continue}
   if(t==="favorite.add"){if(fv?.body)continue;this.baseline(o,fv,obs,true);this.put("favorite",m,m,m,{mediaId:m,addedAt:this.now,pinnedRank:null});continue}
   if(t==="favorite.remove"){if(fv?.deleted)continue;this.baseline(o,fv,obs);this.drop(fv);continue}
   if(t==="favorite.pin"){if(!fv?.body)this.no("missing",fv);if(fv.body.pinnedRank===o.pinnedRank)continue;
    this.baseline(o,fv,obs);if(o.pinnedRank!==null&&this.active("favorite").some(r=>r.key!==m&&r.body!.pinnedRank===o.pinnedRank))this.no("rank_taken",fv);
    this.put("favorite",m,m,m,{...fv.body,pinnedRank:o.pinnedRank});continue}
   if(t==="history.update"){
    const ptr=v2?pointer(this,o,refs,h):{};
    if(obs<this.s.history_clear)this.no("cleared",h);
    this.baseline(o,h,obs,true);if(o.lineId!==null&&!this.active("source",m).some(r=>r.body?.lineId===o.lineId&&r.body?.editionId===o.editionId))this.no("unbound_line",h);
    this.put("history",m,m,m,{mediaId:m,editionId:o.editionId,episodeId:o.episodeId,lineId:o.lineId,watchedAt:this.now,hidden:false,...ptr});this.touched.add("history:"+m);continue
   }
   if(t==="history.hide"){if(!h?.body)this.no("missing",h);if(h.body.hidden)continue;this.baseline(o,h,obs);this.put("history",m,m,m,{...h.body,hidden:true});continue}
   if(t==="history.remove"){if(!h?.deleted){this.baseline(o,h,obs);this.drop(h)}if(o.clearProgress){if(obs!==this.previous.revision)this.no("scope_changed");this.clear("progress",m)}continue}
   if(t==="history.clear"){if(o.baseRevision!==this.previous.revision)this.no("scope_changed");this.clear("history",null);if(o.clearProgress)this.clear("progress",null);continue}
   if(t==="progress.clear"&&o.scope!=="episode"){if(o.baseRevision!==this.previous.revision)this.no("scope_changed");this.clear("progress",m??null);continue}
   const nat=tuple(m,o.editionId,o.episodeId),r=this.natural("progress",nat);
   if(t==="progress.clear"){if(r?.body){this.baseline(o,r,obs);this.drop(r)}else if(!r){this.baseline(o,r,obs);this.force=true;this.put("media",m,m,m,media!.body,null,this.rev)}continue}
   if(obs<Math.max(media?.clear_rev??0,this.s.progress_clear))this.no("cleared",r);
   const ptr=v2?pointer(this,o,refs,r):{};this.play(o,r,nat,obs,ptr);this.touched.add("progress:"+(this.natural("progress",nat)?.key??""));
  }
  for(const m of this.created)if(!["favorite","history","progress"].some(k=>this.active(k as Kind,m).length))this.no("unreferenced_media",this.by("media",m));
  if(this.s.favorites>limits.favorites)this.quota("favorites",500,this.previous.favorites);
  if(this.s.pinned>10)this.quota("pinnedFavorites",10,this.previous.pinned);
  for(const r of this.changed.values())if(r.kind==="source"&&this.active("source",r.media).length>5)this.quota("sourcesPerMedia",5,[...this.originals.values()].filter(x=>x.media===r.media&&x.kind==="source"&&!x.deleted).length);
  const oldest=(a:Row,b:Row)=>a.at-b.at||(a.key<b.key?-1:a.key>b.key?1:0);
  while(this.s.history>200){const candidate=this.active("history").filter(x=>!this.touched.has(this.id(x))).sort(oldest)[0];if(!candidate)this.quota("history",200,this.previous.history);this.drop(candidate)}
  while(this.s.progress>5000){
   const eligible=this.active("progress").filter(r=>{const v=r.body!,h=this.by("history",r.media)?.body;
    return !this.touched.has(this.id(r))&&!(h&&h.editionId===v.editionId&&h.episodeId===v.episodeId)&&Boolean(v.completed||(!this.by("favorite",r.media)?.body&&!h&&this.now-r.at>=86400000))});
   eligible.sort((a,b)=>+!!b.body?.completed-+!!a.body?.completed||oldest(a,b));
   if(!eligible.length)this.quota("progress",5000,this.previous.progress);this.drop(eligible[0])
  }
  if(this.changed.size||this.force)this.s.revision=this.rev;
 }
 play(o:Obj,r:Row|undefined,nat:string,obs:number,ptr:Obj){
  const v=r?.body,mode=o.type==="progress.update"?o.intent:o.type.slice(9),swap=mode==="takeover"||mode==="restart";
  if(o.durationMs==null&&v?.durationMs!=null&&o.positionMs>v.durationMs)this.no("duration_mismatch",r,true);
  if(v&&o.durationMs!=null&&v.durationMs!=null&&Math.abs(v.durationMs-o.durationMs)>Math.max(120000,Math.min(v.durationMs,o.durationMs)*.05))this.no("duration_mismatch",r,true);
  if(!v){this.baseline(o,r,obs,true);if(!["tick","complete"].includes(mode))this.no("initial_intent",r)}
  else if(swap){
   this.baseline(o,r,obs);if(o.playSessionId===v.playSessionId||o.sessionSeq!==1)this.no("stale_session",r);
   if(mode==="takeover"&&o.positionMs!==v.positionMs)this.no("takeover_position",r);
   if(mode==="restart"&&o.positionMs!==0)this.no("restart_position",r);
  }else {
   if(o.playSessionId!==v.playSessionId||r!.writer!==this.device||o.sessionSeq<=Math.max(v.sessionSeq,r?.seen_seq??0))this.no("stale_session",r);
   if(mode==="tick"){if(o.baseRevision<v.intentRevision||o.baseRevision>r!.rev)this.no("intent_changed",r);
    if(o.positionMs<v.positionMs)this.no("position_regressed",r);if(v.completed)this.no("completed",r);
    if(o.positionMs===v.positionMs&&(!ptr.sourceId||ptr.sourceId===v.sourceId&&ptr.sourceRevision===v.sourceRevision)&&(o.durationMs==null||o.durationMs===v.durationMs)){this.sequenceOnly.set(r!.key,o.sessionSeq);return}
   }else{this.baseline(o,r,obs);if(v.completed&&mode!=="complete")this.no("completed",r)}
  }
  const progressId=r?.key??crypto.randomUUID();this.put("progress",progressId,o.mediaId,nat,{progressId,mediaId:o.mediaId,editionId:o.editionId,episodeId:o.episodeId,positionMs:o.positionMs,durationMs:o.durationMs??v?.durationMs??null,completed:mode==="complete"||mode==="takeover"&&Boolean(v?.completed),playSessionId:o.playSessionId,sessionSeq:o.sessionSeq,intentRevision:!v||mode!=="tick"?this.rev:v.intentRevision,...ptr},this.device)
 }
 merge(o:Obj,obs:number){
  const a=o.mediaId,b=o.targetMediaId,A=this.by("media",a)!,B=this.by("media",b);
  if(!B?.body||this.by("alias",b)?.body)this.no("invalid_target",B,true);
  this.baseline(o,A,obs);if(o.targetRevision!==B.rev)this.no("base_mismatch",B);
  const relevant=[...this.rows.values()].filter(r=>r.media===a||r.media===b);
  if(relevant.length>120)this.no("merge_too_large",A);
  if(relevant.some(r=>r.rev>obs||r.clear_rev>obs)||Math.max(this.s.history_clear,this.s.progress_clear)>obs)this.no("scope_changed",A);
  const x=A.body!,y=B.body!,ids={...x.externalIds,...y.externalIds};
  if(x.mediaType!==y.mediaType||["year","season"].some(k=>x[k]!=null&&y[k]!=null&&x[k]!==y[k])||Object.keys(x.externalIds).some(k=>y.externalIds[k]&&y.externalIds[k]!==x.externalIds[k]))this.no("incompatible_identity",A,true);
  this.put("media",b,b,b,{...y,year:y.year??x.year,season:y.season??x.season,externalIds:ids},null,Math.max(A.clear_rev,B.clear_rev));
  for(const r of this.active("source",a))this.put("source",r.key,b,r.natural,{...r.body,mediaId:b});
  for(const r of this.active("progress",a)){
   const v=r.body!,nat=tuple(b,v.editionId,v.episodeId),d=this.natural("progress",nat);
   if(d?.body){if(d.body.positionMs!==v.positionMs||d.body.completed!==v.completed||(v.durationMs!=null&&d.body.durationMs!=null&&d.body.durationMs!==v.durationMs))this.no("progress_mismatch",d,true);this.drop(r)}
   else{if(d)this.put("progress",d.key,b,"retired:"+d.key,null);this.put("progress",r.key,b,nat,{...v,mediaId:b},r.writer);const moved=this.by("progress",r.key);if(moved)moved.seen_seq=r.seen_seq??0}
  }
  for(const kind of ["favorite","history"] as const){const old=this.by(kind,a),tar=this.by(kind,b);
   if(old?.body){const v=old.body,w=tar?.body;this.drop(old);const merged=kind==="favorite"?{mediaId:b,addedAt:Math.min(v.addedAt,w?.addedAt??v.addedAt),pinnedRank:w?.pinnedRank??v.pinnedRank??null}:{...(w&&w.watchedAt>=v.watchedAt?w:v),mediaId:b};this.put(kind,b,b,b,merged)}
  }
  this.drop(A);this.put("alias",a,b,a,{from:a,to:b});for(const r of this.active("alias",a))this.put("alias",r.key,b,r.key,{from:r.key,to:b});
  this.aliases.push({from:a,to:b});
 }
}
