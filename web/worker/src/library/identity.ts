/** Schema 2 policy. Pure validation; no metadata lookups or guessing ranges. */
import {keys, int, object, uuid, tuple, stable, type Obj} from "./model";
export const policy={mappingVersion:1,profileBytes:2048,sourceExtraBytes:2048,identityBytes:8*1024*1024,maxRanges:32,maxSegments:8,maxExceptions:16};
export const size=(v:unknown)=>new TextEncoder().encode(JSON.stringify(v)).length;
export const slug=(s:any)=>typeof s==="string"&&/^[A-Za-z0-9._-]{1,64}$/.test(s);
const simple=(v:any,n=96)=>typeof v==="string"&&v.length>0&&v.trim()===v&&size(v)<=n&&!/[\x00-\x1f\x7f\\/?#&=@|]/.test(v);
const list=(v:any,cap:number,fn:(s:any)=>boolean)=>Array.isArray(v)&&v.length<=cap&&v.every(fn)&&new Set(v.map(stable)).size===v.length;
export const evidenceValues=["verified_catalog","unique_episode","same_cut","manual","typed_external_id","confirmed_mapping","episode_titles","verified_credits","same_timeline","natural_completion","observed_playback"] as const;
export const evidence=(v:any)=>Array.isArray(v)&&v.length>0&&list(v,8,x=>(evidenceValues as readonly string[]).includes(x));
const editions=["main","cut","part","collection","special","theatrical","extended","director","other"] as const;
export function profile(p:any){return keys(p,[],["normalizedTitle","aliases","directors","cast","region","episodeCount","finished","idProvenance","editions"])&&size(p)<=2048&&Object.entries(p).every(([k,v]:[string,any])=>{
 if(v===null)return true;
 if(["aliases","directors","cast"].includes(k))return list(v,k==="directors"?2:5,x=>simple(x,200));
 if(k==="editions")return list(v,8,x=>keys(x,["editionId","kind","label"])&&slug(x.editionId)&&(editions as readonly string[]).includes(x.kind)&&simple(x.label,96))&&new Set(v.map((x:Obj)=>x.editionId)).size===v.length;
 if(k==="idProvenance")return keys(v,[],["douban","tmdb","imdb"])&&Object.values(v).every(x=>keys(x,["type","method"])&&["movie","series"].includes((x as Obj).type)&&["origin","manual","cross_verified"].includes((x as Obj).method));
 if(k==="episodeCount")return int(v,1,100000);if(k==="finished")return typeof v==="boolean";return simple(v,256);
})}
const ymd=(v:any)=>{if(typeof v!=="string"||!/^\d{8}$/.test(v))return false;const s=v.slice(0,4)+"-"+v.slice(4,6)+"-"+v.slice(6);const t=Date.parse(s+"T00:00:00Z");return Number.isFinite(t)&&new Date(t).toISOString().slice(0,10)===s};
export const whole={kind:"whole"};
export function scope(v:any){if(!object(v))return false;if(v.kind==="whole")return keys(v,["kind"]);if(v.kind==="season")return keys(v,["kind","season"])&&int(v.season,1,999);
 return keys(v,["kind","from","to"])&&v.from<=v.to&&(v.kind==="absolute"&&int(v.from,1,1000000)&&int(v.to,1,1000000)||v.kind==="date"&&ymd(v.from)&&ymd(v.to))}
export const scopeKey=(s:Obj)=>s.kind==="whole"?"whole":s.kind==="season"?"season:"+s.season:s.kind+":"+s.from+":"+s.to;
export const natural=(l:string,v:string,e:string,s:Obj=whole)=>s.kind==="whole"?tuple(l,v,e):tuple(l,v,e,scopeKey(s));
export const overlaps=(a:Obj,b:Obj)=>a.kind==="whole"||b.kind==="whole"||a.kind!==b.kind||(a.kind==="season"?a.season===b.season:a.from<=b.to&&b.from<=a.to);
export const identity={formatVersion:1,mode:"identity",segments:[],exceptions:[]};
const enumModes=["identity","linear","date","range","special","explicit"];
export function mapping(m:any,s:Obj){
 if(!keys(m,["formatVersion","mode","segments","exceptions"])||m.formatVersion!==1||!enumModes.includes(m.mode)||!Array.isArray(m.segments)||m.segments.length>8||!Array.isArray(m.exceptions)||m.exceptions.length>16)return false;
 const seg:Obj[]=m.segments;
 if(seg.length&&m.mode!=="linear")return false;
 if(m.mode==="linear"&&!seg.length)return false;
 const target=(x:Obj)=>x.first+x.to-x.from;
 for(const [i,x] of seg.entries()){
  if(!keys(x,["from","to","season","first"])||![x.from,x.to,x.first].every(n=>int(n,1,1000000))||!int(x.season,1,999)||x.from>x.to||target(x)>1000000)return false;
  if(s.kind==="absolute"&&(x.from<s.from||x.to>s.to)||s.kind==="season"&&s.season!==x.season||s.kind==="date")return false;
  if(seg.slice(0,i).some(y=>y.from<=x.to&&x.from<=y.to||x.season===y.season&&y.first<=target(x)&&x.first<=target(y)))return false;
 }
 const sources=new Set<string>(),targets=new Set<string>();for(const e of m.exceptions){if(!keys(e,["from","to"])||!slug(e.from)||!slug(e.to)||sources.has(e.from)||targets.has(e.to))return false;
  if(s.kind==="absolute"&&(!/^\d+$/.test(e.from)||Number(e.from)<s.from||Number(e.from)>s.to))return false;
  if(s.kind==="date"&&(!ymd(e.from.slice(0,8))||e.from.slice(0,8)<s.from||e.from.slice(0,8)>s.to))return false;
  if(s.kind==="season"&&!new RegExp("^s0*"+s.season+"(?:[-._]|e)","i").test(e.from))return false;
  const n=Number(e.from),mapped=/^s(\d+)-e(\d+)$/i.exec(e.to);
  if(seg.some(x=>(Number.isInteger(n)&&n>=x.from&&n<=x.to)||(mapped&&Number(mapped[1])===x.season&&Number(mapped[2])>=x.first&&Number(mapped[2])<=target(x))))return false;
  sources.add(e.from);targets.add(e.to);
 }
 return ![...sources].some(x=>targets.has(x));
}
export function acceptsEpisode(b:Obj,id:string){
 const m=b.mapping??identity,s=b.scope??whole;if(m.exceptions.some((x:Obj)=>x.to===id))return true;
 if(m.mode==="linear"){const n=/^s(\d+)-e(\d+)$/.exec(id);return !!n&&m.segments.some((x:Obj)=>x.season===Number(n[1])&&x.first<=Number(n[2])&&Number(n[2])<=x.first+x.to-x.from)}
 if(m.mode==="explicit")return false;
 if(s.kind==="season"){const n=/^s(\d+)(?:e|-e)(\d+)$/.exec(id);return !!n&&Number(n[1])===s.season}
 if(s.kind==="date"){const d=/^d(\d{8})(?:-(?:a|b|full|extra|pure))?$/.exec(id);return !!d&&ymd(d[1])&&d[1]>=s.from&&d[1]<=s.to}
 if(s.kind==="absolute"){const n=/^(?:e|ep-)?(\d+)$/.exec(id);return !!n&&Number(n[1])>=s.from&&Number(n[1])<=s.to}
 return true;
}
// Resolve an existing canonical target back to its unique upstream coordinate before changing a mapping.
export function originFor(b:Obj,id:string):string|null{
 if(!acceptsEpisode(b,id))return null;const m=b.mapping??identity,e=m.exceptions.find((x:Obj)=>x.to===id);
 if(e)return e.from;if(m.mode==="linear"){const n=/^s(\d+)-e(\d+)$/.exec(id)!;const x=m.segments.find((v:Obj)=>v.season===Number(n[1])&&v.first<=Number(n[2])&&Number(n[2])<=v.first+v.to-v.from);return x?String(x.from+Number(n[2])-x.first):null}
 return id
}
export const options:Record<string,string[]>={
 "media.upsert":["profile","category"],"source.bind":["scope","mapping","evidence","ruleVersion","mediaRevision"],"history.update":["sourceId","sourceRevision","sourceOpIndex"],
 "progress.update":["sourceId","sourceRevision","sourceOpIndex"],"progress.restart":["sourceId","sourceRevision","sourceOpIndex"],"progress.complete":["sourceId","sourceRevision","sourceOpIndex"]
};
export const operations:Record<string,string>={"source.map":"mediaId sourceId mediaRevision mapping ruleVersion evidence","source.review":"mediaId sourceId action reasonCode","source.split":"mediaId sourceId parts"};
export function valid(o:Obj,i:number,b:Obj){
 if(o.type==="media.merge"||("profile" in o&&!profile(o.profile))||("category" in o&&!["movie","series","anime","short","variety","other","documentary"].includes(o.category)))return false;
 if(o.mediaRevision!==undefined&&!int(o.mediaRevision,0,b.cursor)||"ruleVersion" in o&&!int(o.ruleVersion,1,65535))return false;
 if(o.type==="source.review")return ["confirm","dispute"].includes(o.action)&&["manual_confirm","wrong_binding","id_conflict","scope_conflict","mapping_conflict","cut_conflict","reused_id"].includes(o.reasonCode);
 if(o.type==="source.split")return b.operations.length===1&&Array.isArray(o.parts)&&o.parts.length>=1&&o.parts.length<=5&&o.parts.every((p:any)=>keys(p,["mediaId","mediaRevision","scope","mapping","matchType","evidence"])&&uuid(p.mediaId)&&int(p.mediaRevision,0,b.cursor)&&scope(p.scope)&&mapping(p.mapping,p.scope)&&["confirmed","verified"].includes(p.matchType)&&evidence(p.evidence));
 if(o.type==="source.bind"&&o.matchType==="verified"&&(!Array.isArray(o.evidence)||!o.evidence.some((e:string)=>["typed_external_id","verified_catalog","verified_credits","confirmed_mapping","episode_titles","manual"].includes(e))))return false;
 if(o.type==="source.bind")return ["scope","mapping","evidence","ruleVersion","mediaRevision"].every(k=>Object.hasOwn(o,k))&&scope(o.scope)&&mapping(o.mapping,o.scope)&&evidence(o.evidence);
 if(o.type==="source.map")return object(o.mapping)&&evidence(o.evidence);
 if("sourceOpIndex" in o)return !("sourceId" in o||"sourceRevision" in o)&&int(o.sourceOpIndex,0,i-1)&&b.operations[o.sourceOpIndex]?.type==="source.bind";
 if(options[o.type]?.includes("sourceId"))return ("sourceId" in o)===("sourceRevision" in o)&&(!("sourceId" in o)||uuid(o.sourceId)&&int(o.sourceRevision,1,b.cursor));
 return true;
}
